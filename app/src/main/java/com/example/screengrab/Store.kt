package com.example.screengrab

import android.content.Context
import android.graphics.Rect
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("screengrab", Context.MODE_PRIVATE)

    fun isMd(c: Context): Boolean = p(c).getString("fmt", "md") == "md"
    fun setMd(c: Context, v: Boolean) {
        p(c).edit().putString("fmt", if (v) "md" else "txt").apply()
    }

    /** true = the user scrolls UP (older content appears on top), e.g. chat history. */
    fun isUp(c: Context): Boolean = p(c).getBoolean("up", false)
    fun setUp(c: Context, v: Boolean) {
        p(c).edit().putBoolean("up", v).apply()
    }

    const val DEFAULT_JUNK = "leave a comment\nleave a comment image\nuser gifts ranking\nlocal ad\n" +
        "ad-free for 30 mins\nconnect now\nconnect to keep reading\n" +
        "once connected, you can download this novel\nread legit, support authors with ads.\nimage"

    /** Tidy the saved text: fix stray commas, join split sentences, drop ad lines. */
    fun clean(c: Context): Boolean = p(c).getBoolean("clean", true)
    fun setClean(c: Context, v: Boolean) {
        p(c).edit().putBoolean("clean", v).apply()
    }

    /** One phrase per line; lines that match are never saved. */
    fun junk(c: Context): String = p(c).getString("junk", DEFAULT_JUNK) ?: DEFAULT_JUNK
    fun setJunk(c: Context, v: String) {
        p(c).edit().putString("junk", v).apply()
    }

    /** Lines the user restored from the removed list (real text that looked like an ad). Lowercase, one per line. */
    fun keep(c: Context): Set<String> =
        (p(c).getString("keep", "") ?: "").split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    fun addKeep(c: Context, items: Collection<String>) {
        val all = LinkedHashSet<String>(keep(c))
        for (i in items) {
            val t = i.trim().lowercase()
            if (t.isNotEmpty()) all.add(t)
        }
        p(c).edit().putString("keep", all.joinToString("\n")).apply()
    }

    fun controls(c: Context): Boolean = p(c).getBoolean("controls", true)
    fun setControls(c: Context, v: Boolean) {
        p(c).edit().putBoolean("controls", v).apply()
    }

    fun loadRegion(c: Context): Rect? {
        val s = p(c)
        if (!s.contains("rl")) return null
        return Rect(s.getInt("rl", 0), s.getInt("rt", 0), s.getInt("rr", 0), s.getInt("rb", 0))
    }

    fun saveRegion(c: Context, r: Rect?) {
        val e = p(c).edit()
        if (r == null) {
            e.remove("rl").remove("rt").remove("rr").remove("rb")
        } else {
            e.putInt("rl", r.left).putInt("rt", r.top).putInt("rr", r.right).putInt("rb", r.bottom)
        }
        e.apply()
    }
}

object SessionStore {

    private const val NL = '\u2028'

    fun dir(c: Context): File {
        val d = File(c.filesDir, "sessions")
        if (!d.exists()) d.mkdirs()
        return d
    }

    /** Finished sessions (the tidy .md/.txt files). The .raw files next to them are not listed. */
    fun list(c: Context): List<File> =
        (dir(c).listFiles() ?: emptyArray<File>())
            .filter { it.isFile && (it.extension == "md" || it.extension == "txt") }
            .sortedByDescending { it.lastModified() }

    /** The untouched recording that a finished session was made from. */
    fun rawFor(f: File): File = File(f.parentFile, f.nameWithoutExtension + ".raw")

