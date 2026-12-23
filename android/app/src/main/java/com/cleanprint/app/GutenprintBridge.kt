package com.cleanprint.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import java.io.File

/**
 * JNI wrapper around open-source Gutenprint (src/main/print-canon.c)
 * to generate Canon PIXMA G2000 (0x04A9:0x1795) IVEC + raster USB streams.
 */
object GutenprintBridge {
    private var loaded = false
    private var initialized = false

    fun ensureReady(context: Context): Boolean {
        if (!loaded) {
            runCatching { System.loadLibrary("gutenprint_bridge") }
                .onSuccess { loaded = true }
                .onFailure { return false }
        }
        if (!initialized) {
            val xmlDir = extractXmlAssets(context)
            nativeInit(xmlDir.absolutePath)
            initialized = true
        }
        return true
    }

    @Synchronized
    fun renderBitmapToFile(
        context: Context,
        bitmap: Bitmap,
        driver: String = "bjc-PIXMA-G2000",
        grayscale: Boolean = false,
        pageSize: String = "A4",
        mediaType: String = "Plain"
    ): Result<File> = runCatching {
        if (!ensureReady(context)) error("Gutenprint native library not available")
        // Cap raster input around 1200px wide for fast mobile memory & print speed
        val maxW = 1200
        val scaled = if (bitmap.width > maxW) {
            val h = ((bitmap.height.toFloat() / bitmap.width.toFloat()) * maxW).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, maxW, h, true)
        } else {
            bitmap
        }
        val w = scaled.width
        val h = scaled.height
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled != bitmap) scaled.recycle()

        val rgb = ByteArray(w * h * 3)
        var j = 0
        for (c in pixels) {
            val a = Color.alpha(c)
            if (a < 255) {
                // Blend onto white paper background
                val inv = 255 - a
                rgb[j++] = (((Color.red(c) * a) + 255 * inv) / 255).toByte()
                rgb[j++] = (((Color.green(c) * a) + 255 * inv) / 255).toByte()
                rgb[j++] = (((Color.blue(c) * a) + 255 * inv) / 255).toByte()
            } else {
                rgb[j++] = Color.red(c).toByte()
                rgb[j++] = Color.green(c).toByte()
                rgb[j++] = Color.blue(c).toByte()
            }
        }

        val outFile = File.createTempFile("canon_job_", ".prn", context.cacheDir)
        val res = nativeRenderToFile(driver, rgb, w, h, grayscale, pageSize, mediaType, outFile.absolutePath)
        if (!res.startsWith("OK")) error(res)
        if (!outFile.exists() || outFile.length() == 0L) error("Gutenprint produced empty output")
        outFile
    }

    private fun extractXmlAssets(context: Context): File {
        val targetRoot = File(context.filesDir, "gutenprint/xml")
        if (File(targetRoot, "printers/canon.xml").exists()) return targetRoot
        copyAssetTree(context, "gutenprint/xml", targetRoot)
        return targetRoot
    }

    private fun copyAssetTree(context: Context, assetPath: String, destDir: File) {
        val list = context.assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            destDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                destDir.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            destDir.mkdirs()
            for (child in list) {
                copyAssetTree(context, "$assetPath/$child", File(destDir, child))
            }
        }
    }

    @JvmStatic
    private external fun nativeInit(xmlDir: String): Int

    @JvmStatic
    private external fun nativeRenderToFile(
        driver: String,
        rgb24: ByteArray,
        imgW: Int,
        imgH: Int,
        grayscale: Boolean,
        pageSize: String,
        mediaType: String,
        outPath: String
    ): String
}
