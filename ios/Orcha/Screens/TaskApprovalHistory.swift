import SwiftUI

/// "Read approval history" on the task page: who approved the plan and the finished work, and when.
/// It is read when the person asks for it. A tap on a row shows which text was approved.
struct TaskApprovalHistory: View {
    @Environment(\.palette) private var p
    let page: TaskPageModel
    let read: () -> Void

    var body: some View {
        if page.approvals == nil || page.approvalsFailure != nil {
            LButton(page.approvalsReading ? "Reading…" : "Read approval history", kind: .secondary, outlineWhenOff: true, action: read)
                .disabled(page.approvalsReading)
        }
        if let failure = page.approvalsFailure {
            Banner(kind: .danger, text: failure)
        }
        if let approvals = page.approvals {
            if approvals.isEmpty {
                Text(TaskApprovalUx.none)
                    .ltype(.meta)
                    .foregroundStyle(p.muted)
                    .frame(minHeight: 44)
            } else {
                LCard(padding: 0) {
                    VStack(spacing: 0) {
                        ForEach(approvals) { approval in
                            if approval.id != approvals.first?.id { LDivider(inset: LSpace.m) }
                            TaskApprovalRow(approval: approval)
                        }
                    }
                }
            }
        }
    }
}

private struct TaskApprovalRow: View {
    @Environment(\.palette) private var p
    let approval: TaskApprovalDto
    @State private var open = false

    var body: some View {
        Button {
            withAnimation(.lQuick) { open.toggle() }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(TaskApprovalUx.title(approval)).ltype(.body).foregroundStyle(p.text)
                Text(TaskApprovalUx.detail(approval)).ltype(.meta).foregroundStyle(p.text2)
                if open {
                    Text(TaskApprovalUx.fingerprints(approval)).ltype(.meta).foregroundStyle(p.muted)
                }
            }
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, LSpace.m)
            .padding(.vertical, LSpace.s)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.lRow)
        .accessibilityValue(open ? "Expanded" : "Collapsed")
        .accessibilityHint(open ? "Hides which text was approved" : "Shows which text was approved")
    }
}
