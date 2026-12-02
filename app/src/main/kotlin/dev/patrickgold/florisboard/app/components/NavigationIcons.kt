package dev.patrickgold.florisboard.app.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// A shared 24-unit grid, rounded 1.8-unit strokes and matching optical margins.
private val book = ImageVector.Builder("ExpressionBook",24.dp,24.dp,24f,24f).apply {
    path(stroke = SolidColor(Color.Black),strokeLineWidth = 1.8f,strokeLineCap = StrokeCap.Round,strokeLineJoin = StrokeJoin.Round) {
        moveTo(12f,5.5f); curveTo(9f,3.8f,5.3f,3.5f,3f,4.8f)
        verticalLineTo(19f); curveTo(5.7f,17.7f,9.1f,18f,12f,19.5f)
        curveTo(14.9f,18f,18.3f,17.7f,21f,19f); verticalLineTo(4.8f)
        curveTo(18.7f,3.5f,15f,3.8f,12f,5.5f); verticalLineTo(19.5f)
        moveTo(6.2f,8.5f); lineTo(9f,9.1f)
        moveTo(6.2f,12f); lineTo(9f,12.6f)
        moveTo(15.3f,4.2f); verticalLineTo(10f); lineTo(17.1f,8.7f); lineTo(19f,10f); verticalLineTo(4.1f)
    }
}.build()
private val blocks = ImageVector.Builder("WordBlocks",24.dp,24.dp,24f,24f).apply {
    path(stroke = SolidColor(Color.Black),strokeLineWidth = 1.8f,strokeLineCap = StrokeCap.Round,strokeLineJoin = StrokeJoin.Round) {
        moveTo(5f,3.5f); horizontalLineTo(10f); quadTo(11.5f,3.5f,11.5f,5f)
        verticalLineTo(10f); quadTo(11.5f,11.5f,10f,11.5f); horizontalLineTo(5f)
        quadTo(3.5f,11.5f,3.5f,10f); verticalLineTo(5f); quadTo(3.5f,3.5f,5f,3.5f); close()
        moveTo(16f,3.5f); horizontalLineTo(19f); quadTo(20.5f,3.5f,20.5f,5f)
        verticalLineTo(8f); quadTo(20.5f,9.5f,19f,9.5f); horizontalLineTo(16f)
        quadTo(14.5f,9.5f,14.5f,8f); verticalLineTo(5f); quadTo(14.5f,3.5f,16f,3.5f); close()
        moveTo(5f,14.5f); horizontalLineTo(19f); quadTo(20.5f,14.5f,20.5f,16f)
        verticalLineTo(19f); quadTo(20.5f,20.5f,19f,20.5f); horizontalLineTo(5f)
        quadTo(3.5f,20.5f,3.5f,19f); verticalLineTo(16f); quadTo(3.5f,14.5f,5f,14.5f); close()
        moveTo(7f,17.5f); horizontalLineTo(11f)
        moveTo(15.5f,17.5f); horizontalLineTo(17f)
    }
}.build()
private val settings = ImageVector.Builder("SettingsControls",24.dp,24.dp,24f,24f).apply {
    path(stroke = SolidColor(Color.Black),strokeLineWidth = 1.8f,strokeLineCap = StrokeCap.Round,strokeLineJoin = StrokeJoin.Round,
        pathFillType = PathFillType.NonZero) {
        moveTo(4f,7f); horizontalLineTo(8f); moveTo(14f,7f); horizontalLineTo(20f)
        moveTo(4f,17f); horizontalLineTo(10f); moveTo(16f,17f); horizontalLineTo(20f)
        moveTo(14f,7f); arcTo(3f,3f,0f,true,true,8f,7f); arcTo(3f,3f,0f,true,true,14f,7f)
        moveTo(16f,17f); arcTo(3f,3f,0f,true,true,10f,17f); arcTo(3f,3f,0f,true,true,16f,17f)
    }
}.build()

internal fun navigationIcon(tab: MainTab) = when(tab) {
    MainTab.HOME -> book
    MainTab.REVIEW -> blocks
    MainTab.SETTINGS -> settings
}
