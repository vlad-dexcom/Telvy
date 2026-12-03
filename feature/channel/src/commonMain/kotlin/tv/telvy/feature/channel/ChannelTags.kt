package tv.telvy.feature.channel

import tv.telvy.data.youtube.api.ChannelTab

/** Test tags of the channel screen. */
internal object ChannelTags {
    const val Loading: String = "channel:loading"
    const val Header: String = "channel:header"
    const val HeaderPlaceholder: String = "channel:header-placeholder"
    const val Banner: String = "channel:banner"
    const val BannerGradient: String = "channel:banner-gradient"
    const val Avatar: String = "channel:avatar"
    const val Name: String = "channel:name"
    const val Meta: String = "channel:meta"
    const val Tabs: String = "channel:tabs"
    const val Chrome: String = "channel:chrome"
    const val CompactBar: String = "channel:compact-bar"

    fun tab(tab: ChannelTab): String = "channel:tab:$tab"

    fun grid(tab: ChannelTab): String = "channel:grid:$tab"
}
