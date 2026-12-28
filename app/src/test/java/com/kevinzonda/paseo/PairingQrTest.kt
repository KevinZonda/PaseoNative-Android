package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.b64
import com.kevinzonda.paseo.feature.host.PairingQr
import com.kevinzonda.paseo.feature.host.pairingQr
import com.kevinzonda.paseo.feature.host.qrPhotoSize
import java.net.URLEncoder
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class PairingQrTest {
    private val direct = "tcp://desk.local:6767?invite=one-use"
    private val relay = "relay://relay.example:443/demo?key=" +
        URLEncoder.encode(ByteArray(32).b64(), "UTF-8") + "&ssl=true&security=protected"

    @Test fun supportedLinksRoundTripWithoutRewritingInvitations() {
        val offer = """{"v":3,"serverId":"studio","daemonPublicKeyB64":"${ByteArray(32).b64()}","relay":{"endpoint":"relay.example:443","routeId":"rt-${"a".repeat(52)}"}}"""
        val url = "https://app.paseo.sh/#offer=" +
            Base64.getUrlEncoder().withoutPadding().encodeToString(offer.toByteArray())
        for (link in listOf(direct, relay, url, "wss://studio.local/ws",
            "paseo://pair#connect=" + URLEncoder.encode(relay, "UTF-8"))) {
            val match = pairingQr(listOf(" $link ")) as PairingQr.Match
            assertEquals(link, match.link)
            assertFalse(match.toString().contains(link))
        }
    }

    @Test fun unrelatedAndBrokenCodesDoNotReplaceAHost() {
        assertSame(PairingQr.Empty, pairingQr(emptyList()))
        for (other in listOf("https://example.org", "wifi", "paseo://pair#offer=bad",
            "relay://example.org:443/abc", "tcp://example.org:6767", "$relay&ssl=false")) {
            assertSame(PairingQr.Unsupported, pairingQr(listOf(other)))
        }
    }

    @Test fun ignoreUnrelatedAndDuplicateCodesButDoNotChooseBetweenTwoHosts() {
        val match = pairingQr(listOf("https://example.org", direct, direct)) as PairingQr.Match
        assertEquals(direct, match.link)
        assertSame(PairingQr.Multiple, pairingQr(listOf(direct, relay)))
    }

    @Test fun cameraPhotosKeepModuleDetailAndLargeInputsStayBounded() {
        for ((w, h) in listOf(4032 to 3024, 3024 to 4032, 600 to 600)) {
            assertEquals(w to h, qrPhotoSize(w, h))
        }
        for ((w, h) in listOf(16384 to 12288, 1 to 20000, 12000 to 900)) {
            val (width, height) = qrPhotoSize(w, h)
            assertTrue(width in 1..6144 && height in 1..6144)
            assertTrue(width * height <= 12_500_000)
        }
    }
}
