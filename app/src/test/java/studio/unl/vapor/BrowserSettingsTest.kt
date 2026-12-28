// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserSettingsTest {

    @Test
    fun desktopSiteForcesDesktopUserAgent() {
        val mobile = BrowserSettings()
        assertEquals("sys-ua", mobile.effectiveUserAgent("sys-ua", desktopSite = false))
        assertEquals(BrowserSettings.UA_DESKTOP_VALUE, mobile.effectiveUserAgent("sys-ua", desktopSite = true))
    }

    @Test
    fun mobileModeKeepsConfiguredUserAgentPreset() {
        val android = BrowserSettings(userAgentMode = BrowserSettings.UA_ANDROID)
        assertEquals(BrowserSettings.UA_ANDROID_VALUE, android.effectiveUserAgent("sys-ua", desktopSite = false))
        val custom = BrowserSettings(userAgentMode = BrowserSettings.UA_CUSTOM, customUserAgent = "MyAgent/1.0")
        assertEquals("MyAgent/1.0", custom.effectiveUserAgent("sys-ua", desktopSite = false))
    }

    @Test
    fun defaultDesktopSiteIsPreservedByNormalization() {
        assertEquals(true, BrowserSettings(defaultDesktopSite = true).normalized().defaultDesktopSite)
        assertEquals(false, BrowserSettings().normalized().defaultDesktopSite)
    }
}