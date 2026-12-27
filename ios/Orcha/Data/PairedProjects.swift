import Foundation
import os

/// The saved address of a project that this phone paired with a one-time code:
/// `https://<project id>@host:port`. One computer can hold more projects behind one address, and
/// each has its own key. With the project in the address, every call that carries an address also
/// says which project it is for, so it always gets that project's key and certificate.
enum PairedAddress {
    static func make(_ address: String, project: String) -> String? {
        guard var parts = URLComponents(string: address), parts.scheme == "https", let host = parts.host, !host.isEmpty,
              !project.isEmpty else { return nil }
        parts.user = project
        parts.password = nil
        parts.path = ""
        parts.query = nil
        parts.fragment = nil
        return parts.string
    }

    /// The project of a paired address. Nil for every other address.
    static func project(in base: String) -> String? {
        guard base.hasPrefix("https://"), base.contains("@") else { return nil }
        return URLComponents(string: base)?.user
    }

    /// The address as the person knows it, and as the request uses it: without the project.
    static func plain(_ base: String) -> String {
        guard project(in: base) != nil, var parts = URLComponents(string: base) else { return base }
        parts.user = nil
        return parts.string ?? base
    }

    /// The address without `https://`, for a screen.
    static func shown(_ base: String) -> String {
        project(in: base) == nil ? base : String(plain(base).dropFirst("https://".count))
    }
}

/// Why a paired project cannot answer until the person does something. The key and the certificate
/// stay saved in all three cases.
enum PairAgain: Equatable, Sendable {
    /// The computer answered 401. The automatic calls stop until "Try again" or a new pairing.
    case refused
    /// The project came from a backup: this phone has no key for it. Nothing is sent.
    case noKey
    /// A computer with a different certificate answered. Nothing was sent to it.
    case otherComputer
}

/// What the connections need to know about the projects that were paired with a one-time code: the
/// addresses, the certificate and the key of each. A projection of the saved projects, as
/// `BearerTokens` is for the others.
enum PairedProjects {
    struct Entry: Sendable {
        let id: String
        let addresses: [String]
        let certificate: Data
        let key: String?
    }

    private struct State {
        var byStore: [String: [String: Entry]] = [:]
        /// The key that a computer refused, by project. A new key starts the calls again.
        var refused: [String: String] = [:]
        var onRefused: (@Sendable (String) -> Void)?
    }

    private static let state = OSAllocatedUnfairLock(initialState: State())

    /// `store` keeps the projects of two stores apart (the app has one, each test has its own).
    static func rebuild(from containers: [StoredContainer], store: String) {
        let entries = containers.compactMap { row -> Entry? in
            guard let certificate = row.certificateData else { return nil }
            return Entry(id: row.id, addresses: [row.baseUrl, row.remoteBaseUrl].compactMap { $0 },
                         certificate: certificate, key: row.accessToken)
        }
        let left = state.withLock { state -> Set<Data> in
            state.byStore[store] = entries.isEmpty ? nil : Dictionary(entries.map { ($0.id, $0) }) { $1 }
            return Set(state.byStore.values.flatMap { $0.values.map(\.certificate) })
        }
        ProjectConnection.keepSessions(for: left)
    }

    /// The project of this address, only when the address is one of its saved ones.
    static func entry(for base: String) -> Entry? {
        guard let id = PairedAddress.project(in: base) else { return nil }
        return state.withLock { state in
            state.byStore.values.lazy.compactMap { $0[id] }.first { $0.addresses.contains(base) }
        }
    }

    static func isRefused(_ entry: Entry) -> Bool {
        state.withLock { entry.key != nil && $0.refused[entry.id] == entry.key }
    }

    /// The computer answered 401 to this key.
    static func refuse(_ entry: Entry) {
        guard let key = entry.key else { return }
        let tell = state.withLock { state -> (@Sendable (String) -> Void)? in
            guard state.refused[entry.id] != key else { return nil }
            state.refused[entry.id] = key
            return state.onRefused
        }
        tell?(entry.id)
    }

    /// "Try again": the next call goes out with the same key.
    static func allow(_ id: String) {
        state.withLock { $0.refused[id] = nil }
    }

    static func onRefused(_ tell: @escaping @Sendable (String) -> Void) {
        state.withLock { $0.onRefused = tell }
    }
}
