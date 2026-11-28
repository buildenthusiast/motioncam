package bg.home.motioncam

import android.os.Build
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * Програмата за Windows праща "MOTIONCAM?" до всички в мрежата (UDP broadcast),
 * а телефонът отговаря с "MOTIONCAM <порт> <име>". Така не трябва да се пише IP адрес.
 */
class Discovery(private val port: Int, private val httpPort: Int) {
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    fun start() {
        thread = Thread({ run() }, "discovery").apply { isDaemon = true; start() }
    }

    private fun run() {
        try {
            val s = DatagramSocket(null)
            s.reuseAddress = true
            s.broadcast = true
            s.bind(InetSocketAddress(port))
            socket = s
            val buf = ByteArray(256)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                val msg = String(p.data, 0, p.length, Charsets.UTF_8).trim()
                if (msg.startsWith("MOTIONCAM?")) {
                    val reply = "MOTIONCAM $httpPort ${Build.MANUFACTURER} ${Build.MODEL}".toByteArray(Charsets.UTF_8)
                    s.send(DatagramPacket(reply, reply.size, p.address, p.port))
                }
            }
        } catch (e: Exception) {
            if (socket?.isClosed != true) Log.w("Discovery", "UDP", e)
        }
    }

    fun stop() {
        try { socket?.close() } catch (_: Exception) {}
    }
}
