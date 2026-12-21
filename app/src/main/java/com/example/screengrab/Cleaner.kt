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
    private val builtin = setOf(
        "flower", "like", "free", "gift", "gifts", "coffee", "champagne", "luxury car",
        // Reader-app furniture that sits between chapters (seen in NovelUp).
        "empty image", "please reload and try again", "something went wrong", "reload",
        "cover image", "chapter comments", "author",
        "thanks for your support, it motivates me to keep writing."
    )
    private val price = Regex("""^[₦$€£]\s?[\d,.]+$""")

    // A lone number or a lone capital letter on its own row is a counter or an icon label ("6", "T"), not story.
    private val stray = Regex("""^(\d{1,3}|[A-Z])$""")

    private fun hasLetter(t: String): Boolean = t.any { it.isLetter() }

    private fun trimEdge(t: String): String = t.trim().trim(',', ';', ':', '-', '|', '/').trim()

    /**
     * Cuts ad text out of one piece of text and keeps everything else.
     *  - a piece that is exactly an ignore phrase (or a gift button or a price) goes completely;
     *  - a phrase of 12+ characters stuck to the START or END of a piece is cut out alone, so a real
     *    story line that has promo text attached to it keeps its story words;
     *  - what is left over is dropped only if it has no letters at all (a stray "12" or "(3)");
     *  - a phrase in the MIDDLE of a sentence is never touched.
     */
    fun scrub(piece: String, words: List<String>, keep: Set<String>): Stripped {
        var t = piece.trim()
        if (t.isEmpty()) return Stripped("", emptyList())
        if (t.lowercase() in keep) return Stripped(t, emptyList())
        val removed = ArrayList<String>()
        var changed = true
        var guard = 0
        while (changed && t.isNotEmpty() && guard < 8) {
            changed = false
            guard++
            val low = t.lowercase()
            if (low in builtin || price.matches(low) || stray.matches(t)) {
                removed.add(t)
                t = ""
                break
            }
            for (w in words) {
                if (low == w) {
                    removed.add(t)
                    t = ""
                    changed = true
                    break
                }
                if (w.length < 12 || t.length <= w.length) continue
                if (t.regionMatches(0, w, 0, w.length, ignoreCase = true)) {
                    removed.add(t.substring(0, w.length))
                    t = trimEdge(t.substring(w.length))
                    changed = true
                    break
                }
                val at = t.length - w.length
                if (t.regionMatches(at, w, 0, w.length, ignoreCase = true)) {
                    removed.add(t.substring(at))
                    t = trimEdge(t.substring(0, at))
                    changed = true
                    break
                }
            }
        }
        if (t.isNotEmpty() && !hasLetter(t) && removed.isNotEmpty()) {
            removed.add(t)
            t = ""
        }
        return Stripped(t, removed)
    }

    /** True if nothing real is left of this piece once the ignore list is applied. */
    fun isJunk(line: String, words: List<String>, keep: Set<String> = emptySet()): Boolean =
        scrub(line, words, keep).text.isEmpty()

    /** Takes the ad text out of one raw row. Gap markers pass through untouched. */
    fun strip(row: String, words: List<String>, keep: Set<String>): Stripped {
        if (row == Merger.GAP) return Stripped(row, emptyList())
        val kept = ArrayList<String>()
        val removed = ArrayList<String>()
        for (seg in row.split(Seg.SEP)) {
            if (seg.isBlank()) continue
            val st = scrub(seg, words, keep)
            if (st.text.isNotEmpty()) kept.add(st.text)
            removed.addAll(st.removed)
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

    /**
     * A short run of Capitalised Words ("Ice pop The Beauty Hunter: Hidden Power Unleashed") is an author name or a
     * book title left over from the reader app, not a sentence that was cut off, so it must not raise the cut marker.
     */
    private fun looksLikeLabel(s: String): Boolean {
        val words = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 12) return false
        val caps = words.count { it[0].isUpperCase() || it[0].isDigit() }
        return caps * 10 >= words.size * 7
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
            if (parts.isNotEmpty()) {
                val last = out[out.size - 1]
                open = !endsSentence(last) && !looksLikeLabel(last)
            }
        }
        return out
    }
}
