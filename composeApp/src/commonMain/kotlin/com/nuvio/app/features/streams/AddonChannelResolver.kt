package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.supportsResource
import com.nuvio.app.features.catalog.CATALOG_PAGE_SIZE
import com.nuvio.app.features.catalog.fetchCatalogPage
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.details.MetaDetails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val ADDON_CHANNEL_CACHE_TTL_MS = 5 * 60 * 1000L
private const val MAX_CATALOG_PAGES = 100

data class ResolvedAddonChannelTarget(
    val addonId: String,
    val addonName: String,
    val manifest: AddonManifest,
    val manifestUrl: String,
    val type: String,
    val channelId: String,
    val channelName: String,
)

/** Small session-memory cache; expiration is evaluated on every read. */
internal class AddonChannelCatalogCache<T>(
    private val ttlMs: Long = ADDON_CHANNEL_CACHE_TTL_MS,
    private val nowMs: () -> Long = { platformNowMs() },
) {
    private data class Entry<T>(val value: T, val storedAtMs: Long)
    private val entries = mutableMapOf<String, Entry<T>>()

    fun get(key: String): T? {
        val entry = entries[key] ?: return null
        if (nowMs() - entry.storedAtMs >= ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    fun put(key: String, value: T) {
        entries[key] = Entry(value = value, storedAtMs = nowMs())
    }

    fun clear() {
        entries.clear()
    }
}

private val addonChannelCacheTimeOrigin = kotlin.time.TimeSource.Monotonic.markNow()

private fun platformNowMs(): Long =
    addonChannelCacheTimeOrigin.elapsedNow().inWholeMilliseconds

internal data class AddonChannelLink(
    val channelName: String,
    val addonName: String,
)

internal fun parseAddonChannelLink(name: String): AddonChannelLink? {
    val trimmed = name.trim()
    if (!trimmed.endsWith(")")) return null
    val openingParenthesis = trimmed.lastIndexOf('(')
    if (openingParenthesis <= 0) return null
    val channelName = trimmed.substring(0, openingParenthesis).trim()
    val addonName = trimmed.substring(openingParenthesis + 1, trimmed.length - 1).trim()
    if (channelName.isBlank() || addonName.isBlank()) return null
    return AddonChannelLink(channelName = channelName, addonName = addonName)
}

internal fun normalizeAddonChannelName(value: String): String =
    value.trim()
        .replace(Regex("\\s+"), " ")
        .lowercase()
        .map { char -> ADDON_CHANNEL_DIACRITICS[char] ?: char }
        .joinToString(separator = "")

private val ADDON_CHANNEL_DIACRITICS = mapOf(
    'á' to 'a', 'à' to 'a', 'â' to 'a', 'ã' to 'a', 'ä' to 'a',
    'é' to 'e', 'è' to 'e', 'ê' to 'e', 'ë' to 'e',
    'í' to 'i', 'ì' to 'i', 'î' to 'i', 'ï' to 'i',
    'ó' to 'o', 'ò' to 'o', 'ô' to 'o', 'õ' to 'o', 'ö' to 'o',
    'ú' to 'u', 'ù' to 'u', 'û' to 'u', 'ü' to 'u',
    'ç' to 'c', 'ñ' to 'n',
)

/**
 * Resolves Nuvio Guide addon-channel links against catalogs exposed by installed addons.
 * Catalog responses are cached in memory for five minutes and paged only when the catalog
 * advertises the standard "skip" extra property.
 */
object AddonChannelResolver {
    private val catalogCache = AddonChannelCatalogCache<List<MetaPreview>>()
    private val resolvedTargetsByMetaId =
        MutableStateFlow<Map<String, List<ResolvedAddonChannelTarget>>>(emptyMap())

    fun cachedTargets(metaId: String): List<ResolvedAddonChannelTarget> =
        resolvedTargetsByMetaId.value[metaId].orEmpty()

    suspend fun resolve(meta: MetaDetails): List<ResolvedAddonChannelTarget> {
        val links = meta.links.asSequence()
            .filter { it.category == "addon-channel" }
            .mapNotNull { parseAddonChannelLink(it.name) }
            .toList()
        if (links.isEmpty()) {
            resolvedTargetsByMetaId.update { it + (meta.id to emptyList()) }
            return emptyList()
        }

        val installedAddons = AddonRepository.uiState.value.addons
            .filter { it.enabled && it.manifest != null }
            .filter { addon ->
                links.any { link ->
                    addonNameMatches(addon, link.addonName)
                }
            }

        val resolved = mutableListOf<ResolvedAddonChannelTarget>()
        for (link in links) {
            val matchingAddons = installedAddons.filter { addon -> addonNameMatches(addon, link.addonName) }
            for (addon in matchingAddons) {
                val manifest = addon.manifest ?: continue
                val channel = findChannel(addon, manifest, link.channelName) ?: continue
                val supportedType = sequenceOf(channel.type)
                    .plus(manifest.types.asSequence())
                    .distinct()
                    .firstOrNull { type -> manifest.supportsResource("stream", type, channel.id) }
                    ?: continue

                resolved += ResolvedAddonChannelTarget(
                    addonId = addon.streamAddonInstanceId(manifest.id),
                    addonName = addon.displayTitle,
                    manifest = manifest,
                    manifestUrl = addon.manifestUrl,
                    type = supportedType,
                    channelId = channel.id,
                    channelName = channel.name,
                )
            }
        }
        val result = resolved.distinctBy { it.addonId to it.channelId }
        resolvedTargetsByMetaId.update { current ->
            (current + (meta.id to result)).entries
                .toList()
                .takeLast(32)
                .associate { it.toPair() }
        }
        return result
    }

    private suspend fun findChannel(
        addon: ManagedAddon,
        manifest: AddonManifest,
        requestedChannelName: String,
    ): MetaPreview? {
        val requestedName = normalizeAddonChannelName(requestedChannelName)
        if (requestedName.isBlank()) return null
        val channelCatalogs = manifest.catalogs.filter { it.type.equals("channel", ignoreCase = true) }
        for (catalog in channelCatalogs) {
            val cacheKey = "${addon.manifestUrl}|channel|${catalog.id}"
            val cached = catalogCache.get(cacheKey)
            val items = cached ?: runCatching {
                loadCatalogItems(addon.manifestUrl, catalog.id, catalog.type, catalog.extra.any {
                    it.name.equals("skip", ignoreCase = true)
                }).also { catalogCache.put(cacheKey, it) }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                emptyList()
            }
            items.firstOrNull { item ->
                normalizeAddonChannelName(item.name) == requestedName
            }?.let { return it }
        }
        return null
    }

    private suspend fun loadCatalogItems(
        manifestUrl: String,
        catalogId: String,
        catalogType: String,
        supportsSkip: Boolean,
    ): List<MetaPreview> {
        val items = mutableListOf<MetaPreview>()
        var skip: Int? = null
        var pageCount = 0
        do {
            val page = fetchCatalogPage(
                manifestUrl = manifestUrl,
                type = catalogType,
                catalogId = catalogId,
                skip = skip,
            )
            items += page.items
            pageCount++
            skip = if (supportsSkip && page.rawItemCount >= CATALOG_PAGE_SIZE && page.nextSkip != null) {
                page.nextSkip
            } else {
                null
            }
        } while (skip != null && pageCount < MAX_CATALOG_PAGES)
        return items
    }

    private fun addonNameMatches(addon: ManagedAddon, requestedName: String): Boolean {
        val normalized = normalizeAddonChannelName(requestedName)
        return normalized.isNotBlank() && (
            normalizeAddonChannelName(addon.displayTitle) == normalized ||
                normalizeAddonChannelName(addon.manifest?.name.orEmpty()) == normalized
            )
    }
}
