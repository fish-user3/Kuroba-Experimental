package com.github.k1rakishou.chan.features.gigglegrid

import android.app.Application
import android.text.SpannableString
import android.text.Spanned
import android.webkit.PermissionRequest
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPoll
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostExtras
import com.github.k1rakishou.chan.features.embed.withoutAddedText
import com.github.k1rakishou.chan.features.gigglegrid.oekaki.GifEncoder
import com.github.k1rakishou.chan.features.gigglegrid.oekaki.OekakiController
import com.github.k1rakishou.chan.features.gigglegrid.oekaki.OekakiDrawing
import com.github.k1rakishou.chan.features.gigglegrid.oekaki.OekakiLineBoil
import com.github.k1rakishou.chan.features.gigglegrid.oekaki.OekakiLineStabilizer
import com.github.k1rakishou.chan.features.gigglegrid.voice.VoiceRecorder
import com.github.k1rakishou.chan.ui.helper.AppResources
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridDrawingAndTextTest {
  private val extrasText by lazy {
    GigglegridPostExtrasText(AppResources(RuntimeEnvironment.getApplication())) { error("Not drawn here") }
  }
  private val poll = GigglegridPoll(
    question = "Q?",
    options = listOf(GigglegridPoll.Option(0, "A", 1), GigglegridPoll.Option(1, "B", 3)),
    totalVoters = 4,
    totalVotes = 4,
    multipleChoice = false,
    resultsVisible = true,
    resultsVisibility = "public",
    minPosts = 0,
    expiresAt = null,
    isClosed = false,
    viewerChoices = emptySet(),
    isCreator = false
  )

  @Test
  fun `emotes are separated from the text`() {
    fun insert(text: String, position: Int) = GigglegridReplyText.insertEmote(text, position, position, "laugh")

    assertEquals(GigglegridReplyText.Result("[laugh] ", 8), insert("", 0))
    assertEquals("hi [laugh] ", insert("hi", 2).text)
    assertEquals("hi [laugh] you", insert("hi you", 2).text)
    assertEquals("hi [laugh]!", insert("hi!", 2).text)
    assertEquals("([laugh] ", insert("(", 1).text)
    assertEquals("a [laugh] b", GigglegridReplyText.insertEmote("a xx b", 2, 4, "laugh").text)
  }

  @Test
  fun `votes are on their own lines`() {
    assertEquals(">>5\n+1\n", GigglegridReplyText.insertVote("", 0, 0, 5, up = true).text)
    val result = GigglegridReplyText.insertVote("hi", 2, 2, 5, up = false)
    assertEquals(GigglegridReplyText.Result("hi\n>>5\n-1\n", 10), result)
  }

  @Test
  fun `extras are replaced and never quoted`() {
    val comment = SpannableString("comment")
    val withPoll = extrasText.apply(comment, GigglegridPostExtras(poll = poll, score = 2), URL, isCatalog = false, now = 0)

    assertTrue(withPoll.startsWith("comment\n\nQ?\n\u25CB A \u2014 1 (25%)"))
    assertEquals("comment", withPoll.withoutAddedText().toString())
    assertEquals("comment", SpannableString(withPoll).withoutAddedText().toString())

    val withScore = extrasText.apply(withPoll, GigglegridPostExtras(score = 3), URL, isCatalog = false, now = 0)
    assertEquals("comment\n\n \u25B2  3  \u25BC ", withScore.toString())
    assertEquals("comment", extrasText.apply(withScore, null, URL, isCatalog = false).toString())

    val voted = extrasText.apply("comment", GigglegridPostExtras(score = 3), URL, isCatalog = false, ownVote = false)
    assertTrue(voted.toString(), voted.endsWith(" (your vote: -1)"))

    val links = (withPoll as Spanned).getSpans(0, withPoll.length, GigglegridLinkable::class.java)
    assertEquals(
      setOf(GigglegridLinkable.Action.OpenPoll, GigglegridLinkable.Action.VoteUp, GigglegridLinkable.Action.VoteDown),
      links.map { link -> link.action }.toSet()
    )
    assertEquals(3, links.toSet().size)
  }

  @Test
  fun `extras are at the top in the catalog`() {
    val result = extrasText.apply("comment", GigglegridPostExtras(poll = poll, score = 2), URL, isCatalog = true)

    assertTrue(result.endsWith("\n\ncomment"))
    assertFalse(result.contains("\u25B2"))
    assertEquals(0, (result as Spanned).getSpans(0, result.length, GigglegridLinkable::class.java).size)
  }

  @Test
  fun `only the site itself can ask for the microphone`() {
    val site = "https://chud.win/chud/thread/1".toHttpUrl()
    val audio = arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
    val video = arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)

    assertTrue(GigglegridSitePageController.isMicrophoneRequestAllowed("https://chud.win/", audio, site))
    assertFalse(GigglegridSitePageController.isMicrophoneRequestAllowed("https://chud.win/", audio + video, site))
    assertFalse(GigglegridSitePageController.isMicrophoneRequestAllowed("https://chud.win/", video, site))
    assertFalse(GigglegridSitePageController.isMicrophoneRequestAllowed("https://chud.win/", null, site))
    listOf("http://chud.win/", "https://chud.win:444/", "https://chud.win.evil.example/", "https://evil.example/", "about:blank", null)
      .forEach { origin -> assertFalse(GigglegridSitePageController.isMicrophoneRequestAllowed(origin, audio, site)) }
  }

  @Test
  fun `undo and redo`() {
    val drawing = OekakiDrawing(8, 8)
    val empty = drawing.compose()
    assertTrue(drawing.isEmpty)

    drawing.beginChange()
    drawing.drawLine(0, 0, 7, 7, OekakiDrawing.Brush(RED, size = 1, round = false))
    val line = drawing.compose()
    assertEquals(8, line.count { pixel -> pixel == RED })

    drawing.beginChange()
    drawing.drawLine(0, 0, 7, 7, OekakiDrawing.Brush(0, size = 3, round = false))
    assertArrayEquals(empty, drawing.compose())

    drawing.undo()
    assertArrayEquals(line, drawing.compose())
    drawing.undo()
    assertArrayEquals(empty, drawing.compose())
    assertFalse(drawing.canUndo)
    drawing.redo()
    assertArrayEquals(line, drawing.compose())
  }

  @Test
  fun `drawing outside of the canvas`() {
    val drawing = OekakiDrawing(8, 8)
    drawing.beginChange()
    drawing.drawLine(-100, -100, 100, 100, OekakiDrawing.Brush(RED, OekakiDrawing.MAX_BRUSH_SIZE, round = true))
    drawing.fill(50, 50, RED, OekakiDrawing.SOLID_TONE)
    assertTrue(drawing.compose().all { pixel -> pixel == RED })
  }

  @Test
  fun `fill stops at the borders`() {
    val drawing = OekakiDrawing(8, 8)
    drawing.beginChange()
    drawing.drawLine(4, 0, 4, 7, OekakiDrawing.Brush(RED, size = 1, round = false))
    drawing.beginChange()
    drawing.fill(0, 0, BLUE, OekakiDrawing.SOLID_TONE)

    val picture = drawing.compose()
    assertEquals(4 * 8, picture.count { pixel -> pixel == BLUE })
    assertEquals(OekakiDrawing.WHITE, picture[7])
  }

  @Test
  fun `layers and frames`() {
    val drawing = OekakiDrawing(8, 8)
    drawing.beginChange()
    drawing.drawLine(0, 0, 0, 0, OekakiDrawing.Brush(RED, size = 1, round = false))
    drawing.beginChange()
    drawing.moveLayer(2, 1)
    assertEquals(RED, drawing.compose()[8 + 2])

    drawing.toggleLayer(1)
    assertTrue(drawing.compose().all { pixel -> pixel == OekakiDrawing.WHITE })
    drawing.toggleLayer(1)

    drawing.addFrame(copyCurrent = true)
    drawing.clear()
    assertEquals(2, drawing.framesCount)
    assertEquals(RED, drawing.compose(0)[8 + 2])
    assertEquals(OekakiDrawing.WHITE, drawing.compose(1)[8 + 2])

    repeat(100) { drawing.addFrame(copyCurrent = false) }
    assertEquals(OekakiDrawing.MAX_FRAMES, drawing.framesCount)
    repeat(100) { drawing.deleteFrame() }
    assertEquals(1, drawing.framesCount)
  }

  @Test
  fun `gif can be decoded back`() {
    val random = Random(1)
    val noise = IntArray(320 * 240) { PALETTE[random.nextInt(PALETTE.size)] }
    val flat = IntArray(320 * 240) { RED }
    val gif = encodeGif(320, 240, listOf(noise, flat))

    val frames = decodeGif(gif)
    assertEquals(2, frames.size)
    assertArrayEquals(noise, frames[0])
    assertArrayEquals(flat, frames[1])
  }

  @Test
  fun `gif with too many colors`() {
    val frame = IntArray(320 * 200) { index -> index * 37 or (0xFF shl 24) }
    val decoded = decodeGif(encodeGif(320, 200, listOf(frame))).single()
    assertEquals(frame.size, decoded.size)
    assertTrue(decoded.toSet().size <= 256)
  }

  @Test
  fun `layer settings can be undone`() {
    val drawing = OekakiDrawing(8, 8)
    drawing.beginChange()
    drawing.fill(0, 0, 0xFF000000.toInt(), OekakiDrawing.SOLID_TONE)

    drawing.setLayerOpacity(1, 80)
    drawing.setLayerOpacity(1, 40)
    assertEquals(0xFF999999.toInt(), drawing.compose()[0])
    drawing.undo()
    assertEquals(100, drawing.layerOpacity(1))
    drawing.redo()
    assertEquals(40, drawing.layerOpacity(1))

    drawing.toggleLineBoil(1)
    assertTrue(drawing.isAnimated)
    drawing.toggleLayer(1)
    assertFalse(drawing.isAnimated)
    drawing.undo()
    drawing.undo()
    assertFalse(drawing.hasLineBoil(1))
    assertTrue(drawing.isLayerVisible(1))
    assertFalse(drawing.isAnimated)
  }

  @Test
  fun `moving lines`() {
    val drawing = OekakiDrawing(320, 240)
    drawing.beginChange()
    for (x in 0 until 320 step 8) {
      drawing.drawLine(x, 0, x, 239, OekakiDrawing.Brush(RED, size = 1, round = false))
    }
    val unmoved = drawing.compose()
    drawing.toggleLineBoil(1)

    val phases = List(OekakiLineBoil.PHASES_COUNT) { phase -> drawing.compose(boilPhase = phase).toList() }
    assertEquals(OekakiLineBoil.PHASES_COUNT, phases.toSet().size)
    assertFalse(unmoved.toList() in phases)
    assertArrayEquals(unmoved, drawing.compose(boilPhase = 1, unmovedLayer = 1))

    val frames = OekakiController.createGifFrames(drawing, fps = 10)
    assertEquals(listOf(22, 22, 22), frames.map { frame -> frame.delayCentiseconds })
    drawing.addFrame(copyCurrent = false)
    assertEquals(listOf(3, 3, 3, 10), OekakiController.createGifFrames(drawing, fps = 10).map { frame -> frame.delayCentiseconds })
  }

  @Test
  fun `stabilized line follows the finger`() {
    val stabilizer = OekakiLineStabilizer(strength = 2, startX = 0f, startY = 0f)
    stabilizer.moveTo(8f, 4f)
    assertEquals(4f to 2f, stabilizer.x to stabilizer.y)

    var parts = 0
    stabilizer.finish { parts++ }
    assertEquals(3, parts)
    assertEquals(7.5f to 3.75f, stabilizer.x to stabilizer.y)

    val disabled = OekakiLineStabilizer(strength = 1, startX = 0f, startY = 0f)
    disabled.moveTo(8f, 4f)
    assertEquals(8f to 4f, disabled.x to disabled.y)
  }

  @Test
  fun `gif is scaled`() {
    val gif = encodeGif(2, 1, listOf(intArrayOf(RED, BLUE)), scale = 2)
    assertArrayEquals(intArrayOf(RED, RED, BLUE, BLUE, RED, RED, BLUE, BLUE), decodeGif(gif).single())
  }

  private fun encodeGif(width: Int, height: Int, frames: List<IntArray>, scale: Int = 1): ByteArray {
    val output = ByteArrayOutputStream()
    GifEncoder.encode(width, height, frames.map { frame -> GifEncoder.Frame(10) { frame } }, output, scale)
    return output.toByteArray()
  }

  private fun decodeGif(gif: ByteArray): List<IntArray> {
    val buffer = ByteBuffer.wrap(gif).order(ByteOrder.LITTLE_ENDIAN)
    fun byte() = buffer.get().toInt() and 0xFF
    fun blocks(): ByteArray {
      var result = ByteArray(0)
      while (true) {
        val block = ByteArray(byte())
        if (block.isEmpty()) {
          return result
        }
        buffer.get(block)
        result += block
      }
    }

    assertEquals("GIF89a", String(ByteArray(6).also { buffer.get(it) }))
    val size = buffer.getShort() * buffer.getShort()
    buffer.position(buffer.position() + 3)
    val palette = IntArray(256) { (0xFF shl 24) or (byte() shl 16) or (byte() shl 8) or byte() }
    val frames = mutableListOf<IntArray>()

    while (true) {
      when (byte()) {
        0x21 -> {
          byte()
          blocks()
        }
        0x2C -> {
          buffer.position(buffer.position() + 9)
          val minCodeSize = byte()
          frames += decodeLzw(blocks(), minCodeSize, size).map { index -> palette[index] }.toIntArray()
        }
        0x3B -> {
          assertFalse(buffer.hasRemaining())
          return frames
        }
        else -> error("Unknown block")
      }
    }
  }

  private fun decodeLzw(data: ByteArray, minCodeSize: Int, size: Int): List<Int> {
    val clearCode = 1 shl minCodeSize
    val result = ArrayList<Int>(size)
    val codes = ArrayList<List<Int>>()
    var codeSize = minCodeSize + 1
    var previous: List<Int>? = null
    var bitPosition = 0

    while (true) {
      var code = 0
      repeat(codeSize) { bit ->
        code = code or (((data[bitPosition / 8].toInt() shr (bitPosition % 8)) and 1) shl bit)
        bitPosition++
      }

      if (code == clearCode) {
        codes.clear()
        repeat(clearCode + 2) { index -> codes += listOf(index) }
        codeSize = minCodeSize + 1
        previous = null
        continue
      }
      if (code == clearCode + 1) {
        return result
      }

      val prefix = previous
      val current = if (code < codes.size) codes[code] else prefix!! + prefix.first()
      if (prefix != null && codes.size < 4096) {
        codes += prefix + current.first()
      }
      if (codes.size == (1 shl codeSize) && codeSize < 12) {
        codeSize++
      }

      result += current
      previous = current
    }
  }

  @Test
  fun `voice recordings`() {
    assertEquals(120, VoiceRecorder.maxSeconds(20_971_520))
    assertEquals(18, VoiceRecorder.maxSeconds(1_000_000))
    assertEquals(5, VoiceRecorder.maxSeconds(0))

    val header = ByteBuffer.wrap(VoiceRecorder.wavHeader(1000)).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(44, header.capacity())
    assertEquals(1036, header.getInt(4))
    assertEquals(1, header.getShort(22).toInt())
    assertEquals(24_000, header.getInt(24))
    assertEquals(48_000, header.getInt(28))
    assertEquals(16, header.getShort(34).toInt())
    assertEquals(1000, header.getInt(40))

    assertEquals(0f, VoiceRecorder.volumeOf(ByteArray(10), 10))
    assertEquals(1f, VoiceRecorder.volumeOf(byteArrayOf(0, 0, 0, 0x80.toByte()), 4))
    assertEquals(0.5f, VoiceRecorder.volumeOf(byteArrayOf(0, 0x40, 1), 3))
  }

  companion object {
    private const val URL = "https://chud.win/chud/thread/1#p1"
    private const val RED = 0xFFFF0000.toInt()
    private const val BLUE = 0xFF0000FF.toInt()
    private val PALETTE = listOf(RED, BLUE, 0xFF00FF00.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt())
  }
}
