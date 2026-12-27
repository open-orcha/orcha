import Foundation
import Security

/// The sign-in keys of the projects, in the Keychain and nowhere else: only on this iPhone, not
/// synchronized and not in a backup. A background refresh can read them after the first unlock.
struct SecretStore: Sendable {
    var service = "io.openorcha.mobile.project-keys"

    private func query(_ account: String?) -> [CFString: Any] {
        var query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrSynchronizable: false,
        ]
        if let account { query[kSecAttrAccount] = account }
        return query
    }

    func read(_ account: String) -> String? {
        var query = query(account)
        query[kSecReturnData] = true
        query[kSecMatchLimit] = kSecMatchLimitOne
        var found: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess, let data = found as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    /// False when the Keychain did not take it: the caller must not say that the key is saved.
    @discardableResult
    func write(_ secret: String, for account: String) -> Bool {
        let value: [CFString: Any] = [
            kSecValueData: Data(secret.utf8),
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let changed = SecItemUpdate(query(account) as CFDictionary, value as CFDictionary)
        guard changed == errSecItemNotFound else { return changed == errSecSuccess }
        return SecItemAdd(query(account).merging(value) { $1 } as CFDictionary, nil) == errSecSuccess
    }

    func delete(_ account: String) {
        SecItemDelete(query(account) as CFDictionary)
    }

    func deleteAll() {
        SecItemDelete(query(nil) as CFDictionary)
    }
}
