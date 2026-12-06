package tv.telvy.core.resources

import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Suppress("TooManyFunctions") // One test per spec string set.
class StringsTest {
    private val russianPlurals = mapOf(
        1 to "1 подписчик",
        3 to "3 подписчика",
        5 to "5 подписчиков",
        21 to "21 подписчик",
    )

    private val resourcesDir = File("src/commonMain/composeResources")

    private fun keys(file: File): Set<String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = document.documentElement
        return listOf("string", "plurals").flatMapTo(mutableSetOf()) { tag ->
            val nodes = root.getElementsByTagName(tag)
            (0 until nodes.length).map { "$tag/" + (nodes.item(it) as Element).getAttribute("name") }
        }
    }

    /** AC-17: every key of values/strings.xml exists in every values-* locale and vice versa. */
    @Test
    fun ac17AllLocalesHaveTheSameKeys() {
        val defaultKeys = keys(File(resourcesDir, "values/strings.xml"))
        assertTrue(defaultKeys.isNotEmpty())
        val locales = resourcesDir.listFiles { file -> file.isDirectory && file.name.startsWith("values-") }.orEmpty()
        assertTrue(locales.isNotEmpty(), "at least one translation (ru) is expected")
        locales.forEach { dir ->
            assertEquals(defaultKeys, keys(File(dir, "strings.xml")), "keys of ${dir.name}")
        }
    }

    /** Compose resources show Android escapes literally: values use a plain `'`, never `\'` (search_voice_no_match). */
    @Test
    fun noValueHasAnEscapedApostrophe() {
        val files = resourcesDir.listFiles { file -> file.isDirectory && file.name.startsWith("values") }.orEmpty()
            .map { File(it, "strings.xml") }
        assertTrue(files.isNotEmpty())
        files.forEach { file ->
            val escaped = file.readLines().filter { "\\'" in it }
            assertEquals(emptyList(), escaped, "escaped apostrophes in ${file.parentFile.name}")
        }
    }

    private fun <T> withLocale(locale: Locale, block: suspend () -> T): T {
        val previous = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            return runBlocking { block() }
        } finally {
            Locale.setDefault(previous)
        }
    }

    /**
     * continue-watching AC-26: every §3.7 key exists in values and values-ru with the spec's texts (the quotes of the
     * removal bodies included); no `home_hero_*` key remains (AC-25).
     */
    @Test
    fun continueWatchingAc26StringsInBothLocales() {
        val en = mapOf(
            Res.string.home_continue_watching to "Continue watching",
            Res.string.continue_watching_remove to "Remove from watch history",
            Res.string.continue_watching_remove_title to "Remove from watch history?",
            Res.string.continue_watching_remove_confirm to "Remove",
            Res.string.continue_watching_removing to "Removing…",
            Res.string.continue_watching_remove_failed to
                "Couldn't remove the video. Check your connection and try again.",
            Res.string.item_menu_more_options to "More options",
        )
        val ru = mapOf(
            Res.string.home_continue_watching to "Продолжить просмотр",
            Res.string.continue_watching_remove to "Удалить из истории просмотра",
            Res.string.continue_watching_remove_title to "Удалить из истории просмотра?",
            Res.string.continue_watching_remove_confirm to "Удалить",
            Res.string.continue_watching_removing to "Удаление…",
            Res.string.continue_watching_remove_failed to
                "Не удалось удалить видео. Проверьте подключение и попробуйте ещё раз.",
            Res.string.item_menu_more_options to "Другие действия",
        )
        en.forEach { (key, text) -> assertEquals(text, withLocale(Locale.ENGLISH) { getString(key) }) }
        ru.forEach { (key, text) -> assertEquals(text, withLocale(Locale.forLanguageTag("ru")) { getString(key) }) }
        assertEquals(
            "\"T\" will be removed from your YouTube watch history on all your devices.",
            withLocale(Locale.ENGLISH) { getString(Res.string.continue_watching_remove_account, "T") },
        )
        assertEquals(
            "\"T\" will be removed from the watch history on this device.",
            withLocale(Locale.ENGLISH) { getString(Res.string.continue_watching_remove_guest, "T") },
        )
        assertEquals(
            "«T» будет удалено из истории просмотра YouTube на всех ваших устройствах.",
            withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.continue_watching_remove_account, "T") },
        )
        assertEquals(
            "«T» будет удалено из истории просмотра на этом устройстве.",
            withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.continue_watching_remove_guest, "T") },
        )
        listOf("values/strings.xml", "values-ru/strings.xml").forEach { path ->
            assertTrue(keys(File(resourcesDir, path)).none { it.startsWith("string/home_hero_") }, path)
        }
    }

    /** video-card-menu AC-18: the §3.6 keys exist in en and ru with the spec's texts (plain apostrophe). */
    @Test
    fun videoCardMenuAc18StringsInEnAndRu() {
        val en = mapOf(
            Res.string.item_menu_go_to_channel to "Go to channel",
            Res.string.item_menu_opening_channel to "Opening channel…",
            Res.string.item_menu_channel_failed to "Couldn't open the channel. Check your connection and try again.",
            Res.string.item_menu_working to "Loading",
        )
        val ru = mapOf(
            Res.string.item_menu_go_to_channel to "Перейти на канал",
            Res.string.item_menu_opening_channel to "Открываем канал…",
            Res.string.item_menu_channel_failed to
                "Не удалось открыть канал. Проверьте подключение и попробуйте ещё раз.",
            Res.string.item_menu_working to "Загрузка",
        )
        en.forEach { (key, text) -> assertEquals(text, withLocale(Locale.ENGLISH) { getString(key) }) }
        ru.forEach { (key, text) -> assertEquals(text, withLocale(Locale.forLanguageTag("ru")) { getString(key) }) }
    }

    /** account-switcher AC-30: every §3.5 string exists in en and ru with the spec's texts and format arguments. */
    @Test
    fun accountSwitcherAc30StringsInEnAndRu() {
        val en = mapOf(
            Res.string.account_entry_label to "Account",
            Res.string.account_switcher_title to "Accounts",
            Res.string.account_switcher_manage to "Manage accounts",
            Res.string.account_switcher_loading to "Loading accounts…",
            Res.string.account_switched_to_guest to "Switched to Guest",
            Res.string.account_switcher_switch_failed to "Couldn't switch the account. Try again.",
        )
        val ru = mapOf(
            Res.string.account_entry_label to "Аккаунт",
            Res.string.account_switcher_title to "Аккаунты",
            Res.string.account_switcher_manage to "Управление аккаунтами",
            Res.string.account_switcher_loading to "Загрузка аккаунтов…",
            Res.string.account_switched_to_guest to "Выбран режим гостя",
            Res.string.account_switcher_switch_failed to "Не удалось сменить аккаунт. Попробуйте ещё раз.",
        )
        en.forEach { (key, text) -> assertEquals(text, withLocale(Locale.ENGLISH) { getString(key) }) }
        ru.forEach { (key, text) -> assertEquals(text, withLocale(Locale.forLanguageTag("ru")) { getString(key) }) }
        assertEquals("Switched to B", withLocale(Locale.ENGLISH) { getString(Res.string.account_switched_to, "B") })
        assertEquals(
            "Выбран аккаунт B",
            withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.account_switched_to, "B") },
        )
        assertEquals(
            "Account: B. Press to switch to the next account, hold to choose",
            withLocale(Locale.ENGLISH) { getString(Res.string.account_entry_description, "B") },
        )
        assertEquals(
            "Аккаунт: B. Нажмите, чтобы переключиться на следующий, удерживайте, чтобы выбрать",
            withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.account_entry_description, "B") },
        )
    }

    /** AC-18: ru → Russian, en → English, unsupported (de) → English fallback. */
    @Test
    fun ac18LocaleSelection() {
        assertEquals("Повторить", withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.action_retry) })
        assertEquals("Retry", withLocale(Locale.ENGLISH) { getString(Res.string.action_retry) })
        assertEquals("Retry", withLocale(Locale.GERMAN) { getString(Res.string.action_retry) })
    }

    /** AC-19: Russian plural forms of subscriber_count for 1, 3, 5, 21. */
    @Test
    fun ac19RussianPlurals() {
        russianPlurals.forEach { (count, text) ->
            assertEquals(
                text,
                withLocale(Locale.forLanguageTag("ru")) { getPluralString(Res.plurals.subscriber_count, count, count) },
            )
        }
    }

    /** features-public AC-3: Russian plurals of view_count, video_count and time_ago_* for 1, 3, 5, 21. */
    @Test
    fun ac3FeaturesPublicRussianPlurals() {
        val expected = mapOf(
            Res.plurals.view_count to listOf("просмотр", "просмотра", "просмотров", "просмотр"),
            Res.plurals.video_count to listOf("видео", "видео", "видео", "видео"),
            Res.plurals.time_ago_minutes to listOf("минуту назад", "минуты назад", "минут назад", "минуту назад"),
            Res.plurals.time_ago_hours to listOf("час назад", "часа назад", "часов назад", "час назад"),
            Res.plurals.time_ago_days to listOf("день назад", "дня назад", "дней назад", "день назад"),
            Res.plurals.time_ago_weeks to listOf("неделю назад", "недели назад", "недель назад", "неделю назад"),
            Res.plurals.time_ago_months to listOf("месяц назад", "месяца назад", "месяцев назад", "месяц назад"),
            Res.plurals.time_ago_years to listOf("год назад", "года назад", "лет назад", "год назад"),
        )
        val ru = Locale.forLanguageTag("ru")
        expected.forEach { (plural, words) ->
            listOf(1, 3, 5, 21).zip(words).forEach { (count, word) ->
                assertEquals("$count $word", withLocale(ru) { getPluralString(plural, count, count) })
            }
        }
        assertEquals("1 view", withLocale(Locale.ENGLISH) { getPluralString(Res.plurals.view_count, 1, 1) })
        assertEquals("5 views", withLocale(Locale.ENGLISH) { getPluralString(Res.plurals.view_count, 5, 5) })
    }

    /** third-party AC-31: the §3.7 strings exist in values and values-ru; NOTICE carries both attributions. */
    @Test
    fun thirdPartyAc31StringsAndAttributions() {
        val categories = listOf("sponsor", "selfpromo", "interaction", "intro", "outro", "preview", "music_offtopic")
        val expected = listOf(
            "thirdparty_sponsorblock_desc", "thirdparty_sponsorblock_views_desc", "thirdparty_ryd_desc",
            "thirdparty_dearrow_desc", "thirdparty_dearrow_thumbs_desc", "thirdparty_attribution_sponsorblock",
            "thirdparty_attribution_ryd", "video_dislikes_estimate",
        ) + (categories + "filler").map { "sponsorblock_category_$it" } +
            listOf("skip", "ask", "show", "off").map { "sponsorblock_action_$it" }
        listOf("values", "values-ru").forEach { dir ->
            val keys = keys(File(resourcesDir, "$dir/strings.xml"))
            expected.forEach { assertTrue("string/$it" in keys, "$dir is missing $it") }
        }
        val notice = File("../../NOTICE").readText()
        assertTrue("sponsor.ajay.app" in notice && "CC BY-NC-SA 4.0" in notice, "SponsorBlock/DeArrow attribution")
        assertTrue("returnyoutubedislike.com" in notice, "RYD attribution")
    }

    /**
     * remote-control AC-56: the `remote_*` strings exist in en and ru with the same keys, and every `remote_*` key used
     * by `:feature:remote`, `:feature:settings` and `:app:shared` is defined (HardcodedUiText covers literals).
     */
    @Test
    fun remoteControlAc56RemoteStringsInEnAndRu() {
        val en = keys(File(resourcesDir, "values/strings.xml")).filter { it.startsWith("string/remote_") }.toSet()
        val ru = keys(File(resourcesDir, "values-ru/strings.xml")).filter { it.startsWith("string/remote_") }.toSet()
        assertTrue(en.size >= 40, "remote_* strings: ${en.size}")
        assertEquals(en, ru)
        val used = listOf("../../feature/remote/src", "../../feature/settings/src", "../../app/shared/src")
            .flatMap { File(it).walkTopDown().filter { f -> f.extension == "kt" }.toList() }
            .flatMap { Regex("""Res\.string\.(remote_\w+)""").findAll(it.readText()).map { m -> m.groupValues[1] } }
            .toSet()
        assertTrue(used.isNotEmpty())
        used.forEach { assertTrue("string/$it" in en, "missing $it") }
    }

    /**
     * remote-sender AC-S43: the `remote_sender_*` strings exist in en and ru with the same keys and non-empty values;
     * the waiting copy tells the user to check the TV; the sender name is a code constant, never a resource.
     */
    @Test
    fun senderAcS43StringsInEnAndRu() {
        val en = keys(File(resourcesDir, "values/strings.xml")).filter { it.startsWith("string/remote_sender_") }
        val ru = keys(File(resourcesDir, "values-ru/strings.xml")).filter { it.startsWith("string/remote_sender_") }
        assertTrue(en.size >= 70, "remote_sender_* strings: ${en.size}")
        assertEquals(en.toSet(), ru.toSet())
        val enText = File(resourcesDir, "values/strings.xml").readText()
        val ruText = File(resourcesDir, "values-ru/strings.xml").readText()
        assertTrue("Confirm on the TV" in enText)
        assertTrue("Подтвердите на телевизоре" in ruText)
        assertTrue("Telvy (Android)" !in enText && "Telvy (Android)" !in ruText)
        assertEquals(
            "Allow Pixel on the TV",
            withLocale(Locale.ENGLISH) { getString(Res.string.remote_sender_waiting_title, "Pixel") },
        )
        assertEquals(
            "Разрешите Pixel на телевизоре",
            withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.remote_sender_waiting_title, "Pixel") },
        )
    }

    /**
     * remote-sender AC-S66: the background notification strings, the permission rationale and the channel name exist
     * in en and ru; the public (lock screen) version names no TV and no video.
     */
    @Test
    fun senderAcS66NotificationStringsInEnAndRu() {
        val expected = setOf(
            "notification_channel", "notification_on_tv", "notification_connected", "notification_reconnecting",
            "notification_public", "notification_seek_back", "notification_seek_forward", "notification_play",
            "notification_pause", "notification_disconnect", "notifications_rationale", "notifications_continue",
            "notifications_not_now", "notifications_denied_hint",
        ).map { "string/remote_sender_$it" }.toSet()
        listOf("values", "values-ru").forEach { dir ->
            val keys = keys(File(resourcesDir, "$dir/strings.xml")).toSet()
            assertTrue(keys.containsAll(expected), "$dir: ${expected - keys}")
        }
        assertEquals(
            "Show TV controls in notifications and on the lock screen",
            withLocale(Locale.ENGLISH) { getString(Res.string.remote_sender_notifications_rationale) },
        )
        assertEquals(
            "On Living room",
            withLocale(Locale.ENGLISH) { getString(Res.string.remote_sender_notification_on_tv, "Living room") },
        )
        assertEquals(
            "Telvy · Подключено к телевизору",
            withLocale(Locale.forLanguageTag("ru")) { getString(Res.string.remote_sender_notification_public) },
        )
    }

    /** player-overlay-restyle AC-20: the TV key-hint strings (§3.11) exist in en and ru with the spec's texts. */
    @Test
    fun overlayRestyleAc20KeyHintStringsInEnAndRu() { // also progressive-seek AC-14
        val en = mapOf(
            Res.string.player_key_ok to "OK",
            Res.string.player_key_back to "BACK",
            Res.string.player_hint_select to "Select",
            Res.string.player_hint_move to "Move",
            Res.string.player_hint_hide to "Hide controls",
        )
        val ru = mapOf(
            Res.string.player_key_ok to "OK",
            Res.string.player_key_back to "НАЗАД",
            Res.string.player_hint_select to "Выбрать",
            Res.string.player_hint_move to "Перейти",
            Res.string.player_hint_hide to "Скрыть панель",
        )
        en.forEach { (key, text) -> assertEquals(text, withLocale(Locale.ENGLISH) { getString(key) }) }
        ru.forEach { (key, text) -> assertEquals(text, withLocale(Locale.forLanguageTag("ru")) { getString(key) }) }

        // progressive-seek AC-13/AC-14: the seek-bar hint and the seek delta pill.
        val ruLocale = Locale.forLanguageTag("ru")
        val seek = listOf(
            Triple(Res.string.player_hint_seek_hold, "Seek, hold to speed up", "Перемотка, удерживайте для ускорения"),
            Triple(Res.string.player_seek_delta_forward, "Seek forward 4:30", "Перемотка вперёд на 4:30"),
            Triple(Res.string.player_seek_delta_back, "Seek back 4:30", "Перемотка назад на 4:30"),
        )
        seek.forEach { (key, enText, ruText) ->
            assertEquals(enText, withLocale(Locale.ENGLISH) { getString(key, "4:30") })
            assertEquals(ruText, withLocale(ruLocale) { getString(key, "4:30") })
        }
        val units = listOf(
            Triple(Res.string.player_seek_step_seconds, "30 s", "30 с"),
            Triple(Res.string.player_seek_step_minutes, "30 min", "30 мин"),
        )
        units.forEach { (key, enText, ruText) ->
            assertEquals(enText, withLocale(Locale.ENGLISH) { getString(key, 30) })
            assertEquals(ruText, withLocale(ruLocale) { getString(key, 30) })
        }
    }
}
