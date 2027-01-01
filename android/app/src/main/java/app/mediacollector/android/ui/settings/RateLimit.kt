package app.mediacollector.android.ui.settings

import kotlin.math.roundToLong

internal fun rateBytes(input: String, unit: Int): Long? {
    val text = input.trim().replace(',', '.')
    if (!text.matches(Regex("[0-9]+([.][0-9]*)?|[.][0-9]+"))) return null
    val bytes = (text.toDoubleOrNull() ?: return null) * unit
    if (bytes == 0.0) return 0
    return bytes.takeIf { it in 1024.0..1073741824.0 }?.roundToLong()
}
