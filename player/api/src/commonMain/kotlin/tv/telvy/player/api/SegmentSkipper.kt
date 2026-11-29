package tv.telvy.player.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Same values as core:database `sponsorblock_category.action`. */
public enum class SegmentAction { Skip, Ask, Show, Off }

public fun interface SegmentProvider {
    /** May throw; failures are treated as "no segments". */
    public suspend fun segments(videoId: VideoId): List<Segment>

    public companion object {
        public val None: SegmentProvider = SegmentProvider { emptyList() }
    }
}

public sealed interface SegmentEvent {
    public data class Skipped(val segment: Segment) : SegmentEvent

    /** For [SegmentAction.Ask]. */
    public data class Prompt(val segment: Segment) : SegmentEvent
}

/**
 * Skips/prompts for segments of the current item (spec §3.7). Merged skip targets are reported as one [Segment]
 * spanning the merged range with the category of its first segment. Run [scope] on the main thread.
 */
public class SegmentSkipper(
    private val player: PlayerController,
    private val provider: SegmentProvider,
    private val actions: StateFlow<Map<SegmentCategory, SegmentAction>>,
    private val scope: CoroutineScope,
) {
    private val segmentsState = MutableStateFlow<List<Segment>>(emptyList())
    private val eventsFlow = MutableSharedFlow<SegmentEvent>(extraBufferCapacity = EVENT_BUFFER)

    /** Segments of the current item whose action is not Off (for timeline markers). */
    public val segments: StateFlow<List<Segment>> = segmentsState.asStateFlow()
    public val events: SharedFlow<SegmentEvent> = eventsFlow.asSharedFlow()

    private var videoId: VideoId? = null
    private var fetched: List<Segment> = emptyList()
    private var targets: List<Target> = emptyList()
    private var inside: Target? = null
    private var suppressed: Target? = null
    private var fetchJob: Job? = null

    private val jobs: List<Job> = listOf(
        scope.launch { player.state.collect { onState(it) } },
        scope.launch { actions.collect { recompute() } },
        scope.launch {
            player.events.collect { event ->
                if (event is PlayerEvent.PositionDiscontinuity && event.reason == SeekReason.User) onUserSeek(event.to)
            }
        },
        scope.launch { player.progress.collect { onProgress(it) } },
    )

    /** User accepted a Prompt (or pressed "skip"): seeks to the segment end. */
    public fun skip(segment: Segment) {
        val duration = player.progress.value.duration
        player.seekTo(if (duration != null) minOf(segment.end, duration) else segment.end, SeekReason.SegmentSkip)
    }

    public fun close() {
        jobs.forEach { it.cancel() }
        fetchJob?.cancel()
    }

    private fun onState(state: PlayerState) {
        val id = state.videoId?.takeUnless { state.isLive }
        if (id == videoId) return
        videoId = id
        fetched = emptyList()
        inside = null
        suppressed = null
        fetchJob?.cancel()
        recompute()
        if (id == null) return
        fetchJob = scope.launch {
            val result = try {
                provider.segments(id)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: Exception) {
                // Spec §3.7: provider failures mean "no segments"; the provider owns logging (no URLs here).
                emptyList()
            }
            if (videoId == id) {
                fetched = result.filter { it.end - it.start >= MIN_LENGTH }.sortedBy { it.start }
                recompute()
            }
        }
    }

    private fun recompute() {
        val current = actions.value
        val listed = fetched.filter { action(current, it) != SegmentAction.Off }
        segmentsState.value = listed
        val actionable = listed.filter { action(current, it) in ACTIONABLE }
        targets = merge(actionable, current)
    }

    private fun onUserSeek(position: Duration) {
        val target = targets.firstOrNull { position in it }
        suppressed = target
        inside = target
    }

    @Suppress("ReturnCount") // guard clauses
    private fun onProgress(progress: PlaybackProgress) {
        val position = progress.position
        suppressed?.let { if (position !in it) suppressed = null }
        val target = targets.firstOrNull { position in it }
        if (target == null) {
            inside = null
            return
        }
        if (target.segment == inside?.segment || target.segment == suppressed?.segment) return
        if (!player.state.value.isPlaying) return
        inside = target
        when (target.action) {
            SegmentAction.Skip -> {
                skip(target.segment)
                eventsFlow.tryEmit(SegmentEvent.Skipped(target.segment))
            }
            else -> eventsFlow.tryEmit(SegmentEvent.Prompt(target.segment))
        }
    }

    private data class Target(val segment: Segment, val action: SegmentAction) {
        operator fun contains(position: Duration): Boolean = position >= segment.start && position < segment.end
    }

    private companion object {
        val MIN_LENGTH: Duration = 1.seconds
        val MERGE_GAP: Duration = 500.milliseconds
        const val EVENT_BUFFER = 16
        val ACTIONABLE = setOf(SegmentAction.Skip, SegmentAction.Ask)

        fun action(actions: Map<SegmentCategory, SegmentAction>, segment: Segment): SegmentAction =
            actions[segment.category] ?: SegmentAction.Off

        /** Overlapping or < 0.5 s apart → one target to the largest end; Skip wins over Ask in a merged group. */
        fun merge(sorted: List<Segment>, actions: Map<SegmentCategory, SegmentAction>): List<Target> {
            val result = mutableListOf<Target>()
            for (segment in sorted) {
                val last = result.lastOrNull()
                val segmentAction = action(actions, segment)
                if (last != null && segment.start - last.segment.end < MERGE_GAP) {
                    val end = maxOf(last.segment.end, segment.end)
                    val mergedAction = if (segmentAction == SegmentAction.Skip) SegmentAction.Skip else last.action
                    result[result.lastIndex] = Target(last.segment.copy(end = end), mergedAction)
                } else {
                    result += Target(segment, segmentAction)
                }
            }
            return result
        }
    }
}
