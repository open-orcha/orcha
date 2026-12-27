import CommonCrypto
import CryptoKit
import Foundation

/// The texts and numbers of the phone pairing protocol (docs/phone-pairing-protocol.md, version 1).
/// Pure: `PairingClient` sends the calls. The tests check it against
/// tests/data/phone_pairing_vectors.json.
enum PhonePairing {
    static let version = 1
    static let iterations = 600_000...5_000_000
    static let nonceBytes = 32
    /// From sending `start` to the full answer of `finish`.
    static let tryLimit: Duration = .seconds(60)
    /// From the first use of a code. After it the phone forgets the code.
    static let codeLimit: Duration = .seconds(300)

    private static let alphabet = Set("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")

    /// A typed or scanned code in its one form, or nil when it cannot be a code. So a slip does not
    /// use up a try on the computer.
    static func code(_ typed: String) -> String? {
        let code = typed.uppercased().filter { !$0.isWhitespace && !"-–—".contains($0) }
        return code.count == 8 && code.allSatisfy(alphabet.contains) ? code : nil
    }

    /// The code as the computer shows it: ABCD-2345.
    static func shown(_ code: String) -> String {
        "\(code.prefix(4))-\(code.dropFirst(4))"
    }

    /// 1 to 80 Unicode code points without control characters.
    static func label(_ name: String) -> String {
        var scalars = String.UnicodeScalarView()
        for scalar in name.unicodeScalars where scalar.properties.generalCategory != .control && scalars.count < 80 {
            scalars.append(scalar)
        }
        let label = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        return label.isEmpty ? "iPhone" : label
    }

    /// LP(x): the length in 4 bytes, then the bytes.
    private static func lp(_ parts: [Data]) -> Data {
        parts.reduce(into: Data()) { out, part in
            withUnsafeBytes(of: UInt32(part.count).bigEndian) { out.append(contentsOf: $0) }
            out.append(part)
        }
    }

    /// K (4.2). Slow on purpose: call it away from the main thread.
    static func key(code: String, serverNonce: Data, clientNonce: Data, certificate: Data, iterations: Int) -> SymmetricKey? {
        let salt = lp([Data("orcha-pair-v1".utf8), serverNonce, clientNonce, certificate])
        let password = Array(code.utf8).map { CChar(bitPattern: $0) }
        var key = [UInt8](repeating: 0, count: 32)
        let status = salt.withUnsafeBytes { salt in
            CCKeyDerivationPBKDF(
                CCPBKDFAlgorithm(kCCPBKDF2), password, password.count,
                salt.bindMemory(to: UInt8.self).baseAddress, salt.count,
                CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(iterations), &key, key.count)
        }
        return status == kCCSuccess ? SymmetricKey(data: key) : nil
    }

    static func phoneProof(_ key: SymmetricKey, session: String, label: String, replaces: String, platform: String = "ios") -> Data {
        let text = lp(["phone", session, label, platform, replaces].map { Data($0.utf8) })
        return Data(HMAC<SHA256>.authenticationCode(for: text, using: key))
    }

    /// Compares in constant time.
    static func isComputerProof(_ proof: Data, _ key: SymmetricKey, session: String, phoneKey: String, deviceId: String,
                                containerId: String, humanAgentId: String) -> Bool {
        let text = lp(["mac", session, phoneKey, deviceId, containerId, humanAgentId].map { Data($0.utf8) })
        return HMAC<SHA256>.isValidAuthenticationCode(proof, authenticating: text, using: key)
    }
}

/// What a version 2 QR code says. The names in it are for display only.
struct ScannedPairing: Equatable {
    let address: String
    let certificate: Data
    let code: String
    let containerId: String

    init?(_ json: [String: Any]) {
        guard let address = json["baseUrl"] as? String, let url = URL(string: address), url.scheme == "https",
              let host = url.host, !host.isEmpty, url.user == nil,
              let certificate = (json["fp"] as? String).flatMap({ Data(base64url: $0) }), certificate.count == SHA256.byteCount,
              let code = (json["code"] as? String).flatMap(PhonePairing.code),
              let containerId = json["containerId"] as? String, !containerId.isEmpty else { return nil }
        self.address = "https://\(host)" + (url.port.map { ":\($0)" } ?? "")
        self.certificate = certificate
        self.code = code
        self.containerId = containerId
    }
}

/// Why a pairing did not work. Each case says what the person does next.
enum PairingFailure: Error, Equatable {
    // before the first call
    case codeShape, codeTooOld, plainAddress, needsPort, wrongPort
    // the answers of the computer (4.4)
    case notOpen, wrongCode(triesLeft: Int?), ended, sessionEnded, busy, versions, olderComputer
    // the phone's own checks
    case wrongComputer, wrongProject, tooSlow, noAnswer, computerError, notSecure, keyNotSaved
    // no way to the computer
    case localNetworkOff, phoneOffline, nothingThere, unknownName

    init(status: Int, body: Data) {
        let detail = (try? JSONSerialization.jsonObject(with: body) as? [String: Any])?["detail"] as? [String: Any]
        switch (status, detail?["reason"] as? String) {
        case (_, "not_open"): self = .notOpen
        case (_, "wrong_code"): self = .wrongCode(triesLeft: detail?["tries_left"] as? Int)
        case (_, "session_ended"): self = .sessionEnded
        case (_, "ended"): self = .ended
        case (_, "busy"), (429, _): self = .busy
        case (400, _), (413, _), (422, _), (_, "bad_request"): self = .versions
        case (404, _), (405, _): self = .olderComputer
        default: self = .computerError
        }
    }

