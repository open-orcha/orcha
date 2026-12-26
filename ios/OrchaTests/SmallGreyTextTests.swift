import SwiftUI
import Testing
import UIKit
@testable import Orcha

/// Row 457: four small texts are drawn in `muted`, as on Android. In `faint` they are hard to read in the
/// Swiss and Minimalist skins. The clock icons stay `faint`. Each test draws the real screen with a palette
/// where `muted` is blue, `faint` is red, `accent` is green and all other colours are white.
@MainActor @Suite(.serialized) struct SmallGreyTextTests {
    /// The person asked, and the reply came 47 seconds later.
    nonisolated private static let asked = "2026-12-25T10:00:00Z", replied = "2026-12-25T10:00:47Z"

    @Test func theLineUnderTheRunNumberIsMuted() async throws {
        let run = RunDto(runId: "3afea7b2", taskTitle: "Water the plants", status: "exited")
        let picture = try await draw(NavigationStack { RunDetailScreen(run: run) }) { $0.top(110).has(.muted) }
        #expect(!picture.top(110).has(.faint))
    }

    @Test func theWordOfAFileWithNoCountsIsMuted() async throws {
        let server = try await StubServer { _ in
            .init(json: #"{"available":true,"version":"v1","summary":{"files":1,"additions":0,"deletions":0},"files":[{"path":"bed.png","status":"M","binary":true}]}"#)
        }
        // The word stands at the right end of the row, the file name and its line at the left end.
        let section = AgentLiveChangesSection(agentId: "a1", runId: "r1", live: false)
        let picture = try await draw(NavigationStack { section }, server.base) { $0.right(120).has(.muted) }
        #expect(!picture.has(.faint))
    }

    @Test func theHeadlineOfAnEndedLiveBlockIsMutedAndOfALiveOneAccent() async throws {
        var run = RunDto(runId: "r1", status: "running")
        run.startedAt = Self.asked
        let stream = ChatRunStream()
        stream.follow(run, answers: true)
        let block = ChatLiveReplyBlock(stream: stream, alias: "Rosa", replyDue: true) { Text($0) }
        let live = try await draw(block) { $0.width(.accent) > 60 }
        #expect(!live.has(.muted))
        stream.end("exited", at: try #require(MobileUx.parseInstant(Self.replied)))
        let ended = try await draw(block) { $0.has(.muted) }
        #expect(ended.width(.accent) <= 16) // the mark on the avatar only
        #expect(ended.width(.faint) > 0 && ended.width(.faint) <= 16) // the clock only
    }

    @Test func workedForUnderAReplyIsMutedAndItsClockIsFaint() async throws {
        let server = try await StubServer { request in
            guard request.path.hasPrefix("/api/agents/a1/conversation") else { return .init(status: 404) }
            return .init(json: """
            {"conversation":{"id":"c1","status":"active"},"turns":[
             {"id":"t1","seq":1,"role":"human","author_agent_id":"h1","content":"Which bed?","created_at":"\(Self.asked)"},
             {"id":"t2","seq":2,"role":"agent","author_agent_id":"a1","content":"Bed 4.","created_at":"\(Self.replied)"}]}
            """)
        }
        // The footer is the only line of the chat with both colours: the clock and its text.
        let screen = NavigationStack { ConversationScreen(agentId: "a1") }
        let picture = try await draw(screen, server.base) { !$0.lines(.muted, .faint).isEmpty }
        let footers = picture.lines(.muted, .faint)
        #expect(footers.count == 1)
        #expect(footers.allSatisfy { $0.width(.faint) <= 16 && $0.width(.muted) > 60 })
    }

    // MARK: the picture

    /// Draws the view in a window until `ready`, at most 6 seconds.
    private func draw(_ view: some View, _ base: String = "http://127.0.0.1:9", until ready: (Picture) -> Bool) async throws -> Picture {
        let model = AppModel()
        model.selectedContainer = StoredContainer(id: "p1", displayName: "P", baseUrl: base, humanAgentId: "h1")
        // A window with no scene draws nothing.
        let scene = try #require(UIApplication.shared.connectedScenes.first as? UIWindowScene)
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 390, height: 500)
        window.overrideUserInterfaceStyle = .light
        window.rootViewController = UIHostingController(rootView: view.environment(model).environment(\.palette, Self.palette))
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        var picture = Picture(window)
        for _ in 0..<60 {
            if ready(picture) { break }
            try await Task.sleep(for: .milliseconds(100))
            picture = Picture(window)
        }
        #expect(ready(picture), "the text is not in its colour")
        return picture
    }

    private static let palette: Palette = {
        let w = Color.white
        return Palette(
            bg: w, surface: w, surface2: w, surface3: w, raised: w, border: w, border2: w, text: w, text2: w,
            muted: Color(hex: 0x0000FF), faint: Color(hex: 0xFF0000), accent: Color(hex: 0x00FF00),
            accentInk: w, accentSoft: w, accentLine: w, ok: w, okSoft: w, okLine: w, info: w, infoSoft: w, infoLine: w,
            warn: w, warnSoft: w, warnLine: w, danger: w, dangerSoft: w, dangerLine: w,
            violet: w, violetSoft: w, violetLine: w, idle: w, idleSoft: w, idleLine: w, isDark: false
        )
    }()
}

/// The pixels of a window, two for each point, and where a colour of the test palette is.
private struct Picture {
    enum Ink { case muted, faint, accent }
    private let bytes: [UInt8], columns: Int
    private var rows: Range<Int>, from = 0

