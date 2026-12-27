package io.openorcha.mobile.data

import io.openorcha.mobile.TestBox
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContainerStoreTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = app.getSharedPreferences("orcha_containers", 0)
    private val box = TestBox()
    private val store = ContainerStore(app, box)
    private fun text() = prefs.getString("containers", "")!!

    @Test fun theTokenOfAnOlderAppMovesIntoItsEncryptedEntry() {
        prefs.edit().putString("containers", """[{"id":"c1","displayName":"Cloud","baseUrl":"https://a.example","accessToken":"cloud-token"}]""").commit()
        box.broken = true
        assertEquals("cloud-token", store.load().single().accessToken)
        assertTrue("cloud-token" in text(), "not lost while the phone can't encrypt")
        box.broken = false
        assertEquals("cloud-token", store.load().single().accessToken)
        assertFalse("cloud-token" in prefs.all.toString())
        assertEquals("cloud-token", ContainerStore(app, box).load().single().accessToken)

        store.rename("c1", "New name")
        assertEquals("cloud-token", store.load().single().accessToken)
        store.setAccessToken("c1", "next-token")
        assertEquals("next-token", store.load().single().accessToken)
        store.setAccessToken("c1", null)
        assertEquals(setOf("containers"), prefs.all.keys)
        store.setAccessToken("c1", "last")
        store.remove("c1")
        assertEquals(setOf("containers"), prefs.all.keys)
    }

    @Test fun aNewTokenIsNeverSavedWithoutEncryption() {
        box.broken = true
        store.save(listOf(StoredContainer("c1", "Cloud", "https://a.example", accessToken = "cloud-token")))
        assertFalse("cloud-token" in prefs.all.toString())
    }

    /** The file with the keys stays on this phone: not in a backup, not on the next phone. */
    @Test fun theFileWithTheKeysIsInNoBackup() {
        val rule = """<exclude domain="sharedpref" path="orcha_containers.xml" />"""
        fun count(name: String) = File("src/main/res/xml/$name.xml").readText().split(rule).size - 1
        assertEquals(1, count("backup_rules"))
        assertEquals(2, count("data_extraction_rules"))
    }
}
