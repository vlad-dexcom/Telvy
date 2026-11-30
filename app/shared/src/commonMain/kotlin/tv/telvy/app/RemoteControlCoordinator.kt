package tv.telvy.app

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import tv.telvy.core.common.Log
import tv.telvy.core.navigation.PlayerRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteQueue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Whether the settings import/export flow is on screen (reported by the Settings destination, §3.7). */
internal class SettingsBackupFlow {
    val active: MutableStateFlow<Boolean> = MutableStateFlow(false)
}

/**
 * remote-control §3.7: applies hub commands on the main thread. `PlayQueue`, `Next`, `Previous` (and `Play` that
 * reopens the queue) only ever navigate to a [PlayerRoute] (one on the stack; never below the start destination,
 * never Settings, SignIn, Update or any other route). While SignIn, Update or the settings import/export flow is on
 * top, they are held (latest only, 5 min) and applied when that flow is left, unless the active account changed
 * meanwhile. Player commands go to the registered player or are dropped.
 */
internal class RemoteControlCoordinator(
    private val hub: AppRemotePlaybackHub,
    private val backupFlow: StateFlow<Boolean>,
    private val clock: Clock,
    /** The active account's ID (null = guest); resolved only when a command is held (no auth at app start). */
    private val activeAccount: suspend () -> String?,
) {
    private class Held(val command: RemoteCommand, val at: Instant, val account: String?)

    private var held: Held? = null

    /** Counts navigating commands, so one that waited for the account knows whether a newer one arrived. */
    private var commands = 0

    /** The level restored by an unmute (`SetVolume(muted = false)` without a level). */
    private var lastVolume = 1f

    /** Runs until cancelled; call on the main dispatcher (it navigates). */
    suspend fun run(nav: NavController): Unit = coroutineScope {
        launch {
            combine(nav.currentBackStackEntryFlow, backupFlow) { entry, backup -> isSecureFlow(entry, backup) }
                .collect { secure -> if (!secure) releaseHeld(nav) }
        }
        hub.commands.collect { apply(nav, it) }
    }

    private suspend fun apply(nav: NavController, command: RemoteCommand) {
        when (command) {
            is RemoteCommand.PlayQueue, RemoteCommand.Next, RemoteCommand.Previous -> navigateOrHold(nav, command)
            is RemoteCommand.UpdateQueue -> Unit
            RemoteCommand.Play -> {
                val target = hub.target.value
                when {
                    target != null -> target.play()
                    hub.queue.value != null -> navigateOrHold(nav, command)
                }
            }
            RemoteCommand.Pause -> hub.target.value?.pause()
            is RemoteCommand.SeekTo -> hub.target.value?.seekTo(command.position)
            RemoteCommand.Stop -> hub.target.value?.stop()
            is RemoteCommand.SetVolume -> setVolume(command)
        }
    }

    private fun setVolume(command: RemoteCommand.SetVolume) {
        val target = hub.target.value ?: return
        val level = command.volume / PERCENT
        when (command.muted) {
            true -> {
                if (level > 0f) lastVolume = level
                target.setVolume(0f)
            }
            false -> target.setVolume(if (level > 0f) level else lastVolume)
            null -> {
                lastVolume = level
                target.setVolume(level)
            }
        }
    }

    /**
     * A navigating command. Every newer one supersedes the held one ("latest only"). The account lookup suspends, so
     * the secure-flow state is checked again after it, right before acting: a flow left meanwhile gets the command at
     * once (it is never held for a later exit), a newer command that arrived meanwhile wins.
     */
    private suspend fun navigateOrHold(nav: NavController, command: RemoteCommand) {
        val generation = ++commands
        held = null
        if (!isSecure(nav)) {
            navigate(nav, command)
            return
        }
        val account = activeAccount()
        if (generation != commands) return
        if (isSecure(nav)) {
            held = Held(command, clock.now(), account)
            Log.d(TAG) { "Remote navigation held" }
        } else {
            navigate(nav, command)
        }
    }

    /**
     * A secure flow was left. After the account lookup (it suspends) the held command is applied only if it is still
     * the latest command, not expired, no secure flow is on top again (it then stays held) and the account is the
     * same; otherwise it is dropped.
     */
    @Suppress("ReturnCount")
    private suspend fun releaseHeld(nav: NavController) {
        val pending = held ?: return
        if (clock.now() - pending.at > HOLD_LIMIT) {
            held = null
            return
        }
        val account = activeAccount()
        if (held !== pending) return
        if (isSecure(nav)) return
        held = null
        if (clock.now() - pending.at <= HOLD_LIMIT && account == pending.account) navigate(nav, pending.command)
    }

    private fun isSecure(nav: NavController): Boolean = isSecureFlow(nav.currentBackStackEntry, backupFlow.value)

    @Suppress("ReturnCount")
    private fun navigate(nav: NavController, command: RemoteCommand) {
        val queue = hub.queue.value
        val (route, moveTo) = when (command) {
            is RemoteCommand.PlayQueue -> command.queue.route(command.start.inWholeMilliseconds) to null
            RemoteCommand.Next -> queue?.next()?.let { queue.moveTo(it)?.route(0) to it } ?: return
            RemoteCommand.Previous -> queue?.previous()?.let { queue.moveTo(it)?.route(0) to it } ?: return
            RemoteCommand.Play -> queue?.route(0)?.let { it to null } ?: return
            else -> return
        }
        if (route == null) return
        // One PlayerRoute on the stack: everything from the current one up is replaced; the start destination stays.
        nav.navigate(route) { popUpTo<PlayerRoute> { inclusive = true } }
        moveTo?.let(hub::moveTo)
    }

    private fun RemoteQueue.route(startMs: Long): PlayerRoute =
        PlayerRoute(current.value, playlistId?.value, startMs, remoteQueue = true)

    private fun isSecureFlow(entry: NavBackStackEntry?, backup: Boolean): Boolean {
        val destination = entry?.destination ?: return false
        return backup || destination.hasRoute<SignInRoute>() || destination.hasRoute<UpdateRoute>()
    }

    companion object {
        val HOLD_LIMIT = 5.minutes
        private const val PERCENT = 100f
        private const val TAG = "Remote"
    }
}
