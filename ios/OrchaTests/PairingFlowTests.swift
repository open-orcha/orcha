import SwiftUI
import Testing
import UIKit
@testable import Orcha

/// "Enter address manually" on the empty Projects screen opens the form without the scanner first.
/// QA found it dead in PR #546: the screen set a switch that no sheet read.
@MainActor @Suite struct PairingFlowTests {
    private final class Switches: ObservableObject {
        @Published var scanning = false
        @Published var typing = false
    }

    private struct Host: View {
        @ObservedObject var switches: Switches
        var body: some View {
            Color.clear.pairingFlow(scanning: $switches.scanning, typing: $switches.typing)
        }
    }

    @Test func theAddressFormOpensFromTheCallersSwitch() async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let model = AppModel(store: ContainerStore(defaults: UserDefaults(suiteName: "pairing-\(UUID().uuidString)")!))
        let switches = Switches()
        let window = UIWindow(windowScene: scene)
        let host = UIHostingController(rootView: Host(switches: switches).environment(model))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        try await Task.sleep(for: .milliseconds(100))
        #expect(host.presentedViewController == nil)
        switches.typing = true
        for _ in 0..<250 where host.presentedViewController == nil { try await Task.sleep(for: .milliseconds(20)) }
        #expect(host.presentedViewController != nil)
        switches.typing = false
        for _ in 0..<250 where host.presentedViewController != nil { try await Task.sleep(for: .milliseconds(20)) }
        #expect(host.presentedViewController == nil)
    }
}
