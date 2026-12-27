import CryptoKit
import Foundation
import Network
import Security
import Testing

/// A small HTTP server on this machine for tests that need a real answer from "the laptop":
/// the app's own client, its sign-in check and its error mapping all run for real.
final class StubServer: @unchecked Sendable {
    struct Request {
        let method: String; let path: String; let bearer: String?
        var head: [String] = []
        var body = ""
        func header(_ name: String) -> String? {
            head.first { $0.lowercased().hasPrefix(name.lowercased() + ": ") }.map { String($0.dropFirst(name.count + 2)) }
        }
    }
    struct Response {
        var status = 200
        var json = "{}"
        var type = "application/json"
        var location: String?
        var delay: TimeInterval = 0
    }

    private let listener: NWListener
    private let queue = DispatchQueue(label: "stub-server")
    private let lock = NSLock()
    private var log: [Request] = []
    private let answer: @Sendable (Request) -> Response

    private let secure: Bool
    var port: UInt16 { listener.port?.rawValue ?? 0 }
    var base: String { "\(secure ? "https" : "http")://127.0.0.1:\(port)" }
    var requests: [Request] { lock.withLock { log } }

    /// With `computer` it answers over TLS 1.2 with that certificate, and lets connections resume.
    init(as computer: StubComputer? = nil, _ answer: @escaping @Sendable (Request) -> Response) async throws {
        self.answer = answer
        secure = computer != nil
        let parameters = try computer.map { NWParameters(tls: try $0.tls(), tcp: .init()) } ?? .tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        listener = try NWListener(using: parameters)
        listener.newConnectionHandler = { [weak self] in self?.serve($0) }
        try await withCheckedThrowingContinuation { (ready: CheckedContinuation<Void, Error>) in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready: listener.stateUpdateHandler = nil; ready.resume()
                case let .failed(error): listener.stateUpdateHandler = nil; ready.resume(throwing: error)
                default: break
                }
            }
            listener.start(queue: queue)
        }
    }

    /// The computer goes off.
    func stop() { listener.cancel() }

    deinit { listener.cancel() }

    /// Each connection has its own queue: an answer that waits does not hold back the others.
    private func serve(_ connection: NWConnection) {
        connection.start(queue: DispatchQueue(label: "stub-connection"))
        receive(connection, Data())
    }

    /// The head and the body of one request can come in more than one part.
    private func receive(_ connection: NWConnection, _ before: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, _, _ in
            guard let self, let data else { return connection.cancel() }
            let text = String(decoding: before + data, as: UTF8.self)
            let parts = text.components(separatedBy: "\r\n\r\n")
            let lines = parts[0].components(separatedBy: "\r\n")
            let length = lines.first { $0.lowercased().hasPrefix("content-length: ") }.flatMap { Int($0.dropFirst(16)) } ?? 0
            let sent = parts.dropFirst().joined(separator: "\r\n\r\n")
            guard parts.count > 1, sent.utf8.count >= length else { return receive(connection, before + data) }
            let first = lines[0].split(separator: " ").map(String.init)
            guard first.count >= 2 else { return connection.cancel() }
            let bearer = lines.first { $0.lowercased().hasPrefix("authorization: bearer ") }
                .map { String($0.dropFirst("authorization: bearer ".count)) }
            let request = Request(method: first[0], path: first[1], bearer: bearer, head: lines, body: sent)
            self.lock.withLock { self.log.append(request) }
            let response = self.answer(request)
            let body = Data(response.json.utf8)
            let head = "HTTP/1.1 \(response.status) Stub\r\nContent-Type: \(response.type)\r\n"
                + (response.location.map { "Location: \($0)\r\n" } ?? "")
                + "Content-Length: \(body.count)\r\nConnection: close\r\n\r\n"
            if response.delay > 0 { Thread.sleep(forTimeInterval: response.delay) }
            connection.send(content: Data(head.utf8) + body, completion: .contentProcessed { _ in connection.cancel() })
        }
    }
}

/// Two computers with their own certificates, made for these tests only.
enum StubComputer {
    case one, two

