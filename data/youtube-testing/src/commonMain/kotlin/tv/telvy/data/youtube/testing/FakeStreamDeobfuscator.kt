package tv.telvy.data.youtube.testing

import tv.telvy.core.common.AppResult
import tv.telvy.data.youtube.api.CipheredUrl
import tv.telvy.data.youtube.api.DeobfuscatingPlayer
import tv.telvy.data.youtube.api.StreamDeobfuscator

/**
 * Recording [StreamDeobfuscator] (signed-in-streams §3.5). [player] returns a [FakeDeobfuscatingPlayer] with
 * [signatureTimestamp] unless [playerResult] is set; its `deobfuscate` applies `s` as `sp=s-done` (default
 * `signature`) and appends `&n=done`. [verify] returns [verifyResults] for the URL, else [defaultVerifyResult].
 * Every call and input is recorded (AC-3: the deobfuscator receives only URL strings).
 */
public class FakeStreamDeobfuscator(
    public var signatureTimestamp: Int = 20_788,
    public var playerId: String = "0000feed",
) : StreamDeobfuscator {
    /** When set, [player] returns it instead of a player. */
    public var playerResult: AppResult.Failure? = null

    /** When set, `deobfuscate` returns it. */
    public var deobfuscateResult: AppResult.Failure? = null

    public val verifyResults: MutableMap<String, AppResult<Unit>> = mutableMapOf()
    public var defaultVerifyResult: AppResult<Unit> = AppResult.Success(Unit)

    public var playerCalls: Int = 0
        private set
    public val verified: MutableList<String> = mutableListOf()
    public val deobfuscated: MutableList<List<CipheredUrl>> = mutableListOf()

    /** Every player handed out, in order; tests check that `deobfuscate` ran on the same handle. */
    public val players: MutableList<FakeDeobfuscatingPlayer> = mutableListOf()

    public val totalCalls: Int get() = playerCalls + verified.size + deobfuscated.size

    override suspend fun player(): AppResult<DeobfuscatingPlayer> {
        playerCalls++
        playerResult?.let { return it }
        return AppResult.Success(FakeDeobfuscatingPlayer(playerId, signatureTimestamp).also { players += it })
    }

    override suspend fun verify(url: String): AppResult<Unit> {
        verified += url
        return verifyResults[url] ?: defaultVerifyResult
    }

    public inner class FakeDeobfuscatingPlayer(
        override val playerId: String,
        override val signatureTimestamp: Int,
    ) : DeobfuscatingPlayer {
        public var calls: Int = 0
            private set

        override suspend fun deobfuscate(urls: List<CipheredUrl>): AppResult<List<String>> {
            calls++
            deobfuscated += urls.toList()
            deobfuscateResult?.let { return it }
            return AppResult.Success(
                urls.map { entry ->
                    val signed = entry.s?.let { "${entry.url}&${entry.sp ?: "signature"}=$it-done" } ?: entry.url
                    "$signed&n=done"
                },
            )
        }
    }
}
