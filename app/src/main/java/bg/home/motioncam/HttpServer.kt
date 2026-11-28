package bg.home.motioncam

import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.util.concurrent.Executors

/** Малък уеб сървър: страницата, живото видео (MJPEG), списъкът и самите записи. */
class HttpServer(private val service: CameraService, private val port: Int) {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start() {
        Thread({
            try {
                val s = ServerSocket(port)
                s.reuseAddress = true
                server = s
                while (!s.isClosed) {
                    val c = s.accept()
                    pool.execute { handle(c) }
                }
            } catch (e: Exception) {
                if (server?.isClosed != true) Log.e(TAG, "Сървърът спря", e)
            }
        }, "http").apply { isDaemon = true; start() }
    }

    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>)

    private fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = inp.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return null
        }
    }

    private fun parse(inp: InputStream): Request? {
        val first = readLine(inp) ?: return null
        val parts = first.split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val l = readLine(inp) ?: break
            if (l.isEmpty()) break
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val target = parts[1]
        val q = target.indexOf('?')
        val path = URLDecoder.decode(if (q >= 0) target.substring(0, q) else target, "UTF-8")
        val query = HashMap<String, String>()
        if (q >= 0) {
            for (kv in target.substring(q + 1).split('&')) {
                if (kv.isEmpty()) continue
                val e = kv.indexOf('=')
                val k = URLDecoder.decode(if (e >= 0) kv.substring(0, e) else kv, "UTF-8")
                val v = if (e >= 0) URLDecoder.decode(kv.substring(e + 1), "UTF-8") else ""
                query[k] = v
            }
        }
        return Request(parts[0].uppercase(), path, query, headers)
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 30_000
            sock.tcpNoDelay = true
            val inp = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            val req = parse(inp) ?: return
            route(req, out)
        } catch (_: SocketException) {
        } catch (e: Exception) {
            Log.w(TAG, "Заявка", e)
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    private fun route(r: Request, out: OutputStream) {
        when {
            r.path == "/" || r.path == "/index.html" -> {
                val html = service.assets.open("index.html").use { it.readBytes() }
                send(out, 200, "text/html; charset=utf-8", html)
            }
            r.path == "/stream.mjpg" -> stream(out)
            r.path == "/snapshot.jpg" -> {
                val j = LiveFrame.jpeg
                if (j == null) send(out, 503, "text/plain", "Няма кадър".toByteArray()) else send(out, 200, "image/jpeg", j)
            }
            r.path == "/api/status" -> sendJson(out, service.statusJson())
            r.path == "/api/clips" -> sendJson(out, service.clipsJson())
            r.path == "/api/delete" && r.method == "POST" -> {
                val names = (r.query["name"] ?: "").split(',').filter { it.isNotBlank() }
                var n = 0
                for (name in names) if (service.storage().delete(name)) n++
                sendJson(out, "{\"deleted\":$n}")
            }
            r.path == "/api/settings" && r.method == "POST" -> {
                service.applySettings(r.query)
                sendJson(out, service.statusJson())
            }
            r.path.startsWith("/clips/") -> {
                val name = r.path.removePrefix("/clips/")
                val f = service.storage().resolve(name)
                if (f == null) send(out, 404, "text/plain", "Няма такъв запис".toByteArray())
                else sendFile(out, f, r.headers["range"], r.query.containsKey("download"))
            }
            else -> send(out, 404, "text/plain", "Not found".toByteArray())
        }
    }

    private fun head(out: OutputStream, code: Int, type: String, extra: String = "") {
        val text = when (code) {
            200 -> "OK"; 206 -> "Partial Content"; 404 -> "Not Found"; 416 -> "Range Not Satisfiable"; 503 -> "Service Unavailable"; else -> "Error"
        }
        val h = "HTTP/1.1 $code $text\r\nContent-Type: $type\r\nConnection: close\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\n$extra\r\n"
        out.write(h.toByteArray(Charsets.UTF_8))
    }

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray) {
        head(out, code, type, "Content-Length: ${body.size}\r\n")
        out.write(body)
        out.flush()
    }

    private fun sendJson(out: OutputStream, json: String) = send(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))

    private fun sendFile(out: OutputStream, f: File, range: String?, download: Boolean) {
        val type = if (f.name.endsWith(".mp4")) "video/mp4" else "image/jpeg"
        val len = f.length()
        var start = 0L
        var end = len - 1
        var partial = false
        if (range != null && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(',')
            val a = spec.substringBefore('-').trim()
            val b = spec.substringAfter('-', "").trim()
            if (a.isEmpty() && b.isNotEmpty()) {
                start = maxOf(0, len - b.toLong())
            } else {
                start = a.toLongOrNull() ?: 0
                if (b.isNotEmpty()) end = minOf(len - 1, b.toLong())
            }
            if (start >= len || start > end) {
                head(out, 416, "text/plain", "Content-Range: bytes */$len\r\n")
                return
            }
            partial = true
        }
        val count = end - start + 1
        var extra = "Accept-Ranges: bytes\r\nContent-Length: $count\r\n"
        if (partial) extra += "Content-Range: bytes $start-$end/$len\r\n"
        if (download) extra += "Content-Disposition: attachment; filename=\"${f.name}\"\r\n"
        head(out, if (partial) 206 else 200, type, extra)
        RandomAccessFile(f, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(64 * 1024)
            var left = count
            while (left > 0) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                left -= n
            }
        }
        out.flush()
    }

    private fun stream(out: OutputStream) {
        val boundary = "motioncamframe"
        head(out, 200, "multipart/x-mixed-replace; boundary=$boundary")
        LiveFrame.viewers.incrementAndGet()
        try {
            var seq = -1L
            LiveFrame.jpeg?.let { j ->
                writePart(out, boundary, j)
                seq = LiveFrame.seq
            }
            while (true) {
                val next = LiveFrame.waitNext(seq, 5000) ?: continue
                seq = next.first
                writePart(out, boundary, next.second)
            }
        } finally {
            LiveFrame.viewers.decrementAndGet()
        }
    }

    private fun writePart(out: OutputStream, boundary: String, jpeg: ByteArray) {
        out.write("--$boundary\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray())
        out.write(jpeg)
        out.write("\r\n".toByteArray())
        out.flush()
    }

    companion object {
        private const val TAG = "HttpServer"
    }
}
