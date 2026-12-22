package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AddonManifestLiveTvTest {
    @Test
    fun parserRetainsTvResourcesAndHybridCatalogTypes() {
        val manifest = AddonManifestParser.parse(
            manifestUrl = "https://hybrid.example/manifest.json",
            payload = """
                {
                  "id":"hybrid",
                  "name":"Hybrid",
                  "version":"1.0.0",
                  "types":["movie","series"],
                  "resources":[
                    {"name":"catalog","types":["movie","series"]},
                    {"name":"stream","types":["tv","channel","channels"]}
                  ],
                  "catalogs":[
                    {"type":"movie","id":"popular","name":"Movies"},
                    {"type":"series","id":"popular","name":"Series"},
                    {"type":"tv","id":"live","name":"Live TV"}
                  ]
                }
            """.trimIndent(),
        )

        assertTrue(manifest.supportsLiveTv())
        assertEquals(listOf("movie", "series"), manifest.types)
        assertEquals(listOf("movie", "series"), manifest.catalogs.take(2).map { it.type })
        assertEquals("tv", manifest.catalogs.last().type)
        assertEquals(listOf("tv", "channel", "channels"), manifest.resources.last().types)
    }
}
