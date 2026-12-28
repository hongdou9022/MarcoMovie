// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Interactive Visual Card & Graphic Illustration Dashboards for Settings Pages

import MarcoIOSCore
import UIKit

// MARK: - Responsive UITableView Header Host

final class MarcoSettingsTableHeaderHostView: UIView {
    private let contentView: UIView
    private var leadingConstraint: NSLayoutConstraint!
    private var trailingConstraint: NSLayoutConstraint!

    init(content: UIView) {
        self.contentView = content
        super.init(frame: CGRect(x: 0, y: 0, width: 390, height: 180))
        translatesAutoresizingMaskIntoConstraints = true
        backgroundColor = .clear

        content.translatesAutoresizingMaskIntoConstraints = false
        addSubview(content)

        leadingConstraint = content.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 16)
        trailingConstraint = content.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -16)

        let bottom = content.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -8)
        bottom.priority = UILayoutPriority(999)

        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: topAnchor, constant: 10),
            leadingConstraint,
            trailingConstraint,
            bottom,
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func updateHorizontalInset(_ inset: CGFloat) {
        let clamped = max(16, min(24, inset))
        if abs(leadingConstraint.constant - clamped) > 0.5 {
            leadingConstraint.constant = clamped
            trailingConstraint.constant = -clamped
        }
    }
}

// MARK: - Reusable Interactive Visual Mini-Card Control

final class SettingsInteractiveCardControl: UIControl {
    private let iconBadge = UIView()
    private let iconView = UIImageView()
    private let monogramLabel = UILabel()
    private let statusPill = UILabel()
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()
    private var activeAccentColor: UIColor = MarcoColors.accentTint
    private var isCardActive: Bool = false

    var onTap: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        backgroundColor = MarcoColors.cardSurface
        applyContinuousCorners(16)
        applyHairlineBorder(color: MarcoColors.hairlineBorder)
        isAccessibilityElement = true
        accessibilityTraits = .button

        iconBadge.translatesAutoresizingMaskIntoConstraints = false
        iconBadge.isUserInteractionEnabled = false
        iconBadge.applyContinuousCorners(10)
        addSubview(iconBadge)

        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        iconBadge.addSubview(iconView)

        monogramLabel.translatesAutoresizingMaskIntoConstraints = false
        monogramLabel.font = UIFont.systemFont(ofSize: 12, weight: .heavy)
        monogramLabel.textAlignment = .center
        monogramLabel.isHidden = true
        iconBadge.addSubview(monogramLabel)

        statusPill.translatesAutoresizingMaskIntoConstraints = false
        statusPill.font = UIFont.systemFont(ofSize: 10.5, weight: .bold)
        statusPill.textAlignment = .center
        statusPill.applyContinuousCorners(8)
        statusPill.clipsToBounds = true
        statusPill.setContentHuggingPriority(.required, for: .horizontal)
        statusPill.setContentCompressionResistancePriority(.required, for: .horizontal)
        addSubview(statusPill)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .bold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 1
        titleLabel.adjustsFontSizeToFitWidth = true
        titleLabel.minimumScaleFactor = 0.82
        addSubview(titleLabel)

        subtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        subtitleLabel.font = UIFont.systemFont(ofSize: 11, weight: .medium)
        subtitleLabel.textColor = MarcoColors.secondaryText
        subtitleLabel.numberOfLines = 2
        addSubview(subtitleLabel)

        NSLayoutConstraint.activate([
            heightAnchor.constraint(greaterThanOrEqualToConstant: 88),

            iconBadge.topAnchor.constraint(equalTo: topAnchor, constant: 11),
            iconBadge.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12),
            iconBadge.widthAnchor.constraint(equalToConstant: 32),
            iconBadge.heightAnchor.constraint(equalToConstant: 32),

            iconView.centerXAnchor.constraint(equalTo: iconBadge.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: iconBadge.centerYAnchor),
            iconView.widthAnchor.constraint(equalToConstant: 17),
            iconView.heightAnchor.constraint(equalToConstant: 17),

            monogramLabel.centerXAnchor.constraint(equalTo: iconBadge.centerXAnchor),
            monogramLabel.centerYAnchor.constraint(equalTo: iconBadge.centerYAnchor),

            statusPill.centerYAnchor.constraint(equalTo: iconBadge.centerYAnchor),
            statusPill.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -11),
            statusPill.leadingAnchor.constraint(greaterThanOrEqualTo: iconBadge.trailingAnchor, constant: 6),
            statusPill.heightAnchor.constraint(equalToConstant: 18),
            statusPill.widthAnchor.constraint(greaterThanOrEqualToConstant: 38),

            titleLabel.topAnchor.constraint(equalTo: iconBadge.bottomAnchor, constant: 8),
            titleLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12),
            titleLabel.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -12),

            subtitleLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 2),
            subtitleLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 12),
            subtitleLabel.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -12),
            subtitleLabel.bottomAnchor.constraint(lessThanOrEqualTo: bottomAnchor, constant: -10),
        ])

        addTarget(self, action: #selector(handleTapped), for: .touchUpInside)
    }

    func configure(
        title: String,
        subtitle: String,
        symbol: String? = nil,
        monogram: String? = nil,
        monogramForeground: UIColor = .white,
        tint: UIColor,
        statusText: String,
        isActive: Bool
    ) {
        self.activeAccentColor = tint
        self.isCardActive = isActive
        titleLabel.text = title
        subtitleLabel.text = subtitle
        statusPill.text = "  \(statusText)  "

        if let monogram, !monogram.isEmpty {
            iconView.isHidden = true
            monogramLabel.isHidden = false
            monogramLabel.text = monogram
            monogramLabel.textColor = monogramForeground
            iconBadge.backgroundColor = tint
        } else {
            iconView.isHidden = false
            monogramLabel.isHidden = true
            iconBadge.backgroundColor = tint.withAlphaComponent(isActive ? 0.20 : 0.13)
            iconView.image = MarcoSymbols.image(
                symbol ?? "sparkles",
                pointSize: 15,
                weight: .semibold,
                hierarchicalColor: tint
            )
        }

        if isActive {
            backgroundColor = MarcoColors.cardSurface
            layer.borderWidth = 1.5
            layer.borderColor = tint.withAlphaComponent(0.75).cgColor
            statusPill.backgroundColor = tint.withAlphaComponent(0.16)
            statusPill.textColor = tint
        } else {
            backgroundColor = MarcoColors.cardSurface
            applyHairlineBorder(color: MarcoColors.hairlineBorder)
            statusPill.backgroundColor = MarcoColors.subtleFill
            statusPill.textColor = MarcoColors.secondaryText
        }

        accessibilityLabel = "\(title)，\(statusText)"
        accessibilityValue = subtitle
    }

    @objc private func handleTapped() {
        MarcoHaptics.selection()
        UIView.animate(withDuration: 0.10, animations: {
            self.transform = CGAffineTransform(scaleX: 0.96, y: 0.96)
        }) { _ in
            UIView.animate(withDuration: 0.20, delay: 0, usingSpringWithDamping: 0.74, initialSpringVelocity: 0.4) {
                self.transform = .identity
            }
        }
        onTap?()
    }

    override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            if isCardActive {
                layer.borderColor = activeAccentColor.withAlphaComponent(0.75).cgColor
            } else {
                applyHairlineBorder(color: MarcoColors.hairlineBorder)
            }
        }
    }
}

// MARK: - 1. Media Library 6-Protocol Visual Mini-Cards Dashboard

final class MediaLibraryVisualDashboardView: UIView {
    struct ProtocolSpec {
        let kind: MediaLibraryKind
        let title: String
        let subtitle: String
        let symbol: String
        let topColor: UIColor
        let bottomColor: UIColor
    }

    static let protocols: [ProtocolSpec] = [
        ProtocolSpec(
            kind: .emby,
            title: "Emby",
            subtitle: "海报墙与硬解直连",
            symbol: "tv.fill",
            topColor: UIColor(red: 0.32, green: 0.76, blue: 0.34, alpha: 1),
            bottomColor: UIColor(red: 0.18, green: 0.58, blue: 0.22, alpha: 1)
        ),
        ProtocolSpec(
            kind: .jellyfin,
            title: "Jellyfin",
            subtitle: "开源私有影音媒体库",
            symbol: "film.fill",
            topColor: UIColor(red: 0.64, green: 0.36, blue: 0.92, alpha: 1),
            bottomColor: UIColor(red: 0.24, green: 0.50, blue: 0.92, alpha: 1)
        ),
        ProtocolSpec(
            kind: .plex,
            title: "Plex",
            subtitle: "官方发现与令牌接入",
            symbol: "play.rectangle.fill",
            topColor: UIColor(red: 0.96, green: 0.68, blue: 0.12, alpha: 1),
            bottomColor: UIColor(red: 0.86, green: 0.48, blue: 0.04, alpha: 1)
        ),
        ProtocolSpec(
            kind: .webdav,
            title: "WebDAV",
            subtitle: "NAS 与云盘标准挂载",
            symbol: "externaldrive.connected.to.line.below.fill",
            topColor: UIColor(red: 0.20, green: 0.62, blue: 0.96, alpha: 1),
            bottomColor: UIColor(red: 0.10, green: 0.42, blue: 0.84, alpha: 1)
        ),
        ProtocolSpec(
            kind: .smb,
            title: "SMB",
            subtitle: "局域网共享原盘直读",
            symbol: "server.rack",
            topColor: UIColor(red: 0.26, green: 0.66, blue: 0.74, alpha: 1),
            bottomColor: UIColor(red: 0.14, green: 0.46, blue: 0.56, alpha: 1)
        ),
        ProtocolSpec(
            kind: .alist,
            title: "AList",
            subtitle: "多网盘聚合目录直连",
            symbol: "square.stack.3d.up.fill",
            topColor: UIColor(red: 0.22, green: 0.72, blue: 0.62, alpha: 1),
            bottomColor: UIColor(red: 0.10, green: 0.52, blue: 0.44, alpha: 1)
        ),
    ]

