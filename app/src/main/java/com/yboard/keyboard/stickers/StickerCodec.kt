package com.yboard.keyboard.stickers

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.min

/** Makes pictures fit what chats expect of a sticker: a WebP of [SIZE] by [SIZE] and at most [MAX_BYTES]. */
object StickerCodec {
    const val SIZE = 512
    const val MAX_BYTES = 100 * 1024

    /** A picture an image model drew, with some room around it. */
    fun encode(bytes: ByteArray): ByteArray {
        val bounds = boundsOf(bytes)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 16_777_216) {
            "The image model returned an unsupported image size. Try again."
        }
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("Couldn't read the generated image.")
        try {
            var transparent = false
            val row = IntArray(source.width)
            for (y in 0 until source.height) {
                source.getPixels(row, 0, source.width, 0, y, source.width, 1)
                if (row.any { Color.alpha(it) < 16 }) { transparent = true; break }
            }
            require(transparent) { "The image model returned an opaque background. Try again or choose another GPT Image model." }
            return draw(source, 480f) ?: error("This artwork is too detailed for a sticker. Try again.")
        } finally { source.recycle() }
    }

    /** A sticker of a pack. It stays as it is if a chat can take it. Null when it isn't a picture. */
    fun fit(bytes: ByteArray): ByteArray? {
        val bounds = boundsOf(bytes)
        if (bounds.outMimeType == StickerShare.MIME && bounds.outWidth == SIZE && bounds.outHeight == SIZE && bytes.size <= MAX_BYTES) return bytes
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sample(bounds, SIZE) }
        val source = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        try { return draw(source, SIZE.toFloat()) } finally { source.recycle() }
    }

    /** A picture to show at [size] pixels, no larger than needed. Null when it can't be read. */
    fun preview(bytes: ByteArray, size: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inSampleSize = sample(boundsOf(bytes), size) }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** The whole picture. From Android 9 on, a moving one moves. Null when it can't be read. */
    fun open(resources: Resources, bytes: ByteArray): Drawable? = try {
        if (Build.VERSION.SDK_INT < 28) BitmapDrawable(resources, BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        else ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))).also { (it as? AnimatedImageDrawable)?.start() }
    } catch (_: Exception) {
        null
    }

    private fun boundsOf(bytes: ByteArray) = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
    }

    private fun sample(bounds: BitmapFactory.Options, size: Int): Int {
        var sample = 1
        while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        return sample
    }

    private fun draw(source: Bitmap, room: Float): ByteArray? {
        val sticker = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        try {
            val scale = min(room / source.width, room / source.height)
            val width = source.width * scale
            val height = source.height * scale
            Canvas(sticker).drawBitmap(source, null, RectF((SIZE - width) / 2, (SIZE - height) / 2,
                (SIZE + width) / 2, (SIZE + height) / 2), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            for (quality in listOf(90, 80, 70, 60, 50, 40, 30, 20, 10)) {
                val output = ByteArrayOutputStream()
                @Suppress("DEPRECATION")
                val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                check(sticker.compress(format, quality, output)) { "Couldn't encode the sticker." }
                if (output.size() <= MAX_BYTES) return output.toByteArray()
            }
            return null
        } finally { sticker.recycle() }
    }
}
