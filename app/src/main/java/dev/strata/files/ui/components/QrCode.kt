package dev.strata.files.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * A QR code of [text] for another phone's camera. Dark modules on the lighter of the theme's surfaces, so it
 * scans in dark mode too (many scanners can't read inverted codes).
 */
@Composable
fun QrCode(text: String, description: String, modifier: Modifier = Modifier, size: Dp = 200.dp) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
    }
    val colors = MaterialTheme.colorScheme
    val lightSurface = colors.surface.luminance() > 0.5f
    val background = if (lightSurface) colors.surface else colors.inverseSurface
    val modules = if (lightSurface) colors.onSurface else colors.inverseOnSurface
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = background) {
        Box(Modifier.padding(16.dp)) {
            Canvas(Modifier.size(size).semantics { contentDescription = description }) {
                val cell = this.size.width / matrix.width
                for (y in 0 until matrix.height) {
                    for (x in 0 until matrix.width) {
                        if (matrix[x, y]) drawRect(modules, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                    }
                }
            }
        }
    }
}
