package io.openorcha.mobile.ui

import android.os.Build
import android.provider.Settings
import io.openorcha.mobile.data.BearerTokens
import io.openorcha.mobile.data.NewPairing
import io.openorcha.mobile.data.PairedAddress
import io.openorcha.mobile.data.PairedLinks
import io.openorcha.mobile.data.PairedWith
import io.openorcha.mobile.data.PairingException
import io.openorcha.mobile.data.PairingOffer
import io.openorcha.mobile.data.PersonSource
import io.openorcha.mobile.data.PhonePairing
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A finished pairing that waits for the person: it would replace the computer of a saved project. */
class ComputerChange internal constructor(val projectName: String, internal val pairing: NewPairing)

/** Pairs the phone with a one-time code, and pairs it again (docs/phone-pairing-protocol.md). */
internal interface PhonePairingActions : OrchaViewModelAccess {
    fun openContainer(id: String)

    /** Seams for unit tests: the pairing itself, this phone's name, and the save of its result. */
    suspend fun pairWith(offer: PairingOffer, replaces: String): NewPairing =
        PhonePairing(network = store::network).pair(offer, phoneLabel(), replaces)
    fun phoneLabel(): String = PhonePairing.label(
        runCatching { Settings.Global.getString(store.resolver, Settings.Global.DEVICE_NAME) }.getOrNull(), Build.MODEL,
    )
    fun persistPairing(container: StoredContainer, key: String): List<StoredContainer>? = store.savePairing(container, key)

    /** [draft] and [typedCode] are what the person gave, for "Try again". */
    fun pairPhone(offer: PairingOffer, draft: String, typedCode: String?) {
        var attempt = 0
        _uiState.update {
            attempt = it.connectAttempt + 1
            it.copy(
                connectAttempt = attempt, connecting = true, connectError = null, connectNeedsToken = false, computerChange = null,
                connectFailure = it.connectFailure?.takeIf { failure -> failure.draft == draft && failure.code == typedCode },
            )
        }
        fun newest() = _uiState.value.connectAttempt == attempt
        scope.launch {
            val outcome = runCatching { pairWith(offer, deviceIdFor(offer)) }
            val new = outcome.getOrElse { error ->
                if (error !is PairingException) throw error // only a cancelled scope gets here
                if (!newest()) return@launch
                connectEnded {
                    it.copy(
                        connectError = error.message,
                        connectFailure = error.connection?.let { why ->
                            ConnectFailure(offer.address.removePrefix("https://"), draft, null, typedCode, why.what, why.steps)
                        },
                    )
                }
                return@launch
            }
            if (!newest()) return@launch forgetNew(new) // the person started something else meanwhile
            val before = _uiState.value.containers.firstOrNull { it.id == new.projectId }
            if (before?.pairing != null && before.pairing.fingerprint != new.fingerprint) {
                _uiState.update { it.copy(connecting = false, connectFailure = null, computerChange = ComputerChange(before.displayName, new)) }
            } else {
                savePairing(new)
            }
        }
    }

    /** A connect ended and no project opened. After a scan the form opens: it shows why, and what was scanned. */
    fun connectEnded(change: (OrchaUiState) -> OrchaUiState) = _uiState.update {
        change(it).copy(connecting = false, route = if (it.route == AppRoute.Scanner) AppRoute.AddContainer else it.route)
    }

    /** The id of this phone in the project that [offer] is for, so the computer ends its older key. */
    private fun deviceIdFor(offer: PairingOffer): String {
        val paired = _uiState.value.containers.filter { it.pairing != null }
        // A typed code does not name its project: then only an address with one project tells it.
        val project = if (offer.projectId != null) paired.firstOrNull { it.id == offer.projectId }
            else paired.filter { offer.address in it.addresses.map(PairedAddress::shown) }.singleOrNull()
        return project?.pairing?.deviceId.orEmpty()
    }

