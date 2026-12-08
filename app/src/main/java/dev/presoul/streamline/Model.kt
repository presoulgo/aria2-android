package dev.presoul.streamline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One row of [DownloadService.snapshot]. */
data class Task(
    val gid: String,
    val status: String,
    val name: String,
    val total: Long,
    val done: Long,
    val speed: Long,
    val error: String,
    val paths: List<String>,
    /** Original link (magnet for BitTorrent) of a finished task, used for retry and copy. */
    val source: String = "",
    /** BitTorrent task paused until the user picks which files to download. */
    val choose: Boolean = false,
) {
    val finished get() = status == "complete"
    val progress: Float
        get() = when {
            finished -> 1f
            total > 0 -> (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
            else -> 0f
        }
    /** Seconds left at the current speed, or -1 when unknown. */
    val eta: Long get() = if (speed > 0 && total > done) (total - done) / speed else -1
}

fun parseTasks(json: String): List<Task> = runCatching {
    val a = JSONArray(json)
    (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        val p = o.optJSONArray("paths")
        Task(
            o.optString("gid"), o.optString("status"), o.optString("name"),
            o.optLong("total"), o.optLong("done"), o.optLong("speed"), o.optString("error"),
            if (p == null) emptyList() else (0 until p.length()).map { p.getString(it) },
            o.optString("source"),
            o.optBoolean("choose"),
        )
    }.distinctBy { it.gid }
}.getOrDefault(emptyList())

fun fmt(bytes: Long): String = DownloadService.size(bytes)

fun sizeText(t: Task) = if (t.total > 0) "${fmt(t.done)} / ${fmt(t.total)}" else fmt(t.done)

fun percent(p: Float): String = String.format(Locale.ROOT, "%.1f%%", p * 100)

fun duration(sec: Long): String = when {
    sec < 0 -> "未知"
    sec < 60 -> "$sec 秒"
    sec < 3600 -> "${sec / 60} 分 ${sec % 60} 秒"
    sec < 86400 -> "${sec / 3600} 小时 ${sec % 3600 / 60} 分"
    sec < 86400L * 100 -> "${sec / 86400} 天 ${sec % 86400 / 3600} 小时"
    else -> "很久"
}

fun statusLabel(status: String) = when (status) {
    "active" -> "下载中"
    "waiting" -> "排队中"
    "paused" -> "已暂停"
    "complete" -> "已完成"
    "error" -> "下载失败"
    else -> status
}

/** Upper-case file extension of at most 4 characters, or "" when there is none. */
fun extension(name: String): String {
    val dot = name.lastIndexOf('.')
    val ext = if (dot > 0) name.substring(dot + 1) else ""
    return if (ext.length in 1..4 && ext.all { it.isLetterOrDigit() }) ext.uppercase(Locale.ROOT) else ""
}

val MEDIA = setOf("MP4", "MKV", "AVI", "MOV", "WEBM", "FLV", "TS", "M4V", "WMV", "MP3", "FLAC", "AAC", "WAV", "M4A", "OGG", "OPUS")
val ARCHIVE = setOf("ZIP", "RAR", "7Z", "TAR", "GZ", "XZ", "ZST", "BZ2", "ISO", "IMG", "DMG", "APK", "APKS", "XAPK")

data class FileEntry(val index: Int, val path: String, val length: Long, val done: Long, val selected: Boolean)
data class Peer(val address: String, val client: String, val progress: Float, val down: Long, val up: Long, val seeder: Boolean)
data class Server(val host: String, val speed: Long)

/** Live pieces, peers or HTTP connections, and files of the task open in the details sheet. */
data class Detail(
    val gid: String, val status: String, val bt: Boolean,
    val bitfield: String, val pieces: Int, val pieceLength: Long,
    val connections: Int, val seeders: Int, val uploadSpeed: Long, val uploaded: Long, val dir: String,
    val files: List<FileEntry>, val fileCount: Int, val peers: List<Peer>, val servers: List<Server>,
)

fun parseDetail(json: String): Detail? = if (json.isEmpty()) null else runCatching {
    val o = JSONObject(json)
    val pieces = o.optInt("numPieces")
    val f = o.optJSONArray("files") ?: JSONArray()
    val p = o.optJSONArray("peers") ?: JSONArray()
    val s = o.optJSONArray("servers") ?: JSONArray()
    Detail(
        o.optString("gid"), o.optString("status"), o.optBoolean("bt"),
        o.optString("bitfield"), pieces, o.optLong("pieceLength"),
        o.optInt("connections"), o.optInt("numSeeders"), o.optLong("uploadSpeed"), o.optLong("uploadLength"), o.optString("dir"),
        (0 until f.length()).map { i ->
            val x = f.getJSONObject(i)
            FileEntry(x.optInt("index"), x.optString("path"), x.optLong("length"), x.optLong("done"), x.optBoolean("selected"))
        },
        o.optInt("fileCount"),
        (0 until p.length()).map { i ->
            val x = p.getJSONObject(i)
            val ip = x.optString("ip")
            Peer(
                (if (':' in ip) "[$ip]" else ip) + ":" + x.optString("port"),
                clientName(x.optString("peerId")),
                if (pieces > 0) countBits(x.optString("bitfield"), pieces).toFloat() / pieces else 0f,
                x.optLong("downloadSpeed"), x.optLong("uploadSpeed"), x.optBoolean("seeder"),
            )
        }.sortedByDescending { it.down + it.up },
        (0 until s.length()).map { i ->
            val x = s.getJSONObject(i)
            Server(runCatching { URI(x.optString("uri")).host }.getOrNull() ?: "未知服务器", x.optLong("speed"))
        },
    )
}.getOrNull()

/** aria2 bitfields are hex, most significant bit first: piece i is bit (3 - i % 4) of digit i / 4. */
fun pieceDone(hex: String, i: Int): Boolean {
    val digit = hex.getOrNull(i / 4)?.digitToIntOrNull(16) ?: return false
    return ((digit shr (3 - i % 4)) and 1) == 1
}

fun countBits(hex: String, pieces: Int): Int {
    var n = 0
    for (k in hex.indices) {
        val bits = minOf(4, pieces - k * 4)
        if (bits <= 0) break
        val digit = hex[k].digitToIntOrNull(16) ?: continue
        n += Integer.bitCount(digit shr (4 - bits))
    }
    return n
}

private val CLIENTS = mapOf(
    "qB" to "qBittorrent", "TR" to "Transmission", "UT" to "µTorrent", "UM" to "µTorrent Mac", "UW" to "µTorrent Web",
    "LT" to "libtorrent", "lt" to "rTorrent", "DE" to "Deluge", "AZ" to "Vuze", "BI" to "BiglyBT", "BC" to "BitComet",
    "BT" to "BitTorrent", "KT" to "KTorrent", "XL" to "迅雷", "SD" to "迅雷", "QD" to "QQ 旋风", "BN" to "百度网盘",
    "FD" to "Free Download Manager", "PI" to "PicoTorrent", "WW" to "WebTorrent", "WD" to "WebTorrent Desktop",
    "FW" to "FrostWire", "TX" to "Tixati", "MG" to "MediaGet", "HL" to "Halite", "LW" to "LimeWire", "AG" to "Ares",
)

/** Client name from a peer id, which aria2 reports percent-encoded (e.g. -qB4650- is qBittorrent 4.6.5). */
fun clientName(peerId: String): String {
    val id = StringBuilder()
    var i = 0
    while (i < peerId.length && id.length < 20) {
        if (peerId[i] == '%' && i + 2 < peerId.length) {
            id.append(peerId.substring(i + 1, i + 3).toIntOrNull(16)?.toChar() ?: '?')
            i += 3
        } else id.append(peerId[i++])
    }
    val s = id.toString()
    if (s.length >= 8 && s[0] == '-' && s[7] == '-') {
        val code = s.substring(1, 3)
        val v = s.substring(3, 7)
        val version = if (v.all { it.isDigit() }) v.toList().joinToString(".").replace(Regex("(\\.0)+$"), "") else v.trimEnd('-')
        return "${CLIENTS[code] ?: code} $version"
    }
    if (s.startsWith("A2-")) return "aria2 " + s.drop(3).split('-').filter { it.isNotEmpty() }.take(3).joinToString(".")
    if (s.length > 2 && s[0] == 'M' && s[2] == '-') return "BitTorrent " + s.drop(1).split('-').filter { it.isNotEmpty() }.take(3).joinToString(".")
    val shown = s.take(8).filter { it.isLetterOrDigit() || it == '-' }
    return if (shown.isEmpty()) "未知客户端" else "未知（$shown）"
}

data class StatsView(
    val today: Long, val total: Long, val peak: Long, val average: Long,
    val todayDone: Int, val totalDone: Int, val week: List<Pair<String, Long>>,
)

fun readStats(c: Context): StatsView {
    val p = Stats.prefs(c)
    val days = runCatching { JSONObject(p.getString("days", "{}") ?: "{}") }.getOrDefault(JSONObject())
    val week = (6 downTo 0).map { back ->
        val d = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -back) }
        val label = if (back == 0) "今天" else "${d.get(Calendar.MONTH) + 1}/${d.get(Calendar.DAY_OF_MONTH)}"
        label to (days.optJSONObject(Stats.day(d.time))?.optLong("bytes") ?: 0L)
    }
    val today = days.optJSONObject(Stats.day(Date()))
    val total = p.getLong("total", 0)
    val activeMs = p.getLong("activeMs", 0)
    return StatsView(
        today?.optLong("bytes") ?: 0L, total, p.getLong("peak", 0),
        if (activeMs >= 1000) total * 1000 / activeMs else 0L,
        today?.optInt("done") ?: 0, p.getInt("completed", 0), week,
    )
}

/** Per-task options from the add sheet's advanced section. */
data class AddOptions(
    val out: String = "", val split: Int = 8, val userAgent: String = "", val referer: String = "",
    val cookie: String = "", val headers: String = "", val proxy: String = "",
) {
    val custom get() = this != AddOptions()

    /** aria2 option object; values are strings as aria2 expects. */
    fun toJson(single: Boolean): String {
        val o = JSONObject()
        if (single && out.isNotBlank()) o.put("out", out.trim().replace('/', '_'))
        if (split != 8) o.put("split", "$split").put("max-connection-per-server", "$split")
        if (userAgent.isNotBlank()) o.put("user-agent", userAgent.trim())
        if (referer.isNotBlank()) o.put("referer", referer.trim())
        val h = JSONArray()
        if (cookie.isNotBlank()) h.put("Cookie: ${cookie.trim()}")
        headers.lines().map { it.trim() }.filter { ':' in it }.forEach { h.put(it) }
        if (h.length() > 0) o.put("header", h)
        if (proxy.isNotBlank()) o.put("all-proxy", proxy.trim())
        return o.toString()
    }
}
