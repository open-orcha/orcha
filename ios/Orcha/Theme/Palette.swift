import SwiftUI

/// Orcha design tokens (docs/design/mobile/tokens/orcha-mobile-tokens.json v1.0.0),
/// mapped 1:1 — the same palette the portal and the Android app render. Do not
/// invent colors here; change the token file and propagate.
struct Palette {
    let bg: Color
    let surface: Color
    let surface2: Color
    let surface3: Color
    let raised: Color
    let border: Color
    let border2: Color
    let text: Color
    let text2: Color
    let muted: Color
    let faint: Color
    let accent: Color
    let accentInk: Color
    let accentSoft: Color
    let accentLine: Color
    let ok: Color
    let okSoft: Color
    let okLine: Color
    let info: Color
    let infoSoft: Color
    let infoLine: Color
    let warn: Color
    let warnSoft: Color
    let warnLine: Color
    let danger: Color
    let dangerSoft: Color
    let dangerLine: Color
    let violet: Color
    let violetSoft: Color
    let violetLine: Color
    let idle: Color
    let idleSoft: Color
    let idleLine: Color
    let isDark: Bool

    // Skin traits (portal [data-skin] parity). Classic keeps the shipped
    // geometry; Swiss squares everything off and sets status text in mono.
    var radiusCard: CGFloat = 12
    var radiusButton: CGFloat = 12
    var radiusTag: CGFloat = 5
    var pillMono = false
    var flatChrome = false   // Swiss: no brand radial glows behind content
    var displayFamily: String?   // Swiss: bundled Space Grotesk; nil = SF
    /// Linear: the primary-button fill (web `--v2-primary-bg`) when it differs
    /// from the text-safe `accent`; nil = fill with `accent`/`accentInk`.
    var primaryFill: Color?

    /// Minimalist only: bundled static Hanken Grotesk cuts keyed by the
    /// PostScript name iOS needs for `Font.custom`/`UIFont(name:)`, chosen by
    /// weight bucket. `hanken-grotesk-var.woff2` (the web's font) is a
    /// variable font; on iOS `Font.custom(_:).weight()` does not drive the
    /// `wght` axis — it only synthesizes faux-bold over whatever single
    /// instance got registered — so registering the raw variable TTF the way
    /// Swiss/Space Grotesk does would silently lose weight fidelity above the
    /// font's default instance. Static cuts avoid that: each weight is its
    /// own named font, selected here instead of relying on `.weight()`.
    static let hankenGroteskFacesByWeight: [Font.Weight: String] = [
        .regular: "Hanken Grotesk",
        .medium: "Hanken Grotesk Medium",
        .semibold: "Hanken Grotesk SemiBold",
        .bold: "Hanken Grotesk Bold",
        .heavy: "Hanken Grotesk Bold",   // no 800 cut shipped; Bold is closest, no synthetic double-bold
    ]
    var displayFacesByWeight: [Font.Weight: String]?   // Minimal: bundled Hanken Grotesk statics; nil = Swiss/SF path

    /// UI font for the active skin: the bundled display family when the skin
    /// sets one (Swiss = Space Grotesk, portal parity; Minimal = Hanken
    /// Grotesk static cuts, web parity), else the system font. Mono call
    /// sites keep `.system(design: .monospaced)` on both skins, the way
    /// JetBrains Mono survives the web's Swiss. `Font.custom` scales with
    /// Dynamic Type via `UIFontMetrics` the same as `.system`, so accessibility
    /// text sizing keeps working on both display-family paths.
    func uiFont(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        if let displayFacesByWeight {
            let face = displayFacesByWeight[weight] ?? displayFacesByWeight[.regular] ?? "Hanken Grotesk"
            return Font.custom(face, size: size)
        } else if let displayFamily {
            return Font.custom(displayFamily, size: size).weight(weight)
        } else {
            return .system(size: size, weight: weight)
        }
    }

