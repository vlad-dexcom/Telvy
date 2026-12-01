@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.auth

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.model.Account
import tv.telvy.core.testing.UnavailableSecureStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Signs in one account whose profile has [externalId]; returns it. */
suspend fun AuthEnv.signInAccount(
    repository: DefaultAuthRepository,
    externalId: String = "gaia-1",
    access: String = Access1,
    refresh: String = Refresh1,
): Account {
    profiles.result = tv.telvy.core.common.AppResult.Success(profile(externalId))
    google.deviceCodeReply = deviceCode()
    google.pollReplies += tokens(access, refresh)
    val last = repository.signIn().last()
    return assertIs<DeviceFlowState.SignedIn>(last, "sign-in result").account
}

class DeviceFlowTest {
    @Test
    fun ac1UnavailableStorageRefusesBeforeAnyRequest() = runTest {
        val env = AuthEnv(this)
        val states = env.repository(UnavailableSecureStorage()).signIn().toList()
        assertEquals(listOf<DeviceFlowState>(DeviceFlowState.Failed(AuthError.SecureStorageUnavailable)), states)
        assertTrue(env.engine.requestHistory.isEmpty())
    }

    @Test
    fun ac1StorageThatTurnsUnavailableAlsoRefuses() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        repository.awaitLoaded()
        env.storage.available = false
        assertEquals(DeviceFlowState.Failed(AuthError.SecureStorageUnavailable), repository.signIn().last())
        assertTrue(env.engine.requestHistory.isEmpty())
    }

    @Test
    fun ac2RequestsCarryExactlyTheEmbeddedClient() = runTest {
        val env = AuthEnv(this)
        env.signInAccount(env.repository())
        val codeRequest = env.google.on("/device/code").single()
        assertEquals("https://oauth2.googleapis.com/device/code", codeRequest.url.toString())
        assertEquals(
            mapOf("client_id" to listOf(YouTubeTvOAuthClient.CLIENT_ID), "scope" to listOf(YouTubeTvOAuthClient.SCOPE)),
            codeRequest.form.entries().associate { it.key to it.value },
        )
        val poll = env.google.polls.single()
        assertEquals("https://oauth2.googleapis.com/token", poll.url.toString())
        assertEquals(YouTubeTvOAuthClient.CLIENT_ID, poll.form["client_id"])
        assertEquals(YouTubeTvOAuthClient.CLIENT_SECRET, poll.form["client_secret"])
        assertEquals(DeviceCodeValue, poll.form["device_code"])
        assertEquals(YouTubeTvOAuthClient.DEVICE_GRANT_TYPE, poll.form["grant_type"])
        assertEquals(setOf("client_id", "client_secret", "device_code", "grant_type"), poll.form.names())
    }

    @Test
    fun ac3HappyPath() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        env.google.pollReplies += listOf(
            oauthError("authorization_pending", 428),
            oauthError("authorization_pending", 428),
            tokens(),
        )
        val start = env.clock.now()
        repository.signIn().test {
            assertEquals(DeviceFlowState.RequestingCode, awaitItem())
            assertEquals(
                DeviceFlowState.AwaitingUser(
                    userCode = UserCode,
                    verificationUrl = "https://www.google.com/device",
                    qrContent = "https://www.google.com/device",
                    expiresAt = start + 1800.seconds,
                ),
                awaitItem(),
            )
            val signedIn = assertIs<DeviceFlowState.SignedIn>(awaitItem())
            awaitComplete()
            assertEquals(idFor("gaia-1"), signedIn.account.id)
            assertEquals("Jane Doe", signedIn.account.displayName)
            assertEquals(
                listOf(AuthAccount(signedIn.account, AccountStatus.SignedIn)),
                repository.accounts.value,
            )
            assertEquals(signedIn.account, repository.activeAccount.value)
        }
        assertEquals(3, env.google.polls.size)
        assertEquals(listOf(Access1), env.profiles.tokens.map { it.value })
    }

    @Test
    fun ac4PollsRespectIntervalAndSlowDown() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = deviceCode(interval = null)
        env.google.pollReplies += listOf(
            oauthError("authorization_pending", 428),
            oauthError("slow_down", 428),
            oauthError("authorization_pending", 428),
            oauthError("authorization_pending", 428),
            tokens(),
        )
        assertIs<DeviceFlowState.SignedIn>(env.repository().signIn().last())
        val start = env.google.on("/device/code").single().atMs
        val times = env.google.polls.map { it.atMs - start }
        // Default 5 s; after slow_down every following poll is 10 s apart.
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 30_000L, 40_000L), times)
    }

    @Test
    fun ac4ServerIntervalIsUsed() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = deviceCode(interval = 7)
        env.google.pollReplies += listOf(oauthError("authorization_pending", 428), tokens())
        env.repository().signIn().last()
        val start = env.google.on("/device/code").single().atMs
        assertEquals(listOf(7_000L, 14_000L), env.google.polls.map { it.atMs - start })
    }

    @Test
    fun ac5ErrorMapping() = runTest {
        val cases = listOf(
            oauthError("access_denied", 403) to AuthError.AccessDenied,
            oauthError("expired_token") to AuthError.CodeExpired,
            oauthError("invalid_client", 401) to AuthError.ClientRejected,
            oauthError("unauthorized_client") to AuthError.ClientRejected,
        )
        cases.forEach { (reply, expected) ->
            val env = AuthEnv(this)
            env.google.pollReplies += reply
            assertEquals(DeviceFlowState.Failed(expected), env.repository().signIn().last())
        }
    }

    @Test
    fun ac5UnknownErrorAndMalformedJsonAreProtocolWithoutBody() = runTest {
        val secretBody = """{"error":"weird","error_description":"$DeviceCodeValue"}"""
        listOf(Reply.Json(400, secretBody), ok("""{"access_token": "$Access1" """), ok("<html>$Access1</html>"))
            .forEach { reply ->
                val env = AuthEnv(this)
                env.google.pollReplies += reply
                val failed = assertIs<DeviceFlowState.Failed>(env.repository().signIn().last())
                val message = assertIs<AuthError.Protocol>(failed.error).message
                assertFalse(DeviceCodeValue in message || Access1 in message || "html" in message, message)
            }
    }

    @Test
    fun ac5ClientRejectedOnDeviceCodeRequest() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = oauthError("invalid_client", 401)
        assertEquals(DeviceFlowState.Failed(AuthError.ClientRejected), env.repository().signIn().last())
    }

    @Test
    fun ac5ExpiryWithoutAnswerStopsPolling() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = deviceCode(interval = 5, expiresIn = 60)
        assertEquals(DeviceFlowState.Failed(AuthError.CodeExpired), env.repository().signIn().last())
        val start = env.google.on("/device/code").single().atMs
        val pollsBefore = env.google.polls.size
        assertTrue(env.google.polls.all { it.atMs - start < 60_000L })
        advanceTimeBy(10.minutes)
        assertEquals(pollsBefore, env.google.polls.size)
    }

    @Test
    fun ac6TransientErrorsNeverEndTheFlowWhileTheCodeIsValid() = runTest {
        val env = AuthEnv(this)
        env.google.pollReplies += listOf(
            Reply.Io,
            Reply.Json(503, "{}"),
            oauthError("authorization_pending", 428),
            Reply.Io,
            Reply.Json(500, "{}"),
            tokens(),
        )
        assertIs<DeviceFlowState.SignedIn>(env.repository().signIn().last())

        // Android 17 blocks the network of a backgrounded app: every poll fails while the user is in the browser,
        // and the answer must still be picked up once the app is back in the foreground.
        val background = AuthEnv(this)
        background.google.pollReplies += List(20) { Reply.Io } + tokens()
        assertIs<DeviceFlowState.SignedIn>(background.repository().signIn().last())
        assertEquals(21, background.google.polls.size)
    }

    @Test
    fun ac6ConnectionProblemIsReportedAfterThreeFailuresAndClearedOnAnswer() = runTest {
        val env = AuthEnv(this)
        env.google.pollReplies += listOf(
            Reply.Io,
            Reply.Json(502, "{}"),
            Reply.Io,
            Reply.Io,
            oauthError("authorization_pending", 428),
            tokens(),
        )
        val awaiting = env.repository().signIn().toList().filterIsInstance<DeviceFlowState.AwaitingUser>()
        assertEquals(listOf(false, true, false), awaiting.map { it.connectionProblem })
        assertEquals(1, awaiting.map { it.copy(connectionProblem = false) }.toSet().size)
    }

    @Test
    fun ac6OfflineUntilExpiryEndsAsCodeExpired() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = deviceCode(expiresIn = 60)
        repeat(100) { env.google.pollReplies += Reply.Io }
        assertEquals(DeviceFlowState.Failed(AuthError.CodeExpired), env.repository().signIn().last())
    }

    @Test
    fun ac6NonNetworkClientFailuresAreNotReportedAsNetwork() = runTest {
        val polling = AuthEnv(this)
        polling.google.pollReplies += Reply.Crash
        val failed = assertIs<DeviceFlowState.Failed>(polling.repository().signIn().last())
        assertIs<AuthError.Protocol>(failed.error)
        assertEquals(1, polling.google.polls.size)

        val code = AuthEnv(this)
        code.google.deviceCodeReply = Reply.Crash
        assertIs<AuthError.Protocol>(assertIs<DeviceFlowState.Failed>(code.repository().signIn().last()).error)

        val offline = AuthEnv(this)
        offline.google.deviceCodeReply = Reply.Io
        assertIs<AuthError.Network>(assertIs<DeviceFlowState.Failed>(offline.repository().signIn().last()).error)
    }

    @Test
    fun ac7CancellingTheCollectorStopsPolling() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val job = launch { repository.signIn().collect { } }
        advanceTimeBy(12.seconds)
        runCurrent()
        assertEquals(2, env.google.polls.size)
        job.cancel()
        advanceTimeBy(5.minutes)
        assertEquals(2, env.google.polls.size)
    }

    @Test
    fun ac7SecondCollectionCancelsTheFirst() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        val first = mutableListOf<DeviceFlowState>()
        val firstJob = launch { repository.signIn().collect { first += it } }
        advanceTimeBy(11.seconds)
        runCurrent()
        val firstPolls = env.google.polls.size
        assertEquals(2, firstPolls)
        val secondJob = launch { repository.signIn().collect { } }
        runCurrent()
        assertTrue(firstJob.isCompleted, "first flow completes when pre-empted")
        advanceTimeBy(1.minutes)
        runCurrent()
        // Only the second flow polls now: every 5 s from its start.
        assertEquals(firstPolls + 12, env.google.polls.size)
        assertIs<DeviceFlowState.AwaitingUser>(first.last())
        secondJob.cancel()
    }

    @Test
    fun ac8TenSignedInAccountsRefuseWithoutRequests() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        repeat(AuthRepository.MAX_ACCOUNTS) { env.signInAccount(repository, "gaia-$it", refresh = "1//r-$it") }
        val before = env.engine.requestHistory.size
        assertEquals(DeviceFlowState.Failed(AuthError.TooManyAccounts), repository.signIn().last())
        assertEquals(before, env.engine.requestHistory.size)
    }

    @Test
    fun ac8WithOneReauthAccountOnlyThatAccountMaySignInAgain() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        repeat(AuthRepository.MAX_ACCOUNTS) { env.signInAccount(repository, "gaia-$it", refresh = "1//r-$it") }
        val stale = idFor("gaia-3")
        env.google.refreshReplies += oauthError("invalid_grant")
        val rejected = repository.refreshAfterRejection(stale, tv.telvy.core.security.Secret(Access1))
        assertEquals(TokenResult.ReauthRequired, rejected)

        // A different new account: polled, then refused and its refresh token revoked.
        env.profiles.result = tv.telvy.core.common.AppResult.Success(profile("gaia-new"))
        env.google.pollReplies += tokens(Access2, "1//r-new")
        assertEquals(DeviceFlowState.Failed(AuthError.TooManyAccounts), repository.signIn().last())
        assertEquals(listOf("1//r-new"), env.google.revokes.map { it.form["token"] })
        assertEquals(AuthRepository.MAX_ACCOUNTS, repository.accounts.value.size)

        // The stale account itself: replaced in place.
        val account = env.signInAccount(repository, "gaia-3", refresh = "1//r-3b")
        assertEquals(stale, account.id)
        assertEquals(3, repository.accounts.value.indexOfFirst { it.account.id == stale })
        assertEquals(AccountStatus.SignedIn, repository.accounts.value[3].status)
    }

    @Test
    fun ac9ServerUrlsAreValidated() = runTest {
        val cases = listOf(
            Triple("https://www.google.com/device", "https://www.google.com/device?user_code=X", true),
            Triple("https://youtube.com/activate", null, true),
            Triple("http://www.google.com/device", null, false),
            Triple("https://evil.com/device", "https://evil.com/?code=1", false),
            Triple("https://www.google.com.evil.com/device", null, false),
            Triple("https://accounts.google.com/device", null, false),
            Triple("https://www.google.com@evil.com/", null, false),
            Triple("https://www.google.com:8443/device", null, false),
            Triple("javascript:alert(1)", null, false),
        )
        cases.forEach { (url, complete, valid) ->
            val env = AuthEnv(this)
            env.google.deviceCodeReply = deviceCode(verificationUrl = url, complete = complete)
            env.google.pollReplies += oauthError("access_denied", 403)
            val awaiting = env.repository().signIn().toList().filterIsInstance<DeviceFlowState.AwaitingUser>().single()
            val expectedUrl = if (valid) url else DeviceAuthorization.FALLBACK_VERIFICATION_URL
            assertEquals(expectedUrl, awaiting.verificationUrl, url)
            assertEquals(if (valid && complete != null) complete else expectedUrl, awaiting.qrContent, url)
        }
    }

    @Test
    fun ac9MalformedOrOversizedUrlsFallBackWithoutThrowing() = runTest {
        val malformed = listOf("https://www.google.com:abc/device", "https://www.goo gle.com/device", "https://[::1")
        val oversized = "https://www.google.com/device?user_code=$UserCode&pad=" + "x".repeat(3000)
        (malformed.map { it to "$it?user_code=$UserCode" } + listOf("https://www.google.com/device" to oversized))
            .forEach { (url, complete) ->
                val env = AuthEnv(this)
                env.google.deviceCodeReply = deviceCode(verificationUrl = url, complete = complete)
                env.google.pollReplies += tokens()
                val states = env.repository().signIn().toList()
                val awaiting = states.filterIsInstance<DeviceFlowState.AwaitingUser>().single()
                val expectedUrl = if (url in malformed) DeviceAuthorization.FALLBACK_VERIFICATION_URL else url
                assertEquals(expectedUrl, awaiting.verificationUrl, url)
                assertEquals(expectedUrl, awaiting.qrContent, url)
                assertIs<DeviceFlowState.SignedIn>(states.last())
                assertTrue(env.logs.entries.none { UserCode in it.message })
            }
    }

    @Test
    fun ac5ExpiryIsReportedExactlyAtExpiresAt() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = deviceCode(interval = 5, expiresIn = 12)
        val start = testScheduler.currentTime
        assertEquals(DeviceFlowState.Failed(AuthError.CodeExpired), env.repository().signIn().last())
        assertEquals(12_000L, testScheduler.currentTime - start)
        assertEquals(2, env.google.polls.size)
    }

    @Test
    fun ac9InvalidCompleteUriFallsBackToVerificationUrl() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = deviceCode(complete = "https://phish.example/device?code=1")
        env.google.pollReplies += oauthError("access_denied", 403)
        val awaiting = env.repository().signIn().toList().filterIsInstance<DeviceFlowState.AwaitingUser>().single()
        assertEquals("https://www.google.com/device", awaiting.qrContent)
    }

    @Test
    fun ac10PersistFailureRevokesAndReportsStorageUnavailable() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        repository.awaitLoaded()
        env.storage.failPut = { true }
        env.google.pollReplies += tokens()
        assertEquals(DeviceFlowState.Failed(AuthError.SecureStorageUnavailable), repository.signIn().last())
        assertEquals(listOf(Refresh1), env.google.revokes.map { it.form["token"] })
        assertTrue(repository.accounts.value.isEmpty())
        assertEquals(null, repository.activeAccount.value)
    }

    @Test
    fun ac13ProfileFailureStillSignsInWithRandomExternalId() = runTest {
        val env = AuthEnv(this)
        val repository = env.repository()
        env.profiles.result = profileFailure
        env.google.pollReplies += tokens()
        val account = assertIs<DeviceFlowState.SignedIn>(repository.signIn().last()).account
        assertEquals("", account.displayName)
        assertEquals(null, account.email)
        assertTrue(Regex("[0-9a-f]{32}").matches(account.id))

        val other = AuthEnv(this)
        other.profiles.result = profileFailure
        other.google.pollReplies += tokens()
        val second = assertIs<DeviceFlowState.SignedIn>(other.repository().signIn().last()).account
        assertTrue(account.id != second.id, "random external ids differ")
    }

    @Test
    fun ac5DeviceCodeNetworkFailure() = runTest {
        val env = AuthEnv(this)
        env.google.deviceCodeReply = Reply.Io
        val failed = assertIs<DeviceFlowState.Failed>(env.repository().signIn().last())
        assertIs<AppError.Network>(assertIs<AuthError.Network>(failed.error).error)
    }
}
