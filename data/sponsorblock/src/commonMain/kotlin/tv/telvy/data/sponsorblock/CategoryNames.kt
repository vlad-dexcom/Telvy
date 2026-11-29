package tv.telvy.data.sponsorblock

import tv.telvy.core.model.SegmentCategory
import tv.telvy.player.api.SegmentAction

/** API name of each category (spec §3.3.1), also stored in `sponsorblock_category.category`. */
internal val SegmentCategory.apiName: String
    get() = when (this) {
        SegmentCategory.Sponsor -> "sponsor"
        SegmentCategory.SelfPromo -> "selfpromo"
        SegmentCategory.Interaction -> "interaction"
        SegmentCategory.Intro -> "intro"
        SegmentCategory.Outro -> "outro"
        SegmentCategory.Preview -> "preview"
        SegmentCategory.MusicOfftopic -> "music_offtopic"
        SegmentCategory.Filler -> "filler"
    }

internal fun categoryOfApiName(name: String): SegmentCategory? =
    SegmentCategory.entries.firstOrNull { it.apiName == name }

/** `skip|ask|show|off` (spec §3.3.2). */
internal val SegmentAction.storedName: String get() = name.lowercase()

internal fun actionOfStoredName(name: String): SegmentAction? =
    SegmentAction.entries.firstOrNull { it.storedName == name }