    static let dark = Palette(
        bg: Color(hex: 0x0A0D12),
        surface: Color(hex: 0x111620),
        surface2: Color(hex: 0x161D29),
        surface3: Color(hex: 0x1C2532),
        raised: Color(hex: 0x1A2230),
        border: Color(hex: 0x232D3D),
        border2: Color(hex: 0x2C3848),
        text: Color(hex: 0xE8EDF6),
        text2: Color(hex: 0xC4CEDD),
        muted: Color(hex: 0x8B98AE),
        faint: Color(hex: 0x5A6678),
        accent: Color(hex: 0x1FC7CD),
        accentInk: Color(hex: 0x04181A),
        accentSoft: Color(hex: 0x1FC7CD, alpha: 0.12),
        accentLine: Color(hex: 0x1FC7CD, alpha: 0.34),
        ok: Color(hex: 0x38D39A),
        okSoft: Color(hex: 0x38D39A, alpha: 0.12),
        okLine: Color(hex: 0x38D39A, alpha: 0.32),
        info: Color(hex: 0x5AA6FF),
        infoSoft: Color(hex: 0x5AA6FF, alpha: 0.12),
        infoLine: Color(hex: 0x5AA6FF, alpha: 0.32),
        warn: Color(hex: 0xF5B13D),
        warnSoft: Color(hex: 0xF5B13D, alpha: 0.13),
        warnLine: Color(hex: 0xF5B13D, alpha: 0.34),
        danger: Color(hex: 0xF6757E),
        dangerSoft: Color(hex: 0xF6757E, alpha: 0.12),
        dangerLine: Color(hex: 0xF6757E, alpha: 0.32),
        violet: Color(hex: 0xB08CFF),
        violetSoft: Color(hex: 0xB08CFF, alpha: 0.13),
        violetLine: Color(hex: 0xB08CFF, alpha: 0.32),
        idle: Color(hex: 0x6B788E),
        idleSoft: Color(hex: 0x6B788E, alpha: 0.14),
        idleLine: Color(hex: 0x6B788E, alpha: 0.30),
        isDark: true
    )

    static let light = Palette(
        bg: Color(hex: 0xF3F6FA),
        surface: .white,
        surface2: Color(hex: 0xF5F8FC),
        surface3: Color(hex: 0xEEF3F9),
        raised: .white,
        border: Color(hex: 0xE4EAF2),
        border2: Color(hex: 0xD3DCE8),
        text: Color(hex: 0x0E1722),
        text2: Color(hex: 0x2C3A4D),
        muted: Color(hex: 0x5A6678),
        faint: Color(hex: 0x8794A6),
        accent: Color(hex: 0x0C9AA0),
        accentInk: .white,
        accentSoft: Color(hex: 0x0C9AA0, alpha: 0.10),
        accentLine: Color(hex: 0x0C9AA0, alpha: 0.30),
        ok: Color(hex: 0x11A472),
        okSoft: Color(hex: 0x11A472, alpha: 0.11),
        okLine: Color(hex: 0x11A472, alpha: 0.28),
        info: Color(hex: 0x2F74E6),
        infoSoft: Color(hex: 0x2F74E6, alpha: 0.10),
        infoLine: Color(hex: 0x2F74E6, alpha: 0.26),
        warn: Color(hex: 0xC9871A),
        warnSoft: Color(hex: 0xC9871A, alpha: 0.13),
        warnLine: Color(hex: 0xC9871A, alpha: 0.30),
        danger: Color(hex: 0xD94A55),
        dangerSoft: Color(hex: 0xD94A55, alpha: 0.10),
        dangerLine: Color(hex: 0xD94A55, alpha: 0.26),
        violet: Color(hex: 0x7B54D6),
        violetSoft: Color(hex: 0x7B54D6, alpha: 0.11),
        violetLine: Color(hex: 0x7B54D6, alpha: 0.26),
        idle: Color(hex: 0x768296),
        idleSoft: Color(hex: 0x768296, alpha: 0.13),
        idleLine: Color(hex: 0x768296, alpha: 0.26),
        isDark: false
    )

