package com.cleanprint.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/**
 * Discovers Wi-Fi/LAN printers using Android NSD (mDNS / Bonjour):
 * - _ipp._tcp. (AirPrint / Mopria / CUPS / modern Wi-Fi printers)
 * - _pdl-datastream._tcp. (JetDirect TCP 9100 printers)
 */
class WifiPrinterDiscovery(
    context: Context,
    private val onUpdated: (List<PrinterTarget>) -> Unit
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, PrinterTarget>()
    private val activeListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var discovering = false

    fun start() {
        stop()
        found.clear()
        discovering = true
        registerService("_ipp._tcp.", PrinterTransport.WIFI_IPP, 631)
        registerService("_pdl-datastream._tcp.", PrinterTransport.WIFI_RAW_9100, 9100)
        mainHandler.postDelayed({ if (discovering) stop() }, 12_000L)
    }

    fun stop() {
        discovering = false
        activeListeners.forEach { listener ->
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        activeListeners.clear()
    }

    private fun registerService(serviceType: String, transport: PrinterTransport, defaultPort: Int) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                runCatching {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = resolved.host?.hostAddress ?: return
                            val port = if (resolved.port > 0) resolved.port else defaultPort
                            val rpBytes = resolved.attributes["rp"]
                            val rp = rpBytes?.toString(Charsets.UTF_8)?.trimStart('/')?.let { "/$it" }
                                ?: "/ipp/print"
                            val id = "${transport.name}:$host:$port"
                            val target = PrinterTarget(
                                id = id,
                                name = resolved.serviceName ?: host,
                                transport = transport,
                                host = host,
                                port = port,
                                resourcePath = rp
                            )
                            mainHandler.post {
                                found[id] = target
                                onUpdated(found.values.toList())
                            }
                        }
                    })
                }
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { nsdManager.stopServiceDiscovery(this) }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        activeListeners.add(listener)
        runCatching {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }
}
