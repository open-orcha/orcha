package io.openorcha.mobile.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

/** What the phone uses now to reach other computers. [Unknown]: the app could not find out. */
internal enum class PhoneNetwork {
    None, Local, Mobile, Vpn, Unknown;

    companion object {
        /** The network that a new connection of this app gets. */
        fun now(context: Context): PhoneNetwork = runCatching {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val active = manager.activeNetwork ?: return None
            val can = manager.getNetworkCapabilities(active) ?: return Unknown
            when {
                // First: a VPN also names the network under it.
                can.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Vpn
                can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || can.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Local
                can.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Mobile
                else -> Unknown
            }
        }.getOrDefault(Unknown)
    }
}

/** Why the phone got no answer from an address: [what] happened, and what the person can do about it. */
internal class NoConnection(val what: String, val steps: List<String>) {
    override fun toString() = (listOf(what) + steps).joinToString(" ")

    companion object {
        /** [address] is `host:port`, as the person sees it on the computer. */
        fun of(error: Throwable, address: String, network: PhoneNetwork, android: Int = Build.VERSION.SDK_INT): NoConnection {
            val causes = generateSequence(error) { it.cause }.take(12).toList()
            val number = causes.firstNotNullOfOrNull { (it as? ErrnoException)?.errno }
            fun says(text: String) = causes.any { text in it.message.orEmpty() }
            val refused = number == OsConstants.ECONNREFUSED || says("ECONNREFUSED") || says("Connection refused")
            val local = isLocalAddress(address)
            return when {
                refused -> NoConnection(
                    "The computer at $address refused the connection.",
                    listOf(
                        "Is the port right? The computer shows it next to the code.",
                        "Is Embodent open on the computer, with phone access on?",
                    ),
                )
                // Before None: Android shows no network to an app that it blocks.
                number == OsConstants.EPERM || number == OsConstants.EACCES || says("EPERM") || says("EACCES") -> NoConnection(
                    "Android did not let the app connect to $address.",
                    listOf(
                        "Is a VPN on? Turn it off on the phone.",
                        "In the Android settings for Embodent, allow network access.",
                    ),
                )
                network == PhoneNetwork.None -> NoConnection(
                    "This phone has no network, so it could not call $address.",
                    listOf("Turn off airplane mode if it is on.", "Connect the phone to the same Wi-Fi as the computer."),
                )
                network == PhoneNetwork.Mobile && local -> NoConnection(
                    // Not "no Wi-Fi": Android also takes mobile data when the Wi-Fi has no internet.
                    "This phone uses mobile data now, so it could not reach $address.",
                    listOf("Connect the phone to the same Wi-Fi as the computer.", "If Wi-Fi is on, turn off mobile data."),
                )
                causes.any { it is UnknownHostException } -> NoConnection(
                    "This phone found no computer with the name in $address.",
                    listOf("Is the address right? The computer shows it next to the code."),
                )
                // The connection never opened, or it opened and nobody spoke.
                causes.any { it is InterruptedIOException || it is ConnectException || it is NoRouteToHostException } || says("ETIMEDOUT") || says("EHOSTUNREACH") || says("ENETUNREACH") ->
                    NoConnection("$address did not answer in time.", late(network, local, isVpnAddress(address), android))
                else -> NoConnection(
                    "The connection to $address stopped before the pairing was done.",
                    listOf("Try again. If it stops again, restart Embodent on the computer."),
                )
            }
        }

        private fun late(network: PhoneNetwork, local: Boolean, vpn: Boolean, android: Int) = listOfNotNull(
            "A VPN is on. Turn it off on the phone, or allow local network access in the VPN app.".takeIf { network == PhoneNetwork.Vpn && local },
            "This is a VPN address. Is the VPN on at the phone, and is it the same VPN as on the computer?".takeIf { vpn },
            "Is the phone on the same Wi-Fi as the computer? A guest Wi-Fi can keep them apart.".takeIf { local },
            "Is the computer awake?",
            // Android 17 can keep an app from the local network, and a blocked connection then ends as a time-out.
            "Does Android show \"Nearby devices\" in the permissions of Embodent? Then allow it.".takeIf { local && android >= 37 },
            "Is the address right? The computer shows it next to the code.",
        )

        /** An address that only a phone near the computer can reach. */
        fun isLocalAddress(address: String): Boolean = host(address).endsWith(".local") || numbers(address)?.let { (a, b) ->
            a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254
        } == true

        /** 100.64.0.0/10: a VPN like Tailscale or Meshnet gives its devices these addresses. */
        fun isVpnAddress(address: String): Boolean = numbers(address)?.let { (a, b) -> a == 100 && b in 64..127 } == true

        private fun host(address: String) = address.substringBeforeLast(':').removeSurrounding("[", "]").lowercase()

        /** The four numbers of an IPv4 address, or null. */
        private fun numbers(address: String): List<Int>? =
            host(address).split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }.takeIf { it.size == 4 }
    }
}

/** The line for the phone's log: the address, and the classes and messages of the error. The person can type [code] in any field, so all of it is cleaned. */
internal fun pairingLogLine(address: String, error: Throwable, code: String): String {
    val causes = generateSequence(error) { it.cause }.take(6).joinToString(" <- ") { "${it.javaClass.name}: ${it.message}" }
    return "pairing with $address failed: $causes".withoutCode(code)
}

private fun String.withoutCode(code: String): String {
    // The person can type a code with a dash, a space or small letters.
    val anyForm = code.map { Regex.escape(it.toString()) }.joinToString("[\\s-]*")
    return if (code.isEmpty()) this else replace(Regex(anyForm, RegexOption.IGNORE_CASE), "[code]")
}
