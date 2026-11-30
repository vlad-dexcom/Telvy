package tv.telvy.data.remote

import java.text.Normalizer

internal actual fun sanitizeDeviceName(raw: String): String {
    val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC)
    val kept = StringBuilder(normalized.length)
    normalized.codePoints().forEach { cp ->
        val type = Character.getType(cp)
        if (type != Character.CONTROL.toInt() && type != Character.FORMAT.toInt()) kept.appendCodePoint(cp)
    }
    val trimmed = kept.toString().trim()
    val count = trimmed.codePointCount(0, trimmed.length)
    if (count <= Validation.MAX_NAME_CODE_POINTS) return trimmed
    return trimmed.substring(0, trimmed.offsetByCodePoints(0, Validation.MAX_NAME_CODE_POINTS)).trimEnd()
}