    var onSelectProtocol: ((MediaLibraryKind) -> Void)?

    private let headerLabel = UILabel()
    private let gridStack = UIStackView()
    private var cardControls: [MediaLibraryKind: SettingsInteractiveCardControl] = [:]

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 10
        addSubview(root)

        headerLabel.text = "快速连接协议（轻点卡片即刻接入）"
        headerLabel.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        headerLabel.textColor = MarcoColors.secondaryText
        root.addArrangedSubview(headerLabel)

        gridStack.axis = .vertical
        gridStack.spacing = 10
        root.addArrangedSubview(gridStack)

        for rowIdx in stride(from: 0, to: Self.protocols.count, by: 2) {
            let row = UIStackView()
            row.axis = .horizontal
            row.spacing = 10
            row.distribution = .fillEqually
            for col in 0..<2 where (rowIdx + col) < Self.protocols.count {
                let spec = Self.protocols[rowIdx + col]
                let card = SettingsInteractiveCardControl()
                card.accessibilityIdentifier = "marco.settings.media.protocol_card.\(spec.kind.rawValue)"
                card.onTap = { [weak self] in
                    self?.onSelectProtocol?(spec.kind)
                }
                cardControls[spec.kind] = card
                row.addArrangedSubview(card)
            }
            gridStack.addArrangedSubview(row)
        }

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(embyCount: Int, mediaAccounts: [MediaLibraryAccount]) {
        var counts: [MediaLibraryKind: Int] = [.emby: embyCount]
        for acc in mediaAccounts {
            counts[acc.kind, default: 0] += 1
        }
        for spec in Self.protocols {
            guard let card = cardControls[spec.kind] else { continue }
            let count = counts[spec.kind] ?? 0
            card.configure(
                title: spec.title,
                subtitle: spec.subtitle,
                symbol: spec.symbol,
                tint: spec.topColor,
                statusText: count > 0 ? "已挂载 \(count)" : "+ 连接",
                isActive: count > 0
            )
        }
    }
}

// MARK: - 2. Playback Engine, 16:9 Screen Zone Diagram & Enhancement Mini-Cards Dashboard

final class PlaybackVisualDashboardView: UIView {
    var onSelectEngine: ((IosPlaybackEngineMode) -> Void)?
    var onTapScreenZone: ((Int, UIView) -> Void)?
    var onToggleEnhancement: ((Int) -> Void)?

    private let mpvCard = SettingsInteractiveCardControl()
    private let avCard = SettingsInteractiveCardControl()
    private let screenStageCard = UIView()
    private let zoneButtons: [UIButton] = [UIButton(type: .system), UIButton(type: .system), UIButton(type: .system)]
    private let zoneActionLabels: [UILabel] = [UILabel(), UILabel(), UILabel()]
    private let zoneIcons: [UIImageView] = [UIImageView(), UIImageView(), UIImageView()]
    private let enhanceCards: [SettingsInteractiveCardControl] = (0..<4).map { _ in SettingsInteractiveCardControl() }

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 12
        addSubview(root)

        // 1. Dual Decoder Kernel Cards
        let engineRow = UIStackView(arrangedSubviews: [mpvCard, avCard])
        engineRow.axis = .horizontal
        engineRow.spacing = 10
        engineRow.distribution = .fillEqually
        mpvCard.accessibilityIdentifier = "marco.settings.playback.card.mpv"
        avCard.accessibilityIdentifier = "marco.settings.playback.card.avplayer"
        mpvCard.onTap = { [weak self] in self?.onSelectEngine?(.mpv) }
        avCard.onTap = { [weak self] in self?.onSelectEngine?(.avplayer) }
        root.addArrangedSubview(engineRow)

        // 2. 16:9 Three-Zone Double-Tap Screen Diagram Card
        screenStageCard.backgroundColor = MarcoColors.cardSurface
        screenStageCard.applyContinuousCorners(18)
        screenStageCard.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        screenStageCard.accessibilityIdentifier = "marco.settings.playback.zone_diagram_card"

        let stageTitle = UILabel()
        stageTitle.translatesAutoresizingMaskIntoConstraints = false
        stageTitle.text = "全屏双击手势分区示意图（轻点对应屏幕分区直接修改）"
        stageTitle.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        stageTitle.textColor = MarcoColors.secondaryText
        screenStageCard.addSubview(stageTitle)

        let cinemaFrame = UIView()
        cinemaFrame.translatesAutoresizingMaskIntoConstraints = false
        cinemaFrame.backgroundColor = UIColor(red: 0.08, green: 0.10, blue: 0.15, alpha: 1.0)
        cinemaFrame.applyContinuousCorners(14)
        cinemaFrame.layer.borderWidth = 1
        cinemaFrame.layer.borderColor = UIColor.white.withAlphaComponent(0.14).cgColor
        screenStageCard.addSubview(cinemaFrame)

        let zonesStack = UIStackView()
        zonesStack.translatesAutoresizingMaskIntoConstraints = false
        zonesStack.axis = .horizontal
        zonesStack.spacing = 6
        zonesStack.distribution = .fillEqually
        cinemaFrame.addSubview(zonesStack)

        let zoneHeaders = ["左区 <33%", "中区 33%–67%", "右区 >67%"]
        let zoneTints: [UIColor] = [
            UIColor(red: 0.94, green: 0.56, blue: 0.18, alpha: 1),
            UIColor(red: 0.92, green: 0.34, blue: 0.44, alpha: 1),
            UIColor(red: 0.22, green: 0.76, blue: 0.54, alpha: 1),
        ]

        for idx in 0..<3 {
            let btn = zoneButtons[idx]
            btn.backgroundColor = zoneTints[idx].withAlphaComponent(0.14)
            btn.applyContinuousCorners(10)
            btn.layer.borderWidth = 1
            btn.layer.borderColor = zoneTints[idx].withAlphaComponent(0.35).cgColor
            btn.accessibilityIdentifier = "marco.settings.playback.zone_card.\(idx)"
            btn.addAction(UIAction { [weak self, weak btn] _ in
                guard let self = self, let btn = btn else { return }
                MarcoHaptics.selection()
                self.onTapScreenZone?(idx, btn)
            }, for: .touchUpInside)

            let vStack = UIStackView()
            vStack.translatesAutoresizingMaskIntoConstraints = false
            vStack.axis = .vertical
            vStack.alignment = .center
            vStack.spacing = 4
            vStack.isUserInteractionEnabled = false

            let cap = UILabel()
            cap.text = zoneHeaders[idx]
            cap.font = UIFont.monospacedDigitSystemFont(ofSize: 10, weight: .semibold)
            cap.textColor = UIColor.white.withAlphaComponent(0.66)

            let icon = zoneIcons[idx]
            icon.contentMode = .scaleAspectFit
            icon.tintColor = zoneTints[idx]
            icon.heightAnchor.constraint(equalToConstant: 20).isActive = true
            icon.widthAnchor.constraint(equalToConstant: 20).isActive = true

            let actLabel = zoneActionLabels[idx]
            actLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .bold)
            actLabel.textColor = .white
            actLabel.textAlignment = .center
            actLabel.adjustsFontSizeToFitWidth = true
            actLabel.minimumScaleFactor = 0.78

            vStack.addArrangedSubview(cap)
            vStack.addArrangedSubview(icon)
            vStack.addArrangedSubview(actLabel)
            btn.addSubview(vStack)

