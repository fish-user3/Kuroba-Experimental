package com.github.k1rakishou.chan.features.embed

import android.text.SpannableStringBuilder
import android.text.Spanned

/**
 * Marks text that the app has added to a comment. It must not get into quotes and copied text.
 * */
open class AddedTextSpan

fun CharSequence.withoutAddedText(type: Class<out AddedTextSpan> = AddedTextSpan::class.java): CharSequence {
  val spans = (this as? Spanned)?.getSpans(0, length, type)
  if (spans.isNullOrEmpty()) {
    return this
  }

  val builder = SpannableStringBuilder(this)
  spans.forEach { span ->
    builder.delete(builder.getSpanStart(span), builder.getSpanEnd(span))
    builder.removeSpan(span)
  }
  return builder
}
