// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneSeatsPolicyTest {
    @Test
    fun `android 14 normal memory default two seats and adjustable two to four`() {
        val default = PhoneSeatsPolicy.detect(sdk = 34, lowRam = false)
        assertEquals(2, default.max)
        assertNull(default.reason)
        // 用户可调范围 2–4，越界值收敛到范围端点。
        assertEquals(2, PhoneSeatsPolicy.detect(34, false, 0).max)
        assertEquals(2, PhoneSeatsPolicy.detect(34, false, 1).max)
        assertEquals(2, PhoneSeatsPolicy.detect(34, false, 2).max)
        assertEquals(3, PhoneSeatsPolicy.detect(34, false, 3).max)
        assertEquals(4, PhoneSeatsPolicy.detect(34, false, 4).max)
        assertEquals(4, PhoneSeatsPolicy.detect(34, false, 9).max)
    }

    @Test
    fun `android 13 and below only allows single seat`() {
        val limit = PhoneSeatsPolicy.detect(sdk = 33, lowRam = false, userMax = 3)
        assertEquals(1, limit.max)
        assertNotNull(limit.reason)
    }

    @Test
    fun `low ram device only allows single seat`() {
        val limit = PhoneSeatsPolicy.detect(sdk = 35, lowRam = true, userMax = 3)
        assertEquals(1, limit.max)
        assertNotNull(limit.reason)
    }
}