package com.cleanprint.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Standard ESC/POS encoder & Bluetooth Classic SPP sender for 58mm/80mm thermal printers.
 */
object EscPosPrinter {
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

    fun hasHardware(context: Context): Boolean = getAdapter(context) != null

    fun isEnabled(context: Context): Boolean = getAdapter(context)?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun listPairedPrinters(context: Context): List<PrinterTarget> {
        val adapter = getAdapter(context) ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return runCatching {
            adapter.bondedDevices.map { dev ->
                PrinterTarget(
                    id = "BT:${dev.address}",
                    name = dev.name ?: "Bluetooth Device",
                    transport = PrinterTransport.BLUETOOTH_SPP,
                    btAddress = dev.address
                )
            }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    fun sendBluetooth(context: Context, address: String, payload: ByteArray, copies: Int = 1): Result<String> =
        runCatching {
            val adapter = getAdapter(context) ?: error("Bluetooth unavailable")
            if (!adapter.isEnabled) error("Bluetooth is off")
            adapter.cancelDiscovery()
            val device = adapter.getRemoteDevice(address)
            device.createRfcommSocketToServiceRecord(SPP_UUID).use { socket ->
                socket.connect()
                socket.outputStream.use { out ->
                    repeat(copies.coerceAtLeast(1)) {
                        out.write(payload)
                        out.flush()
                    }
                }
            }
            "Printed to Bluetooth $address"
        }

    fun encodeText(text: String): ByteArray {
        val baos = ByteArrayOutputStream()
        baos.write(byteArrayOf(0x1B, 0x40)) // ESC @ initialize
        baos.write(text.toByteArray(StandardCharsets.UTF_8))
        baos.write(byteArrayOf(0x0A, 0x0A, 0x0A, 0x0A))
        baos.write(byteArrayOf(0x1D, 0x56, 0x42, 0x00)) // GS V B 0 partial cut
        return baos.toByteArray()
    }

    /**
     * Converts a Bitmap into ESC/POS GS v 0 monochrome raster bytes.
     * Uses Atkinson-like threshold dithering for crisp photos & PDF pages on thermal paper.
     */
    fun encodeBitmapRaster(src: Bitmap, targetWidthPx: Int = 384): ByteArray {
        val width = ((targetWidthPx.coerceIn(128, 576)) / 8) * 8
        val scaledH = ((src.height.toFloat() / src.width.toFloat()) * width).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, width, scaledH, true)

        val luma = IntArray(width * scaledH)
        val pixels = IntArray(width * scaledH)
        scaled.getPixels(pixels, 0, width, 0, 0, width, scaledH)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val a = Color.alpha(c)
            luma[i] = if (a < 128) 255 else (0.299 * r + 0.587 * g + 0.114 * b).toInt()
        }
        if (scaled != src) scaled.recycle()

        // Floyd-Steinberg error diffusion for clean grayscale thermal output
        for (y in 0 until scaledH) {
            for (x in 0 until width) {
                val idx = y * width + x
                val old = luma[idx]
                val bw = if (old < 128) 0 else 255
                luma[idx] = bw
                val err = old - bw
                if (x + 1 < width) luma[idx + 1] += err * 7 / 16
                if (y + 1 < scaledH) {
                    if (x > 0) luma[idx + width - 1] += err * 3 / 16
                    luma[idx + width] += err * 5 / 16
                    if (x + 1 < width) luma[idx + width + 1] += err / 16
                }
            }
        }

        val widthBytes = width / 8
        val baos = ByteArrayOutputStream()
        baos.write(byteArrayOf(0x1B, 0x40)) // ESC @ init
        // Send in 128-row bands so small thermal printer buffers never overflow.
        var y = 0
        while (y < scaledH) {
            val bandH = minOf(128, scaledH - y)
            baos.write(byteArrayOf(0x1D, 0x76, 0x30, 0x00))
            baos.write(widthBytes and 0xFF)
            baos.write((widthBytes shr 8) and 0xFF)
            baos.write(bandH and 0xFF)
            baos.write((bandH shr 8) and 0xFF)
            for (row in 0 until bandH) {
                val py = y + row
                for (bx in 0 until widthBytes) {
                    var b = 0
                    for (bit in 0 until 8) {
                        val px = bx * 8 + bit
                        if (luma[py * width + px] < 128) {
                            b = b or (1 shl (7 - bit))
                        }
                    }
                    baos.write(b)
                }
            }
            y += bandH
        }
        baos.write(byteArrayOf(0x0A, 0x0A, 0x0A, 0x0A))
        baos.write(byteArrayOf(0x1D, 0x56, 0x42, 0x00))
        return baos.toByteArray()
    }

    private fun getAdapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
}
