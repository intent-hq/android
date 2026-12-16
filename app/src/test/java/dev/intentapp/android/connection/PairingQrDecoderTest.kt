package dev.intentapp.android.connection

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.camera.CameraSettings
import dev.intent.core.protocol.pairing.PairingPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingQrDecoderTest {
    private val decoder = PairingQrDecoderFactory().createDecoder(null)
    private val fingerprint = List(32) { index -> "%02X".format(index) }.joinToString(":")
    private val token = "0123456789abcdef".repeat(4)
    private val tunnel = "tco2FwQk1mX3pZ9rL8vN2wK5jH7gF4dS6aQ1eR3tY0uI8oP9lM2nB4vC6xZ7kJ5hG3fD1" +
        "sA9qW8eE7rT6yU5iO4pL3kM2nN1bV0cX"
    private val pairUri =
        "intent://pair?v=1&host=100.114.49.28&port=5181&fp=$fingerprint&token=$token&tc=$tunnel"

    @Test
    fun `decodes light and inverted dark terminal intentd pair qr codes`() {
        val matrix = encodeQr(pairUri)
        val light = renderTerminalQr(
            matrix,
            scaleX = 8,
            scaleY = 1.0,
            foreground = 20,
            background = 240
        )
        val dark = renderTerminalQr(
            matrix,
            scaleX = 8,
            scaleY = 1.0,
            foreground = 220,
            background = 25
        )
        val lowContrastDark = renderTerminalQr(
            matrix,
            scaleX = 8,
            scaleY = 1.0,
            foreground = 180,
            background = 40
        )

        listOf(light, dark, lowContrastDark).forEach { source ->
            val decoded = decoder.decode(source)?.text
            assertEquals(pairUri, decoded)
            val payload = PairingPayload.parse(requireNotNull(decoded))
            assertNotNull(payload)
            assertEquals(listOf("100.114.49.28"), payload?.hosts)
            assertEquals(5181, payload?.port)
            assertEquals(tunnel, payload?.tcAddress)
        }
    }

    @Test
    fun `decodes vertically stretched and row gapped terminal qr codes`() {
        val matrix = encodeQr(pairUri)
        val stretchedDark = renderTerminalQr(
            matrix,
            scaleX = 8,
            scaleY = 1.25,
            foreground = 220,
            background = 25
        )
        val gappedDark = renderTerminalQr(
            matrix,
            scaleX = 8,
            scaleY = 1.15,
            foreground = 220,
            background = 25,
            rowGapFraction = 0.12
        )
        val gappedLight = renderTerminalQr(
            matrix,
            scaleX = 8,
            scaleY = 1.20,
            foreground = 20,
            background = 240,
            rowGapFraction = 0.12
        )
        val compactDark = renderTerminalQr(
            matrix,
            scaleX = 4,
            scaleY = 1.10,
            foreground = 220,
            background = 25,
            rowGapFraction = 0.12
        )

        listOf(stretchedDark, gappedDark, gappedLight, compactDark).forEach { source ->
            assertEquals(pairUri, decoder.decode(source)?.text)
        }
    }

    @Test
    fun `decodes hostless tailcat only intentd pair qr code on dark terminal`() {
        val hostlessUri =
            "intent://pair?v=1&host=&port=5181&fp=$fingerprint&token=$token&tc=$tunnel"
        val dark = renderTerminalQr(
            encodeQr(hostlessUri),
            scaleX = 6,
            scaleY = 1.10,
            foreground = 225,
            background = 20
        )

        val decoded = decoder.decode(dark)?.text
        assertEquals(hostlessUri, decoded)
        val payload = requireNotNull(PairingPayload.parse(requireNotNull(decoded)))
        assertTrue(payload.hosts.isEmpty())
        assertEquals(tunnel, payload.tcAddress)
    }

    @Test
    fun `returns null without throwing when frame contains no qr code`() {
        val blank = ByteArray(240 * 240) { 30 }
        val source = PlanarYUVLuminanceSource(blank, 240, 240, 0, 0, 240, 240, false)
        assertNull(decoder.decode(source))
    }

    @Test
    fun `configures continuous autofocus for pairing camera settings`() {
        val settings = configurePairingCameraSettings(CameraSettings())
        assertEquals(CameraSettings.FocusMode.CONTINUOUS, settings.focusMode)
        assertTrue(settings.isContinuousFocusEnabled)
    }

    private fun encodeQr(text: String): BitMatrix = QRCodeWriter().encode(
        text,
        BarcodeFormat.QR_CODE,
        0,
        0,
        mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 0
        )
    )

    @Suppress("LongParameterList")
    private fun renderTerminalQr(
        matrix: BitMatrix,
        scaleX: Int,
        scaleY: Double,
        foreground: Int,
        background: Int,
        quietModules: Int = 4,
        rowGapFraction: Double = 0.0
    ): LuminanceSource {
        val width = (matrix.width + 2 * quietModules) * scaleX
        val cellHeight = kotlin.math.round(scaleX * scaleY).toInt().coerceAtLeast(1)
        val height = (matrix.height + 2 * quietModules) * cellHeight
        val pixels = ByteArray(width * height) { background.toByte() }
        val gapPixels = kotlin.math.round(cellHeight * 2 * rowGapFraction).toInt()
        for (my in 0 until matrix.height) {
            for (mx in 0 until matrix.width) {
                if (!matrix[mx, my]) continue
                val x0 = (mx + quietModules) * scaleX
                val y0 = (my + quietModules) * cellHeight
                var yEnd = y0 + cellHeight
                if (gapPixels > 0 && my % 2 == 1) {
                    yEnd = (yEnd - gapPixels).coerceAtLeast(y0 + 1)
                }
                fillRect(
                    pixels,
                    width,
                    x0 until (x0 + scaleX).coerceAtMost(width),
                    y0 until yEnd.coerceAtMost(height),
                    foreground.toByte()
                )
            }
        }
        return PlanarYUVLuminanceSource(pixels, width, height, 0, 0, width, height, false)
    }

    private fun fillRect(pixels: ByteArray, stride: Int, xs: IntRange, ys: IntRange, color: Byte) {
        for (y in ys) {
            val rowOffset = y * stride
            for (x in xs) {
                pixels[rowOffset + x] = color
            }
        }
    }
}
