import CryptoKit
import Foundation
import os

/// The one place where the app makes a request for a project and sends it: reads, writes, uploads,
/// images, live streams and the background check.
///
/// A project that was paired with a one-time code (docs/phone-pairing-protocol.md) has its own rules:
/// only https, only a saved address, only the saved certificate, no redirects. Its sessions accept one
/// certificate and nothing else, from their first connection to their last. So a connection that TLS
/// resumes, where iOS does not ask about the certificate again, can only be one with that certificate.
/// All other projects keep the plain sessions.
enum ProjectConnection {
    enum Kind: Hashable, Sendable {
        /// Reads and small writes.
        case normal
        /// An upload, or a call with its own time limit.
        case long
        /// A live stream: no time limit. The server ends it.
        case stream

        fileprivate var configuration: URLSessionConfiguration {
            let config = URLSessionConfiguration.ephemeral
            switch self {
            case .normal:
                config.timeoutIntervalForRequest = 10
                config.timeoutIntervalForResource = 20
            case .long: break
            case .stream:
                config.timeoutIntervalForRequest = .infinity
                config.timeoutIntervalForResource = .infinity
            }
            return config
        }
    }

    // MARK: requests

    /// A request with the sign-in of its project. For a paired project it throws, and nothing is sent,
    /// when the phone has no key, when the computer refused the key, or when the address is not saved.
    static func request(_ base: String, _ path: String, token: String? = nil) throws -> URLRequest {
        guard PairedAddress.project(in: base) != nil else {
            guard let url = URL(string: base + path) else { throw URLError(.badURL) }
            var request = URLRequest(url: url)
            if let token = token ?? BearerTokens.token(for: base) {
                request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            }
            return request
        }
        guard let project = PairedProjects.entry(for: base), let key = project.key else {
            throw OrchaAuthRequiredError(pairAgain: .noKey)
        }
        guard !PairedProjects.isRefused(project) else { throw OrchaAuthRequiredError(pairAgain: .refused) }
        let address = PairedAddress.plain(base)
        // The path can come from an answer. It must never change the host.
        guard path.hasPrefix("/"), let url = URL(string: address + path), let home = URL(string: address),
              url.scheme == "https", url.host == home.host, url.port == home.port, url.user == nil else { throw URLError(.badURL) }
        var request = URLRequest(url: url)
        request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        return request
    }

    static func data(for request: URLRequest, base: String, _ kind: Kind = .normal) async throws -> (Data, URLResponse) {
        let session = try session(for: base, kind)
        do {
            return try await session.data(for: request)
        } catch {
            throw explained(error, session)
        }
    }

    static func bytes(for request: URLRequest, base: String) async throws -> (URLSession.AsyncBytes, URLResponse) {
        let session = try session(for: base, .stream)
        do {
            // The gate is also the delegate of the task: without it, `bytes` asks nobody about the certificate.
            return try await session.bytes(for: request, delegate: session.delegate as? CertificateGate)
        } catch {
            throw explained(error, session)
        }
    }

    /// Throws when the answer asks for a new sign-in. For a paired project only a 401 does; it also
    /// stops the calls of that project. For the others see `OrchaApiClient.perimeterIntercepted`.
    static func checkSignIn(_ base: String, _ http: HTTPURLResponse, _ body: Data) throws {
        if PairedAddress.project(in: base) != nil {
            guard http.statusCode == 401 else { return }
            if let project = PairedProjects.entry(for: base) { PairedProjects.refuse(project) }
            throw OrchaAuthRequiredError(pairAgain: .refused)
        }
        if OrchaApiClient.perimeterIntercepted(
            status: http.statusCode, contentType: http.value(forHTTPHeaderField: "Content-Type"), body: body
        ) {
            throw OrchaAuthRequiredError()
        }
    }

    // MARK: sessions

    private struct Key: Hashable { let kind: Kind; let certificate: Data? }
    private static let sessions = OSAllocatedUnfairLock(initialState: [Key: URLSession]())

    private static func session(for base: String, _ kind: Kind) throws -> URLSession {
        var certificate: Data?
        if PairedAddress.project(in: base) != nil {
            guard let project = PairedProjects.entry(for: base) else { throw OrchaAuthRequiredError(pairAgain: .noKey) }
            certificate = project.certificate
        }
        let key = Key(kind: kind, certificate: certificate)
        return sessions.withLock { sessions in
            if let session = sessions[key] { return session }
            let session = certificate.map { pinned($0, kind.configuration) } ?? URLSession(configuration: kind.configuration)
            sessions[key] = session
            return session
        }
    }

    /// A session that accepts only this certificate.
    static func pinned(_ certificate: Data, _ configuration: URLSessionConfiguration) -> URLSession {
        configuration.tlsMinimumSupportedProtocolVersion = .TLSv12
        return URLSession(configuration: configuration, delegate: CertificateGate(accepts: certificate), delegateQueue: nil)
    }

    /// Ends the sessions of computers that no saved project uses.
    static func keepSessions(for certificates: Set<Data>) {
        let ended = sessions.withLock { sessions in
            let old = sessions.filter { key, _ in key.certificate.map { !certificates.contains($0) } ?? false }
            old.keys.forEach { sessions[$0] = nil }
            return Array(old.values)
        }
        ended.forEach { $0.invalidateAndCancel() }
    }

    /// iOS reports a refused certificate as a cancelled call.
    private static func explained(_ error: Error, _ session: URLSession) -> Error {
        guard (error as? URLError)?.code == .cancelled, !Task.isCancelled,
              let gate = session.delegate as? CertificateGate, gate.refusedOne else { return error }
        return OrchaAuthRequiredError(pairAgain: .otherComputer)
    }
}

/// Asks one question about each new TLS connection: is this the certificate? It does not check the
/// name, the issuer or the dates (the certificate is the computer's own), and it never says yes to a
/// second certificate. It follows no redirects.
final class CertificateGate: NSObject, URLSessionDelegate, URLSessionTaskDelegate, Sendable {
    private struct State { var accepts: Data?; var refusedOne = false }
    private let state: OSAllocatedUnfairLock<State>

    /// Without a certificate it takes the first one that it sees, and then only that one. Only a
    /// pairing with a typed code does this: there the code proves the certificate.
    init(accepts certificate: Data?) {
        state = OSAllocatedUnfairLock(initialState: State(accepts: certificate))
    }

    /// The certificate of this session: SHA-256 of its DER form.
    var certificate: Data? { state.withLock { $0.accepts } }
    /// The last connection had a different certificate.
    var refusedOne: Bool { state.withLock { $0.refusedOne } }

    static func fingerprint(_ trust: SecTrust) -> Data? {
        guard let leaf = (SecTrustCopyCertificateChain(trust) as? [SecCertificate])?.first else { return nil }
        return Data(SHA256.hash(data: SecCertificateCopyData(leaf) as Data))
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        decide(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        decide(challenge, completionHandler)
    }

    private func decide(_ challenge: URLAuthenticationChallenge,
                        _ completionHandler: (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust, let seen = Self.fingerprint(trust) else {
            return completionHandler(.cancelAuthenticationChallenge, nil)
        }
        let accepted = state.withLock { state in
            if state.accepts == nil { state.accepts = seen }
            state.refusedOne = state.accepts != seen
            return !state.refusedOne
        }
        completionHandler(accepted ? .useCredential : .cancelAuthenticationChallenge, accepted ? URLCredential(trust: trust) : nil)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
