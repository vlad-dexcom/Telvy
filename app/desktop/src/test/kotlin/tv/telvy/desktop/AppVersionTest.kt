package tv.telvy.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

/** packaging AC-5: the packaged app reports the build-resource version, `dev` when not packaged. */
class AppVersionTest {
    private fun resource(text: String) = { text.byteInputStream() }

    @Test
    fun packagingAc5PackagedAppReadsTheVersionResourceNotTheBundleVersion() {
        assertEquals("0.1.0", appVersion(jpackageVersion = "1.0.100", resource = resource("telvy.version=0.1.0\n")))
    }

    @Test
    fun packagingAc5NotPackagedIsDev() {
        assertEquals("dev", appVersion(jpackageVersion = null, resource = resource("telvy.version=0.1.0\n")))
    }

    @Test
    fun packagingAc5MissingResourceIsDev() {
        assertEquals("dev", appVersion(jpackageVersion = "1.0.100", resource = { null }))
    }

    @Test
    fun packagingAc5TheBuiltJarContainsTheGradleVersion() {
        val properties = java.util.Properties()
        AppVersionTest::class.java.getResourceAsStream("/telvy-version.properties").use { properties.load(it) }
        assertEquals(System.getProperty("telvy.expectedVersion"), properties.getProperty("telvy.version"))
    }
}
