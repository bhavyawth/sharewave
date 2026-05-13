package com.sharewave.app.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.sharewave.app.models.Room
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Discovers rooms on the local network using Android NSD (mDNS).
 * Falls back gracefully if NSD is unavailable.
 */
class RoomDiscoveryService(private val context: Context) {

    companion object {
        private const val SERVICE_TYPE = "_sharewave._tcp."
    }

    private val nsdManager by lazy {
        context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }

    private val _discoveredRooms = MutableStateFlow<List<Room>>(emptyList())
    val discoveredRooms: StateFlow<List<Room>> = _discoveredRooms

    private val roomMap = ConcurrentHashMap<String, Room>()
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var isDiscovering = false
    private var isRegistering = false

    fun registerRoom(room: Room, hostName: String) {
        val nm = nsdManager ?: return
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "${room.name}|${room.id.take(8)}"
            serviceType = SERVICE_TYPE
            port = room.port
            setAttribute("roomName", room.name)
            setAttribute("hostName", hostName)
            setAttribute("roomId", room.id.take(8))
        }

        registrationListener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo?, code: Int) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo?, code: Int) {}
            override fun onServiceRegistered(info: NsdServiceInfo?) { isRegistering = true }
            override fun onServiceUnregistered(info: NsdServiceInfo?) { isRegistering = false }
        }

        try {
            nm.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener)
        } catch (e: Exception) { /* NSD unavailable */ }
    }

    fun startDiscovery() {
        val nm = nsdManager ?: return
        if (isDiscovering) return

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                isDiscovering = false
            }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) { isDiscovering = true }
            override fun onDiscoveryStopped(serviceType: String?) { isDiscovering = false }

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                serviceInfo ?: return
                nm.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
                    override fun onServiceResolved(info: NsdServiceInfo?) {
                        info ?: return
                        // Filter to IPv4 only - skip IPv6 addresses
                        val rawIp = info.host?.hostAddress ?: return
                        val ip = if (rawIp.contains(':')) return else rawIp  // skip IPv6
                        val port = info.port
                        val nameParts = info.serviceName?.split("|") ?: listOf(info.serviceName ?: "Room", "")
                        val roomName = nameParts[0]
                        val roomId = nameParts.getOrNull(1) ?: UUID.randomUUID().toString().take(8)

                        val room = Room(
                            id = roomId,
                            name = roomName,
                            hostIp = ip,
                            port = port,
                            participantCount = 1,
                            isReachable = true
                        )
                        roomMap[roomId] = room
                        _discoveredRooms.value = roomMap.values.toList()
                    }
                })
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
                serviceInfo ?: return
                val nameParts = serviceInfo.serviceName?.split("|") ?: return
                val roomId = nameParts.getOrNull(1) ?: return
                roomMap.remove(roomId)
                _discoveredRooms.value = roomMap.values.toList()
            }
        }

        try {
            nm.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) { /* NSD unavailable */ }
    }

    fun stopDiscovery() {
        val nm = nsdManager ?: return
        if (isDiscovering) {
            try { nm.stopServiceDiscovery(discoveryListener) } catch (e: Exception) {}
        }
    }

    fun unregister() {
        val nm = nsdManager ?: return
        registrationListener?.let {
            try { nm.unregisterService(it) } catch (e: Exception) {}
        }
        registrationListener = null
    }

    fun clearRooms() {
        roomMap.clear()
        _discoveredRooms.value = emptyList()
    }

    /** Force-remove a room by its short ID (e.g. after host network failure detected by client) */
    fun removeRoom(roomShortId: String) {
        val removed = roomMap.remove(roomShortId)
        if (removed != null) _discoveredRooms.value = roomMap.values.toList()
    }
}