            NSLayoutConstraint.activate([
                vStack.centerXAnchor.constraint(equalTo: btn.centerXAnchor),
                vStack.centerYAnchor.constraint(equalTo: btn.centerYAnchor),
                vStack.leadingAnchor.constraint(greaterThanOrEqualTo: btn.leadingAnchor, constant: 4),
                vStack.trailingAnchor.constraint(lessThanOrEqualTo: btn.trailingAnchor, constant: -4),
            ])
            zonesStack.addArrangedSubview(btn)
        }

        NSLayoutConstraint.activate([
            stageTitle.topAnchor.constraint(equalTo: screenStageCard.topAnchor, constant: 12),
            stageTitle.leadingAnchor.constraint(equalTo: screenStageCard.leadingAnchor, constant: 14),
            stageTitle.trailingAnchor.constraint(equalTo: screenStageCard.trailingAnchor, constant: -14),

            cinemaFrame.topAnchor.constraint(equalTo: stageTitle.bottomAnchor, constant: 10),
            cinemaFrame.leadingAnchor.constraint(equalTo: screenStageCard.leadingAnchor, constant: 12),
            cinemaFrame.trailingAnchor.constraint(equalTo: screenStageCard.trailingAnchor, constant: -12),
            cinemaFrame.heightAnchor.constraint(equalToConstant: 86),
            cinemaFrame.bottomAnchor.constraint(equalTo: screenStageCard.bottomAnchor, constant: -12),

            zonesStack.topAnchor.constraint(equalTo: cinemaFrame.topAnchor, constant: 8),
            zonesStack.leadingAnchor.constraint(equalTo: cinemaFrame.leadingAnchor, constant: 8),
            zonesStack.trailingAnchor.constraint(equalTo: cinemaFrame.trailingAnchor, constant: -8),
            zonesStack.bottomAnchor.constraint(equalTo: cinemaFrame.bottomAnchor, constant: -8),
        ])
        root.addArrangedSubview(screenStageCard)

        // 3. 2x2 Enhancement Quick Toggle Mini-Cards
        for i in 0..<4 {
            enhanceCards[i].accessibilityIdentifier = "marco.settings.playback.enhance_card.\(i)"
            enhanceCards[i].onTap = { [weak self] in
                self?.onToggleEnhancement?(i)
            }
        }
        let enhRow1 = UIStackView(arrangedSubviews: [enhanceCards[0], enhanceCards[1]])
        enhRow1.axis = .horizontal
        enhRow1.spacing = 10
        enhRow1.distribution = .fillEqually

        let enhRow2 = UIStackView(arrangedSubviews: [enhanceCards[2], enhanceCards[3]])
        enhRow2.axis = .horizontal
        enhRow2.spacing = 10
        enhRow2.distribution = .fillEqually

        root.addArrangedSubview(enhRow1)
        root.addArrangedSubview(enhRow2)

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(with prefs: PlaybackPreferences) {
        let isMpv = prefs.iosEngineMode == .mpv
        mpvCard.configure(
            title: "MPV 全能解码",
            subtitle: "4K 软硬解 · ASS 特效字幕 · 着色器",
            symbol: "cpu.fill",
            tint: UIColor(red: 0.54, green: 0.34, blue: 0.88, alpha: 1),
            statusText: isMpv ? "当前默认" : "轻点切换",
            isActive: isMpv
        )
        avCard.configure(
            title: "Apple 原生内核",
            subtitle: "AVPlayer 超低功耗 · 系统硬解直通",
            symbol: "appletv.fill",
            tint: UIColor(red: 0.14, green: 0.56, blue: 0.92, alpha: 1),
            statusText: !isMpv ? "当前默认" : "轻点切换",
            isActive: !isMpv
        )

        let actions = [prefs.doubleTapLeftAction, prefs.doubleTapCenterAction, prefs.doubleTapRightAction]
        let zoneTints: [UIColor] = [
            UIColor(red: 0.94, green: 0.56, blue: 0.18, alpha: 1),
            UIColor(red: 0.92, green: 0.34, blue: 0.44, alpha: 1),
            UIColor(red: 0.22, green: 0.76, blue: 0.54, alpha: 1),
        ]
        for idx in 0..<3 {
            zoneActionLabels[idx].text = actions[idx].title
            zoneIcons[idx].image = MarcoSymbols.image(
                actions[idx].symbolName,
                pointSize: 16,
                weight: .semibold,
                hierarchicalColor: zoneTints[idx]
            )
        }

        enhanceCards[0].configure(
            title: "Anime4K 超分",
            subtitle: "低功耗动漫线条锐化",
            symbol: "wand.and.stars",
            tint: UIColor(red: 0.34, green: 0.42, blue: 0.90, alpha: 1),
            statusText: prefs.anime4kLightweight ? "已开启" : "已关闭",
            isActive: prefs.anime4kLightweight
        )
        enhanceCards[1].configure(
            title: "256MB 大缓冲",
            subtitle: "高码率 4K 防卡顿预读",
            symbol: "memorychip.fill",
            tint: UIColor(red: 0.14, green: 0.62, blue: 0.52, alpha: 1),
            statusText: prefs.iosMpvLargeBuffer ? "已开启" : "已关闭",
            isActive: prefs.iosMpvLargeBuffer
        )
        enhanceCards[2].configure(
            title: "并发分片代理",
            subtitle: "网盘 4K 拖动秒起播",
            symbol: "bolt.horizontal.circle.fill",
            tint: UIColor(red: 0.90, green: 0.52, blue: 0.14, alpha: 1),
            statusText: prefs.playerKernel == "range_proxy" ? "已开启" : "已关闭",
            isActive: prefs.playerKernel == "range_proxy"
        )
        enhanceCards[3].configure(
            title: "HLS 切片去广告",
            subtitle: "自动剥离插播广告流",
            symbol: "shield.lefthalf.filled",
            tint: UIColor(red: 0.18, green: 0.64, blue: 0.44, alpha: 1),
            statusText: prefs.hlsAdStripEnabled ? "已开启" : "已关闭",
            isActive: prefs.hlsAdStripEnabled
        )
    }
}

// MARK: - 3. Danmaku & Subtitle 16:9 Live Preview Stage + Track Graphic Mini-Cards

final class DanmuVisualDashboardView: UIView {
    var onToggleTrackCard: ((Int) -> Void)?
    var onTapDanmuApiGateway: (() -> Void)?

    private let stageCard = UIView()
    private let screenBox = UIView()
    private let activeAreaOverlay = UIView()
    private var activeAreaHeightConstraint: NSLayoutConstraint!
    private let topSampleLabel = UILabel()
    private let scrollSample1 = UILabel()
    private let scrollSample2 = UILabel()
    private let bottomSampleLabel = UILabel()
    private let subtitlePreviewLabel = UILabel()
    private let metaSummaryPill = UILabel()
    private let trackCards: [SettingsInteractiveCardControl] = (0..<4).map { _ in SettingsInteractiveCardControl() }
    private let danmuApiGatewayCard = SettingsInteractiveCardControl()

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 12
        addSubview(root)

        stageCard.backgroundColor = MarcoColors.cardSurface
        stageCard.applyContinuousCorners(18)
        stageCard.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        stageCard.accessibilityIdentifier = "marco.settings.danmu.visual_stage"

        let headerRow = UIStackView()
        headerRow.translatesAutoresizingMaskIntoConstraints = false
        headerRow.axis = .horizontal
        headerRow.alignment = .center

        let titleLbl = UILabel()
        titleLbl.text = "弹幕与纯文字字幕实时预览舞台"
        titleLbl.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        titleLbl.textColor = MarcoColors.secondaryText

        metaSummaryPill.font = UIFont.monospacedDigitSystemFont(ofSize: 10.5, weight: .bold)
        metaSummaryPill.textColor = MarcoColors.accentTint
        metaSummaryPill.textAlignment = .right

        headerRow.addArrangedSubview(titleLbl)
        headerRow.addArrangedSubview(metaSummaryPill)
        stageCard.addSubview(headerRow)

        screenBox.translatesAutoresizingMaskIntoConstraints = false
        screenBox.backgroundColor = UIColor(red: 0.07, green: 0.09, blue: 0.14, alpha: 1.0)
        screenBox.applyContinuousCorners(14)
        screenBox.clipsToBounds = true
        screenBox.layer.borderWidth = 1
        screenBox.layer.borderColor = UIColor.white.withAlphaComponent(0.14).cgColor
        stageCard.addSubview(screenBox)

        activeAreaOverlay.translatesAutoresizingMaskIntoConstraints = false
        activeAreaOverlay.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
        activeAreaOverlay.layer.borderWidth = 0.5
        activeAreaOverlay.layer.borderColor = MarcoColors.accentTint.withAlphaComponent(0.32).cgColor
        screenBox.addSubview(activeAreaOverlay)

        for lbl in [topSampleLabel, scrollSample1, scrollSample2, bottomSampleLabel] {
            lbl.translatesAutoresizingMaskIntoConstraints = false
            lbl.textColor = .white
            lbl.layer.shadowColor = UIColor.black.cgColor
            lbl.layer.shadowOpacity = 0.85
            lbl.layer.shadowRadius = 2
            lbl.layer.shadowOffset = CGSize(width: 0, height: 1)
            screenBox.addSubview(lbl)
        }
        topSampleLabel.text = "★ 顶部固定：前方高能名场面预警"
        scrollSample1.text = "4K HDR 原盘画质太顶了！！"
        scrollSample2.text = "这段配乐一响直接起鸡皮疙瘩 →"
        bottomSampleLabel.text = "▲ 底部固定：注意看右上角伏笔细节"

