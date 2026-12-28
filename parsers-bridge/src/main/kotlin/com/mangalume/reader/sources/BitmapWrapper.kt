package com.mangalume.reader.sources

import android.graphics.Canvas
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.bitmap.Rect
import android.graphics.Bitmap as AndroidBitmap
import android.graphics.Rect as AndroidRect

/**
 * Adapter between the parser library's [Bitmap] abstraction and Android's [AndroidBitmap].
 * Only ever wraps mutable ARGB_8888 bitmaps created by the bridge.
 */
internal class AndroidBitmapWrapper(
    val bitmap: AndroidBitmap,
) : Bitmap {

    private val canvas: Canvas by lazy(LazyThreadSafetyMode.NONE) { Canvas(bitmap) }

    override val width: Int
        get() = bitmap.width

    override val height: Int
        get() = bitmap.height

    override fun drawBitmap(sourceBitmap: Bitmap, src: Rect, dst: Rect) {
        val source = (sourceBitmap as? AndroidBitmapWrapper)?.bitmap
            ?: throw IllegalArgumentException("Unsupported source bitmap: ${sourceBitmap.javaClass.name}")
        canvas.drawBitmap(
            source,
            AndroidRect(src.left, src.top, src.right, src.bottom),
            AndroidRect(dst.left, dst.top, dst.right, dst.bottom),
            null,
        )
    }

    fun recycle() {
        bitmap.recycle()
    }
}
