package tv.telvy.tools.release

import com.android.apksig.ApkSigner
import com.android.apksig.KeyConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A throw-away signing key made with `keytool` in a temporary directory (never a real key). */
internal class TestSigner(dir: File, name: String) {
    val privateKey: PrivateKey
    val certificate: X509Certificate

    init {
        val store = File(dir, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        sh(
            dir, keytool, "-genkeypair", "-keystore", store.path, "-storetype", "PKCS12", "-storepass", Password,
            "-keypass", Password, "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
            "-dname", "CN=$name throw-away test key"
        )
        val keyStore = KeyStore.getInstance(
            "PKCS12"
        ).apply { store.inputStream().use { load(it, Password.toCharArray()) } }
        privateKey = keyStore.getKey(name, Password.toCharArray()) as PrivateKey
        certificate = keyStore.getCertificate(name) as X509Certificate
        store.delete()
    }

    val certSha256: String get() = sha256(certificate.encoded)

    private companion object {
        const val Password = "throw-away-test-only"
    }
}

/** APK signature schemes of a fixture. */
internal data class Schemes(val v1: Boolean = false, val v2: Boolean = true, val v3: Boolean = true)

/** The manifest fields AC-8 checks. */
internal data class FixtureManifest(
    val packageName: String = "tv.telvy",
    val versionCode: Int = 100,
    val versionName: String = "0.1.0",
    val debuggable: Boolean = false,
    val testOnly: Boolean = false,
    val permissions: List<String> = listOf(ApkCheck.InstallPermission),
)

internal object FixtureApk {
    /** Writes an APK with [manifest], signed by [signers] with the given schemes (none = unsigned). */
    fun write(
        file: File,
        manifest: FixtureManifest = FixtureManifest(),
        signers: List<TestSigner> = emptyList(),
        schemes: Schemes = Schemes(),
    ) {
        val unsigned = if (signers.isEmpty()) file else File(file.path + ".unsigned")
        ZipOutputStream(unsigned.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(BinaryXml.manifest(manifest))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000".toByteArray())
            zip.closeEntry()
        }
        if (signers.isEmpty()) return
        val configs = signers.mapIndexed { index, signer ->
            ApkSigner.SignerConfig.Builder(
                "signer$index",
                KeyConfig.Jca(signer.privateKey),
                listOf(signer.certificate)
            ).build()
        }
        ApkSigner.Builder(configs).setInputApk(unsigned).setOutputApk(file).setMinSdkVersion(MinSdk)
            .setV1SigningEnabled(
                schemes.v1
            ).setV2SigningEnabled(schemes.v2).setV3SigningEnabled(schemes.v3).setV4SigningEnabled(false)
            .setDebuggableApkPermitted(true).setCreatedBy("telvy-test").build().sign()
        unsigned.delete()
    }

    const val MinSdk = 28
}

/** Minimal Android binary XML (AXML) writer for test manifests. */
internal object BinaryXml {
    private const val AndroidNs = "http://schemas.android.com/apk/res/android"
    private val AttributeIds = linkedMapOf(
        "name" to 0x01010003,
        "debuggable" to 0x0101000f,
        "minSdkVersion" to 0x0101020c,
        "versionCode" to 0x0101021b,
        "versionName" to 0x0101021c,
        "testOnly" to 0x01010272,
    )
    private const val TypeString = 0x03
    private const val TypeIntDec = 0x10
    private const val TypeBoolean = 0x12
    private const val NoIndex = -1

    private class Attribute(val android: Boolean, val name: String, val type: Int, val data: Int, val raw: String?)

    private class Element(val name: String, val attributes: List<Attribute>, val children: List<Element> = emptyList())

    private val strings = mutableListOf<String>()

    private fun index(text: String): Int =
        strings.indexOf(text).takeIf { it >= 0 } ?: strings.size.also { strings += text }

    private fun string(name: String, value: String) = Attribute(true, name, TypeString, 0, value)

