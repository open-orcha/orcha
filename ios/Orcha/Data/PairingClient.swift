import CryptoKit
import Foundation

/// A computer that proved it knows the code, with the key that it gave to this phone. Not saved yet.
struct PairedComputer: Sendable {
    let address: String
    let certificate: Data
    let key: String
    let deviceId: String
    let containerId: String
    let containerName: String
    let humanAgentId: String
    let humanAlias: String
}

/// The calls of a pairing (docs/phone-pairing-protocol.md, 4). Each pairing has its own session and
/// throws it away at the end, also after a failure, so no later call can use a connection from before
/// the check of the certificate.
enum PairingClient {
    private struct Start: Decodable { let v: Int; let session: String; let server_nonce: String; let iterations: Int }
    private struct Finish: Decodable {
        let v: Int; let key: String; let device_id: String; let container_id: String; let container_name: String
        let human_agent_id: String; let human_agent_alias: String; let proof: String
    }

    /// `certificate` is the one in the QR code; nil for a typed code. `replaces` is the id of the key
    /// that this phone has now for the project, or "".
    ///
    /// The first call on a new phone makes iOS ask about the local network, and fails. So a call that finds
    /// no network waits until the person allowed it, and starts again with new time.
    static func pair(_ address: String, code: String, certificate: Data?, replaces: String, label: String,
                     limit: Duration = PhonePairing.tryLimit,
                     opens: @MainActor (String) async throws -> Bool = { await LocalNetwork.opens($0) {} }) async throws -> PairedComputer {
        guard address.hasPrefix("https://") else { throw PairingFailure.plainAddress }
        return try await whenOpen(opens: { try await opens(address) }) {
            try await pairOnce(address, code: code, certificate: certificate, replaces: replaces, label: label, limit: limit)
        }
    }

    /// One more try after the wait, and only when `opens` says yes. An error of `opens` ends the pairing.
    @MainActor static func whenOpen<T: Sendable>(opens: @MainActor () async throws -> Bool, _ once: () async throws -> T) async throws -> T {
        do {
            return try await once()
        } catch PairingFailure.phoneOffline {
            let open = try await opens()
            try Task.checkCancellation()
            guard open else { throw PairingFailure.localNetworkOff }
            return try await once()
        }
    }

    private static func pairOnce(_ address: String, code: String, certificate: Data?, replaces: String, label: String,
                                 limit: Duration) async throws -> PairedComputer {
        let gate = CertificateGate(accepts: certificate)
        let config = URLSessionConfiguration.ephemeral
        config.tlsMinimumSupportedProtocolVersion = .TLSv12
        config.timeoutIntervalForRequest = 60
        let session = URLSession(configuration: config, delegate: gate, delegateQueue: nil)
        let clock = ContinuousClock()
        let end = clock.now.advanced(by: limit)
        let watch = Task {
            try await Task.sleep(until: end, clock: clock)
            // Only the calls end here. A new call on an invalid session would end the app.
            for call in await session.allTasks { call.cancel() }
        }
        defer {
            watch.cancel()
            session.invalidateAndCancel()
        }

        func send(_ path: String, _ body: [String: Any], timeout: TimeInterval) async throws -> Data {
            // The time can end between two calls: the calculation is long, or the person left the app.
            guard clock.now < end else { throw PairingFailure.tooSlow }
            guard let url = URL(string: address + path) else { throw PairingFailure.noAnswer }
            var request = URLRequest(url: url, timeoutInterval: timeout)
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            let data: Data, response: URLResponse
            do {
                (data, response) = try await session.data(for: request)
            } catch {
                if Task.isCancelled { throw CancellationError() }
                if gate.refusedOne { throw PairingFailure.wrongComputer }
                if clock.now >= end { throw PairingFailure.tooSlow }
                throw PairingFailure(error)
            }
            guard clock.now < end else { throw PairingFailure.tooSlow }
            guard let status = (response as? HTTPURLResponse)?.statusCode else { throw PairingFailure.noAnswer }
            guard status == 200 else { throw PairingFailure(status: status, body: data) }
            return data
        }
        func read<T: Decodable>(_ data: Data) throws -> T {
            do { return try JSONDecoder().decode(T.self, from: data) } catch { throw PairingFailure.versions }
        }

        let clientNonce = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
        let start: Start = try read(await send("/api/pair/start", ["v": PhonePairing.version, "client_nonce": clientNonce.base64url], timeout: 12))
        guard start.v == PhonePairing.version, PhonePairing.iterations.contains(start.iterations),
              let serverNonce = Data(base64url: start.server_nonce), serverNonce.count == PhonePairing.nonceBytes,
              let seen = gate.certificate else { throw PairingFailure.versions }

        let derive = Task.detached(priority: .userInitiated) {
            PhonePairing.key(code: code, serverNonce: serverNonce, clientNonce: clientNonce, certificate: seen, iterations: start.iterations)
        }
        guard let key = await derive.value else { throw PairingFailure.versions }
        let proof = PhonePairing.phoneProof(key, session: start.session, label: label, replaces: replaces)
        let answer: Finish = try read(await send("/api/pair/finish", [
            "v": PhonePairing.version, "session": start.session, "proof": proof.base64url,
            "label": label, "platform": "ios", "replaces": replaces,
        ], timeout: 60))
        guard answer.v == PhonePairing.version else { throw PairingFailure.versions }
        guard !answer.key.isEmpty, let computerProof = Data(base64url: answer.proof), PhonePairing.isComputerProof(
            computerProof, key, session: start.session, phoneKey: answer.key, deviceId: answer.device_id,
            containerId: answer.container_id, humanAgentId: answer.human_agent_id
        ) else { throw PairingFailure.wrongComputer }
        return PairedComputer(
            address: address, certificate: seen, key: answer.key, deviceId: answer.device_id, containerId: answer.container_id,
            containerName: answer.container_name, humanAgentId: answer.human_agent_id, humanAlias: answer.human_agent_alias)
    }

    /// The phone gives up a key: `DELETE /api/pair/device`. False when the computer did not say yes. It
    /// has its own session, because the project is no longer saved when it runs.
    @discardableResult
    static func giveUp(key: String, certificate: Data, addresses: [String]) async -> Bool {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 8
        let session = ProjectConnection.pinned(certificate, config)
        defer { session.finishTasksAndInvalidate() }
        for address in addresses where address.hasPrefix("https://") {
            guard let url = URL(string: PairedAddress.plain(address) + "/api/pair/device") else { continue }
            var request = URLRequest(url: url)
            request.httpMethod = "DELETE"
            request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
            guard let (_, response) = try? await session.data(for: request), let http = response as? HTTPURLResponse else { continue }
            // 401: the computer already removed this phone.
            return http.statusCode == 200 || http.statusCode == 401
        }
        return false
    }
}