    /// A call that got no answer.
    init(_ error: Error) {
        self = switch (error as? URLError)?.code {
        case .secureConnectionFailed: .notSecure
        case .notConnectedToInternet: .phoneOffline
        case .cannotConnectToHost: .nothingThere
        case .cannotFindHost, .dnsLookupFailed: .unknownName
        default: .noAnswer
        }
    }

    /// The code cannot work again: the form drops it.
    var endsCode: Bool {
        switch self {
        case .codeTooOld, .notOpen, .ended: true
        default: false
        }
    }
}

extension PairingFailure: LocalizedError {
    var errorDescription: String? { PairingWords.failure(self) }
}

/// The words for pairing with a one-time code, in one place.
enum PairingWords {
    static let newerCode = "This code is for a newer version of the app. Update Embodent on this phone, then scan again."
    static let onlyWithCode = "This project is paired with a code. On the computer, choose Pair a phone and use the new code."

    private static let localNetwork = "This phone does not let Embodent use your local network, so it cannot reach the computer."
    static let allowLocalNetwork = "\(localNetwork) If iOS asks, tap Allow. If it does not ask, open Settings and turn on Local Network for Embodent. Then the pairing goes on."

    static func failure(_ failure: PairingFailure) -> String {
        switch failure {
        case .codeShape: "A pairing code has 8 letters and numbers, like ABCD-2345. Check the code on the computer."
        case .codeTooOld, .ended: "This code has ended. Show a new code on the computer."
        case .plainAddress: "A pairing code needs a secure address. Leave out http://, or use the address that the computer shows with the code."
        case .needsPort: "Add the port that the computer shows with the code, for example 192.168.1.20:9004."
        case .wrongPort: "The number after the colon is the port. It is between 1 and 65535. Check it on the computer, for example 192.168.1.20:9004."
        case .notOpen: "The computer shows no code now. On the computer, choose Pair a phone."
        case let .wrongCode(left):
            "The code is not right." + (left.map { " You have \($0) \($0 == 1 ? "try" : "tries") left." } ?? "")
                + " Check the code on the computer."
        case .sessionEnded, .tooSlow: "That took too long. The same code still works. Try again."
        case .busy: "Too many phones try to pair right now. Try again in a minute."
        case .versions: "This app and the computer do not understand each other. Update Embodent on both, then try again."
        case .olderComputer: "Embodent on this computer is too old for a pairing code. Update it there, then try again."
        case .wrongComputer: "A different computer answered at this address. Nothing was saved. Check that the phone and the computer are on the same network, then show a new code and scan it."
        case .wrongProject: "The answer was for a different project than the code. Nothing was saved. Show a new code on the computer."
        case .noAnswer: "The computer did not answer. Check that it is awake, that phone access is on there, and that both are on the same network."
        case .localNetworkOff: "\(localNetwork) Open Settings, turn on Local Network for Embodent, then try again."
        case .phoneOffline: "This phone has no network connection. Connect it to the same Wi-Fi as the computer, then try again."
        case .nothingThere: "Nothing answered at this address and port. Check both on the computer, and that phone access is on there."
        case .unknownName: "This phone cannot find that address. Check it for a typing mistake, or use the numbers that the computer shows with the code."
        case .computerError: "Embodent on the computer had an error. Try again."
        case .notSecure: "There is no secure connection at this address. Use the address that the computer shows with the code. If it shows no code, update Embodent there."
        case .keyNotSaved: "This phone could not save its key. Nothing was saved. Restart the phone, then try again with a new code."
        }
    }

    /// One line, for a banner or a sheet.
    static func short(_ reason: PairAgain) -> String {
        switch reason {
        case .refused: "The computer no longer accepts this phone. Pair this phone again."
        case .noKey: "This phone has no key for this project. Pair this phone again."
        case .otherComputer: "A different computer answered. Nothing was sent to it. Pair this phone again."
        }
    }

    /// Why. What to do is in `steps`.
    static func detail(_ reason: PairAgain, project: String) -> String {
        switch reason {
        case .refused: "The computer no longer accepts this phone for \(project). Someone may have removed the phone there."
        case .noKey: "This phone no longer has its key for \(project). This can happen after a restore from a backup."
        case .otherComputer: "A different computer answered for \(project). This phone sent nothing to it. Was Embodent set up again on your computer? Then pair again. If not, check that the phone is on your own network."
        }
    }

    static let wayToCode = "On the computer, open Settings → Devices and pairing → Pair a phone."
    static let steps = [wayToCode, "Scan the new code, or type the address and code."]
    static let noAnswerNow = "The computer did not answer."
    static let computerOff = "The computer did not answer. It is off or asleep, or phone access is turned off there. This phone stays paired and connects again by itself."
}

extension Data {
    init?(base64url text: String) {
        guard !text.contains(where: { "+/=".contains($0) }) else { return nil }
        let plain = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        self.init(base64Encoded: plain + String(repeating: "=", count: (4 - plain.count % 4) % 4))
    }

    var base64url: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
