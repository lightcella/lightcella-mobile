package com.lightcella.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The few icons the screens use, drawn as 24 dp strokes: no icon library for a dozen glyphs. */
object Glyphs {
    val Back = glyph("M15 5l-7 7 7 7", autoMirror = true)
    val Chevron = glyph("M9 5l7 7-7 7", autoMirror = true)
    val Info = glyph("M12 3a9 9 0 1 0 0.01 0z", "M12 11v5.5", "M12 7.6v0.2")
    val Gear =
        glyph(
            "M12 8.8a3.2 3.2 0 1 0 0.01 0z",
            "M12 2.8v2.4M12 18.8v2.4M2.8 12h2.4M18.8 12h2.4M5.5 5.5l1.7 1.7M16.8 16.8l1.7 1.7M5.5 18.5l1.7-1.7" +
                "M16.8 7.2l1.7-1.7",
        )
    val Check = glyph("M5 12.5l4.5 4.5L19 7.5", width = 2.2f)
    val Up = glyph("M12 19V6M6.5 11.5L12 6l5.5 5.5", width = 2.2f)
    val Wifi = glyph("M3 9.5a13 13 0 0 1 18 0M6 13a8.5 8.5 0 0 1 12 0M9 16.4a4 4 0 0 1 6 0", "M12 19.4v0.2")
    val Pause = glyph("M9 6v12M15 6v12", width = 2.4f)
    val Warn = glyph("M12 4l9 16H3z", "M12 10v4.5", "M12 17.2v0.2")
    val Clock = glyph("M12 3.5a8.5 8.5 0 1 0 0.01 0z", "M12 7.5V12l3 2")
    val Folder = glyph("M3.5 7.5a2 2 0 0 1 2-2h4l2 2h7a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z")
    val External =
        glyph(
            "M14 4h6v6",
            "M20 4l-9 9",
            "M18 14v4.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 4 18.5v-11A1.5 1.5 0 0 1 5.5 6H10",
        )
    val Search = glyph("M10.5 4a6.5 6.5 0 1 0 0.01 0z", "M15.5 15.5L20 20")

    private fun glyph(
        vararg paths: String,
        width: Float = 2f,
        autoMirror: Boolean = false,
    ): ImageVector {
        val builder =
            ImageVector.Builder(
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f,
                autoMirror = autoMirror,
            )
        for (path in paths) {
            builder.addPath(
                pathData = addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return builder.build()
    }
}
