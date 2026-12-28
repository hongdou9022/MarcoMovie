// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Tactile Physical Card Deck, Poster Cards, Card Popup & Floating 3-Way Pill Bar

import MarcoIOSCore
import UIKit

// MARK: - Unified Wallet Hub Tabs (Bottom 3-Way Floating Pills)

public enum MarcoWalletHubTab: Int, CaseIterable, Sendable {
    case subscriptions = 0
    case live = 1
    case netdisk = 2

    public var title: String {
        switch self {
        case .subscriptions: return "订阅源"
        case .live: return "直播源"
        case .netdisk: return "网盘"
        }
    }

    public var headerTitle: String { title }

    public var symbolName: String {
        switch self {
        case .subscriptions: return "rectangle.stack.fill"
        case .live: return "tv.fill"
        case .netdisk: return "icloud.fill"
        }
    }

    public var accessibilityIdentifier: String {
        switch self {
        case .subscriptions: return "marco.wallet.tab.subscriptions"
        case .live: return "marco.wallet.tab.live"
        case .netdisk: return "marco.wallet.tab.netdisk"
        }
    }
}

// MARK: - Poster Motif Style

/// Shared poster artwork for the deck and its enlarged detail card.
public enum MarcoWalletPosterPattern: Int, CaseIterable, Sendable {
    case editorialMonogram = 0
    case diagonalRibbon = 1
    case studioCircles = 2
    case swissGrid = 3
    case orbit
    case waves
    case gingham
    case arches
    case pebbles
    case burst
    case folds
}

// MARK: - Detail Quick-Action Tile Spec (Rounded Icon+Label Row under Docked Card)

public struct MarcoWalletQuickActionSpec {
    public let title: String
    public let symbolName: String
    public let tint: UIColor?
    public let isDestructive: Bool
    public let accessibilityIdentifier: String?
    public let handler: () -> Void

    public init(
        title: String,
        symbolName: String,
        tint: UIColor? = nil,
        isDestructive: Bool = false,
        accessibilityIdentifier: String? = nil,
        handler: @escaping () -> Void
    ) {
        self.title = title
        self.symbolName = symbolName
        self.tint = tint
        self.isDestructive = isDestructive
        self.accessibilityIdentifier = accessibilityIdentifier
        self.handler = handler
    }
}

// MARK: - Wallet Card Descriptor

/// Visual & interactive specification for a single physical poster card inside `MarcoWalletCardStackView`.
/// A single tap on any exposed face opens that card directly.
public struct MarcoWalletCardSpec {
    public let id: String
    public let title: String
    public let tag: String
    public let subtitle: String
    public let statusText: String
    public let brandIcon: MarcoResourceBrandIcon?
    public let monogramText: String?
    public let posterPattern: MarcoWalletPosterPattern
    public let detailTitle: String?
    public let detailSubtitle: String?
    public let isStarred: Bool
    public let quickActions: [MarcoWalletQuickActionSpec]
    public let accessibilityIdentifier: String?
    /// Lazy builder returning the full interactive content view displayed below the docked card.
    public let expandedBodyBuilder: (() -> UIView)?
    /// Callback fired after a docked card finishes returning to the physical deck.
    public let onPutBack: (() -> Void)?
    /// Tap handler (invoked directly when `expandedBodyBuilder == nil`, or notified when expanding).
    public let onTap: () -> Void

    public init(
        id: String,
        title: String,
        tag: String = "",
        subtitle: String = "",
        statusText: String = "",
        brandIcon: MarcoResourceBrandIcon? = nil,
        monogramText: String? = nil,
        posterPattern: MarcoWalletPosterPattern = .editorialMonogram,
        detailTitle: String? = nil,
        detailSubtitle: String? = nil,
        isStarred: Bool = false,
        quickActions: [MarcoWalletQuickActionSpec] = [],
        accessibilityIdentifier: String? = nil,
        expandedBodyBuilder: (() -> UIView)? = nil,
        onPutBack: (() -> Void)? = nil,
        onTap: @escaping () -> Void
    ) {
        self.id = id
        self.title = title
        self.tag = tag
        self.subtitle = subtitle
        self.statusText = statusText
        self.brandIcon = brandIcon
        self.monogramText = monogramText
        self.posterPattern = posterPattern
        self.detailTitle = detailTitle
        self.detailSubtitle = detailSubtitle
        self.isStarred = isStarred
        self.quickActions = quickActions
        self.accessibilityIdentifier = accessibilityIdentifier
        self.expandedBodyBuilder = expandedBodyBuilder
        self.onPutBack = onPutBack
        self.onTap = onTap
    }
}

// MARK: - Quick-Action Rounded Tile Row (Matches Reference Detail Action Strip)

public final class MarcoWalletQuickActionTilesRow: UIView {
    private let stackView = UIStackView()

    public init(actions: [MarcoWalletQuickActionSpec]) {
        super.init(frame: .zero)
        translatesAutoresizingMaskIntoConstraints = false
        setup(actions: actions)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup(actions: [MarcoWalletQuickActionSpec]) {
        stackView.translatesAutoresizingMaskIntoConstraints = false
        stackView.axis = .horizontal
        stackView.spacing = 10
        stackView.distribution = .fillEqually
        stackView.alignment = .fill
        addSubview(stackView)

        NSLayoutConstraint.activate([
            stackView.topAnchor.constraint(equalTo: topAnchor),
            stackView.leadingAnchor.constraint(equalTo: leadingAnchor),
            stackView.trailingAnchor.constraint(equalTo: trailingAnchor),
            stackView.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])

        for spec in actions {
            let tile = makeTile(for: spec)
            stackView.addArrangedSubview(tile)
        }
    }

    private func makeTile(for spec: MarcoWalletQuickActionSpec) -> UIControl {
        let tile = UIControl()
        tile.translatesAutoresizingMaskIntoConstraints = false
        tile.accessibilityIdentifier = spec.accessibilityIdentifier
        tile.backgroundColor = MarcoColors.cardSurface
        tile.applyContinuousCorners(16)
        tile.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        tile.heightAnchor.constraint(equalToConstant: 66).isActive = true

        let fg: UIColor
        if spec.isDestructive {
            fg = MarcoColors.destructive
        } else if let custom = spec.tint {
            fg = custom
        } else {
            fg = MarcoColors.primaryText
        }

        let inner = UIStackView()
        inner.translatesAutoresizingMaskIntoConstraints = false
        inner.axis = .vertical
        inner.alignment = .center
        inner.spacing = 5
        inner.isUserInteractionEnabled = false
        tile.addSubview(inner)

        let iconView = UIImageView(image: MarcoSymbols.image(
            spec.symbolName,
            pointSize: 18,
            weight: .semibold,
            hierarchicalColor: fg
        ))
        iconView.contentMode = .scaleAspectFit

        let titleLbl = UILabel()
        titleLbl.text = spec.title
        titleLbl.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        titleLbl.textColor = spec.isDestructive ? MarcoColors.destructive : MarcoColors.primaryText
        titleLbl.numberOfLines = 1
        titleLbl.adjustsFontSizeToFitWidth = true
        titleLbl.minimumScaleFactor = 0.80

        inner.addArrangedSubview(iconView)
        inner.addArrangedSubview(titleLbl)

        NSLayoutConstraint.activate([
            inner.centerXAnchor.constraint(equalTo: tile.centerXAnchor),
            inner.centerYAnchor.constraint(equalTo: tile.centerYAnchor),
            inner.leadingAnchor.constraint(greaterThanOrEqualTo: tile.leadingAnchor, constant: 6),
            inner.trailingAnchor.constraint(lessThanOrEqualTo: tile.trailingAnchor, constant: -6),
        ])

        tile.addAction(UIAction { [weak tile] _ in
            MarcoHaptics.selection()
            if let tile = tile {
                UIView.animate(withDuration: 0.12, animations: {
                    tile.transform = CGAffineTransform(scaleX: 0.95, y: 0.95)
                }) { _ in
                    UIView.animate(withDuration: 0.22, delay: 0, usingSpringWithDamping: 0.72, initialSpringVelocity: 0.5) {
                        tile.transform = .identity
                    }
                }
            }
            spec.handler()
        }, for: .touchUpInside)

        return tile
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            for view in stackView.arrangedSubviews {
                view.applyHairlineBorder(color: MarcoColors.hairlineBorder)
            }
        }
    }
}

// MARK: - Individual Physical Poster Pass Card View

@MainActor
private extension MarcoWalletPosterPattern {
    static func color(_ rgb: UInt32) -> UIColor {
        UIColor(red: CGFloat(rgb >> 16) / 255,
                green: CGFloat((rgb >> 8) & 255) / 255,
                blue: CGFloat(rgb & 255) / 255, alpha: 1)
    }

    var colors: (paper: UInt32, ink: UInt32) {
        switch self {
        case .editorialMonogram: return (0xFF5225, 0x171319)
        case .diagonalRibbon:    return (0xFFFBF0, 0x1836A6)
        case .studioCircles:     return (0xFFBBDA, 0x4C0B2D)
        case .swissGrid:         return (0x18151B, 0xFFF7E9)
        case .orbit:             return (0x2426AE, 0xFFFFFF)
        case .waves:             return (0x004632, 0xFFF4DB)
        case .gingham:           return (0xFFF0D6, 0x8E161C)
        case .arches:            return (0xFFFDF5, 0x19181C)
        case .pebbles:           return (0xD7BCFF, 0x281043)
        case .burst:             return (0xFFDC29, 0x1B154D)
        case .folds:             return (0x5F0830, 0xFFC2DE)
        }
    }

    func draw(in context: CGContext) {
        func fill(_ color: UInt32) {
            context.setFillColor(Self.color(color).cgColor)
        }
        func block(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ color: UInt32) {
            fill(color)
            context.fill(CGRect(x: x, y: y, width: w, height: h))
        }
        func oval(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ color: UInt32) {
            fill(color)
            context.fillEllipse(in: CGRect(x: x, y: y, width: w, height: h))
        }
        func polygon(_ points: [(CGFloat, CGFloat)], _ color: UInt32) {
            fill(color)
            context.addLines(between: points.map { CGPoint(x: $0.0, y: $0.1) })
            context.fillPath()
        }

        block(0, 0, 352, 200, colors.paper)
        switch self {
        case .editorialMonogram:
            break // Display type fills the entire centre.
        case .diagonalRibbon:
            for (index, color) in ([0xFF4E68, 0x203AE6, 0x91CEFF, 0xD9F340] as [UInt32]).enumerated() {
                let x = 176 + CGFloat(index) * 48
                polygon([(x, 0), (x + 49, 0), (x + 136, 200), (x + 87, 200)], color)
            }
            polygon([(274, 200), (352, 47), (352, 200)], 0x14238B)
        case .studioCircles:
            context.translateBy(x: 296, y: 114)
            context.setStrokeColor(Self.color(0xFFFCED).cgColor)
            context.setLineWidth(10)
            for _ in 0..<6 {
                context.strokeEllipse(in: CGRect(x: -29, y: -111, width: 58, height: 100))
                context.rotate(by: .pi / 3)
            }
            oval(-29, -29, 58, 58, 0xFF4427)
        case .swissGrid:
            block(176, 0, 88, 100, 0xFF5023)
            block(264, 0, 88, 100, 0xAB91FF)
            block(176, 100, 88, 100, 0x18C898)
            block(264, 100, 88, 100, 0xFFCA26)
            oval(176, 6, 88, 88, 0xFFDE38)
            polygon([(264, 100), (352, 0), (352, 100)], 0x5931BB)
            polygon([(176, 200), (220, 100), (264, 200)], 0x003B34)
        case .orbit:
            for ring in 0..<5 {
                let radius = 126 - CGFloat(ring) * 22
                oval(296 - radius, 114 - radius, radius * 2, radius * 2, ring.isMultiple(of: 2) ? 0x89C9FF : 0x141062)
            }
            oval(197, 32, 35, 35, 0xFF613E)
            oval(270, 175, 20, 20, 0xFFDE56)
        case .waves:
            oval(238, 21, 74, 74, 0xF6D759)
            context.setStrokeColor(Self.color(0x70E1AB).cgColor)
            context.setLineWidth(5)
            for i in 0..<14 {
                let y = 90 + CGFloat(i) * 10
                context.move(to: CGPoint(x: 177, y: y))
                context.addCurve(to: CGPoint(x: 365, y: y - 30),
                                 control1: CGPoint(x: 233, y: y - 99),
                                 control2: CGPoint(x: 285, y: y + 77))
                context.strokePath()
            }
        case .gingham:
            for row in 0..<5 {
                block(0, CGFloat(row) * 42, 352, 21, 0xFFB5A2)
            }
            for index in 0..<9 {
                let offset = CGFloat(index) * 42
                block(offset, 0, 21, 200, 0xFFB5A2)
                for row in 0..<5 {
                    block(offset, CGFloat(row) * 42, 21, 21, 0xDB4539)
                }
            }
            oval(-103, -51, 332, 302, colors.paper)
        case .arches:
            for (i, color) in ([0xC2ED28, 0x77C7FF, 0xFF692B] as [UInt32]).enumerated() {
                let x = 10 + CGFloat(i) * 113
                let y: CGFloat = i == 1 ? 81 : (i == 2 ? 116 : 99)
                oval(x, y, 105, 105, color)
                block(x, y + 52, 105, 70, color)
                for eye in [x + 30, x + 59] {
                    oval(eye, y + 28, 17, 17, 0xFFFFFF)
                    oval(eye + CGFloat(i) * 4, y + 33, 9, 9, 0x16141D)
                }
            }
        case .pebbles:
            let stones: [UInt32] = [0xFF472D, 0x422066, 0x026D58, 0xFF93CC, 0xF3B323, 0x441FFF]
            for col in 0..<5 {
                for row in 0..<5 {
                    let x = 171 + CGFloat(col) * 39
                    let y = CGFloat(row) * 48 - (col.isMultiple(of: 2) ? 16 : 0)
                    oval(x, y, 37, 46, stones[(row * 2 + col * 5) % stones.count])
                }
            }
        case .burst:
            context.translateBy(x: 296, y: 114)
            var vertices: [(CGFloat, CGFloat)] = []
            for i in 0..<32 {
                let angle = CGFloat(i) * .pi / 16
                let radius: CGFloat = i.isMultiple(of: 2) ? 128 : 75
                vertices.append((cos(angle) * radius, sin(angle) * radius))
            }
            polygon(vertices, 0x3825CC)
            oval(-45, -45, 90, 90, 0xFF5F3E)
        case .folds:
            let swatches: [UInt32] = [0xFF67A6, 0xB40054, 0xF01F72, 0xFFC1DB, 0x890942]
            for col in 0..<4 {
                for row in 0..<4 {
                    let x = 176 + CGFloat(col) * 50
                    let y = CGFloat(row) * 50
                    let i = (row * 2 + col) % swatches.count
                    block(x, y, 50, 50, swatches[i])
                    let tip = row.isMultiple(of: 2) ? x : x + 50
                    polygon([(x, y), (x + 50, y), (tip, y + 50)], swatches[(i + 2) % swatches.count])
                }
            }
        }
    }
}