    private var file: String {
        switch self {
        case .one: """
        MIIDXQIBAzCCAyMGCSqGSIb3DQEHAaCCAxQEggMQMIIDDDCCAecGCSqGSIb3DQEHBqCCAdgwggHUAgEAMIIBzQYJKoZIhvcNAQcBMBwGCiqGSI
        b3DQEMAQYwDgQIeW19vx98tRkCAggAgIIBoIFMzw15TJDH4u+V8o2PheacvbaojmKNBdvam4Yx/7e1cM/0cJpmo+up7Wq6sFzcbHEwjVnaJLYa
        Fwmvob+cr/6PQ5t9BwmVgRvm3PBO72xH2wPDKH+bwyjl9carcNHalLoaC6KmoWPhws59ykNMS2LDvruh+G8SzDWBGtybwflXo6JPyMAZ/4Lbyh
        k64Ic8O/hoMFZRr25Em7p0L5HHFafyUK59wn0D2L+cMNrjrXVK/b26OizGQ/2I9/A9Qo8VPRxoUZMefyn+ZSwH8ZQqqqQrv0CMvNH+3HiSidfZ
        vqf3VrYTRsU1U5D13AznTq3oGfuIYy41IdoZIdbE4IdzVJv3osQuBnYXAsqAwBF7Id8pnQe4Ykf3aEliinEQB3y3kbZFCY7ydhysyTWV1UYgG4
        fehy/cq81zMFdAUO6u9KKrtF9SKezGkb8jBwtpmRgRlTi2qvPaFhEEJN5fwEBXSgZYiIY6huuhYIuFLA4SK+Xi8014clCqrdEDm0uo8OigSgaJ
        R7gwgudHcM/2IytXmXxJSYXorfn4DN+pmixHO6y8MIIBHQYJKoZIhvcNAQcBoIIBDgSCAQowggEGMIIBAgYLKoZIhvcNAQwKAQKggbQwgbEwHA
        YKKoZIhvcNAQwBAzAOBAgPfP+oUAvpawICCAAEgZB57QGvtlJAm6FlLY85cw4A2Q38lGvM509ahueau495sll8PkG7VoOgyqNPPsYXB1GIG32m
        3HKtR/i/i1XdWd2KJZiQEYIQxYjCoI7yzdYT0n9EQ4GHQK9eXhfbKo0Wng8Z45582baZoR+P7wfsWamLae/ICyUQyg4r36rmAL5822yptrZESV
        Jnv1VBVjieKEExPDAVBgkqhkiG9w0BCRQxCB4GAG8AbgBlMCMGCSqGSIb3DQEJFTEWBBRztFjQf0FcIP/nVGTOfoAeaQ8hHDAxMCEwCQYFKw4D
        AhoFAAQUdYtvz2Y666lQaQ4RJeBV9b/tjxoECEhYh9+akYxSAgIIAA==
        """
        case .two: """
        MIIDXQIBAzCCAyMGCSqGSIb3DQEHAaCCAxQEggMQMIIDDDCCAecGCSqGSIb3DQEHBqCCAdgwggHUAgEAMIIBzQYJKoZIhvcNAQcBMBwGCiqGSI
        b3DQEMAQYwDgQIjbFFBvVHqSoCAggAgIIBoKXdC0Dk3PLX8Yq43yhoa1Po0O7jPYNt/Lp3fB6UUYWVOBs+xrvWff9AqVLfLljmG/c/13e9SYwx
        W/739k3AC8iMYzOOnFTBfg5Xs8sHD3yl4SQ/+K5MlE/hqoRAmqpa8taad2RVStnxogMZ0NlOu8cM34oTB85U7TZJdb4sBKyUvtnbBBvLwzX8hz
        ZcmXB7RGsxqEUw5PJtYckly+EYLNMuQ+PVuyyHQO1T6JNcQWUpiD53q0iac8EXk1ZpWops247cjBRzIp1xadtJ6mOnJQyodBJdaF6a5MpsrZUs
        uElLm8EhTdaUMYQM6ZKoOxNJv0NZ3WqU8icUDfsJF5TFbZsZYdwJ42flYULLXGJ+8aTo65msUyI051Cnu6rf6iti4144jtaTELbPGOHTW7Sdo5
        QcjWjqTVzGreNmzbA3CUgLELI5Emp60GKY7filJxaWg8NKCxFCjg5rb7L/RKzYbtr9MFXUYyvR7ABria3e+cj8Nu6ROQKs0B2hbOGXo/Syg7MF
        +l1U/ShSOBe9c5EeQ6dmySZdd1rImpKOvfhF9iQZMIIBHQYJKoZIhvcNAQcBoIIBDgSCAQowggEGMIIBAgYLKoZIhvcNAQwKAQKggbQwgbEwHA
        YKKoZIhvcNAQwBAzAOBAjNo1jljj+hVgICCAAEgZBpsuM3byYfNCxAhOrzmB+ExFp1t4QdzgJ8hB7EmrYrQ/Kbl8Q6L8eIDtGiq236QfTIFT7s
        tFerVLTAXwcdO4aXOQIWt02zxTVPNUM4g4qngYs4cCISw6bJmgV4HRUihpAYoovZOzSwW37bnRsHqs2iJIQOVsZPN6mtJdzAomksXLG+5ojRkj
        uR2In/zkOAqQ8xPDAVBgkqhkiG9w0BCRQxCB4GAHQAdwBvMCMGCSqGSIb3DQEJFTEWBBT47fKprhkzvKQ35x5DCGE61UyjkDAxMCEwCQYFKw4D
        AhoFAAQUmNp5hE+y8XN3o6SawQbZzaZ7p/sECL35pY66WKMBAgIIAA==
        """
        }
    }

