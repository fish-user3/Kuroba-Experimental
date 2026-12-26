package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import android.webkit.MimeTypeMap
import com.github.k1rakishou.chan.core.base.okhttp.interceptor.CloudFlareInterceptor
import com.github.k1rakishou.chan.core.site.http.HttpCall
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.core.site.http.addOriginHeader
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.features.reply.data.Reply
import com.github.k1rakishou.chan.features.reply.data.ReplyFile
import com.github.k1rakishou.common.network.ProgressRequestBody
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.HashingSource
import okio.blackholeSink
import okio.buffer
import okio.source
import java.io.File
import java.util.Locale

class GigglegridReplyCall(
  private val gigglegridSite: BaseGigglegridSite,
  private val replyChanDescriptor: ChanDescriptor,
  private val replyUrl: HttpUrl,
  private val reuseUploadedFiles: Boolean = true
) : HttpCall(gigglegridSite) {
  val replyResponse = ReplyResponse()
  private var comment = ""

  /**
   * The site has the hashes of the files but not the files anymore
   * */
  var needsToUploadAgain = false
    private set

  override val followRedirects: Boolean = false

  override suspend fun setup(
    requestBuilder: Request.Builder,
    progressListener: ProgressRequestBody.ProgressRequestListener?
  ) {
    replyResponse.siteDescriptor = replyChanDescriptor.siteDescriptor()
    replyResponse.boardCode = replyChanDescriptor.boardCode()

    val uploadedFiles = if (reuseUploadedFiles) findUploadedFiles() else emptySet()
    val postToken = gigglegridSite.postingClient.postToken()
    // The reply form can't show the flags when it doesn't know the features of the board
    val flags = if (gigglegridSite.features.boardFeaturesOrNull(replyChanDescriptor.boardCode())?.hasFlagsToPick == true) {
      gigglegridSite.settings.flags(replyChanDescriptor.boardCode()).value
    } else {
      emptyList()
    }

    val requestBody = gigglegridSite.replyManager.readReply(replyChanDescriptor) { reply ->
      comment = reply.comment

      return@readReply createRequestBody(
        reply = reply,
        draft = gigglegridSite.features.postDraft(replyChanDescriptor).value,
        flags = flags,
        postToken = postToken,
        isNewThread = replyChanDescriptor is ChanDescriptor.CatalogDescriptor,
        uploadedFiles = uploadedFiles,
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

  private suspend fun findUploadedFiles(): Set<String> {
    return withContext(Dispatchers.IO) {
      val hashes = gigglegridSite.replyManager.readReply(replyChanDescriptor) { reply ->
        val hashes = mutableListOf<String>()
        if (reply.hasFiles()) {
          reply.iterateFilesOrThrowIfEmpty { _, replyFile -> hashes += sha256(replyFile.fileOnDisk) }
        }
        return@readReply hashes
      }

      return@withContext gigglegridSite.features.findUploadedFiles(hashes)
    }
  }

  override suspend fun process(response: Response, result: String) {
    gigglegridSite.postingClient.storeCookies(response)

    if (reuseUploadedFiles && isUploadNeeded(response.code, result)) {
      needsToUploadAgain = true
      return
    }

    parseReplyResponse(response.code, result, replyChanDescriptor, replyResponse)

    if (replyResponse.requireAuthentication) {
      gigglegridSite.postingClient.onPassRefused()
    }

    if (replyResponse.posted) {
      gigglegridSite.features.onPosted(replyChanDescriptor, comment)
    }
  }

  companion object {
    // There are no passwords, own posts are recognized by the cookies. The app only lets to delete posts that have one.
    private const val SESSION_PASSWORD = "session"
    private const val MAX_FILE_NAME_LENGTH = 160
    private const val BOUNDARY_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    /**
     * Our User-Agent is the one of WebView and the site wants the boundary to have the format of the same browser
     * ("Browser/multipart boundary mismatch").
     * */
    internal fun createBoundary(): String {
      return "----WebKitFormBoundary" + (0 until 16).map { BOUNDARY_ALPHABET.random() }.joinToString(separator = "")
    }

    internal fun sha256(file: File): String {
      return file.source().use { source ->
        val hashingSource = HashingSource.sha256(source)
        hashingSource.buffer().use { buffer -> buffer.readAll(blackholeSink()) }
        return@use hashingSource.hash.hex()
      }
    }

    internal fun isUploadNeeded(responseCode: Int, result: String): Boolean {
      if (responseCode != 409) {
        return false
      }

      val json = GigglegridPostingClient.parseJsonObject(result)
      return json?.let { GigglegridPostingClient.ApiError.fromJson(it) }?.code == "MEDIA_REUPLOAD_REQUIRED"
    }

    /**
     * @param uploadedFiles hashes of the files that don't have to be uploaded because the site already has them
     * */
    internal fun createRequestBody(
      reply: Reply,
      draft: GigglegridPostDraft,
      flags: List<String>,
      postToken: String,
      isNewThread: Boolean,
      uploadedFiles: Set<String>,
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

      val newFiles = mutableListOf<ReplyFile>()
      val existingFiles = JsonArray()

      if (reply.hasFiles()) {
        reply.iterateFilesOrThrowIfEmpty { fileIndex, replyFile ->
          val hash = if (uploadedFiles.isEmpty()) null else sha256(replyFile.fileOnDisk)
          if (hash == null || hash !in uploadedFiles) {
            newFiles += replyFile
          } else {
            existingFiles.add(existingFile(replyFile, hash, fileIndex))
          }
        }
      }

      if (!existingFiles.isEmpty) {
        fields["existing_files"] = existingFiles
      }

      if (newFiles.isEmpty()) {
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

      val spoilerIndices = mutableListOf<Int>()

      newFiles.forEachIndexed { fileIndex, replyFile ->
        val replyFileMeta = replyFile.getReplyFileMeta().unwrap()
        var fileBody = replyFile.fileOnDisk.asRequestBody(mediaType(replyFileMeta.fileName))

        if (progressListener != null) {
          fileBody = ProgressRequestBody(fileIndex + 1, newFiles.size, fileBody, progressListener)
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

    private fun existingFile(replyFile: ReplyFile, hash: String, position: Int): JsonObject {
      val replyFileMeta = replyFile.getReplyFileMeta().unwrap()

      return JsonObject().apply {
        addProperty("sha256", hash)
        addProperty("original_filename", replyFileMeta.fileName.take(MAX_FILE_NAME_LENGTH))
        addProperty("is_spoiler", replyFileMeta.spoiler)
        addProperty("position", position)
      }
    }

    // Browsers send the real type
    private fun mediaType(fileName: String): MediaType {
      val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ENGLISH)
      return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.toMediaTypeOrNull()
        ?: "application/octet-stream".toMediaType()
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
