import SwiftUI
import VisionKit

/// Scan → (type the address | sign in) → connected: the screens to add a server, for the projects list
/// and for Settings (row 50). The caller owns both switches: "Enter address manually" also opens the form
/// without the scanner.
private struct PairingFlow: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var scanning: Bool
    @Binding var typing: Bool
    @State private var showTokenPrompt = false
    @State private var fromScanner = false

    /// The form opens without an older message, but with the one of the scan that opened it.
    private func opened(_ form: Bool) {
        if !form || !fromScanner { model.connectError = nil }
        fromScanner = false
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: scanning) { _, open in if open { opened(false) } }
            .onChange(of: typing) { _, open in if open { opened(true) } }
            .fullScreenCover(isPresented: $scanning) {
                ScannerScreen(
                    onManualEntry: {
                        fromScanner = true
                        scanning = false
                        typing = true
                    },
                    onTokenRequired: {
                        // Scan hit the auth perimeter: the address is captured, only
                        // a credential is missing — offer GitHub sign-in (primary)
                        // with pasted-token entry as the advanced fallback.
                        scanning = false
                        showTokenPrompt = true
                    }
                )
            }
            .sheet(isPresented: $typing) { ManualConnectSheet() }
            .sheet(isPresented: $showTokenPrompt) { AuthOptionsSheet() }
            .replaceComputerAlert(when: !scanning && !typing)
    }
}

/// A pairing never replaces a saved computer in silence: the person decides.
private struct ReplaceComputerAlert: ViewModifier {
    @Environment(AppModel.self) private var model
    let active: Bool
    let onReplaced: () -> Void

    private var project: String {
        guard let found = model.replacement else { return "" }
        return model.containers.first { $0.id == found.containerId }?.displayName ?? found.containerName
    }

    func body(content: Content) -> some View {
        content.alert(
            "This replaces the computer for \(project)",
            isPresented: Binding(get: { active && model.replacement != nil }, set: { if !$0 { model.keepComputer() } })
        ) {
            Button("Replace", role: .destructive) { if model.replaceComputer() { onReplaced() } }
            Button("Keep the saved computer", role: .cancel) { model.keepComputer() }
        } message: {
            Text("This project is saved with a different computer. Replace it only if you set up Embodent again or moved it to a new computer.")
        }
    }
}

extension View {
    func replaceComputerAlert(when active: Bool, onReplaced: @escaping () -> Void = {}) -> some View {
        modifier(ReplaceComputerAlert(active: active, onReplaced: onReplaced))
    }

    func pairingFlow(scanning: Binding<Bool>, typing: Binding<Bool>) -> some View {
        modifier(PairingFlow(scanning: scanning, typing: typing))
    }
}

