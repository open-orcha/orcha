import CryptoKit
import Foundation
import Testing
@testable import Orcha

/// Pair phones with a one-time code: the texts and numbers of docs/phone-pairing-protocol.md.
@Suite struct PhonePairingProtocolTests {
    private struct Vectors: Decodable { let vectors: [Vector] }
    struct Vector: Decodable {
        let code: String, typed: String, server_nonce: String, client_nonce: String, fingerprint: String
        let iterations: Int, session: String, label: String, platform: String, replaces: String
        let key: String, device_id: String, container_id: String, human_agent_id: String
        let expected_K: String, expected_phone_proof: String, expected_mac_proof: String
    }

    /// The file that the server and the Android app check too.
    private static func vectors() throws -> [Vector] {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appending(path: "tests/data/phone_pairing_vectors.json"))
        return try JSONDecoder().decode(Vectors.self, from: data).vectors
    }

    @Test func theSharedVectorsPass() throws {
        let vectors = try Self.vectors()
        #expect(vectors.count >= 2)
        for v in vectors {
            #expect(PhonePairing.code(v.typed) == v.code)
            let server = try #require(Data(base64url: v.server_nonce)), client = try #require(Data(base64url: v.client_nonce))
            let certificate = try #require(Data(base64url: v.fingerprint))
            let key = try #require(PhonePairing.key(
                code: v.code, serverNonce: server, clientNonce: client, certificate: certificate, iterations: v.iterations))
            #expect(key.withUnsafeBytes { Data($0) }.base64url == v.expected_K)
            #expect(PhonePairing.phoneProof(key, session: v.session, label: v.label, replaces: v.replaces, platform: v.platform).base64url
                == v.expected_phone_proof)
            let proof = try #require(Data(base64url: v.expected_mac_proof))
            #expect(PhonePairing.isComputerProof(proof, key, session: v.session, phoneKey: v.key, deviceId: v.device_id,
                                                 containerId: v.container_id, humanAgentId: v.human_agent_id))
            #expect(!PhonePairing.isComputerProof(proof, key, session: v.session, phoneKey: v.key + "x", deviceId: v.device_id,
                                                  containerId: v.container_id, humanAgentId: v.human_agent_id))
        }
    }

    @Test(arguments: ["ABCD-234", "ABCD-23456", "ABCD-234O", "ABCD-2341", "", "ÄBCD-2345"])
    func aSlipIsNotACode(typed: String) { #expect(PhonePairing.code(typed) == nil) }

    @Test func theLabelIsPlainAndShort() {
        #expect(PhonePairing.label("Anna's iPhone") == "Anna's iPhone")
        #expect(PhonePairing.label(" a\u{0}b\nc ") == "abc")
        #expect(PhonePairing.label("\n") == "iPhone")
        #expect(PhonePairing.label(String(repeating: "é", count: 100)).unicodeScalars.count == 80)
    }

    private func code(_ change: [String: Any?]) throws -> String {
        var json: [String: Any] = [
            "v": 2, "kind": "orcha-pair", "baseUrl": "https://192.168.1.20:9004", "fp": Data(repeating: 7, count: 32).base64url,
            "code": "ABCD2345", "containerId": "c", "containerName": "P",
        ]
        for (key, value) in change { json[key] = value }
        return String(decoding: try JSONSerialization.data(withJSONObject: json), as: UTF8.self)
    }

    @Test func theScannedCodeIsRead() throws {
        let scanned = try #require(try OrchaServerAddress.parse(code([:])).pairing)
        #expect(scanned.address == "https://192.168.1.20:9004" && scanned.code == "ABCD2345" && scanned.containerId == "c")
        #expect(scanned.certificate == Data(repeating: 7, count: 32))
        for wrong in [["baseUrl": "http://192.168.1.20:9004"], ["fp": "AAAA"], ["code": "ABC"], ["containerId": ""], ["fp": nil]] as [[String: Any?]] {
            #expect(throws: OrchaServerAddress.AddressError.notPairingCode) { try OrchaServerAddress.parse(code(wrong)) }
        }
        #expect(throws: OrchaServerAddress.AddressError.newerPairingCode) { try OrchaServerAddress.parse(code(["v": 3])) }
    }

    @Test func aTypedAddressWithACodeIsAlwaysSecure() throws {
        #expect(try OrchaServerAddress.secure(" 192.168.1.20:9004 ") == "https://192.168.1.20:9004")
        #expect(try OrchaServerAddress.secure("https://my-mac.tailnet.ts.net:9004/x") == "https://my-mac.tailnet.ts.net:9004")
        #expect(throws: PairingFailure.plainAddress) { try OrchaServerAddress.secure("http://192.168.1.20:9004") }
        #expect(throws: PairingFailure.plainAddress) { try OrchaServerAddress.secure("HTTP://192.168.1.20:9004") }
        #expect(throws: PairingFailure.needsPort) { try OrchaServerAddress.secure("192.168.1.20") }
    }

    @Test func everyRefusalHasItsOwnWords() {
        func failure(_ status: Int, _ reason: String?, _ more: String = "") -> PairingFailure {
            PairingFailure(status: status, body: Data((reason.map { #"{"detail":{"reason":"\#($0)","message":"m"\#(more)}}"# } ?? #"{"detail":"Not Found"}"#).utf8))
        }
        #expect(failure(409, "not_open") == .notOpen)
        #expect(failure(403, "wrong_code", #","tries_left":1"#) == .wrongCode(triesLeft: 1))
        #expect(failure(410, "ended") == .ended)
        #expect(failure(410, "session_ended") == .sessionEnded)
        #expect(failure(429, "busy") == .busy)
        for status in [400, 413, 422] { #expect(failure(status, "bad_request") == .versions) }
        #expect(failure(404, nil) == .olderComputer)
        #expect(PairingFailure.wrongCode(triesLeft: 1).localizedDescription.contains("You have 1 try left."))
        #expect(PairingFailure.ended.endsCode && !PairingFailure.sessionEnded.endsCode)
        let words = [PairingFailure.notOpen, .wrongCode(triesLeft: 2), .ended, .sessionEnded, .busy, .versions, .olderComputer].map(\.localizedDescription)
        #expect(Set(words).count == words.count)
    }
}

/// The whole path against real TLS servers on this machine: a computer, and a second one with a
/// different certificate.
@MainActor @Suite(.serialized) struct PhonePairingFlowTests {
    /// A computer that pairs phones. It runs the server side of the protocol with the shared code.
    private final class Computer: @unchecked Sendable {
        private let lock = NSLock()
        private var nonces: [String: (server: Data, client: Data)] = [:]
        private var _code = "ABCD2345"
        private var _keys: Set<String> = []
        private var _projects: [String]
        private let fingerprint: Data
        var iterations = 600_000
        var honest = true
        var finishDelay: TimeInterval = 0
        var redirect: String?

        init(_ computer: StubComputer, _ projects: [String]) throws {
            fingerprint = try computer.fingerprint()
            _projects = projects
        }

        var keys: Set<String> { get { lock.withLock { _keys } } set { lock.withLock { _keys = newValue } } }
        func next(_ project: String) { lock.withLock { _projects = [project] } }

        func answer(_ request: StubServer.Request) -> StubServer.Response {
            let body = (try? JSONSerialization.jsonObject(with: Data(request.body.utf8)) as? [String: Any]) ?? [:]
            func json(_ value: [String: Any]) -> StubServer.Response {
                .init(json: String(decoding: (try? JSONSerialization.data(withJSONObject: value)) ?? Data(), as: UTF8.self))
            }
            switch request.path {
            case "/api/pair/start":
                let server = Data((0..<32).map { _ in UInt8.random(in: 0...255) }), session = UUID().uuidString
                lock.withLock { nonces[session] = (server, Data(base64url: body["client_nonce"] as? String ?? "") ?? Data()) }
                return json(["v": 1, "session": session, "server_nonce": server.base64url, "iterations": iterations])
            case "/api/pair/finish":
                let session = body["session"] as? String ?? "", label = body["label"] as? String ?? ""
                guard let pair = lock.withLock({ nonces.removeValue(forKey: session) }), let key = PhonePairing.key(
                    code: _code, serverNonce: pair.server, clientNonce: pair.client, certificate: fingerprint, iterations: 600_000
                ) else { return .init(status: 410, json: #"{"detail":{"reason":"session_ended","message":"m"}}"#) }
                let proof = PhonePairing.phoneProof(key, session: session, label: label, replaces: body["replaces"] as? String ?? "")
                guard proof.base64url == body["proof"] as? String else {
                    return .init(status: 403, json: #"{"detail":{"reason":"wrong_code","message":"m","tries_left":4}}"#)
                }
                let project = lock.withLock { _projects[0] }, phoneKey = "key-\(UUID().uuidString)", device = UUID().uuidString
                lock.withLock { _ = _keys.insert(phoneKey) }
                var text = Data()
                for part in ["mac", session, phoneKey, device, project, "h1"].map({ Data($0.utf8) }) {
                    withUnsafeBytes(of: UInt32(part.count).bigEndian) { text.append(contentsOf: $0) }
                    text.append(part)
                }
                let mine = honest ? Data(HMAC<SHA256>.authenticationCode(for: text, using: key)) : Data(repeating: 1, count: 32)
                var answer = json(["v": 1, "key": phoneKey, "device_id": device, "container_id": project, "container_name": "Garden",
                                   "human_agent_id": "h1", "human_agent_alias": "Kedar", "proof": mine.base64url])
                answer.delay = finishDelay
                return answer
            default:
                guard let bearer = request.bearer, keys.contains(bearer) else {
                    return .init(status: 401, json: #"{"detail":{"reason":"not_paired","message":"m"}}"#)
                }
                if let redirect { return .init(status: 302, location: redirect) }
                if request.path.hasSuffix("/stream") { return .init(json: "data: {\"seq\":1,\"line\":\"hi\"}\n\ndata: {\"seq\":2,\"done\":true}\n\n", type: "text/event-stream") }
                let project = request.path.split(separator: "?")[0].split(separator: "/").dropFirst(2).first.map(String.init) ?? ""
                return .init(json: #"{"container":{"id":"\#(project)","name":"Garden","status":"active"},"agents":[{"id":"h1","alias":"Kedar","kind":"human"}],"tasks":[],"requests":[]}"#)
            }
        }
    }

    private struct Setup {
        let model: AppModel, defaults: UserDefaults, name: String
        let computer: Computer, server: StubServer, project: String
        var typed: String { "0.0.0.0:\(server.port)" }
        func scan(_ address: String? = nil, project other: String? = nil, _ certificate: StubComputer = .one) -> String {
            #"{"v":2,"kind":"orcha-pair","baseUrl":"\#(address ?? "https://\(typed)")","fp":"\#(try! certificate.fingerprint().base64url)","code":"ABCD2345","containerId":"\#(other ?? project)","containerName":"Garden"}"#
        }
        @MainActor var row: StoredContainer? { model.containers.first { $0.id == project } }
        @MainActor func done() {
            model.closeWorkspace()
            model.containers.forEach { model.store.removeConnection(of: $0.id) }
            defaults.removePersistentDomain(forName: name)
        }
    }

    private func setup(_ certificate: StubComputer = .one) async throws -> Setup {
        let project = UUID().uuidString.lowercased(), name = "pair-code-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: name))
        let computer = try Computer(certificate, [project])
        let server = try await StubServer(as: certificate) { computer.answer($0) }
        return Setup(model: AppModel(store: ContainerStore(defaults: defaults)), defaults: defaults, name: name,
                     computer: computer, server: server, project: project)
    }

    private func settle(_ until: @MainActor () -> Bool) async throws {
        for _ in 0..<250 where !until() { try await Task.sleep(for: .milliseconds(20)) }
    }

    // MARK: pairing and keys

    @Test func aTypedCodePairsAndTheProjectOpens() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.typed, code: "abcd-2345"))
        #expect(s.model.connectError == nil)
        let row = try #require(s.row), certificate = try StubComputer.one.fingerprint()
        #expect(row.isPaired && row.humanAgentId == "h1" && row.displayName == "Garden")
        #expect(row.certificateData == certificate)
        #expect(row.shownAddress == s.typed)
        try await settle { s.model.snapshot != nil }
        #expect(s.model.snapshot?.container.id == s.project)
        #expect(s.server.requests.last?.bearer == row.accessToken)
        #expect(s.model.pairingCode.isEmpty && s.model.connectDraft == nil)   // a used code is gone
    }

    @Test func theKeyIsInTheKeychainAndNowhereElse() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        let key = try #require(s.row?.accessToken)
        let saved = try #require(s.defaults.persistentDomain(forName: s.name))
        for (_, value) in saved {
            let text = (value as? Data).map { String(decoding: $0, as: UTF8.self) } ?? "\(value)"
            #expect(!text.contains(key) && !text.contains("ABCD2345"))
        }
        let row = try #require(s.row)
        var dumped = ""; dump(row, to: &dumped)
        #expect(!"\(row)\(String(reflecting: [row]))\(dumped)".contains(key))
        #expect(ContainerStore(defaults: s.defaults).load().first?.accessToken == key)   // the next start finds it
    }

    @Test func twoProjectsOfOneComputerKeepTwoKeys() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        let second = UUID().uuidString.lowercased()
        s.computer.next(second)
        #expect(await s.model.connect(s.scan(project: second)))
        let first = try #require(s.row), other = try #require(s.model.containers.first { $0.id == second })
        #expect(first.accessToken != other.accessToken && first.baseUrl != other.baseUrl && first.shownAddress == other.shownAddress)
        for row in [first, other] {
            _ = try await OrchaApiClient().snapshot(row.baseUrl, row.id)
            let calls = s.server.requests.filter { $0.path.contains(row.id) }
            #expect(!calls.isEmpty && calls.allSatisfy { $0.bearer == row.accessToken })
        }
        // The key of one project goes when that project goes. The other stays.
        s.model.forgetContainer(second)
        try await settle { s.server.requests.last?.method == "DELETE" }
        #expect(s.server.requests.last?.path == "/api/pair/device" && s.server.requests.last?.bearer == other.accessToken)
        #expect(ContainerStore(defaults: s.defaults).load().map(\.accessToken) == [first.accessToken])
    }

    @Test func anOlderSavedTokenMovesToTheKeychain() throws {
        let name = "move-\(UUID().uuidString)", defaults = try #require(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        defaults.set(Data(#"[{"id":"c1","displayName":"d","baseUrl":"https://a.example.com","accessToken":"team-tok","lastOpenedAt":773094820.0}]"#.utf8), forKey: "orcha_containers")
        let store = ContainerStore(defaults: defaults)
        #expect(store.load().first?.accessToken == "team-tok")
        let saved = try #require(defaults.data(forKey: "orcha_containers"))
        #expect(!String(decoding: saved, as: UTF8.self).contains("team-tok"))
        #expect(store.load().first?.accessToken == "team-tok")
        #expect(store.setAccessToken("c1", to: nil).first?.accessToken == nil && store.load().first?.accessToken == nil)
    }

    // MARK: refusals

    @Test func aWrongCodeSavesNothingAndTheFormKeepsTheCode() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await !s.model.connect(s.typed, code: "ZZZZ-9999"))
        #expect(s.model.connectError == PairingFailure.wrongCode(triesLeft: 4).localizedDescription)
        #expect(s.model.containers.isEmpty && s.model.pairingCode == "ZZZZ-9999")   // with its dash
        s.model.usedCode?.until = .now
        #expect(await !s.model.connect(s.typed, code: "ZZZZ-9999"))   // five minutes later
        #expect(s.model.connectError == PairingFailure.codeTooOld.localizedDescription && s.model.pairingCode.isEmpty)
    }

    @Test func theTimeCanEndDuringTheCalculation() async throws {
        let s = try await setup(); defer { s.done() }
        s.computer.iterations = 5_000_000   // about half a second of work on a fast Mac, more than the limit
        await #expect(throws: PairingFailure.tooSlow) {
            try await PairingClient.pair("https://\(s.typed)", code: "ABCD2345", certificate: nil, replaces: "", label: "Phone", limit: .milliseconds(300))
        }
        #expect(s.server.requests.map(\.path) == ["/api/pair/start"])   // and no proof after the limit
    }

    @Test func aComputerThatDoesNotKnowTheCodeIsNotTrusted() async throws {
        let s = try await setup(); defer { s.done() }
        s.computer.honest = false
        await #expect(throws: PairingFailure.wrongComputer) {
            try await PairingClient.pair("https://\(s.typed)", code: "ABCD2345", certificate: nil, replaces: "", label: "x")
        }
        s.computer.honest = true
        for iterations in [599_999, 5_000_001] {
            s.computer.iterations = iterations
            await #expect(throws: PairingFailure.versions) {
                try await PairingClient.pair("https://\(s.typed)", code: "ABCD2345", certificate: nil, replaces: "", label: "x")
            }
        }
        s.computer.iterations = 600_000
        s.computer.finishDelay = 4
        await #expect(throws: PairingFailure.tooSlow) {
            try await PairingClient.pair("https://\(s.typed)", code: "ABCD2345", certificate: nil, replaces: "", label: "x", limit: .seconds(3))
        }
        #expect(await !s.model.connect(s.scan(project: "other")))
        #expect(s.model.connectError == PairingFailure.wrongProject.localizedDescription && s.model.containers.isEmpty)
    }

    @Test func aDifferentComputerNeedsAYes() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        let before = try #require(s.row)
        let other = try Computer(.two, [s.project]), server = try await StubServer(as: .two) { other.answer($0) }
        let scan = s.scan("https://0.0.0.0:\(server.port)", .two)
        #expect(await !s.model.connect(scan))
        #expect(s.model.replacement != nil && s.row == before)
        s.model.keepComputer()
        try await settle { server.requests.last?.method == "DELETE" }
        #expect(server.requests.last?.path == "/api/pair/device" && s.row == before)
        #expect(await !s.model.connect(scan))
        #expect(s.model.replaceComputer())
        let certificate = try StubComputer.two.fingerprint()
        #expect(s.row?.certificateData == certificate && s.row?.accessToken != before.accessToken)
    }

    // MARK: the certificate

    /// Protocol 3.2: a failed pairing with a wrong certificate, a good pairing, then the wrong
    /// certificate again, with TLS 1.2 and connections that resume.
    @Test func noKeyReachesAComputerWithADifferentCertificate() async throws {
        let s = try await setup(); defer { s.done() }
        let wrong = try await StubServer(as: .two) { _ in .init(status: 409, json: #"{"detail":{"reason":"not_open","message":"m"}}"#) }
        let way = try await StubSwitch(to: wrong)
        let typed = way.address.replacingOccurrences(of: "https://", with: "")
        #expect(await !s.model.connect(typed, code: "ABCD-2345"))
        #expect(wrong.requests.map(\.path) == ["/api/pair/start"])
        way.lead(to: s.server)
        #expect(await s.model.connect(typed, code: "ABCD-2345"))
        try await settle { s.model.snapshot != nil }
        let row = try #require(s.row), api = OrchaApiClient()
        var lines = 0
        for try await event in api.runStream(row.baseUrl, "a", "r") { if case .line = event { lines += 1 } }
        #expect(lines == 1)
        way.lead(to: wrong)

        let wanted = OrchaAuthRequiredError(pairAgain: .otherComputer)
        for _ in 0..<2 {
            await #expect(throws: wanted) { try await api.snapshot(row.baseUrl, row.id) }
            await #expect(throws: wanted) { try await api.postTaskMessage(row.baseUrl, "t", actor: "h1", body: "x") }
            await #expect(throws: wanted) { try await api.download(row.baseUrl, "/api/qa/frames/1") }
            await #expect(throws: wanted) {
                try await api.uploadDeliverable(row.baseUrl, "t", actor: "h1", fileName: "a.txt", mimeType: "text/plain", data: Data("x".utf8))
            }
            await #expect(throws: wanted) { try await api.deleteRoutine(row.baseUrl, "r", actor: nil) }
            await #expect(throws: wanted) { for try await _ in api.runStream(row.baseUrl, "a", "r") {} }
        }
        let certificate = try #require(row.certificateData)
        #expect(await !PairingClient.giveUp(key: "k", certificate: certificate, addresses: [row.baseUrl]))
        #expect(wrong.requests.count == 1 && wrong.requests.allSatisfy { $0.bearer == nil })
        await s.model.refresh()
        #expect(s.model.pairAgain[row.id] == .otherComputer && s.row?.accessToken == row.accessToken)
        // The right computer answers again: the screen goes away by itself.
        way.lead(to: s.server)
        await s.model.refresh()
        #expect(s.model.pairAgain[row.id] == nil)
    }

    /// Why each computer has its own session: one session for a pairing and for the calls after it does
    /// give the key away. This also shows that these servers do resume connections.
    @Test func oneSharedSessionWouldGiveTheKeyAway() async throws {
        final class Shared: NSObject, URLSessionDelegate, @unchecked Sendable {
            var pin: Data?
            func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                            completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
                guard let trust = challenge.protectionSpace.serverTrust, pin == nil || pin == CertificateGate.fingerprint(trust) else {
                    return completionHandler(.cancelAuthenticationChallenge, nil)
                }
                completionHandler(.useCredential, URLCredential(trust: trust))
            }
        }
        let wrong = try await StubServer(as: .two) { _ in .init() }
        let shared = Shared(), session = URLSession(configuration: .ephemeral, delegate: shared, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let url = try #require(URL(string: "https://0.0.0.0:\(wrong.port)/x"))
        _ = try await session.data(from: url)
        try await Task.sleep(for: .milliseconds(300))
        shared.pin = try StubComputer.one.fingerprint()
        var request = URLRequest(url: url)
        request.setValue("Bearer key", forHTTPHeaderField: "Authorization")
        _ = try? await session.data(for: request)
        #expect(wrong.requests.last?.bearer == "key")
    }

    // MARK: no way back

    @Test func thereIsNoWayBackToAPlainAddress() async throws {
        let s = try await setup(); defer { s.done() }
        let project = s.project
        let plain = try await StubServer { request in
            request.path == "/api/containers"
                ? .init(json: #"{"containers":[{"id":"\#(project)","name":"Garden","status":"active"}]}"#)
                : .init(json: #"{"container":{"id":"\#(project)","name":"Garden","status":"active"},"agents":[],"tasks":[],"requests":[]}"#)
        }
        let old = plain.base.replacingOccurrences(of: "127.0.0.1", with: "0.0.0.0")
        // Never paired with a code: today's way in works, with a second plain address.
        #expect(await s.model.connect(old))
        s.model.setRemoteUrl(project, to: old)
        #expect(s.row?.isPaired == false && s.row?.remoteBaseUrl == old)

        #expect(await s.model.connect(s.scan()))
        let row = try #require(s.row)
        #expect(row.isPaired && row.remoteBaseUrl == nil)
        let count = plain.requests.count
        // An old code is refused before any call; then its plain address, and a typed plain address with a code.
        let oldCode = #"{"v":1,"kind":"orcha-pair","baseUrl":"\#(old)","containerId":"\#(project)","token":"x"}"#
        for raw in [oldCode, old] {
            #expect(await !s.model.connect(raw))
            #expect(s.model.connectError == PairingWords.onlyWithCode && s.row?.baseUrl == row.baseUrl && s.row?.accessToken == row.accessToken)
        }
        let listed = plain.requests.count
        #expect(listed == count + 1 && plain.requests.allSatisfy { $0.bearer == nil })
        #expect(await !s.model.connect(old, code: "ABCD-2345"))
        #expect(s.model.connectError == PairingFailure.plainAddress.localizedDescription)
        #expect(throws: PairingFailure.plainAddress) { try s.model.setPairedRemote(row, typed: old) }
        // A server without TLS at the address of a code: no second try over http.
        #expect(await !s.model.connect("0.0.0.0:\(plain.port)", code: "ABCD-2345"))
        // The list of a plain server does not touch the paired project.
        s.model.probeContainers()
        try await Task.sleep(for: .milliseconds(200))
        #expect(plain.requests.count == listed && s.row?.baseUrl == row.baseUrl)
        // A redirect is not followed.
        s.computer.redirect = plain.base + "/x"
        await #expect(throws: OrchaApiError.self) { try await OrchaApiClient().snapshot(row.baseUrl, row.id) }
        #expect(plain.requests.count == listed)
        // A path from an answer cannot change the host. An address that is not saved gets nothing.
        #expect(throws: (any Error).self) { try ProjectConnection.request(row.baseUrl, "@evil.example.com/x") }
        #expect(throws: (any Error).self) { try ProjectConnection.request(row.baseUrl, ".evil.example.com/x") }
        #expect(throws: OrchaAuthRequiredError.self) { try ProjectConnection.request("https://\(project)@evil.example.com", "/x") }
        // The second address of a paired project is https and has the same rules.
        try s.model.setPairedRemote(row, typed: "my-mac.tailnet.ts.net:9004")
        #expect(s.row?.remoteBaseUrl == "https://\(project)@my-mac.tailnet.ts.net:9004")
    }

    // MARK: 401 and no key

    @Test func aRefusedKeyStaysAndTheCallsStop() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        try await settle { s.model.snapshot != nil }
        let row = try #require(s.row), keys = s.computer.keys
        s.computer.keys = []
        await s.model.refresh()
        #expect(s.model.pairAgain[row.id] == .refused && s.row?.accessToken == row.accessToken)
        let count = s.server.requests.count
        for _ in 0..<3 { await s.model.refresh() }
        s.model.probeContainers()
        try await Task.sleep(for: .milliseconds(200))
        #expect(s.server.requests.count == count)
        // "Try again" sends the same key once more.
        await s.model.tryPairingAgain(row.id)
        #expect(s.server.requests.count == count + 1 && s.model.pairAgain[row.id] == .refused)
        s.computer.keys = keys
        await s.model.tryPairingAgain(row.id)
        #expect(s.model.pairAgain[row.id] == nil && s.row?.accessToken == row.accessToken)
        // A new code starts it again too, and names the key that it replaces.
        s.computer.keys = []
        await s.model.refresh()
        #expect(await s.model.connect(s.scan()))
        let device = try #require(row.deviceId)
        #expect(s.server.requests.last { $0.path == "/api/pair/finish" }?.body.contains(device) == true)
        await s.model.refresh()
        #expect(s.model.pairAgain[row.id] == nil && s.row?.accessToken != row.accessToken)
    }

    /// The refresh of the open project runs while the form is open: it writes and clears its own message only.
    @Test func theFormShowsOnlyItsOwnMessage() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        try await settle { s.model.snapshot != nil }
        let keys = s.computer.keys
        s.computer.keys = []
        await s.model.refresh()
        #expect(s.model.error == PairingWords.short(.refused) && s.model.connectError == nil)
        #expect(await !s.model.connect(s.typed, code: "ZZZZ-9999"))
        let wrong = PairingFailure.wrongCode(triesLeft: 4).localizedDescription
        #expect(s.model.connectError == wrong)
        s.computer.keys = keys
        await s.model.tryPairingAgain(try #require(s.row).id)   // a good refresh
        #expect(s.model.error == nil && s.model.connectError == wrong)
        #expect(s.model.toast == nil)
    }

    @Test func tryAgainSaysThatTheComputerDidNotAnswer() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        try await settle { s.model.snapshot != nil }
        let row = try #require(s.row)
        s.computer.keys = []
        await s.model.refresh()
        s.server.stop()
        await s.model.tryPairingAgain(row.id)
        #expect(s.model.toast == PairingWords.noAnswerNow && s.model.toastWarns && s.model.pairAgain[row.id] == .refused)
        s.model.toast = "Saved"
        #expect(!s.model.toastWarns)
    }

    @Test func aProjectFromABackupSendsNothing() async throws {
        let s = try await setup(); defer { s.done() }
        #expect(await s.model.connect(s.scan()))
        try await settle { s.model.snapshot != nil }
        // The backup has the rows and not the keys: a store with a different scope finds none.
        let firstScope = try #require(s.defaults.string(forKey: "orcha_secret_scope"))
        s.defaults.set(UUID().uuidString, forKey: "orcha_secret_scope")
        let model = AppModel(store: ContainerStore(defaults: s.defaults))
        defer { model.closeWorkspace() }
        #expect(model.containers.first?.isPaired == true && model.containers.first?.accessToken == nil)
        s.model.closeWorkspace()
        let row = try #require(s.row)
        PairedProjects.rebuild(from: [], store: firstScope)
        let count = s.server.requests.count
        #expect(throws: OrchaAuthRequiredError(pairAgain: .noKey)) {
            try ProjectConnection.request(row.baseUrl, "/x")
        }
        #expect(s.server.requests.count == count)
    }
}
