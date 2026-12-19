package com.daraza.app.finance

import com.daraza.app.data.local.MetadataCodec
import org.junit.Assert.assertEquals
import org.junit.Test

class MetadataCodecTest {
    private fun roundTrip(m: Map<String, String>) = assertEquals(m, MetadataCodec.decode(MetadataCodec.encode(m)))

    @Test fun `empty map`() { assertEquals("{}", MetadataCodec.encode(emptyMap())); assertEquals(emptyMap<String, String>(), MetadataCodec.decode("{}")) }

    @Test fun `keys are sorted so output is deterministic`() =
        assertEquals("""{"a":"1","b":"2","c":"3"}""", MetadataCodec.encode(linkedMapOf("c" to "3", "a" to "1", "b" to "2")))

    @Test fun `round trip of ordinary values`() = roundTrip(mapOf("method" to "UPI", "reference" to "UTR 12345", "interestPaise" to "40000"))

    @Test fun `special characters are escaped and restored`() =
        roundTrip(mapOf("reason" to "said \"waive it\"\nnew line\ttab \\ backslash / slash", "unicode" to "₹ 100 — रुपये", "ctl" to "\u0001\u001f"))

    @Test fun `empty strings`() = roundTrip(mapOf("" to "", "k" to ""))

    @Test fun `whitespace in the json is tolerated`() = assertEquals(mapOf("a" to "b", "c" to "d"), MetadataCodec.decode(""" { "a" : "b" , "c":"d" } """))

    @Test(expected = IllegalArgumentException::class) fun `malformed json is rejected`() { MetadataCodec.decode("""{"a":"b""") }
    @Test(expected = IllegalArgumentException::class) fun `trailing data is rejected`() { MetadataCodec.decode("""{"a":"b"} x""") }
    @Test(expected = IllegalArgumentException::class) fun `not an object is rejected`() { MetadataCodec.decode("""["a"]""") }
}