/// Flow 03 — QR scanner (frame I1) with the camera-permission-denied state (I2).
/// It asks for the camera when it opens. DataScannerViewController reads the QR; payloads run through the same
/// normalize+probe path as manual entry. Cloud: when the probe hits the auth
/// perimeter, the scanner hands off to the auth options — scan → sign in with
/// GitHub (only when required) → connected.
struct ScannerScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    let onManualEntry: () -> Void
    let onTokenRequired: () -> Void
    @Environment(\.scenePhase) private var scenePhase
    var camera = ScannerCamera()
    @State private var scanned = false
    @State private var access = ScannerAccess.asking
    @State private var visit = Visit()

    /// One opening of the scanner. A scan that ends after it opens no other screen.
    private final class Visit { var closed = false }

    private func close() {
        visit.closed = true
        model.closePairing()
        dismiss()
    }

    var body: some View {
        ZStack(alignment: .topLeading) {
            if access == .asking {
                Color.black.ignoresSafeArea()   // behind the question of iOS
            } else if access == .ready {
                QRScannerRepresentable(onFailure: { access = .unusable }) { payload in
                    guard !scanned else { return }
                    scanned = true
                    Task { [visit] in
                        if await model.connect(payload) {
                            PairingHaptics.success()
                            dismiss()
                        } else if !visit.closed {
                            dismiss()
                            if model.connectNeedsToken {
                                onTokenRequired()
                            } else if model.replacement == nil {
                                onManualEntry()
                            }
                        }
                    }
                }
                .ignoresSafeArea()
                ScannerFrameOverlay(scanned: scanned, blocked: model.networkBlocked) {
                    close()
                    onManualEntry()
                }
            } else {
                // I2 — permission denied / camera unavailable
                let denied = access == .denied
                StateLayout(
                    title: denied ? "Camera access needed" : "The camera can't scan here",
                    sub: denied
                        ? "Embodent uses the camera only to read the pairing QR from your portal. Grant access in Settings, or type the address instead."
                        : "This device does not let Embodent scan a code. Type the address and the code that your computer shows.",
                    danger: true
                ) {
                    Image(systemName: "camera.slash")
                        .font(.system(size: 28, weight: .regular))
                        .foregroundStyle(p.danger)
                } actions: {
                    VStack(spacing: LSpace.s) {
                        if denied { OpenSettingsButton() }
                        LButton("Enter the address instead", icon: "keyboard", kind: denied ? .ghost : .primary) {
                            dismiss()
                            onManualEntry()
                        }
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background { PairingBackdrop() }
            }
            Button("Close", systemImage: "xmark", action: close)
                .labelStyle(.iconOnly)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(access == .ready || access == .asking ? .white : p.text)
                .frame(width: 36, height: 36)
                .background(.ultraThinMaterial, in: Circle())
                .frame(width: 44, height: 44)
                .padding(LSpace.m)
        }
        .background(.black)
        .task { access = await camera.settle() }
        .onDisappear {
            visit.closed = true
            model.closePairing()
        }
        // Back from Settings: the switch can be on now.
        .onChange(of: scenePhase) { _, phase in
            if phase == .active, access == .denied { access = camera.access }
        }
    }
}

/// The page of this app in Settings: the switches for the camera and for the local network.
struct OpenSettingsButton: View {
    var body: some View {
        LButton("Open Settings", icon: "gear", kind: .primary) {
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        }
    }
}

/// The scan starts when the camera view is on the screen. A scan that does not start says so.
private final class ScannerHost: UIViewController {
    let scanner = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], isHighlightingEnabled: true)
    var onFailure: () -> Void = {}

    override func viewDidLoad() {
        super.viewDidLoad()
        addChild(scanner)
        scanner.view.frame = view.bounds
        scanner.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(scanner.view)
        scanner.didMove(toParent: self)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !scanner.isScanning else { return }
        do { try scanner.startScanning() } catch { onFailure() }
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        scanner.stopScanning()
    }
}

private struct QRScannerRepresentable: UIViewControllerRepresentable {
    let onFailure: () -> Void
    let onScan: (String) -> Void

    func makeUIViewController(context: Context) -> ScannerHost {
        let host = ScannerHost()
        host.scanner.delegate = context.coordinator
        host.onFailure = onFailure
        return host
    }

    func updateUIViewController(_ controller: ScannerHost, context: Context) {}

    func makeCoordinator() -> Coordinator {
        Coordinator(onFailure: onFailure, onScan: onScan)
    }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onFailure: () -> Void
        let onScan: (String) -> Void

        init(onFailure: @escaping () -> Void, onScan: @escaping (String) -> Void) {
            self.onFailure = onFailure
            self.onScan = onScan
        }

        func dataScanner(_ scanner: DataScannerViewController, becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
            onFailure()
        }

        func dataScanner(_ scanner: DataScannerViewController, didAdd added: [RecognizedItem], allItems: [RecognizedItem]) {
            for item in added {
                if case let .barcode(code) = item, let value = code.payloadStringValue {
                    onScan(value)
                    return
                }
            }
        }
    }
}

