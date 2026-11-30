package com.wisight.adauto.dns

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.RequiresApi
import dnsengine.Resolver
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

internal class NetworkResolver(context: Context) : Resolver {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun exchange(query: ByteArray): ByteArray {
        // The helper UID is outside our per-app VPN. Resolve against its current default
        // network on every query so Wi-Fi/mobile handovers do not pin a dead upstream.
        val network = connectivity.activeNetwork ?: throw IOException("Network unavailable")
        if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            throw IOException("No underlying network")
        }
        if (Build.VERSION.SDK_INT >= 29) return systemQuery(network, query)
        val servers = connectivity.getLinkProperties(network)?.dnsServers.orEmpty()
        for (server in servers.take(3)) {
            try {
                return classicQuery(network, server, query)
            } catch (_: IOException) {
                // Try the next DNS server advertised by this network.
            }
        }
        throw IOException("DNS unavailable")
    }

    @RequiresApi(29)
    private fun systemQuery(network: Network, query: ByteArray): ByteArray {
        val result = CompletableFuture<ByteArray>()
        val cancel = CancellationSignal()
        DnsResolver.getInstance().rawQuery(network, query, 0, directExecutor, cancel,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    if (answer.size < 12) {
                        result.completeExceptionally(IOException("Incomplete DNS reply"))
                    } else {
                        // The platform owns the upstream transaction ID.
                        answer[0] = query[0]
                        answer[1] = query[1]
                        result.complete(answer)
                    }
                }
                override fun onError(error: DnsResolver.DnsException) {
                    result.completeExceptionally(error)
                }
            })
        try {
            return result.get(5, TimeUnit.SECONDS)
        } finally {
            cancel.cancel()
        }
    }

    private fun classicQuery(network: Network, server: InetAddress, query: ByteArray): ByteArray {
        val endpoint = InetSocketAddress(server, 53)
        if (query.size <= 1232) {
            DatagramSocket().use { socket ->
                network.bindSocket(socket)
                socket.soTimeout = 2000
                socket.connect(endpoint)
                socket.send(DatagramPacket(query, query.size))
                val packet = DatagramPacket(ByteArray(65535), 65535)
                socket.receive(packet)
                if (packet.length < 12 || packet.data[0] != query[0] || packet.data[1] != query[1]) {
                    throw IOException("Unexpected DNS reply")
                }
                if (packet.data[2].toInt() and 2 == 0) return packet.data.copyOf(packet.length)
            }
        }
        return network.socketFactory.createSocket().use { socket ->
            socket.connect(endpoint, 2000)
            socket.soTimeout = 2500
            DataOutputStream(socket.getOutputStream()).apply { writeShort(query.size); write(query); flush() }
            val input = DataInputStream(socket.getInputStream())
            ByteArray(input.readUnsignedShort()).also(input::readFully)
        }
    }

    companion object {
        private val directExecutor = Executor { it.run() }
    }
}
