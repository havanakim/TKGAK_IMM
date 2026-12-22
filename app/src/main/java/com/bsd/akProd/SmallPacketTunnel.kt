package com.bsd.akProd

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A relay on this tablet (127.0.0.1) to the DB server whose server-side connection uses small TCP segments.
 *
 * On some Wi-Fi networks the way to the DB server passes only packets up to 1438 bytes and drops larger ones
 * without telling the tablet (12/22, Wi-Fi "jsak": anything over ~1,360 bytes sent stalled until the connection was
 * reset; receiving worked). jTDS opens its own sockets, so the DB connection goes through this relay instead: its
 * connection to the server is made with TCP_MAXSEG [MSS] set before connecting, which also announces that size to
 * the server, so no packet in either direction exceeds ~1,250 bytes on any network.
 */
object SmallPacketTunnel {
    private const val MSS = 1200
    private const val TCP_MAXSEG = 2 // Linux <netinet/tcp.h>; not in OsConstants.
    private const val CONNECT_TIMEOUT_MS = 10_000
    private val ports = HashMap<String, Int>()

    /** The local port that relays to [host]:[port]; started on first use and kept for the app's life. */
    @Synchronized
    fun localPort(host: String, port: Int): Int = ports.getOrPut("$host:$port") {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(name = "db-relay-$port", isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: continue
                thread(name = "db-relay-conn", isDaemon = true) { relay(client, host, port) }
            }
        }
        server.localPort
    }

    private fun relay(client: Socket, host: String, port: Int) {
        val upstream = Socket()
        try {
            upstream.bind(null) // creates the socket, so its MSS can be set before connecting
            try {
                ParcelFileDescriptor.fromSocket(upstream).use { fd ->
                    Os.setsockoptInt(fd.fileDescriptor, OsConstants.IPPROTO_TCP, TCP_MAXSEG, MSS)
                }
            } catch (e: Exception) {
                CaptureDbLog.write("db relay: MSS not set ${e.javaClass.simpleName}: ${e.message}")
            }
            upstream.tcpNoDelay = true
            client.tcpNoDelay = true
            upstream.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        } catch (e: Exception) {
            CaptureDbLog.write("db relay: connect failed ${e.javaClass.simpleName}: ${e.message}")
            runCatching { upstream.close() }; runCatching { client.close() }
            return
        }
        fun close() { runCatching { upstream.close() }; runCatching { client.close() } }
        thread(name = "db-relay-up", isDaemon = true) { copy(client.getInputStream(), upstream.getOutputStream()); close() }
        copy(upstream.getInputStream(), client.getOutputStream()); close()
    }

    private fun copy(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                to.write(buffer, 0, n); to.flush()
            }
        } catch (_: Exception) {
            // Either side closed; the caller closes both.
        }
    }
}
