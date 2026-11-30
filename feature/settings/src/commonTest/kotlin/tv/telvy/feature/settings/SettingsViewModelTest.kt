package tv.telvy.feature.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.navigation.LicensesRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.player.api.SegmentAction
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel

    @BeforeTest
    fun installSink() {
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Log.sink = previousSink
        Log.minLevel = previousLevel
        Dispatchers.resetMain()
    }

    /** AC-6: a toggle writes its key, and a change made through Settings elsewhere is reflected. */
    @Test
    fun ac6TogglesWriteAndReflectExternalChanges() = runTest {
        val h = Harness().start(this)
        h.vm.set(AppSettings.SearchSuggestionsEnabled, false)
        advanceUntilIdle()
        assertEquals(false, h.settings.values.value["search_suggestions_enabled"])
        assertFalse(h.state.search.suggestionsEnabled)
        h.settings.set(AppSettings.AutoplayNext, false)
        h.settings.set(AppSettings.UpdateAutoCheck, false)
        advanceUntilIdle()
        assertFalse(h.state.playback.autoplayNext)
        assertFalse(h.state.about.autoCheck)
    }

    /** AC-7: choice rows offer the §3.6 values; stored invalid values show the default and are not rewritten. */
    @Test
    fun ac7ChoiceValuesAndInvalidStoredValues() = runTest {
        assertEquals(listOf(0, 144, 240, 360, 480, 720, 1080, 1440, 2160, 4320), SettingsRegistry.MaxHeights)
        assertEquals(listOf("", "AV1", "VP9", "H264"), SettingsRegistry.Codecs)
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f), SettingsRegistry.Speeds)
        assertEquals((0..5000 step 500).toList(), SettingsRegistry.AfrPauses)
        assertTrue(SettingsRegistry.ContentLanguages.size >= 15)
        val accepts = SettingsRegistry.entryOf(AppSettings.SubtitleLanguage)!!
        assertTrue(SettingsRegistry.ContentLanguages.all { accepts.accepts(it) })
        val settings = FakeSettings(mapOf("preferred_codec" to "XYZ", "playback_speed" to 9f, "afr_pause_ms" to 7))
        val h = Harness(settings = settings).start(this)
        assertEquals("", h.state.playback.codec)
        assertEquals(1f, h.state.playback.speed)
        assertEquals(0, h.state.playback.afrPauseMs)
        assertEquals(0, settings.writes)
        assertEquals("XYZ", settings.values.value["preferred_codec"])
        h.vm.set(AppSettings.PreferredCodec, "AV1")
        h.vm.set(AppSettings.PlaybackSpeed, 1.5f)
        advanceUntilIdle()
        assertEquals("AV1", h.state.playback.codec)
        assertEquals(1.5f, h.state.playback.speed)
        // An invalid choice is never written.
        h.vm.set(AppSettings.PlaybackSpeed, 9f)
        advanceUntilIdle()
        assertEquals(1.5f, settings.values.value["playback_speed"])
    }

    /** AC-8: the software-decoding and AFR rows are hidden by the environment; their stored values are kept. */
    @Test
    fun ac8HiddenRowsKeepValues() = runTest {
        val settings = FakeSettings(mapOf("software_decoding" to "on", "afr_enabled" to true, "afr_pause_ms" to 1000))
        val env = testEnvironment.copy(afrSupported = false, softwareDecodingConfigurable = false)
        val h = Harness(settings = settings, environment = env).start(this)
        assertNull(h.state.playback.softwareDecoding)
        assertNull(h.state.playback.afrEnabled)
        assertEquals(
            mapOf("software_decoding" to "on", "afr_enabled" to true, "afr_pause_ms" to 1000),
            settings.values.value
        )
        val shown = Harness(settings = settings).start(this)
        assertEquals("on", shown.state.playback.softwareDecoding)
        assertEquals(true, shown.state.playback.afrEnabled)
    }

    /** AC-9: keys outside SettingsRegistry (or another object with a registry name) are ignored. */
    @Test
    fun ac9IgnoresKeysOutsideTheRegistry() = runTest {
        val h = Harness().start(this)
        h.vm.set(SettingKey.StringKey("update_highest_seen_version", ""), "9.9.9")
        h.vm.set(SettingKey.BooleanKey("autoplay_next", true), false)
        h.vm.set(SettingKey.IntKey("history_size", 10), 5)
        advanceUntilIdle()
        assertEquals(0, h.settings.writes)
        assertTrue(h.settings.values.value.isEmpty())
    }

    /** AC-16: "Clear search history" asks first; confirm() clears once and shows SearchHistoryCleared. */
    @Test
    fun ac16ClearSearchHistoryNeedsConfirmation() = runTest {
        val h = Harness().start(this)
        h.vm.requestClearSearchHistory()
        advanceUntilIdle()
        assertEquals(Confirmation.ClearSearchHistory, h.state.confirmation)
        assertEquals(0, h.history.cleared)
        h.vm.dismissConfirmation()
        h.vm.requestClearSearchHistory()
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(1, h.history.cleared)
        assertNull(h.state.confirmation)
        assertEquals(SettingsMessage.SearchHistoryCleared, h.state.message)
        h.vm.messageShown()
        advanceUntilIdle()
        assertNull(h.state.message)
    }

    /** AC-17: with empty storage the privacy toggles show the third-party §3.7 defaults. */
    @Test
    fun ac17PrivacyDefaults() = runTest {
        val privacy = Harness().start(this).state.privacy
        assertTrue(privacy.sponsorBlock)
        assertFalse(privacy.sponsorBlockSendViews)
        assertFalse(privacy.returnDislike)
        assertFalse(privacy.deArrow)
        assertFalse(privacy.deArrowThumbnails)
        assertTrue(privacy.botGuard)
        assertTrue(privacy.recordWatchHistory)
        assertEquals(SponsorBlockCategories.Defaults, privacy.sponsorBlockCategories)
    }

    /** AC-52: sub-options are read-only while their parent is off, and the parent never writes them. */
    @Test
    fun ac52ParentTogglesGateSubOptions() = runTest {
        val settings = FakeSettings(mapOf("sponsorblock_send_views" to true, "dearrow_enabled" to true))
        val h = Harness(settings = settings).start(this)
        h.vm.set(AppSettings.DeArrowThumbnailsEnabled, true)
        h.vm.set(AppSettings.SponsorBlockEnabled, false)
        h.vm.set(AppSettings.DeArrowEnabled, false)
        advanceUntilIdle()
        val writes = settings.writes
        h.vm.set(AppSettings.SponsorBlockSendViews, false)
        h.vm.set(AppSettings.DeArrowThumbnailsEnabled, false)
        h.vm.setSegmentAction(SegmentCategory.Intro, SegmentAction.Skip)
        advanceUntilIdle()
        assertEquals(writes, settings.writes)
        assertEquals(SponsorBlockCategories.Defaults, h.categories.actions.value)
        assertTrue(h.state.privacy.sponsorBlockSendViews)
        assertTrue(h.state.privacy.deArrowThumbnails)
        h.vm.set(AppSettings.SponsorBlockEnabled, true)
        h.vm.set(AppSettings.DeArrowEnabled, true)
        advanceUntilIdle()
        assertEquals(
            mapOf(
                "sponsorblock_send_views" to true,
                "dearrow_enabled" to true,
                "dearrow_thumbnails_enabled" to true,
                "sponsorblock_enabled" to true,
            ),
            settings.values.value,
        )
    }

    /** AC-53: category actions come from the repository; a choice calls setAction once; reset needs confirmation. */
    @Test
    fun ac53SegmentCategories() = runTest {
        val h = Harness().start(this)
        h.vm.setSegmentAction(SegmentCategory.Filler, SegmentAction.Ask)
        advanceUntilIdle()
        assertEquals(SegmentAction.Ask, h.state.privacy.sponsorBlockCategories[SegmentCategory.Filler])
        h.categories.setAction(SegmentCategory.Sponsor, SegmentAction.Off)
        advanceUntilIdle()
        assertEquals(SegmentAction.Off, h.state.privacy.sponsorBlockCategories[SegmentCategory.Sponsor])
        assertEquals(SegmentCategory.entries.toSet(), h.state.privacy.sponsorBlockCategories.keys)
        h.vm.requestResetSponsorBlockCategories()
        advanceUntilIdle()
        assertEquals(Confirmation.ResetSponsorBlockCategories, h.state.confirmation)
        assertEquals(SegmentAction.Off, h.categories.actions.value[SegmentCategory.Sponsor])
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(SponsorBlockCategories.Defaults, h.state.privacy.sponsorBlockCategories)
    }

    /** AC-18: the crash row by capability: hidden, remote opt-in toggle, or local logs with folder/clear. */
    @Test
    fun ac18CrashRowByCapability() = runTest {
        listOf(CrashReportingCapability.None, CrashReportingCapability.Unavailable).forEach {
            assertEquals(CrashUiState.Hidden, Harness(crash = FakeCrashReporting(it)).start(this).state.privacy.crash)
        }
        val remote = Harness(crash = FakeCrashReporting(CrashReportingCapability.RemoteOptIn)).start(this)
        assertEquals(CrashUiState.RemoteOptIn(false), remote.state.privacy.crash)
        remote.vm.setCrashReporting(true)
        advanceUntilIdle()
        assertEquals(listOf(true), remote.crash.setCalls)
        assertEquals(CrashUiState.RemoteOptIn(true), remote.state.privacy.crash)

        val logs = FakeCrashLogs(logs = 4, openResult = false)
        val local = Harness(crash = FakeCrashReporting(CrashReportingCapability.LocalLogs, true), crashLogs = logs)
            .start(this)
        assertEquals(CrashUiState.LocalLogs(enabled = true, logCount = 4), local.state.privacy.crash)
        local.vm.openCrashLogFolder()
        advanceUntilIdle()
        assertEquals(1, logs.opened)
        assertEquals(SettingsMessage.CannotOpenFolder, local.state.message)
        local.vm.requestClearCrashLogs()
        advanceUntilIdle()
        assertEquals(Confirmation.ClearCrashLogs, local.state.confirmation)
        assertEquals(0, logs.cleared)
        local.vm.confirm()
        advanceUntilIdle()
        assertEquals(1, logs.cleared)
        assertEquals(SettingsMessage.CrashLogsCleared, local.state.message)
        assertEquals(CrashUiState.LocalLogs(enabled = true, logCount = 0), local.state.privacy.crash)
    }

    /** AC-19: consent defaults off and only setCrashReporting (the toggle) changes it — never set/import/reset. */
    @Test
    fun ac19CrashConsentOnlyByExplicitToggle() = runTest {
        val h = Harness(crash = FakeCrashReporting(CrashReportingCapability.RemoteOptIn)).start(this)
        assertEquals(false, AppSettings.CrashReportingEnabled.default)
        assertEquals(CrashUiState.RemoteOptIn(false), h.state.privacy.crash)
        h.vm.set(AppSettings.CrashReportingEnabled, true)
        h.vm.requestResetSettings()
        h.vm.confirm()
        advanceUntilIdle()
        assertTrue(h.crash.setCalls.isEmpty())
        assertNull(h.settings.values.value["crash_reporting_enabled"])
        assertEquals(CrashUiState.RemoteOptIn(false), h.state.privacy.crash)
    }

    /** AC-20: selecting a language stores UiLanguage and applies it; false → LanguageAppliesAfterRestart. */
    @Test
    fun ac20LanguageSelection() = runTest {
        val h = Harness().start(this)
        h.vm.setUiLanguage("ru")
        advanceUntilIdle()
        assertEquals("ru", h.settings.values.value["ui_language"])
        assertEquals(listOf("ru"), h.language.applied)
        assertNull(h.state.message)
        assertEquals(LanguageUiState("ru", restartRequired = false), h.state.language)
        h.language.visibleNow = false
        h.vm.setUiLanguage("en")
        advanceUntilIdle()
        assertEquals(SettingsMessage.LanguageAppliesAfterRestart, h.state.message)
        assertEquals(LanguageUiState("en", restartRequired = true), h.state.language)
        h.vm.setUiLanguage("de")
        advanceUntilIdle()
        assertEquals(listOf("ru", "en"), h.language.applied)
        // Reselecting the stored language re-applies it quietly (a platform cache that missed a change catches up).
        h.vm.messageShown()
        h.vm.setUiLanguage("en")
        advanceUntilIdle()
        assertEquals(listOf("ru", "en", "en"), h.language.applied)
        assertNull(h.state.message)
    }

    /** AC-31: a short password or a mismatched confirmation shows a message and opens no file picker. */
    @Test
    fun ac31ExportPasswordPolicy() = runTest {
        val h = Harness().start(this)
        h.vm.export("short".toCharArray(), "short".toCharArray())
        advanceUntilIdle()
        assertEquals(SettingsMessage.PasswordTooShort, h.state.message)
        h.vm.export("long enough".toCharArray(), "long enougH".toCharArray())
        advanceUntilIdle()
        assertEquals(SettingsMessage.PasswordsDoNotMatch, h.state.message)
        assertEquals(0, h.files.saves)
        assertEquals(0, h.crypto.derivations)
        h.vm.export("long enough".toCharArray(), "long enough".toCharArray())
        advanceUntilIdle()
        assertEquals(1, h.files.saves)
        assertEquals(SettingsMessage.Exported, h.state.message)
    }

    /** AC-32: import shows ApplyImport(n changed); confirm applies with one edit; dismiss writes nothing. */
    @Test
    fun ac32ImportConfirmationAndSingleEdit() = runTest {
        val source = Harness(settings = FakeSettings(mapOf("autoplay_next" to false, "playback_speed" to 1.5f)))
            .start(this)
        source.vm.export("password1".toCharArray(), "password1".toCharArray())
        advanceUntilIdle()
        val file = source.files.saved!!

        val target = FakeSettings(mapOf("playback_speed" to 1.5f, "preferred_codec" to "VP9"))
        val h = Harness(settings = target).start(this)
        h.files.toOpen = FileResult.Read(file)
        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        // autoplay_next and preferred_codec differ (the file carries every exportable key, defaults included).
        assertEquals(Confirmation.ApplyImport(2), h.state.confirmation)
        h.vm.dismissConfirmation()
        advanceUntilIdle()
        assertEquals(0, target.writes + target.edits)

        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(1, target.edits)
        assertEquals(0, target.writes)
        assertEquals(SettingsMessage.Imported, h.state.message)
        assertEquals(false, target.values.value["autoplay_next"])
        assertEquals("", target.values.value["preferred_codec"])
        assertTrue(h.language.applied.isEmpty())
    }

    /** AC-32: exportable keys absent from the file keep their values. */
    @Test
    fun ac32AbsentKeysKeepTheirValues() = runTest {
        val target = FakeSettings(mapOf("autoplay_next" to false, "dearrow_enabled" to true))
        val h = Harness(settings = target).start(this)
        h.files.toOpen = FileResult.Read(fastFile(h, """{"playback_speed":2.0,"ui_language":"ru"}"""))
        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        assertEquals(Confirmation.ApplyImport(2), h.state.confirmation)
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(
            mapOf("autoplay_next" to false, "dearrow_enabled" to true, "playback_speed" to 2f, "ui_language" to "ru"),
            target.values.value,
        )
        assertEquals(listOf("ru"), h.language.applied)
    }

    /** remote-control AC-55: an import file that would switch remote control on is rejected and changes nothing. */
    @Test
    fun remoteControlAc55ImportCannotEnableRemoteControl() = runTest {
        val h = Harness().start(this)
        listOf(
            """{"remote_control_enabled":true}""",
            """{"autoplay_next":false,"remote_discovery_enabled":true}""",
        ).forEach { content ->
            h.vm.messageShown()
            h.files.toOpen = FileResult.Read(fastFile(h, content))
            h.vm.import("password1".toCharArray())
            advanceUntilIdle()
            assertEquals(SettingsMessage.InvalidContent, h.state.message)
            assertNull(h.state.confirmation)
        }
        assertEquals(0, h.settings.writes + h.settings.edits)
        assertTrue(h.settings.values.value.isEmpty())
    }

    /** remote-control AC-55: "Reset all settings" turns remote control off (pairing data lives elsewhere). */
    @Test
    fun remoteControlAc55ResetAllSettingsTurnsRemoteControlOff() = runTest {
        val settings = FakeSettings(mapOf("remote_control_enabled" to true, "remote_discovery_enabled" to false))
        val h = Harness(settings = settings).start(this)
        h.vm.requestResetSettings()
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(false, settings.values.value["remote_control_enabled"])
        assertEquals(false, settings.values.value["remote_discovery_enabled"])
    }

    /** remote-control AC-54: "Reset pairing" asks Confirmation.ResetRemotePairing before anything is deleted. */
    @Test
    fun remoteControlAc54ResetPairingAsksFirst() = runTest {
        var resets = 0
        val h = Harness(remotePairing = { resets++ }).start(this)
        h.vm.requestResetRemotePairing()
        advanceUntilIdle()
        assertEquals(Confirmation.ResetRemotePairing, h.state.confirmation)
        assertEquals(0, resets)
        h.vm.dismissConfirmation()
        advanceUntilIdle()
        assertEquals(0, resets)
        h.vm.requestResetRemotePairing()
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(1, resets)
        // Not wired (phones): no confirmation at all.
        val phone = Harness().start(this)
        phone.vm.requestResetRemotePairing()
        advanceUntilIdle()
        assertNull(phone.state.confirmation)
    }

    /** AC-29: an invalid file writes nothing and shows InvalidContent; other failures map to their messages. */
    @Test
    fun ac29InvalidImportWritesNothing() = runTest {
        val h = Harness().start(this)
        h.files.toOpen = FileResult.Read(fastFile(h, """{"autoplay_next":false,"crash_reporting_enabled":true}"""))
        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        assertEquals(SettingsMessage.InvalidContent, h.state.message)
        assertNull(h.state.confirmation)
        assertEquals(0, h.settings.writes + h.settings.edits)
        val cases = listOf(
            FileResult.Read("nope".encodeToByteArray()) to SettingsMessage.NotASettingsFile,
            FileResult.Read(ByteArray(64 * 1024 + 1)) to SettingsMessage.FileTooLarge,
            FileResult.Failed to SettingsMessage.FileError,
            FileResult.Read(fastFile(h, "{}")) to null,
        )
        cases.forEach { (file, message) ->
            h.vm.messageShown()
            h.files.toOpen = file
            h.vm.import(if (message == null) "wrong".toCharArray() else "password1".toCharArray())
            advanceUntilIdle()
            assertEquals(message ?: SettingsMessage.WrongPasswordOrDamaged, h.state.message)
        }
        assertEquals(64 * 1024, h.files.lastMaxBytes)
    }

    /** AC-33: password arrays are zeroed after success, failure and cancellation. */
    @Test
    fun ac33PasswordsAreZeroed() = runTest {
        val h = Harness().start(this)
        val zero = CharArray(9)
        val short = "short".toCharArray()
        val shortConfirmation = "short".toCharArray()
        h.vm.export(short, shortConfirmation)
        val ok = "password1".toCharArray()
        val okConfirmation = "password1".toCharArray()
        advanceUntilIdle()
        h.vm.export(ok, okConfirmation)
        advanceUntilIdle()
        assertTrue(short.all { it == '\u0000' } && shortConfirmation.all { it == '\u0000' })
        assertTrue(ok.contentEquals(zero) && okConfirmation.contentEquals(zero))

        h.files.toOpen = FileResult.Read("garbage".encodeToByteArray())
        val failed = "password1".toCharArray()
        h.vm.import(failed)
        advanceUntilIdle()
        assertTrue(failed.contentEquals(zero))

        h.files.openGate = CompletableDeferred()
        val cancelled = "password1".toCharArray()
        h.vm.import(cancelled)
        advanceUntilIdle()
        assertEquals(BackupOperation.Importing, h.state.backup.busy)
        h.vm.cancelBackup()
        advanceUntilIdle()
        assertTrue(cancelled.contentEquals(zero))
        assertNull(h.state.backup.busy)
    }

    /** AC-34: while busy, export/import/reset are ignored; cancelling an import never starts Settings.edit. */
    @Test
    fun ac34BusyBlocksAndCancelWritesNothing() = runTest {
        val h = Harness().start(this)
        h.files.toOpen = FileResult.Read(fastFile(h, """{"autoplay_next":false}"""))
        h.files.openGate = CompletableDeferred()
        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        assertEquals(BackupOperation.Importing, h.state.backup.busy)
        h.vm.export("password1".toCharArray(), "password1".toCharArray())
        h.vm.import("password1".toCharArray())
        h.vm.requestResetSettings()
        advanceUntilIdle()
        assertEquals(1, h.files.opens)
        assertEquals(0, h.files.saves)
        assertNull(h.state.confirmation)
        h.vm.cancelBackup()
        h.files.openGate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(h.state.confirmation)
        assertEquals(0, h.settings.edits + h.settings.writes)

        // A pending import confirmation is dropped when the screen is left.
        h.files.openGate = null
        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        assertEquals(Confirmation.ApplyImport(1), h.state.confirmation)
        h.vm.cancelBackup()
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(0, h.settings.edits + h.settings.writes)
    }

    /** AC-35: without a file picker export and import show NoFilePicker and nothing else happens. */
    @Test
    fun ac35NoFilePicker() = runTest {
        val h = Harness(files = FakeFileGateway(available = false)).start(this)
        assertFalse(h.state.backup.fileAccessAvailable)
        h.vm.export("password1".toCharArray(), "password1".toCharArray())
        advanceUntilIdle()
        assertEquals(SettingsMessage.NoFilePicker, h.state.message)
        h.vm.import("password1".toCharArray())
        advanceUntilIdle()
        assertEquals(0, h.files.saves + h.files.opens)
        assertEquals(0, h.crypto.derivations)
    }

    /** AC-25: an export never contains tokens, account IDs or emails, even with them present in the app. */
    @Test
    fun ac25ExportContainsNoSecretsOrAccounts() = runTest {
        val storage = InMemorySecureStorage().apply {
            put(
                "refresh_token_acc-1",
                "1//refresh-SECRET".encodeToByteArray()
            )
        }
        val alice = account("acc-1", "Alice", "alice@example.com")
        val h = Harness(
            settings = FakeSettings(mapOf("crash_reporting_enabled" to true, "update_highest_seen_version" to "9.9")),
            auth = FakeAuthRepository(listOf(signedIn(alice)), alice),
        ).start(this)
        h.vm.export("password1".toCharArray(), "password1".toCharArray())
        advanceUntilIdle()
        val plaintext = h.crypto.plaintexts.single().decodeToString()
        val file = h.files.saved!!.decodeToString()
        listOf("SECRET", "refresh", "acc-1", "alice", "Alice", "crash_reporting", "update_highest").forEach {
            assertFalse(it in plaintext, it)
            assertFalse(it in file, it)
        }
        assertTrue(storage.get("refresh_token_acc-1") != null)
    }

    /** AC-38: no log line during export/import contains the password, key, plaintext, a path or a URI. */
    @Test
    fun ac38NoSecretsInLogs() = runTest {
        val h = Harness().start(this)
        h.vm.export("hunter2-password".toCharArray(), "hunter2-password".toCharArray())
        advanceUntilIdle()
        h.files.saveResult = FileResult.Failed
        h.vm.export("hunter2-password".toCharArray(), "hunter2-password".toCharArray())
        advanceUntilIdle()
        h.files.toOpen = FileResult.Read(h.files.saved!!)
        h.vm.import("hunter2-wrong".toCharArray())
        h.vm.import("hunter2-password".toCharArray())
        advanceUntilIdle()
        h.vm.confirm()
        h.files.toOpen = FileResult.Failed
        h.vm.import("hunter2-password".toCharArray())
        advanceUntilIdle()
        assertTrue(logs.entries.isNotEmpty())
        val keys = h.crypto.derivedKeys.map { key ->
            key.joinToString(
                ""
            ) { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }
        logs.entries.forEach { entry ->
            val line = entry.message + (entry.throwable?.message ?: "")
            listOf(
                "hunter2",
                "schema",
                "settings\"",
                "/",
                "content:",
                "file:"
            ).forEach { assertFalse(it in line, "$it in $line") }
            keys.forEach { assertFalse(it in line) }
        }
    }

    /** AC-39: reset asks first, resets every exportable key in one edit, resets categories, re-applies the language. */
    @Test
    fun ac39ResetAllSettings() = runTest {
        val alice = account("acc-1")
        val settings = FakeSettings(
            mapOf("autoplay_next" to false, "ui_language" to "ru", "crash_reporting_enabled" to true),
        )
        val h = Harness(settings = settings, auth = FakeAuthRepository(listOf(signedIn(alice)), alice)).start(this)
        // remote-control AC-55: "Reset all settings" also turns remote control off (it is off here already).
        h.categories.setAction(SegmentCategory.Sponsor, SegmentAction.Off)
        h.vm.requestResetSettings()
        advanceUntilIdle()
        assertEquals(Confirmation.ResetSettings, h.state.confirmation)
        assertEquals(0, settings.edits)
        h.vm.confirm()
        advanceUntilIdle()
        assertEquals(1, settings.edits)
        assertEquals(0, settings.writes)
        assertEquals(
            mapOf("crash_reporting_enabled" to true, "remote_control_enabled" to false),
            settings.values.value,
        )
        assertEquals(SponsorBlockCategories.Defaults, h.categories.actions.value)
        assertEquals(listOf(""), h.language.applied)
        assertEquals(SettingsMessage.SettingsReset, h.state.message)
        assertEquals(0, h.history.cleared)
        assertTrue(h.auth.calls.isEmpty())
        assertEquals(listOf(signedIn(alice)), h.auth.accounts.value)
    }

    /** AC-41: "Check for updates" emits UpdateRoute only when updates are supported; licenses emit LicensesRoute. */
    @Test
    fun ac41UpdatesAndLicensesNavigation() = runTest {
        val h = Harness().start(this)
        h.vm.checkForUpdates()
        h.vm.openLicenses()
        advanceUntilIdle()
        assertEquals(listOf<Any>(UpdateRoute, LicensesRoute), h.navigation)
        assertTrue(h.state.about.updatesSupported)
        assertEquals(AboutUiState("1.2.3", SettingsDistribution.AndroidFull, true, true), h.state.about)
        val foss = Harness(environment = testEnvironment.copy(updatesSupported = false)).start(this)
        foss.vm.checkForUpdates()
        advanceUntilIdle()
        assertTrue(foss.navigation.isEmpty())
    }

    /** A correctly encrypted file with [settings] as its payload, readable by [h]'s fast KDF. */
    private suspend fun fastFile(h: Harness, settings: String): ByteArray {
        val bytes = SettingsBackup(h.crypto).export(emptyMap(), "password1".toCharArray())
        // Replace the payload: decode the header, re-seal with the same derivation the harness uses.
        val root = StrictJson.parse(bytes.decodeToString()) as JsonValue.Obj
        val kdf = root.fields.getValue("kdf") as JsonValue.Obj
        val saltText = (kdf.fields.getValue("salt") as JsonValue.Str).value
        val salt = kotlin.io.encoding.Base64.decode(saltText)
        val params = tv.telvy.core.security.Argon2Params.DEFAULT
        val key = h.crypto.deriveKey("password1".toCharArray(), salt, params)
        val aad = "telvy-settings|1|argon2id|${params.memoryKiB}|${params.iterations}|${params.parallelism}|" +
            "$saltText|aes-256-gcm"
        val data = h.crypto.seal(
            key,
            """{"schema":1,"settings":$settings}""".encodeToByteArray(),
            aad.encodeToByteArray()
        )
        val fields = root.fields.toMutableMap()
        fields["data"] = JsonValue.Str(kotlin.io.encoding.Base64.encode(data))
        h.crypto.derivations = 0
        h.crypto.plaintexts.clear()
        return StrictJson.write(JsonValue.Obj(fields)).encodeToByteArray()
    }
}
