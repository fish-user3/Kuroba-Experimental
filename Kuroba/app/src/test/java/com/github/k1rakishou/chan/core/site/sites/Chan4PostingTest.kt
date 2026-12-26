package com.github.k1rakishou.chan.core.site.sites

import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.core.site.sites.chan4.Chan4ReplyCall
import com.github.k1rakishou.chan.core.site.sites.chan4.Chan4SiteSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Chan4PostingTest {

  @Test
  fun `blocked ip range is not a ban`() {
    val blocked = listOf(
      "Error: Posting from your IP range has been blocked due to abuse",
      "Posting from your IP range has been temporarily blocked due to abuse [More Info]. " +
        "Please verify your e-mail address or try again later."
    )

    blocked.forEach { message ->
      assertEquals(ReplyResponse.BanInfo.IpRangeBlocked, Chan4ReplyCall.banInfoFromErrorMessage(message))
    }

    assertEquals(ReplyResponse.BanInfo.Banned, Chan4ReplyCall.banInfoFromErrorMessage("Error: You are banned ;_;"))
    assertEquals(ReplyResponse.BanInfo.Warned, Chan4ReplyCall.banInfoFromErrorMessage("Error: You were warned"))
    assertNull(Chan4ReplyCall.banInfoFromErrorMessage("Error: Duplicate file exists"))
  }

  @Test
  fun `posting cookie is kept unless the site removes it`() {
    fun value(vararg headers: String) = Chan4SiteSettings.parsePostingCookie(headers.toList())?.value

    assertEquals("b", value("__cf_bm=x; path=/", "4chan_pass=a; path=/", "4chan_pass=b; Max-Age=600; path=/; secure"))
    assertNull(value("__cf_bm=x; path=/", "4chan_passx=a"))
    assertNull(value("4chan_pass=deleted; expires=Thu, 01-Jan-1970 00:00:01 GMT"))
    assertNull(value("4chan_pass=a; expires=Thu, 01-Jan-1970 00:00:01 GMT"))
    assertNull(value("4chan_pass=; path=/"))
    assertNull(value("4chan_pass=\u00e4bc; path=/"))
    assertNull(value("4chan_pass=a b; path=/"))
  }
}
