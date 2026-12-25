import Foundation

/// Pure helpers for the live-changes list.
enum AgentChangesUx {
    static let imageExtensions: Set<String> = ["png", "jpg", "jpeg", "gif", "webp", "heic", "heif", "bmp", "tif", "tiff", "ico"]

    static func isImage(_ path: String) -> Bool {
        guard let ext = path.split(separator: ".").last, path.contains(".") else { return false }
        return imageExtensions.contains(ext.lowercased())
    }

    /// Plain status words — no raw git letters.
    static func statusLabel(_ status: String) -> String {
        switch status.prefix(1) {
        case "A", "?": "Added"
        case "D": "Deleted"
        case "R": "Renamed"
        case "C": "Copied"
        default: "Modified"
        }
    }

    static func fileName(_ path: String) -> String {
        path.split(separator: "/").last.map(String.init) ?? path
    }

    /// The line under a changed file's name, as Android writes it: status, folder,
    /// and "from <old path>" for a renamed file — "Renamed · docs · from docs/notes.md".
    static func fileLine(_ file: RunChangedFile) -> String {
        let folder = file.path.split(separator: "/").dropLast().joined(separator: "/")
        let parts: [String?] = [statusLabel(file.status), folder.isEmpty ? nil : folder, file.origPath.map { "from \($0)" }]
        return parts.compactMap { $0 }.joined(separator: " · ")
    }

    /// The word for a binary file, as Android writes it: "Image" for an image the app can
    /// preview, "Binary" for any other file.
    static func binaryLabel(_ path: String) -> String {
        isImage(path) ? "Image" : "Binary"
    }

    /// The word in place of +/− counts: only for a file the server marks `binary`, as on
    /// Android (RunLiveChanges.kt:201). A file with no counts and no flag shows nothing.
    static func countsWord(_ file: RunChangedFile) -> String? {
        file.binary == true ? binaryLabel(file.path) : nil
    }

    /// Plain copy for an unavailable payload's reason.
    static func unavailableCopy(_ reason: String?, detail: String?) -> String {
        switch reason {
        case "no_checkout": "This run has no checkout to read changes from."
        case "not_found", "missing": "The run's checkout is no longer on disk."
        default: detail ?? "Changes are not available for this run."
        }
    }
}

/// Keeps an open diff in step with a live run (Android reloads it each time the changes
/// version moves). Asks for the run's changes every `interval`; when the version is new it
/// calls `reload`, and moves on only when that worked, so a failed reload is tried again.
/// Stops when the run has ended or the task is cancelled.
@MainActor
enum RunChangesFollower {
    static func follow(
        from version: String?,
        interval: Duration,
        fetch: (_ since: String?) async throws -> RunChangesDto,
        reload: (_ version: String?) async -> Bool
    ) async {
        var shown = version
        while !Task.isCancelled {
            try? await Task.sleep(for: interval)
            guard !Task.isCancelled else { return }
            guard let next = try? await fetch(shown) else { continue }
            if !next.unchanged, next.version != shown, await reload(next.version) {
                shown = next.version
            }
            if !next.running { return }
        }
    }
}