    /** The answer to "This replaces the computer for <project>". */
    fun answerComputerChange(replace: Boolean) {
        val new = _uiState.value.computerChange?.pairing ?: return
        _uiState.update { it.copy(computerChange = null) }
        if (replace) return savePairing(new)
        forgetNew(new)
        // The scanner has read its code: nothing more to do there.
        _uiState.update { if (it.route == AppRoute.Scanner) it.copy(route = AppRoute.Containers, connectDraft = null) else it }
    }

    private fun forgetNew(new: NewPairing) {
        scope.launch { new.undo() }
    }

    private fun savePairing(new: NewPairing) {
        val before = _uiState.value.containers.firstOrNull { it.id == new.projectId }
        val address = PairedAddress.of(new.projectId, new.address)
        val sameComputer = before?.pairing?.fingerprint == new.fingerprint
        val older = PairedLinks.of(new.projectId).takeIf { sameComputer && before?.pairing?.deviceId != new.replaced }
        val stored = StoredContainer(
            id = new.projectId,
            displayName = before?.displayName ?: new.projectName,
            baseUrl = address,
            humanAgentId = new.humanId,
            humanAlias = new.humanAlias,
            lastOpenedAt = System.currentTimeMillis(),
            // The second address stays only for the same computer, and then it has the paired form too.
            remoteBaseUrl = before?.takeIf { sameComputer }?.let { listOfNotNull(it.remoteBaseUrl, it.baseUrl.takeIf { _ -> it.remoteBaseUrl == address }) }
                ?.firstOrNull { it != address },
            personSource = PersonSource.Confirmed,
            pairing = PairedWith(new.fingerprint, new.deviceId),
        )
        val containers = persistPairing(stored, new.key)
        if (containers == null) {
            forgetNew(new)
            connectEnded { it.copy(connectFailure = null, connectError = "This phone could not store the key safely, so the app saved nothing. Restart the phone, then pair again.") }
            return
        }
        PairedLinks.refresh()
        BearerTokens.seed(containers)
        older?.let { link -> scope.launch { link.forget() } }
        _uiState.update {
            it.copy(
                containers = containers, connecting = false, connectNeedsToken = false, connectDraft = null, connectFailure = null,
                // Its data can be from before: another computer, or another person.
                snapshot = it.snapshot.takeIf { _ -> it.selectedContainer?.id != stored.id },
                selectedContainer = it.selectedContainer.takeIf { open -> open?.id != stored.id },
            )
        }
        openContainer(stored.id)
    }

    /** "Pair this phone again": the scanner, or the form with the project's address in it. */
    fun pairAgain(id: String, scan: Boolean) {
        val project = _uiState.value.containers.firstOrNull { it.id == id } ?: return
        if (scan) stopWaitingForConnect()
        _uiState.update {
            it.copy(
                route = if (scan) AppRoute.Scanner else AppRoute.AddContainer,
                // An address from before the code has another port: the person enters the one that the computer shows.
                connectDraft = if (project.pairing == null) null else project.shownAddress.removePrefix("https://"),
                connectNeedsToken = false, connectFailure = null, connectError = null, error = null,
            )
        }
    }

    /** The scanner opens: a connect from before no longer changes the screen when it ends. */
    fun stopWaitingForConnect() = _uiState.update { it.copy(connectAttempt = it.connectAttempt + 1, connecting = false) }

    /** "OK" on "One more step on the computer". */
    fun removeOnComputerSeen() = _uiState.update { it.copy(removeOnComputer = it.removeOnComputer.drop(1)) }

    /** A link to a page that only the browser on the computer can show. */
    fun pageIsOnTheComputer() = _uiState.update { it.copy(toast = "Open this page on the computer.") }

    /** "Try again" on that screen: one more call with the same key and the same known certificate. */
    fun tryPairedAgain(id: String) {
        PairedLinks.tryAgain(id)
        _uiState.update { it.copy(pairProblems = it.pairProblems - id) }
        if (_uiState.value.selectedContainer?.id == id) refreshSelected()
    }
}
