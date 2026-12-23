package com.cleanprint.app

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Open-standards LAN/Wi-Fi printer client:
 * - IPP/1.1 Print-Job (RFC 8011, port 631)
 * - Raw TCP JetDirect / AppSocket (port 9100)
 */
object IppClient {

    fun printIpp(
        host: String,
        port: Int = 631,
        resourcePath: String = "/ipp/print",
        mimeType: String,
        documentBytes: ByteArray,
        options: PrintJobOptions
    ): Result<String> = runCatching {
        val cleanPath = if (resourcePath.startsWith("/")) resourcePath else "/$resourcePath"
        val httpUrl = URL("http://$host:$port$cleanPath")
        val ippUri = "ipp://$host:$port$cleanPath"

        val header = buildPrintJobHeader(ippUri, mimeType, options)
        val conn = (httpUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 7000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/ipp")
            setFixedLengthStreamingMode(header.size + documentBytes.size)
        }

        try {
            conn.outputStream.use { out ->
                out.write(header)
                out.write(documentBytes)
                out.flush()
            }
            val code = conn.responseCode
            val respBytes = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                error("HTTP $code from printer ($host:$port)")
            }
            if (respBytes.size >= 4) {
                val status = ((respBytes[2].toInt() and 0xFF) shl 8) or (respBytes[3].toInt() and 0xFF)
                if (status !in 0x0000..0x00FF) {
                    error("IPP status error: 0x${status.toString(16)}")
                }
            }
            "Sent via IPP to $host:$port$cleanPath"
        } finally {
            conn.disconnect()
        }
    }

    fun printRaw9100(
        host: String,
        port: Int = 9100,
        data: ByteArray,
        copies: Int = 1
    ): Result<String> = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 6000)
            socket.soTimeout = 15000
            socket.getOutputStream().use { out ->
                repeat(copies.coerceAtLeast(1)) {
                    out.write(data)
                }
                out.flush()
            }
        }
        "Sent via TCP $host:$port"
    }

    private fun buildPrintJobHeader(
        printerUri: String,
        mimeType: String,
        options: PrintJobOptions
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        // IPP/1.1 Print-Job (0x0002), request-id = 1
        dos.writeByte(0x01)
        dos.writeByte(0x01)
        dos.writeShort(0x0002)
        dos.writeInt(1)

        // Operation attributes group (tag 0x01)
        dos.writeByte(0x01)
        writeAttr(dos, 0x47, "attributes-charset", "utf-8")
        writeAttr(dos, 0x48, "attributes-natural-language", "en")
        writeAttr(dos, 0x45, "printer-uri", printerUri)
        writeAttr(dos, 0x42, "requesting-user-name", "CleanPrint")
        writeAttr(dos, 0x42, "job-name", options.jobName.take(64))
        writeAttr(dos, 0x49, "document-format", mimeType)

        // Job attributes group (tag 0x02)
        if (options.copies > 1 || options.grayscale) {
            dos.writeByte(0x02)
            if (options.copies > 1) {
                writeIntAttr(dos, "copies", options.copies.coerceIn(1, 99))
            }
            if (options.grayscale) {
                writeAttr(dos, 0x44, "print-color-mode", "monochrome")
            }
        }

        // End of attributes tag (0x03)
        dos.writeByte(0x03)
        dos.flush()
        return baos.toByteArray()
    }

    private fun writeAttr(dos: DataOutputStream, tag: Int, name: String, value: String) {
        val nb = name.toByteArray(StandardCharsets.UTF_8)
        val vb = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(tag)
        dos.writeShort(nb.size)
        dos.write(nb)
        dos.writeShort(vb.size)
        dos.write(vb)
    }

    private fun writeIntAttr(dos: DataOutputStream, name: String, value: Int) {
        val nb = name.toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(0x21) // integer
        dos.writeShort(nb.size)
        dos.write(nb)
        dos.writeShort(4)
        dos.writeInt(value)
    }
}
