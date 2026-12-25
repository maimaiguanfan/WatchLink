package io.github.watchlink.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Built-in stroked vector glyphs for the "来源应用" list. Every glyph shares one 24x24 viewport,
 * 1.8 unit round stroke and no fill, tinted by the caller like the app's Back/Next/Shield icons.
 * They are the zero-transfer default icon for each official business domain; the official upk
 * icon is requested on demand when a row is opened and replaces this glyph only when it loads.
 */

private fun glyph(name: String, block: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) { block() }
    }.build()

private val packageGlyph: ImageVector by lazy {
    glyph("LiveSourcePackage") {
        moveTo(12f, 3f); lineTo(20f, 7.5f); lineTo(20f, 16.5f); lineTo(12f, 21f)
        lineTo(4f, 16.5f); lineTo(4f, 7.5f); close()
        moveTo(4f, 7.5f); lineTo(12f, 12f); lineTo(20f, 7.5f)
        moveTo(12f, 12f); lineTo(12f, 21f)
    }
}

private val carGlyph: ImageVector by lazy {
    glyph("LiveSourceCar") {
        moveTo(4.5f, 16f); lineTo(4.5f, 11.5f); lineTo(7f, 7.5f); lineTo(17f, 7.5f)
        lineTo(19.5f, 11.5f); lineTo(19.5f, 16f)
        moveTo(4.5f, 16f); lineTo(6.5f, 16f); lineTo(6.5f, 18.5f); lineTo(9.5f, 18.5f)
        lineTo(9.5f, 16f); lineTo(14.5f, 16f); lineTo(14.5f, 18.5f); lineTo(17.5f, 18.5f)
        lineTo(17.5f, 16f); lineTo(19.5f, 16f)
    }
}

private val transitGlyph: ImageVector by lazy {
    glyph("LiveSourceTransit") {
        moveTo(6f, 4f); lineTo(18f, 4f); lineTo(18f, 16f); lineTo(6f, 16f); close()
        moveTo(6f, 9f); lineTo(18f, 9f)
        moveTo(8f, 20f); lineTo(10f, 16f)
        moveTo(16f, 20f); lineTo(14f, 16f)
        moveTo(9.5f, 12.5f); lineTo(9.6f, 12.5f)
        moveTo(14.4f, 12.5f); lineTo(14.5f, 12.5f)
    }
}

private val trafficGlyph: ImageVector by lazy {
    glyph("LiveSourceTraffic") {
        moveTo(8f, 3f); lineTo(16f, 3f); lineTo(16f, 19f); lineTo(8f, 19f); close()
        moveTo(12f, 19f); lineTo(12f, 21.5f)
        moveTo(12f, 7f); lineTo(12.01f, 7f)
        moveTo(12f, 11f); lineTo(12.01f, 11f)
        moveTo(12f, 15f); lineTo(12.01f, 15f)
    }
}

private val boltGlyph: ImageVector by lazy {
    glyph("LiveSourceBolt") {
        moveTo(13f, 2.5f); lineTo(5f, 13.5f); lineTo(11f, 13.5f); lineTo(10f, 21.5f)
        lineTo(19f, 10.5f); lineTo(13f, 10.5f); close()
    }
}

private val cardGlyph: ImageVector by lazy {
    glyph("LiveSourceCard") {
        moveTo(3f, 6f); lineTo(21f, 6f); lineTo(21f, 18f); lineTo(3f, 18f); close()
        moveTo(3f, 10f); lineTo(21f, 10f)
        moveTo(6.5f, 14.5f); lineTo(10.5f, 14.5f)
    }
}

private val mediaGlyph: ImageVector by lazy {
    glyph("LiveSourceMedia") {
        moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
    }
}

private val gameGlyph: ImageVector by lazy {
    glyph("LiveSourceGame") {
        moveTo(7f, 8f); lineTo(17f, 8f)
        curveTo(19.5f, 8f, 20.5f, 10f, 20.5f, 12.5f)
        curveTo(20.5f, 16f, 19f, 18.5f, 17f, 17.5f)
        lineTo(15f, 15.5f); lineTo(9f, 15.5f); lineTo(7f, 17.5f)
        curveTo(5f, 18.5f, 3.5f, 16f, 3.5f, 12.5f)
        curveTo(3.5f, 10f, 4.5f, 8f, 7f, 8f); close()
        moveTo(8f, 10.5f); lineTo(8f, 13.5f)
        moveTo(6.5f, 12f); lineTo(9.5f, 12f)
        moveTo(15.5f, 11f); lineTo(15.6f, 11f)
        moveTo(17.5f, 13f); lineTo(17.6f, 13f)
    }
}