        subtitlePreviewLabel.translatesAutoresizingMaskIntoConstraints = false
        subtitlePreviewLabel.text = "纯文字无底框高清双语字幕预览 · Pure Cinema Subtitle"
        subtitlePreviewLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        subtitlePreviewLabel.textColor = UIColor(red: 0.96, green: 0.97, blue: 1.0, alpha: 0.95)
        subtitlePreviewLabel.textAlignment = .center
        screenBox.addSubview(subtitlePreviewLabel)

        activeAreaHeightConstraint = activeAreaOverlay.heightAnchor.constraint(equalToConstant: 84)

        NSLayoutConstraint.activate([
            headerRow.topAnchor.constraint(equalTo: stageCard.topAnchor, constant: 12),
            headerRow.leadingAnchor.constraint(equalTo: stageCard.leadingAnchor, constant: 14),
            headerRow.trailingAnchor.constraint(equalTo: stageCard.trailingAnchor, constant: -14),

            screenBox.topAnchor.constraint(equalTo: headerRow.bottomAnchor, constant: 10),
            screenBox.leadingAnchor.constraint(equalTo: stageCard.leadingAnchor, constant: 12),
            screenBox.trailingAnchor.constraint(equalTo: stageCard.trailingAnchor, constant: -12),
            screenBox.heightAnchor.constraint(equalToConstant: 116),
            screenBox.bottomAnchor.constraint(equalTo: stageCard.bottomAnchor, constant: -12),

            activeAreaOverlay.topAnchor.constraint(equalTo: screenBox.topAnchor),
            activeAreaOverlay.leadingAnchor.constraint(equalTo: screenBox.leadingAnchor),
            activeAreaOverlay.trailingAnchor.constraint(equalTo: screenBox.trailingAnchor),
            activeAreaHeightConstraint,

            topSampleLabel.topAnchor.constraint(equalTo: screenBox.topAnchor, constant: 8),
            topSampleLabel.centerXAnchor.constraint(equalTo: screenBox.centerXAnchor),

            scrollSample1.topAnchor.constraint(equalTo: screenBox.topAnchor, constant: 30),
            scrollSample1.leadingAnchor.constraint(equalTo: screenBox.leadingAnchor, constant: 16),

            scrollSample2.topAnchor.constraint(equalTo: screenBox.topAnchor, constant: 52),
            scrollSample2.trailingAnchor.constraint(equalTo: screenBox.trailingAnchor, constant: -16),

            bottomSampleLabel.bottomAnchor.constraint(equalTo: subtitlePreviewLabel.topAnchor, constant: -6),
            bottomSampleLabel.centerXAnchor.constraint(equalTo: screenBox.centerXAnchor),

            subtitlePreviewLabel.bottomAnchor.constraint(equalTo: screenBox.bottomAnchor, constant: -7),
            subtitlePreviewLabel.leadingAnchor.constraint(equalTo: screenBox.leadingAnchor, constant: 10),
            subtitlePreviewLabel.trailingAnchor.constraint(equalTo: screenBox.trailingAnchor, constant: -10),
        ])
        root.addArrangedSubview(stageCard)

        for idx in 0..<4 {
            trackCards[idx].accessibilityIdentifier = "marco.settings.danmu.track_card.\(idx)"
            trackCards[idx].onTap = { [weak self] in
                self?.onToggleTrackCard?(idx)
            }
        }
        let r1 = UIStackView(arrangedSubviews: [trackCards[0], trackCards[1]])
        r1.axis = .horizontal
        r1.spacing = 10
        r1.distribution = .fillEqually

        let r2 = UIStackView(arrangedSubviews: [trackCards[2], trackCards[3]])
        r2.axis = .horizontal
        r2.spacing = 10
        r2.distribution = .fillEqually

        root.addArrangedSubview(r1)
        root.addArrangedSubview(r2)

        danmuApiGatewayCard.accessibilityIdentifier = "marco.settings.danmu.danmu_api_card"
        danmuApiGatewayCard.onTap = { [weak self] in
            self?.onTapDanmuApiGateway?()
        }
        root.addArrangedSubview(danmuApiGatewayCard)

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(danmu ds: DanmuSettings, aiCfg: AiConfig) {
        let clampedArea = CGFloat(max(0.25, min(1.0, ds.displayArea)))
        activeAreaHeightConstraint.constant = round(116.0 * clampedArea)
        let scaledPt = CGFloat(max(11.0, min(16.5, ds.fontSize * 0.62)))
        let sampleFont = UIFont.systemFont(ofSize: scaledPt, weight: .bold)
        let alpha = CGFloat(max(0.2, min(1.0, ds.opacity)))

        for lbl in [topSampleLabel, scrollSample1, scrollSample2, bottomSampleLabel] {
            lbl.font = sampleFont
        }
        topSampleLabel.alpha = (ds.enabled && ds.showTop) ? alpha : 0.12
        scrollSample1.alpha = (ds.enabled && ds.showScroll) ? alpha : 0.12
        scrollSample2.alpha = (ds.enabled && ds.showScroll) ? alpha : 0.12
        bottomSampleLabel.alpha = (ds.enabled && ds.showBottom) ? alpha : 0.12
        topSampleLabel.textColor = UIColor(red: 1.0, green: 0.86, blue: 0.36, alpha: 1.0)
        bottomSampleLabel.textColor = UIColor(red: 0.62, green: 0.86, blue: 1.0, alpha: 1.0)

        metaSummaryPill.text = "\(Int(ds.opacity * 100))% · \(Int(ds.fontSize))pt · \(Int(clampedArea * 100))%屏"

        trackCards[0].configure(
            title: "弹幕总渲染",
            subtitle: ds.enabled ? "已开启全屏弹幕舞台" : "已关闭弹幕叠层",
            symbol: "text.bubble.fill",
            tint: UIColor(red: 0.90, green: 0.52, blue: 0.14, alpha: 1),
            statusText: ds.enabled ? "开启" : "关闭",
            isActive: ds.enabled
        )
        trackCards[1].configure(
            title: "滚动弹幕轨道",
            subtitle: "横向主弹幕流过滤",
            symbol: "arrow.left.arrow.right",
            tint: UIColor(red: 0.16, green: 0.64, blue: 0.48, alpha: 1),
            statusText: ds.showScroll ? "显示" : "屏蔽",
            isActive: ds.showScroll
        )
        trackCards[2].configure(
            title: "顶部 / 底部固定",
            subtitle: "顶部:\(ds.showTop ? "开" : "关") · 底部:\(ds.showBottom ? "开" : "关")",
            symbol: "arrow.up.and.down.text.horizontal",
            tint: UIColor(red: 0.22, green: 0.52, blue: 0.90, alpha: 1),
            statusText: (ds.showTop || ds.showBottom) ? "启用中" : "全屏蔽",
            isActive: ds.showTop || ds.showBottom
        )
        trackCards[3].configure(
            title: "AI 字幕精译",
            subtitle: "外挂与残缺字幕智能润色",
            symbol: "sparkles",
            tint: UIColor(red: 0.54, green: 0.34, blue: 0.86, alpha: 1),
            statusText: aiCfg.subtitleTranslateEnabled ? "已开启" : "已关闭",
            isActive: aiCfg.subtitleTranslateEnabled
        )

        let rawBase = ds.danmuApiBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedApi = DanmuService.resolvedDanmuApiOrigin(from: ds)
        let isApiReady = (resolvedApi != nil)
        let gatewaySubtitle: String
        let gatewayStatus: String
        if let resolved = resolvedApi {
            let tokenHint = ds.danmuApiToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "默认路径" : "含专属 TOKEN"
            gatewaySubtitle = "已接入 \(resolved)（\(tokenHint)）· 聚合腾讯/爱奇艺/优酷/B站/弹弹 20+ 平台"
            gatewayStatus = "已接入"
        } else if !rawBase.isEmpty && !ds.danmuApiEnabled {
            gatewaySubtitle = "已填写 \(rawBase)（当前已暂停）· 轻点管理网关或测试连通性"
            gatewayStatus = "已暂停"
        } else {
            gatewaySubtitle = "支持 Docker :9321 / Workers / Vercel / EdgeOne 自建接入 · 覆盖腾讯/爱奇艺/优酷/B站等 20+ 平台"
            gatewayStatus = "去接入"
        }
        danmuApiGatewayCard.configure(
            title: "danmu_api 多平台聚合弹幕网关",
            subtitle: gatewaySubtitle,
            symbol: "network",
            tint: UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 1),
            statusText: gatewayStatus,
            isActive: isApiReady
        )
    }
}

