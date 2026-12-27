package io.openorcha.mobile.ui

import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.PersonSource
import io.openorcha.mobile.data.StoredContainer
import io.openorcha.mobile.domain.PairedPerson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class PairingActions(override val scope: CoroutineScope, projects: List<StoredContainer>) :
    ContainerNavigationActions, OrchaViewModelSupport {
    override val _uiState = MutableStateFlow(OrchaUiState(containers = projects))
    val saved = projects.associateBy { it.id }.toMutableMap()

    override fun persistContainer(container: StoredContainer): List<StoredContainer> {
        saved[container.id] = container
        return saved.values.toList()
    }
    override val api = OrchaApiClient()
    override val json = Json { ignoreUnknownKeys = true }
    override fun startPolling() = Unit
    var refreshes = 0
    override fun refreshSelected() { refreshes++ }
    override fun cancelRunStream() = Unit
    override fun friendlyConnectionError(err: Throwable?): String = err?.message ?: "failed"

    // unused OrchaViewModelAccess surface
    override val store: ContainerStore get() = error("unused")
    override var pollingJob: Job? = null
    override var runStreamJob: Job? = null
    override var replyWatchJob: Job? = null
    override val deviceAuthSession: DeviceAuthSession get() = error("unused")
    override fun refreshSelectedTask() = error("unused")
    override fun refreshAgentDetail() = error("unused")
    override fun refreshConversation() = error("unused")
    override suspend fun refreshConversationQuiet(agentId: String) = error("unused")
    override fun cancelReplyWatch() = error("unused")
    override fun refreshRunLog() = error("unused")
    override fun openTask(taskId: String) = error("unused")
}

/** Pairing and the projects list against a real socket: what one scanned code saves for every project. */
class PairingPersonTest {
    private fun human(id: String, name: String) = """{"id":"$id","alias":"$name","kind":"human"}"""
    private val answers = mapOf(
        "/api/containers" to """{"containers":[{"id":"alpha","name":"Alpha"},{"id":"beta","name":"Beta"},{"id":"delta","name":"Delta"}]}""",
        "/api/containers/alpha" to """{"container":{"id":"alpha","name":"Alpha"},"agents":[${human("ke-alpha", "Kedar")},${human("op-alpha", "operator")}]}""",
        "/api/containers/delta" to """{"container":{"id":"delta","name":"Delta"},"agents":[${human("op-delta", "operator")}]}""",
        "/api/containers/beta" to """{"container":{"id":"beta","name":"Beta"},"agents":[${human("op", "operator")},${human("ke", "Kedar")}],
            "requests":[{"id":"r1","status":"open","target_id":"ke","payload":"for Kedar"},{"id":"r2","status":"open","target_id":"op","payload":"for operator"}]}""",
    )

