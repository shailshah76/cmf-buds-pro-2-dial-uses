package com.reeldial.app

/**
 * Works out which names on Instagram's screen mean that comments are open: comment-related ones
 * that weren't there while just the reel was showing. Names are of screen parts, never text.
 */
class CommentSigns {
    /** Names that were on the screen when comments were last found open. Best one first. */
    @Volatile var known = emptyList<String>()

    private val onReel = HashSet<String>()

    @Synchronized fun onReel(names: Set<String>) {
        onReel += names
        known = known - names
    }

    @Synchronized fun pick(names: Set<String>): List<String> = (names - onReel)
        .filter { name -> PARTS.any { it in name.substringAfter('/') } }
        .sortedBy { name -> PARTS.indexOfFirst { it in name.substringAfter('/') } }
        .take(3)

    private companion object {
        /** The box for writing a comment stays put however the comments scroll, so it goes first. */
        val PARTS = listOf("comment_thread_edittext", "comment_composer", "comment_thread", "comments_", "comment_list", "row_comment")
    }
}
