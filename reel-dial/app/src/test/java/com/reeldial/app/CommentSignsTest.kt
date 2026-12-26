package com.reeldial.app

import org.junit.Assert.assertEquals
import org.junit.Test

class CommentSignsTest {
    private fun ids(vararg names: String) = names.map { "com.instagram.android:id/$it" }.toSet()

    @Test fun `the comment box is the best sign`() {
        val signs = CommentSigns()
        signs.onReel(ids("comment_button", "comment_count", "scrubber"))
        val open = ids("comment_button", "row_comment_textview_comment", "layout_comment_thread_edittext_multiline", "follow_button")
        assertEquals(ids("layout_comment_thread_edittext_multiline", "row_comment_textview_comment").toList(), signs.pick(open))
    }

    @Test fun `anything seen on the reel itself is no sign`() {
        val signs = CommentSigns()
        signs.known = ids("comment_composer_bar", "row_comment_textview_comment").toList()
        signs.onReel(ids("comment_composer_bar"))
        assertEquals(ids("row_comment_textview_comment").toList(), signs.known)
        assertEquals(emptyList<String>(), signs.pick(ids("comment_composer_bar", "comment_button")))
    }
}