    /// Swiss skin (portal `[data-skin="swiss"]` tokens 1:1): warm near-blacks,
    /// hairline borders, electric indigo — sharp corners + mono status chips.
    static let swissDark: Palette = {
        var p = Palette(
            bg: Color(hex: 0x0E0E10),
            surface: Color(hex: 0x151517),
            surface2: Color(hex: 0x1C1C1F),
            surface3: Color(hex: 0x242428),
            raised: Color(hex: 0x242428),
            border: Color(hex: 0x3A3A40),
            border2: Color(hex: 0x4A4A52),
            text: Color(hex: 0xF2F2EE),
            text2: Color(hex: 0xC9C9C2),
            muted: Color(hex: 0xA2A29A),
            faint: Color(hex: 0x6A6A64),
            accent: Color(hex: 0x5A72FF),
            accentInk: .white,
            accentSoft: Color(hex: 0x5A72FF, alpha: 0.13),
            accentLine: Color(hex: 0x5A72FF, alpha: 0.42),
            ok: Color(hex: 0x42B877),
            okSoft: Color(hex: 0x42B877, alpha: 0.15),
            okLine: Color(hex: 0x42B877, alpha: 0.40),
            info: Color(hex: 0x5A72FF),
            infoSoft: Color(hex: 0x5A72FF, alpha: 0.15),
            infoLine: Color(hex: 0x5A72FF, alpha: 0.40),
            warn: Color(hex: 0xE0A13A),
            warnSoft: Color(hex: 0xE0A13A, alpha: 0.16),
            warnLine: Color(hex: 0xE0A13A, alpha: 0.46),
            danger: Color(hex: 0xFF5A5F),
            dangerSoft: Color(hex: 0xFF5A5F, alpha: 0.15),
            dangerLine: Color(hex: 0xFF5A5F, alpha: 0.46),
            violet: Color(hex: 0x9A7BFF),
            violetSoft: Color(hex: 0x9A7BFF, alpha: 0.15),
            violetLine: Color(hex: 0x9A7BFF, alpha: 0.40),
            idle: Color(hex: 0x6A6A64),
            idleSoft: Color(hex: 0x6A6A64, alpha: 0.16),
            idleLine: Color(hex: 0x6A6A64, alpha: 0.34),
            isDark: true
        )
        p.applySwissTraits()
        return p
    }()

    /// Swiss light: paper surfaces with near-black hairlines — the editorial grid.
    static let swissLight: Palette = {
        var p = Palette(
            bg: Color(hex: 0xF3F3F0),
            surface: Color(hex: 0xFBFBF9),
            surface2: Color(hex: 0xECEBE4),
            surface3: Color(hex: 0xE3E2DA),
            raised: Color(hex: 0xFBFBF9),
            border: Color(hex: 0x16161A),
            border2: Color(hex: 0x16161A),
            text: Color(hex: 0x16161A),
            text2: Color(hex: 0x3A3931),
            muted: Color(hex: 0x6A685F),
            faint: Color(hex: 0x9A988C),
            accent: Color(hex: 0x1B4DFF),
            accentInk: .white,
            accentSoft: Color(hex: 0x1B4DFF, alpha: 0.10),
            accentLine: Color(hex: 0x1B4DFF, alpha: 0.42),
            ok: Color(hex: 0x157A4A),
            okSoft: Color(hex: 0x157A4A, alpha: 0.12),
            okLine: Color(hex: 0x157A4A, alpha: 0.38),
            info: Color(hex: 0x1B4DFF),
            infoSoft: Color(hex: 0x1B4DFF, alpha: 0.10),
            infoLine: Color(hex: 0x1B4DFF, alpha: 0.38),
            warn: Color(hex: 0xB26B00),
            warnSoft: Color(hex: 0xB26B00, alpha: 0.12),
            warnLine: Color(hex: 0xB26B00, alpha: 0.42),
            danger: Color(hex: 0xE5484D),
            dangerSoft: Color(hex: 0xE5484D, alpha: 0.11),
            dangerLine: Color(hex: 0xE5484D, alpha: 0.42),
            violet: Color(hex: 0x6D4BD6),
            violetSoft: Color(hex: 0x6D4BD6, alpha: 0.11),
            violetLine: Color(hex: 0x6D4BD6, alpha: 0.38),
            idle: Color(hex: 0x9A988C),
            idleSoft: Color(hex: 0x9A988C, alpha: 0.16),
            idleLine: Color(hex: 0x9A988C, alpha: 0.40),
            isDark: false
        )
        p.applySwissTraits()
        return p
    }()

    private mutating func applySwissTraits() {
        radiusCard = 2
        radiusButton = 2
        radiusTag = 0
        pillMono = true
        flatChrome = true
        displayFamily = "Space Grotesk"
    }

