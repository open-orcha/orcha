import Foundation

/// A list that keeps its last rows when a later load fails (the same rule as on Android):
/// only a first load that fails shows the error in place of the list.
struct KeptList<Row> {
    private(set) var rows: [Row]?
    private(set) var error: String?

    /// The first load failed: there is nothing to show but the error.
    var firstLoadError: String? { rows == nil ? error : nil }
    /// A later load failed: the rows stay, and this line says why they may be old.
    var refreshError: String? {
        rows == nil ? nil : error.map { "Couldn't refresh — " + $0 + ($0.hasSuffix(".") ? "" : ".") }
    }

    mutating func loaded(_ rows: [Row]) {
        self.rows = rows
        error = nil
    }

    /// A cancelled load (the person left the screen) is not a failure.
    mutating func failed(_ error: Error) {
        if error is CancellationError || (error as? URLError)?.code == .cancelled { return }
        self.error = InboxErrorText.describe(error)
    }

    mutating func replace(_ row: Row) where Row: Identifiable {
        guard let i = rows?.firstIndex(where: { $0.id == row.id }) else { return }
        rows?[i] = row
    }

    mutating func remove(_ id: Row.ID) where Row: Identifiable {
        rows?.removeAll { $0.id == id }
    }
}