// MARK: - 4. Appearance Miniature Theme, Grid Density & Bottom Dock Visual Cards

final class AppearanceVisualDashboardView: UIView {
    var onSelectTheme: ((AppThemeMode) -> Void)?
    var onSelectGridDensity: ((String) -> Void)?
    var onSelectDockStyle: ((IosBottomDockStyle) -> Void)?

    private final class ThemeMiniatureCard: UIControl {
        private let previewBox = UIView()
        private let leftHalf = UIView()
        private let rightHalf = UIView()
        private let mockHero = UIView()
        private let mockRow1 = UIView()
        private let mockRow2 = UIView()
        private let titleLabel = UILabel()
        private let checkIcon = UIImageView()
        private let mode: AppThemeMode
        var onPick: ((AppThemeMode) -> Void)?

        init(mode: AppThemeMode, title: String) {
            self.mode = mode
            super.init(frame: .zero)
            backgroundColor = MarcoColors.cardSurface
            applyContinuousCorners(16)
            applyHairlineBorder(color: MarcoColors.hairlineBorder)
            isAccessibilityElement = true
            accessibilityTraits = .button
            accessibilityLabel = title

            previewBox.translatesAutoresizingMaskIntoConstraints = false
            previewBox.applyContinuousCorners(10)
            previewBox.clipsToBounds = true
            previewBox.isUserInteractionEnabled = false
            addSubview(previewBox)

            leftHalf.translatesAutoresizingMaskIntoConstraints = false
            rightHalf.translatesAutoresizingMaskIntoConstraints = false
            mockHero.translatesAutoresizingMaskIntoConstraints = false
            mockRow1.translatesAutoresizingMaskIntoConstraints = false
            mockRow2.translatesAutoresizingMaskIntoConstraints = false
            mockHero.applyContinuousCorners(5)
            mockRow1.applyContinuousCorners(3)
            mockRow2.applyContinuousCorners(3)

            previewBox.addSubview(leftHalf)
            previewBox.addSubview(rightHalf)
            previewBox.addSubview(mockHero)
            previewBox.addSubview(mockRow1)
            previewBox.addSubview(mockRow2)

            switch mode {
            case .system:
                leftHalf.backgroundColor = UIColor(red: 0.95, green: 0.96, blue: 0.98, alpha: 1)
                rightHalf.backgroundColor = UIColor(red: 0.09, green: 0.10, blue: 0.14, alpha: 1)
                mockHero.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.75)
                mockRow1.backgroundColor = UIColor.systemGray2.withAlphaComponent(0.55)
                mockRow2.backgroundColor = UIColor.systemGray3.withAlphaComponent(0.45)
            case .light:
                leftHalf.backgroundColor = UIColor(red: 0.96, green: 0.97, blue: 0.99, alpha: 1)
                rightHalf.backgroundColor = UIColor(red: 0.96, green: 0.97, blue: 0.99, alpha: 1)
                mockHero.backgroundColor = UIColor(red: 0.22, green: 0.54, blue: 0.96, alpha: 0.85)
                mockRow1.backgroundColor = UIColor(red: 0.82, green: 0.85, blue: 0.90, alpha: 1)
                mockRow2.backgroundColor = UIColor(red: 0.87, green: 0.89, blue: 0.93, alpha: 1)
            case .dark:
                leftHalf.backgroundColor = UIColor(red: 0.07, green: 0.08, blue: 0.12, alpha: 1)
                rightHalf.backgroundColor = UIColor(red: 0.07, green: 0.08, blue: 0.12, alpha: 1)
                mockHero.backgroundColor = UIColor(red: 0.42, green: 0.34, blue: 0.88, alpha: 0.85)
                mockRow1.backgroundColor = UIColor(red: 0.20, green: 0.23, blue: 0.31, alpha: 1)
                mockRow2.backgroundColor = UIColor(red: 0.16, green: 0.18, blue: 0.25, alpha: 1)
            }
            previewBox.layer.borderWidth = 0.8
            previewBox.layer.borderColor = UIColor.gray.withAlphaComponent(0.24).cgColor

            titleLabel.translatesAutoresizingMaskIntoConstraints = false
            titleLabel.text = title
            titleLabel.font = UIFont.systemFont(ofSize: 12.5, weight: .bold)
            titleLabel.textColor = MarcoColors.primaryText

            checkIcon.translatesAutoresizingMaskIntoConstraints = false
            checkIcon.contentMode = .scaleAspectFit
            addSubview(titleLabel)
            addSubview(checkIcon)