/// The deck, detail header and subsequent account refreshes share one finish per
/// icon or print. All compositing runs at a fixed design size, never in the scroll loop.
@MainActor
private final class WalletCardFinish {
    static let size = CGSize(width: 352, height: 200)
    static let stampEdge: CGFloat = 134
    static let stampCenter = CGPoint(x: 264, y: 99)

    private static let cache = NSCache<NSString, WalletCardFinish>()

    static func finish(brand: MarcoResourceBrandIcon?, pattern: MarcoWalletPosterPattern) -> WalletCardFinish {
        let key = (brand?.rawValue ?? "print-\(pattern.rawValue)") as NSString
        if let existing = cache.object(forKey: key) { return existing }
        let finish = WalletCardFinish(brand: brand, pattern: pattern)
        cache.setObject(finish, forKey: key)
        return finish
    }

    let face: UIImage
    let emblem: UIImage?
    let ink: UIColor

    private init(brand: MarcoResourceBrandIcon?, pattern: MarcoWalletPosterPattern) {
        let base = brand?.colorEnd ?? MarcoWalletPosterPattern.color(pattern.colors.paper)
        let light = brand?.colorStart ?? base
        ink = brand == nil ? MarcoWalletPosterPattern.color(pattern.colors.ink) : .white
        let format = UIGraphicsImageRendererFormat()
        format.preferredRange = .standard
        format.scale = 2
        let glyph = brand.map {
            MarcoResourceBrandIcons.glyphImage(for: $0, size: CGSize(width: 116, height: 116))
        }
        emblem = glyph.map { Self.raisedEmblem($0, base: base, light: light, format: format) }

        format.opaque = true
        face = UIGraphicsImageRenderer(size: Self.size, format: format).image { renderer in
            let cg = renderer.cgContext
            cg.saveGState()
            if let glyph = glyph {
                // The same silhouette and pigments as the app's drive icon.
                Self.gradient(cg, [Self.tint(base, toward: 0, by: 0.48),
                                   Self.tint(base, toward: 0, by: 0.30), base, light],
                              from: CGPoint(x: 0, y: 156), to: CGPoint(x: 347, y: 36))
                glyph.draw(in: CGRect(x: 107, y: -58, width: 314, height: 314),
                           blendMode: .normal, alpha: 0.115)
                let edge = Self.stampEdge
                let plate = CGRect(x: Self.stampCenter.x - edge / 2, y: Self.stampCenter.y - edge / 2,
                                   width: edge, height: edge)
                cg.setShadow(offset: CGSize(width: 0, height: 8), blur: 11,
                             color: UIColor.black.withAlphaComponent(0.28).cgColor)
                Self.tint(base, toward: 0, by: 0.32).setFill()
                UIBezierPath(roundedRect: plate.offsetBy(dx: 0, dy: 3), cornerRadius: 41).fill()
            } else {
                pattern.draw(in: cg)
            }
            cg.restoreGState()

            // Broad lighting across the face, with no separate lower lip.
            Self.gradient(cg, [UIColor.white.withAlphaComponent(0.14), .clear,
                               UIColor.black.withAlphaComponent(0.06)],
                          stops: [0, 0.42, 1], from: .zero, to: CGPoint(x: 0, y: 200))
        }
    }

    private static func raisedEmblem(_ glyph: UIImage, base: UIColor, light: UIColor,
                                      format: UIGraphicsImageRendererFormat) -> UIImage {
        let size = CGSize(width: 128, height: 128)
        return UIGraphicsImageRenderer(size: size, format: format).image { renderer in
            let cg = renderer.cgContext
            let rect = CGRect(x: 6, y: 3, width: 116, height: 116)
            cg.saveGState()
            cg.setShadow(offset: CGSize(width: 0, height: 3), blur: 5,
                         color: UIColor.black.withAlphaComponent(0.34).cgColor)
            glyph.withTintColor(Self.tint(base, toward: 0, by: 0.10), renderingMode: .alwaysOriginal)
                .draw(in: rect.offsetBy(dx: 0, dy: 4))
            cg.restoreGState()
            glyph.withTintColor(Self.tint(light, toward: 1, by: 0.42), renderingMode: .alwaysOriginal)
                .draw(in: rect.offsetBy(dx: 0, dy: 2))

            // Tint only the front of the relief, preserving the logo cut-outs.
            cg.beginTransparencyLayer(auxiliaryInfo: nil)
            glyph.draw(in: rect)
            cg.setBlendMode(.sourceAtop)
            Self.gradient(cg, [.white, .white, Self.tint(light, toward: 1, by: 0.75)],
                          from: CGPoint(x: 64, y: 14), to: CGPoint(x: 64, y: 110))
            cg.endTransparencyLayer()
        }
    }

    private static func gradient(_ cg: CGContext, _ colors: [UIColor], stops: [CGFloat]? = nil,
                                 from: CGPoint, to: CGPoint) {
        guard let gradient = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(),
                                        colors: colors.map(\.cgColor) as CFArray, locations: stops) else { return }
        cg.drawLinearGradient(gradient, start: from, end: to, options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    }

    private static func tint(_ color: UIColor, toward target: CGFloat, by amount: CGFloat) -> UIColor {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        guard color.getRed(&r, green: &g, blue: &b, alpha: &a) else { return color }
        func mix(_ channel: CGFloat) -> CGFloat { channel + (target - channel) * amount }
        return UIColor(red: mix(r), green: mix(g), blue: mix(b), alpha: 1)
    }
}

public final class MarcoWalletCardView: UIControl {
    private let paper = UIImageView()
    private let titleLabel = UILabel()
    private let starBadge = UIView()
    private let starIconView = UIImageView()
    private let starTextLabel = UILabel()
    private let monogramLabel = UILabel()
    private let tagLabel = UILabel()
    private let statusLabel = UILabel()
    private let arrow = UIImageView(image: UIImage(systemName: "arrow.up.right"))
    private var brandStamp: MarcoGradientSquircleView?
    private var pattern: MarcoWalletPosterPattern = .editorialMonogram
    private var finish: WalletCardFinish?
    private var tapHandler: (() -> Void)?

    public var cardId: String = ""
    public private(set) var isStarred: Bool = false
    internal var restingTransform3D: CATransform3D = CATransform3DIdentity
    internal var restingShadowOpacity: Float = 0.07

    public override init(frame: CGRect) {
        super.init(frame: frame)
        isAccessibilityElement = true
        accessibilityTraits = .button
        layer.shadowColor = UIColor.black.cgColor
        layer.shadowOpacity = 0.07
        layer.shadowRadius = 10
        layer.shadowOffset = CGSize(width: 0, height: 2)
        paper.clipsToBounds = true
        paper.layer.cornerCurve = .continuous
        addSubview(paper)
        for label in [titleLabel, monogramLabel, statusLabel, tagLabel] {
            label.adjustsFontSizeToFitWidth = true
            label.baselineAdjustment = .alignCenters
            label.lineBreakMode = .byTruncatingTail
            label.shadowOffset = CGSize(width: 0, height: 1)
            paper.addSubview(label)
        }
        titleLabel.layer.anchorPoint = CGPoint(x: 0, y: 0.5)
        titleLabel.minimumScaleFactor = 0.48
        monogramLabel.minimumScaleFactor = 0.32
        monogramLabel.textAlignment = .center
        tagLabel.minimumScaleFactor = 0.86
        statusLabel.minimumScaleFactor = 0.80
        arrow.contentMode = .scaleAspectFit
        paper.addSubview(arrow)

        starBadge.layer.anchorPoint = CGPoint(x: 1, y: 0.5)
        starBadge.layer.cornerCurve = .continuous
        starBadge.backgroundColor = UIColor.black.withAlphaComponent(0.34)
        starBadge.layer.borderWidth = 1
        starBadge.layer.borderColor = MarcoColors.ratingGold.withAlphaComponent(0.65).cgColor
        starBadge.isUserInteractionEnabled = false
        starBadge.isHidden = true
        starBadge.accessibilityIdentifier = "marco.wallet.card.star_badge"
        starIconView.image = MarcoSymbols.image(
            "star.fill",
            pointSize: 12,
            weight: .bold,
            hierarchicalColor: MarcoColors.ratingGold
        )
        starIconView.contentMode = .scaleAspectFit
        starTextLabel.text = "当前"
        starTextLabel.textColor = MarcoColors.ratingGold
        starTextLabel.textAlignment = .center
        starBadge.addSubview(starIconView)
        starBadge.addSubview(starTextLabel)
        paper.addSubview(starBadge)

        addTarget(self, action: #selector(handleTap), for: .touchUpInside)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    public func configure(with spec: MarcoWalletCardSpec, onTap: (() -> Void)? = nil) {
        cardId = spec.id
        isStarred = spec.isStarred
        starBadge.isHidden = !spec.isStarred
        accessibilityIdentifier = spec.accessibilityIdentifier
        accessibilityLabel = spec.title
        var valueParts: [String] = []
        if spec.isStarred { valueParts.append("★ 当前选择") }
        valueParts.append(contentsOf: [spec.tag, spec.statusText, spec.subtitle].filter { !$0.isEmpty })
        accessibilityValue = valueParts.joined(separator: "，")
        tapHandler = onTap ?? spec.onTap
        pattern = spec.posterPattern
        titleLabel.text = spec.title
        statusLabel.text = spec.statusText
        tagLabel.text = spec.tag.isEmpty ? spec.subtitle : spec.tag
        monogramLabel.text = (spec.monogramText ?? String(spec.title.prefix(3))).uppercased()
        monogramLabel.isHidden = spec.brandIcon != nil || pattern != .editorialMonogram

        let material = WalletCardFinish.finish(brand: spec.brandIcon, pattern: pattern)
        if finish !== material {
            finish = material
            paper.image = material.face
            for label in [titleLabel, monogramLabel, statusLabel, tagLabel] {
                label.textColor = material.ink
                label.shadowColor = spec.brandIcon == nil ? nil : UIColor.black.withAlphaComponent(0.22)
            }
            arrow.tintColor = material.ink

            if let brand = spec.brandIcon {
                let stamp = brandStamp ?? MarcoGradientSquircleView()
                if brandStamp == nil {
                    paper.addSubview(stamp)
                    brandStamp = stamp
                }
                stamp.configure(colorStart: brand.colorStart, colorEnd: brand.colorEnd,
                                image: material.emblem, iconSize: 128, cornerRadius: 41)
                stamp.layer.borderWidth = 1
                stamp.layer.borderColor = UIColor.white.withAlphaComponent(0.48).cgColor
            } else {
                brandStamp?.removeFromSuperview()
                brandStamp = nil
            }
        }
        setNeedsLayout()
    }

    fileprivate var exposedHeightRatio: CGFloat = 1 {
        didSet {
            if abs(oldValue - exposedHeightRatio) > 0.00001 { fitExposedHeader() }
        }
    }

    var titleFrameForTesting: CGRect { titleLabel.convert(titleLabel.bounds, to: self) }

    /// Keep a whole line within the exposed strip. Animate the existing
    /// label as spacing changes, avoiding font rasterization on each pinch frame.
    private func fitExposedHeader() {
        guard paper.bounds.height > 0 else { return }
        let sx = paper.bounds.width / WalletCardFinish.size.width
        let sy = paper.bounds.height / WalletCardFinish.size.height
        let exposed = exposedHeightRatio * WalletCardFinish.size.height
        let centerY = min(35.5, exposed / 2)
        let scale = min(1, max(0.43, (exposed - 9) / 45))
        titleLabel.center = CGPoint(x: 21 * sx, y: centerY * sy)
        titleLabel.transform = CGAffineTransform(scaleX: scale, y: scale)
        // Tucked rows fade before they get too short for one readable line.
        let headerAlpha = min(1, max(0, (exposed - 20) / 6))
        titleLabel.alpha = headerAlpha
        if !starBadge.isHidden {
            starBadge.center = CGPoint(x: (WalletCardFinish.size.width - 18) * sx, y: centerY * sy)
            starBadge.transform = CGAffineTransform(scaleX: scale, y: scale)
            starBadge.alpha = headerAlpha
        }
        for label in [statusLabel, tagLabel, monogramLabel] where !label.isHidden {
            label.alpha = min(1, max(0, (exposed - label.frame.maxY / sy) / 8))
        }
        arrow.alpha = tagLabel.alpha
    }

    public func setArrowHidden(_ hidden: Bool) {
        arrow.isHidden = hidden
    }

    public override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 1, bounds.height > 1 else { return }
        let radius = bounds.width * 0.085
        // One edge for artwork, hit testing and shadow at every scale.
        paper.bounds = bounds
        paper.center = CGPoint(x: bounds.midX, y: bounds.midY)
        paper.layer.cornerRadius = radius
        layer.shadowPath = UIBezierPath(roundedRect: bounds, cornerRadius: radius).cgPath

        let sx = paper.bounds.width / WalletCardFinish.size.width
        let sy = paper.bounds.height / WalletCardFinish.size.height
        let scale = min(sx, sy)
        let isBrand = brandStamp != nil
        let isType = !isBrand && pattern == .editorialMonogram
        let isWide = isType || (!isBrand && pattern == .arches)
        let baseTextWidth: CGFloat = isBrand ? 162 : (isWide ? 278 : 144)
        let textWidth: CGFloat = isStarred ? min(baseTextWidth, 224) : baseTextWidth
        titleLabel.font = .systemFont(ofSize: (isBrand ? 32 : 35) * scale, weight: .black)
        titleLabel.bounds = CGRect(x: 0, y: 0, width: textWidth * sx, height: 45 * sy)

        if isStarred {
            let pillW = 76 * sx
            let pillH = 27 * sy
            starBadge.bounds = CGRect(x: 0, y: 0, width: pillW, height: pillH)
            starBadge.layer.cornerRadius = pillH * 0.5
            let iconEdge = 13 * scale
            starIconView.frame = CGRect(x: 9 * sx, y: (pillH - iconEdge) * 0.5, width: iconEdge, height: iconEdge)
            starTextLabel.font = .systemFont(ofSize: max(10, 12.5 * scale), weight: .bold)
            starTextLabel.frame = CGRect(x: 24 * sx, y: 0, width: pillW - 31 * sx, height: pillH)
        }

        monogramLabel.font = .systemFont(ofSize: 115 * scale, weight: .black)
        monogramLabel.frame = CGRect(x: 6 * sx, y: 55 * sy, width: 340 * sx, height: 105 * sy)

        let statusY: CGFloat = isType ? 159 : (isWide || isBrand ? 55 : 134)
        let tagX: CGFloat = isWide ? 182 : 21
        let tagY: CGFloat = isWide ? statusY : 158
        statusLabel.font = .systemFont(ofSize: max(12, 16 * scale), weight: .bold)
        statusLabel.frame = CGRect(x: 21 * sx, y: statusY * sy, width: 148 * sx, height: 23 * sy)
        tagLabel.font = .systemFont(ofSize: max(11, 13 * scale), weight: .semibold)
        tagLabel.textAlignment = isWide ? .right : .left
        tagLabel.frame = CGRect(x: tagX * sx, y: tagY * sy, width: 126 * sx, height: 23 * sy)
        arrow.frame = CGRect(x: (tagX + 131) * sx, y: (tagY + 4) * sy, width: 15 * sx, height: 15 * sy)

        fitExposedHeader()
        if let stamp = brandStamp {
            let edge = WalletCardFinish.stampEdge
            let center = WalletCardFinish.stampCenter
            stamp.bounds = CGRect(x: 0, y: 0, width: edge, height: edge)
            stamp.center = CGPoint(x: center.x * sx, y: center.y * sy)
            stamp.transform = CGAffineTransform(scaleX: sx, y: sy)
        }
    }

