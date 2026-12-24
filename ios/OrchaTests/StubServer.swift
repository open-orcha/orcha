import Foundation
import Network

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
    struct Response { var status = 200; var json = "{}" }

    private let listener: NWListener
    private let queue = DispatchQueue(label: "stub-server")
    private let lock = NSLock()
    private var log: [Request] = []
    private let answer: @Sendable (Request) -> Response

    var base: String { "http://127.0.0.1:\(listener.port?.rawValue ?? 0)" }
    var requests: [Request] { lock.withLock { log } }

    init(_ answer: @escaping @Sendable (Request) -> Response) async throws {
        self.answer = answer
        let parameters = NWParameters.tcp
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
            let head = "HTTP/1.1 \(response.status) Stub\r\nContent-Type: application/json\r\n"
                + "Content-Length: \(body.count)\r\nConnection: close\r\n\r\n"
            connection.send(content: Data(head.utf8) + body, completion: .contentProcessed { _ in connection.cancel() })
        }
    }
}