    /** 0.0.0.0 = this computer; pairing refuses the name localhost and 127.0.0.1. */
    private fun onServer(block: suspend CoroutineScope.(url: String) -> Unit) {
        val server = ServerSocket(0)
        val serving = thread {
            runCatching {
                while (true) server.accept().use { socket ->
                    val path = socket.getInputStream().bufferedReader().readLine().split(" ")[1].substringBefore("?")
                    val body = answers.getValue(path).toByteArray()
                    socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body,
                    )
                }
            }
        }
        try {
            runBlocking(Dispatchers.Default) { block("http://0.0.0.0:${server.localPort}") }
        } finally {
            server.close(); serving.join(2_000)
        }
    }

    private fun code(url: String, project: String, person: String) =
        """{"kind":"orcha-pair","baseUrl":"$url","containerId":"$project","humanAgentId":"$person"}"""

    @Test fun oneCodeGivesTheNameToEveryProjectAndTheListCountsTheirRequests() = onServer { url ->
        val vm = PairingActions(this, emptyList())
        assertTrue(vm.connectWithToken(code(url, "alpha", "ke-alpha"), null), vm._uiState.value.connectError)
        assertEquals("ke-alpha", vm.saved["alpha"]?.humanAgentId)
        assertEquals("Kedar", vm.saved["beta"]?.humanAlias)
        assertEquals(null, vm.saved["beta"]?.humanAgentId)

        // Beta was never opened: its card still counts Kedar's request, and not operator's.
        vm.probeContainers()
        withTimeout(10_000) { while (vm._uiState.value.containerHealth["beta"]?.state != "polling") delay(20) }
        assertEquals(1, vm._uiState.value.containerHealth["beta"]?.needsYou)
    }

    @Test fun aNewCodeForOneProjectLeavesTheScannedPersonOfAnotherAlone() = onServer { url ->
        val vm = PairingActions(this, emptyList())
        vm.connectWithToken(code(url, "beta", "op"), null)
        vm.connectWithToken(code(url, "alpha", "ke-alpha"), null)
        assertEquals("op", vm.saved["beta"]?.humanAgentId)
        assertEquals(PersonSource.Confirmed, vm.saved["beta"]?.personSource)
    }

    @Test fun theProjectsOwnCodeCorrectsAnOldGuess() = onServer { url ->
        val old = StoredContainer("beta", "Beta", url, humanAgentId = "op", humanAlias = "operator")
        val vm = PairingActions(this, listOf(old))
        vm.connectWithToken(code(url, "beta", "ke"), null)
        assertEquals("ke" to "Kedar", vm.saved["beta"]?.humanAgentId to vm.saved["beta"]?.humanAlias)
    }

    /** The person the project opens as now. */
    private suspend fun PairingActions.opensAs(url: String, project: String): String? =
        PairedPerson.withPerson(saved.getValue(project), api.getSnapshot(url, project), saved.values.toList()).humanAgentId

    @Test fun aCodeOfAnotherProjectKeepsTheNameOfAProjectThatWasNotOpened() = onServer { url ->
        val vm = PairingActions(this, emptyList())
        vm.connectWithToken(code(url, "alpha", "ke-alpha"), null)
        vm.connectWithToken(code(url, "delta", "op-delta"), null)
        assertEquals("Kedar", vm.saved["beta"]?.humanAlias)
        assertEquals("ke", vm.opensAs(url, "beta"))
    }

    @Test fun aCodeOfAnotherProjectKeepsThePersonThatWasFoundByName() = onServer { url ->
        val alpha = StoredContainer("alpha", "Alpha", url, humanAgentId = "ke-alpha", humanAlias = "Kedar") // an older app
        val beta = StoredContainer("beta", "Beta", url, humanAgentId = "ke", humanAlias = "Kedar", personSource = PersonSource.NameMatch)
        val vm = PairingActions(this, listOf(alpha, beta))
        vm.connectWithToken(code(url, "delta", "op-delta"), null)
        assertEquals("ke", vm.opensAs(url, "beta"))
        assertEquals(beta, vm.saved["beta"]?.copy(lastOpenedAt = beta.lastOpenedAt))
    }

    /** Opens the project as the app does (the person is saved), and says whom the card offers. */
    private suspend fun PairingActions.openAndAsk(url: String, project: String): Pair<String?, List<String>> {
        val snapshot = api.getSnapshot(url, project)
        val opened = PairedPerson.withPerson(saved.getValue(project), snapshot, saved.values.toList())
        _uiState.value = _uiState.value.copy(containers = persistContainer(opened))
        return opened.humanAgentId to PairedPerson.toConfirm(opened, snapshot, saved.values.toList()).map { it.alias }
    }

    @Test fun twoNamesFromTwoCodesAskInTheProjectThatTookTheFirstName() = onServer { url ->
        val vm = PairingActions(this, emptyList())
        vm.connectWithToken(code(url, "delta", "op-delta"), null)
        assertEquals("op" to emptyList<String>(), vm.openAndAsk(url, "beta"))
        vm.connectWithToken(code(url, "alpha", "ke-alpha"), null)
        assertEquals("op" to listOf("Kedar"), vm.openAndAsk(url, "beta"))
    }

    @Test fun aCodeOfAnotherProjectDoesNotEndTheQuestionAboutAnOldGuess() = onServer { url ->
        // An older app saved all three: its guess in Beta was the first human.
        val vm = PairingActions(
            this,
            listOf(
                StoredContainer("alpha", "Alpha", url, humanAgentId = "ke-alpha", humanAlias = "Kedar"),
                StoredContainer("beta", "Beta", url, humanAgentId = "op", humanAlias = "operator"),
                StoredContainer("delta", "Delta", url, humanAgentId = "op-delta", humanAlias = "operator"),
            ),
        )
        assertEquals("op" to listOf("Kedar"), vm.openAndAsk(url, "beta"))
        vm.connectWithToken(code(url, "delta", "op-delta"), null)
        assertEquals("op" to listOf("Kedar"), vm.openAndAsk(url, "beta"))
    }

    @Test fun aCorrectedCodeCorrectsTheProjectsThatTookItsName() = onServer { url ->
        val vm = PairingActions(this, emptyList())
        vm.connectWithToken(code(url, "alpha", "op-alpha"), null)
        assertEquals("op", vm.opensAs(url, "beta"))
        vm.saved["beta"] = vm.saved.getValue("beta").copy(humanAgentId = "op", personSource = PersonSource.NameMatch)
        vm._uiState.value = vm._uiState.value.copy(containers = vm.saved.values.toList())
        vm.connectWithToken(code(url, "alpha", "ke-alpha"), null)
        assertEquals("ke", vm.opensAs(url, "beta"))
        assertEquals("Kedar", vm.saved["delta"]?.humanAlias)
    }

    @Test fun anAddressTypedAgainKeepsThePerson() = onServer { url ->
        val vm = PairingActions(this, emptyList())
        vm.connectWithToken(code(url, "alpha", "ke-alpha"), null)
        vm.connectWithToken(url, null)
        assertEquals("ke-alpha" to PersonSource.Confirmed, vm.saved["alpha"]?.humanAgentId to vm.saved["alpha"]?.personSource)
    }

    @Test fun answeringTheQuestionSavesThePerson() = onServer { url ->
        val old = StoredContainer("beta", "Beta", url, humanAgentId = "op", humanAlias = "operator")
        val vm = PairingActions(this, listOf(old))
        vm.openContainer("beta")
        val before = vm.refreshes
        vm.confirmPerson(vm.api.getSnapshot(url, "beta").agents.first { it.alias == "Kedar" })
        assertEquals("ke", vm._uiState.value.selectedContainer?.humanAgentId)
        assertEquals(before + 1, vm.refreshes)
        assertEquals(PersonSource.Confirmed, vm.saved["beta"]?.personSource)
    }
}
