package tv.telvy.feature.auth

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.test.Test
import kotlin.test.assertEquals

/** Renders a [QrMatrix] (with quiet zone, [scale] px per module) as luminance for the zxing `core` reader. */
private class MatrixLuminanceSource(private val matrix: QrMatrix, private val scale: Int = 4) :
    LuminanceSource((matrix.size + 2 * QrQuietZone) * scale, (matrix.size + 2 * QrQuietZone) * scale) {
    private fun luminance(x: Int, y: Int): Byte {
        val mx = x / scale - QrQuietZone
        val my = y / scale - QrQuietZone
        val dark = mx in 0 until matrix.size && my in 0 until matrix.size && matrix[mx, my]
        return if (dark) 0 else 255.toByte()
    }

    override fun getRow(y: Int, row: ByteArray?): ByteArray {
        val out = if (row != null && row.size >= width) row else ByteArray(width)
        for (x in 0 until width) out[x] = luminance(x, y)
        return out
    }

    override fun getMatrix(): ByteArray = ByteArray(width * height) { luminance(it % width, it / width) }
}

class QrEncoderTest {
    private fun decode(matrix: QrMatrix): String = QRCodeReader().decode(
        BinaryBitmap(HybridBinarizer(MatrixLuminanceSource(matrix))),
        mapOf(DecodeHintType.PURE_BARCODE to false),
    ).text

    /** AC-34: the locally generated code decodes back to the input (zxing core reader, no AWT/javase). */
    @Test
    fun ac34EncodedMatrixDecodesToInput() {
        val inputs = listOf(
            "https://www.google.com/device?user_code=ABCDEFGHIJKLMNOPQRST",
            "https://www.google.com/device?user_code=ABCD-EFGH&authuser=0&flowName=DeviceOAuth",
            "https://www.youtube.com/activate",
        )
        assertEquals(60, inputs.first().length)
        inputs.forEach { input ->
            val matrix = QrEncoder.Default.encode(input)
            assertEquals(0, (matrix.size - 17) % 4, "a valid QR version size")
            assertEquals(input, decode(matrix))
        }
    }

    @Test
    fun ac34SmallestVersionForShortInput() {
        // Level M byte capacity: version 2 = 26 bytes (25 modules), version 3 = 42 bytes (29 modules).
        assertEquals(25, QrEncoder.Default.encode("https://youtube.com/tv").size)
        assertEquals(29, QrEncoder.Default.encode("https://www.google.com/device").size)
    }
}
