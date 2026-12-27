import Foundation

/// A paired project (container) on a paired Orcha. Cloud multi-project: ONE
/// pairing covers a whole deployment — every container listed by its
/// `/api/containers` is stored as a row sharing the same `baseUrl` +
/// `accessToken`, so the containers home doubles as the project switcher.
/// Rename is local-only.
struct StoredContainer: Codable, Identifiable, Equatable {
    let id: String
    var displayName: String
    var baseUrl: String
    var humanAgentId: String?
    var humanAlias: String?
    /// Short-lived QR pairing token (A2 device-token exchange is a backend follow-up;
    /// held now so the exchange has it once that ships). Absent for manual entry.
    /// NOT the auth credential — that's `accessToken`.
    var pairingToken: String?
    /// Sent as `Authorization: Bearer …` on every request when set. Saved in the Keychain, not with
    /// the row. For a cloud deployment it is the team access token (one box = one token: identical
    /// across rows sharing `baseUrl`); for a project paired with a one-time code it is this phone's
    /// own key for that project. Nil for unprotected self-host servers.
    var accessToken: String? = nil
    /// Opt-in second address (typically the computer's Tailscale name/IP) tried
    /// when `baseUrl` doesn't answer; on success the two swap so the working
    /// path stays active. Nil = single-address, the default.
    var remoteBaseUrl: String?
    var lastOpenedAt: Date = .now
    /// SHA-256 of the computer's certificate (base64url). Set = this project was paired with a
    /// one-time code (docs/phone-pairing-protocol.md): every address is https and holds the project
    /// (`PairedAddress`). The mark stays when the key is gone.
    var certificate: String?
    /// The id of this phone's key on the computer.
    var deviceId: String?

    enum CodingKeys: String, CodingKey {
        case id, displayName, baseUrl, humanAgentId, humanAlias, pairingToken, accessToken, remoteBaseUrl, lastOpenedAt
        case certificate, deviceId
    }

    /// Paired with a one-time code.
    var isPaired: Bool { certificate != nil }
    var certificateData: Data? { certificate.flatMap { Data(base64url: $0) } }
    /// The address for a screen.
    var shownAddress: String { PairedAddress.shown(baseUrl) }
    var shownRemoteAddress: String? { remoteBaseUrl.flatMap { $0.isEmpty ? nil : PairedAddress.shown($0) } }
}

/// The key stays out of every text that is made from a row.
extension StoredContainer: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    var description: String { "StoredContainer(\(id), \(PairedAddress.plain(baseUrl)))" }
    var debugDescription: String { description }
    var customMirror: Mirror { Mirror(self, children: ["id": id, "address": PairedAddress.plain(baseUrl)]) }
}

/// UserDefaults-backed store for pairings + the theme setting; the keys are in the Keychain.
/// Every load/save rebuilds `BearerTokens` and `PairedProjects`, so a request always gets the
/// credential of its project from persisted state.
struct ContainerStore {
    private let defaults: UserDefaults
    private let secrets = SecretStore()
    private static let scopeKey = "orcha_secret_scope"
    private static let key = "orcha_containers"
    private static let themeKey = "orcha_theme_mode"
    private static let skinKey = "orcha_skin_mode"

    /// `defaults` is injectable so tests can use an isolated suite.
    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    /// The Keychain keeps its items when the app is deleted. The random part in the name of an item
    /// ties it to this installation, so a new installation never finds an old key.
    private var scope: String {
        if let scope = defaults.string(forKey: Self.scopeKey) { return scope }
        if defaults === UserDefaults.standard { secrets.deleteAll() }
        let scope = UUID().uuidString
        defaults.set(scope, forKey: Self.scopeKey)
        return scope
    }

    private func account(_ id: String) -> String { "\(scope)/\(id)" }

    func load() -> [StoredContainer] {
        guard let data = defaults.data(forKey: Self.key) else { return [] }
        var containers = (try? JSONDecoder().decode([StoredContainer].self, from: data)) ?? []
        var moving = false
        for i in containers.indices {
            // An older version saved the token with the row. It moves to the Keychain now.
            if !containers[i].isPaired, let old = containers[i].accessToken, !old.isEmpty {
                moving = true
            } else {
                containers[i].accessToken = secrets.read(account(containers[i].id))
            }
        }
        if moving { save(containers) } else { register(containers) }
        return containers
    }

    /// A row without a key does not delete the saved key: the Keychain can be closed (before the first
    /// unlock) when the row is read. Only `setAccessToken` and `removeConnection` delete one.
    func save(_ containers: [StoredContainer]) {
        let ordered = containers.sorted { $0.lastOpenedAt > $1.lastOpenedAt }
        let rows = ordered.map { row in
            var row = row
            if let token = row.accessToken, !token.isEmpty {
                let account = account(row.id)
                let saved = secrets.read(account) == token || secrets.write(token, for: account)
                // A pasted cloud token that the Keychain does not take stays with the row, as before.
                // The key of a paired project never does.
                if saved || row.isPaired { row.accessToken = nil }
            }
            return row
        }
        if let data = try? JSONEncoder().encode(rows) {
            defaults.set(data, forKey: Self.key)
        }
        register(ordered)
    }

