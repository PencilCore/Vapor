// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplaySelfGuardTest {
    @Test
    fun detectsSelfPackageWithWhitespace() {
        assertTrue(isSelfVirtualDisplayPackage("studio.unl.vapor", "studio.unl.vapor"))
        assertTrue(isSelfVirtualDisplayPackage(" studio.unl.vapor ", "studio.unl.vapor"))
        assertFalse(isSelfVirtualDisplayPackage("com.android.settings", "studio.unl.vapor"))
        assertFalse(isSelfVirtualDisplayPackage(null, "studio.unl.vapor"))
    }
}