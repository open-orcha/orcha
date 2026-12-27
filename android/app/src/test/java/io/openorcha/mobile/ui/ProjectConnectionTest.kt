package io.openorcha.mobile.ui

import io.openorcha.mobile.SmallServer
import io.openorcha.mobile.data.BearerTokens
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Connect, the projects list and disconnect with the real store and the real client. One thread, as in the app. */
private class ConnectionActions(override val scope: CoroutineScope, saved: List<StoredContainer> = emptyList()) :
    ContainerNavigationActions, AgentAndWorkspaceHumanActions, OrchaViewModelSupport {
    override val store = ContainerStore(RuntimeEnvironment.getApplication(), io.openorcha.mobile.TestBox()).apply { save(saved) }
    override val _uiState = MutableStateFlow(OrchaUiState(containers = store.load()))
    override val api = OrchaApiClient()
    override val json = Json { ignoreUnknownKeys = true }
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override fun startPolling() = Unit
    override fun cancelRunStream() = Unit
    override fun refreshSelected() = Unit
    val state get() = _uiState.value

    /** The codes and addresses whose connect has ended, oldest first. */
    val ended = java.util.concurrent.CopyOnWriteArrayList<String>()
    override suspend fun connectWithToken(rawBaseUrl: String, accessToken: String?) =
        super<ContainerNavigationActions>.connectWithToken(rawBaseUrl, accessToken).also { ended += rawBaseUrl }
    val ids get() = state.containers.map { it.id }

    // unused OrchaViewModelAccess surface
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override fun refreshSelectedTask() = error("unused")
    override fun refreshAgentDetail() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun openTask(taskId: String) = error("unused")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProjectConnectionTest {
    private val server = SmallServer()
    private val lan = server.base
    private val noOne = "http://[0:0:0:0:0:0:0:1]:${ServerSocket(0).use { it.localPort }}"

    @After fun tearDown() {
        server.close()
        BearerTokens.clear()
    }

    private fun list(vararg ids: String) = server.list(*ids)

    private fun SmallServer.list(vararg ids: String) {
        answers["/api/containers"] = ids.joinToString(",", """{"containers":[""", "]}") { """{"id":"$it","name":"Name $it"}""" }
        ids.forEach {
            answers["/api/containers/$it"] = """{"container":{"id":"$it","name":"Name $it"},
                "agents":[{"id":"op-$it","alias":"operator","kind":"human"},{"id":"ke-$it","alias":"Kedar","kind":"human"}],
                "requests":[{"id":"r1","status":"open","target_id":"ke-$it","payload":"for Kedar"},{"id":"r2","status":"open","target_id":"op-$it","payload":"for operator"}]}"""
        }
    }

    private fun house(opened: Long = 20, base: String = lan, remote: String? = null, token: String? = null) =
        StoredContainer("house", "My house", base, "ke-house", "Kedar", lastOpenedAt = opened, remoteBaseUrl = remote, accessToken = token)

    private suspend fun until(what: String, done: () -> Boolean) = try {
        withTimeout(15_000) { while (!done()) delay(10) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Never happened: $what", e)
    }

    /** Every read of the projects list has ended. */
    private suspend fun ConnectionActions.settled() = until("all cards have an answer") {
        ids.all { state.containerHealth[it]?.state.let { s -> s != null && s != "probing" } }
    }

    // row 24: new projects appear by themselves

    @Test fun aNewProjectAppearsBelowTheProjectsInUse() = runBlocking<Unit> {
        list("new1", "house", "new2", "garden")
        BearerTokens.set(lan, "pass")
        val vm = ConnectionActions(this, listOf(house(token = "pass", remote = "http://ts:8001"), StoredContainer("garden", "Garden", lan, lastOpenedAt = 10)))
        vm.probeContainers()
        until("4 projects") { vm.ids.size == 4 }
        assertEquals(listOf("house", "garden", "new1", "new2"), vm.ids)
        // The app starts in the first saved project: that must stay the last one the person used.
        assertEquals(vm.ids, vm.store.load().map { it.id })

        val new = vm.state.containers[2]
        assertEquals(StoredContainer("new1", "Name new1", lan, lastOpenedAt = 0, remoteBaseUrl = "http://ts:8001", accessToken = "pass"), new)
        assertEquals("My house", vm.state.containers[0].displayName)
        vm.settled()
        // Its card counts what waits for Kedar, who was found by the name from House.
        assertEquals(1, vm.state.containerHealth["new1"]?.needsYou)
        assertEquals(listOf<Pair<String, String?>>("/api/containers" to "Bearer pass"), server.calls.filter { it.first == "/api/containers" })

        vm.probeContainers()
        vm.settled()
        assertEquals(4, vm.ids.size)
    }

    @Test fun afterAConnectTheAppStartsInThatProject() = runBlocking<Unit> {
        list("p1", "p2", "house", "p3")
        val vm = ConnectionActions(this, listOf(StoredContainer("far", "Far", noOne, lastOpenedAt = 5)))
        vm.connectWithToken("""{"kind":"orcha-pair","baseUrl":"$lan","containerId":"house"}""", null)
        assertEquals(listOf("house", "far", "p1", "p2", "p3"), vm.ids)
        assertEquals(vm.ids, vm.store.load().map { it.id })
    }

    @Test fun aProjectOrServerThatIsGoneStaysInTheList() = runBlocking<Unit> {
        list("other")
        val vm = ConnectionActions(this, listOf(house(), StoredContainer("far", "Far", noOne, lastOpenedAt = 5)))
        vm.probeContainers()
        until("the new project") { "other" in vm.ids }
        vm.settled()
        assertEquals(listOf("house", "far", "other"), vm.ids)
        assertEquals("unreachable", vm.state.containerHealth["far"]?.state)
    }

    @Test fun aServerThatAsksForSignInOrFailsAddsNothing() = runBlocking<Unit> {
        val vm = ConnectionActions(this, listOf(house())) // every path gets a 403
        vm.probeContainers()
        vm.settled()
        assertEquals(listOf("house"), vm.ids)
        assertNull(vm.state.connectError)
    }

    @Test fun aLateAnswerDoesNotBringADisconnectedServerBack() = runBlocking<Unit> {
        list("house", "new1")
        val hold = CountDownLatch(1).also { server.hold = it }
        val vm = ConnectionActions(this, listOf(house()))
        vm.probeContainers()
        until("the server has a call") { server.calls.isNotEmpty() }
        vm.forgetContainer("house")
        hold.countDown()
        until("both answers are read") { server.calls.size == 2 && vm.state.containerHealth["house"]?.state == "polling" }
        repeat(20) { delay(10); yield() }
        assertEquals(emptyList(), vm.ids)
        assertEquals(emptyList(), vm.store.load())
    }

    @Test fun afterADisconnectTheOtherAddressDoesNotBringTheServerBack() = runBlocking<Unit> {
        list("house", "garden")
        // Garden went to the second address, House did not.
        val garden = StoredContainer("garden", "Garden", lan, lastOpenedAt = 10, remoteBaseUrl = noOne)
        val vm = ConnectionActions(this, listOf(house(base = noOne), garden))
        vm.forgetContainer("house")
        vm.probeContainers()
        delay(300)
        assertEquals(emptyList(), vm.ids)
        assertTrue(server.calls.isEmpty())
    }

    @Test fun aNewProjectGetsTheAddressThatItsServerUsesNow() = runBlocking<Unit> {
        list("house", "new1")
        val hold = CountDownLatch(1).also { server.hold = it }
        val vm = ConnectionActions(this, listOf(house(remote = "http://ts:8001")))
        vm.probeContainers()
        until("the server has a call") { server.calls.isNotEmpty() }
        // The open project moved to the second address meanwhile.
        vm._uiState.value = vm.state.copy(containers = vm.persistContainer(house(base = "http://ts:8001", remote = lan)))
        hold.countDown()
        until("the new project") { "new1" in vm.ids }
        assertEquals("http://ts:8001" to lan, vm.state.containers.last().let { it.baseUrl to it.remoteBaseUrl })
    }

    @Test fun aNewProjectGetsTheAddressThatAnswered() = runBlocking<Unit> {
        list("house", "garden", "new1")
        // Garden was used last, on the address that does not answer now; House moved to the one that answers.
        val garden = StoredContainer("garden", "Garden", noOne, "ke-garden", "Kedar", lastOpenedAt = 30, remoteBaseUrl = lan)
        val vm = ConnectionActions(this, listOf(garden, house(base = lan, remote = noOne)))
        vm.probeContainers()
        until("the new project") { "new1" in vm.ids }
        vm.settled()
        assertEquals(lan to noOne, vm.state.containers.first { it.id == "new1" }.let { it.baseUrl to it.remoteBaseUrl })
        assertEquals("polling", vm.state.containerHealth["new1"]?.state, "the card of the new project answers")
    }

    @Test fun aRepairWithoutTheTokenKeepsTheServerSignInAfterARestart() = runBlocking<Unit> {
        for (old in listOf(listOf("house"), listOf("house", "garden"))) {
            BearerTokens.clear()
            BearerTokens.set(lan, "pass")
            list(*(old + "new1").toTypedArray())
            val saved = listOf(house(token = "pass"), StoredContainer("garden", "Garden", lan, lastOpenedAt = 10, accessToken = "pass")).filter { it.id in old }
            val vm = ConnectionActions(this, saved)
            // House's code is scanned again, without a token; New was made after the first pairing.
            assertTrue(vm.connectWithToken("""{"kind":"orcha-pair","baseUrl":"$lan","containerId":"house"}""", null))
            assertEquals((old + "new1").map { it to "pass" }.toSet(), vm.store.load().map { it.id to it.accessToken }.toSet(), "$old")
            // The next app start.
            BearerTokens.seed(vm.store.load())
            assertEquals("pass", BearerTokens.token(lan), "$old")
        }
    }

    // row 17: the checklist after a failed connect

    @Test fun aLateFailureOfTheOldCodeDoesNotShowOverTheNextCode() = runBlocking<Unit> {
        val slow = SmallServer()
        try {
            val holdOld = CountDownLatch(1).also { slow.hold = it }
            val vm = ConnectionActions(this)
            vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"${slow.base}"}""")
            until("the first code is on its way") { slow.calls.isNotEmpty() }
            vm.showScanner()
            holdOld.countDown() // 403: no Embodent there
            until("the first code failed") { !vm.state.connecting }

            list("house")
            val hold = CountDownLatch(1).also { server.hold = it }
            vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"$lan","containerId":"house"}""")
            until("the second code is on its way") { server.calls.isNotEmpty() }
            assertTrue(vm.state.connecting)
            assertNull(vm.state.connectFailure, "the checklist of the first address over the second code")
            hold.countDown()
            until("connected") { vm.state.selectedContainer != null }
            assertNull(vm.state.connectFailure)
        } finally {
            slow.close()
        }
    }


    @Test fun aLateFailureOfTheOldCodeWhileTheNextCodeIsOutDoesNotShow() = runBlocking<Unit> {
        // 403 = no Embodent there (the checklist); 401 = it needs a sign-in (the token panel).
        for (refusal in listOf("403 Forbidden", "401 Unauthorized")) {
            val slow = SmallServer().apply { this.refusal = refusal }
            server.calls.clear()
            try {
                val holdOld = CountDownLatch(1).also { slow.hold = it }
                val vm = ConnectionActions(this)
                vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"${slow.base}"}""")
                until("the first code is on its way") { slow.calls.isNotEmpty() }

                list("house")
                val hold = CountDownLatch(1).also { server.hold = it }
                vm.showScanner()
                vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"$lan","containerId":"house"}""")
                until("the second code is on its way") { server.calls.isNotEmpty() }
                assertTrue(vm.ended.isEmpty(), "two connects are out")
                holdOld.countDown()
                until("the first code ended") { vm.ended.isNotEmpty() }
                assertEquals(listOf("""{"kind":"orcha-pair","baseUrl":"${slow.base}"}"""), vm.ended.toList())
                assertTrue(vm.state.connecting, refusal)
                assertNull(vm.state.connectFailure, "$refusal: the checklist of the first address over the second code")
                assertEquals(false, vm.state.connectNeedsToken, refusal)
                assertTrue(vm.state.connectDraft!!.contains(lan), refusal)
                assertNull(vm.state.connectError, refusal)
                hold.countDown()
                until("connected") { vm.state.selectedContainer != null }
                assertEquals(AppRoute.Workspace, vm.state.route, refusal)
                assertEquals("house", vm.state.selectedContainer?.id)
                assertEquals(false, vm.state.connecting)
                assertNull(vm.state.connectFailure)
                assertEquals(false, vm.state.connectNeedsToken)
            } finally {
                server.hold = null
                slow.close()
            }
        }
    }

    @Test fun aLateSuccessOfTheOldCodeNeverChangesTheScreen() = runBlocking<Unit> {
        // The next code connects first / fails / connects, while the old code is out or after it connected.
        for (order in listOf("next connects, old connects late", "old connects, next fails", "old connects, next connects")) {
            val slow = SmallServer().apply { list("old") }
            val next = SmallServer().apply { if (!order.endsWith("fails")) list("house") }
            try {
                val holdOld = CountDownLatch(1).also { slow.hold = it }
                val vm = ConnectionActions(this, listOf(StoredContainer("far", "Far", noOne, lastOpenedAt = 5)))
                val oldCode = """{"kind":"orcha-pair","baseUrl":"${slow.base}","containerId":"old"}"""
                vm.connectScanned(oldCode)
                until("$order: the old code is on its way") { slow.calls.isNotEmpty() }
                vm.showScanner()
                val holdNext = CountDownLatch(1).also { next.hold = it }
                vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"${next.base}","containerId":"house"}""")
                until("$order: the next code is on its way") { next.calls.isNotEmpty() }
                if (order.startsWith("next")) {
                    holdNext.countDown()
                    until("$order: the next code ended") { vm.ended.size == 1 }
                    holdOld.countDown()
                } else {
                    holdOld.countDown()
                    until("$order: the old code ended") { vm.ended.size == 1 }
                    assertEquals(listOf(oldCode), vm.ended.toList(), order)
                    assertTrue(vm.state.connecting, "$order: the next code is still out")
                    assertNull(vm.state.selectedContainer, "$order: the old project opened while the next code is out")
                    assertEquals(AppRoute.Scanner, vm.state.route, order)
                    holdNext.countDown()
                }
                until("$order: both codes ended") { vm.ended.size == 2 }
                // The old pairing is saved with the rest, but never marked as the one last opened.
                assertTrue("old" in vm.ids, order)
                assertEquals(0, vm.state.containers.first { it.id == "old" }.lastOpenedAt, order)
                if (order.endsWith("fails")) {
                    assertNull(vm.state.selectedContainer, order)
                    assertEquals(next.base, vm.state.connectFailure?.address, "$order: the checklist of the next code")
                    assertEquals(false, vm.state.connecting, order)
                    assertEquals(listOf("far", "old"), vm.store.load().map { it.id }, order)
                } else {
                    assertEquals("house", vm.state.selectedContainer?.id, order)
                    assertEquals(AppRoute.Workspace, vm.state.route, order)
                    assertNull(vm.state.connectFailure, order)
                    // The app starts again in the project of the code scanned last.
                    assertEquals("house", vm.store.load().first().id, order)
                }
            } finally {
                slow.close()
                next.close()
            }
        }
    }

    @Test fun whenTheNextCodeFailsFirstALateOldFailureKeepsItsChecklist() = runBlocking<Unit> {
        val slow = SmallServer()
        try {
            val holdOld = CountDownLatch(1).also { slow.hold = it }
            val vm = ConnectionActions(this)
            vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"${slow.base}"}""")
            until("the first code is on its way") { slow.calls.isNotEmpty() }
            vm.showScanner()
            vm.connectScanned("""{"kind":"orcha-pair","baseUrl":"$noOne"}""")
            until("the second code failed") { vm.state.connectFailure != null }
            assertEquals(noOne, vm.state.connectFailure?.address)
            assertEquals(1, vm.ended.size, "the first connect is out")
            holdOld.countDown()
            until("the first code ended") { vm.ended.size == 2 }
            assertEquals(noOne, vm.state.connectFailure?.address, "the first address over the second code")
            assertEquals(false, vm.state.connecting)
        } finally {
            slow.close()
        }
    }


    @Test fun noAnswerShowsTheChecklistWithTheTypedAddress() = runBlocking<Unit> {
        val vm = ConnectionActions(this)
        assertEquals(false, vm.connectWithToken(" $noOne ", "pass"))
        assertEquals(ConnectFailure(noOne, " $noOne ", "pass"), vm.state.connectFailure)
        // Back shows the form with this text: no technical words.
        assertEquals("Could not reach Embodent at this address. Check the address and that your Embodent is up.", vm.state.connectError)
        assertEquals(false, vm.state.connecting)

        // An error answer (here 403) is no Embodent either.
        assertEquals(false, vm.connectWithToken(lan, null))
        assertEquals(lan, vm.state.connectFailure?.address)

        vm.dismissConnectFailure()
        assertNull(vm.state.connectFailure)
        vm.connectWithToken(noOne, null)
        vm.showAddContainer()
        assertNull(vm.state.connectFailure)
        vm.connectWithToken(noOne, null)
        vm.showScanner()
        assertNull(vm.state.connectFailure)
    }

    @Test fun tryAgainSendsTheScannedCodeAndTheTokenAgain() = runBlocking<Unit> {
        val vm = ConnectionActions(this)
        val code = """{"kind":"orcha-pair","baseUrl":"$lan","containerId":"garden","humanAgentId":"ke-garden"}"""
        vm.connectWithToken(code, "pass") // 403
        assertEquals(ConnectFailure(lan, code, "pass"), vm.state.connectFailure)

        list("house", "garden")
        val hold = CountDownLatch(1).also { server.hold = it }
        server.calls.clear()
        vm.retryConnect()
        until("the second try is on its way") { server.calls.isNotEmpty() }
        assertTrue(vm.state.connecting)
        assertNotNull(vm.state.connectFailure, "the checklist stays while the app tries again")
        hold.countDown()
        until("connected") { vm.state.selectedContainer != null }
        assertEquals("garden" to "ke-garden", vm.state.selectedContainer?.let { it.id to it.humanAgentId })
        assertTrue(server.calls.all { it.second == "Bearer pass" }, "${server.calls}")
        assertNull(vm.state.connectFailure)
    }

    @Test fun aKnownReasonKeepsItsOwnWords() = runBlocking<Unit> {
        val vm = ConnectionActions(this)
        suspend fun reason(draft: String): String? {
            vm.connectWithToken(noOne, null)
            assertNotNull(vm.state.connectFailure)
            vm.connectWithToken(draft, null)
            assertNull(vm.state.connectFailure, draft)
            return vm.state.connectError
        }
        assertEquals("That QR code is not an Embodent pairing code.", reason("""{"kind":"other"}"""))
        list()
        assertEquals("No Embodent container was found at this address.", reason(lan))
        server.answers["/api/containers"] = """{"containers":"?"}"""
        assertTrue(reason(lan)!!.startsWith("This app version couldn't read part of Embodent's reply."), vm.state.connectError)
    }
}
