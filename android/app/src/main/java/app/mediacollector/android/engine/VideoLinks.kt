package app.mediacollector.android.engine

internal object VideoLinks {
    private val shareUrl = Regex("""https?://[A-Za-z0-9\-._~:/?#\[\]@!${'$'}&'()*+,;=%]+""", RegexOption.IGNORE_CASE)
    private val bvid = Regex("""(?<![A-Za-z0-9])[Bb][Vv]([1-9A-HJ-NP-Za-km-z]{10})(?![A-Za-z0-9])""")
    private val avid = Regex("""(?<![A-Za-z0-9])[Aa][Vv]([1-9][0-9]{0,14})(?![A-Za-z0-9])""")
    private const val TRAILING = ".,;:!?)]}>'\""

    fun resolve(text: String): String? {
        val value = text.trim()
        shareUrl.find(value)?.let { return it.value.trimEnd { char -> char in TRAILING } }
        bvid.find(value)?.let { return "https://www.bilibili.com/video/BV${it.groupValues[1]}" }
        avid.find(value)?.let { return "https://www.bilibili.com/video/av${it.groupValues[1]}" }
        return null
    }
}