            NSLayoutConstraint.activate([
                heightAnchor.constraint(equalToConstant: 96),

                previewBox.topAnchor.constraint(equalTo: topAnchor, constant: 10),
                previewBox.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
                previewBox.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
                previewBox.heightAnchor.constraint(equalToConstant: 50),

                leftHalf.topAnchor.constraint(equalTo: previewBox.topAnchor),
                leftHalf.bottomAnchor.constraint(equalTo: previewBox.bottomAnchor),
                leftHalf.leadingAnchor.constraint(equalTo: previewBox.leadingAnchor),
                leftHalf.widthAnchor.constraint(equalTo: previewBox.widthAnchor, multiplier: 0.5),

                rightHalf.topAnchor.constraint(equalTo: previewBox.topAnchor),
                rightHalf.bottomAnchor.constraint(equalTo: previewBox.bottomAnchor),
                rightHalf.trailingAnchor.constraint(equalTo: previewBox.trailingAnchor),
                rightHalf.widthAnchor.constraint(equalTo: previewBox.widthAnchor, multiplier: 0.5),

                mockHero.topAnchor.constraint(equalTo: previewBox.topAnchor, constant: 7),
                mockHero.leadingAnchor.constraint(equalTo: previewBox.leadingAnchor, constant: 8),
                mockHero.trailingAnchor.constraint(equalTo: previewBox.trailingAnchor, constant: -8),
                mockHero.heightAnchor.constraint(equalToConstant: 18),

                mockRow1.topAnchor.constraint(equalTo: mockHero.bottomAnchor, constant: 5),
                mockRow1.leadingAnchor.constraint(equalTo: mockHero.leadingAnchor),
                mockRow1.widthAnchor.constraint(equalTo: mockHero.widthAnchor, multiplier: 0.65),
                mockRow1.heightAnchor.constraint(equalToConstant: 6),

                mockRow2.topAnchor.constraint(equalTo: mockRow1.bottomAnchor, constant: 4),
                mockRow2.leadingAnchor.constraint(equalTo: mockHero.leadingAnchor),
                mockRow2.widthAnchor.constraint(equalTo: mockHero.widthAnchor, multiplier: 0.42),
                mockRow2.heightAnchor.constraint(equalToConstant: 5),

                titleLabel.topAnchor.constraint(equalTo: previewBox.bottomAnchor, constant: 8),
                titleLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 10),
                titleLabel.trailingAnchor.constraint(lessThanOrEqualTo: checkIcon.leadingAnchor, constant: -4),

                checkIcon.centerYAnchor.constraint(equalTo: titleLabel.centerYAnchor),
                checkIcon.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -10),
                checkIcon.widthAnchor.constraint(equalToConstant: 16),
                checkIcon.heightAnchor.constraint(equalToConstant: 16),
            ])

            addAction(UIAction { [weak self] _ in
                guard let self = self else { return }
                MarcoHaptics.selection()
                self.onPick?(self.mode)
            }, for: .touchUpInside)
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) {
            fatalError("init(coder:) has not been implemented")
        }

        func setSelectedState(_ active: Bool) {
            if active {
                layer.borderWidth = 1.6
                layer.borderColor = MarcoColors.accentTint.cgColor
                checkIcon.image = MarcoSymbols.image("checkmark.circle.fill", pointSize: 14, weight: .bold, hierarchicalColor: MarcoColors.accentTint)
            } else {
                applyHairlineBorder(color: MarcoColors.hairlineBorder)
                checkIcon.image = MarcoSymbols.image("circle", pointSize: 14, weight: .regular, hierarchicalColor: MarcoColors.tertiaryText)
            }
        }
    }

    private final class GridDensityMiniCard: UIControl {
        let densityId: String
        private let columnsGraphic = UIStackView()
        private let titleLabel = UILabel()
        var onPick: ((String) -> Void)?

        init(densityId: String, title: String, columnCount: Int) {
            self.densityId = densityId
            super.init(frame: .zero)
            backgroundColor = MarcoColors.cardSurface
            applyContinuousCorners(14)
            applyHairlineBorder(color: MarcoColors.hairlineBorder)
            isAccessibilityElement = true
            accessibilityTraits = .button
            accessibilityLabel = "网格密度：\(title)"

            columnsGraphic.translatesAutoresizingMaskIntoConstraints = false
            columnsGraphic.axis = .horizontal
            columnsGraphic.spacing = 4
            columnsGraphic.distribution = .fillEqually
            columnsGraphic.isUserInteractionEnabled = false
            for _ in 0..<columnCount {
                let block = UIView()
                block.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.26)
                block.applyContinuousCorners(4)
                columnsGraphic.addArrangedSubview(block)
            }
            addSubview(columnsGraphic)

            titleLabel.translatesAutoresizingMaskIntoConstraints = false
            titleLabel.text = title
            titleLabel.font = UIFont.systemFont(ofSize: 12, weight: .bold)
            titleLabel.textColor = MarcoColors.primaryText
            titleLabel.textAlignment = .center
            addSubview(titleLabel)

            NSLayoutConstraint.activate([
                heightAnchor.constraint(equalToConstant: 68),

                columnsGraphic.topAnchor.constraint(equalTo: topAnchor, constant: 10),
                columnsGraphic.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 14),
                columnsGraphic.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -14),
                columnsGraphic.heightAnchor.constraint(equalToConstant: 26),

                titleLabel.topAnchor.constraint(equalTo: columnsGraphic.bottomAnchor, constant: 7),
                titleLabel.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 6),
                titleLabel.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -6),
            ])

            addAction(UIAction { [weak self] _ in
                guard let self = self else { return }
                MarcoHaptics.selection()
                self.onPick?(self.densityId)
            }, for: .touchUpInside)
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) {
            fatalError("init(coder:) has not been implemented")
        }

        func setSelectedState(_ active: Bool) {
            if active {
                layer.borderWidth = 1.6
                layer.borderColor = MarcoColors.accentTint.cgColor
                for v in columnsGraphic.arrangedSubviews {
                    v.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.78)
                }
                titleLabel.textColor = MarcoColors.accentTint
            } else {
                applyHairlineBorder(color: MarcoColors.hairlineBorder)
                for v in columnsGraphic.arrangedSubviews {
                    v.backgroundColor = MarcoColors.subtleFill
                }
                titleLabel.textColor = MarcoColors.primaryText
            }
        }
    }

    private var themeCards: [AppThemeMode: ThemeMiniatureCard] = [:]
    private var densityCards: [String: GridDensityMiniCard] = [:]
    private let pillDockCard = SettingsInteractiveCardControl()
    private let classicDockCard = SettingsInteractiveCardControl()

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 10
        addSubview(root)

        let themeRow = UIStackView()
        themeRow.axis = .horizontal
        themeRow.spacing = 8
        themeRow.distribution = .fillEqually
        for (mode, title) in [(AppThemeMode.system, "跟随系统"), (.light, "浅色纯白"), (.dark, "深色影院")] {
            let card = ThemeMiniatureCard(mode: mode, title: title)
            card.accessibilityIdentifier = "marco.settings.appearance.theme_card.\(mode.rawValue)"
            card.onPick = { [weak self] picked in self?.onSelectTheme?(picked) }
            themeCards[mode] = card
            themeRow.addArrangedSubview(card)
        }
        root.addArrangedSubview(themeRow)

        let densityRow = UIStackView()
        densityRow.axis = .horizontal
        densityRow.spacing = 8
        densityRow.distribution = .fillEqually
        for (id, title, cols) in [("compact", "紧凑高密", 4), ("standard", "标准均衡", 3), ("comfortable", "舒展大卡", 2)] {
            let card = GridDensityMiniCard(densityId: id, title: title, columnCount: cols)
            card.accessibilityIdentifier = "marco.settings.appearance.density_card.\(id)"
            card.onPick = { [weak self] picked in self?.onSelectGridDensity?(picked) }
            densityCards[id] = card
            densityRow.addArrangedSubview(card)
        }
        root.addArrangedSubview(densityRow)

        let dockRow = UIStackView(arrangedSubviews: [pillDockCard, classicDockCard])
        dockRow.axis = .horizontal
        dockRow.spacing = 10
        dockRow.distribution = .fillEqually
        pillDockCard.accessibilityIdentifier = "marco.settings.appearance.dock_card.dynamic_pill"
        classicDockCard.accessibilityIdentifier = "marco.settings.appearance.dock_card.classic_dock"
        pillDockCard.onTap = { [weak self] in self?.onSelectDockStyle?(.dynamicPill) }
        classicDockCard.onTap = { [weak self] in self?.onSelectDockStyle?(.classicDock) }
        root.addArrangedSubview(dockRow)

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(with prefs: PlaybackPreferences) {
        for (mode, card) in themeCards {
            card.setSelectedState(prefs.appThemeMode == mode)
        }
        let activeDensity = densityCards[prefs.gridDensity] != nil ? prefs.gridDensity : "standard"
        for (id, card) in densityCards {
            card.setSelectedState(id == activeDensity)
        }
        let isDynamic = prefs.iosBottomDockStyle == .dynamicPill
        pillDockCard.configure(
            title: "液态玻璃灵动丸",
            subtitle: "横向滑动切页 + 双胶囊搜索栏",
            symbol: "capsule.portrait.fill",
            tint: UIColor(red: 0.18, green: 0.56, blue: 0.92, alpha: 1),
            statusText: isDynamic ? "当前使用" : "轻点切换",
            isActive: isDynamic
        )
        classicDockCard.configure(
            title: "经典悬浮四栏",
            subtitle: "四标签直达 + 独立搜索浮球",
            symbol: "dock.rectangle",
            tint: UIColor(red: 0.44, green: 0.38, blue: 0.88, alpha: 1),
            statusText: !isDynamic ? "当前使用" : "轻点切换",
            isActive: !isDynamic
        )
    }
}

// MARK: - 5. Hero Ratings Live Poster Badge Preview + 8-Source Branded Metric Mini-Cards

final class HeroRatingsVisualDashboardView: UIView {
    var onToggleMetricIndex: ((Int) -> Void)?

    private struct MetricVisualSpec {
        let index: Int
        let title: String
        let sampleBadge: String
        let monogram: String
        let bg: UIColor
        let fg: UIColor
    }

    private static let metrics: [MetricVisualSpec] = [
        MetricVisualSpec(index: 0, title: "豆瓣评分", sampleBadge: "豆 8.9", monogram: "豆", bg: UIColor(red: 0.00, green: 0.68, blue: 0.28, alpha: 1), fg: .white),
        MetricVisualSpec(index: 1, title: "TMDB", sampleBadge: "TMDB 8.6", monogram: "TM", bg: UIColor(red: 0.01, green: 0.62, blue: 0.78, alpha: 1), fg: .white),
        MetricVisualSpec(index: 2, title: "烂番茄", sampleBadge: "🍅 94%", monogram: "RT", bg: UIColor(red: 0.88, green: 0.16, blue: 0.18, alpha: 1), fg: .white),
        MetricVisualSpec(index: 3, title: "爆米花", sampleBadge: "🍿 91%", monogram: "爆", bg: UIColor(red: 0.94, green: 0.66, blue: 0.10, alpha: 1), fg: UIColor(red: 0.16, green: 0.11, blue: 0.02, alpha: 1)),
        MetricVisualSpec(index: 4, title: "IMDb", sampleBadge: "IMDb 8.7", monogram: "IM", bg: UIColor(red: 0.96, green: 0.77, blue: 0.09, alpha: 1), fg: .black),
        MetricVisualSpec(index: 5, title: "Metacritic", sampleBadge: "MC 84", monogram: "MC", bg: UIColor(red: 0.24, green: 0.66, blue: 0.26, alpha: 1), fg: .white),
        MetricVisualSpec(index: 6, title: "Trakt", sampleBadge: "TK 89%", monogram: "TK", bg: UIColor(red: 0.90, green: 0.20, blue: 0.24, alpha: 1), fg: .white),
        MetricVisualSpec(index: 7, title: "Letterboxd", sampleBadge: "LB 4.3", monogram: "LB", bg: UIColor(red: 0.16, green: 0.56, blue: 0.72, alpha: 1), fg: .white),
    ]

    private let previewCard = UIView()
    private let badgeScroll = UIScrollView()
    private let badgeRow = UIStackView()
    private let taxonomyLabel = UILabel()
    private var metricCards: [SettingsInteractiveCardControl] = []

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 10
        addSubview(root)

        previewCard.backgroundColor = UIColor(red: 0.08, green: 0.10, blue: 0.15, alpha: 1.0)
        previewCard.applyContinuousCorners(18)
        previewCard.layer.borderWidth = 1
        previewCard.layer.borderColor = UIColor.white.withAlphaComponent(0.14).cgColor
        previewCard.accessibilityIdentifier = "marco.settings.hero.visual_preview_card"

        let posterEyebrow = UILabel()
        posterEyebrow.translatesAutoresizingMaskIntoConstraints = false
        posterEyebrow.text = "首页巨幕海报铭牌实时样式预览"
        posterEyebrow.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
        posterEyebrow.textColor = UIColor.white.withAlphaComponent(0.60)

