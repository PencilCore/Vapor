// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PersonaBackgroundCodecTest {

    @Test
    fun personaBackgroundRoundTripsThroughJson() {
        val backgrounds = mapOf(
            "preset:tutor" to PersonaBackground(
                dark = AppearanceBackground(
                    gradientWallpaper = GradientWallpaper.DEFAULT.id,
                    wallpaperTransparency = 0.35f,
                    wallpaperBlur = 0.25f,
                ),
                light = AppearanceBackground(solidBackgroundColor = "#F4F1EA"),
            ),
            "p-custom-1" to PersonaBackground(
                dark = AppearanceBackground(
                    wallpaperPath = "/data/wallpaper/a.webp",
                    wallpaperBlurMode = WallpaperBlurMode.RANGE.persistedValue,
                ),
                light = AppearanceBackground(),
            ),
        )
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<Map<String, PersonaBackground>>(json.encodeToString(backgrounds))
        assertEquals(backgrounds, decoded)
    }

    @Test
    fun unknownKeysAreIgnoredAndMissingBackgroundFallsBackToNull() {
        val json = Json { ignoreUnknownKeys = true }
        assertNull(PersonaBackgrounds.backgroundFor(""))
        val decoded = json.decodeFromString<Map<String, PersonaBackground>>("""{"p1":{"dark":{"unknownField":1}}}""")
        assertEquals(PersonaBackground(), decoded["p1"])
        assertEquals(
            emptyMap<String, PersonaBackground>(),
            runCatching { json.decodeFromString<Map<String, PersonaBackground>>("") }.getOrDefault(emptyMap()),
        )
    }
}