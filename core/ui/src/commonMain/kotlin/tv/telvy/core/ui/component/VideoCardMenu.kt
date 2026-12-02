package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Video
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.item_menu_channel_failed
import tv.telvy.core.resources.item_menu_go_to_channel
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.rememberVideoBranding

/**
 * What a screen's view model offers the "Go to channel" entry (video-card-menu §3.3); each delegates to its
 * [ChannelLookup].
 */
public interface ChannelMenuHost {
    public fun prepareChannel(video: Video)

    public fun openChannel(video: Video)

    public fun closeChannel()

    public fun channelOpened()
}

/** A video card in a container (row key, section, query generation, playlist) at [index]. Only IDs and indices. */
public data class CardRef(val container: String, val video: String, val index: Int) {
    override fun toString(): String = "CardRef(index=$index)"
}

/**
 * Saved UI state of a screen's video card menus (video-card-menu §3.3): the open menu (the card's video ID, its
 * container key and index; the same video in two containers is two menus), the card that last invoked "Go to channel"
 * and, after the menu closed, the card focus returns to (§3.4). Only IDs and indices, never a title.
 */
@Stable
public class CardMenu {
    /** The card whose menu is open; null while closed. */
    public var open: CardRef? by mutableStateOf(null)
        private set

    /** The card whose menu or accessibility action last asked for its channel. */
    public var invoker: CardRef? = null
        private set

    private var restoreOpen by mutableStateOf(true)
    internal var pendingReturn: CardRef? by mutableStateOf(null)

    /** Composed cards per container and index (not saved): the focus targets of §3.4. */
    private val cards = HashMap<String, HashMap<Int, Slot>>()

    /** Opens the menu of [card]; [restoreFocus] false: the screen returns focus itself after it closed. */
    public fun open(card: CardRef, restoreFocus: Boolean = true) {
        open = card
        invoker = card
        restoreOpen = restoreFocus
    }

    /** Closes the menu (Back, an entry, its card or container gone, navigation); focus returns to its card. */
    public fun close() {
        val card = open ?: return
        open = null
        if (restoreOpen) pendingReturn = card
    }

    internal fun invoked(card: CardRef) {
        invoker = card
    }

    internal fun register(card: CardRef, requester: FocusRequester) {
        cards.getOrPut(card.container) { HashMap() }[card.index] = Slot(card.video, requester)
    }

    internal fun unregister(card: CardRef, requester: FocusRequester) {
        val slots = cards[card.container] ?: return
        if (slots[card.index]?.requester === requester) slots.remove(card.index)
        if (slots.isEmpty()) cards.remove(card.container)
    }

    /** The card of [card]'s video in its container, else the card now at its index, else the container's last card. */
    internal suspend fun restore(card: CardRef): Boolean {
        repeat(RestoreFrames) {
            withFrameNanos { }
            val slots = cards[card.container].orEmpty()
            val slot = slots.values.firstOrNull { it.video == card.video }
                ?: slots[card.index]
                ?: slots.maxByOrNull { it.key }?.value
            if (slot != null && runCatching { slot.requester.requestFocus() }.getOrDefault(false)) return true
        }
        return false
    }

    private class Slot(val video: String, val requester: FocusRequester)

    public companion object {
        private const val RestoreFrames = 5

        public val Saver: Saver<CardMenu, Any> = listSaver(
            save = { menu ->
                val card = menu.open
                listOf(card?.container, card?.video, card?.index, menu.restoreOpen)
            },
            restore = { saved ->
                CardMenu().apply {
                    val container = saved[0] as String?
                    val video = saved[1] as String?
                    if (container != null && video != null) {
                        open(CardRef(container, video, saved[2] as Int), saved[3] as Boolean)
                    }
                }
            },
        )
    }
}

/**
 * Extra entries of every video card menu below this point (remote-sender §3.8: "Play on TV", "Add to TV queue"),
 * after "Go to channel" and the card's own [videoCardMenu] `extraActions`. Screens provide it from their
 * `videoMenuActions` slot; the default adds nothing (TV, Desktop).
 */
public val LocalVideoMenuActions: ProvidableCompositionLocal<(Video) -> List<ItemMenuAction>> =
    staticCompositionLocalOf { NoVideoMenuActions }

/** The default of [LocalVideoMenuActions]. */
public val NoVideoMenuActions: (Video) -> List<ItemMenuAction> = { emptyList() }

