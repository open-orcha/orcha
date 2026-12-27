package io.openorcha.mobile.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The app's own code against the shared test vectors of docs/phone-pairing-protocol.md. */
class PairingCryptoTest {
    private val file = Json.parseToJsonElement(File("../../tests/data/phone_pairing_vectors.json").readText()).jsonObject
    private val vectors = file.getValue("vectors").jsonArray.map { it.jsonObject }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.bytes(name: String) = PairingCrypto.bytes32(text(name))!!

    @Test fun everyVectorMatches() {
        assertEquals(PairingCrypto.VERSION, file.getValue("protocol").jsonPrimitive.int)
        assertTrue(vectors.size >= 2)
        for (v in vectors) {
            assertEquals(v.text("code"), PairingCrypto.code(v.text("typed")))
            val key = PairingCrypto.key(v.text("code"), v.bytes("server_nonce"), v.bytes("client_nonce"), v.bytes("fingerprint"), v.getValue("iterations").jsonPrimitive.int)
            assertEquals(v.text("expected_K"), PairingCrypto.b64u(key))
            assertEquals(v.text("expected_phone_proof"), PairingCrypto.phoneProof(key, v.text("session"), v.text("label"), v.text("platform"), v.text("replaces")))
            fun fits(proof: String, phoneKey: String = v.text("key")) =
                PairingCrypto.macProofFits(proof, key, v.text("session"), phoneKey, v.text("device_id"), v.text("container_id"), v.text("human_agent_id"))
            assertTrue(fits(v.text("expected_mac_proof")))
            assertFalse(fits(v.text("expected_mac_proof"), phoneKey = "another"))
            assertFalse(fits(v.text("expected_phone_proof")))
            assertFalse(fits("") || fits("!"))
        }
    }

    @Test fun aSlipInACodeIsFoundBeforeAnyCall() {
        for (slip in listOf("ABCD234", "ABCD23456", "ABCD-234O", "ABCD-2341", "ÄBCD2345", "")) assertNull(PairingCrypto.code(slip), slip)
        assertFailsWith<IllegalArgumentException> { PairingOffer.read("192.168.1.20:9004", "ABCD") }
    }

    @Test fun aTypedAddressWithACodeIsAlwaysEncrypted() {
        assertEquals("https://192.168.1.20:9004", PairingOffer.read(" 192.168.1.20:9004 ", "abcd-2345")!!.address)
        assertEquals("https://my-mac.tail.ts.net:9004", PairingOffer.read("https://My-Mac.tail.ts.net:9004/", "abcd 2345")!!.address)
        for (bad in listOf("http://192.168.1.20:9004", "ws://192.168.1.20:9004", "HTTP://a:1", "192.168.1.20", "localhost:9004", "127.0.0.1:9004", "me@host:9004", "ftp://a:1", "a:1/x?y", "")) {
            assertFailsWith<IllegalArgumentException>(bad) { PairingOffer.read(bad, "ABCD2345") }
        }
        assertNull(PairingOffer.read("192.168.1.20:8004", " "))
    }

    @Test fun onlyACodeOfVersion2IsAPairing() {
        val f = "a".repeat(43)
        fun qr(v: Int = 2, base: String = "https://10.0.0.2:9004", fp: String = f, code: String = "ABCD2345", id: String = "22222222-2222-4222-8222-222222222220") =
            """{"v":$v,"kind":"orcha-pair","baseUrl":"$base","fp":"$fp","code":"$code","containerId":"$id"}"""
        PairingOffer.read(qr(), null)!!.let {
            assertEquals(listOf<String?>("https://10.0.0.2:9004", "ABCD2345", f, "22222222-2222-4222-8222-222222222220"), listOf(it.address, it.code, it.fingerprint, it.projectId))
            assertFalse("ABCD2345" in it.toString())
        }
        assertNull(PairingOffer.read(qr(v = 1), null))
        assertNull(PairingOffer.read("""{"kind":"other","v":2}""", null))
        for (bad in listOf(qr(base = "http://10.0.0.2:9004"), qr(fp = "short"), qr(code = "ABC"), qr(id = "x"))) {
            assertFailsWith<IllegalArgumentException>(bad) { PairingOffer.read(bad, null) }
        }
        assertTrue("too old" in assertFailsWith<IllegalArgumentException> { PairingOffer.read(qr(v = 3), null) }.message!!)
    }

    @Test fun theNameOfThePhoneHasAFormThatTheComputerTakes() {
        assertEquals("Büro 📱", PhonePairing.label(" Büro\n 📱\u0000 ", "Pixel"))
        assertEquals("Pixel 9", PhonePairing.label("\u0007", "Pixel 9"))
        assertEquals("Android phone", PhonePairing.label(null, " "))
        assertEquals("ab", PhonePairing.label("a\uD83Db", null))
        assertEquals(80, PhonePairing.label("📱".repeat(90), null).let { it.codePointCount(0, it.length) })
    }

    @Test fun theProjectInAnAddressIsOnlyForTheApp() {
        val tagged = PairedAddress.of("22222222-2222-4222-8222-222222222220", "https://10.0.0.2:9004")
        assertEquals("22222222-2222-4222-8222-222222222220", PairedAddress.projectOf("$tagged/api/x?a=b@c"))
        assertEquals("https://10.0.0.2:9004", PairedAddress.shown(tagged))
        assertNull(PairedAddress.projectOf("https://10.0.0.2:9004"))
        assertNull(PairedAddress.projectOf(tagged.replace("https", "http")))
        assertEquals(tagged, tagged.endpoint())
    }
}