private val weatherGlyph: ImageVector by lazy {
    glyph("LiveSourceWeather") {
        moveTo(7f, 18f); lineTo(17f, 18f)
        curveTo(19.2f, 18f, 20.5f, 16.6f, 20.5f, 14.8f)
        curveTo(20.5f, 12.8f, 19f, 11.4f, 17.2f, 11.4f)
        curveTo(16.7f, 8.3f, 14.2f, 6f, 11.2f, 6f)
        curveTo(8f, 6f, 5.6f, 8.6f, 5.8f, 11.8f)
        curveTo(3.9f, 12.2f, 3f, 13.7f, 3.2f, 15.4f)
        curveTo(3.4f, 16.8f, 4.9f, 18f, 7f, 18f); close()
    }
}

private val calendarGlyph: ImageVector by lazy {
    glyph("LiveSourceCalendar") {
        moveTo(4f, 6f); lineTo(20f, 6f); lineTo(20f, 20f); lineTo(4f, 20f); close()
        moveTo(4f, 10f); lineTo(20f, 10f)
        moveTo(8f, 3f); lineTo(8f, 7f)
        moveTo(16f, 3f); lineTo(16f, 7f)
        moveTo(8f, 14f); lineTo(10f, 14f)
        moveTo(14f, 14f); lineTo(16f, 14f)
        moveTo(8f, 17f); lineTo(10f, 17f)
    }
}

private val alertGlyph: ImageVector by lazy {
    glyph("LiveSourceAlert") {
        moveTo(12f, 3.5f); lineTo(21.5f, 20f); lineTo(2.5f, 20f); close()
        moveTo(12f, 9f); lineTo(12f, 14f)
        moveTo(12f, 17f); lineTo(12.01f, 17f)
    }
}

private val healthGlyph: ImageVector by lazy {
    glyph("LiveSourceHealth") {
        moveTo(9f, 3.5f); lineTo(15f, 3.5f); lineTo(15f, 9f); lineTo(20.5f, 9f)
        lineTo(20.5f, 15f); lineTo(15f, 15f); lineTo(15f, 20.5f); lineTo(9f, 20.5f)
        lineTo(9f, 15f); lineTo(3.5f, 15f); lineTo(3.5f, 9f); lineTo(9f, 9f); close()
    }
}

private val messageGlyph: ImageVector by lazy {
    glyph("LiveSourceMessage") {
        moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 16f); lineTo(11f, 16f)
        lineTo(6.5f, 20f); lineTo(6.5f, 16f); lineTo(4f, 16f); close()
        moveTo(8f, 9f); lineTo(16f, 9f)
        moveTo(8f, 12.5f); lineTo(13.5f, 12.5f)
    }
}

private val wifiGlyph: ImageVector by lazy {
    glyph("LiveSourceWifi") {
        moveTo(3f, 9f)
        curveTo(7.5f, 4.5f, 16.5f, 4.5f, 21f, 9f)
        moveTo(6.2f, 12.1f)
        curveTo(9.5f, 8.9f, 14.5f, 8.9f, 17.8f, 12.1f)
        moveTo(9.4f, 15.2f)
        curveTo(10.9f, 13.7f, 13.1f, 13.7f, 14.6f, 15.2f)
        moveTo(12f, 18.8f); lineTo(12.01f, 18.8f)
    }
}

private val toolsGlyph: ImageVector by lazy {
    glyph("LiveSourceTools") {
        moveTo(4f, 7f); lineTo(20f, 7f)
        moveTo(4f, 12f); lineTo(20f, 12f)
        moveTo(4f, 17f); lineTo(20f, 17f)
        moveTo(9f, 5f); lineTo(9f, 9f)
        moveTo(15f, 10f); lineTo(15f, 14f)
        moveTo(7f, 15f); lineTo(7f, 19f)
    }
}

private val widgetGlyph: ImageVector by lazy {
    glyph("LiveSourceWidget") {
        moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 10f); lineTo(4f, 10f); close()
        moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f); close()
        moveTo(4f, 14f); lineTo(10f, 14f); lineTo(10f, 20f); lineTo(4f, 20f); close()
        moveTo(14f, 14f); lineTo(20f, 14f); lineTo(20f, 20f); lineTo(14f, 20f); close()
    }
}