    @MainActor init(_ window: UIWindow) {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 2
        let image = UIGraphicsImageRenderer(bounds: window.bounds, format: format).image { _ in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let width = Int(window.bounds.width * 2), height = Int(window.bounds.height * 2)
        var bytes = [UInt8](repeating: 0, count: width * height * 4)
        CGContext(
            data: &bytes, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        )?.draw(image.cgImage!, in: CGRect(x: 0, y: 0, width: width, height: height))
        (self.bytes, columns, rows) = (bytes, width, 0..<height)
    }

    func top(_ points: Int) -> Picture { with { $0.rows = 0..<points * 2 } }
    func right(_ points: Int) -> Picture { with { $0.from = columns - points * 2 } }
    func has(_ ink: Ink) -> Bool { width(ink) > 0 }

    /// From the first to the last pixel of a colour, in points.
    func width(_ ink: Ink) -> Int {
        let found = (from..<columns).filter { x in rows.contains { isInk(ink, x, $0) } }
        guard let first = found.first, let last = found.last else { return 0 }
        return (last - first) / 2 + 1
    }

    /// The lines of text that have both colours.
    func lines(_ one: Ink, _ two: Ink) -> [Picture] {
        let used = rows.filter { y in (from..<columns).contains { isInk(one, $0, y) || isInk(two, $0, y) } }
        var lines: [Range<Int>] = []
        for y in used {
            if let last = lines.last, y - last.upperBound < 6 { lines[lines.count - 1] = last.lowerBound..<y + 1 } else { lines.append(y..<y + 1) }
        }
        return lines.map { line in with { $0.rows = line } }.filter { $0.has(one) && $0.has(two) }
    }

    private func with(_ change: (inout Picture) -> Void) -> Picture {
        var part = self
        change(&part)
        return part
    }

    private func isInk(_ ink: Ink, _ x: Int, _ y: Int) -> Bool {
        let i = (y * columns + x) * 4
        let (r, g, b) = (bytes[i], bytes[i + 1], bytes[i + 2])
        return switch ink {
        case .muted: b > 200 && r < 110 && g < 110
        case .faint: r > 200 && g < 110 && b < 110
        case .accent: g > 200 && r < 110 && b < 110
        }
    }
}
