package cn.youpu.campus

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp

@Composable
fun Coast(modifier: Modifier = Modifier.fillMaxWidth().aspectRatio(2.5f)) {
    Canvas(modifier.clip(RoundedCornerShape(24.dp))) {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFFDFEFE8))
        drawCircle(Color(0xFFFFBA7A), h * .16f, Offset(w * .72f, h * .32f))
        drawPath(Path().apply {
            moveTo(0f, .32f*h)
            cubicTo(.23f*w, .07f*h, .35f*w, .79f*h, w, .36f*h)
            lineTo(w, h); lineTo(0f, h); close()
        }, Color(0xFF92C3B2))
        drawRect(Color(0xFF57A09B), Offset(0f, h * .59f))
        for (i in 0..6) {
            val x = w * (.72f + .016f * (i % 3 - 1))
            val y = h * (.62f + i * .049f)
            val length = w * (.055f - i * .006f)
            drawLine(Color(0xFFFFE2B9), Offset(x-length, y), Offset(x+length, y), h * .009f)
        }
        drawPath(Path().apply {
            moveTo(0f, .44f*h)
            cubicTo(.28f*w, .46f*h, .25f*w, .85f*h, .59f*w, h)
            lineTo(0f, h); close()
        }, Color(0xFF236454))
        drawPath(Path().apply {
            moveTo(.46f*w, .65f*h); lineTo(.52f*w, .4f*h); lineTo(.52f*w, .65f*h); close()
            moveTo(.53f*w, .65f*h); lineTo(.53f*w, .49f*h); lineTo(.57f*w, .65f*h); close()
            moveTo(.455f*w, .67f*h); lineTo(.575f*w, .67f*h); lineTo(.55f*w, .713f*h)
            lineTo(.47f*w, .713f*h); close()
        }, Color(0xFFFFFBF0))
    }
}