    /**
     * Writes one finished session. Everything captured goes into a .raw file first, untouched.
     * The tidy file is then made from it with the ignore list applied.
     * Returns the tidy file, or null if nothing was captured.
     */
    fun save(
        c: Context,
        lines: List<String>,
        apps: Collection<String>,
        startedAt: Long,
        md: Boolean,
        skipped: List<Pair<String, String>> = emptyList()
    ): File? {
        if (lines.isEmpty()) return null
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startedAt))
        var base = "capture_$stamp"
        var i = 2
        while (File(dir(c), "$base.raw").exists()) {
            base = "capture_${stamp}_$i"
            i++
        }
        val secs = ((System.currentTimeMillis() - startedAt) / 1000).coerceAtLeast(0)
        val raw = File(dir(c), "$base.raw")
        val sb = StringBuilder()
        sb.append("#raw|").append(startedAt).append('|').append(secs).append('|')
            .append(apps.joinToString(";")).append('\n')
        for (l in lines) {
            sb.append(l.replace('\r', ' ').replace('\n', NL)).append('\n')
        }
        // Text that was on screen but not captured, with the reason (shown at the end of the Raw view).
        for ((why, text) in skipped) {
            sb.append("#skip|").append(why).append('|').append(text.replace('\r', ' ').replace('\n', ' ')).append('\n')
        }
        raw.writeText(sb.toString())
        return build(c, raw, if (md) "md" else "txt")
    }

    private class Loaded(
        val startedAt: Long,
        val secs: Long,
        val apps: List<String>,
        val rows: List<String>,
        val skipped: List<Pair<String, String>>
    )

    private fun load(raw: File): Loaded? {
        val all = try {
            raw.readLines()
        } catch (e: Exception) {
            return null
        }
        if (all.isEmpty() || !all[0].startsWith("#raw|")) return null
        val meta = all[0].split('|')
        val started = meta.getOrNull(1)?.toLongOrNull() ?: 0L
        val secs = meta.getOrNull(2)?.toLongOrNull() ?: 0L
        val apps = (meta.getOrNull(3) ?: "").split(';').filter { it.isNotEmpty() }
        val body = all.drop(1)
        val rows = body.filter { !it.startsWith("#skip|") }.map { it.replace(NL, '\n') }.filter { it.isNotEmpty() }
        val skipped = body.filter { it.startsWith("#skip|") }.map {
            val rest = it.removePrefix("#skip|")
            val i = rest.indexOf('|')
            if (i < 0) Pair("", rest) else Pair(rest.substring(0, i), rest.substring(i + 1))
        }
        return Loaded(started, secs, apps, rows, skipped)
    }

    /**
     * Makes (or remakes) the tidy file from a .raw recording. This is the one place the ignore list is applied:
     * ad pieces are taken out piece by piece, so a real line sitting next to an ad is kept.
     */
    fun build(c: Context, raw: File, ext: String): File? {
        val data = load(raw) ?: return null
        val words = Junk.parse(Prefs.junk(c))
        val keep = Prefs.keep(c)
        val kept = ArrayList<String>()
        var removedCount = 0
        for (row in data.rows) {
            val st = Junk.strip(row, words, keep)
            removedCount += st.removed.size
            if (st.text.isNotBlank()) kept.add(st.text)
        }
        if (kept.isEmpty()) return null
        val md = ext == "md"
        val f = File(raw.parentFile, raw.nameWithoutExtension + "." + ext)
        val other = File(raw.parentFile, raw.nameWithoutExtension + "." + (if (md) "txt" else "md"))
        if (other.exists()) other.delete()
        val gaps = kept.count { it == Merger.GAP }
        val tidy = Prefs.clean(c)
        val body = if (tidy) Cleaner.clean(kept) else kept
        val sep = if (tidy) "\n\n" else "\n"
        val sb = StringBuilder()
        if (md) {
            sb.append("# Screen capture\n\n")
            sb.append("- Started: ")
                .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(data.startedAt)))
                .append('\n')
            sb.append("- Duration: ").append(data.secs / 60).append("m ").append(data.secs % 60).append("s\n")
            if (data.apps.isNotEmpty()) sb.append("- Apps: ").append(data.apps.joinToString(", ")).append('\n')
            sb.append("- Paragraphs: ").append(body.size).append('\n')
            if (removedCount > 0) {
                sb.append("- Removed by ignore list: ").append(removedCount)
                    .append(" pieces (open the session and tap Removed to check them)\n")
            }
            if (tidy && gaps > 0) {
                sb.append("- Possible gaps: ").append(gaps)
                    .append(" (usually ad breaks; turn cleaning off to see where)\n")
            }
            sb.append("\n---\n\n")
            sb.append(body.joinToString("\n\n"))
            sb.append('\n')
        } else {
            sb.append(body.joinToString(sep))
            sb.append('\n')
        }
        f.writeText(sb.toString())
        return f
    }

    /**
     * The whole untouched recording as readable text. Pieces the ignore list removes are shown as
     * [cut: ...] in front of what is kept; gaps are shown as a line of dashes. Used by the Raw button.
     */
    fun rawPreview(c: Context, raw: File): String {
        val data = load(raw) ?: return "No raw recording found for this session."
        val words = Junk.parse(Prefs.junk(c))
        val keep = Prefs.keep(c)
        val sb = StringBuilder()
        sb.append(data.rows.size).append(" rows captured\n\n")
        for (row in data.rows) {
            if (row == Merger.GAP) {
                sb.append("------ gap: screens did not overlap ------\n")
                continue
            }
            val st = Junk.strip(row, words, keep)
            for (r in st.removed) sb.append("[cut: ").append(r).append("] ")
            sb.append(st.text).append('\n')
        }
        // Text the app saw on screen but did not capture. Anything already captured is left out of this list.
        val captured = data.rows.joinToString("\n")
        val missed = data.skipped.filter { !captured.contains(it.second.take(50)) }
        if (missed.isNotEmpty()) {
            sb.append("\n====== seen on screen but NOT captured ======\n")
            for ((why, text) in missed.take(200)) {
                sb.append('[').append(why).append("] ").append(text).append('\n')
            }
        }
        return sb.toString()
    }

    /** What the ignore list would take out of a recording, as (text, how many times), most frequent first. */
    fun removed(c: Context, raw: File): List<Pair<String, Int>> {
        val data = load(raw) ?: return emptyList()
        val words = Junk.parse(Prefs.junk(c))
        val keep = Prefs.keep(c)
        val counts = LinkedHashMap<String, Int>()
        val shown = HashMap<String, String>()
        for (row in data.rows) {
            for (piece in Junk.strip(row, words, keep).removed) {
                val k = piece.lowercase()
                counts[k] = (counts[k] ?: 0) + 1
                if (!shown.containsKey(k)) shown[k] = piece
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .map { Pair(shown[it.key] ?: it.key, it.value) }
    }
}
