package tv.telvy.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SettingKeyTest {
    @Test
    fun ac24SecretLookingNamesAreRejected() {
        listOf(
            "access_token", "refreshToken", "TOKEN", "client_secret", "SecretSauce", "password", "user_passwords",
            "cookie_jar", "Cookies", "credential", "googleCredentials", "auth", "auth_state", "authState", "AUTH-CODE",
            "oauth", "google.oauth.code", "userAuth", "OAuthCode",
            "oauth2_state", "oauth2Code", "OAuth2State", "auth2fa", "v2auth",
        ).forEach { name ->
            assertFailsWith<IllegalArgumentException>(name) { SettingKey.BooleanKey(name, false) }
            assertFailsWith<IllegalArgumentException>(name) { SettingKey.IntKey(name, 0) }
            assertFailsWith<IllegalArgumentException>(name) { SettingKey.FloatKey(name, 0f) }
            assertFailsWith<IllegalArgumentException>(name) { SettingKey.StringKey(name, "") }
        }
    }

    @Test
    fun ac24WordsMerelyContainingAuthAreAllowed() {
        val allowed = listOf(
            "show_author",
            "authorName",
            "authority_hint",
            "autoplay",
            "playback_speed",
            "sponsorblock_enabled",
            "author2_name",
            "h264_preferred",
        )
        allowed.forEach { assertEquals(it, SettingKey.BooleanKey(it, true).name) }
    }

    @Test
    fun blankNameIsRejected() {
        assertFailsWith<IllegalArgumentException> { SettingKey.StringKey(" ", "") }
    }
}
