package org.groovedl.android

import android.graphics.*
import android.graphics.drawable.Drawable
import androidx.core.graphics.PathParser

/** Small, consistent native vectors; no dependency on emoji or device icon fonts. */
class PlayerIcon(private val name: String, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        style = if (name in setOf("play", "pause", "next", "previous", "heartFilled", "music")) Paint.Style.FILL else Paint.Style.STROKE
    }
    private val path = PathParser.createPathFromPathData(when (name) {
        "play" -> "M7,4 L20,12 L7,20 Z"
        "pause" -> "M6,4 H10 V20 H6 Z M14,4 H18 V20 H14 Z"
        "next" -> "M4,5 L15,12 L4,19 Z M17,5 H20 V19 H17 Z"
        "previous" -> "M20,5 L9,12 L20,19 Z M4,5 H7 V19 H4 Z"
        "lyrics" -> "M4,5 H20 M4,10 H16 M4,15 H19 M4,20 H12"
        "search" -> "M10.5,3 A7.5,7.5 0,1 1,10.4 3 M16,16 L22,22"
        "library" -> "M4,4 V20 M9,4 V20 M15,4 L20,20 M3,7 H10 M3,17 H10"
        "queue" -> "M4,5 H20 M4,11 H20 M4,17 H13 M18,15 V21 M15,18 H21"
        "heart", "heartFilled" -> "M12,21 L3,12 C-2,5 6,-1 12,6 C18,-1 26,5 21,12 Z"
        "more" -> "M5,11.9 L5,12.1 M12,11.9 L12,12.1 M19,11.9 L19,12.1"
        "back" -> "M15,5 L8,12 L15,19"
        "down" -> "M5,9 L12,16 L19,9"
        "chevron" -> "M9,5 L16,12 L9,19"
        "plus" -> "M12,4 V20 M4,12 H20"
        "shuffle" -> "M3,6 H6 C11,6 13,18 18,18 H21 M18,15 L21,18 L18,21 M3,18 H6 C8,18 9,15 10,13 M14,8 C15,6 16,6 18,6 H21 M18,3 L21,6 L18,9"
        "autoplay" -> "M12,12 C4,-1 -3,9 3,15 C9,21 15,3 21,9 C27,15 18,25 12,12 Z"
        "repeat", "repeatOne" -> "M5,7 H18 C22,7 22,17 18,17 H6 M7,4 L4,7 L7,10 M17,14 L20,17 L17,20 M5,17 C1,17 1,9 4,8"
        "settings" -> "M4,6 H20 M4,12 H20 M4,18 H20 M8,3 V9 M16,9 V15 M10,15 V21"
        "clock" -> "M12,2 A10,10 0,1 1,11.9 2 M12,6 V12 L16,14"
        "artist" -> "M12,3 A4,4 0,1 1,11.9 3 M4,21 V19 C4,12 20,12 20,19 V21 Z"
        "album" -> "M4,3 H20 V21 H4 Z M12,8 A4,4 0,1 1,11.9 8 M12,12 L12,12.1"
        "music" -> "M9,3 V16 C4,14 1,17 3,20 C5,23 11,21 11,18 V7 L20,5 V14 C15,12 12,16 15,19 C18,22 22,19 22,16 V1 Z"
        else -> "M12,3 V21 M3,12 H21"
    })!!
    override fun draw(canvas: Canvas) {
        canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.scale(bounds.width()/24f, bounds.height()/24f)
        canvas.drawPath(path, paint)
        if (name == "repeatOne") { paint.style = Paint.Style.FILL; paint.textSize = 8f; paint.typeface = Typeface.DEFAULT_BOLD; canvas.drawText("1",10f,14f,paint); paint.style=Paint.Style.STROKE }
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha=alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter=colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = 24
    override fun getIntrinsicHeight() = 24
}
