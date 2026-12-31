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
    arcToRelative(r, r, 0f, false, true, -r * 2, 0f)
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

/** Filled glyph whose corners are rounded by a round-join outline of the same color. */
private fun monoSoftShapeIcon(
    name: String,
    strokeWidth: Float = 2.8f,
    block: PathBuilder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).path(
    fill = SolidColor(Color.Black),
    stroke = SolidColor(Color.Black),
    strokeLineWidth = strokeWidth,
    strokeLineCap = StrokeCap.Round,
    strokeLineJoin = StrokeJoin.Round,
    pathBuilder = block,
).build()

/** Custom 24x24 linear icon set: 1.5dp optical stroke at 20dp display size, round caps and round joins. */
object MonoIcons {
    val Settings: ImageVector by lazy {
        monoStrokeIcon("MonoSettings") {
            moveTo(3.8f, 7f); lineTo(12.2f, 7f)
            moveTo(17.8f, 7f); lineTo(20.2f, 7f)
            moveTo(3.8f, 12f); lineTo(5.7f, 12f)
            moveTo(11.3f, 12f); lineTo(20.2f, 12f)
            moveTo(3.8f, 17f); lineTo(10.2f, 17f)
            moveTo(15.8f, 17f); lineTo(20.2f, 17f)
            circle(15f, 7f, 2.4f)
            circle(8.5f, 12f, 2.4f)
            circle(13f, 17f, 2.4f)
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
        monoSoftShapeIcon("MonoPlay", strokeWidth = 2.8f) {
            moveTo(8.3f, 5.5f)
            lineTo(18.4f, 12f)
            lineTo(8.3f, 18.5f)
            close()
        }
    }

    val Stop: ImageVector by lazy {
        monoFillIcon("MonoStop") {
            moveTo(9.8f, 7f)
            lineTo(14.2f, 7f)
            curveTo(15.75f, 7f, 17.2f, 8.25f, 17.2f, 9.8f)
            lineTo(17.2f, 14.2f)
            curveTo(17.2f, 15.75f, 15.75f, 17.2f, 14.2f, 17.2f)
            lineTo(9.8f, 17.2f)
            curveTo(8.25f, 17.2f, 6.8f, 15.75f, 6.8f, 14.2f)
            lineTo(6.8f, 9.8f)
            curveTo(6.8f, 8.25f, 8.25f, 7f, 9.8f, 7f)
            close()
        }
    }

    val Pause: ImageVector by lazy {
        monoStrokeIcon("MonoPause", 2.8f) {
            moveTo(8.8f, 6.8f); lineTo(8.8f, 17.2f)
            moveTo(15.2f, 6.8f); lineTo(15.2f, 17.2f)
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
        monoStrokeIcon("MonoInfo", 2.1f) {
            circle(12f, 12f, 8.4f)
            moveTo(12f, 10.8f); lineTo(12f, 16.6f)
            moveTo(12f, 7.1f); lineTo(12.01f, 7.1f)
        }
    }

    val Refresh: ImageVector by lazy {
        monoStrokeIcon("MonoRefresh") {
            moveTo(6.4f, 8.2f)
            curveTo(8.3f, 5.2f, 12.3f, 4.1f, 15.5f, 5.6f)
            curveTo(18.3f, 6.9f, 19.8f, 10.0f, 19.2f, 13.0f)
            moveTo(15.9f, 12.5f)
            curveTo(16.5f, 12.6f, 17.0f, 12.9f, 19.2f, 13.1f)
            moveTo(19.2f, 13.1f)
            lineTo(20.0f, 10.2f)
            moveTo(17.6f, 15.8f)
            curveTo(15.7f, 18.8f, 11.7f, 19.9f, 8.5f, 18.4f)
            curveTo(5.7f, 17.1f, 4.2f, 14.0f, 4.8f, 11.0f)
            moveTo(8.1f, 11.5f)
            curveTo(7.5f, 11.4f, 7.0f, 11.1f, 4.8f, 10.9f)
            moveTo(4.8f, 10.9f)
            lineTo(4.0f, 13.8f)
        }
    }

    val Download: ImageVector by lazy {
        monoStrokeIcon("MonoDownload") {
            moveTo(12f, 3.8f); lineTo(12f, 14.6f)
            moveTo(7.5f, 10.2f); lineTo(12f, 14.7f); lineTo(16.5f, 10.2f)
            // Rounded U tray (curves instead of 90-degree corners).
            moveTo(4.6f, 15.8f)
            curveTo(4.6f, 19.2f, 6.2f, 20.3f, 9.2f, 20.3f)
            lineTo(14.8f, 20.3f)
            curveTo(17.8f, 20.3f, 19.4f, 19.2f, 19.4f, 15.8f)
        }
    }

    val Share: ImageVector by lazy {
        monoStrokeIcon("MonoShare", 1.7f) {
            circle(6.2f, 12f, 2.3f)
            circle(17.6f, 6f, 2.3f)
            circle(17.6f, 18f, 2.3f)
            moveTo(8.3f, 10.8f); lineTo(15.5f, 7.2f)
            moveTo(8.3f, 13.2f); lineTo(15.5f, 16.8f)
        }
    }

    val Wave: ImageVector by lazy {
        monoStrokeIcon("MonoWave", 2f) {
            moveTo(4.5f, 10f); lineTo(4.5f, 14f)
            moveTo(8.2f, 7.2f); lineTo(8.2f, 16.8f)
            moveTo(12f, 4.5f); lineTo(12f, 19.5f)
            moveTo(15.8f, 7.8f); lineTo(15.8f, 16.2f)
            moveTo(19.5f, 10.5f); lineTo(19.5f, 13.5f)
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
            moveTo(12f, 17f); lineTo(12f, 20.5f)
            moveTo(8.8f, 20.5f); lineTo(15.2f, 20.5f)
        }
    }

    val Import: ImageVector by lazy {
        monoStrokeIcon("MonoImport") {
            moveTo(12f, 3.8f); lineTo(12f, 13.4f)
            moveTo(7.5f, 9.4f); lineTo(12f, 13.9f); lineTo(16.5f, 9.4f)
            moveTo(4.6f, 16f)
            curveTo(4.6f, 19.4f, 6.2f, 20.5f, 9.2f, 20.5f)
            lineTo(14.8f, 20.5f)
            curveTo(17.8f, 20.5f, 19.4f, 19.4f, 19.4f, 16f)
        }
    }

    val Trash: ImageVector by lazy {
        monoStrokeIcon("MonoTrash") {
            moveTo(4.8f, 7.2f)
            curveTo(8.5f, 6.7f, 15.5f, 6.7f, 19.2f, 7.2f)
            moveTo(9.2f, 6.8f)
            curveTo(9.2f, 4.6f, 14.8f, 4.6f, 14.8f, 6.8f)
            moveTo(6.6f, 7.2f)
            lineTo(7.5f, 17.6f)
            curveTo(7.7f, 20.2f, 9f, 20.5f, 12f, 20.5f)
            curveTo(15f, 20.5f, 16.3f, 20.2f, 16.5f, 17.6f)
            lineTo(17.4f, 7.2f)
        }
    }
}
