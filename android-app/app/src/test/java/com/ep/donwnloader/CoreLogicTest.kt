package com.ep.donwnloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {
    @Test
    fun strictPlatformDetectionRejectsLookalikes() {
        assertEquals("twitter", Extractors.detect("https://x.com/alice/status/123")?.platform)
        assertEquals("twitter", Extractors.detect("https://x.com/123user/status/456")?.platform)
        assertEquals("instagram", Extractors.detect("https://www.instagram.com/reel/abc_12/")?.platform)
        assertEquals("bluesky", Extractors.detect("bsky.app/profile/alice.test/post/abc123")?.platform)
        assertNull(Extractors.detect("https://evilx.com/alice/status/123"))
        assertNull(Extractors.detect("https://example.com/?next=https://x.com/alice/status/123"))
    }

    @Test
    fun proxyParserHandlesIpv6AndRejectsUnsupportedProtocols() {
        val proxy = ProxyUrl.parse("socks5://[::1]:7890")!!
        assertEquals("::1", proxy.host)
        assertEquals("socks5://[::1]:7890", proxy.display())
        assertNull(ProxyUrl.parse("ftp://example.org:21"))
    }

    @Test
    fun semanticVersionComparisonUsesNumericComponents() {
        assertTrue(UpdateChecker.compare("v1.10.0", "v1.9.9") > 0)
        assertEquals(0, UpdateChecker.compare("v1.3.1", "1.3.1"))
    }
}
