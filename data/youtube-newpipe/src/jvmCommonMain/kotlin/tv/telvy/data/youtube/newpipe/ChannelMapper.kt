package tv.telvy.data.youtube.newpipe

import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.data.youtube.api.ChannelDetails
import tv.telvy.data.youtube.api.ChannelTab

internal object ChannelMapper {
    fun channelDetails(id: ChannelId, data: ChannelData): ChannelDetails {
        val info = data.info
        val tabNames = info.tabs.orEmpty().mapNotNull { it.contentFilters.firstOrNull() }.toSet()
        return ChannelDetails(
            channel = Channel(
                id = id,
                name = info.name.orEmpty(),
                avatar = NewPipeMapper.thumbnails(info.avatars),
                subscriberCount = NewPipeMapper.countOrNull(info.subscriberCount),
            ),
            handle = data.handle,
            description = info.description.orEmpty().trim(),
            banners = NewPipeMapper.thumbnails(info.banners),
            isVerified = info.isVerified,
            tabs = ChannelTab.entries.filter { it.newPipeName in tabNames },
        )
    }
}
