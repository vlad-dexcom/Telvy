package tv.telvy.player.mpv

/**
 * The normative mpv option set (spec §3.2), pinned to the locked mpv version ([PINNED_MPV], natives.lock.toml).
 * Applied before `mpv_initialize` from these constants only: no file, environment variable, system property or
 * remote source can change them (`telvy.debug` only raises the log level). AC-12 reads every value back after init
 * and fails when an option is renamed/removed in a newer mpv, so bumping mpv forces this list to be reviewed.
 */
internal object MpvOptions {
    const val PINNED_MPV: String = "0.42.0"

    /** Not set but asserted absent: our libmpv is built without Lua/JavaScript, so these options do not exist. */
    val ABSENT_SCRIPT_OPTIONS: List<String> = listOf(
        "load-scripts", "ytdl", "osc", "load-stats-overlay", "load-console", "load-commands", "load-select",
        "load-positioning", "load-auto-profiles", "load-osd-console",
    )

    /** ffmpeg protocols live HLS may use: https only, no `http`, `file` or `data` (reviewer note on §3.2). */
    const val PROTOCOL_WHITELIST: String = "https,tls,tcp,crypto,hls"

    private val NO_EXTERNAL_CONFIG = listOf(
        "config" to "no",
        "input-default-bindings" to "no",
        "input-builtin-bindings" to "no",
        "input-vo-keyboard" to "no",
        "input-cursor" to "no",
        "input-ipc-server" to "",
        "use-filedir-conf" to "no",
        "save-position-on-quit" to "no",
        "resume-playback" to "no",
        "watch-later-options" to "",
        "terminal" to "no",
    )

    private val NO_IMPLICIT_FILE_ACCESS = listOf(
        "sub-auto" to "no",
        "audio-file-auto" to "no",
        "cover-art-auto" to "no",
        "autoload-files" to "no",
        "access-references" to "no",
        "demuxer-cache-dir" to "",
        "cache-on-disk" to "no",
        "screenshot-directory" to "",
        "log-file" to "",
    )

    private val RENDERING = listOf(
        "osd-level" to "0",
        "sub-visibility" to "no",
        "video-sync" to "audio",
        "keep-open" to "yes",
        "idle" to "yes",
        "hr-seek" to "yes",
        "tone-mapping" to "auto",
        "target-colorspace-hint" to "no",
    )

    private val DECODING = listOf(
        "hwdec-codecs" to "h264,vp9,av1",
        "vd-lavc-dr" to "yes",
    )

    private val AUDIO = listOf(
        "audio-pitch-correction" to "yes",
        "volume-max" to "100",
        "audio-client-name" to "Telvy",
    )

    /**
     * Network options for live HLS (§3.3): TLS verified against the OS trust store, TLS ≥ 1.2 (enforced by the
     * per-OS TLS backend of our ffmpeg build, see tools/libmpv/README.md), https-only protocol whitelist, no item
     * headers. [caFile] is the Linux CA bundle (OpenSSL has no OS store); null on Windows/macOS (Schannel/Secure
     * Transport use the system store).
     */
    fun network(userAgent: String, caFile: String?): List<Pair<String, String>> = listOfNotNull(
        "tls-verify" to "yes",
        caFile?.let { "tls-ca-file" to it },
        "network-timeout" to "15",
        "demuxer-lavf-o" to "protocol_whitelist=[$PROTOCOL_WHITELIST]",
        "load-unsafe-playlists" to "no",
        "user-agent" to userAgent,
        "http-header-fields" to "",
    )

    enum class Profile {
        /** Real playback: GL path by default. */
        Production,

        /** Software render path (`RenderMode.Software` or fallback): hwdec with copy-back. */
        ProductionSoftware,

        /** prePr: no audio device, no hardware decoding (spec §3.2 "Tests only", AC-21/AC-23). */
        Test,
    }

    fun all(profile: Profile, userAgent: String, caFile: String?): List<Pair<String, String>> {
        val hwdec = when (profile) {
            Profile.Production -> "auto-safe"
            Profile.ProductionSoftware -> "auto-copy-safe"
            Profile.Test -> "no"
        }
        val test = if (profile == Profile.Test) listOf("ao" to "null") else emptyList()
        return NO_EXTERNAL_CONFIG + NO_IMPLICIT_FILE_ACCESS + network(userAgent, caFile) + RENDERING +
            listOf("vo" to "libmpv", "hwdec" to hwdec) + DECODING + AUDIO + test
    }

    /**
     * `hwdec` for the render path actually in use (§3.2): GL path → `auto-safe` (GPU interop), software path →
     * `auto-copy-safe` (frames copied back to RAM). null for [Profile.Test], which keeps `hwdec=no`.
     */
    fun hwdecFor(profile: Profile, path: RenderPath): String? = when {
        profile == Profile.Test -> null
        path == RenderPath.Software -> "auto-copy-safe"
        else -> "auto-safe"
    }

    /** Linux: first existing distro CA bundle (Debian/Ubuntu, Fedora/RHEL, openSUSE, Alpine/Arch). */
    fun linuxCaBundle(exists: (String) -> Boolean = { java.io.File(it).isFile }): String? = listOf(
        "/etc/ssl/certs/ca-certificates.crt",
        "/etc/pki/tls/certs/ca-bundle.crt",
        "/etc/ssl/ca-bundle.pem",
        "/etc/ssl/cert.pem",
    ).firstOrNull(exists)
}
