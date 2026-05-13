package com.sharewave.app.utils

import android.content.Context
import android.net.wifi.WifiManager
import android.text.format.Formatter
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

object NetworkUtils {

    fun getLocalIpAddress(context: Context): String {
        try {
            // Try network interfaces - prioritize WiFi interfaces
            val interfaces = NetworkInterface.getNetworkInterfaces()
            val list = interfaces?.toList() ?: emptyList()
            
            // First pass: look for WiFi/connection-related interfaces
            val wifiPatterns = listOf("wlan", "eth", "ap", "tiwlan")
            for (intf in list) {
                val name = intf.name.lowercase()
                // Check if this is a WiFi-related interface
                if (wifiPatterns.any { name.contains(it) } && intf.isUp && !intf.isLoopback) {
                    val addrs = intf.inetAddresses.toList()
                    for (addr in addrs) {
                        if (addr.isLoopbackAddress) continue
                        val ip = addr.hostAddress ?: continue
                        if (ip.indexOf(':') < 0) { // IPv4 only
                            // Check if it's a private IP (192.168.x.x, 10.x.x.x, 172.16-31.x.x)
                            if (isPrivateIp(ip)) return ip
                        }
                    }
                }
            }
            
            // Second pass: any non-loopback IPv4 address
            for (intf in list) {
                if (intf.isLoopback || !intf.isUp) continue
                val addrs = intf.inetAddresses.toList()
                for (addr in addrs) {
                    if (addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (ip.indexOf(':') < 0) { // IPv4 only
                        if (isPrivateIp(ip)) return ip
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        try {
            // Fallback: WifiManager
            val wifiManager = context.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            val ip = wifiManager.connectionInfo.ipAddress
            if (ip != 0) {
                return String.format(
                    "%d.%d.%d.%d",
                    ip and 0xff,
                    ip shr 8 and 0xff,
                    ip shr 16 and 0xff,
                    ip shr 24 and 0xff
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return "0.0.0.0"
    }

    private fun isPrivateIp(ip: String): Boolean {
        return try {
            val parts = ip.split(".")
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            
            // 10.0.0.0/8
            if (octets[0] == 10) return true
            // 172.16.0.0/12
            if (octets[0] == 172 && octets[1] in 16..31) return true
            // 192.168.0.0/16
            if (octets[0] == 192 && octets[1] == 168) return true
            // 127.0.0.0/8 (loopback)
            if (octets[0] == 127) return false
            // 169.254.0.0/16 (link-local)
            if (octets[0] == 169 && octets[1] == 254) return true
            
            false
        } catch (e: Exception) {
            false
        }
    }

    fun isValidIp(ip: String): Boolean {
        return try {
            val parts = ip.split(".")
            parts.size == 4 && parts.all { it.toInt() in 0..255 }
        } catch (e: Exception) {
            false
        }
    }

    fun generateRoomPort(): Int {
        return (49152..65535).random()
    }

    fun isHostReachable(host: String, timeout: Int = 2000): Boolean {
        return try {
            InetAddress.getByName(host).isReachable(timeout)
        } catch (e: Exception) {
            false
        }
    }
}
