package tv.telvy.player.mpv

import com.sun.jna.Library
import com.sun.jna.Native
import tv.telvy.player.api.DecoderCapabilities
import java.nio.file.Files
import java.nio.file.Path

/** Where verified natives live and how mpv is configured. Created once per process (spec §3.1). */
public class MpvRuntime private constructor(
    internal val lib: MpvLib,
    /** e.g. "mpv v0.42.0", from the `mpv-version` property. */
    public val mpvVersion: String,
) {
    /** [MpvDecoderCapabilities], probed lazily once (§3.4). */
    public val decoders: DecoderCapabilities by lazy { MpvDecoderCapabilities(MpvProbe(this)) }

    public companion object {
        /**
         * Verifies the natives in [nativeDir] against the build-time manifest (§3.6), then loads libmpv by absolute
         * path. Never searches PATH/LD_LIBRARY_PATH/DYLD_* and never downloads. Fails closed: returns
         * [MpvLoadResult.Unavailable] with a fixed, non-secret reason.
         */
        public fun load(nativeDir: Path = MpvNatives.defaultDir()): MpvLoadResult =
            load(nativeDir, MpvNatives.platformId(), NativesManifest.bundled(), JnaMpvLibraryLoader)

        @Suppress("ReturnCount") // fail-closed guard clauses, one per Reason
        internal fun load(
            nativeDir: Path,
            platform: String?,
            manifest: NativesManifest?,
            loader: MpvLibraryLoader,
        ): MpvLoadResult {
            if (platform == null) return unavailable(MpvLoadResult.Reason.UnsupportedPlatform)
            val present = manifest != null && Files.isDirectory(nativeDir) && MpvNatives.anyPresent(nativeDir, manifest)
            if (!present || manifest.platform != platform) {
                return unavailable(MpvLoadResult.Reason.NativesMissing)
            }
            if (!MpvNatives.verify(nativeDir, manifest)) return unavailable(MpvLoadResult.Reason.NativesTampered)
            // Never fall back to a system copy of any library JNA loads on our behalf.
            System.setProperty("jna.nosys", "true")
            val lib = try {
                loader.load(nativeDir.resolve(manifest.library).toAbsolutePath())
            } catch (e: UnsatisfiedLinkError) {
                return unavailable(MpvLoadResult.Reason.InitFailed, e)
            }
            if (lib.mpv_client_api_version() ushr API_MAJOR_SHIFT != MpvLib.API_MAJOR) {
                return unavailable(MpvLoadResult.Reason.ApiVersionMismatch)
            }
            val version = readVersion(lib) ?: return unavailable(MpvLoadResult.Reason.InitFailed)
            return MpvLoadResult.Loaded(MpvRuntime(lib, version))
        }

        @Suppress("ReturnCount") // guard clauses
        private fun readVersion(lib: MpvLib): String? {
            CLocale.ensureNumericC()
            val handle = lib.mpv_create() ?: return null
            return try {
                for ((name, value) in listOf("config" to "no", "vo" to "null", "ao" to "null", "terminal" to "no")) {
                    lib.mpv_set_option_string(handle, name, value)
                }
                if (lib.mpv_initialize(handle) < 0) return null
                lib.mpv_get_property_string(handle, "mpv-version")?.let { ptr ->
                    ptr.getString(0).also { lib.mpv_free(ptr) }
                }
            } finally {
                lib.mpv_terminate_destroy(handle)
            }
        }

        private fun unavailable(reason: MpvLoadResult.Reason, cause: Throwable? = null): MpvLoadResult {
            tv.telvy.core.common.Log.w(LogTag, cause) { "libmpv unavailable: $reason" }
            return MpvLoadResult.Unavailable(reason)
        }

        private const val API_MAJOR_SHIFT = 16
    }
}

public sealed interface MpvLoadResult {
    public data class Loaded(val runtime: MpvRuntime) : MpvLoadResult

    public data class Unavailable(val reason: Reason) : MpvLoadResult

    public enum class Reason { UnsupportedPlatform, NativesMissing, NativesTampered, ApiVersionMismatch, InitFailed }
}

/** Seam for AC-8/AC-9/AC-10: loads libmpv from an absolute path. */
internal fun interface MpvLibraryLoader {
    fun load(library: Path): MpvLib
}

internal object JnaMpvLibraryLoader : MpvLibraryLoader {
    // Windows: resolve dependent DLLs only from the library's own directory and System32.
    private const val LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR = 0x100
    private const val LOAD_LIBRARY_SEARCH_SYSTEM32 = 0x800

    override fun load(library: Path): MpvLib {
        require(library.isAbsolute) { "libmpv must be loaded by absolute path" }
        val options = mutableMapOf<String, Any>()
        if (MpvNatives.platformId()?.startsWith("windows") == true) {
            options[Library.OPTION_OPEN_FLAGS] = LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_SYSTEM32
        }
        return Native.load(library.toString(), MpvLib::class.java, options)
    }
}

internal const val LogTag: String = "mpv"

/** libmpv refuses to start unless LC_NUMERIC is "C" (POSIX only; the JVM itself does not depend on it). */
internal object CLocale {
    private const val LC_NUMERIC_DARWIN = 4
    private const val LC_NUMERIC_LINUX = 1

    @Volatile
    private var done = false

    fun ensureNumericC() {
        if (done || com.sun.jna.Platform.isWindows()) return
        synchronized(this) {
            if (done) return
            val category = if (com.sun.jna.Platform.isMac()) LC_NUMERIC_DARWIN else LC_NUMERIC_LINUX
            com.sun.jna.NativeLibrary.getInstance(com.sun.jna.Platform.C_LIBRARY_NAME)
                .getFunction("setlocale")
                .invokePointer(arrayOf<Any?>(category, "C"))
            done = true
        }
    }
}