/**
 * The item menu of a video card (video-card-menu §3.3): `Modifier.itemMenu` with the entries Go to channel and
 * [extraActions] (remember them per card), the accessibility custom actions, and the card's registration as a focus
 * target of [menu] while it is composed. Invoking "Go to channel" from accessibility navigates directly when the ID
 * is known, else opens the menu in the opening state. [onOpen] runs after the menu opened (e.g. Home's return target).
 */
@Suppress("LongParameterList")
@Composable
public fun Modifier.videoCardMenu(
    menu: CardMenu,
    host: ChannelMenuHost,
    container: String,
    video: Video,
    index: Int,
    extraActions: List<ItemMenuAction> = emptyList(),
    restoreFocus: Boolean = true,
    onOpen: () -> Unit = {},
): Modifier {
    val own = remember { FocusRequester() }
    val card = remember(container, video.id, index) { CardRef(container, video.id.value, index) }
    DisposableEffect(menu, card) {
        menu.register(card, own)
        onDispose { menu.unregister(card, own) }
    }
    val opened by rememberUpdatedState(onOpen)
    val label = stringResource(Res.string.item_menu_go_to_channel)
    val provided = LocalVideoMenuActions.current
    val shared = remember(provided, video) { provided(video) }
    val actions = remember(menu, host, card, video, label, extraActions, shared, restoreFocus) {
        listOf(
            ItemMenuAction(label, TelvyIcon.AccountBox) {
                menu.invoked(card)
                if (video.channel.id == null) {
                    menu.open(card, restoreFocus)
                    opened()
                }
                host.openChannel(video)
            },
        ) + extraActions + shared
    }
    return this
        .focusRequester(own)
        .itemMenu(actions = actions) {
            menu.open(card, restoreFocus)
            opened()
        }
}

/**
 * The open menu of [menu] (video-card-menu §3.2–§3.4). [video] is the open card's video as the screen's state has it
 * now (null: its container or item is gone, the menu closes). Starts the lookup when it opens and cancels it when it
 * closes; consumes [toOpen] once (closes the menu, [onOpenChannel], then `channelOpened`) after [onNavigate] with the
 * invoking card; after it closed, returns focus to the invoking card (or the card now at its index, or the
 * container's last card, else [fallbackFocus]) once no modal layer is shown.
 */
@Suppress("LongParameterList", "LongMethod")
@Composable
public fun BoxScope.VideoCardMenuOverlay(
    menu: CardMenu,
    video: Video?,
    target: ChannelTarget?,
    toOpen: ChannelId?,
    host: ChannelMenuHost,
    onOpenChannel: (ChannelId) -> Unit,
    extraActions: List<ItemMenuAction> = emptyList(),
    onNavigate: (CardRef?) -> Unit = {},
    fallbackFocus: suspend () -> Unit = {},
) {
    val open = menu.open
    val current = video?.takeIf { open != null && it.id.value == open.video }
    // The menu closes with its container or its item.
    LaunchedEffect(open != null && current == null) { if (menu.open != null && current == null) menu.close() }
    LaunchedEffect(current?.id, open?.container) {
        if (current != null) host.prepareChannel(current) else host.closeChannel()
    }
    val navigate by rememberUpdatedState(onOpenChannel)
    val beforeNavigate by rememberUpdatedState(onNavigate)
    // One navigation per value: a recomposition never navigates twice (the effect is keyed on the value).
    LaunchedEffect(toOpen) {
        val channel = toOpen ?: return@LaunchedEffect
        menu.close()
        beforeNavigate(menu.invoker)
        navigate(channel)
        host.channelOpened()
    }
    val stack = LocalModalOpen.current
    val scope = rememberCoroutineScope()
    val fallback by rememberUpdatedState(fallbackFocus)
    LaunchedEffect(menu.pendingReturn) {
        val card = menu.pendingReturn ?: return@LaunchedEffect
        menu.pendingReturn = null
        // Launched on the composition's scope: clearing pendingReturn must not cancel the restore.
        scope.launch {
            snapshotFlow { stack.isOpen }.first { !it }
            if (!menu.restore(card)) fallback()
        }
    }
    if (current != null) {
        val title = rememberVideoBranding(current.id).value?.title ?: current.title
        val failed = target is ChannelTarget.Failed && target.video == current.id
        val shared = LocalVideoMenuActions.current(current)
        ItemMenu(
            title = title,
            actions = listOf(goToChannelAction(current, target) { host.openChannel(current) }) + extraActions + shared,
            onDismissRequest = menu::close,
            notice = if (failed) stringResource(Res.string.item_menu_channel_failed) else null,
        )
    }
}