        let posterTitle = UILabel()
        posterTitle.translatesAutoresizingMaskIntoConstraints = false
        posterTitle.text = "星际漫游指南 · Interstellar Odyssey"
        posterTitle.font = UIFont.systemFont(ofSize: 16, weight: .heavy)
        posterTitle.textColor = .white

        badgeScroll.translatesAutoresizingMaskIntoConstraints = false
        badgeScroll.showsHorizontalScrollIndicator = false
        badgeRow.translatesAutoresizingMaskIntoConstraints = false
        badgeRow.axis = .horizontal
        badgeRow.spacing = 6
        badgeRow.alignment = .center
        badgeScroll.addSubview(badgeRow)

        taxonomyLabel.translatesAutoresizingMaskIntoConstraints = false
        taxonomyLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
        taxonomyLabel.textColor = UIColor.white.withAlphaComponent(0.75)

        previewCard.addSubview(posterEyebrow)
        previewCard.addSubview(posterTitle)
        previewCard.addSubview(badgeScroll)
        previewCard.addSubview(taxonomyLabel)

        NSLayoutConstraint.activate([
            posterEyebrow.topAnchor.constraint(equalTo: previewCard.topAnchor, constant: 12),
            posterEyebrow.leadingAnchor.constraint(equalTo: previewCard.leadingAnchor, constant: 14),
            posterEyebrow.trailingAnchor.constraint(equalTo: previewCard.trailingAnchor, constant: -14),

            posterTitle.topAnchor.constraint(equalTo: posterEyebrow.bottomAnchor, constant: 4),
            posterTitle.leadingAnchor.constraint(equalTo: posterEyebrow.leadingAnchor),
            posterTitle.trailingAnchor.constraint(equalTo: posterEyebrow.trailingAnchor),

            badgeScroll.topAnchor.constraint(equalTo: posterTitle.bottomAnchor, constant: 9),
            badgeScroll.leadingAnchor.constraint(equalTo: previewCard.leadingAnchor, constant: 14),
            badgeScroll.trailingAnchor.constraint(equalTo: previewCard.trailingAnchor, constant: -14),
            badgeScroll.heightAnchor.constraint(equalToConstant: 24),

            badgeRow.topAnchor.constraint(equalTo: badgeScroll.contentLayoutGuide.topAnchor),
            badgeRow.bottomAnchor.constraint(equalTo: badgeScroll.contentLayoutGuide.bottomAnchor),
            badgeRow.leadingAnchor.constraint(equalTo: badgeScroll.contentLayoutGuide.leadingAnchor),
            badgeRow.trailingAnchor.constraint(equalTo: badgeScroll.contentLayoutGuide.trailingAnchor),
            badgeRow.heightAnchor.constraint(equalTo: badgeScroll.frameLayoutGuide.heightAnchor),

            taxonomyLabel.topAnchor.constraint(equalTo: badgeScroll.bottomAnchor, constant: 7),
            taxonomyLabel.leadingAnchor.constraint(equalTo: posterEyebrow.leadingAnchor),
            taxonomyLabel.trailingAnchor.constraint(equalTo: posterEyebrow.trailingAnchor),
            taxonomyLabel.bottomAnchor.constraint(equalTo: previewCard.bottomAnchor, constant: -12),
        ])
        root.addArrangedSubview(previewCard)

        for spec in Self.metrics {
            let card = SettingsInteractiveCardControl()
            card.accessibilityIdentifier = "marco.settings.hero.metric_card.\(spec.index)"
            card.onTap = { [weak self] in
                self?.onToggleMetricIndex?(spec.index)
            }
            metricCards.append(card)
        }
        for rowStart in stride(from: 0, to: 8, by: 2) {
            let row = UIStackView(arrangedSubviews: [metricCards[rowStart], metricCards[rowStart + 1]])
            row.axis = .horizontal
            row.spacing = 10
            row.distribution = .fillEqually
            root.addArrangedSubview(row)
        }

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(
        prefs: PlaybackPreferences,
        hasTmdbKey: Bool,
        hasMdblistKey: Bool,
        hasOmdbKey: Bool,
        hasTraktId: Bool
    ) {
        let states: [Bool] = [
            prefs.heroShowDoubanRating,
            prefs.heroShowTmdbRating,
            prefs.heroShowRottenTomatoesRating,
            prefs.heroShowRtAudienceRating,
            prefs.heroShowImdbRating,
            prefs.heroShowMetacriticRating,
            prefs.heroShowTraktRating,
            prefs.heroShowLetterboxdRating,
        ]
        let routeNotes: [String] = [
            "免 Key 公开直连",
            hasTmdbKey ? "个人 Key 已就绪" : "内置免 Key 兜底",
            (hasMdblistKey || hasOmdbKey) ? "API 线路已就绪" : "默认免 Key 匹配",
            hasMdblistKey ? "MDBList 已就绪" : "可配 MDBList Key",
            (hasMdblistKey || hasOmdbKey) ? "API 线路已就绪" : "可配 OMDb/MDBList",
            (hasMdblistKey || hasOmdbKey) ? "API 线路已就绪" : "可配 OMDb/MDBList",
            (hasTraktId || hasMdblistKey) ? "API 线路已就绪" : "可配 Trakt/MDBList",
            hasMdblistKey ? "MDBList 已就绪" : "可配 MDBList Key",
        ]

        for v in badgeRow.arrangedSubviews {
            badgeRow.removeArrangedSubview(v)
            v.removeFromSuperview()
        }

        for (idx, spec) in Self.metrics.enumerated() {
            let isOn = states[idx]
            metricCards[idx].configure(
                title: spec.title,
                subtitle: routeNotes[idx],
                monogram: spec.monogram,
                monogramForeground: spec.fg,
                tint: spec.bg,
                statusText: isOn ? "显示中" : "已隐藏",
                isActive: isOn
            )
            if isOn {
                let pill = UILabel()
                pill.text = "  \(spec.sampleBadge)  "
                pill.font = UIFont.monospacedDigitSystemFont(ofSize: 11, weight: .bold)
                pill.textColor = spec.fg
                pill.backgroundColor = spec.bg
                pill.applyContinuousCorners(6)
                pill.clipsToBounds = true
                pill.heightAnchor.constraint(equalToConstant: 20).isActive = true
                badgeRow.addArrangedSubview(pill)
            }
        }
        if badgeRow.arrangedSubviews.isEmpty {
            let empty = UILabel()
            empty.text = "已隐藏全部评分徽章"
            empty.font = UIFont.systemFont(ofSize: 11, weight: .medium)
            empty.textColor = UIColor.white.withAlphaComponent(0.5)
            badgeRow.addArrangedSubview(empty)
        }

        var metaParts: [String] = []
        if prefs.heroShowMediaCategory { metaParts.append("电影") }
        if prefs.heroShowCountryArea { metaParts.append("美国") }
        if prefs.heroShowGenres { metaParts.append("科幻 · 冒险") }
        if prefs.heroShowYear { metaParts.append("2026") }
        taxonomyLabel.text = metaParts.isEmpty ? "元信息标签已全部隐藏" : metaParts.joined(separator: "  ·  ")
    }
}

// MARK: - 6. Cloud Sync & LAN Transfer Visual Action Cards Dashboard

final class CloudSyncVisualDashboardView: UIView {
    var onTapWebDavCard: (() -> Void)?
    var onTapLanCard: (() -> Void)?
    var onTapExportCard: ((UIView) -> Void)?
    var onTapImportCard: (() -> Void)?

    private let webDavCard = SettingsInteractiveCardControl()
    private let lanCard = SettingsInteractiveCardControl()
    private let exportCard = SettingsInteractiveCardControl()
    private let importCard = SettingsInteractiveCardControl()

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 10
        addSubview(root)

        webDavCard.accessibilityIdentifier = "marco.settings.cloud.card.webdav"
        lanCard.accessibilityIdentifier = "marco.settings.cloud.card.lan"
        exportCard.accessibilityIdentifier = "marco.settings.cloud.card.export"
        importCard.accessibilityIdentifier = "marco.settings.cloud.card.import"

        webDavCard.onTap = { [weak self] in self?.onTapWebDavCard?() }
        lanCard.onTap = { [weak self] in self?.onTapLanCard?() }
        exportCard.onTap = { [weak self, weak exportCard] in
            guard let self = self, let anchor = exportCard else { return }
            self.onTapExportCard?(anchor)
        }
        importCard.onTap = { [weak self] in self?.onTapImportCard?() }

        let r1 = UIStackView(arrangedSubviews: [webDavCard, lanCard])
        r1.axis = .horizontal
        r1.spacing = 10
        r1.distribution = .fillEqually

        let r2 = UIStackView(arrangedSubviews: [exportCard, importCard])
        r2.axis = .horizontal
        r2.spacing = 10
        r2.distribution = .fillEqually