    private func identity() throws -> SecIdentity {
        var items: CFArray?
        let data = try #require(Data(base64Encoded: file, options: .ignoreUnknownCharacters))
        let status = SecPKCS12Import(data as CFData, [kSecImportExportPassphrase: "test"] as CFDictionary, &items)
        let first = try #require((items as? [[CFString: Any]])?.first, "import: \(status)")
        return first[kSecImportItemIdentity] as! SecIdentity
    }

    func fingerprint() throws -> Data {
        var certificate: SecCertificate?
        SecIdentityCopyCertificate(try identity(), &certificate)
        return Data(SHA256.hash(data: SecCertificateCopyData(try #require(certificate)) as Data))
    }

    fileprivate func tls() throws -> NWProtocolTLS.Options {
        let tls = NWProtocolTLS.Options(), options = tls.securityProtocolOptions
        sec_protocol_options_set_local_identity(options, try #require(sec_identity_create(try identity())))
        sec_protocol_options_set_max_tls_protocol_version(options, .TLSv12)
        sec_protocol_options_set_tls_resumption_enabled(options, true)
        sec_protocol_options_set_tls_tickets_enabled(options, true)
        return tls
    }
}

/// One address that can lead to a different server later: what a phone sees when another device
/// answers for the computer. It passes the bytes on and never opens the TLS.
final class StubSwitch: @unchecked Sendable {
    private let listener: NWListener
    private let queue = DispatchQueue(label: "stub-switch")
    private let lock = NSLock()
    private var target: UInt16

    var address: String { "https://0.0.0.0:\(listener.port?.rawValue ?? 0)" }

    init(to server: StubServer) async throws {
        target = server.port
        listener = try NWListener(using: .tcp)
        listener.newConnectionHandler = { [weak self] in self?.connect($0) }
        try await withCheckedThrowingContinuation { (ready: CheckedContinuation<Void, Error>) in
            listener.stateUpdateHandler = { [listener] state in
                switch state {
                case .ready: listener.stateUpdateHandler = nil; ready.resume()
                case let .failed(error): listener.stateUpdateHandler = nil; ready.resume(throwing: error)
                default: break
                }
            }
            listener.start(queue: queue)
        }
    }

    deinit { listener.cancel() }

    func lead(to server: StubServer) { lock.withLock { target = server.port } }

    private func connect(_ near: NWConnection) {
        let port = lock.withLock { target }
        let far = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
        near.start(queue: queue)
        far.start(queue: queue)
        Self.pass(near, far)
        Self.pass(far, near)
    }

    private static func pass(_ from: NWConnection, _ to: NWConnection) {
        from.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, done, error in
            if let data, !data.isEmpty { to.send(content: data, completion: .contentProcessed { _ in }) }
            if done || error != nil {
                to.send(content: nil, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in })
            } else {
                pass(from, to)
            }
        }
    }
}
