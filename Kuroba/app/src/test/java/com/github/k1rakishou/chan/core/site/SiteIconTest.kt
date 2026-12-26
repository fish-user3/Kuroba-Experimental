package com.github.k1rakishou.chan.core.site

import android.graphics.drawable.BitmapDrawable
import com.github.k1rakishou.chan.core.image.ImageLoaderDeprecated
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.mockito.Mockito.mock

class SiteIconTest {
  private val imageLoader = mock(ImageLoaderDeprecated::class.java)

  // Epoxy throws an ImmutableModelException when the hash code of a model changes
  @Test
  fun `loading of the icon must not change its hash code`() {
    val icon = icon("https://lainchan.org/favicon.ico")
    val hashCode = icon.hashCode()

    icon.drawable = mock(BitmapDrawable::class.java)

    assertEquals(hashCode, icon.hashCode())
    assertEquals(icon("https://lainchan.org/favicon.ico"), icon)
  }

  @Test
  fun `different icons are not equal`() {
    assertNotEquals(icon("https://lainchan.org/favicon.ico"), icon("https://soyjak.st/favicon.ico"))
  }

  private fun icon(url: String): SiteIcon {
    return SiteIcon.fromFavicon(imageLoader, url.toHttpUrl())
  }
}
