package dev.jbrio.lightcar.car

import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Finds an Android Auto head unit (or wireless adapter) on the phone's own
 * network by probing TCP port 5277.
 *
 * The Light SDK does not expose mDNS or Wi-Fi details, but plain sockets are
 * allowed, so the phone's /24 subnets can be probed directly.
 */
object HeadUnitScanner {

    /** Site-local IPv4 addresses of this device, e.g. 192.168.4.90. */
    fun localIPv4Addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    } catch (_: Exception) {
        emptyList()
    }

    /** All 254 hosts of each /24 containing one of [addresses]. */
    fun candidateHosts(addresses: List<String> = localIPv4Addresses()): List<String> =
        addresses.mapNotNull { address ->
            val parts = address.split(".")
            if (parts.size == 4) parts.take(3) else null
        }.distinct().flatMap { prefix ->
            (1..254).map { last -> "${prefix.joinToString(".")}.$last" }
        }

    /** The usual head-unit address on a phone's subnet: the gateway, x.x.x.1. */
    fun suggestedHost(addresses: List<String> = localIPv4Addresses()): String? =
        addresses.firstOrNull()?.subnet()?.plus(".1")

    /**
     * The address to prefill: a saved host only while it is on the phone's
     * current subnet, otherwise the current gateway. This stops a saved
     * address from an old Wi-Fi being dialed after joining the car's network.
     */
    fun preferredHost(
        savedHost: String?,
        localAddress: String?,
        fallback: String = "192.168.43.1",
    ): String {
        val saved = savedHost?.trim()?.takeIf { it.isNotEmpty() }
        val local = localAddress?.trim()?.takeIf { it.isNotEmpty() }
        val subnet = local?.subnet()
        val suggested = local?.let { suggestedHost(listOf(it)) }
        return when {
            saved != null && (subnet == null || saved.subnet() == subnet) -> saved
            suggested != null -> suggested
            saved != null -> saved
            else -> fallback
        }
    }

    private fun String.subnet(): String? =
        split(".").takeIf { it.size == 4 }?.take(3)?.joinToString(".")

    suspend fun scan(
        port: Int = AaTransport.DEFAULT_PORT,
        timeoutMs: Int = 300,
        concurrency: Int = 48,
    ): List<String> = scanHosts(candidateHosts(), port, timeoutMs, concurrency)

    internal suspend fun scanHosts(
        hosts: List<String>,
        port: Int = AaTransport.DEFAULT_PORT,
        timeoutMs: Int = 300,
        concurrency: Int = 48,
    ): List<String> = coroutineScope {
        val found = mutableListOf<String>()
        hosts.chunked(concurrency.coerceAtLeast(1)).forEach { batch ->
            val results = batch.map { host ->
                async(Dispatchers.IO) { if (canConnect(host, port, timeoutMs)) host else null }
            }.awaitAll()
            results.filterNotNull().forEach { host -> if (host !in found) found += host }
        }
        found.sorted()
    }

    private fun canConnect(host: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (_: Exception) {
        false
    }
}