    public override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        // Let the exposed corner of the card underneath receive the touch.
        layer.shadowPath?.contains(point) ?? super.point(inside: point, with: event)
    }

    // Keep the deck's perspective and spring independent of touch tracking and cancellation.
    public override var isHighlighted: Bool {
        didSet {
            let pressed = isHighlighted && !UIAccessibility.isReduceMotionEnabled
            UIView.animate(withDuration: pressed ? 0.10 : 0.18, delay: 0,
                           options: [.beginFromCurrentState, .allowUserInteraction, .curveEaseOut]) {
                self.paper.transform = pressed ? CGAffineTransform(scaleX: 0.99, y: 0.99) : .identity
            }
        }
    }

    @objc private func handleTap() {
        MarcoHaptics.selection()
        tapHandler?()
    }
}

// MARK: - Floating Bottom 3-Way Pill Switcher (订阅源 | 直播源 | 网盘)

/// UIKit owns the selection lens, including dragging, rollback and VoiceOver.
public final class MarcoFloatingDeckTabBarView: UIView {
    private let segments = UISegmentedControl(items: MarcoWalletHubTab.allCases.map(\.title))
    public private(set) var selectedTab: MarcoWalletHubTab = .subscriptions
    public var onSelectTab: ((MarcoWalletHubTab) -> Void)?

    public override init(frame: CGRect) {
        super.init(frame: frame)
        translatesAutoresizingMaskIntoConstraints = false
        accessibilityIdentifier = "marco.wallet.floating_tab_bar"

        let surface = UIVisualEffectView(effect: UIBlurEffect(style: .systemChromeMaterial))
        surface.translatesAutoresizingMaskIntoConstraints = false
        surface.accessibilityIdentifier = "marco.wallet.tab_surface"
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            surface.effect = UIGlassEffect(style: .regular)
            surface.cornerConfiguration = .capsule()
        } else {
            surface.layer.cornerRadius = 27
            surface.clipsToBounds = true
        }
        #else
        surface.layer.cornerRadius = 27
        surface.clipsToBounds = true
        #endif
        addSubview(surface)
        segments.translatesAutoresizingMaskIntoConstraints = false
        segments.accessibilityIdentifier = "marco.wallet.tab_selector"
        segments.addTarget(self, action: #selector(selectionChanged), for: .valueChanged)
        surface.contentView.addSubview(segments)
        NSLayoutConstraint.activate([
            widthAnchor.constraint(equalToConstant: 264),
            heightAnchor.constraint(equalToConstant: 54),
            surface.leadingAnchor.constraint(equalTo: leadingAnchor),
            surface.trailingAnchor.constraint(equalTo: trailingAnchor),
            surface.topAnchor.constraint(equalTo: topAnchor),
            surface.bottomAnchor.constraint(equalTo: bottomAnchor),
            segments.leadingAnchor.constraint(equalTo: surface.contentView.leadingAnchor, constant: 5),
            segments.trailingAnchor.constraint(equalTo: surface.contentView.trailingAnchor, constant: -5),
            segments.centerYAnchor.constraint(equalTo: surface.contentView.centerYAnchor),
            segments.heightAnchor.constraint(equalToConstant: 44),
        ])
        setSelectedTab(selectedTab, animated: false)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    @objc private func selectionChanged() {
        guard let tab = MarcoWalletHubTab(rawValue: segments.selectedSegmentIndex), tab != selectedTab else { return }
        MarcoHaptics.selection()
        selectedTab = tab
        onSelectTab?(tab)
    }

    public func setSelectedTab(_ tab: MarcoWalletHubTab, animated: Bool) {
        selectedTab = tab
        guard segments.selectedSegmentIndex != tab.rawValue else { return }
        if animated && !UIAccessibility.isReduceMotionEnabled {
            segments.selectedSegmentIndex = tab.rawValue
        } else {
            UIView.performWithoutAnimation { self.segments.selectedSegmentIndex = tab.rawValue }
        }
    }
}

// MARK: - Z-Sorted Hit-Testing Card Stage

private final class MarcoDeckScrollView: UIScrollView {
    override func touchesShouldCancel(in view: UIView) -> Bool {
        // A slow drag can begin on an already-highlighted card.
        view is MarcoWalletCardView || super.touchesShouldCancel(in: view)
    }
}

private final class MarcoPhysicalDeckCanvasView: UIView {
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        guard isUserInteractionEnabled, !isHidden, alpha > 0.01 else { return nil }
        // Test subviews strictly in descending visual layer zPosition so overlapping cards
        // in Tight Deck & Fanned Stack ALWAYS dispatch taps to the visually frontmost card!
        let sorted = subviews.reversed().filter { !$0.isHidden && $0.alpha > 0.05 }.sorted { lhs, rhs in
            if lhs.layer.zPosition != rhs.layer.zPosition {
                return lhs.layer.zPosition > rhs.layer.zPosition
            }
            return false
        }
        for subview in sorted {
            guard !subview.isHidden, subview.alpha > 0.05 else { continue }
            let converted = convert(point, to: subview)
            if let hit = subview.hitTest(converted, with: event) {
                return hit
            }
        }
        return self.point(inside: point, with: event) ? self : nil
    }
}

// MARK: - Right-Edge Minimalist Vertical Index / Quick-Scrub Rail

private final class MarcoDeckIndexRailView: UIControl {
    private var labels: [UILabel] = []
    private var names: [String] = []
    private var activeIndex = -1
    var onScrubToIndex: ((Int) -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        translatesAutoresizingMaskIntoConstraints = false
        isExclusiveTouch = true
        isAccessibilityElement = true
        accessibilityLabel = "卡片索引"
        accessibilityTraits = .adjustable
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    func configure(names: [String], activeIndex: Int) {
        isHidden = names.count < 3
        if names != self.names {
            self.names = names
            self.activeIndex = -1
            labels.forEach { $0.removeFromSuperview() }
            let count = min(names.count, 19)
            labels = (0..<count).map { i in
                let index = Int((Double(i * (names.count - 1)) / Double(max(1, count - 1))).rounded())
                let label = UILabel()
                let first = String(names[index].trimmingCharacters(in: .whitespaces).prefix(1))
                let latin = first.applyingTransform(.toLatin, reverse: false) ?? first
                label.text = latin.folding(options: .diacriticInsensitive, locale: .current).prefix(1).uppercased()
                label.font = .systemFont(ofSize: 8, weight: .semibold)
                label.textAlignment = .center
                addSubview(label)
                return label
            }
            setNeedsLayout()
        }
        updateActiveIndex(activeIndex)
    }

    func updateActiveIndex(_ index: Int) {
        guard !names.isEmpty else { return }
        let clamped = min(names.count - 1, max(0, index))
        guard activeIndex != clamped else { return }
        activeIndex = clamped
        accessibilityValue = names[clamped]
        let ratio = Double(clamped) / Double(max(1, names.count - 1))
        let current = Int((ratio * Double(labels.count - 1)).rounded())
        for (i, label) in labels.enumerated() {
            label.textColor = i == current ? .label : .tertiaryLabel
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let spacing = min(13, bounds.height / CGFloat(max(1, labels.count)))
        let top = (bounds.height - CGFloat(labels.count) * spacing) / 2
        for (i, label) in labels.enumerated() {
            label.frame = CGRect(x: 0, y: top + CGFloat(i) * spacing, width: bounds.width, height: spacing)
        }
    }

    override func accessibilityIncrement() { scrub(to: activeIndex + 1) }
    override func accessibilityDecrement() { scrub(to: activeIndex - 1) }

    private func scrub(to index: Int) {
        guard names.indices.contains(index), index != activeIndex else { return }
        MarcoHaptics.selection()
        updateActiveIndex(index)
        onScrubToIndex?(index)
    }

    override func beginTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
        handleTouch(touch)
        return true
    }

    override func continueTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
        handleTouch(touch)
        return true
    }

    private func handleTouch(_ touch: UITouch) {
        guard let first = labels.first, let last = labels.last, names.count > 1 else { return }
        let y = touch.location(in: self).y - first.center.y
        let fraction = max(0, min(1, y / max(1, last.center.y - first.center.y)))
        scrub(to: Int((fraction * CGFloat(names.count - 1)).rounded()))
    }
}

// MARK: - Full-Canvas Interactive Physical Card Deck (Pinch-to-Zoom + Card Popup)

/// The deck and its floating popup share a single card identity.
public final class MarcoWalletCardStackView: UIView, UIScrollViewDelegate, UIGestureRecognizerDelegate {
    // Legacy properties retained for source compatibility
    public var collapsedPeekHeight: CGFloat = 54
    public var frontCardHeight: CGFloat = 198
    public var fannedCardSpacing: CGFloat = 14

    /// Top & bottom breathing insets inside the full-canvas scroll viewport (e.g. room for floating 3-way pills).
    public var deckTopInset: CGFloat = 10 {
        didSet { if oldValue != deckTopInset { layoutDeckCards(animated: false) } }
    }
    public var deckBottomInset: CGFloat = 96 {
        didSet { if oldValue != deckBottomInset { layoutDeckCards(animated: false) } }
    }

