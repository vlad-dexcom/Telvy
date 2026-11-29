package tv.telvy.feature.auth

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal actual fun platformQrEncoder(): QrEncoder = ZxingQrEncoder

/** BitMatrix → [QrMatrix], one cell per module; the quiet zone is drawn by `QrCodeImage`. */
private object ZxingQrEncoder : QrEncoder {
    // No CHARACTER_SET hint: URLs fit ISO-8859-1 byte mode, so no ECI segment is emitted (best scanner support).
    private val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 0,
    )

    override fun encode(text: String): QrMatrix {
        val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val size = bits.width
        return QrMatrix(size, BooleanArray(size * size) { bits[it % size, it / size] })
    }
}
