package dev.intentapp.android.connection

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.Reader
import com.google.zxing.Result
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.Decoder
import com.journeyapps.barcodescanner.DecoderFactory
import com.journeyapps.barcodescanner.camera.CameraSettings
import java.util.EnumMap

internal const val PAIRING_SCANNER_MARGIN_FRACTION = 0.05
private const val MIN_GAP_CLOSE_HEIGHT = 160
private const val LARGE_FRAME_HEIGHT = 500
private const val SMALL_FRAME_GAP_RADIUS = 1
private const val LARGE_FRAME_GAP_RADIUS = 2
private const val BYTE_MASK = 0xFF
private const val MAX_LUMINANCE = 255

/** Configures continuous autofocus so dense terminal QR codes stay sharp on monitors. */
internal fun configurePairingCameraSettings(settings: CameraSettings): CameraSettings =
    settings.apply {
        focusMode = CameraSettings.FocusMode.CONTINUOUS
        isContinuousFocusEnabled = true
    }

/**
 * Decodes both dark-on-light (desktop UI, light terminal) and light-on-dark (dark terminal
 * `intentd pair`) QR codes, with fallback passes for uneven screen glare and terminal line gaps.
 */
internal class PairingQrDecoderFactory : DecoderFactory {
    override fun createDecoder(baseHints: MutableMap<DecodeHintType, *>?): Decoder {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        if (baseHints != null) hints.putAll(baseHints)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        hints[DecodeHintType.TRY_HARDER] = true
        val reader = MultiFormatReader().apply { setHints(hints) }
        return PairingQrDecoder(reader)
    }
}

internal class PairingQrDecoder(reader: Reader) : Decoder(reader) {
    override fun decode(source: LuminanceSource): Result? {
        val inverted = source.invert()
        return decodeHybrid(source)
            ?: decodeHybrid(inverted)
            ?: decodeHistogram(source)
            ?: decodeHistogram(inverted)
            ?: decodeBridgedTerminalRows(source, inverted)
    }

    private fun decodeHybrid(source: LuminanceSource): Result? =
        decode(BinaryBitmap(HybridBinarizer(source)))

    private fun decodeHistogram(source: LuminanceSource): Result? =
        decode(BinaryBitmap(GlobalHistogramBinarizer(source)))

    private fun decodeBridgedTerminalRows(
        normal: LuminanceSource,
        inverted: LuminanceSource
    ): Result? {
        if (normal.height < MIN_GAP_CLOSE_HEIGHT) return null
        val radius = if (normal.height >= LARGE_FRAME_HEIGHT) {
            LARGE_FRAME_GAP_RADIUS
        } else {
            SMALL_FRAME_GAP_RADIUS
        }
        return decodeHybrid(closeVerticalGaps(inverted, radius))
            ?: decodeHybrid(closeVerticalGaps(normal, radius))
    }
}

// Vertical morphological closing bridges thin line-height seams between Dense1x2 terminal rows.
private fun closeVerticalGaps(source: LuminanceSource, radius: Int): LuminanceSource {
    val width = source.width
    val height = source.height
    val eroded = verticalExtrema(source.matrix, width, height, radius, takeMin = true)
    val closed = verticalExtrema(eroded, width, height, radius, takeMin = false)
    return ByteLuminanceSource(closed, width, height)
}

private fun verticalExtrema(
    pixels: ByteArray,
    width: Int,
    height: Int,
    radius: Int,
    takeMin: Boolean
): ByteArray {
    val output = ByteArray(width * height)
    for (y in 0 until height) {
        val yStart = (y - radius).coerceAtLeast(0)
        val yEnd = (y + radius).coerceAtMost(height - 1)
        val rowOffset = y * width
        for (x in 0 until width) {
            output[rowOffset + x] = columnExtremum(pixels, width, x, yStart, yEnd, takeMin).toByte()
        }
    }
    return output
}

@Suppress("LongParameterList")
private fun columnExtremum(
    pixels: ByteArray,
    width: Int,
    x: Int,
    yStart: Int,
    yEnd: Int,
    takeMin: Boolean
): Int {
    var best = if (takeMin) MAX_LUMINANCE else 0
    for (yy in yStart..yEnd) {
        val value = pixels[yy * width + x].toInt() and BYTE_MASK
        best = if (takeMin) minOf(best, value) else maxOf(best, value)
    }
    return best
}

private class ByteLuminanceSource(private val pixels: ByteArray, width: Int, height: Int) :
    LuminanceSource(width, height) {
    override fun getRow(y: Int, row: ByteArray?): ByteArray {
        val target = if (row != null && row.size >= width) row else ByteArray(width)
        System.arraycopy(pixels, y * width, target, 0, width)
        return target
    }

    override fun getMatrix(): ByteArray = pixels
}