    /// Host view covering the full screen (typically `viewController.view`) where the seamless
    /// shared-element card popup mounts. Falls back to `self` if nil.
    public weak var floatingStageHostView: UIView?

    /// Fired whenever pinch-to-zoom or preset changes the active spacing mode / progress.
    public var onSpacingModeChanged: ((MarcoDeckSpacingMode, Double) -> Void)?

    /// Fired when a card smoothly expands into the floating popup (`true`) or returns to the deck (`false`).
    public var onCardExpansionChanged: ((Bool, String?) -> Void)?

    /// Stack density is independent of the tabletop, even at the same numeric value.
    public private(set) var spacingProgress: Double = MarcoPhysicalDeckPhysics.defaultSpacingProgress

    public private(set) var currentSpacingMode: MarcoDeckSpacingMode = .fannedStack

    /// Legacy compatibility property (`true` when spaced out to flat gallery list).
    public var isFanned: Bool {
        currentSpacingMode == .spacedGallery
    }

    /// Currently expanded card ID, or `nil` when browsing the deck.
    public private(set) var liftedCardId: String?

    // Testing inspection hooks
    public var cardCountForTesting: Int { specs.count }
    public var isFloatingCardVisibleForTesting: Bool { activeDetailOverlay != nil }
    public var liftedCardIdForTesting: String? { liftedCardId }
    public var spacingProgressForTesting: Double { spacingProgress }
    public var activeSpacingModeForTesting: MarcoDeckSpacingMode { currentSpacingMode }
    public var cardViewportCenterYsForTesting: [CGFloat] {
        specs.indices.map { (cardViews[$0]?.center.y ?? 0) - scrollView.contentOffset.y }
    }
    public var cardTransformsForTesting: [CATransform3D] {
        specs.indices.map { cardViews[$0]?.layer.transform ?? CATransform3DIdentity }
    }
    public var cardZPositionsForTesting: [CGFloat] {
        specs.indices.map { cardViews[$0]?.layer.zPosition ?? 0 }
    }
    public var isLiftedSourceCardHiddenForTesting: Bool {
        activeLiftedSourceCard?.isHidden == true
    }
    public var cardIdsForTesting: [String] { specs.map(\.id) }
    public var starredCardIdsForTesting: [String] { specs.filter(\.isStarred).map(\.id) }
    public private(set) var lastPopupInitialHeroCenterForTesting: CGPoint?
    public var overlayHeroAlphaForTesting: CGFloat? { activeDetailOverlay?.heroAlphaForTesting }
    var focalCardIdForTesting: String? {
        guard let index = retainedIndex ?? lastPoses.first(where: \.isFocal)?.index else { return nil }
        return cardViews[index]?.cardId
    }

    // Core canvas views
    private let scrollView = MarcoDeckScrollView()
    private let canvasView = MarcoPhysicalDeckCanvasView()
    private let indexRail = MarcoDeckIndexRailView()

    // Ephemeral pinch HUD pill (floats cleanly at top-center while pinching)
    private let pinchHudPill = UIVisualEffectView(effect: UIBlurEffect(style: .systemChromeMaterial))
    private let pinchHudIcon = UIImageView()
    private let pinchHudLabel = UILabel()
    private var pinchHudHideWorkItem: DispatchWorkItem?

    // Pinch gesture state
    private lazy var pinchGesture = UIPinchGestureRecognizer(target: self, action: #selector(handlePinch(_:)))
    private var pinch: Pinch?

    private var displayLink: CADisplayLink?
    private var motionStart: CFTimeInterval = 0
    private var startPoses: [MarcoPhysicalDeckCardPose] = []
    private var stretch: Double = 0
    private var adjustingScroll = false
    private var retainedIndex: Int?

    // Backing cards & empty state
    private var specs: [MarcoWalletCardSpec] = []
    // Small wallets keep their cards ready for instant entry into any layout.
    // Larger source lists retain just the current viewport and a pool of reusable faces.
    private var cardViews: [Int: MarcoWalletCardView] = [:]
    private var spareCards: [MarcoWalletCardView] = []
    private var reusesOffscreenCards: Bool { specs.count > 20 }
    private var lastPoses: [MarcoPhysicalDeckCardPose] = []
    private var lastSortedVisibleIndices: [Int] = []
    private var emptyCardView: UIControl?
    private var emptyTapHandler: (() -> Void)?
    private var lastViewportSize: CGSize = .zero
    private var lastCardSize: CGSize = .zero
    private var needsCardSizing = true

    // Floating popup state
    private var activeDetailOverlay: WalletCardPopupView?
    private weak var activeLiftedSourceCard: MarcoWalletCardView?
    private var activePutBackCallback: (() -> Void)?
    private weak var activeDetailStageHost: UIView?
    private var isReturningDetail = false
    private var settleInterruptedLayout: (() -> Void)?
    private var returnCompletions: [() -> Void] = []

    public override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        if frame == .zero {
            translatesAutoresizingMaskIntoConstraints = false
        }
        backgroundColor = .clear
        clipsToBounds = false

        scrollView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.backgroundColor = .clear
        scrollView.showsVerticalScrollIndicator = false
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.alwaysBounceVertical = true
        scrollView.clipsToBounds = false
        scrollView.contentInsetAdjustmentBehavior = .never
        scrollView.delegate = self
        scrollView.delaysContentTouches = false
        scrollView.panGestureRecognizer.maximumNumberOfTouches = 1
        addSubview(scrollView)

        canvasView.backgroundColor = .clear
        canvasView.clipsToBounds = false
        scrollView.addSubview(canvasView)

        indexRail.accessibilityIdentifier = "marco.wallet.deck.index_rail"
        indexRail.onScrubToIndex = { [weak self] idx in
            self?.scrollToCard(at: idx, animated: false)
        }
        addSubview(indexRail)

        // Ephemeral Pinch Mode HUD Pill
        pinchHudPill.translatesAutoresizingMaskIntoConstraints = false
        pinchHudPill.applyContinuousCorners(16, clipsToBounds: true)
        pinchHudPill.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        pinchHudPill.alpha = 0
        pinchHudPill.isUserInteractionEnabled = false
        addSubview(pinchHudPill)

        let hudStack = UIStackView()
        hudStack.translatesAutoresizingMaskIntoConstraints = false
        hudStack.axis = .horizontal
        hudStack.alignment = .center
        hudStack.spacing = 6
        pinchHudPill.contentView.addSubview(hudStack)

        pinchHudIcon.contentMode = .scaleAspectFit
        pinchHudLabel.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        pinchHudLabel.textColor = MarcoColors.primaryText

        hudStack.addArrangedSubview(pinchHudIcon)
        hudStack.addArrangedSubview(pinchHudLabel)

        NSLayoutConstraint.activate([
            scrollView.topAnchor.constraint(equalTo: topAnchor),
            scrollView.leadingAnchor.constraint(equalTo: leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: trailingAnchor),
            scrollView.bottomAnchor.constraint(equalTo: bottomAnchor),

            indexRail.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -2),
            indexRail.centerYAnchor.constraint(equalTo: centerYAnchor, constant: -24),
            indexRail.widthAnchor.constraint(equalToConstant: 26),
            indexRail.heightAnchor.constraint(equalTo: heightAnchor, multiplier: 0.5),

            pinchHudPill.topAnchor.constraint(equalTo: safeAreaLayoutGuide.topAnchor, constant: 52),
            pinchHudPill.centerXAnchor.constraint(equalTo: centerXAnchor),
            pinchHudPill.heightAnchor.constraint(equalToConstant: 32),

            hudStack.topAnchor.constraint(equalTo: pinchHudPill.contentView.topAnchor, constant: 6),
            hudStack.leadingAnchor.constraint(equalTo: pinchHudPill.contentView.leadingAnchor, constant: 12),
            hudStack.trailingAnchor.constraint(equalTo: pinchHudPill.contentView.trailingAnchor, constant: -12),
            hudStack.bottomAnchor.constraint(equalTo: pinchHudPill.contentView.bottomAnchor, constant: -6),
        ])