    /// Minimalist skin (portal `[data-skin="minimal"]` tokens 1:1, mig-045 web
    /// parity): deep warm near-black / calm near-white surfaces, one champagne-
    /// gold accent used sparingly, larger radii + hairline borders instead of
    /// boxed shadows. UI face is the web's self-hosted Hanken Grotesk, bundled
    /// as static TTF cuts converted from `hanken-grotesk-var.woff2` (font
    /// parity with web) — see `displayFacesByWeight` on `uiFont`.
    static let minimalDark: Palette = {
        var p = Palette(
            bg: Color(hex: 0x141414),
            surface: Color(hex: 0x1B1B1A),
            surface2: Color(hex: 0x212120),
            surface3: Color(hex: 0x282826),
            raised: Color(hex: 0x212120),
            border: Color(hex: 0x322F2B),
            border2: Color(hex: 0x3D3934),
            text: Color(hex: 0xF5F0E6),
            text2: Color(hex: 0xCEC7B8),
            muted: Color(hex: 0x958D7D),
            faint: Color(hex: 0x696153),
            accent: Color(hex: 0xE7C368),
            accentInk: Color(hex: 0x221B10),
            accentSoft: Color(hex: 0xE7C368, alpha: 0.12),
            accentLine: Color(hex: 0xE7C368, alpha: 0.34),
            ok: Color(hex: 0x6FB894),
            okSoft: Color(hex: 0x6FB894, alpha: 0.12),
            okLine: Color(hex: 0x6FB894, alpha: 0.30),
            info: Color(hex: 0x7EA3C9),
            infoSoft: Color(hex: 0x7EA3C9, alpha: 0.12),
            infoLine: Color(hex: 0x7EA3C9, alpha: 0.30),
            warn: Color(hex: 0xCC9F5A),
            warnSoft: Color(hex: 0xCC9F5A, alpha: 0.13),
            warnLine: Color(hex: 0xCC9F5A, alpha: 0.32),
            danger: Color(hex: 0xC97A72),
            dangerSoft: Color(hex: 0xC97A72, alpha: 0.12),
            dangerLine: Color(hex: 0xC97A72, alpha: 0.30),
            violet: Color(hex: 0xA693C4),
            violetSoft: Color(hex: 0xA693C4, alpha: 0.12),
            violetLine: Color(hex: 0xA693C4, alpha: 0.30),
            idle: Color(hex: 0x6E6558),
            idleSoft: Color(hex: 0x6E6558, alpha: 0.16),
            idleLine: Color(hex: 0x6E6558, alpha: 0.30),
            isDark: true
        )
        p.applyMinimalTraits()
        return p
    }()

    /// Minimalist light: calm near-white surfaces, the gold accent darkened
    /// for AA text/interactive contrast (same relationship the web skin uses
    /// between `--gold` and `--accent-text`).
    static let minimalLight: Palette = {
        var p = Palette(
            bg: Color(hex: 0xFAF8F2),
            surface: Color(hex: 0xFFFFFF),
            surface2: Color(hex: 0xF6F3EC),
            surface3: Color(hex: 0xF0EBE0),
            raised: Color(hex: 0xFFFFFF),
            border: Color(hex: 0xE7E0D2),
            border2: Color(hex: 0xDCD3BF),
            text: Color(hex: 0x1A1A1A),
            text2: Color(hex: 0x423D33),
            muted: Color(hex: 0x7C7264),
            faint: Color(hex: 0xA49A89),
            accent: Color(hex: 0x96721A),
            accentInk: Color(hex: 0xFFFFFF),
            accentSoft: Color(hex: 0x96721A, alpha: 0.10),
            accentLine: Color(hex: 0x96721A, alpha: 0.32),
            ok: Color(hex: 0x3F8462),
            okSoft: Color(hex: 0x3F8462, alpha: 0.11),
            okLine: Color(hex: 0x3F8462, alpha: 0.28),
            info: Color(hex: 0x3F6C96),
            infoSoft: Color(hex: 0x3F6C96, alpha: 0.10),
            infoLine: Color(hex: 0x3F6C96, alpha: 0.26),
            warn: Color(hex: 0x9C7218),
            warnSoft: Color(hex: 0x9C7218, alpha: 0.12),
            warnLine: Color(hex: 0x9C7218, alpha: 0.30),
            danger: Color(hex: 0xA4483E),
            dangerSoft: Color(hex: 0xA4483E, alpha: 0.10),
            dangerLine: Color(hex: 0xA4483E, alpha: 0.26),
            violet: Color(hex: 0x6F5A92),
            violetSoft: Color(hex: 0x6F5A92, alpha: 0.11),
            violetLine: Color(hex: 0x6F5A92, alpha: 0.26),
            idle: Color(hex: 0x918879),
            idleSoft: Color(hex: 0x918879, alpha: 0.13),
            idleLine: Color(hex: 0x918879, alpha: 0.26),
            isDark: false
        )
        p.applyMinimalTraits()
        return p
    }()

