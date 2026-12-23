package com.cleanprint.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build

/**
 * USB OTG printer class (0x07) raw bulk-OUT transfer helper.
 */
object UsbPrinterManager {
    const val ACTION_USB_PERMISSION = "com.cleanprint.app.USB_PERMISSION"

    fun listUsbPrinters(context: Context): List<PrinterTarget> {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        return manager.deviceList.values.filter { isPrinterDevice(it) }.map { dev ->
            val label = listOfNotNull(dev.manufacturerName, dev.productName)
                .joinToString(" ")
                .ifBlank { "USB Printer (${dev.vendorId}:${dev.productId})" }
            PrinterTarget(
                id = "USB:${dev.deviceName}",
                name = label,
                transport = PrinterTransport.USB_OTG,
                usbDeviceName = dev.deviceName,
                usbVendorId = dev.vendorId,
                usbProductId = dev.productId
            )
        }
    }

    fun hasPermission(context: Context, deviceName: String): Boolean {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = manager.deviceList[deviceName] ?: return false
        return manager.hasPermission(dev)
    }

    fun requestPermission(context: Context, deviceName: String) {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val dev = manager.deviceList[deviceName] ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
        manager.requestPermission(dev, pi)
    }

    fun sendRaw(context: Context, deviceName: String, data: ByteArray, copies: Int = 1): Result<String> =
        runCatching {
            val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val dev = manager.deviceList[deviceName] ?: error("USB printer disconnected")
            if (!manager.hasPermission(dev)) error("USB permission not granted")

            val (iface, endpoint) = findBulkOut(dev) ?: error("No bulk-OUT endpoint on USB printer")
            val conn = manager.openDevice(dev) ?: error("Could not open USB printer")
            try {
                if (!conn.claimInterface(iface, true)) error("Failed to claim USB interface")
                repeat(copies.coerceAtLeast(1)) {
                    var offset = 0
                    val chunkSize = 16 * 1024
                    while (offset < data.size) {
                        val count = minOf(chunkSize, data.size - offset)
                        val chunk = data.copyOfRange(offset, offset + count)
                        val written = conn.bulkTransfer(endpoint, chunk, count, 15_000)
                        if (written < 0) error("USB transfer failed at byte $offset")
                        offset += count
                    }
                }
            } finally {
                runCatching { conn.releaseInterface(iface) }
                conn.close()
            }
            "Sent via USB OTG to $deviceName"
        }

    fun sendFile(context: Context, deviceName: String, file: java.io.File, copies: Int = 1): Result<String> =
        runCatching {
            val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
            val dev = manager.deviceList[deviceName] ?: error("USB printer disconnected")
            if (!manager.hasPermission(dev)) error("USB permission not granted")

            val (iface, endpoint) = findBulkOut(dev) ?: error("No bulk-OUT endpoint on USB printer")
            val bulkIn = findBulkIn(iface)
            val conn = manager.openDevice(dev) ?: error("Could not open USB printer")
            var totalWritten = 0L
            try {
                if (!conn.claimInterface(iface, true)) error("Failed to claim USB interface")

                // Drain any pending status bytes and clear any prior halted pipe
                if (bulkIn != null) {
                    val stale = ByteArray(512)
                    while (conn.bulkTransfer(bulkIn, stale, stale.size, 80) > 0) {}
                }
                val portStatus = getPortStatus(conn, iface)
                if (portStatus >= 0) {
                    if ((portStatus and 0x20) != 0) {
                        error("Printer out of paper. Load paper and press Resume on printer.")
                    }
                    if ((portStatus and 0x08) == 0) {
                        softReset(conn, iface)
                        clearHalt(conn, endpoint)
                        val recheck = getPortStatus(conn, iface)
                        if (recheck >= 0 && (recheck and 0x08) == 0) {
                            error("Printer in error state. Load paper / clear jam and press Resume.")
                        }
                    }
                }

                val buf = ByteArray(16 * 1024)
                repeat(copies.coerceAtLeast(1)) {
                    file.inputStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            var offset = 0
                            while (offset < read) {
                                val rem = read - offset
                                val chunk = if (offset == 0 && rem == buf.size) buf else buf.copyOfRange(offset, read)
                                var written = conn.bulkTransfer(endpoint, chunk, rem, 20_000)
                                if (written <= 0 && offset == 0 && totalWritten == 0L) {
                                    // Recover from a previously stalled bulk-OUT pipe and retry once
                                    clearHalt(conn, endpoint)
                                    softReset(conn, iface)
                                    written = conn.bulkTransfer(endpoint, chunk, rem, 20_000)
                                }
                                if (written <= 0) {
                                    clearHalt(conn, endpoint)
                                    softReset(conn, iface)
                                    val st = getPortStatus(conn, iface)
                                    val hint = if (st >= 0 && (st and 0x20) != 0) " (out of paper)" else ""
                                    error("USB transfer failed at $totalWritten B (ret=$written)$hint")
                                }
                                offset += written
                                totalWritten += written
                            }
                        }
                    }
                }
                if (bulkIn != null) {
                    val ack = ByteArray(512)
                    conn.bulkTransfer(bulkIn, ack, ack.size, 500)
                }
            } finally {
                runCatching { conn.releaseInterface(iface) }
                conn.close()
            }
            "Printed via Canon USB OTG ($totalWritten / ${file.length()} B, ep=0x${endpoint.address.toString(16)})"
        }

    private fun isPrinterDevice(dev: UsbDevice): Boolean {
        if (dev.deviceClass == UsbConstants.USB_CLASS_PRINTER) return true
        for (i in 0 until dev.interfaceCount) {
            if (dev.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_PRINTER) return true
        }
        return false
    }

    private fun getPortStatus(conn: android.hardware.usb.UsbDeviceConnection, iface: UsbInterface): Int {
        val status = ByteArray(1)
        val r = conn.controlTransfer(0xA1, 1, 0, iface.id, status, 1, 2000)
        return if (r == 1) (status[0].toInt() and 0xFF) else -1
    }

    private fun softReset(conn: android.hardware.usb.UsbDeviceConnection, iface: UsbInterface) {
        conn.controlTransfer(0x21, 2, 0, iface.id, null, 0, 2000)
    }

    private fun clearHalt(conn: android.hardware.usb.UsbDeviceConnection, ep: UsbEndpoint) {
        conn.controlTransfer(0x02, 1, 0, ep.address, null, 0, 2000)
    }

    private fun findBulkIn(iface: UsbInterface): UsbEndpoint? {
        for (e in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(e)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN) {
                return ep
            }
        }
        return null
    }

    private fun findBulkOut(dev: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        for (i in 0 until dev.interfaceCount) {
            val iface = dev.getInterface(i)
            if (iface.interfaceClass != UsbConstants.USB_CLASS_PRINTER && dev.deviceClass != UsbConstants.USB_CLASS_PRINTER) {
                continue
            }
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT) {
                    return iface to ep
                }
            }
        }
        return null
    }
}
