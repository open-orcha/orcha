import Foundation
import UIKit

/// Pairing with a one-time code (docs/phone-pairing-protocol.md). A pairing opens one project, with
/// its own key; it never goes back to an address without https.
extension AppModel {
    /// Nil when there is no code: the plain way in (cloud, or an older Embodent) goes on.
    func pairWithCode(_ raw: String, code typed: String) async -> Bool? {
        do {
            let input = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if input.hasPrefix("{") {
                guard let scanned = try OrchaServerAddress.parse(input).pairing else { return nil }
                return await pair(scanned.address, code: scanned.code, scanned: scanned)
            }
            guard !typed.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            connectNeedsToken = false
            let address = try OrchaServerAddress.secure(input)
            guard let code = PhonePairing.code(typed) else { throw PairingFailure.codeShape }
            // The form of a scan that failed keeps the certificate of that scan.
            let scanned = scannedPairing.flatMap { $0.address == address && $0.code == code ? $0 : nil }
            return await pair(address, code: code, scanned: scanned)
        } catch is OrchaServerAddress.AddressError where typed.isEmpty {
            return nil   // the plain way in reports it
        } catch {
            connectError = error.localizedDescription
            return false
        }
    }

    private func pair(_ address: String, code: String, scanned: ScannedPairing?) async -> Bool {
        connecting = true
        connectNeedsToken = false
        connectError = nil
        replacement = nil
        defer { connecting = false }
        do {
            try keepCode(code, address: address, scanned: scanned)
            let found = try await PairingClient.pair(
                address, code: code, certificate: scanned?.certificate, replaces: replacedKey(address, scanned) ?? "",
                label: PhonePairing.label(UIDevice.current.name), opens: waitForNetwork)
            if let scanned, scanned.containerId != found.containerId {
                await PairingClient.giveUp(key: found.key, certificate: found.certificate, addresses: [found.address])
                throw PairingFailure.wrongProject
            }
            forgetCode()
            let saved = containers.first { $0.id == found.containerId }?.certificate
            guard saved == nil || saved == found.certificate.base64url else {
                replacement = found
                return false
            }
            try savePairing(found)
            return true
        } catch {
            guard !(error is CancellationError) else { return false }
            if (error as? PairingFailure)?.endsCode == true { forgetCode() }
            connectError = error.localizedDescription
            return false
        }
    }

    /// iOS keeps the app away from the computer. The pairing waits for the person, and the screen says so.
    func waitForNetwork(_ address: String) async throws -> Bool {
        guard !pairingClosed else { throw CancellationError() }
        let wait = Task { await networkOpens(address) { self.networkBlocked = true } }
        networkWait = wait
        defer {
            networkWait = nil
            networkBlocked = false
        }
        let open = await wait.value
        guard !pairingClosed else { throw CancellationError() }
        // The code can end while the person looks for the switch.
        if open { guard let used = usedCode, .now < used.until else { throw PairingFailure.codeTooOld } }
        return open
    }

    /// The person closed the screen of the pairing. A wait ends without a message. A call that runs goes
    /// on: the computer may already have a key for this phone.
    func closePairing() {
        pairingClosed = true
        networkWait?.cancel()
    }

    /// The id of the key that this phone has now for the project. A typed code does not say which
    /// project it is for, so there it is the one project that this phone has at that address.
    private func replacedKey(_ address: String, _ scanned: ScannedPairing?) -> String? {
        if let scanned { return containers.first { $0.id == scanned.containerId }?.deviceId }
        let here = containers.filter { row in
            row.isPaired && [row.baseUrl, row.remoteBaseUrl].contains { $0.map(PairedAddress.plain) == address }
        }
        return here.count == 1 ? here[0].deviceId : nil
    }

    /// The person said yes to "This replaces the computer for <project>".
    func replaceComputer() -> Bool {
        guard let found = replacement else { return false }
        replacement = nil
        do {
            try savePairing(found)
            return true
        } catch {
            connectError = error.localizedDescription
            return false
        }
    }

