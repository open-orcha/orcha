import SwiftUI

/// Flow 04 S1 — Settings, grouped like the web portal's settings: Project
/// (General, Execution), Access (Members, Devices and pairing) and Personal
/// (Appearance, Notifications, Interface). Linear rows on panel cards, muted
/// caption headers, Embodent branding in the footer. Presented as a sheet.
struct SettingsScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.palette) private var p
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var showExecution = false
    @State private var showProjectIcon = false
    @State private var showConnectRepo = false
    @State private var addingServer = false
    @State private var typingAddress = false
    @State private var newTasks = NewTasksModel()
    /// The result of a change under Devices and pairing, shown below the servers. It is kept
    /// here, not in `model.error`: the 30-second refresh clears that one.
    @State private var serverMessage: SettingsMessage?
    @State private var notificationsError: String?
    private static let serverMessageID = "server-message"
    private static let notificationsErrorID = "notifications-error"

    var body: some View {
        NavigationStack {
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                ScrollViewReader { scroll in
                    ScrollView {
                        VStack(alignment: .leading, spacing: LSpace.xl) {
                            if model.selectedContainer != nil {
                                groupHeader("Project")
                                identitySection
                                executionSection
                                if !newTasks.hidden {
                                    NewTasksSection(settings: newTasks) { Task { await loadNewTasks() } }
                                }
                                gitHubSection
                                groupHeader("Access")
                                membersSection
                            } else {
                                groupHeader("Access")
                            }
                            containersSection
                            groupHeader("Personal")
                            planUsageSection
                            appearanceSection
                            notificationsSection
                            interfaceSection
                            aboutSection
                        }
                        .padding(.horizontal, LSpace.l)
                        .padding(.vertical, LSpace.l)
                    }
                    .background(p.bg)
                    // At large text a result can land below the edge of the screen.
                    .onChange(of: serverMessage) { _, message in
                        if message != nil { withAnimation(reduceMotion ? nil : .lSpring) { scroll.scrollTo(Self.serverMessageID) } }
                    }
                    .onChange(of: notificationsError) { _, message in
                        if message != nil { withAnimation(reduceMotion ? nil : .lSpring) { scroll.scrollTo(Self.notificationsErrorID) } }
                    }
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(p.bg, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Done") { dismiss() }
                }
            }
            // A routine's task over this sheet can open the Workflows tab or the Requests list.
            .closesForWorkflows()
            .task {
                if model.selectedContainer != nil { await model.loadMembers() }
            }
            .task(id: model.selectedContainer?.id) {
                let cid = model.selectedContainer?.id
                if newTasks.cid != cid { newTasks = NewTasksModel(cid: cid) }
                await loadNewTasks()
            }
            .sheet(isPresented: $showExecution) {
                ContainerControlsSheet()
            }
            .sheet(isPresented: $showProjectIcon) {
                ProjectIconSheet()
            }
            .sheet(isPresented: $showConnectRepo) {
                ConnectRepoSheet()
            }
            .pairingFlow(scanning: $addingServer, typing: $typingAddress)
            // A server added here opens its project: Settings goes, so that the project shows.
            .onChange(of: model.selectedContainer?.id) { _, opened in
                if opened != nil { dismiss() }
            }
        }
    }

    private func loadNewTasks() async {
        guard let sel = model.selectedContainer else { return }
        await newTasks.load { try await model.api.taskDefaults(sel.baseUrl, sel.id) }
    }

    /// The web's group label (PROJECT / ACCESS / PERSONAL) above its sections.
    private func groupHeader(_ title: String) -> some View {
        Text(title.uppercased())
            .ltype(.micro)
            .fontWeight(.semibold)
            .tracking(0.6)
            .foregroundStyle(p.faint)
            .padding(.horizontal, 4)
            .padding(.bottom, -LSpace.m)
            .accessibilityAddTraits(.isHeader)
    }

    /// Hairline-separated rows on one panel card.
    private func rowsCard<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        LCard(padding: 0) {
            VStack(spacing: 0) { content() }
        }
    }

    private func chevron() -> some View {
        Image(systemName: "chevron.right")
            .font(.system(size: 12, weight: .semibold))
            .foregroundStyle(p.faint)
            .accessibilityHidden(true)
    }

    private func rowIcon(_ name: String, tint: Color? = nil) -> some View {
        Image(systemName: name)
            .font(.system(size: 13, weight: .medium))
            .foregroundStyle(tint ?? p.text2)
            .frame(width: 26, height: 26)
            .background(p.surface2, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 7, style: .continuous).strokeBorder(p.border, lineWidth: 1))
            .accessibilityHidden(true)
    }

    // MARK: Project → General (acting identity, collab v1)

    /// Who the deployment sees acting from this phone: the proxy-verified GitHub
    /// identity (avatar + login + role + grants), the honest "signed in but not a
    /// member" state, or — self-host, trust off — the paired human, unchanged.
    @ViewBuilder
    private var identitySection: some View {
        LSection("General") {
            rowsCard {
                if let identity = model.identity {
                    LRow(
                        title: identity.githubLogin.map { "@\($0)" } ?? identity.alias,
                        subtitle: "GitHub identity · verified by the deployment"
                    ) {
                        LAvatar(name: identity.githubLogin ?? identity.alias, size: 28)
                    } trailing: {
                        LTag(identity.memberRole, tint: identity.memberRole == "owner" ? p.violet : nil)
                    }
                    .accessibilityElement(children: .combine)
                    if !model.access.isOwner, !identity.grants.isEmpty {
                        LDivider()
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 6) {
                                ForEach(identity.grants, id: \.self) { grant in
                                    LTag(grant.replacingOccurrences(of: "_", with: " "))
                                }
                            }
                            .padding(.horizontal, LSpace.m)
                            .padding(.vertical, LSpace.s)
                        }
                    }
                } else if model.identityTrusted {
                    Text("Signed in via GitHub, but not a member of this project — ask an owner for an invite.")
                        .ltype(.meta)
                        .foregroundStyle(p.muted)
                        .padding(LSpace.m)
                } else {
                    LRow(
                        title: model.selectedContainer?.humanAlias ?? "Paired human",
                        subtitle: "Self-hosted — acting as the paired human"
                    ) {
                        LAvatar(name: model.selectedContainer?.humanAlias ?? "H", size: 28)
                    }
                    .accessibilityElement(children: .combine)
                }
                if let container = model.selectedContainer {
                    LDivider()
                    Button { showProjectIcon = true } label: {
                        LRow(title: "Project", subtitle: container.displayName) {
                            ProjectIconView(icon: model.projectIcon(for: container.id), size: 26)
                        } trailing: {
                            HStack(spacing: 6) {
                                Text("Icon")
                                chevron()
                            }
                        }
                    }
                    .buttonStyle(.lRow)
                    .accessibilityElement(children: .combine)
                    .accessibilityHint(model.canEditProjectIcon ? "Change the project icon" : "View the project icon")
                }
            }
        }
    }

    // MARK: Project → Execution

    private var executionSection: some View {
        LSection("Execution") {
            rowsCard {
                Button { showExecution = true } label: {
                    LRow(title: "Agent wakes", subtitle: "Pause or resume new agent work") {
                        rowIcon("bolt.horizontal", tint: executionTint)
                    } trailing: {
                        HStack(spacing: 6) {
                            Text(executionValue)
                            chevron()
                        }
                    }
                }
                .buttonStyle(.lRow)
                LDivider(inset: LSpace.m)
                NavigationLink {
                    OrchaThemed(mode: model.themeMode, skin: model.skinMode) { RoutinesScreen() }
                } label: {
                    LRow(title: "Routines", subtitle: "Tasks created on a schedule") {
                        rowIcon("repeat")
                    } trailing: {
                        chevron()
                    }
                }
                .buttonStyle(.lRow)
                LDivider(inset: LSpace.m)
                NavigationLink {
                    OrchaThemed(mode: model.themeMode, skin: model.skinMode) { ProjectBudgetLimitsScreen() }
                } label: {
                    LRow(title: "Budget & limits", subtitle: "Project monthly budget and agent limit") {
                        rowIcon("dollarsign.circle")
                    } trailing: {
                        chevron()
                    }
                }
                .buttonStyle(.lRow)
                LDivider(inset: LSpace.m)
                NavigationLink {
                    OrchaThemed(mode: model.themeMode, skin: model.skinMode) { AgentWorktreesScreen() }
                } label: {
                    LRow(title: "Agent worktrees", subtitle: "Automatic clean-up and grace period") {
                        rowIcon("arrow.triangle.branch")
                    } trailing: {
                        chevron()
                    }
                }
                .buttonStyle(.lRow)
            }
        }
    }

    private var executionValue: String {
        guard let c = model.snapshot?.container else { return "" }
        if (c.wakesEnabled ?? true) == false { return "Paused" }
        return "Running"
    }

    private var executionTint: Color {
        (model.snapshot?.container.wakesEnabled ?? true) ? p.ok : p.warn
    }

    // MARK: Project → GitHub (row 44)

    private var gitHubSection: some View {
        let bound = model.snapshot?.container.githubRepo
        return LSection("GitHub") {
            rowsCard {
                Button { showConnectRepo = true } label: {
                    LRow(title: "Repository",
                         subtitle: bound ?? "Connect a repo to start work from issues and PRs",
                         subtitleLines: nil) {
                        rowIcon("chevron.left.forwardslash.chevron.right", tint: bound == nil ? nil : p.accent)
                    } trailing: {
                        HStack(spacing: 6) {
                            if bound == nil { Text("Connect repo") }
                            chevron()
                        }
                    }
                }
                .buttonStyle(.lRow)
                .accessibilityElement(children: .combine)
                .accessibilityHint(bound == nil ? "Connect a repository" : "Change or remove the repository")
            }
        }
    }

    // MARK: Personal → Plan usage

    private var planUsageSection: some View {
        LSection("Usage") {
            rowsCard {
                NavigationLink {
                    OrchaThemed(mode: model.themeMode, skin: model.skinMode) { PlanUsageScreen() }
                } label: {
                    LRow(title: "Plan usage", subtitle: "Claude and Codex limits from your desktop") {
                        rowIcon("gauge.with.dots.needle.33percent")
                    } trailing: {
                        HStack(spacing: 6) {
                            if let overall = PlanUsageUx.overallPercent(model.planUsage.providers) {
                                Text("\(overall)%").monospacedDigit()
                            }
                            chevron()
                        }
                    }
                }
                .buttonStyle(.lRow)
            }
        }
    }

    // MARK: Personal → Appearance

    private var appearanceSection: some View {
        LSection("Appearance") {
            LCard {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    LSegmented(
                        ThemeMode.allCases.map { ($0, $0 == .auto ? "System" : $0.label) },
                        selection: themeBinding
                    )
                    .accessibilityLabel("Theme")
                    Text("System follows your iPhone's setting. Changes apply instantly.")
                        .ltype(.meta)
                        .foregroundStyle(p.muted)
                    if model.prefsActive {
                        Text("Appearance follows your GitHub account — changes here sync to the portal and your other devices.")
                            .ltype(.micro)
                            .foregroundStyle(p.muted)
                    }
                }
            }
        }
    }

    // MARK: Personal → Interface

    private var interfaceSection: some View {
        LSection("Interface") {
            LCard {
                VStack(alignment: .leading, spacing: LSpace.m) {
                    LSegmented(SkinMode.allCases.map { ($0, $0.label) }, selection: skinBinding)
                        .accessibilityLabel("Design")
                    Text(model.skinMode.blurb)
                        .ltype(.meta)
                        .foregroundStyle(p.muted)
                        .contentTransition(.opacity)
                }
            }
        }
    }

    // MARK: Access → Members (collab v1, read parity — no invite/role editing on iOS)

    @ViewBuilder
    private var membersSection: some View {
        switch model.membersState {
        case .idle:
            EmptyView()
        case .loading:
            LSection("Members") {
                SkeletonBlock(height: 104)
            }
        case let .failed(reason):
            LSection("Members") {
                LCard {
                    Text(reason)
                        .ltype(.meta)
                        .foregroundStyle(p.muted)
                }
            }
        case let .loaded(members, restricted):
            LSection("Members", count: restricted ? nil : members.count) {
                VStack(alignment: .leading, spacing: LSpace.s) {
                    rowsCard {
                        ForEach(Array(members.enumerated()), id: \.element.id) { index, member in
                            if index > 0 { LDivider() }
                            memberRow(member)
                        }
                    }
                    Text(restricted
                         ? "The roster is private on this project — you can see your own membership; owners see everyone."
                         : "Invites and role changes are managed from the portal.")
                        .ltype(.micro)
                        .foregroundStyle(p.muted)
                        .padding(.horizontal, 4)
                }
            }
        }
    }

    private func memberRow(_ member: MemberDto) -> some View {
        LRow(
            title: member.githubLogin.map { "@\($0)" } ?? member.alias,
            subtitle: (member.githubLogin != nil && member.alias != member.githubLogin) ? member.alias : nil,
            titleLines: typeSize.isAccessibilitySize ? nil : 2
        ) {
            LAvatar(name: member.githubLogin ?? member.alias, size: 28)
        } trailing: {
            WrapLayout {
                if member.agentId == model.humanId { LTag("you", tint: p.violet, wraps: true) }
                if member.pending { LTag("pending", tint: p.warn, wraps: true) }
                LTag(member.memberRole.replacingOccurrences(of: "_", with: " "), tint: member.memberRole == "owner" ? p.violet : nil, wraps: true)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var themeBinding: Binding<ThemeMode> {
        Binding(
            get: { model.themeMode },
            set: { model.setThemeMode($0) }
        )
    }

    private var skinBinding: Binding<SkinMode> {
        Binding(
            get: { model.skinMode },
            set: { model.setSkinMode($0) }
        )
    }

    // MARK: Personal → Notifications

    @State private var testStatus: (text: String, failed: Bool)?

    private var notificationsSection: some View {
        LSection("Notifications") {
            rowsCard {
                Toggle(isOn: notificationsBinding) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Needs-you alerts")
                            .ltype(.bodyEmph)
                            .foregroundStyle(p.text)
                        Text("Background checks post an alert when a plan, verification, or request starts waiting on you — tapping opens that exact screen. iOS times the checks: expect minutes to an hour, not instant.")
                            .ltype(.meta)
                            .foregroundStyle(p.muted)
                    }
                }
                .tint(p.accent)
                .padding(LSpace.m)
                if let notificationsError {
                    Banner(kind: .danger, text: notificationsError)
                        .padding([.horizontal, .bottom], LSpace.m)
                        .id(Self.notificationsErrorID)
                }
                if model.notificationsEnabled {
                    LDivider()
                    HStack(spacing: LSpace.s) {
                        LButton("Send test alert", icon: "bell.badge", kind: .secondary, size: .small) {
                            Task { testStatus = await NotificationCoordinator.shared.sendTest(model: model) }
                        }
                        HStack(alignment: .firstTextBaseline, spacing: LSpace.xs) {
                            if testStatus?.failed == true {
                                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(p.danger).accessibilityLabel("Error")
                            }
                            Text(testStatus?.text ?? "Arrives in about 3 seconds").foregroundStyle(p.muted)
                        }
                        .ltype(.micro)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(LSpace.m)
                }
                if model.selectedContainer != nil {
                    LDivider()
                    NavigationLink {
                        OrchaThemed(mode: model.themeMode, skin: model.skinMode) { NotificationPrefsScreen() }
                    } label: {
                        LRow(title: "Notification preferences", subtitle: "What you're notified about, pause, quiet hours") {
                            rowIcon("bell.badge")
                        } trailing: {
                            chevron()
                        }
                    }
                    .buttonStyle(.lRow)
                }
            }
        }
    }

    private var notificationsBinding: Binding<Bool> {
        Binding(
            get: { model.notificationsEnabled },
            set: { on in
                notificationsError = nil
                if on {
                    Task {
                        let granted = await NotificationCoordinator.shared.requestPermission()
                        model.setNotificationsEnabled(granted)
                        if !granted {
                            let text = "Notifications are blocked for Embodent — enable them in iOS Settings, then flip this back on."
                            notificationsError = text
                            AccessibilityNotification.Announcement(text).post()
                        }
                    }
                } else {
                    model.setNotificationsEnabled(false)
                }
            }
        )
    }

    // MARK: Access → Devices and pairing

    /// Projects paired from one server share its token, remote address and
    /// connection, so each server appears once with its projects listed.
    private var serverGroups: [ServerGroup] {
        var order: [String] = []
        var byBase: [String: [StoredContainer]] = [:]
        for container in model.containers {
            if byBase[container.baseUrl] == nil { order.append(container.baseUrl) }
            byBase[container.baseUrl, default: []].append(container)
        }
        return order.compactMap { base in
            byBase[base].flatMap { list in list.first.map { ServerGroup(primary: $0, projects: list) } }
        }
    }

    private var containersSection: some View {
        let groups = serverGroups
        return LSection("Devices and pairing", count: groups.count) {
            VStack(alignment: .leading, spacing: LSpace.s) {
                ForEach(groups) { group in
                    serverCard(group)
                }
                LButton("Add a server", icon: "plus", kind: .secondary, size: .small) { addingServer = true }
                if let serverMessage {
                    Banner(kind: serverMessage.kind, text: serverMessage.text)
                        .id(Self.serverMessageID)
                }
                Text("Cloud deployments authenticate every request with the team access token — update it here when your admin rotates it; it applies to every project on that server. The remote address is for self-hosted boxes only: add the computer's Tailscale address and the app fails over to whichever answers. A project that you paired with a code has its own key and no token.")
                    .ltype(.micro)
                    .foregroundStyle(p.muted)
                    .padding(.horizontal, 4)
            }
        }
        .sheet(item: $tokenEditing) { container in
            AccessTokenSheet(container: container) {
                show(.init(kind: .ok, text: "Signed in"))
                guard model.selectedContainer != nil else { return }
                Task {
                    await model.loadMembers()
                    await loadNewTasks()
                }
            }
        }
        .alert("Remote address (Tailscale)", isPresented: remoteAlertShown) {
            TextField("e.g. my-mac.tailnet.ts.net:\(remoteEditing?.isPaired == true ? "9004" : "8001")", text: $remoteDraft)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            Button("Save") { saveRemote() }
            Button("Remove", role: .destructive) {
                if let c = remoteEditing { setRemote(for: c, to: nil) }
                remoteEditing = nil
            }
            Button("Cancel", role: .cancel) { remoteEditing = nil }
        } message: {
            Text("The computer's Tailscale name or IP, with the \(remoteEditing?.isPaired == true ? "port that the computer shows for phones" : "portal port"). Tried automatically when the local address is unreachable.")
        }
    }

    private func serverCard(_ group: ServerGroup) -> some View {
        let container = group.primary
        let remote = container.shownRemoteAddress
        return rowsCard {
            HStack(spacing: 0) {
                // Row 51: the card of a server with one project opens that project (as on Android).
                if group.projects.count == 1 {
                    Button { open(container) } label: { serverTitle(group) }
                        .buttonStyle(.lRow)
                        .accessibilityHint("Opens the project")
                } else {
                    serverTitle(group)
                }
                if !typeSize.isAccessibilitySize {
                    disconnectButton(container).padding(.trailing, LSpace.m)
                }
            }
            // At the largest text sizes the address needs the full width of the row.
            if typeSize.isAccessibilitySize {
                disconnectButton(container)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, LSpace.m)
            }
            LDivider()
            if container.isPaired { pairingRow(container) } else { tokenRow(container) }
            LDivider()
            Button {
                remoteDraft = remote ?? ""
                serverMessage = nil
                remoteEditing = container
            } label: {
                LRow(title: "Remote address") {
                    rowIcon("network", tint: remote == nil ? nil : p.accent)
                } trailing: {
                    HStack(spacing: 6) {
                        Text(remote ?? "None")
                            .monospaced(remote != nil)
                            .lineLimit(1)
                            .truncationMode(.middle)
                        chevron()
                    }
                }
            }
            .buttonStyle(.lRow)
        }
    }

    private func tokenRow(_ container: StoredContainer) -> some View {
        Button {
            serverMessage = nil
            tokenEditing = container
        } label: {
            LRow(title: "Access token") {
                rowIcon("key.horizontal", tint: container.accessToken == nil ? nil : p.accent)
            } trailing: {
                HStack(spacing: 6) {
                    Text(container.accessToken == nil ? "Not set" : "Set")
                    chevron()
                }
            }
        }
        .buttonStyle(.lRow)
        .accessibilityHint(container.accessToken == nil ? "Adds a token" : "Updates the token")
    }

    /// A project that was paired with a one-time code: its key comes from a code only.
    private func pairingRow(_ container: StoredContainer) -> some View {
        let ended = model.pairAgain[container.id] != nil || container.accessToken == nil
        return Button {
            serverMessage = nil
            addingServer = true
        } label: {
            LRow(title: "One-time code") {
                rowIcon("lock.iphone", tint: ended ? nil : p.accent)
            } trailing: {
                HStack(spacing: 6) {
                    Text(ended ? "Pair again" : "Paired")
                    chevron()
                }
            }
        }
        .buttonStyle(.lRow)
        .accessibilityHint("Scans a new code from the computer")
    }

    private func serverTitle(_ group: ServerGroup) -> some View {
        LRow(title: group.title, subtitle: group.subtitle,
             titleLines: typeSize.isAccessibilitySize ? nil : 2,
             subtitleLines: typeSize.isAccessibilitySize ? nil : 2) {
            LAvatar(name: group.title, size: 28)
        } trailing: {
            EmptyView()
        }
    }

    private func open(_ container: StoredContainer) {
        if model.selectedContainer?.id != container.id { model.openContainer(container.id) }
        dismiss()
    }

    private func disconnectButton(_ container: StoredContainer) -> some View {
        Button(role: .destructive) { model.forgetContainer(container.id) } label: {
            // The height is inside the label: a frame around the button does not take taps.
            Text("Disconnect")
                .ltype(.meta)
                .fontWeight(.medium)
                .foregroundStyle(p.danger)
                .lineLimit(1)
                .fixedSize()
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    /// Applies a remote address to every project paired from the same server.
    private func setRemote(for container: StoredContainer, to url: String?) {
        for sibling in model.containers where sibling.baseUrl == container.baseUrl {
            model.setRemoteUrl(sibling.id, to: url)
        }
    }

    @State private var remoteEditing: StoredContainer?
    @State private var remoteDraft = ""
    @State private var tokenEditing: StoredContainer?

    private var remoteAlertShown: Binding<Bool> {
        Binding(
            get: { remoteEditing != nil },
            set: { if !$0 { remoteEditing = nil } }
        )
    }

    private func show(_ message: SettingsMessage) {
        serverMessage = message
        AccessibilityNotification.Announcement(message.text).post()
    }

    private func saveRemote() {
        guard let container = remoteEditing else { return }
        defer { remoteEditing = nil }
        let draft = remoteDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !draft.isEmpty else {
            setRemote(for: container, to: nil)
            return
        }
        if container.isPaired {
            do {
                try model.setPairedRemote(container, typed: draft)
                model.toast = "Remote address saved"
            } catch {
                show(.init(kind: .danger, text: error.localizedDescription))
            }
        } else if let normalized = try? OrchaServerAddress.parse(draft).baseUrl {
            setRemote(for: container, to: normalized)
            model.toast = "Remote address saved"
        } else {
            show(.init(kind: .danger, text: "That doesn't look like an address — try host:port, e.g. my-mac.tailnet.ts.net:8001."))
        }
    }

    // MARK: about — Embodent branding

    private var appVersion: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "0.1.0"
        let build = info?["CFBundleVersion"] as? String
        return build.map { "\(short) (\($0))" } ?? short
    }

    private var aboutSection: some View {
        VStack(spacing: LSpace.s) {
            BrandMark(size: 36)
                .accessibilityHidden(true)
            Text("Embodent")
                .ltype(.headline)
                .foregroundStyle(p.text)
            Text("Version \(appVersion)")
                .ltype(.micro)
                .monospacedDigit()
                .foregroundStyle(p.faint)
            Text("github.com/open-orcha/orcha")
                .ltype(.micro)
                .monospaced()
                .foregroundStyle(p.faint)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, LSpace.l)
        .accessibilityElement(children: .combine)
    }
}

private struct SettingsMessage: Equatable {
    let kind: BannerKind
    let text: String
}

/// One paired server and the projects stored from it.
private struct ServerGroup: Identifiable {
    let primary: StoredContainer
    let projects: [StoredContainer]

    var id: String { primary.baseUrl }

    /// A lone project keeps its own name; a shared server shows its address.
    var title: String {
        projects.count == 1 ? primary.displayName : primary.shownAddress
    }

    var subtitle: String {
        projects.count == 1
            ? primary.shownAddress
            : projects.map(\.displayName).joined(separator: ", ")
    }
}
