package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.fetchAddonResponseText
import com.nuvio.app.features.addons.liveTvAddons
import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamParser
import com.nuvio.app.features.streams.LiveTvStreamIdentity
import com.nuvio.app.features.streams.LiveTvStreamSource

/**
 * A discovered Stremio catalog that can supply live channels. Hybrid addons are
 * deliberately retained: movie/series catalogs do not disqualify a TV catalog.
 */
data class LiveTvCatalogTarget(
    val addonId: String,
    val addonName: String,
    val manifestUrl: String,
    val catalogType: String,
    val catalogId: String,
    val category: String,
)

data class LiveTvChannelMetadata(
    val channelId: String,
    val name: String,
    val category: String = "Outros",
    val description: String? = null,
    val programTitle: String? = null,
    val programDescription: String? = null,
    val programStartEpochMillis: Long? = null,
    val programEndEpochMillis: Long? = null,
) {
    /** EPG is optional; a channel remains visible without it. */
    val hasEpg: Boolean
        get() = !programTitle.isNullOrBlank() ||
            !programDescription.isNullOrBlank() ||
            programStartEpochMillis != null ||
            programEndEpochMillis != null
}

data class LiveTvChannel(
    val addonId: String,
    val addonName: String,
    val manifestUrl: String,
    val metadata: LiveTvChannelMetadata,
    /** Ordered alternatives. All alternatives belong to this exact channel/event. */
    val sources: List<LiveTvStreamSource>,
) {
    val identity: String
        get() = listOf(addonId, manifestUrl, metadata.channelId).joinToString("|")
}

sealed interface LiveTvFilter {
    data object All : LiveTvFilter
    data class Addon(val addonId: String, val manifestUrl: String) : LiveTvFilter
    data class Category(val category: String) : LiveTvFilter
}

object LiveTvAggregator {
    private val tvTypes = setOf("tv", "channel", "channels")

    fun discoverCatalogs(addons: List<ManagedAddon>): List<LiveTvCatalogTarget> =
        addons.liveTvAddons().flatMap { addon ->
            val manifest = addon.manifest ?: return@flatMap emptyList()
            val addonId = manifest.id
            val tvCatalogs = manifest.catalogs.filter { it.type.lowercase() in tvTypes }
            tvCatalogs.map { catalog ->
                LiveTvCatalogTarget(
                    addonId = addonId,
                    addonName = addon.displayTitle,
                    manifestUrl = addon.manifestUrl,
                    catalogType = catalog.type,
                    catalogId = catalog.id,
                    category = catalog.name,
                )
            }
        }.distinctBy { target ->
            listOf(target.addonId, target.manifestUrl, target.catalogType, target.catalogId).joinToString("|")
        }

    /** Resolve streams against the manifest URL belonging to this installed addon. */
    suspend fun resolveChannelStreams(
        target: LiveTvCatalogTarget,
        channelId: String,
    ): List<StreamItem> {
        val url = buildAddonResourceUrl(
            manifestUrl = target.manifestUrl,
            resource = "stream",
            type = target.catalogType,
            id = channelId,
        )
        val payload = fetchAddonResponseText(url)
        return StreamParser.parse(payload, target.addonName, target.addonId)
    }

    /**
     * Convert catalog channels and their stream responses into stable channel
     * rows. Identity includes the addon, manifest URL, channel, event and index;
     * equal channel names/IDs from different addons never overwrite each other.
     */
    fun aggregate(
        channels: List<LiveTvChannelMetadata>,
        target: LiveTvCatalogTarget,
        streamsByChannelAndEvent: Map<Pair<String, String>, List<StreamItem>>,
    ): List<LiveTvChannel> = channels.map { metadata ->
        val eventKey = metadata.programStartEpochMillis?.toString()
            ?: metadata.programTitle?.takeIf(String::isNotBlank)
            ?: metadata.channelId
        val sources = streamsByChannelAndEvent[metadata.channelId to eventKey].orEmpty()
            .mapIndexed { index, stream ->
                LiveTvStreamSource(
                    identity = LiveTvStreamIdentity(
                        addonId = target.addonId,
                        manifestUrl = target.manifestUrl,
                        channelId = metadata.channelId,
                        eventKey = eventKey,
                        sourceIndex = index,
                    ),
                    stream = stream,
                )
            }
        LiveTvChannel(
            addonId = target.addonId,
            addonName = target.addonName,
            manifestUrl = target.manifestUrl,
            metadata = metadata,
            sources = sources,
        )
    }

    /** Deduplicate only exact compound identities, never by channel name or URL. */
    fun deduplicate(channels: List<LiveTvChannel>): List<LiveTvChannel> {
        val seen = mutableSetOf<LiveTvStreamIdentity>()
        return channels.map { channel ->
            channel.copy(
                sources = channel.sources.filter { source -> seen.add(source.identity) },
            )
        }
    }

    fun filter(
        channels: List<LiveTvChannel>,
        filter: LiveTvFilter = LiveTvFilter.All,
        query: String = "",
    ): List<LiveTvChannel> {
        val normalizedQuery = query.trim().lowercase()
        return channels.filter { channel ->
            val matchesFilter = when (filter) {
                LiveTvFilter.All -> true
                is LiveTvFilter.Addon -> channel.addonId == filter.addonId &&
                    channel.manifestUrl == filter.manifestUrl
                is LiveTvFilter.Category -> channel.metadata.category.equals(filter.category, ignoreCase = true)
            }
            val searchable = listOfNotNull(
                channel.metadata.name,
                channel.metadata.category,
                channel.metadata.description,
                channel.metadata.programTitle,
                channel.metadata.programDescription,
                channel.addonName,
            ).joinToString(" ").lowercase()
            matchesFilter && (normalizedQuery.isEmpty() || searchable.contains(normalizedQuery))
        }
    }

    /**
     * Fallback candidates are restricted to one addon + manifest + channel +
     * event. The caller can try them in their original provider order.
     */
    fun fallbackSources(channel: LiveTvChannel): List<LiveTvStreamSource> {
        val eventKey = channel.metadata.programStartEpochMillis?.toString()
            ?: channel.metadata.programTitle?.takeIf(String::isNotBlank)
            ?: channel.metadata.channelId
        return channel.sources
            .filter { source ->
                source.identity.addonId == channel.addonId &&
                    source.identity.manifestUrl == channel.manifestUrl &&
                    source.identity.channelId == channel.metadata.channelId &&
                    source.identity.eventKey == eventKey
            }
            .sortedBy { it.identity.sourceIndex }
    }
    }

    fun AddonCatalog.isLiveTvCatalog(): Boolean = type.lowercase() in tvTypes
}
