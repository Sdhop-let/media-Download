package com.ep.donwnloader

import android.util.Log
import java.io.File
import java.io.InputStream

/** Access/lease helpers for shared external media. */
object ContentAccess {
    private const val TAG = "ContentAccess"
    private const val RO_DIR = "ro_share"
    private const val THUMB_DIR = ".thumbs_ext"
    private const val MAX_MATERIALIZED_BYTES = 300L * 1024L * 1024L

    fun isForeign(path: String): Boolean {
        val base = Store.appContext.getExternalFilesDir(null)?.absolutePath ?: return false
        val canonical = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
        val owned = runCatching { File(base).canonicalPath }.getOrNull() ?: return false
        return !canonical.startsWith(owned + File.separator)
    }

    private fun readStream(path: String): InputStream? {
        val file = File(path)
        if (file.isFile) return runCatching { file.inputStream() }.getOrNull()
        if (isForeign(path) && RootIO.available()) return RootIO.catStream(path)
        return null
    }

    fun existsRemote(path: String): Boolean {
        if (File(path).isFile) return true
        return if (isForeign(path) && RootIO.available()) RootIO.statOne(path) != null else false
    }

    /** Target cache path includes source size and mtime; changed content won't reuse stale data. */
    private fun roShareFile(path: String, size: Long, mtimeMs: Long): File? {
        val dir = runCatching { File(Store.appContext.cacheDir, RO_DIR) }.getOrNull() ?: return null
        val ext = path.substringAfterLast('.', "")
        val name = RootIO.key12("$path|$size|$mtimeMs") + if (ext.isNotBlank() && ext.length <= 5) ".$ext" else ""
        return File(dir, name)
    }

    /** External-image thumbnail cache; two-pass decode bounds peak bitmap memory. */
    fun thumbOutFile(srcPath: String): File? {
        val ext = runCatching { Store.appContext.getExternalFilesDir(null) }.getOrNull() ?: return null
        return File(File(ext, THUMB_DIR), "${RootIO.key12(srcPath)}.jpg")
    }

    /**
     * External image thumbnail: read dimensions first, subsample decode near the 520px target,
     * then write a persistent private thumbnail. Never decode full-resolution shared images.
     */
    fun imageThumb(srcPath: String): File? {
        val out = thumbOutFile(srcPath) ?: return null
        if (out.isFile && out.length() > 0L) return out
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            readStream(srcPath)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        } catch (t: Throwable) {
            Log.w(TAG, "imageThumb bounds: ${t.javaClass.simpleName}: ${t.message}")
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1040) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply {
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            inSampleSize = sample
        }
        var bitmap: android.graphics.Bitmap? = null
        var scaled: android.graphics.Bitmap? = null
        try {
            bitmap = readStream(srcPath)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            val width = 520
            val height = (bitmap.height * (width.toDouble() / bitmap.width)).toInt().coerceAtLeast(1)
            scaled = if (bitmap.width == width) bitmap else
                android.graphics.Bitmap.createScaledBitmap(bitmap, width, height, true)
            out.parentFile?.mkdirs()
            out.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it) }
            return out.takeIf { it.isFile && it.length() > 0L }
        } catch (t: Throwable) {
            Log.w(TAG, "imageThumb: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { out.delete() }
            return null
        } finally {
            if (scaled != null && scaled !== bitmap) runCatching { scaled.recycle() }
            runCatching { bitmap?.recycle() }
        }
    }

    /** Materialize only when a consumer requires seekable/random-access file access. */
    fun local(path: String): File? {
        val source = File(path)
        if (source.isFile) return source
        if (!isForeign(path) || !RootIO.available()) return null
        val stat = RootIO.statOne(path) ?: return null
        if (stat.size <= 0L) return null
        val dst = roShareFile(path, stat.size, stat.mtimeMs) ?: return null
        if (dst.isFile && dst.length() == stat.size) {
            dst.setLastModified(System.currentTimeMillis())
            return dst
        }
        if (dst.exists()) dst.delete()
        if (!RootIO.materialize(path, dst)) return null
        if (dst.length() != stat.size) {
            dst.delete()
            return null
        }
        sweep()
        return dst
    }

    /** Startup maintenance: remove expired/oversized materialized cache entries. */
    fun sweep() {
        try {
            val dir = File(Store.appContext.cacheDir, RO_DIR)
            if (!dir.isDirectory) return
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            val now = System.currentTimeMillis()
            var bytes = files.sumOf { it.length() }
            files.sortedBy { it.lastModified() }.forEach { f ->
                val expired = now - f.lastModified() > 7L * 24 * 60 * 60 * 1000
                if (expired || bytes > MAX_MATERIALIZED_BYTES) {
                    val size = f.length()
                    if (f.delete()) bytes -= size
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "sweep: ${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