/// The step between "scanned the QR" and "connected" on a protected
/// deployment, now an options sheet: the primary way in is "Sign in with
/// GitHub" — the browser round-trip mints a per-device token and pairing
/// resumes by itself. Pasting a team access token stays available, collapsed,
/// as the advanced fallback. Headline path: scan → sign in → connected.
struct AuthOptionsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    @State private var showTokenEntry = false
    @State private var token = ""
    @FocusState private var tokenFocused: Bool

    /// Just the host, for the copy — the draft may be a raw QR payload.
    private var host: String {
        guard let draft = model.connectDraft,
              let base = try? OrchaServerAddress.parse(draft).baseUrl,
              let url = URL(string: base) else { return "This Embodent" }
        return url.host ?? "This Embodent"
    }

    private var phase: DeviceAuthFlow.Phase { model.deviceAuth.phase }

    private var isFailed: Bool {
        if case .failed = phase { return true }
        return false
    }

    private var busy: Bool {
        phase == .signingIn || phase == .connecting || model.connecting
    }

    private var signInTitle: String {
        switch phase {
        case .signingIn: "Waiting for GitHub…"
        case .connecting: "Connecting…"
        default: "Sign in with GitHub"
        }
    }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollView {
                    VStack(spacing: LSpace.xl) {
                        PairingHero(subtitle: "\(host) is protected. Sign in with GitHub and this phone gets its own device token — nothing to paste.")
                        PairingStepper(current: busy ? .connect : .signIn)
                        VStack(spacing: LSpace.m) {
                            LButton(signInTitle, icon: "arrow.up.forward.app", kind: .primary) {
                                Task {
                                    if await model.signInWithGitHub() {
                                        PairingHaptics.success()
                                        dismiss()
                                    }
                                }
                            }
                            .disabled(busy)
                            .frame(maxWidth: .infinity)
                            if case let .failed(message) = phase {
                                Banner(kind: .danger, text: message)
                            }
                            tokenFallback
                        }
                    }
                    .padding(LSpace.l)
                    .frame(maxWidth: 520)
                    .frame(maxWidth: .infinity)
                }
                .background { PairingBackdrop() }
            }
            .navigationTitle("Sign in")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .onAppear { model.resetDeviceAuth() }
        .interactiveDismissDisabled(phase == .connecting)
    }

    /// The advanced path, collapsed by default: the pasted team access token —
    /// the same secure field the flow always had.
    private var tokenFallback: some View {
        LCard {
          VStack(alignment: .leading, spacing: LSpace.m) {
            PairingDisclosure(title: "Use an access token instead", icon: "key.horizontal", expanded: $showTokenEntry)
            if showTokenEntry {
                SecureField("Access token", text: $token)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($tokenFocused)
                    .pairingField(p)
                Text("Advanced: paste the team access token your admin shared. Sign-in above does this for you.")
                    .ltype(.micro)
                    .foregroundStyle(p.faint)
                LButton(model.connecting ? "Connecting…" : "Connect with token", kind: .secondary) {
                    Task {
                        guard let draft = model.connectDraft else { return }
                        if await model.connect(draft, accessToken: token) {
                            PairingHaptics.success()
                            dismiss()
                        }
                    }
                }
                .disabled(busy || token.trimmingCharacters(in: .whitespaces).isEmpty)
                if let error = model.connectError, !isFailed {
                    Banner(kind: .danger, text: error)
                }
            }
          }
        }
        .onChange(of: showTokenEntry) { _, shown in
            if shown { tokenFocused = true }
        }
    }
}