    private func register(_ containers: [StoredContainer]) {
        BearerTokens.rebuild(from: containers)
        PairedProjects.rebuild(from: containers, store: scope)
    }

    /// Saves a new pairing: address, certificate and key together. Nil when the Keychain did not take
    /// the key; then nothing changed.
    func savePaired(_ container: StoredContainer) -> [StoredContainer]? {
        guard container.isPaired, let key = container.accessToken, !key.isEmpty,
              secrets.write(key, for: account(container.id)) else { return nil }
        return upsert(container)
    }

    func upsert(_ container: StoredContainer) -> [StoredContainer] {
        var next = load().filter { $0.id != container.id }
        next.insert(container, at: 0)
        save(next)
        return next
    }

    /// Cloud multi-project: disconnecting a project disconnects its whole
    /// connection — every row sharing the base URL — otherwise the next
    /// discovery pass would just re-add the "forgotten" project.
    func removeConnection(of id: String) -> [StoredContainer] {
        let all = load()
        guard let base = all.first(where: { $0.id == id })?.baseUrl else { return all }
        let next = all.filter { $0.baseUrl != base }
        for gone in all where gone.baseUrl == base { secrets.delete(account(gone.id)) }
        save(next)
        return next
    }

    func setRemoteUrl(_ id: String, to url: String?) -> [StoredContainer] {
        var next = load()
        if let i = next.firstIndex(where: { $0.id == id }) {
            next[i].remoteBaseUrl = url
        }
        save(next)
        return next
    }

    /// One box = one team token: applies to every project sharing the address,
    /// so the registry never sees two credentials for one base URL.
    func setAccessToken(_ id: String, to token: String?) -> [StoredContainer] {
        var next = load()
        // A paired project gets its key from a pairing only.
        guard let row = next.first(where: { $0.id == id }), !row.isPaired else { return next }
        let base = row.baseUrl
        let cleaned = token?.trimmingCharacters(in: .whitespacesAndNewlines)
        for i in next.indices where next[i].baseUrl == base {
            next[i].accessToken = (cleaned?.isEmpty ?? true) ? nil : cleaned
            if next[i].accessToken == nil { secrets.delete(account(next[i].id)) }
        }
        save(next)
        return next
    }

    func rename(_ id: String, to name: String) -> [StoredContainer] {
        var next = load()
        if let i = next.firstIndex(where: { $0.id == id }) {
            next[i].displayName = name
        }
        save(next)
        return next
    }

    func loadThemeMode() -> ThemeMode {
        ThemeMode(rawValue: defaults.string(forKey: Self.themeKey) ?? "auto") ?? .auto
    }

    func saveThemeMode(_ mode: ThemeMode) {
        defaults.set(mode.rawValue, forKey: Self.themeKey)
    }

    func loadSkinMode() -> SkinMode {
        SkinMode(rawValue: defaults.string(forKey: Self.skinKey) ?? "classic") ?? .classic
    }

    func loadNotificationsEnabled() -> Bool {
        defaults.bool(forKey: "orcha_notifications_enabled")
    }

    /// "Catch me up": the workspace digest as of the human's last look, per
    /// container, so the next open can brief the delta.
    func lastSeen(for id: String) -> (digest: String, at: Date)? {
        guard let digest = defaults.string(forKey: "orcha_seen_digest_\(id)"),
              let at = defaults.object(forKey: "orcha_seen_at_\(id)") as? Date else { return nil }
        return (digest, at)
    }

    func saveLastSeen(_ digest: String, for id: String) {
        defaults.set(digest, forKey: "orcha_seen_digest_\(id)")
        defaults.set(Date.now, forKey: "orcha_seen_at_\(id)")
    }

    /// The part of the Workflows tab the person used last in this project. The first time: Workflows.
    func workflowsPart(for id: String) -> WorkflowsPart {
        defaults.string(forKey: "orcha_workflows_part_\(id)").flatMap(WorkflowsPart.init) ?? .workflows
    }

    func saveWorkflowsPart(_ part: WorkflowsPart, for id: String) {
        defaults.set(part.rawValue, forKey: "orcha_workflows_part_\(id)")
    }

    func saveNotificationsEnabled(_ enabled: Bool) {
        defaults.set(enabled, forKey: "orcha_notifications_enabled")
    }

    func saveSkinMode(_ skin: SkinMode) {
        defaults.set(skin.rawValue, forKey: Self.skinKey)
    }
}

extension StoredContainer {
    /// The person of this phone in a project that was never opened: the one with the name that the
    /// connection uses (the same person across the projects of a computer), else the only person.
    /// It never guesses between more people.
    func withPerson(from snap: ContainerSnapshot) -> StoredContainer {
        guard humanAgentId == nil else { return self }
        let people = snap.agents.filter { $0.kind == "human" }
        guard let person = people.first(where: { $0.alias == humanAlias }) ?? (people.count == 1 ? people.first : nil) else { return self }
        var found = self
        found.humanAgentId = person.id
        found.humanAlias = person.alias
        return found
    }
}
