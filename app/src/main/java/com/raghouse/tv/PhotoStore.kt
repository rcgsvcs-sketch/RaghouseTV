package com.raghouse.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Keeps the family photos on the TV, already sized to fit the screen. */
object PhotoStore {
    private const val W = 1920
    private const val H = 1080
    private val NAME_RE = Regex("[A-Za-z0-9_.-]+\\.jpg")

    private lateinit var dir: File
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "photos").apply { mkdirs() }
    }

    fun list(): List<File> =
        dir.listFiles { f -> f.isFile && NAME_RE.matches(f.name) }?.sortedBy { it.name } ?: emptyList()

    fun file(name: String): File? {
        if (!NAME_RE.matches(name)) return null
        val f = File(dir, name)
        return if (f.isFile) f else null
    }

    fun delete(name: String): Boolean {
        val ok = file(name)?.delete() ?: false
        if (ok) notifyChanged()
        return ok
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun notifyChanged() = main.post { listeners.forEach { it() } }

    /** Turns an uploaded picture into a TV-sized photo and saves it. Returns the new file name. */
    @Synchronized
    fun import(src: File): String {
        val photo = decodeUpright(src) ?: throw IOException("That file isn't a photo the TV can read.")
        val screen = fitToScreen(photo)
        photo.recycle()
        val name = "p_${System.currentTimeMillis()}_${(1000..9999).random()}.jpg"
        val part = File(dir, "$name.part")
        FileOutputStream(part).use { screen.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        screen.recycle()
        if (!part.renameTo(File(dir, name))) throw IOException("Couldn't save the photo.")
        notifyChanged()
        return name
    }

    /** Reads a photo at a sensible size and turns it the right way up. */
    private fun decodeUpright(src: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Refuse "image bombs": files that claim to be enormous to run the TV out of memory
        if (bounds.outWidth > 16_000 || bounds.outHeight > 16_000 ||
            bounds.outWidth.toLong() * bounds.outHeight > 150_000_000L
        ) throw IllegalArgumentException("That photo is too large for the TV.")

        val rotation = try {
            ExifInterface(src.path).rotationDegrees
        } catch (_: Exception) {
            0
        }
        var w = bounds.outWidth
        var h = bounds.outHeight
        if (rotation == 90 || rotation == 270) {
            val t = w; w = h; h = t
        }
        val needW = if (w >= h) W else 1
        var sample = 1
        while (w / (sample * 2) >= needW && h / (sample * 2) >= H) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeFile(src.path, opts) ?: return null
        if (rotation == 0) return bmp
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        val turned = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (turned !== bmp) bmp.recycle()
        return turned
    }

    /**
     * Wide photos fill the screen. Tall photos sit in the middle on a soft,
     * blurred copy of themselves, so nobody's head gets cut off.
     */
    private fun fitToScreen(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val ratio = src.width.toFloat() / src.height
        val full = Rect(0, 0, W, H)
        if (ratio >= 1.25f) {
            c.drawBitmap(src, coverRect(src.width, src.height, W, H), full, paint)
        } else {
            val tinyW = 24
            val tinyH = (tinyW / ratio).toInt().coerceAtLeast(1)
            val tiny = Bitmap.createScaledBitmap(src, tinyW, tinyH, true)
            val small = Bitmap.createScaledBitmap(tiny, tinyW * 4, tinyH * 4, true)
            c.drawBitmap(small, coverRect(small.width, small.height, W, H), full, paint)
            tiny.recycle(); small.recycle()
            c.drawColor(Color.argb(120, 0, 0, 0))
            val w = (H * ratio).toInt()
            val left = (W - w) / 2
            c.drawBitmap(src, null, Rect(left, 0, left + w, H), paint)
        }
        return out
    }

    private fun coverRect(sw: Int, sh: Int, dw: Int, dh: Int): Rect {
        val s = maxOf(dw.toFloat() / sw, dh.toFloat() / sh)
        val cw = (dw / s).toInt().coerceAtMost(sw)
        val ch = (dh / s).toInt().coerceAtMost(sh)
        val l = (sw - cw) / 2
        val t = (sh - ch) / 2
        return Rect(l, t, l + cw, t + ch)
    }
}
