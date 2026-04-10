package com.phonecam.app.server

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MjpegServer(port: Int = DEFAULT_PORT) : NanoHTTPD(port) {

    companion object {
        const val DEFAULT_PORT = 8080
        private const val BOUNDARY = "phonecam_frame"
    }

    private val latestFrame = AtomicReference<ByteArray?>(null)
    private val clients = CopyOnWriteArrayList<ClientStream>()

    @Volatile var pairingCode: String = ""
    @Volatile var pcToken: String = ""

    val clientCount: Int get() = clients.count { !it.closed }
    val isStreaming: Boolean get() = isAlive

    fun pushFrame(jpegData: ByteArray) {
        latestFrame.set(jpegData)
        val iterator = clients.iterator()
        while (iterator.hasNext()) {
            val client = iterator.next()
            if (client.closed) {
                clients.remove(client)
            } else {
                client.sendFrame(jpegData)
            }
        }
    }

    override fun serve(session: IHTTPSession): Response {
        return when (session.uri) {
            "/video" -> serveMjpeg()
            "/snapshot" -> serveSnapshot()
            "/ping" -> servePing()
            else -> serveHomePage(session)
        }
    }

    private fun servePing(): Response {
        val tokenField = if (pcToken.isNotEmpty()) ""","pc_token":"$pcToken"""" else ""
        val json = """{"code":"$pairingCode","name":"LensCast","version":"1.0.0"$tokenField}"""
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json",
            json
        ).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Cache-Control", "no-cache")
        }
    }

    private fun serveMjpeg(): Response {
        val client = ClientStream()
        clients.add(client)
        return newChunkedResponse(
            Response.Status.OK,
            "multipart/x-mixed-replace; boundary=$BOUNDARY",
            client.inputStream
        ).apply {
            addHeader("Cache-Control", "no-cache, no-store, must-revalidate")
            addHeader("Pragma", "no-cache")
            addHeader("Access-Control-Allow-Origin", "*")
        }
    }

    private fun serveSnapshot(): Response {
        val frame = latestFrame.get()
            ?: return newFixedLengthResponse(
                Response.Status.SERVICE_UNAVAILABLE,
                MIME_PLAINTEXT,
                "No frame available yet"
            )
        return newFixedLengthResponse(
            Response.Status.OK,
            "image/jpeg",
            ByteArrayInputStream(frame),
            frame.size.toLong()
        ).apply {
            addHeader("Cache-Control", "no-cache")
            addHeader("Access-Control-Allow-Origin", "*")
        }
    }

    private fun serveHomePage(@Suppress("UNUSED_PARAMETER") session: IHTTPSession): Response {
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>LensCast</title>
                <style>
                    *{margin:0;padding:0;box-sizing:border-box}
                    body{background:#0a0a0a;color:#fff;font-family:-apple-system,BlinkMacSystemFont,sans-serif;
                         display:flex;flex-direction:column;align-items:center;justify-content:center;min-height:100vh}
                    h1{font-size:1.4rem;margin-bottom:1rem;color:#4fc3f7}
                    img{max-width:100%;border-radius:8px;box-shadow:0 4px 24px rgba(0,0,0,.5)}
                    .info{margin-top:1rem;color:#666;font-size:.85rem}
                    a{color:#4fc3f7}
                </style>
            </head>
            <body>
                <h1>LensCast</h1>
                <img src="/video" alt="Camera Stream"/>
                <p class="info">
                    Stream: <a href="/video">/video</a> &middot;
                    Snapshot: <a href="/snapshot">/snapshot</a>
                </p>
            </body>
            </html>
        """.trimIndent()
        return newFixedLengthResponse(Response.Status.OK, "text/html", html)
    }

    override fun stop() {
        clients.forEach { it.close() }
        clients.clear()
        super.stop()
    }

    inner class ClientStream {
        private val frameQueue = LinkedBlockingQueue<ByteArray>(2)
        @Volatile var closed = false

        val inputStream: InputStream = object : InputStream() {
            private var current: ByteArray? = null
            private var offset = 0

            override fun read(): Int {
                val buf = nextBuffer() ?: return -1
                return buf[offset++].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val buf = nextBuffer() ?: return -1
                val remaining = buf.size - offset
                val count = minOf(len, remaining)
                System.arraycopy(buf, offset, b, off, count)
                offset += count
                return count
            }

            private fun nextBuffer(): ByteArray? {
                val cur = current
                if (cur != null && offset < cur.size) return cur
                while (!closed) {
                    val frame = frameQueue.poll(1, TimeUnit.SECONDS)
                    if (frame != null) {
                        current = frame
                        offset = 0
                        return frame
                    }
                }
                return null
            }

            override fun available(): Int {
                val cur = current ?: return 0
                return maxOf(0, cur.size - offset)
            }

            override fun close() {
                this@ClientStream.close()
            }
        }

        fun sendFrame(jpegData: ByteArray) {
            if (closed) return
            val header = "--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpegData.size}\r\n\r\n"
            val headerBytes = header.toByteArray()
            val trailer = "\r\n".toByteArray()
            val frame = ByteArray(headerBytes.size + jpegData.size + trailer.size)
            System.arraycopy(headerBytes, 0, frame, 0, headerBytes.size)
            System.arraycopy(jpegData, 0, frame, headerBytes.size, jpegData.size)
            System.arraycopy(trailer, 0, frame, headerBytes.size + jpegData.size, trailer.size)
            while (!frameQueue.offer(frame)) {
                frameQueue.poll()
            }
        }

        fun close() {
            closed = true
            frameQueue.clear()
        }
    }
}
