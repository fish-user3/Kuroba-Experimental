package com.github.k1rakishou.chan.features.embed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkEmbedTest {
  @Test
  fun `links to youtube videos`() {
    val id = "dQw4w9WgXcQ"

    listOf(
      "https://youtu.be/$id",
      "https://www.youtube.com/watch?app=desktop&v=$id&list=PL1",
      "http://m.youtube.com/watch?v=$id#a",
      "https://youtube.com/shorts/$id?feature=share",
      "https://www.youtube.com/live/$id",
      "https://www.youtube-nocookie.com/embed/$id"
    ).forEach { link -> assertEquals(link, LinkEmbed.Youtube(id, startSec = 0), LinkEmbed.of(link)) }

    assertEquals(LinkEmbed.Youtube(id, 62), LinkEmbed.of("https://youtu.be/$id?t=62"))
    assertEquals(LinkEmbed.Youtube(id, 3723), LinkEmbed.of("https://youtu.be/$id?t=1h2m3s"))
    assertEquals(LinkEmbed.Youtube(id, 0), LinkEmbed.of("https://youtu.be/$id?t=');alert(1)"))
  }

  @Test
  fun `links that are not embedded`() {
    listOf(
      "https://www.youtube.com/@channel",
      "https://www.youtube.com/playlist?list=PL1",
      "https://www.youtube.com/watch?v=');alert(1);//",
      "https://youtube.com.example.org/watch?v=dQw4w9WgXcQ",
      "https://youtu.be/",
      "https://catbox.moe/c/abcdef",
      "https://files.catbox.moe/abcdef.zip",
      "https://files.catbox.moe.example.org/abcdef.png",
      "javascript:alert(1)",
      ""
    ).forEach { link -> assertNull(link, LinkEmbed.of(link)) }
  }

  @Test
  fun `links to files of catbox`() {
    assertEquals("https://files.catbox.moe/abcdef.PNG", LinkEmbed.of("http://files.catbox.moe/abcdef.PNG")?.previewUrl.toString())
    assertEquals(false, LinkEmbed.of("https://litter.catbox.moe/abcdef.jpg")?.isPlayable)
    assertEquals(LinkEmbed.Catbox(previewUrl = null), LinkEmbed.of("https://files.catbox.moe/abcdef.mp4"))
  }
}
