package com.ysiken.music.core.common

object FastTimeFormatter {
    private val cache = Array(3600) { s -> formatDirect(s.toLong()) }

    fun format(seconds: Long): String {
        if (seconds in 0 until 3600) return cache[seconds.toInt()]
        return formatDirect(seconds)
    }

    private fun formatDirect(seconds: Long): String {
        if (seconds <= 0) return "0:00"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        val sb = StringBuilder(8)
        if (h > 0) {
            sb.append(h).append(':')
            if (m < 10) sb.append('0')
        }
        sb.append(m).append(':')
        if (s < 10) sb.append('0')
        sb.append(s)
        return sb.toString()
    }
}

fun formatDuration(seconds: Long): String = FastTimeFormatter.format(seconds)

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) {
        "%.2f GB".format(mb / 1024)
    } else if (mb >= 1) {
        "%.1f MB".format(mb)
    } else {
        "%.0f KB".format(bytes / 1024.0)
    }
}

private val INVALID_FILE_CHARS_REGEX = Regex("""[\\/:*?"<>|]""")
private val MULTI_SPACE_REGEX = Regex("""\s+""")

/** Removes characters that are invalid in file names on Android. */
fun safeFileName(name: String): String =
    name.replace(INVALID_FILE_CHARS_REGEX, "").replace(MULTI_SPACE_REGEX, " ").trim()