    fun manifest(m: FixtureManifest): ByteArray = synchronized(this) {
        strings.clear()
        AttributeIds.keys.forEach(::index)
        val root = Element(
            "manifest",
            listOf(
                Attribute(false, "package", TypeString, 0, m.packageName),
                Attribute(true, "versionCode", TypeIntDec, m.versionCode, null),
                string("versionName", m.versionName),
            ),
            listOf(Element("uses-sdk", listOf(Attribute(true, "minSdkVersion", TypeIntDec, FixtureApk.MinSdk, null)))) +
                m.permissions.map { Element("uses-permission", listOf(string("name", it))) } +
                Element(
                    "application",
                    listOf(
                        Attribute(true, "debuggable", TypeBoolean, if (m.debuggable) -1 else 0, null),
                        Attribute(true, "testOnly", TypeBoolean, if (m.testOnly) -1 else 0, null),
                    ),
                ),
        )
        index("android")
        index(AndroidNs)
        val body = ByteArrayOutputStream()
        body.write(chunk(0x0100, 16, ints(1, NoIndex, index("android"), index(AndroidNs))))
        writeElement(body, root)
        body.write(chunk(0x0101, 16, ints(1, NoIndex, index("android"), index(AndroidNs))))
        val pool = stringPool()
        val resourceMap = chunk(0x0180, 8, ints(*AttributeIds.values.toIntArray()))
        val content = pool + resourceMap + body.toByteArray()
        return header(0x0003, 8, 8 + content.size) + content
    }

    private fun writeElement(out: ByteArrayOutputStream, element: Element) {
        val attributes = element.attributes.sortedBy {
            if (it.android) {
                AttributeIds.getValue(
                    it.name
                )
            } else {
                Int.MAX_VALUE
            }
        }
        val ext = ByteBuffer.allocate(20 + 20 * attributes.size).order(ByteOrder.LITTLE_ENDIAN)
        ext.putInt(NoIndex).putInt(index(element.name))
        ext.putShort(20).putShort(20).putShort(attributes.size.toShort()).putShort(0).putShort(0).putShort(0)
        attributes.forEach { attribute ->
            val raw = attribute.raw?.let(::index) ?: NoIndex
            ext.putInt(if (attribute.android) index(AndroidNs) else NoIndex).putInt(index(attribute.name)).putInt(raw)
            ext.putShort(
                8
            ).put(0).put(attribute.type.toByte()).putInt(if (attribute.raw != null) raw else attribute.data)
        }
        out.write(chunk(0x0102, 16, ints(1, NoIndex) + ext.array()))
        element.children.forEach { writeElement(out, it) }
        out.write(chunk(0x0103, 16, ints(1, NoIndex, NoIndex, index(element.name))))
    }

    private fun stringPool(): ByteArray {
        val data = ByteArrayOutputStream()
        val offsets = strings.map { text ->
            val offset = data.size()
            val chars = ByteBuffer.allocate(2 + text.length * 2 + 2).order(ByteOrder.LITTLE_ENDIAN)
            chars.putShort(text.length.toShort())
            text.forEach { chars.putChar(it) }
            chars.putShort(0)
            data.write(chars.array())
            offset
        }
        while (data.size() % 4 != 0) data.write(0)
        val headerSize = 28
        val stringsStart = headerSize + 4 * strings.size
        val fields = ints(strings.size, 0, 0, stringsStart, 0)
        val payload = fields + ints(*offsets.toIntArray()) + data.toByteArray()
        return header(0x0001, headerSize, 8 + payload.size) + payload
    }

    private fun chunk(type: Int, headerSize: Int, payload: ByteArray): ByteArray =
        header(type, headerSize, 8 + payload.size) + payload

    private fun header(type: Int, headerSize: Int, size: Int): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(type.toShort()).putShort(headerSize.toShort())
            .putInt(size).array()

    private fun ints(vararg values: Int): ByteArray {
        val buffer = ByteBuffer.allocate(4 * values.size).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putInt(it) }
        return buffer.array()
    }
}
