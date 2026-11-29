package tv.telvy.feature.auth

/** QR module matrix (true = dark); generated locally, no network. */
public class QrMatrix(public val size: Int, modules: BooleanArray) {
    private val modules: BooleanArray = modules.copyOf()

    init {
        require(size > 0 && modules.size == size * size) { "modules must hold size × size values" }
    }

    public operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

public fun interface QrEncoder {
    /** Error correction level M, byte mode, smallest version that fits. */
    public fun encode(text: String): QrMatrix

    public companion object {
        /** zxing `core` only (pure Java, jvmCommon actual). */
        public val Default: QrEncoder = platformQrEncoder()
    }
}

internal expect fun platformQrEncoder(): QrEncoder
