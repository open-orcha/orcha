package io.openorcha.mobile.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import io.openorcha.mobile.Certificate
import io.openorcha.mobile.PairingDesk
import io.openorcha.mobile.Reply
import io.openorcha.mobile.SmallServer
import io.openorcha.mobile.TestBox
import io.openorcha.mobile.TestComputer
import io.openorcha.mobile.data.BearerTokens
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.PairProblem
import io.openorcha.mobile.data.PairedAddress
import io.openorcha.mobile.data.PairedLinks
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.ui.screens.ManualConnectScreen
import io.openorcha.mobile.ui.screens.PairAgainScreen
import io.openorcha.mobile.ui.theme.OrchaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class PairingScreens(override val scope: CoroutineScope, override val store: ContainerStore) :
    ContainerNavigationActions, AgentAndWorkspaceHumanActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(OrchaUiState(containers = store.load()))
    override val api = OrchaApiClient()
    override val json = Json { ignoreUnknownKeys = true }
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override fun startPolling() = Unit
    override fun cancelRunStream() = Unit
    val state get() = _uiState.value

    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override fun refreshSelectedTask() = error("unused")
    override fun refreshAgentDetail() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun openTask(taskId: String) = error("unused")
}

/** What the person sees and does while a phone is paired, over real connections. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp")
class PhonePairingActionsTest {
    @get:Rule val rule = createComposeRule()
    private val certificate = Certificate()
    private val computer = TestComputer(certificate)
    private val desk = PairingDesk(certificate)
    private val box = TestBox()
    private val store = ContainerStore(RuntimeEnvironment.getApplication(), box)
    private val typed get() = computer.address

    @Before fun setUp() {
        PairedLinks.open(store)
        computer.answer = ::portal
    }

    @After fun tearDown() {
        computer.close()
        BearerTokens.clear()
    }

    @Volatile private var desks = listOf(desk)
    private fun portal(call: io.openorcha.mobile.Call): Reply {
        if (call.path.startsWith("/api/pair/device")) return Reply(200, """{"removed":true}""")
        if (call.path.startsWith("/api/pair/")) return desks.last().answer(call)
        val mine = desks.firstOrNull { call.bearer in it.keys } ?: return Reply(401, """{"detail":{"reason":"not_paired","message":"x"}}""")
        if (!call.path.startsWith("/api/containers/${mine.projectId}")) return Reply(403, """{"detail":{"reason":"other_project"}}""")
        return Reply(200, """{"container":{"id":"${mine.projectId}","name":"${mine.projectName}"},"agents":[{"id":"33333333-3333-4333-8333-333333333330","alias":"Kedar","kind":"human"}]}""")
    }

    private suspend fun until(what: String, done: () -> Boolean) = try {
        withTimeout(20_000) { while (!done()) delay(10) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Never happened: $what", e)
    }

    private suspend fun CoroutineScope.paired(): PairingScreens = PairingScreens(this, store).also { vm ->
        vm.connectManual(typed, code = "abcd-2345")
        until("open") { vm.state.snapshot != null }
    }

    @Test fun aTypedCodeOpensTheProject() = runBlocking<Unit> {
        // The same project, saved before without a code
        store.save(listOf(StoredContainer(desk.projectId, "My garden", "http://10.0.0.9:8004", lastOpenedAt = 5, remoteBaseUrl = "http://ts:8004", accessToken = "old")))
        val vm = paired()
        val saved = vm.state.selectedContainer!!
        assertEquals(PairedAddress.of(desk.projectId, typed), saved.baseUrl)
        assertEquals(listOf<Any?>("My garden", null, null, "Kedar", certificate.fingerprint), listOf(saved.displayName, saved.remoteBaseUrl, saved.accessToken, saved.humanAlias, saved.pairing?.fingerprint))
        assertEquals(AppRoute.Workspace, vm.state.route)
        assertNull(vm.state.connectDraft)
    }

    @Test fun aWrongCodeSaysHowManyTriesAreLeft() = runBlocking<Unit> {
        val vm = PairingScreens(this, store)
        vm.connectManual(typed, code = "ABCD-2346")
        until("an error") { vm.state.connectError != null }
        assertTrue("4 tries left" in vm.state.connectError!!, vm.state.connectError)
        assertTrue(store.load().isEmpty() && !vm.state.connecting)
        val calls = computer.calls.size
        vm.connectManual("http://10.0.0.9:9004", code = "ABCD-2345")
        assertTrue("secure address" in vm.state.connectError!!)
        vm.connectManual(typed, code = "ABCD")
        assertTrue("8 letters" in vm.state.connectError!!)
        assertEquals(calls, computer.calls.size)
    }

    @Test fun theScannerStaysUntilThereIsAnAnswer() = runBlocking<Unit> {
        val vm = PairingScreens(this, store)
        val hold = java.util.concurrent.CountDownLatch(1)
        computer.answer = { call -> hold.await(); portal(call) }
        vm.showScanner()
        val code = desk.qr(typed).replace(Regex("\"code\":\"[^\"]*\""), "\"code\":\"WXYZ2345\"")
        vm.connectScanned(code)
        until("asked") { computer.calls.isNotEmpty() }
        assertEquals(AppRoute.Scanner to true, vm.state.route to vm.state.connecting)
        hold.countDown()
        until("an answer") { !vm.state.connecting }
        assertEquals(listOf<Any?>(AppRoute.AddContainer, code), listOf(vm.state.route, vm.state.connectDraft))
        assertTrue("The code is not right." in vm.state.connectError!!, vm.state.connectError)

        vm.showContainers()
        vm.showAddContainer()
        assertNull(vm.state.connectDraft, "a new project starts with an empty form")
        vm.showScanner()
        vm.connectScanned(desk.qr(typed))
        until("open") { vm.state.route == AppRoute.Workspace && vm.state.snapshot != null }
        assertNull(vm.state.connectDraft)
    }

    @Test fun theRefreshOfTheOpenProjectDoesNotTouchTheMessageOfTheForm() = runBlocking<Unit> {
        val vm = paired()
        vm.pairAgain(desk.projectId, scan = false)
        vm.connectManual(vm.state.connectDraft!!, code = "WXYZ-2345")
        until("an error") { vm.state.connectError != null }
        val message = vm.state.connectError
        vm.loadSelected(rereadPages = false)!!.join() // the project answers
        assertEquals(message, vm.state.connectError)
        computer.answer = { Reply(500, "{}") }
        vm.loadSelected(rereadPages = false)!!.join() // and now it does not
        assertTrue(vm.state.error != null && vm.state.error != message, vm.state.error)
        assertEquals(message, vm.state.connectError)
    }

    @Test fun pairingAgainEndsTheEarlierKey() = runBlocking<Unit> {
        val vm = paired()
        val first = vm.state.selectedContainer!!.pairing!!.deviceId
        vm.connectScanned(desk.qr(typed))
        until("a second key") { desk.keys.size == 2 && store.pairedProject(desk.projectId)!!.key == desk.keys[1] }
        assertEquals(listOf("", first), desk.replaced)
    }

    @Test fun anotherComputerForTheProjectNeedsAYes() = runBlocking<Unit> {
        val vm = paired()
        val other = Certificate()
        val otherDesk = PairingDesk(other, projectId = desk.projectId)
        computer.certificate = other
        desks = desks + otherDesk
        for (yes in listOf(false, true)) {
            vm.connectScanned(otherDesk.qr(typed, other.fingerprint))
            until("the question") { vm.state.computerChange != null }
            assertEquals("Garden", vm.state.computerChange!!.projectName)
            assertEquals(certificate.fingerprint, store.load().single().pairing!!.fingerprint, "nothing is saved before the answer")
            computer.calls.clear()
            assertEquals(AppRoute.Scanner, vm.state.route, "the question comes over the scanner")
            vm.answerComputerChange(yes)
            if (!yes) {
                assertEquals(AppRoute.Containers, vm.state.route)
                until("the computer forgets the new key") { computer.calls.any { it.method == "DELETE" && it.bearer == otherDesk.keys.last() } }
                assertEquals(desk.keys.last(), store.pairedProject(desk.projectId)!!.key)
            }
        }
        assertEquals(other.fingerprint, store.load().single().pairing!!.fingerprint)
        assertEquals(otherDesk.keys.last(), store.pairedProject(desk.projectId)!!.key)
    }

    @Test fun anOlderCodeOrAPlainAddressDoesNotReplaceThePairing() = runBlocking<Unit> {
        val vm = paired()
        val saved = store.load().single()
        val calls = computer.calls.size
        vm.connectScanned("""{"v":1,"kind":"orcha-pair","baseUrl":"http://10.0.0.9:8004","containerId":"${desk.projectId}"}""")
        until("refused") { vm.state.connectError?.contains("paired with a code") == true }
        vm.connectManual(typed.removePrefix("https://"))
        until("refused") { vm.state.connectError?.contains("paired with a code") == true && !vm.state.connecting }
        assertEquals(calls, computer.calls.size)

        // A plain server that lists the project too: only its other project is added.
        val plain = SmallServer()
        val shed = UUID.randomUUID().toString()
        plain.answers["/api/containers"] = """{"containers":[{"id":"${desk.projectId}","name":"Garden"},{"id":"$shed","name":"Shed"}]}"""
        plain.answers["/api/containers/$shed"] = """{"container":{"id":"$shed","name":"Shed"}}"""
        vm.connectManual(plain.base)
        until("the other project") { vm.state.selectedContainer?.id == shed }
        assertEquals(saved.copy(lastOpenedAt = 0), store.load().first { it.id == desk.projectId }.copy(lastOpenedAt = 0))
        assertTrue(plain.calls.all { it.second == null }, "no key goes there")
        plain.close()
    }

    @Test fun aRemovedPhoneStopsCallingUntilTheNextPairing() = runBlocking<Unit> {
        val vm = paired()
        val key = desk.keys.single()
        desk.keys.clear()
        computer.calls.clear()
        repeat(3) { vm.pollSelected(); delay(50) }
        vm.probeContainers()
        until("stopped") { PairedLinks.problems.value[desk.projectId] == PairProblem.NotAccepted && vm.state.containerHealth[desk.projectId]?.state == "pair" }
        val sent = computer.calls.size
        repeat(3) { vm.pollSelected(); vm.probeContainers(); delay(50) }
        until("quiet") { !vm.state.loading }
        assertEquals(sent, computer.calls.size, "no automatic call after the 401")
        assertEquals(key, store.pairedProject(desk.projectId)!!.key)

        vm.tryPairedAgain(desk.projectId)
        until("one more call") { computer.calls.size == sent + 1 && PairedLinks.problems.value.isNotEmpty() }
        vm.pairAgain(desk.projectId, scan = false)
        assertEquals(listOf(AppRoute.AddContainer, typed.removePrefix("https://")), listOf(vm.state.route, vm.state.connectDraft))
        vm.connectManual(vm.state.connectDraft!!, code = desk.code)
        until("paired again") { PairedLinks.problems.value.isEmpty() && vm.state.route == AppRoute.Workspace }
    }

    @Test fun removingAProjectTellsTheComputer() = runBlocking<Unit> {
        var vm = paired()
        computer.calls.clear()
        vm.forgetContainer(desk.projectId)
        assertTrue(vm.state.containers.isEmpty() && store.load().isEmpty())
        until("told") { computer.calls.any { it.method == "DELETE" && it.path == "/api/pair/device" && it.bearer == desk.keys.last() } }
        assertNull(vm.state.toast)

        vm = paired()
        computer.close()
        PairedLinks.of(desk.projectId)!!.client.connectionPool.evictAll()
        vm.forgetContainer(desk.projectId)
        assertTrue(store.load().isEmpty())
        until("a hint") { vm.state.removeOnComputer == listOf("Garden") }
        vm.removeOnComputerSeen()
        assertTrue(vm.state.removeOnComputer.isEmpty())
    }

    @Test fun aSecondAddressIsEncryptedToo() = runBlocking<Unit> {
        val vm = paired()
        vm.setRemoteUrl(desk.projectId, "https://my-mac.tailnet.ts.net:9004")
        assertEquals(PairedAddress.of(desk.projectId, "https://my-mac.tailnet.ts.net:9004"), vm.state.selectedContainer!!.remoteBaseUrl)
        assertEquals(setOf(typed, "https://my-mac.tailnet.ts.net:9004"), PairedLinks.of(desk.projectId)!!.project.addresses)
    }

    // ---- screens

    @Test fun thePairAgainScreenHasNoWayToAcceptAnotherComputer() {
        val taps = mutableListOf<String>()
        rule.setContent {
            OrchaTheme {
                PairAgainScreen(PairProblem.OtherCertificate, "Garden", { taps += "back" }, { taps += "scan" }, { taps += "enter" }, { taps += "again" })
            }
        }
        rule.onNodeWithText("Pair this phone again").assertIsDisplayed()
        rule.onNodeWithText("This phone sent nothing to it.", substring = true).assertExists()
        val buttons = rule.onAllNodes(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().size
        assertEquals(4, buttons)
        for (text in listOf("Scan the new code", "Type the address and code", "Try again")) rule.onNodeWithText(text).performScrollTo().performClick()
        assertEquals(listOf("scan", "enter", "again"), taps)
    }

    @Test fun theFormSendsTheAddressAndTheCode() {
        val sent = mutableListOf<List<String>>()
        rule.setContent {
            OrchaTheme { ManualConnectScreen(OrchaUiState(connectDraft = "10.0.0.2:9004"), {}, {}, { sent += listOf(it) }, onPair = { a, c -> sent += listOf(a, c) }) }
        }
        rule.onNodeWithText("Connect").performScrollTo().performClick()
        rule.onAllNodes(hasSetTextAction())[1].performTextReplacement("ABCD-2345")
        rule.onNodeWithText("Connect").performClick()
        assertEquals(listOf(listOf("10.0.0.2:9004"), listOf("10.0.0.2:9004", "ABCD-2345")), sent)
    }
}
