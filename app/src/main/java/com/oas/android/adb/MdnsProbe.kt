// SPDX-License-Identifier: AGPL-3.0-only
// Discovers adbd's wireless-debugging endpoints. Both the pairing port and the connect port
// are random per activation, so the only way to find them without a human typing numbers is
// mDNS — adbd registers `_adb-tls-pairing._tcp` and `_adb-tls-connect._tcp` when the user
// turns wireless debugging on.
package com.oas.android.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MdnsProbe(context: Context) {

    private val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    /**
     * Blocks until an adbd endpoint of [serviceType] resolves, or [timeoutMs] elapses.
     *
     * @return host/port pair, or null when nothing advertised in time (wireless debugging off).
     */
    fun find(serviceType: String, timeoutMs: Long = 6000): Endpoint? {
        /*
         * Multi-round lookup instead of one long wait.
         *
         * adbd re-registers its `_adb-tls-connect` record on every wireless-debugging toggle, and
         * the NsdManager cache keeps serving the previous (dead) port for a while. A single
         * discovery session therefore often sees only the stale record and gives up, which made
         * `tcpip 5555` unreachable and looked like "only works with the PC attached". Restarting
         * discovery every few seconds refreshes the cache and eventually surfaces the live port.
         * shizuku-m solves the same problem by keeping its AdbMdns listener running.
         */
        val deadline = System.currentTimeMillis() + timeoutMs
        var attempt = 0
        while (System.currentTimeMillis() < deadline) {
            val slice = minOf(deadline - System.currentTimeMillis(), 2500L)
            val endpoint = findOnce(serviceType, slice)
            if (endpoint != null) return endpoint
            attempt++
            Log.i(TAG, "mDNS round $attempt for $serviceType found nothing, retrying")
            try {
                Thread.sleep(250)
            } catch (_: InterruptedException) {
                return null
            }
        }
        return null
    }

    private fun findOnce(serviceType: String, timeoutMs: Long): Endpoint? = synchronized(LOCK) {
        val latch = CountDownLatch(1)
        /** Fires when the system has actually released the discovery session. */
        val released = CountDownLatch(1)
        var found: Endpoint? = null
        var discovery: NsdManager.DiscoveryListener? = null

        /*
         * A fresh ResolveListener per found service.
         *
         * NsdManager binds a listener to one in-flight resolution; reusing a single instance makes
         * the second onServiceFound call fail with "listener already in use" and the whole lookup
         * returns nothing. adbd commonly advertises a stale record plus the live one, which hits
         * exactly that path.
         */
        fun resolve(serviceInfo: NsdServiceInfo) {
            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "resolve failed for ${info.serviceName}: $errorCode")
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    if (host.isNullOrBlank() || info.port <= 0) return
                    // adbd's mDNS cache keeps stale records after wireless debugging is toggled:
                    // the old port resolves first but nothing listens there. Verify before
                    // accepting, otherwise every connect targets a dead port.
                    Thread {
                        if (reachable(host, info.port)) {
                            found = Endpoint(host, info.port)
                            latch.countDown()
                        } else {
                            Log.i(TAG, "stale endpoint ${info.port}, ignoring")
                        }
                    }.start()
                }
            }
            try {
                manager.resolveService(serviceInfo, listener)
            } catch (error: Throwable) {
                Log.w(TAG, "resolve threw", error)
            }
        }

        discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) { }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "start discovery failed: $errorCode")
                latch.countDown()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                released.countDown()
            }
            override fun onDiscoveryStopped(serviceType: String) {
                released.countDown()
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) { }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (found != null) return
                resolve(serviceInfo)
            }
        }

        return try {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discovery)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            // adbd may advertise the loopback reachable address; keep whatever resolved.
            found
        } catch (error: Throwable) {
            Log.w(TAG, "discovery failed for $serviceType", error)
            null
        } finally {
            runCatching { discovery?.let { manager.stopServiceDiscovery(it) } }
            // stopServiceDiscovery is asynchronous. Registering the next session before the
            // system finishes tearing this one down fails with "listener already in use", which
            // is what made the connect-after-pairing lookup unreliable.
            runCatching { released.await(1500, TimeUnit.MILLISECONDS) }
        }
    }

    data class Endpoint(val host: String, val port: Int)

    /** TCP reachability check; cheap enough to run per resolved record. */
    private fun reachable(host: String, port: Int): Boolean {
        return try {
            java.net.Socket().use {
                it.connect(java.net.InetSocketAddress(host, port), 800)
                true
            }
        } catch (error: Throwable) {
            false
        }
    }

    private companion object {
        const val TAG = "OAS-Pairing"
        const val PAIRING = "_adb-tls-pairing._tcp"
        const val CONNECT = "_adb-tls-connect._tcp"

        /**
         * NsdManager allows one discovery per listener and rejects overlapping sessions with
         * "listener already in use". Pairing and the connect that follows it fire in quick
         * succession, so serialise every lookup process-wide.
         */
        val LOCK = Any()
    }
}
