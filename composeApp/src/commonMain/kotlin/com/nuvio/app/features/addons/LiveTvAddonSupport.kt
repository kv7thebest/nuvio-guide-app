package com.nuvio.app.features.addons

/**
 * TV support is additive: an addon may expose movie/series catalogs and still
 * provide one or more live-TV resources or catalogs.
 */
fun AddonManifest.supportsLiveTv(): Boolean {
    val tvTypes = setOf("tv", "channel", "channels")
    val hasTvResource = resources.any { resource ->
        resource.name.equals("tv", ignoreCase = true) ||
            resource.name.equals("channel", ignoreCase = true) ||
            resource.name.equals("channels", ignoreCase = true) ||
            resource.types.any { it.lowercase() in tvTypes }
    }
    val hasTvCatalog = catalogs.any { catalog ->
        catalog.type.lowercase() in tvTypes
    }
    return hasTvResource || hasTvCatalog || types.any { it.lowercase() in tvTypes }
}

/** Enabled addons with a parsed manifest that advertises a TV resource/catalog. */
fun List<ManagedAddon>.liveTvAddons(): List<ManagedAddon> =
    filter { addon ->
        addon.enabled && addon.manifest?.supportsLiveTv() == true
    }
