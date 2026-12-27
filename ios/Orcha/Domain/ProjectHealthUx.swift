import Foundation

extension ContainerHealth {
    /// A failed check. An ended sign-in is not "unreachable": the server answered, and it
    /// wants a new sign-in from this phone. The last known icon stays.
    static func failed(_ error: Error, icon: ProjectIcon?) -> ContainerHealth {
        let ended = error as? OrchaAuthRequiredError
        return ContainerHealth(state: ended == nil ? "unreachable" : ended?.pairAgain == nil ? "signin" : "pairagain", icon: icon)
    }
}

/// The words of a project row in the projects list (the same as on Android).
enum ProjectHealthUx {
    /// The muted line under the project name.
    static func meta(_ health: ContainerHealth?) -> String {
        guard let health else { return "Checking…" }
        switch health.state {
        case "probing": return "Checking…"
        case "unreachable": return "Unreachable — is this project up?"
        case "signin": return "Signed out — sign in again in Settings"
        case "pairagain": return "Pair this phone again"
        default:
            return "\(health.agents) \(health.agents == 1 ? "agent" : "agents")"
                + " · \(health.tasks) open \(health.tasks == 1 ? "task" : "tasks")"
                + (health.githubRepo.map { " · \($0)" } ?? "")
        }
    }

    /// The state that VoiceOver says for the dot.
    static func label(_ health: ContainerHealth?) -> String {
        switch health?.state {
        case "live", "polling", "active": "Running"
        case "paused": "Paused"
        case "unreachable": "Unreachable"
        case "signin": "Signed out"
        case "pairagain": "Pair this phone again"
        default: "Checking"
        }
    }
}
