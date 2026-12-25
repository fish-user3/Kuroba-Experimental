package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.SiteRegistry
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridApi
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridEndpoints
import com.github.k1rakishou.chan.core.site.sites.vichan.soyjakst.SoyjakSt
import com.github.k1rakishou.common.AppConstants
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.post.ChanPostImageBuilder
import com.github.k1rakishou.model.data.post.ChanPostImageType
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import com.github.k1rakishou.model.data.post.ChanPostBuilder
import com.google.gson.stream.JsonReader
import com.nhaarman.mockitokotlin2.doReturn
import com.nhaarman.mockitokotlin2.mock
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.StringReader

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridSiteTest {
  private val site = mock<CommonSite> { on { currentDomain } doReturn "https://chud.win".toHttpUrl() }
  private val endpoints = GigglegridEndpoints(site)
  private val board = BoardDescriptor.create("Chud.win", "chud")
  private val file = SiteEndpoints.makeArgument("tim", "1797103423001236", "ext", "mp4")

  @Test
  fun `endpoints match the urls used by the site`() {
    val thread = ChanDescriptor.ThreadDescriptor.create(board, 749812L)
    val json = SiteEndpoints.ContentType.Json

    assertEquals("https://chud.win/boards.json", endpoints.boards().toString())
    assertEquals("https://chud.win/chud/catalog.json", endpoints.catalog(board, json).toString())
    assertEquals("https://chud.win/chud/thread/749812.json", endpoints.thread(thread, json, false).toString())
    assertEquals("https://chud.win/chud/1797103423001236.mp4", endpoints.imageUrl(board, file).toString())
    assertEquals(
      "https://chud.win/chud/1797103423001236s.jpg",
      endpoints.thumbnailUrl(board, false, -1, file).toString()
    )
    assertEquals(
      "https://chud.win/flags/country/no.png",
      endpoints.icon("country", SiteEndpoints.makeArgument("country_code", "NO")).toString()
    )
  }

  @Test
  fun `spoiler thumbnail does not reveal the image`() {
    assertEquals(AppConstants.INLINED_IMAGE_THUMBNAIL_URL, endpoints.thumbnailUrl(board, true, -1, file))
  }

  @Test
  fun `vrils are added as icons except the country which is sent separately`() {
    val json = """[
      {"slug":"no","label":"Norway","kind":"geo","image_url":"/flags/country/no.png"},
      {"slug":"us_nd","label":"North Dakota","kind":"geo","image_url":"/flags/state/us/nd.png"},
      {"slug":"pepe","label":"Pepe","kind":"standard","image_url":"/vril/5b7d"}
    ]"""
    val builder = ChanPostBuilder()

    TestApi(site).readKey("vrils", JsonReader(StringReader(json)), builder, endpoints)

    assertEquals(
      listOf("https://chud.win/flags/state/us/nd.png" to "North Dakota", "https://chud.win/vril/5b7d" to "Pepe"),
      builder.httpIcons.map { icon -> icon.iconUrl.toString() to icon.iconName }
    )
  }

  @Test
  fun `vril icons from other hosts are ignored`() {
    val json = """[
      {"label":"a","image_url":"https://evil.example/ip.png"},
      {"label":"b","image_url":"//evil.example/ip.png"},
      {"label":"c","image_url":"http://chud.win/plain.png"},
      {"label":"d","image_url":"javascript:alert(1)"},
      {"label":"e","image_url":"file:///data/data/x"}
    ]"""
    val builder = ChanPostBuilder()

    TestApi(site).readKey("vrils", JsonReader(StringReader(json)), builder, endpoints)

    assertTrue(builder.httpIcons.isEmpty())
  }

  @Test
  fun `new sites are registered`() {
    listOf("Soyjak.st", "Boymoder.win", "Chud.win").forEach { siteName ->
      assertTrue(siteName, SiteRegistry.SITE_CLASSES_MAP.containsKey(SiteDescriptor.create(siteName)))
    }
  }

  @Test
  fun `soyjak st does not trust the abandoned soyjak party domain`() {
    val soyjakSt = mock<SoyjakSt> { on { currentDomain } doReturn "https://soyjak.st".toHttpUrl() }
    val urlHandler = SoyjakSt.SoyjakStUrlHandler(soyjakSt)

    assertTrue(urlHandler.respondsTo("https://soyjak.st/soy/thread/1.html".toHttpUrl()))
    assertFalse(urlHandler.respondsTo("https://soyjak.party/soy/thread/1.html".toHttpUrl()))
  }

  private class TestApi(site: CommonSite) : GigglegridApi(site) {
    fun readKey(name: String, reader: JsonReader, builder: ChanPostBuilder, endpoints: SiteEndpoints) {
      otherPostKey(name, reader, builder, null, endpoints)
    }
  }

  @Test
  fun `soyjak st thumbnail names`() {
    val soyjakSt = mock<SoyjakSt> { on { currentDomain } doReturn "https://soyjak.st".toHttpUrl() }
    val endpoints = SoyjakSt.SoyjakStEndpoints(soyjakSt)
    val board = BoardDescriptor.create("Soyjak.st", "soy")
    fun url(thumbnail: String) = endpoints
      .thumbnailUrl(board, false, -1, mapOf("tim" to "1a", "ext" to "png", "thumb" to thumbnail))
      .toString()

    assertEquals("https://soyjak.st/soy/thumb/1a-0.webp", url("1a-0.webp"))
    listOf("", "spoiler", "../../x.webp", "https://example.com/x.webp").forEach { name ->
      assertEquals("https://soyjak.st/soy/thumb/1a.png", url(name))
    }
  }

  @Test
  fun `types of attached files`() {
    listOf("mov", "MOV", "mp4", "webm", "opus").forEach { extension ->
      assertEquals(ChanPostImageType.MOVIE, ChanPostImageBuilder.getImageType(extension))
    }
    assertEquals(ChanPostImageType.OTHER, ChanPostImageBuilder.getImageType("txt"))
    assertEquals(ChanPostImageType.STATIC, ChanPostImageBuilder.getImageType("png"))
  }
}