    /// Web parity: larger radii (`.card` 18px, `.btn`/`.tag` 12px), pill text
    /// stays normal case (only Swiss goes mono), flat elevation — no brand
    /// radial glow and `box-shadow: none` on cards, same as the web's
    /// `--shadow-sm` reduction + hairline-instead-of-boxed-border direction.
    /// `displayFamily` stays nil — Minimal routes fonts through
    /// `displayFacesByWeight` instead (see `uiFont`), since it needs distinct
    /// bundled files per weight rather than one variable/`.weight()` pair.
    private mutating func applyMinimalTraits() {
        radiusCard = 18
        radiusButton = 12
        radiusTag = 12
        pillMono = false
        flatChrome = true
        displayFamily = nil
        displayFacesByWeight = Palette.hankenGroteskFacesByWeight
    }

    // MARK: Linear (default skin) — web v2 tokens 1:1

    /// Inter static cuts (bundled), keyed by weight like Hanken Grotesk.
    static let interFacesByWeight: [Font.Weight: String] = [
        .regular: "Inter-Regular",
        .medium: "Inter-Medium",
        .semibold: "Inter-SemiBold",
        .bold: "Inter-Bold",
        .heavy: "Inter-Bold",
    ]

    /// Linear dark (`v2-tokens.css` dark block): near-black window, hairline
    /// borders, indigo accent (text-safe `#8D93F7`; buttons fill `#5E6AD2`).
    static let linearDark: Palette = {
        var p = Palette(
            bg: Color(hex: 0x0E0F10),
            surface: Color(hex: 0x151618),
            surface2: Color(hex: 0x1C1D21),
            surface3: Color(hex: 0x232427),
            raised: Color(hex: 0x1E1F23),
            border: Color(hex: 0x25262A),
            border2: Color(hex: 0x33353A),
            text: Color(hex: 0xEEEFF1),
            text2: Color(hex: 0xB4B7BE),
            muted: Color(hex: 0x8A8F98),
            faint: Color(hex: 0x82868D),
            accent: Color(hex: 0x8D93F7),
            accentInk: Color(hex: 0x0E0F10),
            accentSoft: Color(hex: 0x8D93F7, alpha: 0.14),
            accentLine: Color(hex: 0x8D93F7, alpha: 0.34),
            ok: Color(hex: 0x4CB782),
            okSoft: Color(hex: 0x4CB782, alpha: 0.14),
            okLine: Color(hex: 0x4CB782, alpha: 0.32),
            info: Color(hex: 0x4EA7FC),
            infoSoft: Color(hex: 0x4EA7FC, alpha: 0.14),
            infoLine: Color(hex: 0x4EA7FC, alpha: 0.32),
            warn: Color(hex: 0xE2A336),
            warnSoft: Color(hex: 0xE2A336, alpha: 0.14),
            warnLine: Color(hex: 0xE2A336, alpha: 0.34),
            danger: Color(hex: 0xEE7070),
            dangerSoft: Color(hex: 0xEE7070, alpha: 0.14),
            dangerLine: Color(hex: 0xEE7070, alpha: 0.32),
            violet: Color(hex: 0xA78BFA),
            violetSoft: Color(hex: 0xA78BFA, alpha: 0.14),
            violetLine: Color(hex: 0xA78BFA, alpha: 0.32),
            idle: Color(hex: 0x8A8F98),
            idleSoft: Color(hex: 0x8A8F98, alpha: 0.14),
            idleLine: Color(hex: 0x8A8F98, alpha: 0.30),
            isDark: true
        )
        p.primaryFill = Color(hex: 0x5E6AD2)
        p.applyLinearTraits()
        return p
    }()

