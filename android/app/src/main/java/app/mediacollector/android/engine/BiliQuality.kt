package app.mediacollector.android.engine

// A widescreen representation may have fewer encoded lines than its Bilibili tier.
internal fun biliTier(qn: Int, width: Int, height: Int): Int = when (qn) {
    16 -> 360
    32 -> 480
    64, 74 -> 720
    80, 112, 116 -> 1080
    120 -> 2160
    127 -> 4320
    else -> {
        val short = if (width > 0 && height > 0) minOf(width, height) else height
        val tier = when (maxOf(width, height)) {
            640 -> 360
            852, 854 -> 480
            1280 -> 720
            1920 -> 1080
            2560 -> 1440
            3840 -> 2160
            7680 -> 4320
            else -> short
        }
        if (short in (tier * 2 / 3)..tier) tier else short
    }
}

// Positive keys retain legacy resolution preferences. Zero means best available.
internal const val HIGH_BITRATE = -112
internal const val HIGH_FPS = -116

internal fun qualityKey(qn: Int, tier: Int) = when (qn) {
    112 -> HIGH_BITRATE
    116 -> HIGH_FPS
    else -> tier
}

internal fun qualityLabel(key: Int) = when (key) {
    HIGH_BITRATE -> "1080P 高码率（大会员）"
    HIGH_FPS -> "1080P 高帧率"
    else -> "${key}P"
}

internal fun preferredQuality(key: Int, available: List<Int>) = when {
    key in available -> key
    (key == HIGH_BITRATE || key == HIGH_FPS) && 1080 in available -> 1080
    else -> 0
}
