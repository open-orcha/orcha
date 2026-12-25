import SwiftUI

/// Opens tapped portal-link chips: task / request / agent / GitHub links push the in-app
/// screen; anything the phone has no screen for opens the paired portal in the browser.
/// Attach to a pushed screen and pass the returned handler to `Bubble` / `ChatMarkdownView`.
struct PortalLinkNavigation: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var route: WorkspaceRoute?

    func body(content: Content) -> some View {
        content.navigationDestination(item: $route) { route in
            OrchaThemed(mode: model.themeMode, skin: model.skinMode) {
                switch route {
                case let .task(id): TaskDetailScreen(taskId: id)
                case let .request(id): RequestDetailScreen(requestId: id)
                case let .agent(id): AgentDetailScreen(agentId: id)
                case let .githubPull(n): GitHubPullDetailScreen(number: n)
                case let .githubIssue(n): GitHubIssueDetailScreen(number: n)
                case let .qa(route): QaRouteView(route: route)
                default: EmptyView()
                }
            }
        }
    }
}

extension View {
    func portalLinkNavigation(_ route: Binding<WorkspaceRoute?>) -> some View {
        modifier(PortalLinkNavigation(route: route))
    }
}

extension EnvironmentValues {
    /// The workflows that a link in a message can open; nil on a server without workflows.
    @Entry var workflowLinks: WorkflowLinks?
}

extension View {
    /// For a sheet that can show a task or an agent page: it closes when something in it opens
    /// the Workflows tab or the Requests list, which are under the sheet.
    func closesForWorkflows() -> some View { modifier(ClosesForWorkflows()) }
}

private struct ClosesForWorkflows: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    func body(content: Content) -> some View {
        content
            .onChange(of: model.workflowVisits) { dismiss() }
            .onChange(of: model.requestsVisits) { dismiss() }
    }
}

extension AppModel {
    /// Shows the Workflows tab with the page of `place`, or with its list. The tab where the link or
    /// the button was keeps its pages.
    func openWorkflows(at place: WorkflowPlace?) {
        workflows.choose(.workflows)
        selectedTab = .workflows
        workflowVisits += 1
        guard var place else {
            workflowsPath = []
            return
        }
        place.visit = workflowVisits
        workflowsPath = [.workflow(place)]
    }

    /// Shows the Requests tab with its list, as Android does from an agent page's request
    /// counts: the pages open on that tab close, and so does a sheet over the tabs.
    func openRequestsList() {
        requestsPath = []
        selectedTab = .requests
        requestsVisits += 1
    }

    /// Closes the page of a workflow that left the list, and what the person opened from it.
    func leaveWorkflow(_ id: String) {
        let at = workflowsPath.firstIndex { if case let .workflow(place) = $0 { place.id == id } else { false } }
        if let at { workflowsPath.removeSubrange(at...) }
    }

    /// The paired portal's base URL (portal links on this host open in the app).
    var portalBase: String? { selectedContainer?.baseUrl }

    /// Resolve a tapped portal link against the current snapshot.
    func portalDestination(_ link: PortalLink) -> PortalLinkRouting.Destination {
        PortalLinkRouting.resolve(
            link,
            tasks: snapshot?.tasks ?? [],
            requestIds: snapshot?.requests.map(\.id) ?? [],
            agents: snapshot?.agents.map { ($0.id, $0.alias) } ?? [],
            portalBase: portalBase
        )
    }
}
