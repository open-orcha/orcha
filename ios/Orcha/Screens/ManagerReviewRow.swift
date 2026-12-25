import SwiftUI

/// The AI manager's pre-review (web `ReviewRouteRow`, mig 057): "atlas (manager)
/// recommends approval: covers the DoD". Read-only — the pre-review is a recommendation
/// the manager records itself; a human still verifies. Renders nothing when there is none.
struct ManagerReviewRow: View {
    @Environment(\.palette) private var p
    let task: TaskDto

    var body: some View {
        let via = ManagerReviewUx.via(task.reviewRouting)
        let line = ManagerReviewUx.line(task.managerReview)
        if via != nil || line != nil {
            // Redraws every 30 seconds for the time word (see ClockTicking).
            ClockTicking {
                VStack(alignment: .leading, spacing: LSpace.xs) {
                    Text("Review")
                        .ltype(.micro)
                        .foregroundStyle(p.faint)
                        .accessibilityAddTraits(.isHeader)
                    if let via {
                        Text("Reviewer: \(task.reviewRouting?.reviewerAlias ?? "anyone") · \(via)")
                            .ltype(.meta)
                            .foregroundStyle(p.text2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let line {
                        HStack(alignment: .firstTextBaseline, spacing: LSpace.s) {
                            Image(systemName: icon(line.tone))
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(p.evidenceColor(line.tone == .plain ? .muted : line.tone))
                                .accessibilityHidden(true)
                            Text(line.text + (ago.map { " · \($0)" } ?? ""))
                                .ltype(.meta)
                                .foregroundStyle(p.text2)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel("Manager pre-review: \(line.text)")
                    }
                }
            }
        }
    }

    private var ago: String? {
        MobileUx.agoLabel(task.managerReview?.decidedAt ?? task.managerReview?.requestedAt)
    }

    private func icon(_ tone: EvidenceTone) -> String {
        switch tone {
        case .ok: "checkmark.circle.fill"
        case .bad: "xmark.circle.fill"
        default: "sparkles"
        }
    }
}
