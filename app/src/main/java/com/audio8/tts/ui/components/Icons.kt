package com.audio8.tts.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcToRelative(r, r, 0f, false, true, r * 2, 0f)
    arcToRelative(r, r, 0f, false, true, r * 2, 0f)
    close()
}

private fun monoStrokeIcon(
    name: String,
    strokeWidth: Float = 1.8f,
    block: PathBuilder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(
    stroke = SolidColor(Color.Black),
    strokeLineWidth = strokeWidth,
    strokeLineCap = StrokeCap.Round,
    strokeLineJoin = StrokeJoin.Round,
    pathBuilder = block,
).build()

private fun monoFillIcon(name: String, block: PathBuilder.() -> Unit): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(
    fill = SolidColor(Color.Black),
    pathBuilder = block,
).build()

/** Custom 24x24 linear icon set, 1.5dp optical stroke at 20dp display size, round caps. */
object MonoIcons {
    val Settings: ImageVector by lazy {
        monoStrokeIcon("MonoSettings") {
            // Three sliders: track lines at y = 7 / 12 / 17 with one knob each.
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(4f, 12f); lineTo(20f, 12f)
            moveTo(4f, 17f); lineTo(20f, 17f)
            circle(15f, 7f, 2.2f)
            circle(8.5f, 12f, 2.2f)
            circle(13f, 17f, 2.2f)
        }
    }

    val Close: ImageVector by lazy {
        monoStrokeIcon("MonoClose") {
            moveTo(6f, 6f); lineTo(18f, 18f)
            moveTo(18f, 6f); lineTo(6f, 18f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        monoStrokeIcon("MonoChevronRight", 1.9f) {
            moveTo(9f, 5.5f); lineTo(15.5f, 12f); lineTo(9f, 18.5f)
        }
    }

    val ChevronLeft: ImageVector by lazy {
        monoStrokeIcon("MonoChevronLeft", 1.9f) {
            moveTo(15f, 5.5f); lineTo(8.5f, 12f); lineTo(15f, 18.5f)
        }
    }

    val ChevronDown: ImageVector by lazy {
        monoStrokeIcon("MonoChevronDown", 1.9f) {
            moveTo(5.5f, 9f); lineTo(12f, 15.5f); lineTo(18.5f, 9f)
        }
    }

    val ArrowUp: ImageVector by lazy {
        monoStrokeIcon("MonoArrowUp") {
            moveTo(12f, 19f); lineTo(12f, 5f)
            moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
        }
    }

    val ArrowDown: ImageVector by lazy {
        monoStrokeIcon("MonoArrowDown") {
            moveTo(12f, 5f); lineTo(12f, 19f)
            moveTo(6f, 13f); lineTo(12f, 19f); lineTo(18f, 13f)
        }
    }

    val Play: ImageVector by lazy {
        monoFillIcon("MonoPlay") {
            moveTo(8f, 5.4f)
            lineTo(18.8f, 12f)
            lineTo(8f, 18.6f)
            close()
        }
    }

    val Stop: ImageVector by lazy {
        monoFillIcon("MonoStop") {
            moveTo(7.2f, 7.2f)
            lineTo(16.8f, 7.2f)
            lineTo(16.8f, 16.8f)
            lineTo(7.2f, 16.8f)
            close()
        }
    }

    val Pause: ImageVector by lazy {
        monoStrokeIcon("MonoPause", 2.6f) {
            moveTo(9f, 6.5f); lineTo(9f, 17.5f)
            moveTo(15f, 6.5f); lineTo(15f, 17.5f)
        }
    }

    val Check: ImageVector by lazy {
        monoStrokeIcon("MonoCheck", 2f) {
            moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 6.8f)
        }
    }

    val Plus: ImageVector by lazy {
        monoStrokeIcon("MonoPlus") {
            moveTo(12f, 5f); lineTo(12f, 19f)
            moveTo(5f, 12f); lineTo(19f, 12f)
        }
    }

    val Minus: ImageVector by lazy {
        monoStrokeIcon("MonoMinus") {
            moveTo(5f, 12f); lineTo(19f, 12f)
        }
    }

    val More: ImageVector by lazy {
        monoStrokeIcon("MonoMore", 3.4f) {
            moveTo(5f, 12f); lineTo(5.01f, 12f)
            moveTo(12f, 12f); lineTo(12.01f, 12f)
            moveTo(19f, 12f); lineTo(19.01f, 12f)
        }
    }

    val Info: ImageVector by lazy {
        monoStrokeIcon("MonoInfo") {
            circle(12f, 12f, 8.8f)
            moveTo(12f, 11f); lineTo(12f, 16.5f)
            moveTo(12f, 7.6f); lineTo(12.01f, 7.6f)
        }
    }

    val Refresh: ImageVector by lazy {
        monoStrokeIcon("MonoRefresh") {
            moveTo(6.4f, 8.2f)
            curveTo(8.3f, 5.2f, 12.3f, 4.1f, 15.5f, 5.6f)
            curveTo(18.3f, 6.9f, 19.8f, 10.0f, 19.2f, 13.0f)
            moveTo(15.9f, 12.5f)
            lineTo(19.2f, 13.1f)
            lineTo(20.3f, 9.9f)
            moveTo(17.6f, 15.8f)
            curveTo(15.7f, 18.8f, 11.7f, 19.9f, 8.5f, 18.4f)
            curveTo(5.7f, 17.1f, 4.2f, 14.0f, 4.8f, 11.0f)
            moveTo(8.1f, 11.5f)
            lineTo(4.8f, 10.9f)
            lineTo(3.7f, 14.1f)
        }
    }

    val Download: ImageVector by lazy {
        monoStrokeIcon("MonoDownload") {
            moveTo(12f, 4f); lineTo(12f, 15f)
            moveTo(7.5f, 10.5f); lineTo(12f, 15f); lineTo(16.5f, 10.5f)
            moveTo(5f, 19.5f); lineTo(19f, 19.5f)
        }
    }

    val Mic: ImageVector by lazy {
        monoStrokeIcon("MonoMic") {
            moveTo(9f, 6f)
            arcToRelative(3f, 3f, 0f, false, true, 6f, 0f)
            lineTo(15f, 11.5f)
            arcToRelative(3f, 3f, 0f, false, true, -6f, 0f)
            close()
            moveTo(5.5f, 10.5f)
            arcToRelative(6.5f, 6.5f, 0f, false, false, 13f, 0f)
            moveTo(12f, 17f); lineTo(12f, 21f)
            moveTo(8.5f, 21f); lineTo(15.5f, 21f)
        }
    }

    val Import: ImageVector by lazy {
        monoStrokeIcon("MonoImport") {
            moveTo(12f, 3.5f); lineTo(12f, 14f)
            moveTo(7.5f, 9.5f); lineTo(12f, 14f); lineTo(16.5f, 9.5f)
            moveTo(4.5f, 15f); lineTo(4.5f, 19.5f); lineTo(19.5f, 19.5f); lineTo(19.5f, 15f)
        }
    }

    val Trash: ImageVector by lazy {
        monoStrokeIcon("MonoTrash") {
            moveTo(4.5f, 7f); lineTo(19.5f, 7f)
            moveTo(9f, 7f); lineTo(9f, 4.5f); lineTo(15f, 4.5f); lineTo(15f, 7f)
            moveTo(6.5f, 7f); lineTo(7.4f, 19.5f); lineTo(16.6f, 19.5f); lineTo(17.5f, 7f)
        }
    }
}