/// Flow 03 — manual entry (frame A4) + the unreachable checklist state (A3).
/// Cloud-first: the primary path is the deployed portal's address (https, no
/// port needed) plus the team access token when the deployment is protected.
/// Local self-host addresses (http, host:port) keep working unchanged.
struct ManualConnectSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    @State private var address = ""
    @State private var token = ""
    @State private var failed = false
    @State private var showSelfHostHelp = false
    @FocusState private var focus: Field?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private enum Field { case address, code, token }
    private var hasCode: Bool { !model.pairingCode.trimmingCharacters(in: .whitespaces).isEmpty }

    /// "Type the address and code" on "Pair this phone again" fills in the address: only the code is missing.
    private func isPaired(_ draft: String) -> Bool {
        model.containers.contains { $0.isPaired && $0.shownAddress == draft }
    }

    private var stepTransition: AnyTransition {
        reduceMotion ? .opacity : .asymmetric(
            insertion: .move(edge: .trailing).combined(with: .opacity),
            removal: .move(edge: .leading).combined(with: .opacity)
        )
    }

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ZStack {
                    if failed {
                        unreachable
                            .transition(stepTransition)
                    } else {
                        form
                            .transition(stepTransition)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background { PairingBackdrop() }
                .animation(reduceMotion ? nil : .lSpring, value: failed)
            }
            .navigationTitle("Pair this phone")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .onAppear {
            // A scan that bounced off the auth perimeter lands here with the
            // address already captured — only the token is missing.
            if let draft = model.connectDraft, address.isEmpty {
                address = draft
                focus = model.connectNeedsToken ? .token : hasCode ? nil : isPaired(draft) ? .code : .address
            }
        }
        .onDisappear { model.closePairing() }
        .replaceComputerAlert(when: true) {
            PairingHaptics.success()
            dismiss()
        }
    }

    private func tryConnect() {
        Task {
            let withCode = hasCode
            if await model.connect(address, accessToken: token, code: model.pairingCode) {
                PairingHaptics.success()
                dismiss()
            } else if withCode {
                failed = false   // the form shows what to do about the code
            } else {
                // needs-token: the form, with the danger banner and Sign in with GitHub. Row 18: also from the
                // checklist, when Try again now gets the sign-in demand.
                // A project that needs a code: the form too, with the reason.
                failed = !model.connectNeedsToken && model.connectError != PairingWords.onlyWithCode
            }
        }
    }

    private var form: some View {
      ScrollViewReader { page in
        ScrollView {
            VStack(spacing: LSpace.xl) {
                PairingHero(subtitle: "Your agents, approvals and reviews — in your pocket.")
                PairingStepper(current: model.connectNeedsToken ? .signIn : .address)
                VStack(alignment: .leading, spacing: LSpace.m) {
                    PairingStepCard(number: 1, title: "Scan the QR", detail: "\(PairingWords.wayToCode) Scanning fills this in for you.")
                    PairingStepCard(number: 2, title: "Or enter the address and the code", detail: "Your computer shows both, like 192.168.1.20:9004 and ABCD-2345. For a cloud deployment enter only the portal domain, like embodent.yourteam.com.")
                    VStack(spacing: LSpace.s) {
                        TextField("Address or QR payload", text: $address, prompt: Text("embodent.yourteam.com"), axis: .vertical)
                            .lineLimit(1...5)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.URL)
                            .focused($focus, equals: .address)
                            .pairingField(p, focused: focus == .address)
                            .accessibilityLabel("Address")
                            .submitLabel(.next)
                            .onSubmit { focus = .code }
                        TextField("Pairing code", text: Bindable(model).pairingCode, prompt: Text("Pairing code (example ABCD-2345)"))
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .keyboardType(.asciiCapable)
                            .textContentType(.oneTimeCode)   // iOS does not learn it
                            .focused($focus, equals: .code)
                            .pairingField(p, focused: focus == .code)
                            .accessibilityLabel("Pairing code")
                            .submitLabel(.go)
                            .onSubmit { tryConnect() }
                        if !hasCode {
                            SecureField("Access token (if required)", text: $token)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .focused($focus, equals: .token)
                                .pairingField(p, focused: focus == .token)
                                .accessibilityLabel("Access token")
                        }
                    }
                    .id(Self.fields)
                    Text("Cloud deployments sit behind a sign-in — connect and you'll get a Sign in with GitHub option, or paste the team access token your admin shared. Your own computer shows a pairing code instead.")
                        .ltype(.micro)
                        .foregroundStyle(p.faint)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    LButton(model.connecting ? "Connecting…" : "Connect", icon: "arrow.right", kind: .primary) {
                        tryConnect()
                    }
                    .disabled(model.connecting || address.trimmingCharacters(in: .whitespaces).isEmpty)
                    .frame(maxWidth: .infinity)
                    if model.networkBlocked {
                        Banner(kind: .warn, text: PairingWords.allowLocalNetwork)
                        OpenSettingsButton()
                    }
                    if let error = model.connectError, !failed {
                        Banner(kind: .danger, text: error)
                        if error == PairingWords.failure(.localNetworkOff) { OpenSettingsButton() }
                    }
                    if model.connectNeedsToken {
                        // The perimeter bounced this address: GitHub sign-in is the
                        // primary way through — it mints this phone's device token
                        // and retries the connect by itself.
                        LButton("Sign in with GitHub instead", icon: "arrow.up.forward.app", kind: .secondary) {
                            Task {
                                if await model.signInWithGitHub() {
                                    PairingHaptics.success()
                                    dismiss()
                                }
                            }
                        }
                        .disabled(model.connecting)
                        .frame(maxWidth: .infinity)
                    }
                    selfHostHelp
                }
            }
            .padding(LSpace.l)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        // The keyboard would hide the code field and the button. The keyboard needs its time to come up.
        .task(id: focus) {
            guard focus != nil, (try? await Task.sleep(for: .milliseconds(350))) != nil else { return }
            withAnimation(reduceMotion ? nil : .lSpring) { page.scrollTo(Self.fields, anchor: .top) }
        }
      }
    }

    private static let fields = "fields"

    /// Collapsed explainer for the self-host path: local Wi-Fi entry and the
    /// optional Tailscale remote address. The cloud path never needs any of it.
    private var selfHostHelp: some View {
        LCard {
          VStack(alignment: .leading, spacing: LSpace.m) {
            PairingDisclosure(title: "Running Embodent on your own computer?", icon: "desktopcomputer", expanded: $showSelfHostHelp)
            if showSelfHostHelp {
                VStack(alignment: .leading, spacing: 10) {
                    Text("A cloud portal works from anywhere and none of this applies. Self-hosting on your own machine instead? Then the phone talks straight to that computer:")
                    step(1, "\(PairingWords.wayToCode) On the same Wi-Fi, scan the code. Or type the address and the code that it shows, e.g. 192.168.1.24:9004 and ABCD-2345.")
                    step(2, "To check in from outside that Wi-Fi, install Tailscale (free for personal use) on this iPhone and on the computer, signed into the same account — an encrypted tunnel between your own devices.")
                    step(3, "After the pairing, add the computer's Tailscale address under Settings › Devices and pairing › Remote address, e.g. my-mac.tailnet.ts.net:9004. The app uses whichever address answers.")
                    Text("The only requirement while you're out: the computer must be awake.")
                }
                .ltype(.meta)
                .foregroundStyle(p.text2)
            }
          }
        }
    }

    private func step(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 9) {
            Text("\(n)")
                .font(.system(size: 11, weight: .semibold, design: .monospaced))
                .foregroundStyle(p.text2)
                .frame(width: 18, height: 18)
                .background(p.surface2, in: Circle())
                .overlay(Circle().strokeBorder(p.border2, lineWidth: 1))
            Text(text)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var unreachable: some View {
        StateLayout(
            title: "Can't reach this Embodent",
            sub: "\(address.isEmpty ? "That address" : address) didn't answer. Your work is safe — the phone just can't see it right now.",
            danger: true
        ) {
            Image(systemName: "wifi.slash")
                .font(.system(size: 28, weight: .regular))
                .foregroundStyle(p.danger)
        } actions: {
            VStack(spacing: LSpace.m) {
                LCard {
                    VStack(alignment: .leading, spacing: LSpace.s) {
                        step(1, "Is the address right? A cloud portal needs no port.")
                        step(2, "Is the deployment up — or, self-hosting, is the computer awake with Embodent running?")
                        step(3, "On a local address: same Wi-Fi, and no firewall or VPN in the way?")
                        step(4, "Does the computer show a pairing code? Go back and type it with the address.")
                    }
                    .ltype(.meta)
                    .foregroundStyle(p.text2)
                }
                LButton("Try again", icon: "arrow.clockwise", kind: .primary) { tryConnect() }
                .disabled(model.connecting)
                LButton("Back", icon: "chevron.left", kind: .ghost) { failed = false }
            }
            .padding(.horizontal, LSpace.l)
        }
    }
}

