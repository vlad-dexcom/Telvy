package tv.telvy.data.youtube.api

import tv.telvy.core.common.AppResult
import tv.telvy.core.model.StreamInfo

/**
 * Telvy's own `n`/signature deobfuscation (signed-in-streams §3.3). Implementations run the player JS only in the
 * plan §3.7 Rhino sandbox and receive nothing but URL strings: no headers, tokens or account data.
 */
public interface StreamDeobfuscator {
    /** The current player, prepared once per player version and reused (AC-19). */
    public suspend fun player(): AppResult<DeobfuscatingPlayer>

    /**
     * Checks one deobfuscated stream URL with a single `Range: bytes=0-0` GET that carries no `Authorization` or
     * `Cookie` and reads at most 1 KiB of the body (AC-15). Success on `200`/`206`. `403`:
     * Failure(Unavailable(Unsupported, "streams rejected: 403")). Any other status: Failure(Http(status, …)).
     */
    public suspend fun verify(url: String): AppResult<Unit>
}

/** One prepared player version. [signatureTimestamp] and [deobfuscate] always belong to the same player JS. */
public interface DeobfuscatingPlayer {
    /** Player version id (8 hex digits, e.g. `05692067`). Not sensitive; may be logged. */
    public val playerId: String

    /** `signatureTimestamp` of this player JS; sent with the `player` call (decision Q3). */
    public val signatureTimestamp: Int

    /**
     * For each entry: applies the `s` signature (if any) as parameter `sp` (default `signature`), then replaces `n`
     * (if present). Returns the URLs in input order. Failure if any `n` or `s` can't be transformed (§3.3 table).
     * Never logs inputs or outputs.
     */
    public suspend fun deobfuscate(urls: List<CipheredUrl>): AppResult<List<String>>
}

/** A stream URL from `streamingData`: plain [url], or a `signatureCipher` split into its parts. */
public class CipheredUrl(public val url: String, public val s: String?, public val sp: String?) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is CipheredUrl && url == other.url && s == other.s && sp == other.sp)

    override fun hashCode(): Int = listOf(url, s, sp).hashCode()

    override fun toString(): String = "CipheredUrl([REDACTED])"
}

/** Details and streams of one age-gated video, resolved for the account active at the call (signed-in-streams §3.2). */
public class AgeGatedPlayback(
    public val details: VideoDetails,
    public val streams: StreamInfo,
    /** The account the result belongs to; never used across accounts (AC-7). */
    public val accountId: String,
) {
    override fun toString(): String = "AgeGatedPlayback(video=${streams.videoId}, account=[REDACTED])"
}
