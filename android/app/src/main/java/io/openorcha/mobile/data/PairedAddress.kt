package io.openorcha.mobile.data

import java.net.URI

/**
 * The address of a project that was paired with a code: `https://<project id>@host:port`.
 *
 * One computer can hold several projects behind one address, each with its own key. The project id
 * in front tells the network client whose key and certificate a call needs ([PairedLinks]). It is
 * taken out before the call leaves the phone, and [shown] takes it out for the screen.
 */
internal object PairedAddress {
    private val PROJECT = Regex("[A-Za-z0-9-]{1,64}")
    private const val EXAMPLE = "192.168.1.20:9004"

    /** [address] (`https://host:port`, see [parse]) as the address of [projectId]. */
    fun of(projectId: String, address: String): String {
        require(PROJECT.matches(projectId)) { "The computer named a project in a form that this app can't use." }
        return "https://$projectId@" + shown(address).removePrefix("https://")
    }

    /** The project that this URL belongs to, or null for every other URL. */
    fun projectOf(url: String): String? = runCatching { URI(url.trim()) }.getOrNull()
        ?.takeIf { it.scheme.equals("https", ignoreCase = true) }?.userInfo?.takeIf(PROJECT::matches)

    /** [url] without the project id, for the screen. */
    fun shown(url: String): String = url.replace(MARK, "://")

    /** An error text can hold the address of the call: takes the project id out of it. */
    private val MARK = Regex("://[A-Za-z0-9-]{1,64}@")

    /**
     * A typed or scanned address as `https://host:port`. A project that is paired with a code has no
     * other form, so `http://` is refused and never changed into something else.
     */
    fun parse(raw: String): String {
        val typed = raw.trim()
        if (typed.isEmpty() || typed.any(Char::isWhitespace)) invalid()
        val scheme = typed.substringBefore("://", "").lowercase()
        if (scheme == "http" || scheme == "ws") {
            throw IllegalArgumentException("Pairing with a code needs a secure address. Leave out http:// and enter the address as the computer shows it, for example $EXAMPLE.")
        }
        if (scheme.isNotEmpty() && scheme != "https") invalid()
        val uri = runCatching { URI(if (scheme.isEmpty()) "https://$typed" else typed) }.getOrNull() ?: invalid()
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: invalid()
        if (uri.userInfo != null || uri.query != null || uri.fragment != null || uri.path.orEmpty().trim('/').isNotEmpty()) invalid()
        if (host == "localhost" || host == "127.0.0.1" || host == "[::1]") {
            throw IllegalArgumentException("Use your computer's Wi-Fi address instead of localhost. Localhost points at the phone.")
        }
        if (uri.port !in 1..65535) {
            throw IllegalArgumentException("The address needs its port too, for example $EXAMPLE. The computer shows both.")
        }
        return "https://$host:${uri.port}"
    }

    private fun invalid(): Nothing =
        throw IllegalArgumentException("Enter the address as the computer shows it, for example $EXAMPLE.")
}
