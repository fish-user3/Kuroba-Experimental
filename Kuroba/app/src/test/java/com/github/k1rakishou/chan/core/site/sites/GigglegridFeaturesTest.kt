package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridBoardFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridCatalogItem
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridGif
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridOwnVotes
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPlayer
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPoll
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostDraft
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostExtras
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridReplyCall
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridThreadEvent
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridReplyState
import com.github.k1rakishou.chan.features.reply.data.Reply
import com.github.k1rakishou.chan.features.reply.data.ReplyFile
import com.github.k1rakishou.chan.features.reply.data.ReplyFileMeta
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridFeaturesTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  private val server = MockWebServer()
  private val siteUrl = "https://chud.win".toHttpUrl()
  private var now = 1_000_000L
  private val client by lazy {
    GigglegridPostingClient(
      baseUrl = server.url("/"),
      cookieStorage = object : GigglegridPostingClient.CookieStorage {
        override suspend fun load(host: String): String = "pass=secret"
        override suspend fun save(host: String, cookies: String) = Unit
      },
      okHttpClient = { OkHttpClient() },
      modifyRequest = {}
    )
  }
  private val savedVotes = mutableMapOf<String, String>()
  private val features by lazy { GigglegridFeatures({ server.url("/") }, { client }, createOwnVotes(), { now }) }

  private val board = BoardDescriptor.create("Chud.win", "chud")
  private val thread = ChanDescriptor.ThreadDescriptor.create(board, 100L)
  private val catalog = ChanDescriptor.CatalogDescriptor.create(board)
  private val post = PostDescriptor.create(thread, 105L)

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun createOwnVotes() = GigglegridOwnVotes(
    load = { boardCode -> savedVotes[boardCode] },
    save = { boardCode, votes -> savedVotes[boardCode] = votes }
  )

  private fun enqueue(body: String, code: Int = 200) {
    server.enqueue(MockResponse().setResponseCode(code).setBody(body))
  }

  private fun json(text: String): JsonObject = requireNotNull(GigglegridPostingClient.parseJsonObject(text))

  private fun RequestBody.text(): String = Buffer().also { buffer -> writeTo(buffer) }.readUtf8()

  @Test
  fun `board features`() {
    val board = """
      {"boards":[{"slug":"chud","max_files":8,"max_file_bytes":20971520,"enable_vrils":true,"enable_geo_flags":true,
      "enable_geo_country_pick":true,"max_vrils_per_post":24,"enable_polls":true,"polls_op_only":true,"enable_thread_vc":true,
      "vc_require_account":true,"enable_games":false,"enable_post_scoring":true},{"slug":"empty"},{"title":"?"},5]}
    """
    val boards = GigglegridBoardFeatures.parseBoards(json(board), gifPickerEnabled = true)
    assertEquals(listOf("chud", "empty"), boards.map { it.boardCode })

    val everywhere = setOf(
      GigglegridReplyState.Button.Emotes,
      GigglegridReplyState.Button.Gif,
      GigglegridReplyState.Button.Oekaki,
      GigglegridReplyState.Button.Voice,
      GigglegridReplyState.Button.Flags
    )
    assertEquals(everywhere, GigglegridReplyState.buttons(boards[0], isNewThread = false).toSet())
    assertEquals(
      everywhere + GigglegridReplyState.Button.Poll,
      GigglegridReplyState.buttons(boards[0], isNewThread = true).toSet()
    )
    assertEquals(listOf(GigglegridReplyState.Button.Emotes), GigglegridReplyState.buttons(boards[1], isNewThread = true))
  }

  @Test
  fun `gif button is hidden when the site has turned it off`() {
    val boards = GigglegridBoardFeatures.parseBoards(json("""{"boards":[{"slug":"a","max_files":4}]}"""), gifPickerEnabled = false)
    assertFalse(GigglegridReplyState.Button.Gif in GigglegridReplyState.buttons(boards.first(), isNewThread = true))
  }

  @Test
  fun `only images of the site are used for emotes and flags`() {
    val hash = "a".repeat(64)
    val emotes = GigglegridCatalogItem.parseEmotes(
      json(
        """{"emotes":[{"slug":"one","label":"One","image_url":"/emote/$hash","is_active":true},
          {"slug":"evil","label":"Evil","image_url":"https://evil.example/emote/$hash","is_active":true},
          {"slug":"bad] slug","label":"x","image_url":"/emote/$hash","is_active":true}, null, 1]}"""
      ),
      siteUrl
    )
    assertEquals("https://chud.win/emote/$hash".toHttpUrl(), emotes.first { it.slug == "one" }.imageUrl)
    assertTrue(emotes.none { emote -> emote.imageUrl?.host == "evil.example" })
    assertTrue(emotes.none { emote -> emote.slug.contains(' ') })
    assertTrue(emotes.first().matches("ON"))

    val flags = GigglegridCatalogItem.parseGeoFlags(
      json("""{"countries":[{"slug":"country:af","label":"Afghanistan","image_url":"/flags/country/af.png"}],"states":{}}"""),
      siteUrl
    )
    assertEquals(listOf("country:af"), flags.map { it.slug })
  }

  @Test
  fun `flags make words but there is only one character`() {
    val letters = GigglegridCatalogItem.letterFlags(siteUrl)
    assertEquals(41, letters.size)
    assertEquals("https://chud.win/flags/letter/dot.png".toHttpUrl(), letters.first { it.slug == "letter:dot" }.imageUrl)

    val flags = listOf("letter:o", "letter:o", "character:a", "character:b").fold(emptyList<String>()) { flags, slug ->
      GigglegridCatalogItem.addFlag(flags, slug, maxFlags = 3)!!
    }
    assertEquals(listOf("letter:o", "letter:o", "character:b"), flags)
    assertNull(GigglegridCatalogItem.addFlag(flags, "one", maxFlags = 3))
    assertNull(GigglegridCatalogItem.addFlag(emptyList(), "a".repeat(600), maxFlags = 3))
  }

  @Test
  fun `only klipy gifs are shown`() {
    fun item(url: String, slug: String = "a-1") = """{"provider":"klipy","slug":"$slug","title":"T","preview_url":"$url"}"""
    val page = GigglegridGif.parsePage(
      json(
        """{"items":[${item("https://static.klipy.com/a.webp")},${item("https://klipy.com.evil.example/a.webp", "b")},
          ${item("http://static.klipy.com/a.webp", "c")},${item("https://static.klipy.com/a.webp", "../x")}],"has_next":true}"""
      )
    )
    assertEquals(listOf("a-1"), page.gifs.map { it.slug })
    assertTrue(page.hasNext)
  }

  @Test
  fun `gif search goes through the site`() = runBlocking {
    enqueue("""{"items":[],"has_next":false}""")
    enqueue("""{"items":[],"has_next":false}""")
    features.gifs(" two words ", 2)
    features.gifs("", 1)

    server.takeRequest().requestUrl!!.let { url ->
      assertEquals("/api/v1/gifs/search", url.encodedPath)
      assertEquals("two words", url.queryParameter("q"))
      assertEquals("2", url.queryParameter("page"))
    }
    assertEquals("/api/v1/gifs/trending", server.takeRequest().requestUrl!!.encodedPath)
  }

  @Test
  fun `poll parsing`() {
    val poll = GigglegridPoll.parse(json(POLL))!!
    assertEquals("Q?", poll.question)
    assertEquals(listOf("A", "B"), poll.options.map { it.label })
    assertEquals(25, poll.percentOf(poll.options[0]))
    assertEquals(75, poll.percentOf(poll.options[1]))
    assertFalse(poll.hasVoted)
    val expiresAt = 1_798_266_144_083L
    assertEquals(expiresAt, poll.expiresAt)
    assertFalse(poll.isClosedAt(expiresAt - 1))
    assertTrue(poll.isClosedAt(expiresAt))
  }

  @Test
  fun `malformed polls`() {
    assertNull(GigglegridPoll.parse(null))
    assertNull(GigglegridPoll.parse(json("{}")))
    assertNull(GigglegridPoll.parse(json("""{"options":"x"}""")))
    assertNull(GigglegridPoll.parse(json("""{"options":[{"index":-1},{"index":"x"},[],null]}""")))

    val poll = GigglegridPoll.parse(
      json(
        """{"question":{},"options":[{"index":0,"count":null},{"index":0,"count":-5}],"expires_at":"soon",
          "viewer_choices":[{},"x",0]}"""
      )
    )!!
    assertEquals(1, poll.options.size)
    assertNull(poll.options[0].count)
    assertEquals(0, poll.percentOf(poll.options[0]))
    assertNull(poll.expiresAt)
    assertEquals(setOf(0), poll.viewerChoices)
  }

  @Test
  fun `vote request`() = runBlocking {
    enqueue("""{"poll":$POLL}""")
    val poll = features.vote(post, setOf(1, 0))

    assertEquals("Q?", poll.question)
    server.takeRequest().let { request ->
      assertEquals("POST", request.method)
      assertEquals("/api/v1/boards/chud/posts/105/poll/vote", request.path)
      assertEquals("""{"choices":[0,1]}""", request.body.readUtf8())
      assertEquals("http://${server.hostName}:${server.port}", request.getHeader("Origin"))
      assertEquals("pass=secret", request.getHeader("Cookie"))
    }
  }

  @Test
  fun `refused vote asks for a pass for voting`() = runBlocking {
    enqueue("""{"error":{"code":"BLOCK_BYPASS_REQUIRED","message":"Verify"}}""", 403)
    val error = assertThrows(GigglegridPostingClient.ApiException::class.java) {
      runBlocking { features.vote(post, setOf(0)) }
    }
    assertTrue(error.isPassRequired)
    server.takeRequest()

    enqueue("""{"enabled":true,"required":false}""")
    enqueue("""{"enabled":true,"required":true,"valid":false}""")
    assertTrue(client.isPassRequired(isNewThread = false))
    assertEquals("/api/v1/block-bypass?scope=post_reply", server.takeRequest().path)
    assertEquals("/api/v1/block-bypass?scope=poll_vote", server.takeRequest().path)
  }

  @Test
  fun `votes are not redirected`() {
    server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", "/other"))
    assertThrows(IOException::class.java) { runBlocking { features.vote(post, setOf(0)) } }
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `bad responses are errors`() {
    listOf("", "[]", "<html>", "{}", """{"poll":[]}""").forEach { body ->
      enqueue(body)
      assertThrows(IOException::class.java) { runBlocking { features.poll(post) } }
    }
  }

  @Test
  fun `report and delete requests`() = runBlocking {
    enqueue("""{"ok":true}""")
    enqueue("""{"deleted":true}""")
    features.report(post, " spam ")
    assertTrue(features.deletePost(post))

    server.takeRequest().let { request ->
      assertEquals("/api/v1/boards/chud/posts/105/report", request.path)
      assertEquals("""{"reason":"spam"}""", request.body.readUtf8())
    }
    server.takeRequest().let { request ->
      assertEquals("DELETE", request.method)
      assertEquals("/api/v1/boards/chud/posts/105", request.path)
      assertTrue(request.getHeader("Origin") != null)
    }
  }

  @Test
  fun `player parsing and requests`() = runBlocking {
    val player = GigglegridPlayer.parse(
      json(
        """{"enabled":true,"can_enqueue":true,"items":[{"id":"1-a","youtube_id":"abcdefghijk","title":"T","duration_sec":65},
          {"id":"2","youtube_id":"javascript:x"},{"id":"../3","youtube_id":"abcdefghijk"}]}"""
      )
    )!!
    assertEquals(listOf("https://www.youtube.com/watch?v=abcdefghijk"), player.items.map { it.url })

    enqueue("{}")
    enqueue("{}")
    features.addToPlayer(thread, "https://youtu.be/abcdefghijk")
    features.removeFromPlayer(thread, "1-a")
    server.takeRequest().let { request ->
      assertEquals("/api/v1/boards/chud/threads/100/player/items", request.path)
      assertEquals("""{"url":"https://youtu.be/abcdefghijk"}""", request.body.readUtf8())
    }
    assertEquals("DELETE /api/v1/boards/chud/threads/100/player/items/1-a HTTP/1.1", server.takeRequest().requestLine)
  }

  @Test
  fun `extras of all posts are loaded with one request`() = runBlocking {
    enqueue(
      """{"thread":{"has_active_player":true,"active_player_title":"Video"},"posts":[{"post_no":100,"is_op":true,"score":-2},
        {"post_no":105,"poll":$POLL,"vc":{"status":"live","title":"VC","active_participants":3}},{"post_no":"x"},7]}"""
    )
    assertEquals(GigglegridPostExtras(score = -2, playerTitle = "Video"), features.postExtras(thread, 100))
    assertEquals("Q?", features.postExtras(thread, 105)?.poll?.question)
    assertEquals(3L, features.postExtras(thread, 105)?.voiceChat?.participants)
    assertNull(features.postExtras(thread, 106))
    assertEquals(1, server.requestCount)
    assertEquals("/api/v1/boards/chud/threads/100", server.takeRequest().path)

    now += 60_000L
    assertFalse(features.hasFreshPostExtras(thread, 105))
    enqueue("oops", 500)
    // The old ones are better than nothing
    assertEquals("Q?", features.postExtras(thread, 105)?.poll?.question)
    features.postExtras(thread, 100)
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `extras of a catalog`() = runBlocking {
    enqueue(
      """{"threads":[{"thread_no":100,"op_poll":$POLL,"has_active_vc":true,"active_vc_title":"a\nb","active_vc_participants":2},
        {"thread_no":101,"op_poll":null,"has_active_vc":false}]}"""
    )
    features.postExtras(catalog, 100)!!.let { extras ->
      assertEquals("Q?", extras.poll?.question)
      assertEquals("a b", extras.voiceChat?.title)
    }
    assertTrue(features.postExtras(catalog, 101)!!.isEmpty)
    assertEquals("/api/v1/boards/chud/catalog", server.takeRequest().path)
  }

  @Test
  fun `poll durations`() {
    mapOf("" to 0, "0" to 0, "none" to 0, "90" to 90, "90m" to 90, "12h" to 720, "1d 6h" to 1800, "7 days" to 10080)
      .forEach { (text, minutes) -> assertEquals(text, minutes, GigglegridPostDraft.parseDuration(text)) }
    listOf("abc", "-5", "8d", "10081", "99999999999999999999d", "1x").forEach { text ->
      assertNull(text, GigglegridPostDraft.parseDuration(text))
    }
  }

  @Test
  fun `own poll votes are kept`() = runBlocking {
    val thread = """{"thread":{},"posts":[{"post_no":105,"poll":$POLL}]}"""
    enqueue(thread)
    features.postExtras(this@GigglegridFeaturesTest.thread, 105)
    enqueue("""{"poll":${POLL.replace("\"viewer_choices\":null", "\"viewer_choices\":[1]")}}""")
    features.vote(post, setOf(1))

    now += 120_000L
    enqueue(thread)
    assertEquals(setOf(1), features.postExtras(this@GigglegridFeaturesTest.thread, 105)?.poll?.viewerChoices)
  }

  @Test
  fun `poll validation`() {
    fun create(
      options: List<String> = listOf("a", " ", "b"),
      visibility: GigglegridPostDraft.ResultsVisibility = GigglegridPostDraft.ResultsVisibility.Public,
      duration: String = "",
      minPosts: String = ""
    ) = GigglegridPostDraft.createPoll(" q ", options, false, visibility, duration, minPosts)

    fun errorOf(result: GigglegridPostDraft.PollResult) = (result as GigglegridPostDraft.PollResult.Failure).error

    val poll = (create() as GigglegridPostDraft.PollResult.Success).poll
    assertEquals(GigglegridPostDraft.Poll("q", listOf("a", "b")), poll)
    assertEquals(GigglegridPostDraft.PollError.NotEnoughOptions, errorOf(create(options = listOf("a", " "))))
    assertEquals(GigglegridPostDraft.PollError.BadDuration, errorOf(create(duration = "8d")))
    assertEquals(GigglegridPostDraft.PollError.BadMinPosts, errorOf(create(minPosts = "501")))
    assertEquals(
      GigglegridPostDraft.PollError.DurationRequired,
      errorOf(create(visibility = GigglegridPostDraft.ResultsVisibility.OnExpiry))
    )
  }

  private val fullDraft = GigglegridPostDraft(
    gifs = listOf(GigglegridPostDraft.Gif("gif-1", "Title", spoiler = true)),
    poll = GigglegridPostDraft.Poll("q", listOf("a", "b"), durationMinutes = 60),
    voiceChat = GigglegridPostDraft.VoiceChat("vc", pushToTalk = true),
    game = GigglegridPostDraft.Game("g", shortGame = true, redFives = false)
  )

  @Test
  fun `reply without files is sent as json`() {
    val reply = Reply(thread)
    reply.comment = "hi"
    reply.options = "sage"

    val body = GigglegridReplyCall.createRequestBody(reply, fullDraft, listOf("one", "country:af"), "token", false, emptySet(), null)
    val json = json(body.text())

    assertTrue(body.contentType().toString().startsWith("application/json"))
    assertEquals("hi", json.get("body").asString)
    assertEquals("one country:af", json.get("vril").asString)
    assertTrue(json.get("sage").asBoolean)
    assertFalse(json.has("subject"))
    assertEquals(
      """{"question":"q","options":["a","b"],"multiple_choice":false,"results_visibility":"public","duration_minutes":60,"min_posts":0}""",
      json.get("poll").toString()
    )
    assertEquals("""{"title":"vc","talk_mode":"ptt"}""", json.get("vc").toString())
    assertEquals(
      """{"game_type":"riichi_mahjong","title":"g","length":"east","red_fives":false}""",
      json.get("game").toString()
    )
    assertEquals("""[{"provider":"klipy","slug":"gif-1","is_spoiler":true}]""", json.get("gif_attachments").toString())
  }

  private fun replyFile(fileName: String, content: String): ReplyFile {
    val replyFile = ReplyFile(Gson(), temporaryFolder.newFile().also { it.writeText(content) }, temporaryFolder.newFile())
    replyFile.storeFileMetaInfo(
      ReplyFileMeta(
        fileUuidStringNullable = UUID.randomUUID().toString(),
        fileNameNullable = fileName,
        originalFileNameNullable = fileName,
        spoiler = true,
        addedOnNullable = 1L
      )
    ).unwrap()
    return replyFile
  }

  @Test
  fun `reply with files is sent as multipart`() {
    val reply = Reply(thread)
    reply.putReplyFiles(listOf(replyFile("voice-1.wav", "RIFF")))

    val body = GigglegridReplyCall.createRequestBody(reply, fullDraft, emptyList(), "token", true, emptySet(), null)
    val text = body.text()

    assertTrue(body.contentType().toString().startsWith("multipart/form-data; boundary=----WebKitFormBoundary"))
    assertTrue(text.contains("name=\"files\"; filename=\"voice-1.wav\""))
    assertTrue(text.contains("""{"title":"vc","talk_mode":"ptt"}"""))
    assertTrue(text.contains("name=\"spoiler_indices\""))
    assertTrue(text.contains("name=\"subject\""))
    assertFalse(text.contains("existing_files"))
  }

  @Test
  fun `files that the site has are not uploaded again`() = runBlocking {
    val files = listOf(replyFile("a.png", "abc"), replyFile("b.png", "def"))
    val hash = GigglegridReplyCall.sha256(files.first().fileOnDisk)
    assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash)

    enqueue("""{"existing":["${hash.uppercase()}","${"0".repeat(64)}",{}]}""")
    enqueue("""{"error":{"code":"RATE_LIMITED","message":"Wait"}}""", 429)
    val uploadedFiles = features.findUploadedFiles(listOf(hash, "1"))
    assertEquals(setOf(hash), uploadedFiles)
    assertEquals(emptySet<String>(), features.findUploadedFiles(listOf(hash)))
    assertEquals(emptySet<String>(), features.findUploadedFiles(emptyList()))

    server.takeRequest().let { request ->
      assertEquals("/api/v1/media/check", request.path)
      assertEquals("""{"hashes":["$hash","1"]}""", request.body.readUtf8())
    }
    assertEquals(2, server.requestCount)

    val existingFile = """[{"sha256":"$hash","original_filename":"a.png","is_spoiler":true,"position":0}]"""
    fun body(replyFiles: List<ReplyFile>): RequestBody {
      val reply = Reply(thread).also { reply -> reply.putReplyFiles(replyFiles) }
      return GigglegridReplyCall.createRequestBody(reply, GigglegridPostDraft(), emptyList(), "token", false, uploadedFiles, null)
    }

    body(files).text().let { text ->
      assertTrue(text.contains(existingFile))
      assertFalse(text.contains("filename=\"a.png\""))
      assertTrue(text.contains("filename=\"b.png\""))
      assertTrue(text.substringAfter("name=\"spoiler_indices\"").trim().lines().contains("0"))
    }
    assertEquals(existingFile, json(body(files.take(1)).text()).get("existing_files").toString())
  }

  @Test
  fun `files are only uploaded again when the site asks for them`() {
    val error = """{"error":{"code":"MEDIA_REUPLOAD_REQUIRED","message":"x"}}"""
    assertTrue(GigglegridReplyCall.isUploadNeeded(409, error))
    assertFalse(GigglegridReplyCall.isUploadNeeded(400, error))
    assertFalse(GigglegridReplyCall.isUploadNeeded(409, """{"error":{"code":"OTHER"}}"""))
    assertFalse(GigglegridReplyCall.isUploadNeeded(409, "oops"))
  }

  @Test
  fun `own votes are remembered`() = runBlocking {
    features.ownVotes.load("chud")
    assertNull(features.ownVotes.loadedVote(post))

    features.onPosted(thread, "text\n>>105\n+1\n>>106\n-1\n\n>>107\n\n+1\n>>108 +1\n>>>/chud/109\n+1")
    assertEquals(true, features.ownVotes.loadedVote(post))
    assertEquals(mapOf(105L to true, 106L to false), createOwnVotes().load("chud"))

    features.onPosted(thread, ">>105\r\n-1")
    assertEquals("-106 -105", savedVotes["chud"])
    assertEquals(emptyMap<Long, Boolean>(), GigglegridOwnVotes.decode("x + +a"))
  }

  @Test
  fun `events of a thread`() = runBlocking {
    enqueue("""{"thread":{},"posts":[{"post_no":100,"is_op":true,"score":1},{"post_no":105,"poll":$POLL}]}""")
    features.postExtras(thread, 105)
    server.takeRequest()

    val events = listOf(
      "event: connected\ndata: {\"thread_no\":100}",
      ": heartbeat",
      """data: {"type":"poll_updated","post_no":105,"counts":[5,5],"total_votes":10,"total_voters":9,"results_visible":true}""",
      """data: {"type":"post_created","post":{"post_no":106,"score":0}}""",
      """data: {"type":"player_updated","player":{"items":[{"id":"1","youtube_id":"abcdefghijk","title":"V"}],"current_item_id":"1"}}""",
      "data: oops",
      """data: {"type":"something_new"}""",
      """id: 1${"\n"}event: vc_updated${"\n"}data: {"type":"vc_updated","post_no":106,${"\n"}data: "vc":{"status":"live"}}"""
    )
    server.enqueue(
      MockResponse().setHeader("Content-Type", "text/event-stream; charset=utf-8").setBody(events.joinToString("\n\n", postfix = "\n\n"))
    )
    server.enqueue(MockResponse().setResponseCode(404))

    val received = mutableListOf<GigglegridThreadEvent>()
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
      features.threadEvents.collect { (threadDescriptor, event) ->
        assertEquals(thread, threadDescriptor)
        received += event
      }
    }
    features.listenForThreadEvents(thread)
    yield()
    job.cancel()

    assertEquals(
      listOf("Connected", "PollUpdated", "PostsChanged", "PlayerUpdated", "VoiceChatUpdated"),
      received.map { event -> event.javaClass.simpleName }
    )
    assertEquals(listOf(5L, 5L), features.loadedPostExtras(thread, 105)?.poll?.options?.map { it.count })
    assertEquals("V", features.loadedPostExtras(thread, 100)?.playerTitle)
    assertEquals(0L, features.loadedPostExtras(thread, 106)?.score)
    assertEquals("live", features.loadedPostExtras(thread, 106)?.voiceChat?.status)

    server.takeRequest().let { request ->
      assertEquals("/api/v1/boards/chud/threads/100/events", request.path)
      assertNull(request.getHeader("Cookie"))
    }
    // It was refused, so there are no more attempts
    assertEquals(3, server.requestCount)
  }

  @Test
  fun `too long events are refused`() {
    val source = Buffer().writeUtf8("data: ${"a".repeat(2 * 1024 * 1024)}\n\n")
    assertThrows(IOException::class.java) { GigglegridPostingClient.readEvents(source) { error("Must not be received") } }
  }

  @Test
  fun `delays between connections`() {
    assertTrue((0..100).all { GigglegridFeatures.eventStreamRetryDelay(0) in 500..1_000 })
    assertTrue((0..100).all { GigglegridFeatures.eventStreamRetryDelay(100) in 15_000..30_000 })
  }

  @Test
  fun `position of the shared player`() {
    fun player(playing: Boolean, extra: String = "") = GigglegridPlayer.parse(
      json(
        """{"enabled":true,"can_control":true,"current_item_id":"1","is_playing":$playing,"started_at":"2026-12-26T00:00:00.000Z",
          "paused_position_sec":10.5,"items":[{"id":"1","youtube_id":"abcdefghijk","duration_sec":60,"can_remove":true}]$extra}"""
      )
    )!!
    val start = 1_798_243_200_000L

    assertEquals(20.5, player(playing = true).positionSecAt(start + 10_000), 0.001)
    assertEquals(60.0, player(playing = true).positionSecAt(start + 100_000), 0.001)
    assertEquals(0.0, player(playing = true).positionSecAt(start - 100_000), 0.001)
    assertEquals(10.5, player(playing = false).positionSecAt(start + 10_000), 0.001)

    val event = GigglegridPlayer.parse(
      json(
        """{"current_item_id":"2","is_playing":true,"items":[{"id":"1","youtube_id":"abcdefghijk"},
          {"id":"2","youtube_id":"abcdefghijl"}]}"""
      )
    )!!
    val updated = player(playing = false, extra = ""","viewer_voted_skip":true""").updatedBy(event)
    assertTrue(updated.canControl && updated.enabled && updated.isPlaying)
    assertFalse(updated.votedToSkip)
    assertEquals(listOf(true, false), updated.items.map { item -> item.canRemove })
  }

  companion object {
    private const val POLL = """{"question":"Q?","options":[{"index":0,"label":"A","count":1},{"index":1,"label":"B","count":3}],
      "total_votes":4,"total_voters":4,"multiple_choice":false,"results_visibility":"public","results_visible":true,"min_posts":0,
      "expires_at":"2026-12-26T06:22:24.083Z","is_closed":false,"viewer_choices":null,"is_creator":false}"""
  }

  @Test
  fun `events without a post number are ignored`() {
    listOf(
      """{"type":"poll_updated"}""",
      """{"type":"poll_updated","post_no":-5}""",
      """{"type":"vc_updated","vc":{"title":"a","status":"live"}}""",
      """{"type":"game_updated","post_no":0,"game":{"title":"a"}}"""
    ).forEach { event ->
      assertNull(GigglegridThreadEvent.parse(requireNotNull(GigglegridPostingClient.parseJsonObject(event))))
    }
  }

  @Test
  fun `hidden results are only shown to the creator of the poll`() {
    fun poll(flags: String): GigglegridPoll {
      val json = """{"question":"q","options":[{"index":0,"label":"a","count":3},{"index":1,"label":"b","count":1}],$flags}"""
      return requireNotNull(GigglegridPoll.parse(GigglegridPostingClient.parseJsonObject(json)))
    }

    val event = """{"type":"poll_updated","post_no":1,"counts":[4,1],"total_votes":5,"total_voters":5,"results_visible":false}"""
    val update = GigglegridThreadEvent.parse(requireNotNull(GigglegridPostingClient.parseJsonObject(event)))
      as GigglegridThreadEvent.PollUpdated

    val hidden = poll(""""results_visible":false""")
    assertEquals(listOf(null, null), hidden.options.map { it.count })
    assertEquals(listOf(null, null), update.applyTo(hidden).options.map { it.count })

    val own = poll(""""results_visible":false,"is_creator":true""")
    assertEquals(listOf(3L, 1L), own.options.map { it.count })
    assertEquals(listOf(4L, 1L), update.applyTo(own).options.map { it.count })
    assertEquals(listOf(3L, 1L), poll(""""results_visible":true""").options.map { it.count })
  }
}