// MARK: - Linear onboarding pieces (pairing only)

/// Success haptic for a completed pairing — fired just before the sheet closes.
@MainActor
enum PairingHaptics {
    static func success() {
        UINotificationFeedbackGenerator().notificationOccurred(.success)
    }
}

/// The one place a soft glow is allowed: a slow, low-opacity accent orb drifting
/// behind the onboarding content. Static under Reduce Motion.
private struct PairingBackdrop: View {
    @Environment(\.palette) private var p
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var drift = false

    var body: some View {
        GeometryReader { geo in
            let side = max(geo.size.width, 320) * 0.95
            ZStack {
                p.bg
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [p.accent.opacity(p.isDark ? 0.30 : 0.18), .clear],
                            center: .center, startRadius: 0, endRadius: side / 2
                        )
                    )
                    .frame(width: side, height: side)
                    .offset(x: drift ? geo.size.width * 0.22 : -geo.size.width * 0.18,
                            y: drift ? -geo.size.height * 0.10 : -geo.size.height * 0.28)
                    .blur(radius: 40)
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [p.violet.opacity(p.isDark ? 0.16 : 0.10), .clear],
                            center: .center, startRadius: 0, endRadius: side / 2.4
                        )
                    )
                    .frame(width: side * 0.8, height: side * 0.8)
                    .offset(x: drift ? -geo.size.width * 0.25 : geo.size.width * 0.2,
                            y: drift ? geo.size.height * 0.05 : -geo.size.height * 0.12)
                    .blur(radius: 50)
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .clipped()
        }
        .ignoresSafeArea()
        .accessibilityHidden(true)
        .allowsHitTesting(false)
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 14).repeatForever(autoreverses: true)) { drift = true }
        }
    }
}

