package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.LiveTvStreamIdentity
import com.nuvio.app.features.streams.LiveTvStreamSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LiveTvAggregatorTest {
    private fun addon(
        id: String,
        url: String,
        types: List<String>,
        catalogs: List<AddonCatalog>,
        resources: List<AddonResource> = emptyList(),
    ) = ManagedAddon(
        manifestUrl = url,
        manifest = AddonManifest(
            id = id,
            name = id,
            description = "",
            version = "1",
            resources = resources,
            types = types,
            catalogs = catalogs,
            transportUrl = url,
        ),
    )

    private fun target(id: String, url: String = "https://$id.example/manifest.json") =
        LiveTvCatalogTarget(
            addonId = id,
            addonName = id,
            manifestUrl = url,
            catalogType = "tv",
            catalogId = "live",
            category = "Esportes",
        )

    private fun stream(id: String) = StreamItem(
        name = id,
        url = "https://stream.example/$id.m3u8",
        addonName = "Addon",
        addonId = "addon:$id",
    )

    @Test
    fun sameChannelFromDifferentAddonsKeepsIndependentIdentity() {
        val first = LiveTvAggregator.aggregate(
            listOf(LiveTvChannelMetadata("espn", "ESPN")),
            target("addon-a"),
            mapOf(("espn" to "espn") to listOf(stream("a"))),
        ).single()
        val second = LiveTvAggregator.aggregate(
            listOf(LiveTvChannelMetadata("espn", "ESPN")),
            target("addon-b"),
            mapOf(("espn" to "espn") to listOf(stream("b"))),
        ).single()

        assertNotEquals(first.sources.single().identity, second.sources.single().identity)
        assertEquals(2, LiveTvAggregator.deduplicate(listOf(first, second)).sumOf { it.sources.size })
    }

    @Test
    fun hybridAddonIsDiscoveredAlongsideMovieAndSeriesCatalogs() {
        val hybrid = addon(
            id = "hybrid",
            url = "https://hybrid.example/manifest.json",
            types = listOf("movie", "series"),
            catalogs = listOf(
                AddonCatalog("movie", "popular", "Filmes"),
                AddonCatalog("series", "popular", "Séries"),
                AddonCatalog("tv", "live", "Ao vivo"),
            ),
        )

        val discovered = LiveTvAggregator.discoverCatalogs(listOf(hybrid))

        assertEquals(1, discovered.size)
        assertEquals("live", discovered.single().catalogId)
        assertEquals("tv", discovered.single().catalogType)
    }

    @Test
    fun missingEpgDoesNotHideChannel() {
        val result = LiveTvAggregator.aggregate(
            listOf(LiveTvChannelMetadata(channelId = "news", name = "News HD")),
            target("news-addon"),
            emptyMap(),
        )

        assertEquals(1, result.size)
        assertFalse(result.single().metadata.hasEpg)
        assertTrue(result.single().sources.isEmpty())
    }

    @Test
    fun differentEventsOnSameChannelDoNotCollide() {
        val metadata = listOf(
            LiveTvChannelMetadata("sport", "Sport", programTitle = "Partida A", programStartEpochMillis = 1000),
            LiveTvChannelMetadata("sport", "Sport", programTitle = "Partida B", programStartEpochMillis = 2000),
        )
        val result = metadata.map { channel ->
            val key = channel.programStartEpochMillis.toString()
            LiveTvAggregator.aggregate(
                listOf(channel),
                target("sports-addon"),
                mapOf(("sport" to key) to listOf(stream(key))),
            ).single()
        }

        assertNotEquals(result[0].sources.single().identity, result[1].sources.single().identity)
        assertEquals("1000", result[0].sources.single().identity.eventKey)
        assertEquals("2000", result[1].sources.single().identity.eventKey)
    }

    @Test
    fun fallbackIsOrderedAndRestrictedToSameChannelAndEvent() {
        val metadata = LiveTvChannelMetadata(
            channelId = "espn",
            name = "ESPN",
            programTitle = "Final",
            programStartEpochMillis = 5000,
        )
        val target = target("addon-a")
        val channel = LiveTvAggregator.aggregate(
            listOf(metadata),
            target,
            mapOf(("espn" to "5000") to listOf(stream("first"), stream("second"))),
        ).single()
        val otherChannelSource = LiveTvStreamSource(
            identity = channel.sources.first().identity.copy(channelId = "sportv", sourceIndex = 9),
            stream = stream("other-channel"),
        )
        val otherEventSource = LiveTvStreamSource(
            identity = channel.sources.first().identity.copy(eventKey = "different-event", sourceIndex = 10),
            stream = stream("other-event"),
        )
        val mixed = channel.copy(sources = channel.sources + otherChannelSource + otherEventSource)

        assertEquals(listOf(0, 1), LiveTvAggregator.fallbackSources(mixed).map { it.identity.sourceIndex })
        assertEquals(listOf("first", "second"), LiveTvAggregator.fallbackSources(mixed).map { it.stream.name })
    }

    @Test
    fun addonAndCategoryFiltersAndSearchAreIndependent() {
        val firstTarget = target("one")
        val secondTarget = target("two")
        val first = LiveTvAggregator.aggregate(
            listOf(LiveTvChannelMetadata("a", "News", category = "Notícias")),
            firstTarget,
            emptyMap(),
        )
        val second = LiveTvAggregator.aggregate(
            listOf(LiveTvChannelMetadata("b", "Sports", category = "Esportes")),
            secondTarget,
            emptyMap(),
        )
        val all = first + second

        assertEquals(listOf("News"), LiveTvAggregator.filter(all, LiveTvFilter.Addon("one", firstTarget.manifestUrl)).map { it.metadata.name })
        assertEquals(listOf("Sports"), LiveTvAggregator.filter(all, LiveTvFilter.Category("Esportes")).map { it.metadata.name })
        assertEquals(listOf("News"), LiveTvAggregator.filter(all, query = "news").map { it.metadata.name })
    }
}
