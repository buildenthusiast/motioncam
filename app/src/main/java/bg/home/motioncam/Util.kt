package bg.home.motioncam

import java.net.Inet4Address
import java.net.NetworkInterface

object Json {
    fun str(s: String?): String {
        if (s == null) return "null"
        val b = StringBuilder(s.length + 2)
        b.append('"')
        for (c in s) {
            when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c == '\n' -> b.append("\\n")
                c == '\r' -> b.append("\\r")
                c == '\t' -> b.append("\\t")
                c < ' ' -> b.append(String.format("\\u%04x", c.code))
                else -> b.append(c)
            }
        }
        b.append('"')
        return b.toString()
    }
}

object Net {
    /** IP адресът на телефона в домашната мрежа (Wi-Fi). */
    fun localIp(): String? {
        return try {
            val all = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
            val sorted = all.sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (ni in sorted) {
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) return a.hostAddress
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }
}
