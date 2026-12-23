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

enum class PageSizeOption(val label: String, val gutenprintName: String, val ippMedia: String) {
    A4("A4", "A4", "iso_a4_210x297mm"),
    LETTER("Letter", "Letter", "na_letter_8.5x11in"),
    PHOTO_4X6("4x6 Photo", "w288h432", "na_index-4x6_4x6in"),
    PHOTO_5X7("5x7 Photo", "w360h504", "na_5x7_5x7in"),
    LEGAL("Legal", "Legal", "na_legal_8.5x14in")
}

enum class MediaTypeOption(val label: String, val gutenprintMatch: String) {
    PLAIN("Plain Paper", "Plain"),
    GLOSSY("Glossy Photo", "Glossy"),
    PHOTO_PLUS("Photo Plus Glossy II", "Glossy II"),
    MATTE("Matte Photo", "Matte"),
    ENVELOPE("Envelope", "Envelope")
}

data class PrintJobOptions(
    val jobName: String = "CleanPrint Document",
    val copies: Int = 1,
    val grayscale: Boolean = false,
    val thermalWidthPx: Int = 384, // 384 px = 58mm, 576 px = 80mm
    val pageSize: PageSizeOption = PageSizeOption.A4,
    val mediaType: MediaTypeOption = MediaTypeOption.PLAIN
)
