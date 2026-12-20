package com.example.screengrab

/** Marks the border between separate pieces of text that sit on the same screen row. */
object Seg {
    const val SEP = '\u001F'
}

/** What is left of one raw row after the ignore list is applied, and what was taken out. */
class Stripped(val text: String, val removed: List<String>)

/**
 * Lines (ads, buttons) that are not saved. Matching is case-insensitive.
 * Recording never uses this to drop anything: it only runs when a session is saved,
 * and anything the user marked as real text (the keep list) is never removed.
 */
object Junk {

    fun parse(s: String): List<String> =
        s.split('\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /** The user's list while the service is running, otherwise the defaults. */
    fun words(): List<String> {
        val c = CaptureService.instance
        return parse(if (c != null) Prefs.junk(c) else Prefs.DEFAULT_JUNK)
    }

    // Gift buttons and prices that float over the story: "Flower", "Like", "Free", "₦200.00".
    private val builtin = setOf("flower", "like", "free", "gift", "gifts", "coffee", "champagne", "luxury car")
    private val price = Regex("""^[₦$€£]\s?[\d,.]+$""")

    /**
     * A line is junk if it equals a phrase, or it is basically that phrase (the phrase is 12+ characters
     * and the line is at most 25 characters longer). Longer text that merely mentions a phrase is story
     * text and is kept.
     */
    fun isJunk(line: String, words: List<String>, keep: Set<String> = emptySet()): Boolean {
        val t = line.trim().lowercase()
        if (t.isEmpty()) return true
        if (t in keep) return false
        if (t in builtin || price.matches(t)) return true
        for (w in words) {
            if (t == w) return true
            if (w.length >= 12 && t.length <= w.length + 25 && t.contains(w)) return true
        }
        return false
    }

    /** Takes the ad pieces out of one raw row. Gap markers pass through untouched. */
    fun strip(row: String, words: List<String>, keep: Set<String>): Stripped {
        if (row == Merger.GAP) return Stripped(row, emptyList())
        val kept = ArrayList<String>()
        val removed = ArrayList<String>()
        for (seg in row.split(Seg.SEP)) {
            if (seg.isBlank()) continue
            if (isJunk(seg, words, keep)) removed.add(seg.trim()) else kept.add(seg.trim())
        }
        return Stripped(kept.joinToString(" "), removed)
    }
}

/**
 * Turns raw captured chunks into readable paragraphs:
 *  - " , " (a line wrap some sites insert) becomes a plain space
 *  - ".," "!," "?," and a closing quote followed by a comma mark a paragraph break
 *  - a chunk that stops in the middle of a sentence is joined to the next one
 *  - [...] gap markers are dropped (they are mostly ad breaks); the count goes in the md header
 */
object Cleaner {

    const val CUT = "[possible cut: the end of the chapter above may be missing]"

    private val wrap = Regex(" , ")
    private val para = Regex("""([.!?]["”’]?), """)
    private val chapter = Regex("""^Chapter \d+\b""")

    private fun endsSentence(s: String): Boolean {
        val t = s.trimEnd()
        if (t.isEmpty()) return true
        val c = t[t.length - 1]
        return c == '.' || c == '!' || c == '?' || c == '"' || c == '”' ||
            c == '’' || c == '…' || c == ':' || c == ']' || c == '*'
    }

    fun clean(chunks: List<String>): List<String> {
        val out = ArrayList<String>()
        var open = false
        for (chunk in chunks) {
            if (chunk == Merger.GAP) continue
            var s = wrap.replace(chunk, " ")
            s = para.replace(s, "\$1\n")
            val parts = s.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            for ((i, p) in parts.withIndex()) {
                if (i == 0 && open && out.isNotEmpty() && !chapter.containsMatchIn(p)) {
                    out[out.size - 1] = out[out.size - 1] + " " + p
                } else {
                    // A new chapter starts while the last sentence was unfinished: text was missed.
                    if (i == 0 && open && out.isNotEmpty()) out.add(CUT)
                    out.add(p)
                }
            }
            if (parts.isNotEmpty()) open = !endsSentence(out[out.size - 1])
        }
        return out
    }
}
