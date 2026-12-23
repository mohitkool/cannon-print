package com.cleanprint.app

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var statusBadge: TextView
    private lateinit var printerName: TextView
    private lateinit var printerSub: TextView
    private lateinit var previewImage: ImageView
    private lateinit var pageCheckBadge: TextView
    private lateinit var docSummary: TextView
    private lateinit var prevPageBtn: MaterialButton
    private lateinit var nextPageBtn: MaterialButton
    private lateinit var copiesText: TextView
    private lateinit var pageSizeBtn: MaterialButton
    private lateinit var mediaTypeBtn: MaterialButton
    private lateinit var photoLayoutRow: View
    private lateinit var rotatePhotoBtn: MaterialButton
    private lateinit var photoLayoutBtn: MaterialButton
    private lateinit var pageRangeRow: View
    private lateinit var pageRangeBtn: MaterialButton
    private lateinit var thermalRow: View
    private lateinit var paperWidthBtn: MaterialButton
    private lateinit var colorModeBtn: MaterialButton
    private lateinit var logText: TextView

    private lateinit var wifiDiscovery: WifiPrinterDiscovery
    private var selectedPrinter: PrinterTarget? = null
    private var currentUri: Uri? = null
    private var currentMime: String = "application/octet-stream"
    private var currentText: String? = null
    private var currentBitmap: Bitmap? = null
    private val originalPhotoBitmaps = mutableListOf<Bitmap>()
    private var photoPreviewIndex = 0
    private var photoRotationDeg = 0
    private var pdfFd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfPageIndex = 0
    private val selectedPdfPages = linkedSetOf<Int>()
    private var copies = 1
    private var grayscale = false
    private var thermalWidthPx = 384 // 58 mm default
    private var pageSizeIndex = 0
    private var mediaTypeIndex = 0
    private var photoLayoutIndex = 0
    private var pageRangeSpec = "All"

    private var pendingUsbDevice: String? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == UsbPrinterManager.ACTION_USB_PERMISSION) {
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                val name = pendingUsbDevice
                pendingUsbDevice = null
                if (granted && name != null) {
                    log("USB permission granted. Tap Print Now.")
                } else {
                    log("USB permission denied.")
                }
            }
        }
    }

    private val pdfPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadPdf(uri)
    }

    private val imagePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) loadImages(uris)
    }

    private val btPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            ensureBluetoothOnThenPick()
        } else {
            log("Bluetooth permission denied.")
        }
    }

    private val btEnableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && EscPosPrinter.isEnabled(this)) {
            showBluetoothPicker()
        } else {
            log("Bluetooth is off.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusBadge = findViewById(R.id.statusBadge)
        findViewById<TextView>(R.id.appTitleText).text = "CleanPrint #${BuildConfig.VERSION_CODE}"
        printerName = findViewById(R.id.printerName)
        printerSub = findViewById(R.id.printerSub)
        previewImage = findViewById(R.id.previewImage)
        pageCheckBadge = findViewById(R.id.pageCheckBadge)
        docSummary = findViewById(R.id.docSummary)
        prevPageBtn = findViewById(R.id.prevPageBtn)
        nextPageBtn = findViewById(R.id.nextPageBtn)
        copiesText = findViewById(R.id.copiesText)
        pageSizeBtn = findViewById(R.id.pageSizeBtn)
        mediaTypeBtn = findViewById(R.id.mediaTypeBtn)
        photoLayoutRow = findViewById(R.id.photoLayoutRow)
        rotatePhotoBtn = findViewById(R.id.rotatePhotoBtn)
        photoLayoutBtn = findViewById(R.id.photoLayoutBtn)
        pageRangeRow = findViewById(R.id.pageRangeRow)
        pageRangeBtn = findViewById(R.id.pageRangeBtn)
        thermalRow = findViewById(R.id.thermalRow)
        paperWidthBtn = findViewById(R.id.paperWidthBtn)
        colorModeBtn = findViewById(R.id.colorModeBtn)
        logText = findViewById(R.id.logText)
        log("Build ${BuildConfig.BUILD_TAG} ready.")

        wifiDiscovery = WifiPrinterDiscovery(this) { list ->
            lastWifiPrinters = list
            wifiAdapter?.let { ad ->
                ad.clear()
                if (list.isEmpty()) ad.add("Scanning local Wi-Fi (mDNS)...")
                else ad.addAll(list.map { "${it.name}\n${it.subtitle()}" })
                ad.notifyDataSetChanged()
            }
        }

        val filter = IntentFilter(UsbPrinterManager.ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(usbReceiver, filter)
        }

        findViewById<MaterialButton>(R.id.scanWifiBtn).setOnClickListener { showWifiPicker() }
        findViewById<MaterialButton>(R.id.scanBtBtn).setOnClickListener { ensureBtPermissionsAndPick() }
        findViewById<MaterialButton>(R.id.scanUsbBtn).setOnClickListener { showUsbPicker() }
        findViewById<MaterialButton>(R.id.manualIpBtn).setOnClickListener { showManualIpDialog() }
        findViewById<MaterialButton>(R.id.useSystemBtn).setOnClickListener {
            selectPrinter(
                PrinterTarget(
                    id = "SYSTEM",
                    name = "System Print",
                    transport = PrinterTransport.SYSTEM_PRINT
                )
            )
        }

        findViewById<MaterialButton>(R.id.pickPdfBtn).setOnClickListener {
            pdfPicker.launch(arrayOf("application/pdf"))
        }
        findViewById<MaterialButton>(R.id.pickImageBtn).setOnClickListener {
            imagePicker.launch(arrayOf("image/*"))
        }
        findViewById<MaterialButton>(R.id.typeTextBtn).setOnClickListener { showTextDialog() }
        findViewById<MaterialButton>(R.id.printWebBtn).setOnClickListener { showWebPrintDialog() }

        prevPageBtn.setOnClickListener {
            if (pdfRenderer != null) {
                if (pdfPageIndex > 0) {
                    pdfPageIndex--
                    renderPdfPage()
                }
            } else if (originalPhotoBitmaps.size > 1 && photoPreviewIndex > 0) {
                photoPreviewIndex--
                refreshPhotoSheetIfLoaded()
            }
        }
        nextPageBtn.setOnClickListener {
            val renderer = pdfRenderer
            if (renderer != null) {
                if (pdfPageIndex + 1 < renderer.pageCount) {
                    pdfPageIndex++
                    renderPdfPage()
                }
            } else if (originalPhotoBitmaps.size > 1 && photoPreviewIndex + 1 < originalPhotoBitmaps.size) {
                photoPreviewIndex++
                refreshPhotoSheetIfLoaded()
            }
        }

        previewImage.setOnClickListener {
            val renderer = pdfRenderer ?: return@setOnClickListener
            if (pdfPageIndex in selectedPdfPages) {
                selectedPdfPages.remove(pdfPageIndex)
            } else {
                selectedPdfPages.add(pdfPageIndex)
            }
            updatePdfSelectionUi(renderer.pageCount)
        }

        findViewById<MaterialButton>(R.id.copiesMinusBtn).setOnClickListener {
            copies = (copies - 1).coerceAtLeast(1)
            copiesText.text = copies.toString()
        }
        findViewById<MaterialButton>(R.id.copiesPlusBtn).setOnClickListener {
            copies = (copies + 1).coerceAtMost(99)
            copiesText.text = copies.toString()
        }
        pageSizeBtn.setOnClickListener {
            val sizes = PageSizeOption.values()
            pageSizeIndex = (pageSizeIndex + 1) % sizes.size
            pageSizeBtn.text = sizes[pageSizeIndex].label
            refreshPhotoSheetIfLoaded()
        }
        mediaTypeBtn.setOnClickListener {
            val types = MediaTypeOption.values()
            mediaTypeIndex = (mediaTypeIndex + 1) % types.size
            mediaTypeBtn.text = types[mediaTypeIndex].label
        }
        rotatePhotoBtn.setOnClickListener {
            photoRotationDeg = (photoRotationDeg + 90) % 360
            refreshPhotoSheetIfLoaded()
        }
        photoLayoutBtn.setOnClickListener {
            val layouts = PhotoLayoutOption.values()
            photoLayoutIndex = (photoLayoutIndex + 1) % layouts.size
            photoLayoutBtn.text = layouts[photoLayoutIndex].label
            refreshPhotoSheetIfLoaded()
        }
        pageRangeBtn.setOnClickListener { showPageRangeDialog() }
        paperWidthBtn.setOnClickListener {
            thermalWidthPx = if (thermalWidthPx == 384) 576 else 384
            paperWidthBtn.text = if (thermalWidthPx == 384) "58 mm" else "80 mm"
        }
        colorModeBtn.setOnClickListener {
            grayscale = !grayscale
            colorModeBtn.text = if (grayscale) "B&W" else "Color"
            updatePreviewColorFilter()
        }

        findViewById<MaterialButton>(R.id.printBtn).setOnClickListener { startPrint() }
        findViewById<MaterialButton>(R.id.updateBtn).setOnClickListener { downloadAndInstallOta() }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        intent ?: return
        val action = intent.action ?: return
        val mime = intent.type ?: ""
        when (action) {
            Intent.ACTION_SEND -> {
                if (mime == "text/plain") {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                    if (!sharedText.isNullOrBlank()) loadText(sharedText)
                } else {
                    @Suppress("DEPRECATION")
                    val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) {
                        if (mime.startsWith("image/")) loadImage(uri) else loadPdf(uri)
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                if (mime.startsWith("image/")) loadImage(uri) else loadPdf(uri)
            }
        }
    }

    private var lastWifiPrinters: List<PrinterTarget> = emptyList()
    private var wifiAdapter: ArrayAdapter<String>? = null

    private fun showWifiPicker() {
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1).apply {
            add("Scanning local Wi-Fi (mDNS)...")
        }
        wifiAdapter = adapter
        AlertDialog.Builder(this)
            .setTitle("Select Wi-Fi Printer")
            .setAdapter(adapter) { _, which ->
                lastWifiPrinters.getOrNull(which)?.let { selectPrinter(it) }
            }
            .setNeutralButton("Add IP") { _, _ -> showManualIpDialog() }
            .setNegativeButton("Cancel") { _, _ -> wifiDiscovery.stop() }
            .setOnDismissListener { wifiDiscovery.stop() }
            .show()
        wifiDiscovery.start()
    }

    private fun showManualIpDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val ipInput = EditText(this).apply { hint = "Printer IP (e.g. 192.168.1.50)" }
        val portInput = EditText(this).apply {
            hint = "Port (631 for IPP, 9100 for Raw)"
            setText("631")
        }
        box.addView(ipInput)
        box.addView(portInput)

        AlertDialog.Builder(this)
            .setTitle("Add LAN / Wi-Fi Printer")
            .setView(box)
            .setPositiveButton("Use IPP / Raw") { _, _ ->
                val host = ipInput.text.toString().trim()
                val port = portInput.text.toString().trim().toIntOrNull() ?: 631
                if (host.isEmpty()) return@setPositiveButton
                val transport = if (port == 9100) PrinterTransport.WIFI_RAW_9100 else PrinterTransport.WIFI_IPP
                selectPrinter(
                    PrinterTarget(
                        id = "${transport.name}:$host:$port",
                        name = "Printer $host",
                        transport = transport,
                        host = host,
                        port = port
                    )
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun ensureBtPermissionsAndPick() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) ensureBluetoothOnThenPick()
        else btPermLauncher.launch(missing.toTypedArray())
    }

    private fun ensureBluetoothOnThenPick() {
        if (!EscPosPrinter.hasHardware(this)) {
            log("No Bluetooth hardware.")
            return
        }
        if (EscPosPrinter.isEnabled(this)) {
            showBluetoothPicker()
        } else {
            log("Requesting Bluetooth enable...")
            btEnableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }
    }

    private fun showBluetoothPicker() {
        val devices = EscPosPrinter.listPairedPrinters(this)
        if (devices.isEmpty()) {
            log("No paired Bluetooth printers. Pair printer in Android Settings first.")
            return
        }
        val labels = devices.map { "${it.name}\n${it.btAddress}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Paired Bluetooth Printer")
            .setItems(labels) { _, which -> selectPrinter(devices[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showUsbPicker() {
        val devices = UsbPrinterManager.listUsbPrinters(this)
        if (devices.isEmpty()) {
            log("No USB printer detected via OTG.")
            return
        }
        val labels = devices.map { "${it.name}\n${it.usbDeviceName}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select USB Printer")
            .setItems(labels) { _, which ->
                val target = devices[which]
                val devName = target.usbDeviceName
                if (devName != null && !UsbPrinterManager.hasPermission(this, devName)) {
                    pendingUsbDevice = devName
                    UsbPrinterManager.requestPermission(this, devName)
                }
                selectPrinter(target)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun selectPrinter(target: PrinterTarget) {
        selectedPrinter = target
        printerName.text = target.name
        printerSub.text = target.subtitle()
        statusBadge.text = "Selected"
        val isThermalCapable = target.transport == PrinterTransport.BLUETOOTH_SPP ||
            target.transport == PrinterTransport.WIFI_RAW_9100 ||
            (target.transport == PrinterTransport.USB_OTG && !target.isCanonUsb())
        thermalRow.visibility = if (isThermalCapable) View.VISIBLE else View.GONE
        log("Selected: ${target.name} (${target.subtitle()})")
    }

    private fun updatePreviewColorFilter() {
        if (grayscale) {
            val cm = ColorMatrix().apply { setSaturation(0f) }
            previewImage.colorFilter = ColorMatrixColorFilter(cm)
        } else {
            previewImage.clearColorFilter()
        }
    }

    private fun loadPdf(uri: Uri) {
        closePdf()
        clearLoadedPhotos()
        photoLayoutRow.visibility = View.GONE
        try {
            val fd = contentResolver.openFileDescriptor(uri, "r") ?: return
            pdfFd = fd
            pdfRenderer = PdfRenderer(fd)
            pdfPageIndex = 0
            val total = pdfRenderer?.pageCount ?: 1
            selectedPdfPages.clear()
            for (i in 0 until total) selectedPdfPages.add(i)
            pageRangeSpec = "All"
            currentUri = uri
            currentMime = "application/pdf"
            currentText = null
            renderPdfPage()
            prevPageBtn.visibility = if (total > 1) View.VISIBLE else View.GONE
            nextPageBtn.visibility = if (total > 1) View.VISIBLE else View.GONE
            pageRangeRow.visibility = if (total > 1) View.VISIBLE else View.GONE
            pageCheckBadge.visibility = View.VISIBLE
            updatePdfSelectionUi(total)
            log("Loaded PDF ($total pages)")
        } catch (e: Exception) {
            log("PDF open error: ${e.message}")
        }
    }

    private fun updatePdfSelectionUi(total: Int) {
        val checked = pdfPageIndex in selectedPdfPages
        if (checked) {
            pageCheckBadge.text = "✓ Selected (tap to uncheck)"
            pageCheckBadge.setTextColor(Color.parseColor("#22C55E"))
        } else {
            pageCheckBadge.text = "Tap to select"
            pageCheckBadge.setTextColor(Color.parseColor("#94A3B8"))
        }
        pageRangeBtn.text = when {
            selectedPdfPages.size == total -> "All ($total)"
            selectedPdfPages.isEmpty() -> "None (0/$total)"
            else -> "${selectedPdfPages.size} / $total selected"
        }
    }

    private fun renderPdfPage() {
        val renderer = pdfRenderer ?: return
        val page = renderer.openPage(pdfPageIndex)
        val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.WHITE)
        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        page.close()
        currentBitmap?.recycle()
        currentBitmap = bmp
        previewImage.setImageBitmap(bmp)
        updatePreviewColorFilter()
        updatePdfSelectionUi(renderer.pageCount)
        docSummary.text = "PDF · Page ${pdfPageIndex + 1} / ${renderer.pageCount}"
    }

    private fun clearLoadedPhotos() {
        if (currentBitmap != null && currentBitmap !in originalPhotoBitmaps) {
            currentBitmap?.recycle()
        }
        currentBitmap = null
        originalPhotoBitmaps.forEach { it.recycle() }
        originalPhotoBitmaps.clear()
        photoPreviewIndex = 0
        photoRotationDeg = 0
    }

    private fun loadImage(uri: Uri) {
        loadImages(listOf(uri))
    }

    private fun loadImages(uris: List<Uri>) {
        closePdf()
        clearLoadedPhotos()
        pageCheckBadge.visibility = View.GONE
        pageRangeRow.visibility = View.GONE
        try {
            for (u in uris) {
                contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }?.let {
                    originalPhotoBitmaps.add(it)
                }
            }
            if (originalPhotoBitmaps.isEmpty()) return
            photoPreviewIndex = 0
            photoRotationDeg = 0
            photoLayoutIndex = 0
            photoLayoutBtn.text = PhotoLayoutOption.FULL.label
            photoLayoutRow.visibility = View.VISIBLE
            prevPageBtn.visibility = if (originalPhotoBitmaps.size > 1) View.VISIBLE else View.GONE
            nextPageBtn.visibility = if (originalPhotoBitmaps.size > 1) View.VISIBLE else View.GONE
            currentUri = uris.first()
            currentMime = contentResolver.getType(uris.first()) ?: "image/jpeg"
            currentText = null
            refreshPhotoSheetIfLoaded()
            log("Loaded ${originalPhotoBitmaps.size} image(s)")
        } catch (e: Exception) {
            log("Image open error: ${e.message}")
        }
    }

    private fun rotatedPhoto(src: Bitmap): Bitmap {
        if (photoRotationDeg == 0) return src
        val m = Matrix().apply { postRotate(photoRotationDeg.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun refreshPhotoSheetIfLoaded() {
        if (originalPhotoBitmaps.isEmpty()) return
        val layout = PhotoLayoutOption.values()[photoLayoutIndex]
        val page = PageSizeOption.values()[pageSizeIndex]
        if (layout == PhotoLayoutOption.FULL) {
            val base = originalPhotoBitmaps[photoPreviewIndex.coerceIn(0, originalPhotoBitmaps.lastIndex)]
            val display = rotatedPhoto(base)
            if (currentBitmap != null && currentBitmap !in originalPhotoBitmaps) currentBitmap?.recycle()
            currentBitmap = display
            previewImage.setImageBitmap(display)
            updatePreviewColorFilter()
            val multiInfo = if (originalPhotoBitmaps.size > 1) " (${photoPreviewIndex + 1}/${originalPhotoBitmaps.size})" else ""
            docSummary.text = "Image$multiInfo · ${display.width}×${display.height}"
            return
        }
        val rotatedList = originalPhotoBitmaps.map { rotatedPhoto(it) }
        val (sheet, count) = buildPhotoSheetBitmap(rotatedList, page, layout)
        rotatedList.forEach { if (it !in originalPhotoBitmaps) it.recycle() }
        if (currentBitmap != null && currentBitmap !in originalPhotoBitmaps) currentBitmap?.recycle()
        currentBitmap = sheet
        previewImage.setImageBitmap(sheet)
        updatePreviewColorFilter()
        docSummary.text = "${layout.label} · $count photos (${originalPhotoBitmaps.size} img) on ${page.label}"
    }

    private fun buildPhotoSheetBitmap(
        sources: List<Bitmap>,
        page: PageSizeOption,
        layout: PhotoLayoutOption
    ): Pair<Bitmap, Int> {
        val pxPerMm = 6.0f // ~152 DPI sheet: crisp print, low RAM
        val sheetW = (page.widthMm * pxPerMm).toInt().coerceAtLeast(300)
        val sheetH = (page.heightMm * pxPerMm).toInt().coerceAtLeast(300)
        val tileW = layout.tileWidthMm * pxPerMm
        val tileH = layout.tileHeightMm * pxPerMm
        val margin = 5f * pxPerMm
        val gap = 3f * pxPerMm

        val cols = (((sheetW - 2 * margin + gap) / (tileW + gap)).toInt()).coerceAtLeast(1)
        val rows = (((sheetH - 2 * margin + gap) / (tileH + gap)).toInt()).coerceAtLeast(1)
        val gridW = cols * tileW + (cols - 1) * gap
        val startX = ((sheetW - gridW) / 2f).coerceAtLeast(margin)
        val startY = margin

        val out = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val borderPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val tileAspect = tileW / tileH

        var count = 0
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val src = sources[count % sources.size]
                val srcAspect = src.width.toFloat() / src.height.toFloat()
                val srcRect = if (srcAspect > tileAspect) {
                    val cropW = (src.height * tileAspect).toInt()
                    val x0 = (src.width - cropW) / 2
                    Rect(x0, 0, x0 + cropW, src.height)
                } else {
                    val cropH = (src.width / tileAspect).toInt()
                    val y0 = (src.height - cropH) / 2
                    Rect(0, y0, src.width, y0 + cropH)
                }
                val left = startX + c * (tileW + gap)
                val top = startY + r * (tileH + gap)
                val dst = RectF(left, top, left + tileW, top + tileH)
                canvas.drawBitmap(src, srcRect, dst, imgPaint)
                canvas.drawRect(dst, borderPaint)
                count++
            }
        }
        return out to count
    }

    private fun showPageRangeDialog() {
        val total = pdfRenderer?.pageCount ?: 1
        val choices = arrayOf("Select all ($total)", "Current page (${pdfPageIndex + 1})", "Custom range (e.g. 1-3,5)")
        AlertDialog.Builder(this)
            .setTitle("Select PDF Pages")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> {
                        selectedPdfPages.clear()
                        for (i in 0 until total) selectedPdfPages.add(i)
                        updatePdfSelectionUi(total)
                    }
                    1 -> {
                        selectedPdfPages.clear()
                        selectedPdfPages.add(pdfPageIndex)
                        updatePdfSelectionUi(total)
                    }
                    2 -> {
                        val input = EditText(this).apply {
                            hint = "e.g. 1-3,5 (max $total)"
                            setText("1-$total")
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Enter Page Numbers")
                            .setView(input)
                            .setPositiveButton("Apply") { _, _ ->
                                val raw = input.text.toString().trim()
                                val parsed = parsePageIndices(raw, total)
                                if (parsed.isNotEmpty()) {
                                    selectedPdfPages.clear()
                                    selectedPdfPages.addAll(parsed)
                                    updatePdfSelectionUi(total)
                                } else {
                                    log("Invalid page range: $raw")
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun parsePageIndices(spec: String, total: Int): List<Int> {
        if (spec.equals("All", ignoreCase = true)) return (0 until total).toList()
        val out = linkedSetOf<Int>()
        for (part in spec.split(",")) {
            val p = part.trim()
            if (p.isEmpty()) continue
            if ("-" in p) {
                val bounds = p.split("-", limit = 2)
                val start = bounds[0].trim().toIntOrNull() ?: continue
                val end = bounds[1].trim().toIntOrNull() ?: continue
                val lo = minOf(start, end).coerceIn(1, total)
                val hi = maxOf(start, end).coerceIn(1, total)
                for (n in lo..hi) out.add(n - 1)
            } else {
                val n = p.toIntOrNull() ?: continue
                if (n in 1..total) out.add(n - 1)
            }
        }
        return out.toList()
    }

    private fun showTextDialog() {
        val input = EditText(this).apply {
            hint = "Enter receipt or note text..."
            minLines = 4
            setText(currentText ?: "")
        }
        AlertDialog.Builder(this)
            .setTitle("Print Text")
            .setView(input)
            .setPositiveButton("Load") { _, _ ->
                val text = input.text.toString()
                if (text.isNotBlank()) loadText(text)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadText(text: String) {
        closePdf()
        prevPageBtn.visibility = View.GONE
        nextPageBtn.visibility = View.GONE
        currentUri = null
        currentMime = "text/plain"
        currentText = text
        val bmp = SystemPrintHelper.renderTextToBitmap(text)
        currentBitmap?.recycle()
        currentBitmap = bmp
        previewImage.setImageBitmap(bmp)
        docSummary.text = "Text · ${text.lines().size} lines"
        log("Loaded text (${text.length} chars)")
    }

    private fun showWebPrintDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com"
            setText("https://")
        }
        AlertDialog.Builder(this)
            .setTitle("Print Web Page")
            .setView(input)
            .setPositiveButton("Open & Print") { _, _ ->
                val raw = input.text.toString().trim()
                val url = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
                if (raw.isEmpty() || url == "https://") return@setPositiveButton
                val wv = WebView(this).apply {
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, loadedUrl: String) {
                            val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
                            val adapter = view.createPrintDocumentAdapter("CleanPrint-Web")
                            pm.print("CleanPrint-Web", adapter, PrintAttributes.Builder().build())
                        }
                    }
                }
                wv.loadUrl(url)
                log("Loading web page to print: $url")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startPrint() {
        val target = selectedPrinter ?: run {
            log("Select a printer first.")
            return
        }
        val bmp = currentBitmap
        val uri = currentUri
        val text = currentText
        if (bmp == null && uri == null && text == null) {
            log("Load a PDF, photo, or text first.")
            return
        }

        if (target.transport == PrinterTransport.SYSTEM_PRINT) {
            if (currentMime == "application/pdf" && uri != null) {
                SystemPrintHelper.printRawPdf(this, uri, "CleanPrint")
            } else if (bmp != null) {
                SystemPrintHelper.printBitmap(this, bmp, "CleanPrint")
            }
            log("Opened Android System Print.")
            return
        }

        val printBtn = findViewById<MaterialButton>(R.id.printBtn)
        printBtn.isEnabled = false
        statusBadge.text = "Printing..."
        val selectedPageSize = PageSizeOption.values()[pageSizeIndex]
        val selectedMediaType = MediaTypeOption.values()[mediaTypeIndex]
        val options = PrintJobOptions(
            copies = copies,
            grayscale = grayscale,
            thermalWidthPx = thermalWidthPx,
            pageSize = selectedPageSize,
            mediaType = selectedMediaType
        )

        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                when (target.transport) {
                    PrinterTransport.WIFI_IPP -> {
                        val useSheet = originalPhotoBitmaps.isNotEmpty() && (photoLayoutIndex != 0 || photoRotationDeg != 0)
                        val payload = readOrEncodeBytes(if (useSheet) null else uri, bmp, currentMime)
                        IppClient.printIpp(
                            host = target.host ?: "",
                            port = target.port,
                            resourcePath = target.resourcePath,
                            mimeType = if (currentMime == "text/plain" || useSheet) "image/jpeg" else currentMime,
                            documentBytes = payload,
                            options = options
                        )
                    }
                    PrinterTransport.WIFI_RAW_9100 -> {
                        val payload = if (currentMime == "application/pdf" && uri != null) {
                            contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Empty PDF")
                        } else if (text != null) {
                            EscPosPrinter.encodeText(text)
                        } else {
                            EscPosPrinter.encodeBitmapRaster(bmp!!, options.thermalWidthPx)
                        }
                        IppClient.printRaw9100(target.host ?: "", target.port, payload, options.copies)
                    }
                    PrinterTransport.BLUETOOTH_SPP -> {
                        val payload = if (text != null) {
                            EscPosPrinter.encodeText(text)
                        } else {
                            EscPosPrinter.encodeBitmapRaster(bmp!!, options.thermalWidthPx)
                        }
                        EscPosPrinter.sendBluetooth(this@MainActivity, target.btAddress ?: "", payload, options.copies)
                    }
                    PrinterTransport.USB_OTG -> runCatching {
                        val devName = target.usbDeviceName ?: ""
                        if (!UsbPrinterManager.hasPermission(this@MainActivity, devName)) {
                            error("USB permission not granted. Re-select USB printer and allow.")
                        }
                        if (target.isCanonUsb()) {
                            val renderer = pdfRenderer
                            if (currentMime == "application/pdf" && renderer != null) {
                                val indices = selectedPdfPages.sorted()
                                if (indices.isEmpty()) error("No PDF pages selected. Tap preview to select a page.")
                                var lastMsg = ""
                                for ((step, idx) in indices.withIndex()) {
                                    val page = renderer.openPage(idx)
                                    val pageBmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                                    Canvas(pageBmp).drawColor(Color.WHITE)
                                    page.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    page.close()
                                    try {
                                        val prnFile = GutenprintBridge.renderBitmapToFile(
                                            context = this@MainActivity,
                                            bitmap = pageBmp,
                                            driver = "bjc-PIXMA-G2000",
                                            grayscale = options.grayscale,
                                            pageSize = options.pageSize.gutenprintName,
                                            mediaType = options.mediaType.gutenprintMatch
                                        ).getOrThrow()
                                        try {
                                            lastMsg = UsbPrinterManager.sendFile(this@MainActivity, devName, prnFile, options.copies).getOrThrow()
                                        } finally {
                                            runCatching { prnFile.delete() }
                                        }
                                    } finally {
                                        pageBmp.recycle()
                                    }
                                }
                                "Printed ${indices.size} page(s) (${options.mediaType.label}) · $lastMsg"
                            } else if (originalPhotoBitmaps.size > 1 && photoLayoutIndex == 0) {
                                var lastMsg = ""
                                for (base in originalPhotoBitmaps) {
                                    val rotated = rotatedPhoto(base)
                                    try {
                                        val prnFile = GutenprintBridge.renderBitmapToFile(
                                            context = this@MainActivity,
                                            bitmap = rotated,
                                            driver = "bjc-PIXMA-G2000",
                                            grayscale = options.grayscale,
                                            pageSize = options.pageSize.gutenprintName,
                                            mediaType = options.mediaType.gutenprintMatch
                                        ).getOrThrow()
                                        try {
                                            lastMsg = UsbPrinterManager.sendFile(this@MainActivity, devName, prnFile, options.copies).getOrThrow()
                                        } finally {
                                            runCatching { prnFile.delete() }
                                        }
                                    } finally {
                                        if (rotated !== base) rotated.recycle()
                                    }
                                }
                                "Printed ${originalPhotoBitmaps.size} photo(s) · $lastMsg"
                            } else {
                                val bmpToPrint = bmp ?: error("No image rendered for Canon G2000")
                                val prnFile = GutenprintBridge.renderBitmapToFile(
                                    context = this@MainActivity,
                                    bitmap = bmpToPrint,
                                    driver = "bjc-PIXMA-G2000",
                                    grayscale = options.grayscale,
                                    pageSize = options.pageSize.gutenprintName,
                                    mediaType = options.mediaType.gutenprintMatch
                                ).getOrThrow()
                                try {
                                    UsbPrinterManager.sendFile(this@MainActivity, devName, prnFile, options.copies).getOrThrow()
                                } finally {
                                    runCatching { prnFile.delete() }
                                }
                            }
                        } else {
                            val payload = if (currentMime == "application/pdf" && uri != null) {
                                contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Empty PDF")
                            } else if (text != null) {
                                EscPosPrinter.encodeText(text)
                            } else {
                                EscPosPrinter.encodeBitmapRaster(bmp!!, options.thermalWidthPx)
                            }
                            UsbPrinterManager.sendRaw(this@MainActivity, devName, payload, options.copies).getOrThrow()
                        }
                    }
                    PrinterTransport.SYSTEM_PRINT -> Result.success("Delegated")
                }
            }
                result.onSuccess { msg ->
                    statusBadge.text = "Done"
                    log(msg)
                }.onFailure { err ->
                    statusBadge.text = "Error"
                    log("Print failed: ${err.message}")
                }
            } finally {
                printBtn.isEnabled = true
            }
        }
    }

    private fun readOrEncodeBytes(uri: Uri?, bmp: Bitmap?, mime: String): ByteArray {
        if (mime != "text/plain" && uri != null) {
            contentResolver.openInputStream(uri)?.use { return it.readBytes() }
        }
        val b = bmp ?: error("No printable data")
        val baos = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        return baos.toByteArray()
    }

    private fun closePdf() {
        runCatching { pdfRenderer?.close() }
        runCatching { pdfFd?.close() }
        pdfRenderer = null
        pdfFd = null
    }

    private fun log(msg: String) {
        logText.text = msg
        scope.launch(Dispatchers.IO) {
            runCatching {
                val conn = (URL("http://192.168.31.21:631/debug-log").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 1500
                    readTimeout = 1500
                    doOutput = true
                    setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                }
                conn.outputStream.use { it.write("[#${BuildConfig.VERSION_CODE}] $msg".toByteArray()) }
                conn.responseCode
                conn.disconnect()
            }
        }
    }

    private fun downloadAndInstallOta() {
        val apkUrl = "https://github.com/mohitkool/cannon-print/releases/download/latest/CleanPrint-release.apk"
        statusBadge.text = "Updating..."
        log("Downloading latest APK...")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        connectTimeout = 10000
                        readTimeout = 60000
                    }
                    val code = conn.responseCode
                    if (code !in 200..299) error("HTTP $code")
                    val outFile = File(cacheDir, "CleanPrint-update.apk")
                    conn.inputStream.use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    outFile
                }
            }
            res.onSuccess { file ->
                statusBadge.text = "Install"
                log("Downloaded ${(file.length() / 1024)} KB. Opening installer...")
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(installIntent)
            }.onFailure { err ->
                statusBadge.text = "Error"
                log("OTA failed: ${err.message}")
            }
        }
    }

    override fun onDestroy() {
        wifiDiscovery.stop()
        runCatching { unregisterReceiver(usbReceiver) }
        closePdf()
        currentBitmap?.recycle()
        scope.cancel()
        super.onDestroy()
    }
}
