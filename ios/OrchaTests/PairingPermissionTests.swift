import AVFoundation
import Foundation
import Testing
@testable import Orcha

/// The two questions of iOS that a new phone shows during a pairing: the camera and the local network.
@MainActor @Suite struct PairingPermissionTests {
    /// A phone that gives `answer` when the app asks for the camera.
    private final class Phone {
        var permission: AVAuthorizationStatus
        let answer: AVAuthorizationStatus
        var asked = 0
        init(_ permission: AVAuthorizationStatus, answer: AVAuthorizationStatus = .denied) {
            self.permission = permission
            self.answer = answer
        }
        func camera(isSupported: Bool = true) -> ScannerCamera {
            ScannerCamera(isSupported: { isSupported }, permission: { self.permission }, ask: { self.asked += 1; self.permission = self.answer })
        }
    }

    @Test func aNewPhoneIsAskedForTheCamera() async {
        let yes = Phone(.notDetermined, answer: .authorized), no = Phone(.notDetermined, answer: .denied)
        #expect(yes.camera().access == .asking && no.camera().access == .asking)
        #expect(await yes.camera().settle() == .ready)
        #expect(await no.camera().settle() == .denied)
        #expect(yes.asked == 1 && no.asked == 1)
    }

    @Test func anAnswerIsNotAskedAgain() async {
        for (permission, access) in [(AVAuthorizationStatus.authorized, ScannerAccess.ready), (.denied, .denied), (.restricted, .unusable)] {
            let phone = Phone(permission)
            #expect(await phone.camera().settle() == access)
            #expect(phone.asked == 0)
        }
        let old = Phone(.notDetermined)
        #expect(await old.camera(isSupported: false).settle() == .unusable)
        #expect(old.asked == 0)
    }

    @Test func theSwitchInSettingsCounts() async {
        let phone = Phone(.denied)
        #expect(await phone.camera().settle() == .denied)
        phone.permission = .authorized
        #expect(phone.camera().access == .ready)
    }

    // MARK: the local network

    @Test func thePairingWaitsUntilThePersonAllowsIt() async {
        // iOS blocks the app for longer than the grace. The screen says so one time, then the person allows it.
        var looks = 0, told = 0
        let start = ContinuousClock.now
        #expect(await LocalNetwork.settle(blocked: { start.duration(to: .now) < .milliseconds(600) }, onBlocked: { told += 1 }, grace: .milliseconds(200)))
        #expect(told == 1)
        // The first look knows nothing yet.
        #expect(await LocalNetwork.settle(blocked: { looks += 1; return looks < 3 ? nil : looks < 9 }, onBlocked: { told += 1 }))
        #expect(told == 2)
    }

    @Test func aPersonWhoDoesNotAllowItGetsAnEnd() async {
        var told = 0
        #expect(await !LocalNetwork.settle(blocked: { true }, onBlocked: { told += 1 }, grace: .milliseconds(100), limit: .milliseconds(400)))
        #expect(told == 1)
        // Closing the screen ends the wait.
        let wait = Task { await LocalNetwork.settle(blocked: { true }, onBlocked: {}) }
        wait.cancel()
        #expect(await !wait.value)
    }

    @Test func aComputerThatSleepsIsNotABlock() async {
        #expect(await LocalNetwork.settle(blocked: { nil }, onBlocked: { Issue.record("not a block") }, grace: .milliseconds(300)))
    }

    @Test func anOpenNetworkIsNotBlocked() async throws {
        let server = try await StubServer { _ in .init(json: "{}") }
        #expect(await LocalNetwork.opens("https://127.0.0.1:\(server.port)") { Issue.record("not a block") })
        #expect(await LocalNetwork.opens("https://127.0.0.1:1") { Issue.record("not a block") })   // refused, so not blocked
    }

    // MARK: the words

    @Test func eachNetworkErrorHasItsOwnWords() {
        let errors: [(URLError.Code, PairingFailure)] = [
            (.secureConnectionFailed, .notSecure), (.notConnectedToInternet, .phoneOffline), (.cannotConnectToHost, .nothingThere),
            (.cannotFindHost, .unknownName), (.dnsLookupFailed, .unknownName), (.timedOut, .noAnswer), (.networkConnectionLost, .noAnswer),
        ]
        for (code, failure) in errors { #expect(PairingFailure(URLError(code)) == failure, "\(code)") }
        #expect(PairingFailure(CocoaError(.fileNoSuchFile)) == .noAnswer)
        let all: [PairingFailure] = [.localNetworkOff, .phoneOffline, .nothingThere, .unknownName, .noAnswer, .notSecure]
        #expect(Set(all.map(\.localizedDescription)).count == all.count)
        #expect(all.allSatisfy { !$0.endsCode })   // the same code still works
        #expect(PairingFailure.localNetworkOff.localizedDescription.contains("turn on Local Network"))
        #expect(PairingWords.allowLocalNetwork.contains("tap Allow") && PairingWords.allowLocalNetwork.contains("turn on Local Network"))
    }

    @Test func aRefusedPortSaysSo() async {
        await #expect(throws: PairingFailure.nothingThere) {
            try await PairingClient.pair("https://127.0.0.1:1", code: "ABCD2345", certificate: nil, replaces: "", label: "x")
        }
    }

    @Test func theCodeKeepsItsDash() {
        #expect(PhonePairing.shown("ABCD2345") == "ABCD-2345")
        #expect(PhonePairing.code(PhonePairing.shown("ABCD2345")) == "ABCD2345")
    }
}
