package dev.presoul.streamline

import org.json.JSONArray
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
