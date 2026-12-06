package com.ulysses.controletcl

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/** Procura Google TVs na rede Wi-Fi (mDNS). */
@Suppress("DEPRECATION")
class TvDiscovery(context: Context, private val onFound: (name: String, host: String) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var running = false

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onDiscoveryStarted(serviceType: String?) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            synchronized(this@TvDiscovery) { queue.addLast(serviceInfo) }
            next()
        }
    }

    fun start() {
        if (running) return
        try {
            nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            running = true
        } catch (_: Exception) {}
    }

    fun stop() {
        if (!running) return
        running = false
        try { nsd.stopServiceDiscovery(discoveryListener) } catch (_: Exception) {}
    }

    private fun next() {
        val info = synchronized(this) {
            if (resolving || queue.isEmpty()) return
            resolving = true
            queue.removeFirst()
        }
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = done()
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = serviceInfo.host?.hostAddress
                    if (host != null) onFound(serviceInfo.serviceName, host)
                    done()
                }
            })
        } catch (_: Exception) {
            done()
        }
    }

    private fun done() {
        synchronized(this) { resolving = false }
        next()
    }
}
