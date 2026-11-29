package tv.telvy.feature.channel

import tv.telvy.data.youtube.api.ChannelTab

/** Test tags of the channel screen. */
internal object ChannelTags {
    const val Loading: String = "channel:loading"
    const val Header: String = "channel:header"
    const val Tabs: String = "channel:tabs"

    fun tab(tab: ChannelTab): String = "channel:tab:$tab"

    fun grid(tab: ChannelTab): String = "channel:grid:$tab"
}
