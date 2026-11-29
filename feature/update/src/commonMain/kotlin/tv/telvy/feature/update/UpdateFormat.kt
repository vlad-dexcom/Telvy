package tv.telvy.feature.update

/** Megabytes with one decimal, e.g. `52.3`. */
internal fun formatMegabytes(bytes: Long): String {
    val tenths = (bytes.coerceAtLeast(0) * DecimalScale + BytesPerMegabyte / 2) / BytesPerMegabyte
    return "${tenths / DecimalScale}.${tenths % DecimalScale}"
}

internal fun downloadFraction(bytesRead: Long, sizeBytes: Long): Float =
    if (sizeBytes <= 0) 0f else (bytesRead.toDouble() / sizeBytes).coerceIn(0.0, 1.0).toFloat()

private const val DecimalScale = 10L
private const val BytesPerMegabyte = 1024L * 1024L