        root.addArrangedSubview(r1)
        root.addArrangedSubview(r2)

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(webDav: WebDavConfig, isLanActive: Bool) {
        webDavCard.configure(
            title: "WebDAV 云同步",
            subtitle: webDav.isConfigured ? "轻点立即双向同步数据" : "配置坚果云 / NAS 自动同步",
            symbol: "icloud.and.arrow.up.fill",
            tint: UIColor(red: 0.14, green: 0.56, blue: 0.94, alpha: 1),
            statusText: webDav.isConfigured ? "立即同步" : "去配置",
            isActive: webDav.isConfigured
        )
        lanCard.configure(
            title: "局域网扫码快传",
            subtitle: isLanActive ? "本机接收服务运行中" : "电视 / 电脑扫码秒传配置",
            symbol: "qrcode.viewfinder",
            tint: UIColor(red: 0.18, green: 0.66, blue: 0.48, alpha: 1),
            statusText: isLanActive ? "运行中" : "开启快传",
            isActive: isLanActive
        )
        exportCard.configure(
            title: "导出备份文件",
            subtitle: "生成无损 .json 存入文件",
            symbol: "square.and.arrow.up.fill",
            tint: UIColor(red: 0.52, green: 0.36, blue: 0.88, alpha: 1),
            statusText: "导出",
            isActive: false
        )
        importCard.configure(
            title: "恢复备份文件",
            subtitle: "从文件 / iCloud 还原数据",
            symbol: "square.and.arrow.down.fill",
            tint: UIColor(red: 0.90, green: 0.54, blue: 0.14, alpha: 1),
            statusText: "导入",
            isActive: false
        )
    }
}

// MARK: - 7. Privacy Space Vault Shield Graphic Card + Security Mini-Cards

final class PrivacySpaceVisualDashboardView: UIView {
    var onToggleVaultLock: (() -> Void)?
    var onTapCloneOuter: ((UIView) -> Void)?

    private let vaultBanner = UIView()
    private let shieldBadge = UIView()
    private let shieldIcon = UIImageView()
    private let stateTitleLabel = UILabel()
    private let stateSubtitleLabel = UILabel()
    private let lockActionButton = UIButton(type: .system)
    private let cloneCard = SettingsInteractiveCardControl()
    private let bioCard = SettingsInteractiveCardControl()
    var onToggleBiometric: (() -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        let root = UIStackView()
        root.translatesAutoresizingMaskIntoConstraints = false
        root.axis = .vertical
        root.spacing = 10
        addSubview(root)

        vaultBanner.backgroundColor = MarcoColors.cardSurface
        vaultBanner.applyContinuousCorners(18)
        vaultBanner.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        vaultBanner.accessibilityIdentifier = "marco.settings.privacy.vault_card"

        shieldBadge.translatesAutoresizingMaskIntoConstraints = false
        shieldBadge.applyContinuousCorners(14)
        vaultBanner.addSubview(shieldBadge)

        shieldIcon.translatesAutoresizingMaskIntoConstraints = false
        shieldIcon.contentMode = .scaleAspectFit
        shieldBadge.addSubview(shieldIcon)

        stateTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        stateTitleLabel.font = UIFont.systemFont(ofSize: 15.5, weight: .bold)
        stateTitleLabel.textColor = MarcoColors.primaryText
        vaultBanner.addSubview(stateTitleLabel)

        stateSubtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        stateSubtitleLabel.font = UIFont.systemFont(ofSize: 12, weight: .medium)
        stateSubtitleLabel.textColor = MarcoColors.secondaryText
        stateSubtitleLabel.numberOfLines = 2
        vaultBanner.addSubview(stateSubtitleLabel)

        lockActionButton.translatesAutoresizingMaskIntoConstraints = false
        lockActionButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .bold)
        lockActionButton.applyContinuousCorners(14)
        lockActionButton.contentEdgeInsets = UIEdgeInsets(top: 7, left: 13, bottom: 7, right: 13)
        lockActionButton.setContentHuggingPriority(.required, for: .horizontal)
        lockActionButton.setContentCompressionResistancePriority(.required, for: .horizontal)
        lockActionButton.addAction(UIAction { [weak self] _ in
            MarcoHaptics.selection()
            self?.onToggleVaultLock?()
        }, for: .touchUpInside)
        vaultBanner.addSubview(lockActionButton)

        NSLayoutConstraint.activate([
            shieldBadge.leadingAnchor.constraint(equalTo: vaultBanner.leadingAnchor, constant: 14),
            shieldBadge.centerYAnchor.constraint(equalTo: vaultBanner.centerYAnchor),
            shieldBadge.widthAnchor.constraint(equalToConstant: 46),
            shieldBadge.heightAnchor.constraint(equalToConstant: 46),

            shieldIcon.centerXAnchor.constraint(equalTo: shieldBadge.centerXAnchor),
            shieldIcon.centerYAnchor.constraint(equalTo: shieldBadge.centerYAnchor),
            shieldIcon.widthAnchor.constraint(equalToConstant: 24),
            shieldIcon.heightAnchor.constraint(equalToConstant: 24),

            stateTitleLabel.topAnchor.constraint(equalTo: vaultBanner.topAnchor, constant: 14),
            stateTitleLabel.leadingAnchor.constraint(equalTo: shieldBadge.trailingAnchor, constant: 12),
            stateTitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: lockActionButton.leadingAnchor, constant: -8),

            stateSubtitleLabel.topAnchor.constraint(equalTo: stateTitleLabel.bottomAnchor, constant: 3),
            stateSubtitleLabel.leadingAnchor.constraint(equalTo: stateTitleLabel.leadingAnchor),
            stateSubtitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: lockActionButton.leadingAnchor, constant: -8),
            stateSubtitleLabel.bottomAnchor.constraint(equalTo: vaultBanner.bottomAnchor, constant: -14),

            lockActionButton.centerYAnchor.constraint(equalTo: vaultBanner.centerYAnchor),
            lockActionButton.trailingAnchor.constraint(equalTo: vaultBanner.trailingAnchor, constant: -14),
        ])
        root.addArrangedSubview(vaultBanner)

        cloneCard.accessibilityIdentifier = "marco.settings.privacy.card.clone_outer"
        cloneCard.onTap = { [weak self, weak cloneCard] in
            guard let self = self, let anchor = cloneCard else { return }
            self.onTapCloneOuter?(anchor)
        }
        bioCard.accessibilityIdentifier = "marco.settings.privacy.card.biometric"
        bioCard.onTap = { [weak self] in
            self?.onToggleBiometric?()
        }

        let row = UIStackView(arrangedSubviews: [cloneCard, bioCard])
        row.axis = .horizontal
        row.spacing = 10
        row.distribution = .fillEqually
        root.addArrangedSubview(row)

        NSLayoutConstraint.activate([
            root.topAnchor.constraint(equalTo: topAnchor),
            root.leadingAnchor.constraint(equalTo: leadingAnchor),
            root.trailingAnchor.constraint(equalTo: trailingAnchor),
            root.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    func update(isUnlocked: Bool, hasPin: Bool, biometryName: String, biometricEnabled: Bool) {
        let accent = isUnlocked ? MarcoColors.ratingGold : MarcoColors.accentTint
        shieldBadge.backgroundColor = accent.withAlphaComponent(0.16)
        shieldIcon.image = MarcoSymbols.image(
            isUnlocked ? "lock.open.shield.fill" : "lock.shield.fill",
            pointSize: 22,
            weight: .semibold,
            hierarchicalColor: accent
        )
        stateTitleLabel.text = isUnlocked ? "隐私保险箱 · 已解锁" : "隐私保险箱 · 已锁定保护"
        stateSubtitleLabel.text = isUnlocked
            ? "独立片源、历史与网盘会话生效中 · 云同步自动物理隔离"
            : (hasPin ? "内存海报零残留 · 首页五连击标志或点右侧解锁" : "尚未设置 PIN · 点击右侧立即启用独立加密空间")

        lockActionButton.setTitle(isUnlocked ? "立即锁定" : "验证解锁", for: .normal)
        lockActionButton.backgroundColor = accent.withAlphaComponent(0.18)
        lockActionButton.setTitleColor(accent, for: .normal)

        if isUnlocked {
            vaultBanner.layer.borderWidth = 1.4
            vaultBanner.layer.borderColor = MarcoColors.ratingGold.withAlphaComponent(0.65).cgColor
        } else {
            vaultBanner.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        }

        cloneCard.configure(
            title: "读取外部设置",
            subtitle: "一键同步外观/播放/网盘授权",
            symbol: "square.on.square.dashed",
            tint: MarcoColors.ratingGold,
            statusText: "一键导入",
            isActive: isUnlocked
        )
        bioCard.configure(
            title: "\(biometryName) 解锁",
            subtitle: "验证密码时免输入快速通行",
            symbol: "faceid",
            tint: UIColor(red: 0.18, green: 0.64, blue: 0.48, alpha: 1),
            statusText: biometricEnabled ? "已开启" : "已关闭",
            isActive: biometricEnabled
        )
    }
}
