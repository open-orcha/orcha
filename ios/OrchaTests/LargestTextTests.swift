import SwiftUI
import Testing
@testable import Orcha

/// Row 473: at the largest text sizes the shared parts give their words more room, so nothing is cut
/// or broken. At the usual sizes they keep their one line.
@MainActor @Suite struct LargestTextTests {
    private func size(_ view: some View, _ type: DynamicTypeSize, width: CGFloat = 360) -> CGSize {
        UIHostingController(rootView: view.environment(\.dynamicTypeSize, type))
            .sizeThatFits(in: CGSize(width: width, height: CGFloat.greatestFiniteMagnitude))
    }

    /// Short words: they have one line each at every size.
    private func row(@ViewBuilder _ end: () -> some View) -> some View {
        LRow(title: "Wakes", subtitle: "On", leading: { Color.clear.frame(width: 20, height: 20) }, trailing: end)
    }

    @Test func theValueOfARowGoesUnderTheTextOnlyAtTheLargestSizes() {
        let plain = row { EmptyView() }, value = row { Text("Running") }
        #expect(size(value, .large).height == size(plain, .large).height)
        #expect(size(value, .accessibility5).height > size(plain, .accessibility5).height + 30)
    }

    /// Row 487: icon, name and arrow stay between the buttons at every size.
    @Test func theProjectNameInTheBarStaysBetweenTheButtons() {
        func bar(_ name: String, _ room: CGFloat, _ type: DynamicTypeSize = .large) -> CGFloat {
            size(SwitcherLabel(name: name) { Color.clear.frame(width: 20, height: 20) }, type, width: room).width
        }
        let long = "Balcony Garden", full = bar(long, 400)
        #expect(bar("Garden", 127) == bar("Garden", 400))
        // One point too narrow: the icon and its gap go, and the name stays full.
        #expect(bar(long, ceil(full)) == full && bar(long, floor(full) - 1) == full - 26)
        for name in ["Garden", long, "A garden project with a very long name"] {
            for type in [DynamicTypeSize.large, .xxLarge, .xxxLarge, .accessibility5] {
                for room: CGFloat in [74, 86, 127] { #expect(bar(name, room, type) <= room) }
            }
        }
    }

    @Test func aChevronStaysNextToTheText() {
        let plain = row { EmptyView() }, chevron = row { Image(systemName: "chevron.right").font(.system(size: 12)) }
        for type in [DynamicTypeSize.large, .accessibility1, .accessibility5] {
            #expect(size(chevron, type).height == size(plain, type).height)
        }
    }

    @Test func aLongSubtitleShowsMoreLinesAtTheLargestSizes() {
        let short = LRow(title: "Agent worktrees", subtitle: "Clean-up") { EmptyView() }
        let long = LRow(title: "Agent worktrees", subtitle: "Automatic clean-up and grace period of each worktree") { EmptyView() }
        #expect(size(long, .large).height == size(short, .large).height && size(long, .xLarge).height == size(short, .xLarge).height)
        #expect(size(long, .xxLarge).height > size(short, .xxLarge).height + 10 && size(long, .xxxLarge).height > size(short, .xxxLarge).height + 10)
        #expect(size(long, .accessibility5).height > size(short, .accessibility5).height * 1.5)
    }

    @Test func aTagAndAChipWrapAtTheLargestSizes() {
        let tag = LTag("Written by a person"), chip = LChip("Review requested") {}
        for (one, word) in [(AnyView(tag), AnyView(LTag("Written"))), (AnyView(chip), AnyView(LChip("Review") {}))] {
            #expect(size(one, .large, width: 220).height == size(word, .large, width: 220).height)
            #expect(size(one, .accessibility5, width: 220).height > size(word, .accessibility5, width: 220).height * 1.5)
            #expect(size(one, .accessibility5, width: 220).width <= 220)
        }
    }

    @Test func theTilesStandInOneColumnAtTheLargestSizes() {
        let tiles = UsageTileGrid {
            UsageStatTile(label: "Runs", value: "93")
            UsageStatTile(label: "Tasks", value: "48 done")
        }
        let tile = UsageStatTile(label: "Tasks", value: "48 done")
        #expect(size(tiles, .large).height < size(tile, .large).height * 1.5)
        #expect(size(tiles, .accessibility5).height >= size(tile, .accessibility5).height * 2)
    }

    /// One size above the usual one, a request with an end time has no room for its tags on one line.
    @Test func theTagsOfARequestWrapInsteadOfACut() throws {
        func row(_ ends: String) throws -> RequestRowCard {
            let json = #"{"id":"r1","type":"info","status":"open","payload":"Which colour?","requester_id":"a1","target_id":"h1","requester_alias":"Milo"\#(ends)}"#
            return RequestRowCard(request: try JSONDecoder().decode(RequestDto.self, from: Data(json.utf8)), humanId: "h1")
        }
        let plain = try row(""), ended = try row(#","expires_at":"2026-01-01T00:00:00Z""#)
        #expect(size(ended, .large).height == size(plain, .large).height)
        #expect(size(ended, .xxxLarge).height > size(plain, .xxxLarge).height + 10)
    }

    /// Row 482: the rows of the Tasks list, the Agents tab, the agent page and the task page show their whole
    /// text at the largest sizes. At the usual size a long text does not make the row taller.
    @Test func theRowsOfTheMainScreensAreNotCutAtTheLargestSizes() throws {
        func read<T: Decodable>(_ json: String) throws -> T { try JSONDecoder().decode(T.self, from: Data(json.utf8)) }
        func task(_ title: String) throws -> AnyView {
            AnyView(TaskListRow(task: try read(#"{"id":"98d8ce11","title":"\#(title)","status":"blocked","priority":30}"#)))
        }
        func agent(_ role: String) throws -> AnyView {
            AnyView(AgentRosterRow(agent: try read(#"{"id":"a1","alias":"Rosa","kind":"ai","role":"\#(role)","status":"idle"}"#)))
        }
        func run(_ title: String) throws -> AnyView {
            AnyView(RunRowCard(run: try read(#"{"run_id":"3afea7b2","status":"exited","agent_alias":"Rosa","task_title":"\#(title)"}"#)))
        }
        let long = "Write the weekly report about the plants on the balcony"
        for (short, whole, usual) in [(try task("Report"), try task(long), try task("Write the weekly report about the plants")),
                                      (try agent("Tester"), try agent(long), try agent("Tester")), (try run("Report"), try run(long), try run("Report"))] {
            #expect(size(whole, .accessibility5).height > size(short, .accessibility5).height + 120)
            #expect(size(whole, .large, width: 300).height <= size(usual, .large, width: 300).height + 24)
        }
        // The end of a row has its own line under the text, so a short word does not break.
        let property = PropertyRow(label: "Assignee") { Text("Rosa") }, empty = PropertyRow(label: "Assignee") { EmptyView() }
        #expect(size(property, .large).height == 44 && size(property, .accessibility5).height > size(empty, .accessibility5).height + 40)
    }

    /// Row 482, review: a long name (an assignee, a reviewer) and the title of a "Depends on" task are whole
    /// at the largest sizes. At the usual size they keep their one line.
    @Test func theNamesAndTheDependsOnTasksOfATaskPageAreWhole() throws {
        func task(_ name: String, _ reviewer: String, _ title: String = "Report") throws -> TaskDto {
            let json = #"{"id":"98d8ce11","title":"\#(title)","status":"in_progress","assignees":["\#(name)"],"reviewer":{"agent_id":"h1","alias":"\#(reviewer)"}}"#
            return try JSONDecoder().decode(TaskDto.self, from: Data(json.utf8))
        }
        func header(_ name: String) throws -> TaskDetailHeader {
            TaskDetailHeader(task: try task(name, "Kim"), projectName: "Garden", agents: [])
        }
        func properties(_ name: String, _ reviewer: String) throws -> TaskPropertiesSection {
            TaskPropertiesSection(task: try task(name, reviewer), agents: [], canAssignReviewer: true, routine: nil) {}
        }
        func depends(_ title: String) throws -> DependencyRow { DependencyRow(.init(id: "98d8ce11", title: title, status: "ready"), loaded: nil) }
        let name = "TheReleaseAgentOfTheMacApp", title = "Write the weekly report about the plants on the balcony"
        for (short, long) in [(AnyView(try header("Rosa")), AnyView(try header(name))),
                              (AnyView(try properties("Rosa", "Kim")), AnyView(try properties(name, "Kim"))),
                              (AnyView(try properties("Rosa", "Kim")), AnyView(try properties("Rosa", name))),
                              (AnyView(try depends("Report")), AnyView(try depends(title)))] {
            #expect(size(long, .accessibility5).height > size(short, .accessibility5).height + 30)
        }
        for (short, long) in [(AnyView(try properties("Rosa", "Kim")), AnyView(try properties(name, name))),
                              (AnyView(try depends("Report")), AnyView(try depends(title)))] {
            #expect(size(long, .large, width: 300).height == size(short, .large, width: 300).height)
        }
        // The id has its own line under the title.
        #expect(size(try depends("Report"), .accessibility5).height > size(Text("Report"), .accessibility5).height * 1.6)
        #expect(size(try depends("Report"), .large).height == 44)
    }

    /// Row 498: the task sheet and the task page have a line only for what holds the task.
    @Test func aTaskHasALineOnlyForWhatHoldsIt() throws {
        func lines(_ codes: [String], _ status: String = "in_progress") throws -> CGFloat {
            var task = try JSONDecoder().decode(WorkflowTaskDto.self, from: Data(#"{"id":"t1","title":"Build","status":"\#(status)"}"#.utf8))
            task.blockers = codes.map { .init(code: $0, message: "Says \($0).") }
            return size(VStack(spacing: 0) { Text("State"); WorkflowTaskBlockers(task: task) }, .large).height
        }
        let none = try lines([]), own = ["task_not_waiting", "reservation_live"]
        #expect(try lines(own) == none && lines(["human_hold"], "completed") == none && lines(["human_hold"], "cancelled") == none)
        #expect(try lines(own + ["human_hold"]) == lines(["human_hold"]) && lines(["human_hold"]) > none + 10)
    }

    /// Row 482, design check: a text beside a section title goes under it when it has no room, a number stays
    /// beside it, and a model name in a tag grows and is not cut.
    @Test func theTextBesideASectionTitleGoesUnderItAndAModelTagIsWhole() {
        let alone = SectionH(title: "Budget"), number = SectionH(title: "Budget", count: "40")
        let month = SectionH(title: "Budget", count: "December 2026 · resets Jan 1 (UTC)")
        for type in [DynamicTypeSize.large, .xxxLarge, .accessibility3] {
            #expect(size(number, type).height == size(alone, type).height)
        }
        #expect(size(month, .large).height == size(alone, .large).height)
        // Under the title, with the whole width for itself: as high as the two texts and the gap of 2.
        for (type, width) in [(DynamicTypeSize.xxxLarge, CGFloat(300)), (.accessibility5, 360)] {
            let text = size(QuietText(text: "December 2026 · resets Jan 1 (UTC)"), type, width: width).height
            #expect(abs(size(month, type, width: width).height - size(alone, type, width: width).height - 2 - text) < 1)
        }

        let model = MetaTag(text: "claude-sonnet-5-6", mono: true), short = MetaTag(text: "claude", mono: true)
        #expect(size(short, .accessibility5).height > size(short, .large).height * 1.5)
        #expect(size(model, .large, width: 90).height == size(short, .large, width: 90).height)
        #expect(size(model, .xxxLarge, width: 110).height > size(short, .xxxLarge, width: 110).height + 10)
    }

    /// The header of a run: one line when all of it fits, else whole tags with "Stop run" under them.
    @Test func theTagsOfARunWrapAsWholeTagsAndStopRunGoesUnderThem() throws {
        func header(_ alias: String, _ wake: String) throws -> AnyView {
            let json = #"{"run_id":"3afea7b2","status":"running","wake_kind":"\#(wake)","agent_alias":"\#(alias)"}"#
            let run = try JSONDecoder().decode(RunDto.self, from: Data(json.utf8))
            return AnyView(RunHeaderRow(run: run) { KitButton(title: "Stop run", role: .dangerTonal, small: true) {}.fixedSize() })
        }
        let short = try header("Rosa", "task"), long = try header("CodeCleanupAgent", "ephemeral")
        for type in [DynamicTypeSize.large, .xLarge, .xxxLarge, .accessibility1, .accessibility5] {
            let button = size(KitButton(title: "Stop run", role: .dangerTonal, small: true) {}.fixedSize(), type)
            let tag = size(MetaTag(text: "Rosa"), type).height, pill = size(StatusPill(status: "running", domain: .run), type).height
            let line = max(tag, pill)
            // Not more than two lines of whole tags, one gap between them, and the button.
            #expect(size(long, type).height > button.height + line)
            #expect(size(long, type).height <= button.height + line * 2 + 16.5)
            if type <= .xxxLarge { #expect(size(short, type).height <= max(button.height, line) + 0.5) }
        }
    }

    /// Row 497: a card with more than one part stays one card in a page. As separate cards, each part
    /// has its own border and padding, so the page is higher by one padding for each part.
    @Test func aCardWithMoreThanOnePartIsOneCard() {
        func page(_ card: some View) -> some View { VStack(spacing: 10) { card } }
        let steps = ["Checked the log for bed 6.", "Bed 6 needs water: it was last watered on Sunday."]
        for type in [DynamicTypeSize.large, .xxxLarge, .accessibility5] {
            let word = size(Text("Rejected"), type).height
            let two = page(LCard { Text("Rejected"); Text("Rejected") })
            #expect(abs(size(two, type).height - (word * 2 + 8 + 24)) < 1)
            // The state while it reads, or closed: only the first part.
            for ready in [false, true] {
                let parts = LCard {
                    Text("Rejected")
                    if ready { ForEach(steps, id: \.self) { Text($0) } }
                }
                let one = LCard {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Rejected")
                        if ready { ForEach(steps, id: \.self) { Text($0) } }
                    }
                }
                #expect(size(page(parts), type).height == size(page(one), type).height)
            }
        }
    }

    @Test func voiceOverSaysTheCaptionOfAScreenshot() {
        #expect(QaThumbnailStrip.label(0, of: 6, caption: "The cart is empty") == "Screenshot 1 of 6. The cart is empty")
        #expect(QaThumbnailStrip.label(1, of: 6, caption: "") == "Screenshot 2 of 6" && QaThumbnailStrip.label(1, of: 6, caption: nil) == "Screenshot 2 of 6")
    }

    @Test func theNumberOfAPullRequestHasNoComma() {
        #expect(GitHubHubUx.numberLabel(1201) == "#1201")
        #expect(GitHubHubUx.numberLabel(7) == "#7")
    }
}

/// The text beside a section title, alone and in the same font and width.
private struct QuietText: View {
    @Environment(\.palette) private var p
    let text: String

    var body: some View { Text(text).font(p.uiFont(13)).monospacedDigit().padding(.horizontal, 2) }
}
