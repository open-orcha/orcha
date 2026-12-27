package io.openorcha.mobile.data

import android.app.Application
import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Each way to get no answer says its own thing, with the address that the app tried. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NoConnectionTest {
    private val at = "192.168.86.35:9004"

    /** The error of a phone: OkHttp's text, the socket's text, the number of the system. */
    private fun phoneError(name: String, number: Int) = ConnectException("Failed to connect to /$at").apply {
        initCause(ConnectException("failed to connect to /192.168.86.35 (port 9004) after 10000ms: isConnected failed: $name").apply {
            initCause(ErrnoException("isConnected failed", number))
        })
    }
    private val refused = phoneError("ECONNREFUSED (Connection refused)", OsConstants.ECONNREFUSED)
    private val late = SocketTimeoutException("failed to connect to /192.168.86.35 (port 9004) from /192.168.86.40 (port 40000) after 10000ms")
    private val unreachable = phoneError("ENETUNREACH (Network is unreachable)", OsConstants.ENETUNREACH)

    private val vpnAddress = "100.101.102.103:9004"

    private fun why(error: Throwable, network: PhoneNetwork = PhoneNetwork.Local, address: String = at) = NoConnection.of(error, address, network)

    @Test fun eachCauseHasItsOwnTextWithTheAddress() {
        val texts = mapOf(
            "refused the connection" to why(refused),
            "did not answer in time" to why(late),
            "has no network" to why(unreachable, PhoneNetwork.None),
            "uses mobile data now" to why(late, PhoneNetwork.Mobile),
            "found no computer with the name" to why(UnknownHostException("Unable to resolve host"), address = "my-mac.local:9004"),
            "Android did not let the app connect" to why(phoneError("EPERM (Operation not permitted)", OsConstants.EPERM)),
            "stopped before the pairing was done" to why(IOException("unexpected end of stream")),
        )
        for ((text, why) in texts) {
            assertTrue(text in why.what, "$text: ${why.what}")
            assertTrue(":9004" in why.what, why.what)
            assertTrue(why.steps.isNotEmpty(), text)
        }
        assertEquals(texts.size, texts.values.map { it.what }.toSet().size)
    }

    @Test fun aComputerThatRefusesIsReachableWhateverTheNetwork() {
        for (network in PhoneNetwork.entries) assertTrue("refused" in why(refused, network).what, "$network")
    }

    @Test fun aVpnIsNamedOnlyWhenItCanBeInTheWay() {
        assertTrue("VPN" in why(late, PhoneNetwork.Vpn).steps.first())
        assertFalse("VPN" in why(late).toString())
        // The address of a VPN: turning the VPN off would not help.
        assertFalse("Turn it off" in why(late, PhoneNetwork.Vpn, vpnAddress).toString())
    }

    @Test fun aBlockedAppIsNotToldThatThePhoneHasNoNetwork() {
        for (number in listOf(OsConstants.EPERM, OsConstants.EACCES)) for (network in PhoneNetwork.entries) {
            val why = why(phoneError("not permitted", number), network)
            assertEquals("Android did not let the app connect to $at.", why.what, "$network")
            assertFalse("airplane" in why.toString(), "$network")
        }
    }

    @Test fun mobileDataIsNamedAndCanBeTurnedOff() {
        val why = why(late, PhoneNetwork.Mobile)
        assertEquals("This phone uses mobile data now, so it could not reach $at.", why.what)
        assertTrue("If Wi-Fi is on, turn off mobile data." in why.steps, "${why.steps}")
        assertFalse("not on Wi-Fi" in why.toString()) // the Wi-Fi can be on, without internet
    }

    @Test fun aLateVpnAddressAsksForTheVpnOfThePhone() {
        for (network in listOf(PhoneNetwork.Local, PhoneNetwork.Mobile, PhoneNetwork.Vpn, PhoneNetwork.Unknown)) {
            val why = why(late, network, vpnAddress)
            assertTrue("did not answer" in why.what, why.what)
            assertTrue("Is the VPN on at the phone" in why.steps.first(), "$network: ${why.steps}")
        }
    }

    @Test fun aLateLocalAddressWithoutAVpnNamesNoVpn() {
        assertTrue("did not answer" in why(late).what)
        assertFalse("VPN" in why(late).toString())
    }

    @Test fun android17NamesTheLocalNetworkPermission() {
        fun late(address: String, android: Int) = NoConnection.of(late, address, PhoneNetwork.Local, android).toString()
        assertTrue("Nearby devices" in late(at, 37))
        assertFalse("Nearby devices" in late(at, 36))
        assertFalse("Nearby devices" in late("embodent.example.com:443", 37))
    }

    @Test fun mobileDataIsNoReasonForAnAddressOnTheInternet() {
        assertTrue("did not answer" in why(late, PhoneNetwork.Mobile, "embodent.example.com:443").what)
        assertTrue("did not answer" in why(NoRouteToHostException("No route to host")).what)
    }

    @Test fun localAddresses() {
        for (local in listOf(at, "10.0.2.2:1", "172.16.0.1:1", "172.31.9.9:1", "169.254.1.1:1", "my-mac.local:1")) assertTrue(NoConnection.isLocalAddress(local), local)
        for (other in listOf("100.64.0.1:1", "172.32.0.1:1", "8.8.8.8:1", "10.example.com:1", "192.168.1.999:1")) assertFalse(NoConnection.isLocalAddress(other), other)
    }

    @Test fun vpnAddresses() {
        for (vpn in listOf("100.64.0.0:1", "100.127.255.255:1", vpnAddress)) assertTrue(NoConnection.isVpnAddress(vpn), vpn)
        for (other in listOf(at, "100.63.255.255:1", "100.128.0.1:1", "100.64.example.com:1", "100.64.0:1", "[::1]:1")) assertFalse(NoConnection.isVpnAddress(other), other)
    }

    @Test fun theLogHasTheErrorButNeverTheCode() {
        val error = IOException("sent abcd-2345", IOException("ABCD2345", ConnectException("ECONNREFUSED")))
        val text = pairingLogLine(at, error, "ABCD2345")
        assertEquals("pairing with $at failed: java.io.IOException: sent [code] <- java.io.IOException: [code] <- java.net.ConnectException: ECONNREFUSED", text)
    }

    @Test fun aCodeTypedAsTheHostNameIsNotInTheLogLine() {
        for (typed in listOf("wxyz-6789", "WXYZ6789")) {
            val at = "$typed:9004"
            val line = pairingLogLine(at, UnknownHostException("Unable to resolve host \"$typed\""), "WXYZ6789")
            assertEquals("pairing with [code]:9004 failed: java.net.UnknownHostException: Unable to resolve host \"[code]\"", line)
        }
    }

    // ---- real connections (the app refuses the name localhost and 127.0.0.1)

    private val here = "[0:0:0:0:0:0:0:1]"
    private fun shown(port: Int) = PairedAddress.shown("https://$here:$port").removePrefix("https://")

    private fun pairAt(port: Int, network: PhoneNetwork): PairingException = runBlocking {
        ShadowLog.clear()
        val offer = PairingOffer.read("https://$here:$port", "WXYZ-6789")!!
        assertFailsWith<PairingException> { PhonePairing({ network }) { 0L }.pair(offer, "Phone", "") }
    }

    private fun loggedLine(): String {
        val lines = ShadowLog.getLogs().map { "${it.msg} ${it.throwable?.stackTraceToString().orEmpty()}" }
        assertTrue(lines.none { "WXYZ" in it || "6789" in it }, "the code is in the log")
        return assertNotNull(lines.singleOrNull { "pairing with " in it }, "$lines")
    }

    @Test fun aClosedPort() {
        val port = ServerSocket(0, 5, InetAddress.getByName("::1")).use { it.localPort }
        val error = pairAt(port, PhoneNetwork.Local)
        assertEquals("The computer at ${shown(port)} refused the connection.", error.connection?.what)
        assertTrue("ConnectException" in loggedLine())
    }

    @Test fun aComputerThatSaysNothing() = ServerSocket(0, 5, InetAddress.getByName("::1")).use { silent ->
        val error = pairAt(silent.localPort, PhoneNetwork.Local)
        assertEquals("${shown(silent.localPort)} did not answer in time.", error.connection?.what)
        assertTrue("SocketTimeoutException" in loggedLine())
    }
}
