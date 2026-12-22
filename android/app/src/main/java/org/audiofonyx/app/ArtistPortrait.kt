package org.audiofonyx.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream

/** A local, stable fallback shared by the artist grid, credits and car browser. */
internal fun artistMonogram(name: String): ByteArray {
    val words = name.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    val initials = listOfNotNull(words.firstOrNull(), words.lastOrNull()?.takeIf { words.size > 1 })
        .joinToString("") { it.substring(0, it.offsetByCodePoints(0, 1)) }.uppercase().ifEmpty { "♫" }
    val hue = 155f + (name.lowercase().hashCode() and 127)
    val image = createBitmap(320, 320)
    try {
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(28f, 0f, 270f, 320f,
            Color.HSVToColor(floatArrayOf(hue, .65f, .49f)),
            Color.HSVToColor(floatArrayOf(hue + 36f, .69f, .20f)), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 320f, 320f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = Color.argb(35, 255, 255, 255)
        for (i in 0..3) canvas.drawCircle(38f, 316f, 95f + i * 19f, paint)
        paint.style = Paint.Style.FILL
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        paint.color = Color.WHITE
        paint.textSize = 116f
        paint.textSize *= minOf(1f, 230f / paint.measureText(initials).coerceAtLeast(1f))
        canvas.drawText(initials, 160f, 160f - (paint.ascent() + paint.descent()) / 2f, paint)
        return ByteArrayOutputStream().use { out ->
            image.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    } finally {
        image.recycle()
    }
}
