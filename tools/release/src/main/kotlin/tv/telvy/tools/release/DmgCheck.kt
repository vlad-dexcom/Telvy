package tv.telvy.tools.release

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.zip.ZipFile
import kotlin.io.path.name

/**
 * packaging AC-5/AC-11 (macOS only): mounts the DMG read-only and checks that the app has no non-arm64 Mach-O slice,
 * passes `codesign --verify --deep --strict` (ad-hoc), has `CFBundleShortVersionString == 1.0.<versionCode>`, the
 * `telvy-version.properties` resource == the version, and the verified libmpv natives (manifest + every hash).
 */
internal class DmgCheck(private val env: ReleaseEnvironment) {
    fun run(args: List<String>) {
        val options = Options.parse(args, setOf("dmg", "version"))
        val dmg = env.workingDir.resolve(options.required("dmg"))
        val version = ReleaseVersion.parse(options.required("version"))
        if (!isMacOs()) fail("check-dmg needs macOS (hdiutil, lipo, codesign)")
        if (!Files.isRegularFile(dmg)) fail("DMG not found: $dmg")
        env.stdout.println("check-dmg: $dmg")
        val mountPoint = Files.createTempDirectory("telvy-dmg")
        mountReadOnly(dmg, mountPoint)
        try {
            checkApp(singleApp(mountPoint), version)
        } finally {
            detach(mountPoint)
        }
        env.stdout.println("check-dmg OK: ${version.text} (bundle ${version.macBundleVersion}), arm64 only")
    }

    /** hdiutil reports "Resource temporarily unavailable" while a just-created or just-detached image is busy. */
    private fun mountReadOnly(dmg: Path, mountPoint: Path) {
        val command = listOf(
            "hdiutil",
            "attach",
            "-readonly",
            "-nobrowse",
            "-noautoopen",
            "-mountpoint",
            mountPoint.toString(),
            dmg.toString()
        )
        // jpackage DMGs carry the license as an agreement: hdiutil pages it and waits for "Y" on stdin.
        val attach = { exec(command, input = "Y\n".repeat(LicenseAnswers), environment = mapOf("PAGER" to "cat")) }
        var result = attach()
        var retries = 0
        while (result.exitCode != 0 && "temporarily unavailable" in result.output && retries < AttachRetries) {
            Thread.sleep(AttachRetryDelayMillis)
            result = attach()
            retries++
        }
        if (result.exitCode != 0) fail("hdiutil attach failed: ${result.output.trim()}")
    }

    /** Spotlight or XProtect may still hold the volume for a moment; force only as the last resort. */
    private fun detach(mountPoint: Path) {
        var retries = 0
        while (exec(listOf("hdiutil", "detach", "-quiet", mountPoint.toString())).exitCode != 0) {
            if (++retries > AttachRetries) {
                exec(listOf("hdiutil", "detach", "-quiet", "-force", mountPoint.toString()))
                break
            }
            Thread.sleep(AttachRetryDelayMillis)
        }
        Files.deleteIfExists(mountPoint)
    }

    private fun singleApp(mountPoint: Path): Path {
        val apps = Files.list(mountPoint).use { entries -> entries.filter { it.name.endsWith(".app") }.toList() }
        if (apps.size != 1) fail("the DMG must contain exactly one .app")
        return apps.single()
    }

    private fun checkApp(app: Path, version: ReleaseVersion) {
        val files = Files.walk(app).use { stream ->
            stream.filter {
                Files.isRegularFile(it) && !Files.isSymbolicLink(it)
            }.toList()
        }
        files.filter(::isMachO).forEach { file ->
            val archs = exec(listOf("lipo", "-archs", file.toString()))
            if (archs.exitCode != 0) fail("lipo failed for ${app.relativize(file)}")
            if (archs.output.trim().split(Regex("\\s+")).toSet() != setOf("arm64")) {
                fail("not arm64-only (${archs.output.trim()}): ${app.relativize(file)}")
            }
        }
        val codesign = exec(listOf("codesign", "--verify", "--deep", "--strict", app.toString()))
        if (codesign.exitCode != 0) fail("codesign --verify --deep --strict failed: ${codesign.output.trim()}")
        val bundleVersion = exec(
            listOf(
                "/usr/libexec/PlistBuddy",
                "-c",
                "Print :CFBundleShortVersionString",
                app.resolve("Contents/Info.plist").toString()
            )
        ).output.trim()
        if (bundleVersion != version.macBundleVersion) {
            fail("CFBundleShortVersionString is $bundleVersion, not ${version.macBundleVersion}")
        }
        val jars = files.filter { it.name.endsWith(".jar") }
        val versionResource = readJarEntry(jars, VersionResource)?.let { bytes ->
            Properties().apply { load(bytes.inputStream()) }.getProperty("telvy.version")
        }
        if (versionResource != version.text) fail("$VersionResource has $versionResource, not ${version.text}")
        checkNatives(app, jars)
    }

    private fun checkNatives(app: Path, jars: List<Path>) {
        val manifest = readJarEntry(jars, NativesManifest) ?: fail("libmpv natives manifest missing")
        val dir = app.resolve(NativesDir)
        val entries = manifest.decodeToString().lines().filter { it.isNotBlank() && !it.startsWith("#") }
        if (entries.none { it.endsWith("  libmpv.2.dylib") }) fail("natives manifest does not list libmpv")
        entries.forEach { line ->
            val hash = line.substringBefore("  ")
            val path = line.substringAfter("  ")
            val file = dir.resolve(path).normalize()
            if (!file.startsWith(dir) || !Files.isRegularFile(file) || sha256(file) != hash) {
                fail("libmpv natives do not match their manifest: $path")
            }
        }
        env.stdout.println("libmpv natives: ${entries.size} files verified")
    }

    private fun readJarEntry(jars: List<Path>, name: String): ByteArray? = jars.firstNotNullOfOrNull { jar ->
        ZipFile(jar.toFile()).use { zip ->
            zip.getEntry(name)?.let {
                zip.getInputStream(it).use { input -> input.readBytes() }
            }
        }
    }

    private fun isMachO(file: Path): Boolean {
        val header = Files.newInputStream(file).use { it.readNBytes(MagicBytes) }
        if (header.size < MagicBytes) return false
        val magic = header.fold(0L) { acc, byte -> (acc shl Byte.SIZE_BITS) or (byte.toLong() and ByteMask) }
        return magic in MachOMagics
    }

    internal companion object {
        const val VersionResource = "telvy-version.properties"
        const val NativesManifest = "tv/telvy/player/mpv/mpv-natives.sha256"
        const val NativesDir = "Contents/app/resources/natives/mpv"
        private const val MagicBytes = 4
        private const val ByteMask = 0xFFL
        private const val AttachRetries = 10
        private const val LicenseAnswers = 8
        private const val AttachRetryDelayMillis = 3000L

        /** Thin 32/64-bit Mach-O in either byte order, and fat binaries (also 0xCAFEBABE, never a loose class file). */
        private val MachOMagics = setOf(0xFEEDFACEL, 0xFEEDFACFL, 0xCEFAEDFEL, 0xCFFAEDFEL, 0xCAFEBABEL, 0xCAFEBABFL)

        fun isMacOs(): Boolean = System.getProperty("os.name").startsWith("Mac")
    }
}
