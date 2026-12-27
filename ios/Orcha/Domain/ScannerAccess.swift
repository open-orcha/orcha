import AVFoundation
import VisionKit

/// What the QR scanner can do now. The permission decides, not `DataScannerViewController.isAvailable`:
/// that value does not say why there is no scan, and on iOS 27.3 it is true before the person has answered.
/// The app asks before the scanner opens, so the camera does not start behind the question of iOS.
enum ScannerAccess: Equatable {
    /// iOS shows its question, or is about to.
    case asking
    case ready
    /// The person said no. Settings has the switch, because the app asked.
    case denied
    /// This device has no scanner, a rule on it (Screen Time, a company) forbids the camera, or the scan
    /// did not start. No switch in Settings helps.
    case unusable

    init(isSupported: Bool, permission: AVAuthorizationStatus) {
        self = switch (isSupported, permission) {
        case (false, _), (_, .restricted): .unusable
        case (_, .authorized): .ready
        case (_, .denied): .denied
        case (_, .notDetermined): .asking
        @unknown default: .unusable
        }
    }
}

/// The two questions to iOS about the camera. A test gives its own answers.
@MainActor
struct ScannerCamera {
    var isSupported: () -> Bool = { DataScannerViewController.isSupported }
    var permission: () -> AVAuthorizationStatus = { AVCaptureDevice.authorizationStatus(for: .video) }
    var ask: () async -> Void = { _ = await AVCaptureDevice.requestAccess(for: .video) }

    var access: ScannerAccess { ScannerAccess(isSupported: isSupported(), permission: permission()) }

    /// Asks the person one time: iOS shows its question only while there is no answer yet.
    func settle() async -> ScannerAccess {
        if access == .asking { await ask() }
        return access
    }
}
