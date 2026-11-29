import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * `:player:mpv:prepareMpvNatives` (spec player-mpv §3.6, AC-7, AC-32). Inputs: the lock file and the platform id;
 * outputs: the extracted natives directory and the generated resource directory holding `mpv-natives.sha256`.
 * The download cache lives in the Gradle user home and is keyed by SHA-256, so a second build never hits the network.
 */
@CacheableTask
abstract class PrepareMpvNativesTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val lockFile: RegularFileProperty

    /** `macos-arm64`, …; empty when the build machine has no natives (the task then produces empty outputs). */
    @get:Input
    abstract val platform: Property<String>

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val nativesDir: DirectoryProperty

    /** Resource root; the manifest is written to `tv/telvy/player/mpv/mpv-natives.sha256` below it. */
    @get:OutputDirectory
    abstract val manifestResourcesDir: DirectoryProperty

    @TaskAction
    fun prepare() {
        val natives = nativesDir.get().asFile
        val resources = manifestResourcesDir.get().asFile
        resources.deleteRecursively()
        val id = platform.get()
        if (id.isEmpty()) {
            natives.deleteRecursively()
            natives.mkdirs()
            logger.warn("No libmpv natives for this OS/arch; mpv tests that need them are skipped (spec §4.7).")
            return
        }
        val entry = MpvNativesLock.read(lockFile.get().asFile).platform(id)
        MpvNativesInstaller(cacheDir.get().asFile).install(
            entry = entry,
            destination = natives,
            manifest = resources.resolve("tv/telvy/player/mpv/${MpvNativesInstaller.MANIFEST_NAME}"),
        )
    }
}