private val imageGlyph: ImageVector by lazy {
    glyph("LiveSourceImage") {
        moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close()
        moveTo(4f, 16f); lineTo(9f, 11f); lineTo(13f, 15f); lineTo(16f, 12f); lineTo(20f, 16f)
        moveTo(8f, 8.5f); lineTo(8.01f, 8.5f)
    }
}

private val bellGlyph: ImageVector by lazy {
    glyph("LiveSourceBell") {
        moveTo(6f, 17f)
        curveTo(7.2f, 15.5f, 7.5f, 13f, 7.5f, 11f)
        curveTo(7.5f, 8.3f, 9.5f, 5f, 12f, 5f)
        curveTo(14.5f, 5f, 16.5f, 8.3f, 16.5f, 11f)
        curveTo(16.5f, 13f, 16.8f, 15.5f, 18f, 17f); close()
        moveTo(10f, 20f)
        curveTo(10.6f, 20.8f, 11.3f, 21f, 12f, 21f)
        curveTo(12.7f, 21f, 13.4f, 20.8f, 14f, 20f)
        moveTo(12f, 3f); lineTo(12f, 5f)
    }
}

private val otherGlyph: ImageVector by lazy {
    glyph("LiveSourceOther") {
        moveTo(3.5f, 12f); lineTo(11f, 4.5f); lineTo(20f, 4.5f)
        lineTo(20f, 13.5f); lineTo(12.5f, 21f); close()
        moveTo(15.5f, 8f); lineTo(15.6f, 8f)
    }
}

private val unknownGlyph: ImageVector by lazy {
    glyph("LiveSourceUnknown") {
        moveTo(12f, 3f)
        curveTo(17f, 3f, 21f, 7f, 21f, 12f)
        curveTo(21f, 17f, 17f, 21f, 12f, 21f)
        curveTo(7f, 21f, 3f, 17f, 3f, 12f)
        curveTo(3f, 7f, 7f, 3f, 12f, 3f); close()
        moveTo(9.3f, 9.2f)
        curveTo(9.3f, 7.5f, 10.7f, 6.5f, 12.3f, 6.8f)
        curveTo(13.8f, 7f, 14.7f, 8.2f, 14.4f, 9.5f)
        curveTo(14.1f, 10.7f, 12.9f, 11.3f, 12f, 12f)
        lineTo(12f, 13.5f)
        moveTo(12f, 16.8f); lineTo(12.01f, 16.8f)
    }
}

private val pendingGlyph: ImageVector by lazy {
    glyph("LiveSourcePending") {
        moveTo(12f, 3f)
        curveTo(17f, 3f, 21f, 7f, 21f, 12f)
        curveTo(21f, 17f, 17f, 21f, 12f, 21f)
        curveTo(7f, 21f, 3f, 17f, 3f, 12f)
        curveTo(3f, 7f, 7f, 3f, 12f, 3f); close()
        moveTo(12f, 7f); lineTo(12f, 12.3f); lineTo(15.7f, 14.5f)
    }
}

internal fun liveSourceIcon(kind: LiveSourceIconKind): ImageVector = when (kind) {
    LiveSourceIconKind.PACKAGE -> packageGlyph
    LiveSourceIconKind.CAR -> carGlyph
    LiveSourceIconKind.TRANSIT -> transitGlyph
    LiveSourceIconKind.TRAFFIC -> trafficGlyph
    LiveSourceIconKind.BOLT -> boltGlyph
    LiveSourceIconKind.CARD -> cardGlyph
    LiveSourceIconKind.MEDIA -> mediaGlyph
    LiveSourceIconKind.GAME -> gameGlyph
    LiveSourceIconKind.WEATHER -> weatherGlyph
    LiveSourceIconKind.CALENDAR -> calendarGlyph
    LiveSourceIconKind.ALERT -> alertGlyph
    LiveSourceIconKind.HEALTH -> healthGlyph
    LiveSourceIconKind.MESSAGE -> messageGlyph
    LiveSourceIconKind.WIFI -> wifiGlyph
    LiveSourceIconKind.TOOLS -> toolsGlyph
    LiveSourceIconKind.WIDGET -> widgetGlyph
    LiveSourceIconKind.IMAGE -> imageGlyph
    LiveSourceIconKind.BELL -> bellGlyph
    LiveSourceIconKind.OTHER -> otherGlyph
    LiveSourceIconKind.UNKNOWN -> unknownGlyph
    LiveSourceIconKind.PENDING -> pendingGlyph
}
