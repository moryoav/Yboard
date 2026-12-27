package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.Sticker
import com.yboard.keyboard.stickers.StickerCodec
import com.yboard.keyboard.stickers.StickerStore
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A sticker to tap. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class StickerCell(context: Context) : ImageView(context) {
    var sticker: Sticker? = null
    /** Shows where the picture will be, for pictures that take a while to come from the internet. */
    var showsWaiting = false
    private val waiting = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        scaleType = ScaleType.FIT_CENTER
        dip(5f).let { setPadding(it, it, it, it) }
        isHapticFeedbackEnabled = false  // the keyboard's own vibration is used
    }

    fun style(s: YboardSettings) {
        background = lit(Color.TRANSPARENT, s.theme.textColor, dip(12f).toFloat())
        waiting.color = ThemeRender.withAlpha(s.theme.textColor, 0.07f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showsWaiting || drawable != null) return
        val gap = dip(8f).toFloat()
        canvas.drawRoundRect(gap, gap, width - gap, height - gap, gap, gap, waiting)
    }
}

/**
 * Reads the pictures of stickers in the background. The ones asked for last come first: they are what you see while
 * you scroll. What has scrolled away by then is skipped.
 */
internal class StickerPictures(private val context: Context, private val size: Int, private val workers: Executor = phone) {
    private val main = Handler(Looper.getMainLooper())
    private val kept = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, picture: Bitmap) = picture.byteCount
    }

    fun show(view: ImageView, sticker: Sticker) = show(view, sticker.path) { StickerStore.read(context, sticker) }

    /** [name] tells the pictures apart. */
    fun show(view: ImageView, name: String, read: () -> ByteArray?) {
        if (view.tag == name) return
        view.tag = name
        val ready = kept[name]
        if (ready != null) { view.setImageBitmap(ready); return }
        view.setImageDrawable(null)
        inBackground({ view.tag == name }, { read()?.let { StickerCodec.preview(it, size) } }) { picture ->
            if (picture != null) kept.put(name, picture)
            if (view.tag != name) return@inBackground
            if (picture != null) { view.setImageBitmap(picture); return@inBackground }
            view.tag = null  // the next look tries again
            if (view is StickerCell) { view.showsWaiting = false; view.invalidate() }
        }
    }

    fun clear(view: ImageView) {
        view.tag = null
        view.setImageDrawable(null)
    }

    fun forget() = kept.evictAll()

    /** Loads something unless it isn't [needed] any more when its turn comes. [done] gets null when that failed. */
    fun <T : Any> inBackground(needed: () -> Boolean, load: () -> T?, done: (T?) -> Unit) {
        if (rightAway) { done(load()); return }
        workers.execute {
            if (!needed()) return@execute
            val result = try { load() } catch (_: Exception) { null }
            main.post { done(result) }
        }
    }

    companion object {
        /** For pictures of the screens, which can't wait for the background. */
        var rightAway = false
        private val phone: Executor = newestFirst()
        /** For pictures from the internet, so that slow ones don't hold up the ones on the phone. */
        val internet: Executor = newestFirst()

        private fun newestFirst() = ThreadPoolExecutor(6, 6, 20, TimeUnit.SECONDS, object : LinkedBlockingDeque<Runnable>() {
            override fun offer(task: Runnable) = offerFirst(task)
        }).apply { allowCoreThreadTimeOut(true) }
    }
}