    /// The person said no: the new key goes, the saved computer stays.
    func keepComputer() {
        guard let found = replacement else { return }
        replacement = nil
        Task { await PairingClient.giveUp(key: found.key, certificate: found.certificate, addresses: [found.address]) }
    }

    /// Saves address, certificate and key in one step, and opens the project. Every address from before
    /// that is not a secure address of the same computer goes.
    private func savePairing(_ found: PairedComputer) throws {
        guard let address = PairedAddress.make(found.address, project: found.containerId) else { throw PairingFailure.wrongProject }
        let before = containers.first { $0.id == found.containerId }
        var row = before ?? StoredContainer(id: found.containerId, displayName: found.containerName, baseUrl: address)
        let certificate = found.certificate.base64url
        if row.certificate != certificate {
            row.remoteBaseUrl = nil
        } else if row.remoteBaseUrl == address {
            row.remoteBaseUrl = row.baseUrl
        }
        row.baseUrl = address
        row.certificate = certificate
        row.deviceId = found.deviceId
        row.accessToken = found.key
        row.pairingToken = nil
        row.humanAgentId = found.humanAgentId
        row.humanAlias = found.humanAlias
        guard let saved = store.savePaired(row) else { throw PairingFailure.keyNotSaved }
        containers = saved
        pairAgain[row.id] = nil
        connectDraft = nil
        // The project can be open now, with the old address.
        if selectedContainer?.id == row.id { selectedContainer = nil }
        openContainer(row.id)
    }

    // MARK: the code

    /// Keeps the code for another try, for five minutes from its first use.
    private func keepCode(_ code: String, address: String, scanned: ScannedPairing?) throws {
        let now = ContinuousClock.now
        if let used = usedCode, used.code == code {
            guard now < used.until else { throw PairingFailure.codeTooOld }
        } else {
            usedCode = (code, now.advanced(by: PhonePairing.codeLimit))
            codeLimit?.cancel()
            codeLimit = Task { [weak self] in
                try? await Task.sleep(until: now.advanced(by: PhonePairing.codeLimit), clock: .continuous)
                if !Task.isCancelled { self?.forgetCode() }
            }
        }
        pairingCode = PhonePairing.shown(code)
        scannedPairing = scanned
        connectDraft = PairedAddress.shown(address).replacingOccurrences(of: "https://", with: "")
    }

    func forgetCode() {
        codeLimit?.cancel()
        codeLimit = nil
        pairingCode = ""
        scannedPairing = nil
        usedCode = nil
    }

    // MARK: a pairing that ended

    /// The result of a call that reads the project. An error that is not about the pairing says nothing
    /// new: the computer can be off.
    func notePairing(_ id: String, _ error: Error?) {
        let reason = (error as? OrchaAuthRequiredError)?.pairAgain
        guard error == nil || reason != nil, pairAgain[id] != reason else { return }
        pairAgain[id] = reason
    }

    /// "Try again" on "Pair this phone again": one more call with the same key. The screen stays when the
    /// computer is off, so a toast says why.
    func tryPairingAgain(_ id: String) async {
        PairedProjects.allow(id)
        guard selectedContainer?.id == id else { return probeContainers() }
        await refresh()
        if pairAgain[id] != nil, error == PairingWords.computerOff { warn(PairingWords.noAnswerNow) }
    }

    /// The person removes the project. The computer hears it when it is on.
    func giveUpKey(_ project: StoredContainer) {
        guard let certificate = project.certificateData, let key = project.accessToken else { return }
        let addresses = [project.baseUrl, project.remoteBaseUrl].compactMap { $0 }
        pairAgain[project.id] = nil
        Task {
            guard await !PairingClient.giveUp(key: key, certificate: certificate, addresses: addresses) else { return }
            pairingNotice = "\(project.displayName) is gone from this phone, but the computer did not answer. To end the access there too, open Settings → Devices and pairing on the computer and remove this phone."
        }
    }

    /// A second address of a paired project: https, and the same certificate on every call.
    func setPairedRemote(_ project: StoredContainer, typed: String) throws {
        let address = try OrchaServerAddress.secure(typed)
        setRemoteUrl(project.id, to: PairedAddress.make(address, project: project.id))
    }
}