/// Embodent mark + "Embodent" + a one-line value proposition.
private struct PairingHero: View {
    @Environment(\.palette) private var p
    let subtitle: String

    var body: some View {
        VStack(spacing: LSpace.m) {
            BrandMark(size: 60)
                .shadow(color: p.accent.opacity(0.25), radius: 18, y: 6)
                .accessibilityHidden(true)
            Text("Embodent")
                .ltype(.display)
                .foregroundStyle(p.text)
                .accessibilityAddTraits(.isHeader)
            Text(subtitle)
                .ltype(.body)
                .foregroundStyle(p.text2)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.top, LSpace.l)
        .frame(maxWidth: .infinity)
    }
}

/// Three-step progress (Address → Sign in → Connected) whose highlight pill
/// springs between steps with a matched-geometry move.
private struct PairingStepper: View {
    enum Step: Int, CaseIterable {
        case address, signIn, connect
        var title: String {
            switch self {
            case .address: "Address"
            case .signIn: "Sign in"
            case .connect: "Connected"
            }
        }
    }

    @Environment(\.palette) private var p
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var pill
    let current: Step

    var body: some View {
        HStack(spacing: LSpace.xs) {
            ForEach(Step.allCases, id: \.self) { step in
                HStack(spacing: 6) {
                    ZStack {
                        Circle()
                            .strokeBorder(step.rawValue <= current.rawValue ? p.accent : p.border2, lineWidth: 1.5)
                        if step.rawValue < current.rawValue {
                            Image(systemName: "checkmark")
                                .font(.system(size: 8, weight: .bold))
                                .foregroundStyle(p.accent)
                        } else if step == current {
                            Circle().fill(p.accent).padding(4)
                        }
                    }
                    .frame(width: 16, height: 16)
                    Text(step.title)
                        .ltype(.micro)
                        .fontWeight(step == current ? .semibold : .regular)
                        .foregroundStyle(step == current ? p.text : p.muted)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background {
                    if step == current {
                        Capsule()
                            .fill(p.surface)
                            .overlay(Capsule().strokeBorder(p.border2, lineWidth: 1))
                            .matchedGeometryEffect(id: "pill", in: pill)
                    }
                }
                if step != Step.allCases.last {
                    Rectangle()
                        .fill(step.rawValue < current.rawValue ? p.accent.opacity(0.6) : p.border)
                        .frame(width: 14, height: 1)
                }
            }
        }
        .animation(reduceMotion ? nil : .lSpring, value: current)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Step \(current.rawValue + 1) of \(Step.allCases.count): \(current.title)")
    }
}

/// A big, numbered onboarding step.
private struct PairingStepCard: View {
    @Environment(\.palette) private var p
    let number: Int
    let title: String
    let detail: String

