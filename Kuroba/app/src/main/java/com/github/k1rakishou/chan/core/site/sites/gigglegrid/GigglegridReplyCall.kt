package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.base.okhttp.interceptor.CloudFlareInterceptor
import com.github.k1rakishou.chan.core.site.http.HttpCall
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.core.site.http.addOriginHeader
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.features.reply.data.Reply
import com.github.k1rakishou.common.network.ProgressRequestBody
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class GigglegridReplyCall(
  private val gigglegridSite: BaseGigglegridSite,
  private val replyChanDescriptor: ChanDescriptor,
  private val replyUrl: HttpUrl
) : HttpCall(gigglegridSite) {
  val replyResponse = ReplyResponse()
  override val followRedirects: Boolean = false

  override suspend fun setup(
    requestBuilder: Request.Builder,
    progressListener: ProgressRequestBody.ProgressRequestListener?
  ) {
    replyResponse.siteDescriptor = replyChanDescriptor.siteDescriptor()
    replyResponse.boardCode = replyChanDescriptor.boardCode()

    val postToken = gigglegridSite.postingClient.postToken()
    val flags = gigglegridSite.settings.loadFlags(replyChanDescriptor.boardCode())

    val requestBody = gigglegridSite.replyManager.readReply(replyChanDescriptor) { reply ->
      createRequestBody(
        reply = reply,
        draft = gigglegridSite.features.postDraft(replyChanDescriptor).value,
        flags = flags,
        postToken = postToken,
        isNewThread = replyChanDescriptor is ChanDescriptor.CatalogDescriptor,
        progressListener = progressListener
      )
    }

    requestBuilder
      .url(replyUrl)
      .post(requestBody)
      .addOriginHeader(gigglegridSite.currentDomain)
      // Errors of the site have the same status codes and must get to parseReplyResponse()
      .tag(CloudFlareInterceptor.IgnoreCloudFlareBotDetectionErrors::class.java, CloudFlareInterceptor.IgnoreCloudFlareBotDetectionErrors)

    site.requestModifier.modifyHttpCall(this, requestBuilder)
    gigglegridSite.postingClient.addCookies(requestBuilder)
  }

  override suspend fun process(response: Response, result: String) {
    gigglegridSite.postingClient.storeCookies(response)
    parseReplyResponse(response.code, result, replyChanDescriptor, replyResponse)

    if (replyResponse.posted) {
      gigglegridSite.features.onPosted(replyChanDescriptor)
    }
  }

  companion object {
    // There are no passwords, own posts are recognized by the cookies. The app only lets to delete posts that have one.
    private const val SESSION_PASSWORD = "session"
    private const val BOUNDARY_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    /**
     * Our User-Agent is the one of WebView and the site wants the boundary to have the format of the same browser
     * ("Browser/multipart boundary mismatch").
     * */
    internal fun createBoundary(): String {
      return "----WebKitFormBoundary" + (0 until 16).map { BOUNDARY_ALPHABET.random() }.joinToString(separator = "")
    }

    internal fun createRequestBody(
      reply: Reply,
      draft: GigglegridPostDraft,
      flags: List<String>,
      postToken: String,
      isNewThread: Boolean,
      progressListener: ProgressRequestBody.ProgressRequestListener?
    ): RequestBody {
      val options = reply.options.trim()
      val sage = options.equals("sage", ignoreCase = true)

      val fields = linkedMapOf<String, Any>()
      fields["name"] = reply.postName
      if (isNewThread) {
        fields["subject"] = reply.subject
      }
      fields["body"] = reply.comment
      fields["options"] = if (sage) "" else options
      fields["sage"] = sage
      fields["vril"] = flags.joinToString(separator = " ")
      fields += draft.toJsonFields()
      fields["post_token"] = postToken

      if (!reply.hasFiles()) {
        val json = JsonObject()
        fields.forEach { (name, value) ->
          when (value) {
            is Boolean -> json.addProperty(name, value)
            is JsonElement -> json.add(name, value)
            else -> json.addProperty(name, value.toString())
          }
        }

        return json.toString().toRequestBody(GigglegridPostingClient.JSON_MEDIA_TYPE)
      }

      val formBuilder = MultipartBody.Builder(createBoundary()).setType(MultipartBody.FORM)
      fields.forEach { (name, value) -> formBuilder.addFormDataPart(name, value.toString()) }

      val filesCount = reply.filesCount()
      val spoilerIndices = mutableListOf<Int>()

      reply.iterateFilesOrThrowIfEmpty { fileIndex, replyFile ->
        val replyFileMeta = replyFile.getReplyFileMeta().unwrap()
        var fileBody = replyFile.fileOnDisk.asRequestBody("application/octet-stream".toMediaType())

        if (progressListener != null) {
          fileBody = ProgressRequestBody(fileIndex + 1, filesCount, fileBody, progressListener)
        }

        if (replyFileMeta.spoiler) {
          spoilerIndices += fileIndex
        }

        formBuilder.addFormDataPart("files", replyFileMeta.fileName, fileBody)
      }

      if (spoilerIndices.isNotEmpty()) {
        formBuilder.addFormDataPart("spoiler_indices", spoilerIndices.joinToString(","))
      }

      return formBuilder.build()
    }

    fun parseReplyResponse(
      responseCode: Int,
      result: String,
      replyChanDescriptor: ChanDescriptor,
      replyResponse: ReplyResponse
    ) {
      val json = GigglegridPostingClient.parseJsonObject(result)

      if (responseCode !in 200..299 || json == null) {
        val error = json?.let { GigglegridPostingClient.ApiError.fromJson(it) }
        replyResponse.errorMessage = error?.message ?: "Bad response from the site ($responseCode)"

        when (error?.code) {
          "BLOCK_BYPASS_REQUIRED" -> replyResponse.requireAuthentication = true
          "BANNED" -> replyResponse.banInfo = ReplyResponse.BanInfo.Banned
          "WARNING_REQUIRED" -> replyResponse.banInfo = ReplyResponse.BanInfo.Warned
        }

        return
      }

      val postNo = json.get("post")
        ?.takeIf { element -> element.isJsonObject }
        ?.asJsonObject
        .long("post_no")

      // Those are missing when the post has to be approved by a moderator first
      replyResponse.threadNo = json.long("thread_no")
        .takeIf { threadNo -> threadNo > 0L }
        ?: (replyChanDescriptor as? ChanDescriptor.ThreadDescriptor)?.threadNo
        ?: 0L
      replyResponse.postNo = postNo
      replyResponse.pendingApproval = json.boolean("pending_approval") || postNo <= 0L
      replyResponse.password = SESSION_PASSWORD
      replyResponse.posted = true
    }
  }
}
