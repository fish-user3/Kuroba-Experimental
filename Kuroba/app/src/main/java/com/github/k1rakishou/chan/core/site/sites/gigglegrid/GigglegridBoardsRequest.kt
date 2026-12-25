package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.base.okhttp.ProxiedOkHttpClient
import com.github.k1rakishou.chan.core.manager.BoardManager
import com.github.k1rakishou.chan.core.net.AbstractRequest
import com.github.k1rakishou.common.jsonArray
import com.github.k1rakishou.common.jsonObject
import com.github.k1rakishou.common.useJsonReader
import com.github.k1rakishou.model.data.board.BoardBuilder
import com.github.k1rakishou.model.data.board.ChanBoard
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import com.github.k1rakishou.model.data.site.SiteBoards
import com.google.gson.stream.JsonReader
import okhttp3.Request
import okhttp3.ResponseBody

class GigglegridBoardsRequest(
  private val siteDescriptor: SiteDescriptor,
  private val boardManager: BoardManager,
  request: Request,
  proxiedOkHttpClient: ProxiedOkHttpClient
) : AbstractRequest<SiteBoards>(request, proxiedOkHttpClient) {

  override suspend fun processBody(responseBody: ResponseBody): SiteBoards {
    return responseBody.useJsonReader { jsonReader -> readJson(jsonReader) }
  }

  private fun readJson(reader: JsonReader): SiteBoards {
    val list: MutableList<ChanBoard> = ArrayList()

    reader.jsonObject {
      while (hasNext()) {
        if (nextName() != "boards") {
          skipValue()
          continue
        }

        jsonArray {
          while (hasNext()) {
            jsonObject { readBoardEntry() }?.let { board -> list.add(board) }
          }
        }
      }
    }

    return SiteBoards.Result.Success(siteDescriptor, list)
  }

  private fun JsonReader.readBoardEntry(): ChanBoard? {
    val board = BoardBuilder(siteDescriptor)

    while (hasNext()) {
      when (nextName()) {
        "title" -> board.name = nextString()
        "board" -> board.code = nextString()
        "ws_board" -> board.workSafe = nextInt() == 1
        "per_page" -> board.perPage = nextInt()
        "pages" -> board.pages = nextInt()
        "max_filesize" -> board.maxFileSize = nextInt()
        "max_webm_filesize" -> board.maxWebmSize = nextInt()
        "max_comment_chars" -> board.maxCommentChars = nextInt()
        "bump_limit" -> board.bumpLimit = nextInt()
        "image_limit" -> board.imageLimit = nextInt()
        "spoilers" -> board.spoilers = nextInt() == 1
        "country_flags" -> board.countryFlags = nextInt() == 1
        "meta_description" -> board.description = nextString()
        else -> skipValue()
      }
    }

    if (board.code?.matches(BOARD_CODE_REGEX) != true) {
      // Board codes are used in file paths so don't trust the server
      return null
    }

    if (board.hasMissingInfo()) {
      // Invalid data, ignore
      return null
    }

    return board.toChanBoard(boardManager.byBoardDescriptor(board.boardDescriptor()))
  }

  companion object {
    private val BOARD_CODE_REGEX = Regex("[A-Za-z0-9_]+")
  }
}