    var body: some View {
        HStack(alignment: .top, spacing: LSpace.m) {
            Text("\(number)")
                .font(.system(size: 13, weight: .semibold, design: .monospaced))
                .foregroundStyle(p.accent)
                .frame(width: 28, height: 28)
                .background(p.accentSoft, in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .ltype(.headline)
                    .foregroundStyle(p.text)
                Text(detail)
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Step \(number): \(title). \(detail)")
    }
}

/// Collapsible header row used by the advanced/self-host cards.
private struct PairingDisclosure: View {
    @Environment(\.palette) private var p
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let title: String
    let icon: String
    @Binding var expanded: Bool

    var body: some View {
        Button {
            withAnimation(reduceMotion ? nil : .lSpring) { expanded.toggle() }
        } label: {
            HStack(spacing: LSpace.s) {
                Image(systemName: icon)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(p.text2)
                    .accessibilityHidden(true)
                Text(title)
                    .ltype(.bodyEmph)
                    .foregroundStyle(p.text)
                Spacer()
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(p.faint)
                    .rotationEffect(.degrees(expanded ? 90 : 0))
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 32)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityValue(expanded ? "Expanded" : "Collapsed")
    }
}

/// Linear-styled QR frame over the live camera: dimmed surround, corner
/// brackets, a caption chip and the manual-entry escape hatch.
private struct ScannerFrameOverlay: View {
    @Environment(\.palette) private var p
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let scanned: Bool
    /// iOS keeps the app away from the computer: the pairing waits for the person.
    let blocked: Bool
    let onManualEntry: () -> Void
    @State private var pulse = false

    var body: some View {
        GeometryReader { geo in
            let side = min(geo.size.width * 0.68, 280)
            ZStack {
                Color.black.opacity(0.45)
                    .mask {
                        Rectangle()
                            .overlay {
                                RoundedRectangle(cornerRadius: 22, style: .continuous)
                                    .frame(width: side, height: side)
                                    .blendMode(.destinationOut)
                            }
                            .compositingGroup()
                    }
                ScannerCorners()
                    .stroke(scanned ? p.ok : .white, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                    .frame(width: side, height: side)
                    .scaleEffect(pulse ? 1.02 : 1)
                VStack(spacing: LSpace.m) {
                    Spacer()
                    VStack(spacing: 4) {
                        Text(scanned ? "Pairing…" : "Scan the pairing QR")
                            .ltype(.headline)
                            .foregroundStyle(.white)
                        Text(blocked ? PairingWords.allowLocalNetwork : "Portal → Settings → Devices and pairing")
                            .ltype(.meta)
                            .foregroundStyle(.white.opacity(0.75))
                            .multilineTextAlignment(.center)
                        if blocked { OpenSettingsButton().padding(.top, LSpace.s) }
                    }
                    .padding(.horizontal, LSpace.l)
                    .padding(.vertical, LSpace.m)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .environment(\.colorScheme, .dark)
                    Button("Can't scan? Enter the address", action: onManualEntry)
                        .ltype(.bodyEmph)
                        .foregroundStyle(.white)
                        .frame(minHeight: 44)
                }
                .padding(.bottom, 40)
            }
        }
        .ignoresSafeArea()
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 1.6).repeatForever(autoreverses: true)) { pulse = true }
        }
    }
}

private struct ScannerCorners: Shape {
    func path(in rect: CGRect) -> Path {
        let len = rect.width * 0.16
        let r: CGFloat = 18
        var path = Path()
        // top-left
        path.move(to: CGPoint(x: rect.minX, y: rect.minY + len))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.minY + r))
        path.addQuadCurve(to: CGPoint(x: rect.minX + r, y: rect.minY), control: CGPoint(x: rect.minX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.minX + len, y: rect.minY))
        // top-right
        path.move(to: CGPoint(x: rect.maxX - len, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX - r, y: rect.minY))
        path.addQuadCurve(to: CGPoint(x: rect.maxX, y: rect.minY + r), control: CGPoint(x: rect.maxX, y: rect.minY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY + len))
        // bottom-right
        path.move(to: CGPoint(x: rect.maxX, y: rect.maxY - len))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY - r))
        path.addQuadCurve(to: CGPoint(x: rect.maxX - r, y: rect.maxY), control: CGPoint(x: rect.maxX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.maxX - len, y: rect.maxY))
        // bottom-left
        path.move(to: CGPoint(x: rect.minX + len, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.minX + r, y: rect.maxY))
        path.addQuadCurve(to: CGPoint(x: rect.minX, y: rect.maxY - r), control: CGPoint(x: rect.minX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.maxY - len))
        return path
    }
}

extension View {
    /// Linear form field: panel surface, hairline border, accent ring when focused.
    func pairingField(_ p: Palette, focused: Bool = false) -> some View {
        self
            .ltype(.body)
            .padding(.horizontal, LSpace.m)
            .padding(.vertical, 11)
            .background(p.surface, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .strokeBorder(focused ? p.accent : p.border2, lineWidth: focused ? 1.5 : 1)
            )
    }
}
