package tv.telvy.tools.release

import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** packaging AC-5/AC-11 (macOS only): check-dmg on fixture DMGs built with cc, codesign and hdiutil. */
class DmgCheckTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Before
    fun macOsOnly() {
        assumeTrue("AC-11 check-dmg runs only on macOS (hdiutil, lipo, codesign); skipped here", DmgCheck.isMacOs())
    }

    private fun compile(out: File, vararg flags: String) {
        val source = File(temp.root, "stub.c").apply {
            writeText("int main(void) { return 0; }\nint telvy_stub(void) { return 1; }\n")
        }
        sh(temp.root, "cc", *flags, "-o", out.path, source.path)
    }

    /** Builds `Telvy.app` (ad-hoc signed) into a fresh folder and returns the DMG made from it. */
    private fun dmg(
        name: String,
        archs: List<String> = listOf("arm64"),
        bundleVersion: String = "1.0.100",
        resourceVersion: String = "0.1.0",
        tamperAfterSigning: Boolean = false,
    ): File {
        val source = temp.newFolder(name)
        val contents = File(source, "Telvy.app/Contents").apply { mkdirs() }
        File(contents, "Info.plist").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
            |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            |<plist version="1.0"><dict>
            |<key>CFBundleExecutable</key><string>Telvy</string>
            |<key>CFBundleIdentifier</key><string>tv.telvy.desktop.test</string>
            |<key>CFBundlePackageType</key><string>APPL</string>
            |<key>CFBundleShortVersionString</key><string>$bundleVersion</string>
            |<key>CFBundleVersion</key><string>$bundleVersion</string>
            |</dict></plist>
            |
            """.trimMargin(),
        )
        compile(
            File(contents, "MacOS/Telvy").apply {
                parentFile.mkdirs()
            },
            *archs.flatMap { listOf("-arch", it) }.toTypedArray()
        )
        val natives = File(contents, "app/resources/natives/mpv").apply { mkdirs() }
        val lib = File(natives, "libmpv.2.dylib")
        compile(lib, "-arch", "arm64", "-dynamiclib")
        File(natives, "licenses").mkdirs()
        File(natives, "licenses/mpv-Copyright").writeText("license\n")
        val nativesManifest = "# platform=macos-arm64\n${sha256(lib.toPath())}  libmpv.2.dylib\n" +
            "${sha256("license\n".toByteArray())}  licenses/mpv-Copyright\n"
        ZipOutputStream(File(contents, "app/desktop.jar").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(DmgCheck.VersionResource))
            zip.write("telvy.version=$resourceVersion\n".toByteArray())
            zip.putNextEntry(ZipEntry(DmgCheck.NativesManifest))
            zip.write(nativesManifest.toByteArray())
            zip.closeEntry()
        }
        sh(source, "codesign", "--force", "--deep", "--sign", "-", "Telvy.app")
        if (tamperAfterSigning) File(natives, "licenses/mpv-Copyright").appendText("changed\n")
        val dmg = File(temp.root, "$name.dmg")
        sh(
            temp.root, "hdiutil", "create", "-quiet", "-volname", "Telvy", "-srcfolder", source.path, "-format", "UDZO",
            dmg.path
        )
        return dmg
    }

    private fun check(dmg: File): Pair<Int, String> {
        val harness = ToolHarness(temp.root.toPath())
        val code = harness.run("check-dmg", "--dmg", dmg.name, "--version", "0.1.0")
        return code to harness.stdout + harness.stderr
    }

    @Test
    fun packagingAc11AcceptsAnArm64AdHocSignedAppWithTheRightVersions() {
        val (code, output) = check(dmg("good"))
        assertEquals(0, code, output)
        assertContains(output, "libmpv natives: 2 files verified")
        assertContains(output, "check-dmg OK: 0.1.0 (bundle 1.0.100), arm64 only")
    }

    @Test
    fun packagingAc11RejectsAnX86Slice() {
        val (code, output) = check(dmg("universal", archs = listOf("arm64", "x86_64")))
        assertEquals(1, code, output)
        assertContains(output, "not arm64-only")
    }

    @Test
    fun packagingAc11RejectsABrokenCodeSignature() {
        val (code, output) = check(dmg("tampered", tamperAfterSigning = true))
        assertEquals(1, code, output)
        assertContains(output, "codesign --verify --deep --strict failed")
    }

    @Test
    fun packagingAc5Ac11RejectsWrongBundleOrResourceVersion() {
        val bundle = check(dmg("bundle", bundleVersion = "1.0.0"))
        assertEquals(1, bundle.first, bundle.second)
        assertContains(bundle.second, "CFBundleShortVersionString is 1.0.0, not 1.0.100")
        val resource = check(dmg("resource", resourceVersion = "0.0.9"))
        assertEquals(1, resource.first, resource.second)
        assertContains(resource.second, "telvy-version.properties has 0.0.9, not 0.1.0")
    }
}
