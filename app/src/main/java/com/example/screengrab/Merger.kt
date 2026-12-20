package com.example.screengrab

/**
 * One row of text on the screen.
 *  - raw: everything that was on the row (several pieces of text are joined with Seg.SEP). Nothing is removed.
 *  - key: the same row with ad pieces left out. It is ONLY used to compare rows (smart resume),
 *    never to decide what gets saved. An empty key means the whole row is an ad or a button.
 *  - extra: ad-only rows that sat right after this row. They stay in the raw record.
 */
class Row(val key: String, val raw: String) {
    val extra = ArrayList<String>()
}

/**
 * Smart resume logic. Every screen snapshot is a list of rows (top to bottom).
 * add() works out which rows are already saved (the screen overlaps the end of what
 * we have, because the user scrolled a little) and appends only the new ones.
 *
 * 1. Longest "end of saved text == start of this screen" overlap wins (normal scrolling).
 * 2. Otherwise find an anchor row (fixed headers, partial overlaps) and append what follows it.
 * 3. No overlap at all (fast fling, jumped content): append everything after a [...] gap marker.
 *
 * Rows are compared by key, so an ad that appears or disappears between two snapshots never
 * breaks the overlap. Ad-only rows are carried along inside the row before them.
 */
class Merger(private val window: Int = 400) {

    companion object {
        const val GAP = "[...]"
    }

    val rows = ArrayList<Row>()

    // Ad-only rows that appeared before any real row.
    private val head = ArrayList<String>()

    // Long rows already saved (prose never repeats a 60+ character line).
    private val seen = HashSet<String>()

    val size: Int get() = rows.size

    private fun isLong(s: String) = s.length >= 60

    /** Every raw line in order: each row, then the ad-only rows that followed it. */
    fun rawLines(): List<String> {
        val out = ArrayList<String>(rows.size + head.size + 16)
        out.addAll(head)
        for (r in rows) {
            out.add(r.raw)
            out.addAll(r.extra)
        }
        return out
    }

    private fun recentHas(s: String): Boolean {
        var i = maxOf(0, rows.size - 30)
        while (i < rows.size) {
            if (rows[i].raw == s || s in rows[i].extra) return true
            i++
        }
        return false
    }

    private fun addExtras(into: Row, more: List<String>) {
        for (e in more) {
            if (e != into.raw && e !in into.extra) into.extra.add(e)
        }
    }

    private fun append(rest: List<Row>): Int {
        var r = rest
        var added = 0
        // A row that was cut off at the edge last time and is complete now: replace it.
        if (r.isNotEmpty() && rows.isNotEmpty()) {
            val last = rows[rows.size - 1]
            val first = r[0]
            if (last.key.length >= 20 && first.key.length > last.key.length && first.key.startsWith(last.key)) {
                addExtras(first, last.extra)
                rows[rows.size - 1] = first
                if (isLong(first.key)) seen.add(first.key)
                r = r.drop(1)
                added++
            }
        }
        val fresh = ArrayList<Row>()
        for (s in r) {
            if (isLong(s.key) && !seen.add(s.key)) continue
            fresh.add(s)
        }
        rows.addAll(fresh)
        return added + fresh.size
    }

    private fun tailEquals(cur: List<Row>, k: Int): Boolean {
        val n = rows.size
        for (i in 0 until k) {
            if (rows[n - k + i].key != cur[i].key) return false
        }
        return true
    }

    private fun anchorOk(cur: List<Row>, a: Int, p: Int, from: Int): Boolean {
        var r = 0
        while (a - r >= 0 && p - r >= from && cur[a - r].key == rows[p - r].key) r++
        if (r >= 2) return true
        val s = cur[a].key
        if (s.length < 25) return false
        var count = 0
        for (i in from until rows.size) {
            if (rows[i].key == s) count++
        }
        return count == 1
    }

    /** Returns how many rows were added. */
    fun add(snapshot: List<Row>): Int {
        // Ad-only rows do not take part in matching. They ride along with the row before them.
        val cur = ArrayList<Row>()
        val lead = ArrayList<String>()
        for (r in snapshot) {
            if (r.key.isEmpty()) {
                if (cur.isEmpty()) lead.add(r.raw) else cur[cur.size - 1].extra.add(r.raw)
            } else {
                cur.add(r)
            }
        }
        if (lead.isNotEmpty()) {
            if (rows.isEmpty()) {
                for (e in lead) if (e !in head) head.add(e)
            } else {
                for (e in lead) if (!recentHas(e)) rows[rows.size - 1].extra.add(e)
            }
        }
        if (cur.isEmpty()) return 0
        if (rows.isEmpty()) {
            return append(cur)
        }
        val n = rows.size

        // 1) overlap between the end of saved text and the start of the screen
        var k = minOf(cur.size, n)
        while (k >= 1) {
            if (tailEquals(cur, k) && (k >= 2 || k == cur.size || cur[0].key.length >= 12)) {
                for (i in 0 until k) addExtras(rows[n - k + i], cur[i].extra)
                return append(cur.subList(k, cur.size))
            }
            k--
        }

        // 2) anchor search, from the bottom of the screen upwards
        val from = maxOf(0, n - window)
        var a = cur.size - 1
        while (a >= 0) {
            var p = n - 1
            while (p >= from) {
                if (rows[p].key == cur[a].key && anchorOk(cur, a, p, from)) {
                    addExtras(rows[p], cur[a].extra)
                    var j = 0
                    while (a + 1 + j < cur.size && p + 1 + j < n && cur[a + 1 + j].key == rows[p + 1 + j].key) {
                        addExtras(rows[p + 1 + j], cur[a + 1 + j].extra)
                        j++
                    }
                    return append(cur.subList(a + 1 + j, cur.size))
                }
                p--
            }
            a--
        }

        // 3) nothing lines up. Long rows we already have are skipped (re-scrolled or an ad broke the overlap).
        val fresh = cur.filter { !(isLong(it.key) && it.key in seen) }
        if (fresh.isEmpty()) return 0
        // Only mark a gap when none of this screen was seen before.
        if (fresh.size == cur.size) rows.add(Row(GAP, GAP))
        return append(fresh) + 1
    }
}
