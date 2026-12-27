import Foundation
import Network
import os

/// iOS keeps an app away from the computers on the Wi-Fi until the person allows it. It asks at the first
/// call, and that call fails at once. `URLSession` says only "no internet connection" then, also after a
/// "Don't Allow"; the path of a connection says the reason.
@MainActor
enum LocalNetwork {
    /// False when iOS still keeps this app away from the address. `onBlocked` runs as soon as that is
    /// known; then this waits until the person allows it, in the question or in Settings. iOS does not say
    /// if its question is on the screen, and the app stays active behind it.
    static func opens(_ address: String, onBlocked: () -> Void) async -> Bool {
        guard let url = URL(string: address), let host = url.host(), let number = UInt16(exactly: url.port ?? 443),
              let port = NWEndpoint.Port(rawValue: number) else { return true }
        let seen = OSAllocatedUnfairLock<Bool?>(initialState: nil)   // nil: not known yet
        let connection = NWConnection(host: NWEndpoint.Host(host), port: port, using: .tcp)
        connection.stateUpdateHandler = { [weak connection] state in
            switch state {
            // Also after "Allow": a computer that sleeps gives no answer, and that is not a block.
            case .setup, .preparing: seen.withLock { $0 = nil }
            case .waiting: seen.withLock { $0 = connection?.currentPath?.unsatisfiedReason == .localNetworkDenied }
            default: seen.withLock { $0 = false }
            }
        }
        connection.start(queue: .global(qos: .userInitiated))
        defer { connection.cancel() }
        return await settle(blocked: { seen.withLock { $0 } }, onBlocked: onBlocked)
    }

    /// `grace` is the time to find out; `limit` the time that the person has.
    static func settle(blocked: () -> Bool?, onBlocked: () -> Void, grace: Duration = .seconds(3), limit: Duration = .seconds(120)) async -> Bool {
        let clock = ContinuousClock(), start = clock.now
        var told = false
        while blocked() != false, !Task.isCancelled {
            if blocked() == true, !told {
                told = true
                onBlocked()
            }
            guard start.duration(to: clock.now) < (blocked() == true ? limit : grace) else { break }
            try? await Task.sleep(for: .milliseconds(100))
        }
        return blocked() != true
    }
}
