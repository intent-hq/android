package dev.intentapp.android.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingScanDecisionTest {
    private val fingerprint = List(32) { index -> "%02X".format(index) }.joinToString(":")
    private val token = "0123456789abcdef".repeat(4)
    private val tunnel = "tco2FwQk1mX3pZ9rL8vN2wK5jH7gF4dS6aQ1eR3tY0uI8oP9lM2nB4vC6xZ7kJ5hG3fD1"

    @Test
    fun `accepts intentd pair links with direct hosts, tailcat, node mode, and whitespace`() {
        val full =
            "intent://pair?v=1&host=100.114.49.28&port=5181&fp=$fingerprint&token=$token&tc=$tunnel"
        val hostless = "intent://pair?v=1&host=&port=5181&fp=$fingerprint&token=$token&tc=$tunnel"
        val nodeMode = "intent://pair?v=1&host=100.114.49.28,fd00::1&port=5181" +
            "&fp=$fingerprint&token=$token&mode=node"

        assertEquals(PairingScanDecision.Valid(full), evaluateScannedQrCode("  $full\n"))
        assertEquals(PairingScanDecision.Valid(hostless), evaluateScannedQrCode(hostless))
        assertEquals(PairingScanDecision.Valid(nodeMode), evaluateScannedQrCode(nodeMode))
    }

    @Test
    fun `rejects node invite and unrelated qr codes with redacted errors`() {
        val nodeInvite = evaluateScannedQrCode(
            "intent://node?v=1&host=10.0.0.2&port=5181&token=NODE_SECRET"
        )
        assertTrue(nodeInvite is PairingScanDecision.Invalid)
        val nodeMessage = (nodeInvite as PairingScanDecision.Invalid).message
        assertEquals(NODE_INVITE_QR_ERROR, nodeMessage)
        assertFalse(nodeMessage.contains("NODE_SECRET"))

        val unrelated = evaluateScannedQrCode("https://example.com/private-token")
        assertTrue(unrelated is PairingScanDecision.Invalid)
        val unrelatedMessage = (unrelated as PairingScanDecision.Invalid).message
        assertEquals(INVALID_PAIRING_LINK_ERROR, unrelatedMessage)
        assertFalse(unrelatedMessage.contains("private-token"))
    }
}
