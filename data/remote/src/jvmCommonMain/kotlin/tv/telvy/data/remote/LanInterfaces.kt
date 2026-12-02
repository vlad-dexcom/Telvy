package tv.telvy.data.remote

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/** Marks the loopback-only test entry points (§3.10): production code cannot select loopback without opting in. */
@RequiresOptIn(
    message = "Loopback LAN interfaces are for tests only (remote-control spec §3.10).",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS, AnnotationTarget.CONSTRUCTOR)
public annotation class LoopbackForTestsOnly

/** Facts about one network interface, as read from [NetworkInterface] (or synthesized by tests). */
@Suppress("LongParameterList")
internal class InterfaceInfo(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val isVirtual: Boolean,
    val isPointToPoint: Boolean,
    val supportsMulticast: Boolean,
    val addresses: List<Pair<InetAddress, Int>>,
    val nif: NetworkInterface? = null,
)

/** A selected LAN IPv4 address with its prefix length and interface. */
internal class LanAddress(val address: Inet4Address, val prefix: Int, val nif: NetworkInterface?) {
    private val network = address.toInt() and mask(prefix)

    fun contains(other: InetAddress): Boolean =
        other is Inet4Address && (other.toInt() and mask(prefix)) == network

    override fun toString(): String = "LanAddress(***)"

    private companion object {
        fun mask(prefix: Int): Int = if (prefix == 0) 0 else -1 shl (Int.SIZE_BITS - prefix)
    }
}

internal fun Inet4Address.toInt(): Int =
    address.fold(0) { acc, b -> (acc shl Byte.SIZE_BITS) or (b.toInt() and LanInterfaces.BYTE_MASK) }

/**
 * Interface selection (§3.6): up, not loopback, not virtual, not point-to-point (VPN `tun`/`ppp`/`utun`/`wg`
 * excluded), multicast-capable, with a private IPv4 address (`10/8`, `172.16/12`, `192.168/16`) and a prefix of
 * 8..30. Link-local, CGNAT, public and IPv6 addresses are never eligible. At most [MAX_ADDRESSES] addresses.
 */
public class LanInterfaces internal constructor(
    private val source: () -> List<InterfaceInfo>,
    private val loopbackOnly: Boolean,
) {
    public constructor() : this(::systemInterfaces, loopbackOnly = false)

    internal fun select(): List<LanAddress> = try {
        source().filter(::eligibleInterface).flatMap { info ->
            info.addresses.mapNotNull { (address, prefix) ->
                (address as? Inet4Address)?.takeIf { eligibleAddress(it, prefix) }
                    ?.let { LanAddress(it, prefix, info.nif) }
            }
        }.take(MAX_ADDRESSES)
    } catch (_: SocketException) {
        emptyList()
    }

    private fun eligibleInterface(info: InterfaceInfo): Boolean {
        val usable = info.isUp && !info.isVirtual && !info.isPointToPoint && info.supportsMulticast
        val vpn = VpnNames.any { info.name.lowercase().startsWith(it) }
        return usable && !vpn && info.isLoopback == loopbackOnly
    }

    private fun eligibleAddress(address: Inet4Address, prefix: Int): Boolean {
        if (prefix !in MIN_PREFIX..MAX_PREFIX) return false
        val b = address.address.map { it.toInt() and BYTE_MASK }
        return if (loopbackOnly) {
            b[0] == LOOPBACK_FIRST
        } else {
            val ten = b[0] == TEN
            val block172 = b[0] == ONE_SEVENTY_TWO && b[1] in PRIVATE_172
            val block192 = b[0] == ONE_NINETY_TWO && b[1] == ONE_SIXTY_EIGHT
            ten || block172 || block192
        }
    }

    public companion object {
        internal const val MAX_ADDRESSES: Int = 4
        private const val MIN_PREFIX = 8
        private const val MAX_PREFIX = 30
        private const val TEN = 10
        private const val ONE_SEVENTY_TWO = 172
        private val PRIVATE_172 = 16..31
        private const val ONE_NINETY_TWO = 192
        private const val ONE_SIXTY_EIGHT = 168
        private const val LOOPBACK_FIRST = 127
        internal const val BYTE_MASK = 0xFF
        private val VpnNames = listOf("tun", "utun", "wg", "ppp", "tap", "ipsec")

        /** Tests only: selects the loopback interface's 127/8 address instead of LAN addresses. */
        @LoopbackForTestsOnly
        public fun loopbackForTests(): LanInterfaces = LanInterfaces(::systemInterfaces, loopbackOnly = true)

        internal fun forTests(interfaces: List<InterfaceInfo>): LanInterfaces = LanInterfaces({ interfaces }, false)
    }
}

internal fun systemInterfaces(): List<InterfaceInfo> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map(::describe)

private fun describe(nif: NetworkInterface): InterfaceInfo = InterfaceInfo(
    name = nif.name,
    isUp = nif.isUp,
    isLoopback = nif.isLoopback,
    isVirtual = nif.isVirtual,
    isPointToPoint = nif.isPointToPoint,
    supportsMulticast = nif.supportsMulticast(),
    addresses = nif.interfaceAddresses.mapNotNull { ia ->
        ia.address?.let { it to ia.networkPrefixLength.toInt() }
    },
    nif = nif,
)
