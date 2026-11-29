package tv.telvy.data.thirdparty.api

import tv.telvy.core.model.VideoId
import tv.telvy.core.security.Crypto

/** The privacy primitive shared by SponsorBlock and DeArrow (plan §3 item 9). */
public object VideoIdHash {
    public const val PREFIX_LENGTH: Int = 4

    /** Lower-case hex SHA-256 of the UTF-8 bytes of [id].value (Crypto.sha256), first [PREFIX_LENGTH] characters. */
    public fun prefix(id: VideoId): String =
        Crypto.sha256(id.value.encodeToByteArray())
            .take(PREFIX_LENGTH / 2)
            .joinToString("") { (it.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0') }

    private const val BYTE_MASK = 0xFF
    private const val HEX_RADIX = 16
}
