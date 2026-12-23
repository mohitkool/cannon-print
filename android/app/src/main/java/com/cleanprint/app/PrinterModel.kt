package com.cleanprint.app

enum class PrinterTransport {
    WIFI_IPP,
    WIFI_RAW_9100,
    BLUETOOTH_SPP,
    USB_OTG,
    SYSTEM_PRINT
}

data class PrinterTarget(
    val id: String,
    val name: String,
    val transport: PrinterTransport,
    val host: String? = null,
    val port: Int = 631,
    val resourcePath: String = "/ipp/print",
    val btAddress: String? = null,
    val usbDeviceName: String? = null,
    val usbVendorId: Int = 0,
    val usbProductId: Int = 0
) {
    fun isCanonUsb(): Boolean = transport == PrinterTransport.USB_OTG && usbVendorId == 0x04A9

    fun subtitle(): String = when (transport) {
        PrinterTransport.WIFI_IPP -> "Wi-Fi IPP · $host:$port$resourcePath"
        PrinterTransport.WIFI_RAW_9100 -> "Wi-Fi Raw · $host:$port"
        PrinterTransport.BLUETOOTH_SPP -> "Bluetooth · $btAddress"
        PrinterTransport.USB_OTG -> if (usbVendorId == 0x04A9) "USB OTG · Canon PIXMA (Gutenprint)" else "USB OTG · $usbDeviceName"
        PrinterTransport.SYSTEM_PRINT -> "Android System Print Service"
    }
}

data class PrintJobOptions(
    val jobName: String = "CleanPrint Document",
    val copies: Int = 1,
    val grayscale: Boolean = false,
    val thermalWidthPx: Int = 384 // 384 px = 58mm, 576 px = 80mm
)
