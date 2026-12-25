import Foundation
import Testing

/// Every text that a person reads says "Embodent" (README, "Product name"). "Orcha" stays in code
/// names, headers, file names and links.
@Suite struct ProductNameTests {
    @Test func noTextForAPersonSaysOrcha() throws {
        let ios = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let text = try Regex(#""[^"]*\bOrcha\b[^"]*""#), allowed = ["X-Orcha-"]
        var read = 0, found: [String] = []
        for folder in ["Orcha", "Shared", "Widgets"] {
            let files = FileManager.default.enumerator(at: ios.appendingPathComponent(folder), includingPropertiesForKeys: nil)
            for case let file as URL in files ?? .init() where ["swift", "plist", "strings", "xcstrings"].contains(file.pathExtension) {
                read += 1
                let source = try String(contentsOf: file, encoding: .utf8)
                for line in source.split(separator: "\n") where !line.drop(while: \.isWhitespace).hasPrefix("//") {
                    guard line.contains(text) || (file.pathExtension == "plist" && line.contains(/<string>[^<]*\bOrcha\b/)) else { continue }
                    if !allowed.contains(where: { line.contains($0) }) { found.append("\(file.lastPathComponent): \(line)") }
                }
            }
        }
        #expect(read > 100 && found.isEmpty, "\(found)")
    }
}
