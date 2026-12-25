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

    @Test func aChevronStaysNextToTheText() {
        let plain = row { EmptyView() }, chevron = row { Image(systemName: "chevron.right").font(.system(size: 12)) }
        for type in [DynamicTypeSize.large, .accessibility1, .accessibility5] {
            #expect(size(chevron, type).height == size(plain, type).height)
        }
    }

    @Test func aLongSubtitleShowsMoreLinesAtTheLargestSizes() {
        let short = LRow(title: "Agent worktrees", subtitle: "Clean-up") { EmptyView() }
        let long = LRow(title: "Agent worktrees", subtitle: "Automatic clean-up and grace period of each worktree") { EmptyView() }
        #expect(size(long, .large).height == size(short, .large).height)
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

    @Test func theNumberOfAPullRequestHasNoComma() {
        #expect(GitHubHubUx.numberLabel(1201) == "#1201")
        #expect(GitHubHubUx.numberLabel(7) == "#7")
    }
}
