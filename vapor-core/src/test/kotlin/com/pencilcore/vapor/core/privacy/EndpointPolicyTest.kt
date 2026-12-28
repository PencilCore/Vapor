// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core.privacy

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 远程端点明文 HTTP 策略：公网 http 默认拒绝，本机 / 局域网 / 模拟器与手动开关放行。 */
class EndpointPolicyTest {

    @Before
    fun setUp() {
        EndpointPolicy.allowInsecureHttp = false
    }

    @After
    fun tearDown() {
        EndpointPolicy.allowInsecureHttp = false
    }

    @Test
    fun remotePlainHttpIsRejectedByDefault() {
        assertFalse(EndpointPolicy.isPlainHttpAllowed("http://api.example.com/v1"))
        assertFalse(EndpointPolicy.isPlainHttpAllowed("http://203.0.113.10:8080/v1"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("https://api.example.com/v1"))
    }

    @Test
    fun localAndPrivateLanPlainHttpIsAllowed() {
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://localhost:11434/v1"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://127.0.0.1:5000"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://10.0.2.2:8080/v1"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://192.168.1.10:5000"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://10.1.2.3:8000"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://172.16.5.5:8000"))
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://[::1]:5000"))
        assertFalse(EndpointPolicy.isPlainHttpAllowed("http://172.32.0.1:8000"))
        assertFalse(EndpointPolicy.isPlainHttpAllowed("http://192.169.1.1:8000"))
    }

    @Test
    fun explicitToggleAllowsRemotePlainHttp() {
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://api.example.com/v1", allowInsecureHttp = true))
        EndpointPolicy.allowInsecureHttp = true
        assertTrue(EndpointPolicy.isPlainHttpAllowed("http://api.example.com/v1"))
    }
}