    /// Linear light (`v2-tokens.css` light block).
    static let linearLight: Palette = {
        var p = Palette(
            bg: Color(hex: 0xF4F4F5),
            surface: .white,
            surface2: Color(hex: 0xF7F7F8),
            surface3: Color(hex: 0xEDEDEF),
            raised: .white,
            border: Color(hex: 0xE6E6E9),
            border2: Color(hex: 0xD5D6DA),
            text: Color(hex: 0x1C1D1F),
            text2: Color(hex: 0x4E525A),
            muted: Color(hex: 0x62666E),
            faint: Color(hex: 0x6D7077),
            accent: Color(hex: 0x505AC9),
            accentInk: .white,
            accentSoft: Color(hex: 0x505AC9, alpha: 0.10),
            accentLine: Color(hex: 0x505AC9, alpha: 0.30),
            ok: Color(hex: 0x187A4C),
            okSoft: Color(hex: 0x187A4C, alpha: 0.10),
            okLine: Color(hex: 0x187A4C, alpha: 0.28),
            info: Color(hex: 0x1A68BA),
            infoSoft: Color(hex: 0x1A68BA, alpha: 0.10),
            infoLine: Color(hex: 0x1A68BA, alpha: 0.26),
            warn: Color(hex: 0x955500),
            warnSoft: Color(hex: 0x955500, alpha: 0.10),
            warnLine: Color(hex: 0x955500, alpha: 0.30),
            danger: Color(hex: 0xC23434),
            dangerSoft: Color(hex: 0xC23434, alpha: 0.09),
            dangerLine: Color(hex: 0xC23434, alpha: 0.30),
            violet: Color(hex: 0x6E56CF),
            violetSoft: Color(hex: 0x6E56CF, alpha: 0.10),
            violetLine: Color(hex: 0x6E56CF, alpha: 0.26),
            idle: Color(hex: 0x62666E),
            idleSoft: Color(hex: 0x62666E, alpha: 0.10),
            idleLine: Color(hex: 0x62666E, alpha: 0.26),
            isDark: false
        )
        p.primaryFill = Color(hex: 0x5E6AD2)
        p.applyLinearTraits()
        return p
    }()

    private mutating func applyLinearTraits() {
        radiusCard = 10
        radiusButton = 7
        radiusTag = 5
        pillMono = false
        flatChrome = true
        displayFamily = nil
        displayFacesByWeight = Palette.interFacesByWeight
    }

    /// Resolve for an explicit theme mode + skin; Auto resolves per system in
    /// views via the environment (see `OrchaThemed`).
    static func current(_ mode: ThemeMode, skin: SkinMode = .classic, systemDark: Bool = true) -> Palette {
        let dark = switch mode {
        case .auto: systemDark
        case .dark: true
        case .light: false
        }
        return switch skin {
        case .classic: dark ? .linearDark : .linearLight
        case .swiss: dark ? .swissDark : .swissLight
        case .minimal: dark ? .minimalDark : .minimalLight
        }
    }
}

extension Color {
    /// Row 447: iOS draws the label of a swipe action white. In the dark skins the status colours are too
    /// light for that, so this is the same colour, darker step by step, until white text on it reads (4.5:1).
    var whiteLabelFill: Color {
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0, alpha: CGFloat = 0
        guard UIColor(self).getRed(&red, green: &green, blue: &blue, alpha: &alpha) else { return self }
        while Self.whiteContrast(red, green, blue) < 4.5 {
            red *= 0.97; green *= 0.97; blue *= 0.97
        }
        return Color(.sRGB, red: red, green: green, blue: blue, opacity: 1)
    }

    /// The WCAG contrast of white text on this colour.
    static func whiteContrast(_ red: CGFloat, _ green: CGFloat, _ blue: CGFloat) -> CGFloat {
        func linear(_ v: CGFloat) -> CGFloat { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 1.05 / (0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue) + 0.05)
    }

    init(hex: UInt32, alpha: Double = 1.0) {
        self.init(
            .sRGB,
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255,
            opacity: alpha
        )
    }
}