        pinchGesture.delegate = self
        addGestureRecognizer(pinchGesture)
    }

    // MARK: - Public Data & Spacing API

    public func setCards(
        _ newSpecs: [MarcoWalletCardSpec],
        emptyState: (icon: String, title: String, subtitle: String, onTap: (() -> Void)?)? = nil,
        animatedTransition: Bool = false
    ) {
        // Keep active docked detail alive and live-updated if its card still exists
        if let activeId = liftedCardId {
            if let updatedSpec = newSpecs.first(where: { $0.id == activeId }) {
                activeDetailOverlay?.updateHeader(with: updatedSpec)
            } else {
                putBackLiftedCard(animated: false)
            }
        }

        let oldIndex = retainedIndex ?? lastPoses.first(where: \.isFocal)?.index ?? 0
        let previousId = specs.indices.contains(oldIndex) ? specs[oldIndex].id : nil
        let sameOrder = specs.elementsEqual(newSpecs, by: { $0.id == $1.id })
        // A status refresh must not restart a spring, cancel a pinch, or change
        // the user's reading position. Update the mounted artwork in place.
        if sameOrder && !newSpecs.isEmpty {
            specs = newSpecs
            for (i, card) in cardViews { configure(card, at: i) }
            indexRail.configure(names: newSpecs.map(\.title), activeIndex: oldIndex)
            return
        }
        // A pending layout or scroll callback must never blend the old tab's
        // indices into the new deck (which may be shorter or empty).
        stopMotion()
        lastPoses.removeAll()
        lastSortedVisibleIndices.removeAll()
        retainedIndex = nil
        var reusable: [String: MarcoWalletCardView] = [:]
        for card in cardViews.values {
            reusable.updateValue(card, forKey: card.cardId)?.removeFromSuperview()
        }
        specs = newSpecs
        needsCardSizing = true
        cardViews.removeAll()
        emptyCardView?.removeFromSuperview()
        emptyCardView = nil
        emptyTapHandler = nil

        if newSpecs.isEmpty {
            for view in reusable.values { view.removeFromSuperview() }
            indexRail.configure(names: [], activeIndex: 0)
            if let empty = emptyState {
                buildEmptyStateCard(
                    icon: empty.icon,
                    title: empty.title,
                    subtitle: empty.subtitle,
                    onTap: empty.onTap
                )
            }
            scrollView.setContentOffset(.zero, animated: false)
            layoutDeckCards(animated: false)
            return
        }

        for (i, spec) in newSpecs.enumerated() {
            guard !reusesOffscreenCards || spec.id == liftedCardId || reusable[spec.id] != nil else { continue }
            let card = reusable.removeValue(forKey: spec.id) ?? spareCards.popLast() ?? MarcoWalletCardView()
            card.alpha = 0
            configure(card, at: i)
            if card.superview == nil { canvasView.addSubview(card) }
            cardViews[i] = card
        }
        for view in reusable.values { view.removeFromSuperview() }
        retainedIndex = specs.firstIndex { $0.id == (liftedCardId ?? previousId) }
        indexRail.configure(names: newSpecs.map(\.title), activeIndex: retainedIndex ?? 0)
        layoutDeckCards(animated: animatedTransition, offset: CGFloat(retainedIndex ?? 0) * cardStride, entering: true)
    }

    private func configure(_ card: MarcoWalletCardView, at index: Int) {
        let spec = specs[index]
        card.configure(with: spec) { [weak self, id = spec.id] in
            self?.handleCardTapped(specId: id)
        }
        if spec.id == liftedCardId {
            activeLiftedSourceCard = card
            card.isHidden = activeDetailOverlay != nil
        } else if card.isHidden {
            card.isHidden = false
        }
    }

    private func cardView(at index: Int) -> MarcoWalletCardView {
        if let existing = cardViews[index] { return existing }
        let card = spareCards.popLast() ?? MarcoWalletCardView()
        card.isHidden = false
        configure(card, at: index)
        canvasView.addSubview(card)
        cardViews[index] = card
        return card
    }

    var mountedCardCountForTesting: Int { cardViews.count }

    public func resetScrollToTop(animated: Bool = false) {
        retainedIndex = nil
        scrollView.setContentOffset(.zero, animated: animated && !UIAccessibility.isReduceMotionEnabled)
        if !animated || UIAccessibility.isReduceMotionEnabled { layoutDeckCards(animated: false, offset: 0) }
    }

    public func setSpacingMode(_ mode: MarcoDeckSpacingMode, animated: Bool, showHud: Bool = false) {
        applySpacing(mode, progress: mode.presetProgress, animated: animated, showHud: showHud)
    }

    /// Set a continuous vertical spacing. Use setSpacingMode(.scattered, ...) for the tabletop.
    public func setSpacingProgress(_ progress: Double, animated: Bool, showHud: Bool = false) {
        let value = MarcoPhysicalDeckPhysics.clamp(progress, min: 0, max: 1)
        applySpacing(MarcoPhysicalDeckPhysics.linearMode(for: value), progress: value, animated: animated, showHud: showHud)
    }

    private func applySpacing(_ mode: MarcoDeckSpacingMode, progress: Double, animated: Bool, showHud: Bool) {
        let changed = currentSpacingMode != mode || spacingProgress != progress
        let index = retainedIndex ?? lastPoses.first(where: \.isFocal)?.index ?? 0
        retainedIndex = index
        currentSpacingMode = mode
        spacingProgress = progress
        layoutDeckCards(animated: animated, offset: CGFloat(index) * cardStride)
        if changed {
            onSpacingModeChanged?(currentSpacingMode, spacingProgress)
        }
        if showHud { showPinchHud(for: currentSpacingMode, autoHide: true) }
    }

    /// Legacy compatibility API: `true` expands to `.spacedGallery`, `false` returns to `.fannedStack`.
    public func setFanned(_ fanned: Bool, animated: Bool) {
        setSpacingMode(fanned ? .spacedGallery : .fannedStack, animated: animated, showHud: false)
    }

    public func scrollToCard(at index: Int, animated: Bool) {
        guard !specs.isEmpty else { return }
        let clampedIdx = max(0, min(specs.count - 1, index))
        retainedIndex = clampedIdx
        let y = CGFloat(clampedIdx) * cardStride
        if isFocusedLayout || !animated || UIAccessibility.isReduceMotionEnabled {
            layoutDeckCards(animated: animated, offset: y)
        } else {
            let limit = max(0, scrollView.contentSize.height - bounds.height)
            scrollView.setContentOffset(CGPoint(x: 0, y: min(limit, y)), animated: true)
        }
    }

    /// Programmatically dock & expand a card by ID into the seamless shared-element detail stage.
    @discardableResult
    public func liftCard(withId id: String, animated: Bool) -> Bool {
        if liftedCardId == id { return true }
        if activeDetailOverlay != nil { putBackLiftedCard(animated: false) }
        guard let idx = specs.firstIndex(where: { $0.id == id }) else {
            return false
        }
        let spec = specs[idx]
        guard spec.expandedBodyBuilder != nil else {
            spec.onTap()
            return false
        }
        // Search and linked live sources may open a card beyond the visible stack.
        let pose = lastPoses.first { $0.index == idx }
        if isFocusedLayout || (pose?.alpha ?? 0) < 0.99 ||
            (pose?.viewportCenterY ?? 0) > Double(bounds.height - deckBottomInset) {
            scrollToCard(at: idx, animated: false)
        }
        presentPopup(for: spec, sourceCard: cardView(at: idx), animated: animated)
        return liftedCardId == id
    }

    /// Smoothly returns the lifted hero card directly into its stacked Z-slot in the deck.
    /// Synchronizes `sourceCard` (at its real Z-depth behind foreground neighbors) with `overlay.hero`
    /// while `overlay.hero` dissolves mid-flight, eliminating any full-card flash or post-settle stack pop.
    public func putBackLiftedCard(animated: Bool, completion: (() -> Void)? = nil) {
        guard let overlay = activeDetailOverlay else {
            completion?()
            return
        }
        if let completion { returnCompletions.append(completion) }
        if isReturningDetail && animated { return }
        isReturningDetail = true
        settleInterruptedLayout?()
        settleInterruptedLayout = nil
        let callback = activePutBackCallback
        let finish = { [weak self] in
            guard let self, self.activeDetailOverlay === overlay else { return }
            self.activeLiftedSourceCard?.isHidden = false
            if let sourceCard = self.activeLiftedSourceCard {
                sourceCard.layer.transform = sourceCard.restingTransform3D
                sourceCard.layer.shadowOpacity = sourceCard.restingShadowOpacity
            }
            overlay.removeFromSuperview()
            if self.window != nil {
                UIAccessibility.post(notification: .layoutChanged, argument: self.activeLiftedSourceCard)
            }
            self.activeDetailOverlay = nil
            self.activeLiftedSourceCard = nil
            self.activePutBackCallback = nil
            self.activeDetailStageHost = nil
            self.liftedCardId = nil
            self.isReturningDetail = false
            self.scrollView.isScrollEnabled = true
            self.applyComputedPosesToCards()
            self.onCardExpansionChanged?(false, nil)
            let completions = self.returnCompletions
            self.returnCompletions.removeAll()
            callback?()
            completions.forEach { $0() }
        }

        guard animated, !UIAccessibility.isReduceMotionEnabled,
              let card = activeLiftedSourceCard, card.window != nil,
              card.superview === canvasView, activeDetailStageHost != nil else {
            finish()
            return
        }

        let restingCenterInCanvas = card.center
        let restingCenterInOverlay = canvasView.convert(restingCenterInCanvas, to: overlay)
        let restingSize = card.bounds.size
        let restingTransform = card.restingTransform3D
        let restingExposure = card.exposedHeightRatio
        let restingShadow = card.restingShadowOpacity
        let heroPose = overlay.currentHeroPoseInOverlay()
        let startCenterInCanvas = overlay.convert(heroPose.center, to: canvasView)

        overlay.prepareForDismissAnimation()

        // Place `card` (at its real Z-order inside `canvasView`, already occluded by foreground cards `> idx`)
        // at the exact live screen pose of `overlay.hero` so both travel in lockstep into the pocket.
        UIView.performWithoutAnimation {
            let dx = startCenterInCanvas.x - restingCenterInCanvas.x
            let dy = startCenterInCanvas.y - restingCenterInCanvas.y
            let sx = heroPose.size.width / max(1, restingSize.width)
            let sy = heroPose.size.height / max(1, restingSize.height)
            card.isHidden = false
            card.exposedHeightRatio = heroPose.exposure
            card.layer.shadowOpacity = 0
            card.layer.transform = CATransform3DScale(CATransform3DMakeTranslation(dx, dy, 0), sx, sy, 1)
            CATransaction.flush()
        }

        UIView.animate(
            withDuration: 0.15, delay: 0, options: [.curveEaseOut, .beginFromCurrentState]
        ) {
            overlay.animateDetailChromeOut()
        }
        UIView.animate(
            withDuration: 0.26, delay: 0, options: [.curveEaseInOut, .beginFromCurrentState]
        ) {
            overlay.animateBackdropOut()
        }
        // Dissolve the unoccluded top `overlay.hero` copy during the first half of flight (`0.15s`),
        // so the card enters and settles into its resting slot genuinely tucked behind foreground neighbors!
        overlay.clearFlightShadow()
        UIView.animate(
            withDuration: 0.15, delay: 0.01, options: [.curveEaseIn, .beginFromCurrentState]
        ) {
            overlay.fadeHeroForDeckSettle()
        }
        UIView.animate(
            withDuration: 0.34, delay: 0, usingSpringWithDamping: 0.92, initialSpringVelocity: 0.22,
            options: [.beginFromCurrentState, .allowUserInteraction]
        ) {
            card.exposedHeightRatio = restingExposure
            card.layer.transform = restingTransform
            card.layer.shadowOpacity = restingShadow
            overlay.morphHeroCard(
                toCenter: restingCenterInOverlay,
                size: restingSize,
                transform3D: restingTransform,
                exposure: restingExposure
            )
        } completion: { _ in
            finish()
        }
    }

    public func tapBlankSpaceToPutBackForTesting(animated: Bool = false) {
        guard let overlay = activeDetailOverlay, overlay.isBlankSpace(overlay.hitTest(
            CGPoint(x: 2, y: overlay.bounds.midY), with: nil
        )) else { return }
        putBackLiftedCard(animated: animated)
    }

    public func refreshFloatingCardLayout(animated: Bool = true) {
        activeDetailOverlay?.refreshDetailContentLayout(animated: animated)
    }

    // MARK: - Interactive Continuous Pinch Spacing

    private struct Pinch {
        let startMode: MarcoDeckSpacingMode
        let startLinearProgress: Double
        let startPoses: [MarcoPhysicalDeckCardPose]
        let anchorY: Double
        let startOffset: CGFloat
        var liveLinearProgress: Double
        var liveOffset: CGFloat
        var candidateMode: MarcoDeckSpacingMode
        var committed = false
    }

    @objc private func handlePinch(_ recognizer: UIPinchGestureRecognizer) {
        switch recognizer.state {
        case .began:
            beginPinch(at: recognizer.location(in: self).y)
            updatePinch(scale: Double(recognizer.scale))
        case .changed:
            updatePinch(scale: Double(recognizer.scale))
        case .ended, .cancelled, .failed:
            finishPinch(cancelled: recognizer.state != .ended)
        default:
            break
        }
    }

    public func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        gestureRecognizer === pinchGesture && otherGestureRecognizer === scrollView.panGestureRecognizer
    }

    private func beginPinch(at y: CGFloat) {
        guard activeDetailOverlay == nil, specs.count > 1, !lastPoses.isEmpty else { return }
        stopMotion()
        adjustingScroll = true
        scrollView.panGestureRecognizer.isEnabled = false
        scrollView.setContentOffset(scrollView.contentOffset, animated: false)
        scrollView.panGestureRecognizer.isEnabled = true
        adjustingScroll = false

        let mode = currentSpacingMode
        let linearStart = mode.isLinearStack ? spacingProgress : MarcoDeckSpacingMode.fannedStack.presetProgress
        pinch = Pinch(
            startMode: mode,
            startLinearProgress: linearStart,
            startPoses: lastPoses,
            anchorY: Double(y),
            startOffset: scrollView.contentOffset.y,
            liveLinearProgress: linearStart,
            liveOffset: scrollView.contentOffset.y,
            candidateMode: mode
        )
        showPinchHud(for: mode, autoHide: false)
    }

    private func updatePinch(scale: Double) {
        guard var gesture = pinch else { return }
        let cardHeight = Double(resolvedCardSize().height)

        if gesture.startMode.isLinearStack {
            // Direct 1:1 continuous scrubbing across the full [紧凑 <-> 层叠 <-> 舒展] continuum
            let liveProgress = MarcoPhysicalDeckPhysics.continuousLinearPinchProgress(
                from: gesture.startLinearProgress,
                scale: scale
            )
            let liveOffset = CGFloat(MarcoPhysicalDeckPhysics.adjustedScrollOffsetForLinearPinch(
                oldLinearProgress: gesture.startLinearProgress,
                newLinearProgress: liveProgress,
                oldOffset: Double(gesture.startOffset),
                cardCount: specs.count,
                cardHeight: cardHeight,
                viewportHeight: Double(bounds.height),
                topInset: Double(deckTopInset),
                bottomInset: Double(deckBottomInset),
                anchorViewportY: gesture.anchorY
            ))
            let resolved = MarcoPhysicalDeckPhysics.linearMode(for: liveProgress)
            gesture.liveLinearProgress = liveProgress
            gesture.liveOffset = liveOffset
            if resolved != gesture.candidateMode {
                gesture.candidateMode = resolved
                MarcoHaptics.selection()
                showPinchHud(for: resolved, autoHide: false)
            }
            updateSpacingReadout(mode: resolved, progress: liveProgress)
            pinch = gesture
            let poses = MarcoPhysicalDeckPhysics.layoutLinearStackCards(
                cardCount: specs.count,
                linearProgress: liveProgress,
                scrollOffset: Double(liveOffset),
                cardHeight: cardHeight,
                viewportHeight: Double(bounds.height),
                topInset: Double(deckTopInset),
                bottomInset: Double(deckBottomInset),
                stretch: 0,
                visibleOnly: true
            )
            display(poses)
        } else {
            // Pinching from `.scattered` gathers smoothly into `.spacedGallery` or `.tightDeck`
            let target = MarcoPhysicalDeckPhysics.pinchTarget(from: .scattered, expanding: scale >= 1)
            let fraction = MarcoPhysicalDeckPhysics.pinchFraction(scale: scale)
            let targetOffset = CGFloat(MarcoPhysicalDeckPhysics.adjustedScrollOffsetForPinch(
                oldProgress: spacingProgress,
                newProgress: target.presetProgress,
                oldOffset: Double(gesture.startOffset),
                cardCount: specs.count,
                cardHeight: cardHeight,
                viewportHeight: Double(bounds.height),
                topInset: Double(deckTopInset),
                bottomInset: Double(deckBottomInset),
                anchorViewportY: gesture.anchorY
            ))
            let resolved = MarcoPhysicalDeckPhysics.resolvedPinchTargetMode(
                from: .scattered, liveLinearProgress: target.presetProgress,
                scale: scale, committed: gesture.committed
            )
            gesture.liveLinearProgress = target.presetProgress
            gesture.liveOffset = targetOffset
            if resolved != gesture.candidateMode {
                gesture.candidateMode = resolved
                gesture.committed = resolved != .scattered
                MarcoHaptics.selection()
                showPinchHud(for: resolved, autoHide: false)
            }
            pinch = gesture
            guard !UIAccessibility.isReduceMotionEnabled else { return }
            let endPoses = computedPoses(progress: target.presetProgress, offset: targetOffset)
            let poses = blendPoses(from: gesture.startPoses, to: endPoses) { from, to in
                MarcoPhysicalDeckPhysics.interpolate(from: from, to: to, fraction: fraction, cardHeight: cardHeight)
            }
            display(poses)
        }
    }

    private func finishPinch(cancelled: Bool) {
        guard let gesture = pinch else { return }
        pinch = nil
        let target = cancelled ? gesture.startMode : gesture.candidateMode
        let keepPreview = !cancelled && target.isLinearStack
        if keepPreview {
            currentSpacingMode = target
            spacingProgress = gesture.liveLinearProgress
            retainedIndex = nil
            onSpacingModeChanged?(target, spacingProgress)
        }
        // The linear preview already has its final geometry. Commit its exact
        // scroll offset without a second spring or a jump to the nearest preset.
        layoutDeckCards(
            animated: cancelled || !gesture.startMode.isLinearStack,
            offset: keepPreview ? gesture.liveOffset : gesture.startOffset
        )
        showPinchHud(for: target, autoHide: true)
    }

    private func updateSpacingReadout(mode: MarcoDeckSpacingMode, progress: Double) {
        let percent = Int((100 * MarcoPhysicalDeckPhysics.visualPitch(for: progress, cardHeight: 200) / 200).rounded())
        let text = "\(mode.displayTitle)  \(percent)%"
        if pinchHudLabel.text != text { pinchHudLabel.text = text }
    }

    func pinchForTesting(scale: Double, at y: CGFloat, cancelled: Bool = false) {
        beginPinch(at: y)
        updatePinch(scale: scale)
        finishPinch(cancelled: cancelled)
    }

    private func showPinchHud(for mode: MarcoDeckSpacingMode, autoHide: Bool) {
        pinchHudHideWorkItem?.cancel()
        pinchHudIcon.image = MarcoSymbols.image(
            mode.symbolName,
            pointSize: 13,
            weight: .semibold,
            hierarchicalColor: MarcoColors.primaryText
        )
        if mode.isLinearStack {
            updateSpacingReadout(mode: mode, progress: spacingProgress)
        } else {
            pinchHudLabel.text = mode.displayTitle
        }
        if pinchHudPill.alpha < 0.99 {
            UIView.animate(withDuration: 0.18, delay: 0, options: [.curveEaseOut, .beginFromCurrentState]) {
                self.pinchHudPill.alpha = 1.0
            }
        }
        if autoHide {
            let item = DispatchWorkItem { [weak self] in
                UIView.animate(withDuration: 0.28, delay: 0, options: [.curveEaseInOut, .beginFromCurrentState]) {
                    self?.pinchHudPill.alpha = 0.0
                }
            }
            pinchHudHideWorkItem = item
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.85, execute: item)
        }
    }

    // MARK: - Layout & real-time scroll physics

    public override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != lastViewportSize {
            let index = retainedIndex ?? lastPoses.first(where: \.isFocal)?.index ?? 0
            lastViewportSize = bounds.size
            layoutDeckCards(animated: false, offset: CGFloat(index) * cardStride)
        }
        if let overlay = activeDetailOverlay, let host = activeDetailStageHost {
            overlay.frame = host.bounds
        }
    }

    public override func didMoveToWindow() {
        super.didMoveToWindow()
        if window == nil {
            stopMotion()
            putBackLiftedCard(animated: false)
            applyComputedPosesToCards()
        }
    }

    private var showsIndexRail: Bool {
        currentSpacingMode != .scattered
    }

    /// Only `.scattered` centers one upright card at a time; all stack modes
    /// (`.tightDeck`, `.fannedStack`, `.spacedGallery`) use silky continuous UIScrollView momentum.
    private var isFocusedLayout: Bool {
        currentSpacingMode == .scattered
    }

    private var cardStride: CGFloat {
        let height = Double(resolvedCardSize().height)
        if isFocusedLayout {
            return CGFloat(MarcoPhysicalDeckPhysics.scrollStride(for: spacingProgress, cardHeight: height))
        }
        return CGFloat(MarcoPhysicalDeckPhysics.linearScrollStride(for: spacingProgress, cardHeight: height))
    }

    public func scrollViewWillBeginDragging(_ scrollView: UIScrollView) {
        guard pinch == nil else { return }
        retainedIndex = nil
        if !isFocusedLayout && !UIAccessibility.isReduceMotionEnabled {
            startDisplayLink()
        }
    }

    public func scrollViewDidScroll(_ scrollView: UIScrollView) {
        guard !adjustingScroll, activeDetailOverlay == nil, displayLink == nil, pinch == nil else { return }
        applyComputedPosesToCards()
    }

    public func scrollViewWillEndDragging(
        _ scrollView: UIScrollView, withVelocity velocity: CGPoint,
        targetContentOffset: UnsafeMutablePointer<CGPoint>
    ) {
        guard isFocusedLayout, !specs.isEmpty else { return }
        let stride = cardStride
        let projected = (targetContentOffset.pointee.y / stride).rounded()
        targetContentOffset.pointee.y = max(0, min(CGFloat(specs.count - 1), projected)) * stride
    }

    private func resolvedCardSize() -> CGSize {
        let width = bounds.width > 1 ? bounds.width : UIScreen.main.bounds.width
        let available = bounds.height - deckTopInset - deckBottomInset
        let aspect = CGFloat(MarcoPhysicalDeckPhysics.aspectRatio)
        let maxWidth: CGFloat = available > 1 ? max(238, available * aspect) : 500
        let cardWidth = min(500, maxWidth, width * 0.84)
        return CGSize(width: cardWidth, height: cardWidth / aspect)
    }

    /// Take a snapshot in viewport space *before* mutating contentSize or offset.
    /// Both changes can synchronously call scrollViewDidScroll.
    private func layoutDeckCards(animated: Bool, offset: CGFloat? = nil, entering: Bool = false) {
        guard bounds.width > 1, bounds.height > 1 else { return }
        let cardSize = resolvedCardSize()
        if cardSize != lastCardSize || needsCardSizing {
            lastCardSize = cardSize
            needsCardSizing = false
            for card in cardViews.values {
                card.bounds = CGRect(origin: .zero, size: cardSize)
                card.layoutIfNeeded()
            }
        }
        let heightForMode = isFocusedLayout
            ? MarcoPhysicalDeckPhysics.contentHeight
            : MarcoPhysicalDeckPhysics.linearContentHeight
        let height = CGFloat(heightForMode(
            specs.count, spacingProgress, Double(cardSize.height), Double(bounds.height),
            Double(deckTopInset), Double(deckBottomInset)
        ))
        let y = min(max(0, offset ?? scrollView.contentOffset.y), max(0, height - bounds.height))
        let snapshotBeforeStop = lastPoses
        adjustingScroll = true
        scrollView.decelerationRate = isFocusedLayout ? .fast : .normal
        scrollView.contentSize = CGSize(width: bounds.width, height: height)
        canvasView.frame = CGRect(origin: .zero, size: scrollView.contentSize)
        scrollView.setContentOffset(CGPoint(x: 0, y: y), animated: false)
        adjustingScroll = false

        stopMotion()
        if let empty = emptyCardView {
            let width = min(bounds.width - 40, 440)
            empty.frame = CGRect(x: (bounds.width - width) / 2, y: deckTopInset, width: width, height: 196)
            return
        }
        let canAnimate = animated && window != nil && !UIAccessibility.isReduceMotionEnabled
        let hidesRail = !showsIndexRail
        indexRail.isUserInteractionEnabled = !hidesRail
        UIView.animate(withDuration: canAnimate ? 0.18 : 0, delay: 0, options: .beginFromCurrentState) {
            self.indexRail.alpha = hidesRail ? 0 : 1
        }
        if canAnimate && !specs.isEmpty && activeDetailOverlay == nil {
            if entering {
                startPoses = computedPoses().map { pose in
                    var initial = pose
                    initial.viewportCenterY += Double(cardSize.height) * 0.18
                    initial.scale *= 0.94
                    initial.alpha = 0
                    return initial
                }
            } else {
                startPoses = snapshotBeforeStop
            }
            if !startPoses.isEmpty {
                motionStart = CACurrentMediaTime()
                startDisplayLink()
            }
        }
        applyComputedPosesToCards()
    }

    private func computedPoses(progress: Double? = nil, offset: CGFloat? = nil) -> [MarcoPhysicalDeckCardPose] {
        // An explicit progress is the destination of a pinch out of the tabletop.
        let layout = isFocusedLayout && progress == nil
            ? MarcoPhysicalDeckPhysics.layoutCards
            : MarcoPhysicalDeckPhysics.layoutLinearStackCards
        return layout(
            specs.count, progress ?? spacingProgress, Double(offset ?? scrollView.contentOffset.y),
            Double(resolvedCardSize().height), Double(bounds.height), Double(deckTopInset),
            Double(deckBottomInset), stretch, true
        )
    }

    private func startDisplayLink() {
        guard displayLink == nil else { return }
        let link = CADisplayLink(target: self, selector: #selector(stepMotion(_:)))
        if #available(iOS 15.0, *) {
            link.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
        }
        displayLink = link
        link.add(to: .main, forMode: .common)
    }

    private func stopMotion() {
        if pinch != nil {
            pinch = nil
            pinchHudPill.alpha = 0
        }
        displayLink?.invalidate()
        displayLink = nil
        startPoses.removeAll()
        stretch = 0
    }

    @objc private func stepMotion(_ link: CADisplayLink) {
        let draggingList = scrollView.isDragging && !isFocusedLayout
        let velocity = draggingList ? abs(scrollView.panGestureRecognizer.velocity(in: self).y) : 0
        let target = min(1, Double(velocity) / 1400)
        let dt = max(0, link.targetTimestamp - link.timestamp)
        stretch += (target - stretch) * (1 - exp(-dt * (draggingList ? 16 : 11)))
        if link.timestamp - motionStart >= 0.64 { startPoses.removeAll() }
        if UIAccessibility.isReduceMotionEnabled || (!draggingList && stretch < 0.001 && startPoses.isEmpty) {
            stopMotion()
        }
        applyComputedPosesToCards()
    }

    /// Merge the two ordered visible windows by absolute index.
    private func blendPoses(
        from start: [MarcoPhysicalDeckCardPose], to end: [MarcoPhysicalDeckCardPose],
        blend: (MarcoPhysicalDeckCardPose, MarcoPhysicalDeckCardPose) -> MarcoPhysicalDeckCardPose
    ) -> [MarcoPhysicalDeckCardPose] {
        var a = 0, b = 0
        var output: [MarcoPhysicalDeckCardPose] = []
        output.reserveCapacity(max(start.count, end.count))
        func faded(_ pose: MarcoPhysicalDeckCardPose) -> MarcoPhysicalDeckCardPose {
            var copy = pose
            copy.alpha = 0
            copy.scale *= 0.92
            copy.isFocal = false
            return copy
        }
        while a < start.count || b < end.count {
            if b == end.count || (a < start.count && start[a].index < end[b].index) {
                output.append(blend(start[a], faded(start[a])))
                a += 1
            } else if a == start.count || end[b].index < start[a].index {
                output.append(blend(faded(end[b]), end[b]))
                b += 1
            } else {
                output.append(blend(start[a], end[b]))
                a += 1
                b += 1
            }
        }
        return output
    }

    private func applyComputedPosesToCards() {
        guard !specs.isEmpty, bounds.width > 1, bounds.height > 1, pinch == nil else { return }
        let target = computedPoses()
        guard !startPoses.isEmpty else {
            display(target)
            return
        }
        let h = Double(resolvedCardSize().height)
        let focal = target.first(where: \.isFocal)?.index ?? 0
        let elapsed = CACurrentMediaTime() - motionStart
        let scattering = currentSpacingMode == .scattered
        let poses = blendPoses(from: startPoses, to: target) { start, end in
            MarcoPhysicalDeckPhysics.transition(
                from: start, to: end, elapsed: elapsed,
                delay: min(0.075, Double(abs(end.index - focal)) * 0.010),
                scattering: scattering, cardHeight: h
            )
        }
        display(poses)
    }

    private func display(_ poses: [MarcoPhysicalDeckCardPose]) {
        let cardSize = resolvedCardSize()
        let scrollY = scrollView.contentOffset.y
        let isDark = traitCollection.userInterfaceStyle == .dark
        let visible = Set(poses.map(\.index))
        for (index, card) in cardViews where !visible.contains(index) {
            if card.alpha != 0 { card.alpha = 0 }
            guard reusesOffscreenCards, card !== activeLiftedSourceCard else { continue }
            card.isHidden = false
            card.removeFromSuperview()
            cardViews.removeValue(forKey: index)
            if spareCards.count < 20 { spareCards.append(card) }
            lastSortedVisibleIndices = []
        }

        for pose in poses {
            let card = cardView(at: pose.index)
            if card.bounds.size != cardSize {
                card.bounds = CGRect(origin: .zero, size: cardSize)
                card.layoutIfNeeded()
            }
            card.exposedHeightRatio = CGFloat(pose.exposedHeightRatio)
            card.center = CGPoint(
                x: bounds.midX + CGFloat(pose.offsetX),
                y: scrollY + CGFloat(pose.viewportCenterY)
            )
            var transform = CATransform3DIdentity
            if abs(pose.rotationXRadians) > 0.0005 || abs(pose.rotationYRadians) > 0.0005 {
                transform.m34 = -1 / (cardSize.width * 2.4)
            }
            if abs(pose.rotationZRadians) > 0.0001 {
                transform = CATransform3DRotate(transform, CGFloat(pose.rotationZRadians), 0, 0, 1)
            }
            if abs(pose.rotationYRadians) > 0.0001 {
                transform = CATransform3DRotate(transform, CGFloat(pose.rotationYRadians), 0, 1, 0)
            }
            if abs(pose.rotationXRadians) > 0.0001 {
                transform = CATransform3DRotate(transform, CGFloat(pose.rotationXRadians), 1, 0, 0)
            }
            transform = CATransform3DScale(transform, CGFloat(pose.scale), CGFloat(pose.scale), 1)
            card.restingTransform3D = transform
            card.layer.transform = transform
            card.layer.zPosition = CGFloat(pose.zPosition)
            let resolvedShadow = Float(pose.shadowOpacity) * (isDark ? 0.85 : 0.65)
            card.restingShadowOpacity = resolvedShadow
            card.layer.shadowOpacity = resolvedShadow
            card.alpha = CGFloat(pose.alpha)
        }

        // Keep UIKit subview hierarchy strictly aligned with ascending zPosition so both
        // painter's order and touch hit-testing match Core Animation depth without Z-conflicts.
        let sortedIndices = poses.sorted {
            if $0.zPosition == $1.zPosition { return $0.index < $1.index }
            return $0.zPosition < $1.zPosition
        }.map(\.index)
        if sortedIndices != lastSortedVisibleIndices {
            for idx in sortedIndices {
                if let card = cardViews[idx] {
                    canvasView.bringSubviewToFront(card)
                }
            }
            lastSortedVisibleIndices = sortedIndices
        }

        lastPoses = poses
        indexRail.updateActiveIndex(retainedIndex ?? poses.first(where: \.isFocal)?.index ?? 0)
    }

    // MARK: - Card popup presentation

    private func handleCardTapped(specId: String) {
        guard pinch == nil, activeDetailOverlay == nil,
              let idx = cardViews.first(where: { $0.value.cardId == specId })?.key,
              let card = cardViews[idx]
        else {
            return
        }
        let spec = specs[idx]
        guard spec.expandedBodyBuilder != nil else {
            spec.onTap()
            return
        }
        presentPopup(for: spec, sourceCard: card, animated: true)
    }

    private func resolvedStageHost() -> UIView {
        if let custom = floatingStageHostView, custom.bounds.width > 1, custom.bounds.height > 1 {
            return custom
        }
        var ancestor: UIView? = superview
        var deepestValid: UIView = self
        while let current = ancestor {
            if current.bounds.width > 1, current.bounds.height > 1 {
                deepestValid = current
            }
            if current is UIWindow { break }
            ancestor = current.superview
        }
        return deepestValid
    }

    private func presentPopup(
        for spec: MarcoWalletCardSpec, sourceCard: MarcoWalletCardView, animated: Bool
    ) {
        guard activeDetailOverlay == nil, let bodyBuilder = spec.expandedBodyBuilder else { return }
        let host = resolvedStageHost()
        host.layoutIfNeeded()
        // Freeze the visible pose first, including a tap in the middle of a spring.
        let center = canvasView.convert(sourceCard.center, to: host)
        let transform = sourceCard.restingTransform3D
        let size = sourceCard.bounds.size
        let exposure = sourceCard.exposedHeightRatio
        let settleDeck = displayLink != nil || scrollView.isDecelerating
        stopMotion()
        adjustingScroll = true
        scrollView.isScrollEnabled = false
        adjustingScroll = false

        // Build detail body synchronously inside performWithoutAnimation BEFORE setting liftedCardId
        // so callbacks like `refreshCard -> refreshFloatingCardLayout(animated: true)` never animate
        // `overlay` subviews out of CGRect.zero `(0, 0)` (top-left corner)!
        var builtBody: UIView!
        UIView.performWithoutAnimation {
            builtBody = bodyBuilder()
        }

        let overlay = WalletCardPopupView(spec: spec) { [weak self] in
            self?.putBackLiftedCard(animated: true)
        }
        UIView.performWithoutAnimation {
            overlay.frame = host.bounds
            overlay.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            host.addSubview(overlay)
            overlay.installBody(builtBody)
        }

        activeDetailOverlay = overlay
        activeLiftedSourceCard = sourceCard
        activePutBackCallback = spec.onPutBack
        activeDetailStageHost = host
        liftedCardId = spec.id
        // Hide the backing deck card while the shared-element hero card is lifted so two copies never overlap!
        sourceCard.isHidden = true
        onCardExpansionChanged?(true, spec.id)
        spec.onTap()

        settleInterruptedLayout = { [weak self] in
            guard let self, settleDeck else { return }
            var offset = self.scrollView.contentOffset.y
            if self.isFocusedLayout {
                offset = (offset / self.cardStride).rounded() * self.cardStride
            }
            self.layoutDeckCards(animated: false, offset: offset)
        }

        guard animated, !UIAccessibility.isReduceMotionEnabled, host.window != nil else {
            settleInterruptedLayout?()
            settleInterruptedLayout = nil
            lastPopupInitialHeroCenterForTesting = center
            overlay.snapToPresentedState()
            return
        }

        settleInterruptedLayout?()
        settleInterruptedLayout = nil
        overlay.prepareForPresentAnimation(startCenter: center, startSize: size,
                                           startTransform3D: transform, exposure: exposure)
        lastPopupInitialHeroCenterForTesting = overlay.currentHeroCenterForTesting
        UIView.animate(withDuration: 0.22, delay: 0, options: [.curveEaseOut, .allowUserInteraction]) {
            overlay.animateBackdropIn()
        }
        UIView.animate(
            withDuration: 0.40, delay: 0, usingSpringWithDamping: 0.88, initialSpringVelocity: 0.32,
            options: [.allowUserInteraction, .beginFromCurrentState]
        ) {
            overlay.animateHeroToPopup()
        } completion: { [weak self, weak overlay] _ in
            guard let self, let overlay, self.activeDetailOverlay === overlay, !self.isReturningDetail else { return }
            overlay.finishEntrance()
        }
        UIView.animate(
            withDuration: 0.34, delay: 0.03, usingSpringWithDamping: 0.90, initialSpringVelocity: 0.22,
            options: [.allowUserInteraction, .beginFromCurrentState]
        ) {
            overlay.animateDetailChromeIn()
        }
    }

    // MARK: - Empty State Studio Pass Card

    private func buildEmptyStateCard(
        icon: String,
        title: String,
        subtitle: String,
        onTap: (() -> Void)?
    ) {
        emptyTapHandler = onTap
        let card = UIControl()
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(22)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        if onTap != nil {
            card.addTarget(self, action: #selector(handleEmptyCardTap), for: .touchUpInside)
        }

        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 10
        stack.isUserInteractionEnabled = false
        card.addSubview(stack)

        let iconWrap = UIView()
        iconWrap.translatesAutoresizingMaskIntoConstraints = false
        iconWrap.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
        iconWrap.applyContinuousCorners(16)
        iconWrap.widthAnchor.constraint(equalToConstant: 48).isActive = true
        iconWrap.heightAnchor.constraint(equalToConstant: 48).isActive = true

        let iconView = UIImageView(image: MarcoSymbols.image(
            icon,
            pointSize: 22,
            weight: .semibold,
            hierarchicalColor: MarcoColors.accentTint
        ))
        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        iconWrap.addSubview(iconView)
        NSLayoutConstraint.activate([
            iconView.centerXAnchor.constraint(equalTo: iconWrap.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: iconWrap.centerYAnchor),
        ])

        let titleLbl = UILabel()
        titleLbl.text = title
        titleLbl.font = UIFont.systemFont(ofSize: 16.5, weight: .bold)
        titleLbl.textColor = MarcoColors.primaryText
        titleLbl.textAlignment = .center

        let subLbl = UILabel()
        subLbl.text = subtitle
        subLbl.font = MarcoTypography.caption
        subLbl.textColor = MarcoColors.secondaryText
        subLbl.textAlignment = .center
        subLbl.numberOfLines = 3

        stack.addArrangedSubview(iconWrap)
        stack.addArrangedSubview(titleLbl)
        stack.addArrangedSubview(subLbl)

        if onTap != nil {
            let cta = UILabel()
            cta.text = "  + 立即添加  "
            cta.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
            cta.textColor = MarcoColors.accentTint
            cta.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
            cta.applyContinuousCorners(12)
            cta.heightAnchor.constraint(equalToConstant: 26).isActive = true
            stack.addArrangedSubview(cta)
        }

        NSLayoutConstraint.activate([
            stack.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            stack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 22),
            stack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -22),
        ])

        canvasView.addSubview(card)
        emptyCardView = card
    }

    @objc private func handleEmptyCardTap() {
        MarcoHaptics.selection()
        emptyTapHandler?()
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            emptyCardView?.applyHairlineBorder(color: MarcoColors.hairlineBorder)
            pinchHudPill.applyHairlineBorder(color: MarcoColors.hairlineBorder)
            applyComputedPosesToCards()
        }
    }
}

