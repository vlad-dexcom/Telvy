package tv.telvy.feature.auth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import tv.telvy.core.designsystem.theme.TelvyTheme
import kotlin.math.floor
import kotlin.math.min

/** Modules of light margin around the code required by the QR specification. */
internal const val QrQuietZone = 4

/**
 * The white plate behind the QR (screens-restyle §3.9): it only adds a margin **outside** the QR's own quiet zone, so
 * the code stays black on white at any theme; the plate's corners may be rounded, the QR canvas is not clipped.
 */
@Composable
internal fun QrPlate(content: @Composable () -> Unit) {
    Box(
        Modifier
            .background(Color.White, TelvyTheme.shapes.medium)
            .padding(TelvyTheme.spacing.s),
    ) { content() }
}

/** Draws [matrix] on Canvas: black on white, 4-module quiet zone, regardless of theme. */
@Composable
public fun QrCodeImage(matrix: QrMatrix, contentDescription: String, modifier: Modifier = Modifier) {
    Canvas(
        modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        },
    ) {
        drawRect(Color.White)
        val modulesPerSide = matrix.size + 2 * QrQuietZone
        // Whole pixels per module keep module edges sharp (no anti-aliased grey seams).
        val raw = min(size.width, size.height) / modulesPerSide
        val module = if (raw >= 1f) floor(raw) else raw
        val side = module * modulesPerSide
        val left = floor((size.width - side) / 2) + QrQuietZone * module
        val top = floor((size.height - side) / 2) + QrQuietZone * module
        for (y in 0 until matrix.size) {
            var x = 0
            while (x < matrix.size) {
                if (!matrix[x, y]) {
                    x++
                    continue
                }
                val start = x
                while (x < matrix.size && matrix[x, y]) x++
                drawRect(
                    color = Color.Black,
                    topLeft = Offset(left + start * module, top + y * module),
                    size = Size((x - start) * module, module),
                )
            }
        }
    }
}
