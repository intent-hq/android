package dev.intentapp.android.connection

import android.os.Bundle
import android.widget.Button
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import dev.intentapp.android.R

/** Keep the scanner in the user's orientation and support inverted dark-terminal QR codes. */
class PairingScannerActivity : CaptureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scanner = findViewById<DecoratedBarcodeView>(R.id.zxing_barcode_scanner)
        scanner.barcodeView.decoderFactory = PairingQrDecoderFactory()
        scanner.barcodeView.cameraSettings =
            configurePairingCameraSettings(scanner.barcodeView.cameraSettings)
        scanner.barcodeView.marginFraction = PAIRING_SCANNER_MARGIN_FRACTION
    }

    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.pairing_scanner)
        findViewById<Button>(R.id.close_scanner).setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
        return findViewById(R.id.zxing_barcode_scanner)
    }

    override fun onResume() {
        super.onResume()
        findViewById<DecoratedBarcodeView>(R.id.zxing_barcode_scanner)
            .setStatusText(
                "Point the camera at the QR code from Settings \u2192 Mobile or intentd pair."
            )
    }
}