// MARK: - In-place card popup

/// The backdrop alone fills the host. The card flies in the host's coordinate
/// space, independently of the rounded panel and its scrolling form.
private final class WalletCardPopupView: UIView, UIGestureRecognizerDelegate {
    private let backdrop = UIView()
    private let panel = UIView()
    private let scrollView = MarcoDeckScrollView()
    private let closeButton = UIButton(type: .system)
    private let hero = MarcoWalletCardView()
    private let content = UIStackView()
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()
    private let dismissPan = UIPanGestureRecognizer()
    private var availableBottom: NSLayoutConstraint!
    private let onDismissRequested: () -> Void
    private var returning = false
    private var hasCompletedInitialLayout = false
    private var entranceStartTime: CFTimeInterval = 0
    private var entranceInitialPose: (center: CGPoint, size: CGSize, exposure: CGFloat)?

    init(spec: MarcoWalletCardSpec, onDismissRequested: @escaping () -> Void) {
        self.onDismissRequested = onDismissRequested
        super.init(frame: .zero)
        accessibilityIdentifier = "marco.wallet.floating_card_overlay"
        accessibilityViewIsModal = true
        backgroundColor = .clear

        backdrop.accessibilityIdentifier = "marco.wallet.popup.backdrop"
        backdrop.backgroundColor = UIColor.black.withAlphaComponent(0.44)
        panel.accessibilityIdentifier = "marco.wallet.popup.panel"
        panel.backgroundColor = .secondarySystemGroupedBackground
        panel.layer.cornerCurve = .continuous
        panel.layer.cornerRadius = 34
        panel.layer.shadowColor = UIColor.black.cgColor
        panel.layer.shadowOffset = CGSize(width: 0, height: 14)
        panel.layer.shadowRadius = 28
        panel.layer.shadowOpacity = 0.24

        scrollView.accessibilityIdentifier = "marco.wallet.popup.scroll"
        scrollView.backgroundColor = .clear
        scrollView.contentInsetAdjustmentBehavior = .never
        scrollView.showsVerticalScrollIndicator = true
        scrollView.clipsToBounds = true
        scrollView.keyboardDismissMode = .interactive
        scrollView.delaysContentTouches = false
        scrollView.isScrollEnabled = false

        for view in [backdrop, panel, hero, closeButton] {
            view.translatesAutoresizingMaskIntoConstraints = false
            addSubview(view)
        }
        scrollView.translatesAutoresizingMaskIntoConstraints = false
        panel.addSubview(scrollView)
        content.translatesAutoresizingMaskIntoConstraints = false
        content.axis = .vertical
        content.spacing = 14
        scrollView.addSubview(content)

        closeButton.accessibilityIdentifier = "marco.wallet.detail.back_button"
        closeButton.accessibilityLabel = "关闭弹窗"
        closeButton.setImage(UIImage(systemName: "xmark.circle.fill", withConfiguration:
            UIImage.SymbolConfiguration(pointSize: 26, weight: .semibold)), for: .normal)
        closeButton.tintColor = .label
        closeButton.backgroundColor = .secondarySystemGroupedBackground
        closeButton.layer.cornerRadius = 22
        closeButton.layer.shadowColor = UIColor.black.cgColor
        closeButton.layer.shadowOpacity = 0.45
        closeButton.layer.shadowRadius = 5
        closeButton.layer.shadowOffset = CGSize(width: 0, height: 1)
        closeButton.addTarget(self, action: #selector(close), for: .touchUpInside)

        titleLabel.font = .preferredFont(forTextStyle: .headline)
        titleLabel.textColor = .label
        subtitleLabel.font = .preferredFont(forTextStyle: .subheadline)
        subtitleLabel.textColor = .secondaryLabel
        for label in [titleLabel, subtitleLabel] {
            label.adjustsFontForContentSizeCategory = true
            label.numberOfLines = 0
            content.addArrangedSubview(label)
        }
        content.setCustomSpacing(4, after: titleLabel)
        updateHeader(with: spec)
        if !spec.quickActions.isEmpty {
            content.addArrangedSubview(MarcoWalletQuickActionTilesRow(actions: spec.quickActions))
        }
        constrainPopup()

        let tapBlank = UITapGestureRecognizer(target: self, action: #selector(close))
        tapBlank.delegate = self
        addGestureRecognizer(tapBlank)
        dismissPan.addTarget(self, action: #selector(dragPopup(_:)))
        dismissPan.delegate = self
        dismissPan.isEnabled = false
        addGestureRecognizer(dismissPan)
        scrollView.panGestureRecognizer.require(toFail: dismissPan)

        let nc = NotificationCenter.default
        nc.addObserver(self, selector: #selector(updateKeyboard(_:)), name: UIResponder.keyboardWillChangeFrameNotification, object: nil)
        nc.addObserver(self, selector: #selector(updateKeyboard(_:)), name: UIResponder.keyboardWillHideNotification, object: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    private func constrainPopup() {
        let safe = safeAreaLayoutGuide
        let area = UILayoutGuide()
        addLayoutGuide(area)
        availableBottom = area.bottomAnchor.constraint(equalTo: safe.bottomAnchor)
        let width = panel.widthAnchor.constraint(equalTo: area.widthAnchor, constant: -36)
        width.priority = UILayoutPriority(999)
        let heroWidth = hero.widthAnchor.constraint(equalTo: panel.widthAnchor, constant: -24)
        heroWidth.priority = UILayoutPriority(998)
        let fitForm = scrollView.heightAnchor.constraint(equalTo: scrollView.contentLayoutGuide.heightAnchor)
        fitForm.priority = UILayoutPriority(740)
        // Leave the wallet visible on all four sides, including in iPad split view.
        // Short forms size to their contents. Only the body of a long form scrolls.
        NSLayoutConstraint.activate([
            area.topAnchor.constraint(equalTo: safe.topAnchor),
            area.leadingAnchor.constraint(equalTo: safe.leadingAnchor),
            area.trailingAnchor.constraint(equalTo: safe.trailingAnchor),
            availableBottom,
            backdrop.topAnchor.constraint(equalTo: topAnchor),
            backdrop.bottomAnchor.constraint(equalTo: bottomAnchor),
            backdrop.leadingAnchor.constraint(equalTo: leadingAnchor),
            backdrop.trailingAnchor.constraint(equalTo: trailingAnchor),

            panel.centerXAnchor.constraint(equalTo: area.centerXAnchor),
            panel.centerYAnchor.constraint(equalTo: area.centerYAnchor),
            width,
            panel.widthAnchor.constraint(lessThanOrEqualToConstant: 500),
            panel.heightAnchor.constraint(lessThanOrEqualToConstant: 740),
            panel.heightAnchor.constraint(lessThanOrEqualTo: area.heightAnchor, multiplier: 0.81),

            heroWidth,
            hero.widthAnchor.constraint(lessThanOrEqualTo: area.heightAnchor, multiplier: 0.56),
            hero.heightAnchor.constraint(equalTo: hero.widthAnchor, multiplier: 1 / CGFloat(MarcoPhysicalDeckPhysics.aspectRatio)),
            hero.centerXAnchor.constraint(equalTo: panel.centerXAnchor),
            hero.topAnchor.constraint(equalTo: panel.topAnchor, constant: 12),
            closeButton.topAnchor.constraint(equalTo: panel.topAnchor, constant: 8),
            closeButton.trailingAnchor.constraint(equalTo: panel.trailingAnchor, constant: -8),
            closeButton.heightAnchor.constraint(equalToConstant: 44),
            closeButton.widthAnchor.constraint(equalToConstant: 44),

            scrollView.topAnchor.constraint(equalTo: hero.bottomAnchor, constant: 12),
            scrollView.leadingAnchor.constraint(equalTo: panel.leadingAnchor, constant: 14),
            scrollView.trailingAnchor.constraint(equalTo: panel.trailingAnchor, constant: -14),
            scrollView.bottomAnchor.constraint(equalTo: panel.bottomAnchor, constant: -18),
            fitForm,
            content.topAnchor.constraint(equalTo: scrollView.contentLayoutGuide.topAnchor),
            content.leadingAnchor.constraint(equalTo: scrollView.contentLayoutGuide.leadingAnchor),
            content.trailingAnchor.constraint(equalTo: scrollView.contentLayoutGuide.trailingAnchor),
            content.bottomAnchor.constraint(equalTo: scrollView.contentLayoutGuide.bottomAnchor),
            content.widthAnchor.constraint(equalTo: scrollView.frameLayoutGuide.widthAnchor),
        ])
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        if panel.layer.shadowPath?.boundingBox != panel.bounds {
            panel.layer.shadowPath = UIBezierPath(roundedRect: panel.bounds, cornerRadius: 34).cgPath
        }
    }

    func installBody(_ body: UIView) {
        UIView.performWithoutAnimation {
            body.translatesAutoresizingMaskIntoConstraints = false
            content.addArrangedSubview(body)
            setNeedsLayout()
            layoutIfNeeded()
        }
    }

    func updateHeader(with spec: MarcoWalletCardSpec) {
        hero.configure(with: spec) { [weak self] in self?.close() }
        hero.accessibilityIdentifier = "marco.wallet.popup.card"
        hero.accessibilityHint = "轻点收回卡片"
        hero.setArrowHidden(true)
        let title = spec.detailTitle ?? ""
        titleLabel.text = title
        titleLabel.isHidden = title.isEmpty || title == spec.title
        let detail = spec.detailSubtitle ?? ""
        let subtitle = detail.isEmpty ? spec.subtitle : detail
        subtitleLabel.text = subtitle
        subtitleLabel.isHidden = subtitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    func refreshDetailContentLayout(animated: Bool) {
        let update = {
            self.content.setNeedsLayout()
            self.layoutIfNeeded()
        }
        if hasCompletedInitialLayout && animated && !UIAccessibility.isReduceMotionEnabled {
            UIView.animate(withDuration: 0.24, delay: 0, options: [.beginFromCurrentState, .allowUserInteraction], animations: update)
        } else {
            UIView.performWithoutAnimation(update)
        }
    }

    func finishEntrance() {
        entranceInitialPose = nil
        scrollView.isScrollEnabled = true
        dismissPan.isEnabled = true
        UIAccessibility.post(notification: .screenChanged, argument: closeButton)
    }

    func snapToPresentedState() {
        UIView.performWithoutAnimation {
            layoutIfNeeded()
            restorePopup()
        }
        hasCompletedInitialLayout = true
        finishEntrance()
    }

    func prepareForPresentAnimation(startCenter: CGPoint, startSize: CGSize,
                                    startTransform3D: CATransform3D, exposure: CGFloat) {
        entranceStartTime = CACurrentMediaTime()
        entranceInitialPose = (center: startCenter, size: startSize, exposure: exposure)
        UIView.performWithoutAnimation {
            layoutIfNeeded()
            backdrop.alpha = 0
            panel.alpha = 0
            // Anchor `panel` directly behind the tapped card's actual position so the popup
            // rises straight out of the tapped card instead of flying from screen center or (0, 0).
            let dx = startCenter.x - panel.center.x
            let dy = startCenter.y - hero.center.y
            let panelScaleX = max(0.76, min(1.0, startSize.width / max(1, panel.bounds.width)))
            let panelScaleY = max(0.62, min(1.0, panelScaleX * 0.86))
            panel.transform = CGAffineTransform(translationX: dx, y: dy).scaledBy(x: panelScaleX, y: panelScaleY)
            closeButton.alpha = 0
            closeButton.transform = CGAffineTransform(translationX: dx * 0.6, y: dy * 0.6).scaledBy(x: 0.84, y: 0.84)
            morphHeroCard(toCenter: startCenter, size: startSize, transform3D: startTransform3D, exposure: exposure)
            CATransaction.flush()
        }
        hasCompletedInitialLayout = true
    }

    func currentHeroPoseInOverlay() -> (center: CGPoint, size: CGSize, exposure: CGFloat) {
        if let pres = hero.layer.presentation() {
            let t = pres.transform
            let sx = hypot(t.m11, t.m12)
            let sy = hypot(t.m21, t.m22)
            return (
                center: CGPoint(x: hero.center.x + t.m41, y: hero.center.y + t.m42),
                size: CGSize(
                    width: hero.bounds.width * (sx > 0.01 ? sx : 1.0),
                    height: hero.bounds.height * (sy > 0.01 ? sy : 1.0)
                ),
                exposure: hero.exposedHeightRatio
            )
        }
        if let initial = entranceInitialPose, CACurrentMediaTime() - entranceStartTime < 0.05 {
            return initial
        }
        let t = hero.layer.transform
        let sx = hypot(t.m11, t.m12)
        let sy = hypot(t.m21, t.m22)
        return (
            center: CGPoint(x: hero.center.x + t.m41, y: hero.center.y + t.m42),
            size: CGSize(
                width: hero.bounds.width * (sx > 0.01 ? sx : 1.0),
                height: hero.bounds.height * (sy > 0.01 ? sy : 1.0)
            ),
            exposure: hero.exposedHeightRatio
        )
    }

    var heroAlphaForTesting: CGFloat { hero.alpha }
    var currentHeroCenterForTesting: CGPoint {
        let t = hero.layer.transform
        return CGPoint(x: hero.center.x + t.m41, y: hero.center.y + t.m42)
    }

    func animateBackdropIn() { backdrop.alpha = 1 }
    func animateBackdropOut() { backdrop.alpha = 0 }
    func clearFlightShadow() { hero.layer.shadowOpacity = 0 }
    func fadeHeroForDeckSettle() { hero.alpha = 0 }

    func animateHeroToPopup() {
        hero.exposedHeightRatio = 1
        hero.layer.transform = CATransform3DIdentity
    }

    func animateDetailChromeIn() {
        panel.alpha = 1
        panel.transform = .identity
        closeButton.alpha = 1
        closeButton.transform = .identity
    }

    func prepareForDismissAnimation() {
        returning = true
        dismissPan.isEnabled = false
        scrollView.isScrollEnabled = false
        endEditing(true)
    }

    func animateDetailChromeOut() {
        panel.alpha = 0
        panel.transform = panel.transform.translatedBy(x: 0, y: 14).scaledBy(x: 0.95, y: 0.90)
        closeButton.alpha = 0
    }

    func morphHeroCard(toCenter target: CGPoint, size: CGSize, transform3D: CATransform3D, exposure: CGFloat) {
        hero.exposedHeightRatio = exposure
        // Both card centers are in overlay coordinates, even after scrolling
        // a long credential form or interrupting a downward drag.
        let translation = CATransform3DMakeTranslation(target.x - hero.center.x, target.y - hero.center.y, 0)
        let scaleX = size.width / max(1, hero.bounds.width)
        let scaleY = size.height / max(1, hero.bounds.height)
        hero.layer.transform = CATransform3DScale(CATransform3DConcat(transform3D, translation), scaleX, scaleY, 1)
    }

    @objc private func close() {
        guard !returning else { return }
        MarcoHaptics.selection()
        onDismissRequested()
    }

    override func accessibilityPerformEscape() -> Bool {
        close()
        return true
    }

    @objc private func dragPopup(_ gesture: UIPanGestureRecognizer) {
        guard !returning else { return }
        let distance = max(0, gesture.translation(in: self).y)
        switch gesture.state {
        case .changed:
            guard !UIAccessibility.isReduceMotionEnabled else { return }
            let dragScale = 1 - min(0.08, distance / 900)
            let panelOffset = CGAffineTransform(translationX: 0, y: distance * 0.86).scaledBy(x: dragScale, y: dragScale)
            panel.transform = panelOffset
            panel.alpha = 1 - min(0.45, distance / 260)
            closeButton.transform = panelOffset
            closeButton.alpha = panel.alpha
            hero.layer.transform = CATransform3DMakeAffineTransform(
                CGAffineTransform(translationX: 0, y: distance * 0.84).scaledBy(x: dragScale, y: dragScale)
            )
            backdrop.alpha = 1 - min(0.62, distance / 300)
        case .ended, .cancelled, .failed:
            if gesture.state == .ended && (distance > 68 || gesture.velocity(in: self).y > 480) {
                close()
            } else if !UIAccessibility.isReduceMotionEnabled {
                UIView.animate(withDuration: 0.32, delay: 0, usingSpringWithDamping: 0.88,
                               initialSpringVelocity: 0, options: [.allowUserInteraction, .beginFromCurrentState]) {
                    self.restorePopup()
                }
            }
        default:
            break
        }
    }

    private func restorePopup() {
        animateBackdropIn()
        animateHeroToPopup()
        animateDetailChromeIn()
    }

    override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard gestureRecognizer === dismissPan else { return true }
        let velocity = dismissPan.velocity(in: self)
        return velocity.y > abs(velocity.x) * 1.15 && scrollView.contentOffset.y <= 0.5
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        if gestureRecognizer is UITapGestureRecognizer { return isBlankSpace(touch.view) }
        if gestureRecognizer === dismissPan {
            var node = touch.view
            while let view = node, view !== self {
                if view === hero { return true }
                if view is UIControl || view is UITextView { return false }
                if view === panel { return true }
                node = view.superview
            }
            return false
        }
        return true
    }

    func isBlankSpace(_ hit: UIView?) -> Bool {
        hit === backdrop || hit === self
    }

    @objc private func updateKeyboard(_ note: Notification) {
        guard !returning, window != nil,
              let frame = note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect else { return }
        let keyboard = convert(frame, from: nil)
        let safe = safeAreaLayoutGuide.layoutFrame
        let docked = keyboard.maxY >= bounds.maxY - 1 && note.name != UIResponder.keyboardWillHideNotification
        let overlap = docked ? max(0, safe.maxY - keyboard.minY) : 0
        availableBottom.constant = -min(overlap, max(0, safe.height - 156))
        let duration = (note.userInfo?[UIResponder.keyboardAnimationDurationUserInfoKey] as? Double) ?? 0.25
        UIView.animate(withDuration: duration, delay: 0, options: [.beginFromCurrentState, .allowUserInteraction]) {
            self.layoutIfNeeded()
            if let input = self.firstResponder(in: self.content) {
                self.scrollView.scrollRectToVisible(input.convert(input.bounds, to: self.scrollView).insetBy(dx: 0, dy: -8), animated: false)
            }
        }
    }

    private func firstResponder(in view: UIView) -> UIView? {
        if view.isFirstResponder { return view }
        for child in view.subviews {
            if let match = firstResponder(in: child) { return match }
        }
        return nil
    }
}
