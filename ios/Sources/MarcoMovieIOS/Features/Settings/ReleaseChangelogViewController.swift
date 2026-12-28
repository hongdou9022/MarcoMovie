// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Structured High-Contrast Release Changelog Subpage (iOS 14.0+ & iPadOS Adaptive)

import MarcoIOSCore
import UIKit

/// Dedicated pushed subpage rendering full release notes with calibrated Light/Dark WCAG AAA/AA
/// contrast, hanging-indent feature cards, inline code chips, flow-wrapping metadata pills,
/// and structured SHA-256 asset verification cards.
public final class ReleaseChangelogViewController: UIViewController {
    // MARK: - Calibrated Light / Dark Palette (>= 5.8:1 Small Pills, > 8:1 Meta, > 13:1 Body, > 16:1 Heading)

    fileprivate enum Palette {
        static let headingInk = MarcoColors.dynamic(
            light: UIColor(red: 0.067, green: 0.075, blue: 0.102, alpha: 1.0),
            dark: UIColor(red: 0.961, green: 0.969, blue: 0.988, alpha: 1.0)
        )
        static let bodyInk = MarcoColors.dynamic(
            light: UIColor(red: 0.141, green: 0.161, blue: 0.212, alpha: 1.0),
            dark: UIColor(red: 0.863, green: 0.890, blue: 0.949, alpha: 1.0)
        )
        static let metaInk = MarcoColors.dynamic(
            light: UIColor(red: 0.275, green: 0.306, blue: 0.380, alpha: 1.0),
            dark: UIColor(red: 0.651, green: 0.694, blue: 0.780, alpha: 1.0)
        )
        static let nestedCardSurface = MarcoColors.dynamic(
            light: UIColor(red: 0.961, green: 0.969, blue: 0.988, alpha: 1.0),
            dark: UIColor(red: 0.110, green: 0.122, blue: 0.169, alpha: 1.0)
        )
        static let digestBoxSurface = MarcoColors.dynamic(
            light: UIColor(red: 0.929, green: 0.945, blue: 0.976, alpha: 1.0),
            dark: UIColor(red: 0.071, green: 0.082, blue: 0.118, alpha: 1.0)
        )
        static let codeInk = MarcoColors.dynamic(
            light: UIColor(red: 0.039, green: 0.286, blue: 0.612, alpha: 1.0),
            dark: UIColor(red: 0.580, green: 0.800, blue: 1.000, alpha: 1.0)
        )
        static let codeFill = MarcoColors.dynamic(
            light: UIColor(red: 0.000, green: 0.443, blue: 0.890, alpha: 0.10),
            dark: UIColor(red: 0.369, green: 0.659, blue: 1.000, alpha: 0.17)
        )
        static let linkInk = MarcoColors.dynamic(
            light: UIColor(red: 0.000, green: 0.302, blue: 0.651, alpha: 1.0),
            dark: UIColor(red: 0.482, green: 0.745, blue: 1.000, alpha: 1.0)
        )
        static let pillSuccess = MarcoColors.dynamic(
            light: UIColor(red: 0.047, green: 0.400, blue: 0.161, alpha: 1.0),
            dark: UIColor(red: 0.255, green: 0.855, blue: 0.463, alpha: 1.0)
        )

        static func sectionAccent(for kind: AppUpdateService.ReleaseChangelogDocument.SectionKind) -> UIColor {
            switch kind {
            case .highlights:
                return MarcoColors.dynamic(
                    light: UIColor(red: 0.000, green: 0.322, blue: 0.686, alpha: 1.0),
                    dark: UIColor(red: 0.400, green: 0.690, blue: 1.000, alpha: 1.0)
                )
            case .packages:
                return MarcoColors.dynamic(
                    light: UIColor(red: 0.039, green: 0.396, blue: 0.239, alpha: 1.0),
                    dark: UIColor(red: 0.275, green: 0.847, blue: 0.557, alpha: 1.0)
                )
            case .verification:
                return MarcoColors.dynamic(
                    light: UIColor(red: 0.251, green: 0.212, blue: 0.710, alpha: 1.0),
                    dark: UIColor(red: 0.659, green: 0.631, blue: 1.000, alpha: 1.0)
                )
            case .checksums:
                return MarcoColors.dynamic(
                    light: UIColor(red: 0.482, green: 0.286, blue: 0.000, alpha: 1.0),
                    dark: UIColor(red: 0.965, green: 0.745, blue: 0.302, alpha: 1.0)
                )
            case .general:
                return MarcoColors.dynamic(
                    light: UIColor(red: 0.114, green: 0.290, blue: 0.557, alpha: 1.0),
                    dark: UIColor(red: 0.541, green: 0.737, blue: 0.969, alpha: 1.0)
                )
            }
        }

        static func sectionSymbol(for kind: AppUpdateService.ReleaseChangelogDocument.SectionKind) -> String {
            switch kind {
            case .highlights:
                return "sparkles"
            case .packages:
                return "arrow.down.app.fill"
            case .verification:
                return "checkmark.shield.fill"
            case .checksums:
                return "lock.shield.fill"
            case .general:
                return "doc.text.fill"
            }
        }
    }

    // MARK: - Properties

    public let release: AppUpdateRelease
    public let currentVersion: String
    public let currentBuild: Int
    public let relation: UpdateVersionRelation?
    public let document: AppUpdateService.ReleaseChangelogDocument

    private let scrollView = UIScrollView()
    private let contentStack = UIStackView()
    private var leadingMarginConstraint: NSLayoutConstraint?
    private var trailingMarginConstraint: NSLayoutConstraint?
    private var fillWidthConstraint: NSLayoutConstraint?
    private var copyFeedbackResetWorkItem: DispatchWorkItem?

    // MARK: - Init & Deinit

    public init(
        release: AppUpdateRelease,
        currentVersion: String,
        currentBuild: Int,
        relation: UpdateVersionRelation? = nil
    ) {
        self.release = release
        self.currentVersion = currentVersion
        self.currentBuild = currentBuild
        self.relation = relation
        let cleanVer = release.version.hasPrefix("v") ? String(release.version.dropFirst()) : release.version
        let fallbackHeadline = release.buildNumber > 0
            ? "Marco Movie v\(cleanVer)（构建号 \(release.buildNumber)）"
            : "Marco Movie v\(cleanVer)"
        self.document = AppUpdateService.parseChangelogDocument(
            release.releaseNotes,
            fallbackTitle: fallbackHeadline,
            fallbackPublishedAt: release.publishedAt
        )
        super.init(nibName: nil, bundle: nil)
        self.title = "版本更新日志"
    }

    @available(*, unavailable)
    public required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        copyFeedbackResetWorkItem?.cancel()
    }

    // MARK: - Lifecycle

    public override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = MarcoColors.canvasBackground
        view.accessibilityIdentifier = "marco.settings.changelog.page"
        navigationItem.largeTitleDisplayMode = .never
        installCopyBarButton(copied: false)
        setupScrollHierarchy()
        rebuildDocumentViews()
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        guard isViewLoaded else { return }
        updateResponsiveMargins()
        if previousTraitCollection?.hasDifferentColorAppearance(comparedTo: traitCollection) == true
            || previousTraitCollection?.preferredContentSizeCategory != traitCollection.preferredContentSizeCategory
            || previousTraitCollection?.horizontalSizeClass != traitCollection.horizontalSizeClass
        {
            rebuildDocumentViews()
        }
    }

    public func installModalDismissButtonIfNeeded() {
        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title: "完成",
            style: .done,
            target: self,
            action: #selector(handleDismissModalTapped)
        )
    }

    @objc private func handleDismissModalTapped() {
        dismiss(animated: true)
    }

    // MARK: - Navigation Bar Copy Action

    private func installCopyBarButton(copied: Bool) {
        let symbol = copied ? "checkmark" : "doc.on.doc"
        let item = UIBarButtonItem(
            image: MarcoSymbols.image(symbol, pointSize: 14.5, weight: .semibold),
            style: .plain,
            target: self,
            action: #selector(handleCopyAllTapped)
        )
        item.tintColor = copied ? Palette.pillSuccess : MarcoColors.accentTint
        item.accessibilityLabel = copied ? "已复制更新日志" : "复制完整更新日志"
        item.accessibilityIdentifier = "marco.settings.changelog.copy_all"
        navigationItem.rightBarButtonItem = item
    }

    @objc private func handleCopyAllTapped() {
        MarcoHaptics.selection()
        UIPasteboard.general.string = document.plainTextForCopy
        installCopyBarButton(copied: true)
        copyFeedbackResetWorkItem?.cancel()
        let resetItem = DispatchWorkItem { [weak self] in
            self?.installCopyBarButton(copied: false)
        }
        copyFeedbackResetWorkItem = resetItem
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.6, execute: resetItem)
    }

    // MARK: - Scroll & Adaptive Readable Column Setup

    private func setupScrollHierarchy() {
        scrollView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.alwaysBounceVertical = true
        scrollView.showsVerticalScrollIndicator = true
        scrollView.backgroundColor = .clear
        scrollView.accessibilityIdentifier = "marco.settings.changelog.scroll"
        view.addSubview(scrollView)

        contentStack.translatesAutoresizingMaskIntoConstraints = false
        contentStack.axis = .vertical
        contentStack.alignment = .fill
        contentStack.spacing = 14
        scrollView.addSubview(contentStack)

        let margin = MarcoSpacing.horizontalMargin(for: traitCollection)
        let lead = contentStack.leadingAnchor.constraint(
            greaterThanOrEqualTo: scrollView.contentLayoutGuide.leadingAnchor,
            constant: margin
        )
        let trail = contentStack.trailingAnchor.constraint(
            lessThanOrEqualTo: scrollView.contentLayoutGuide.trailingAnchor,
            constant: -margin
        )
        let fillWidth = contentStack.widthAnchor.constraint(
            equalTo: scrollView.contentLayoutGuide.widthAnchor,
            constant: -(margin * 2)
        )
        fillWidth.priority = .defaultHigh

        leadingMarginConstraint = lead
        trailingMarginConstraint = trail
        fillWidthConstraint = fillWidth

        let maxReadableWidth = contentStack.widthAnchor.constraint(lessThanOrEqualToConstant: 720)

        NSLayoutConstraint.activate([
            scrollView.topAnchor.constraint(equalTo: view.topAnchor),
            scrollView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scrollView.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            scrollView.contentLayoutGuide.widthAnchor.constraint(equalTo: scrollView.frameLayoutGuide.widthAnchor),

            contentStack.topAnchor.constraint(equalTo: scrollView.contentLayoutGuide.topAnchor, constant: 16),
            contentStack.bottomAnchor.constraint(equalTo: scrollView.contentLayoutGuide.bottomAnchor, constant: -32),
            contentStack.centerXAnchor.constraint(equalTo: scrollView.contentLayoutGuide.centerXAnchor),
            lead,
            trail,
            fillWidth,
            maxReadableWidth,
        ])
    }

    private func updateResponsiveMargins() {
        let margin = MarcoSpacing.horizontalMargin(for: traitCollection)
        leadingMarginConstraint?.constant = margin
        trailingMarginConstraint?.constant = -margin
        fillWidthConstraint?.constant = -(margin * 2)
    }

    // MARK: - Content Construction

    private func rebuildDocumentViews() {
        for arranged in contentStack.arrangedSubviews {
            contentStack.removeArrangedSubview(arranged)
            arranged.removeFromSuperview()
        }

        contentStack.addArrangedSubview(makeHeroHeaderCard())

        for (index, section) in document.sections.enumerated() {
            let sectionCard = makeSectionCard(section, sectionIndex: index)
            contentStack.addArrangedSubview(sectionCard)
        }
    }

    private func makeHeroHeaderCard() -> UIView {
        let card = UIView()
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(18)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))
        card.accessibilityIdentifier = "marco.settings.changelog.hero_card"

        let iconContainer = UIView()
        iconContainer.translatesAutoresizingMaskIntoConstraints = false
        iconContainer.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.14)
        iconContainer.applyContinuousCorners(13, clipsToBounds: true)
        iconContainer.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))

        let iconView = UIImageView()
        iconView.translatesAutoresizingMaskIntoConstraints = false
        if let appIcon = Self.loadBundleAppIcon() {
            iconView.image = appIcon
            iconView.contentMode = .scaleAspectFill
        } else {
            iconView.image = MarcoSymbols.image("film.fill", pointSize: 22, weight: .semibold)?
                .withRenderingMode(.alwaysTemplate)
            iconView.tintColor = MarcoColors.accentTint
            iconView.contentMode = .center
        }
        iconContainer.addSubview(iconView)

        let cleanVer = release.version.hasPrefix("v") ? String(release.version.dropFirst()) : release.version
        let versionLabel = UILabel()
        versionLabel.font = scaledFont(size: 19, weight: .bold, textStyle: .title3, maxSize: 26)
        versionLabel.textColor = Palette.headingInk
        versionLabel.numberOfLines = 2
        versionLabel.text = "Marco Movie v\(cleanVer)"

        let subtitleLabel = UILabel()
        subtitleLabel.font = scaledFont(size: 13, weight: .medium, textStyle: .subheadline, maxSize: 18)
        subtitleLabel.textColor = Palette.metaInk
        subtitleLabel.numberOfLines = 2
        let curClean = currentVersion.hasPrefix("v") ? String(currentVersion.dropFirst()) : currentVersion
        if relation == .updateAvailable {
            subtitleLabel.text = "本机当前 v\(curClean) (\(currentBuild)) → 可升级至 v\(cleanVer)"
        } else {
            subtitleLabel.text = document.headline
        }

        let titleCol = UIStackView(arrangedSubviews: [versionLabel, subtitleLabel])
        titleCol.axis = .vertical
        titleCol.alignment = .leading
        titleCol.spacing = 3

        let topRow = UIStackView(arrangedSubviews: [iconContainer, titleCol])
        topRow.axis = .horizontal
        topRow.alignment = .center
        topRow.spacing = 14

        // Metadata Badges Row (true width-reactive flow wrap)
        var badges: [UIView] = []
        if let relation = relation {
            switch relation {
            case .updateAvailable:
                badges.append(makeMetaPill(text: "发现新版本", tint: Palette.sectionAccent(for: .highlights), symbol: "arrow.down.circle.fill"))
            case .upToDate:
                badges.append(makeMetaPill(text: "当前已安装", tint: Palette.pillSuccess, symbol: "checkmark.seal.fill"))
            case .aheadOfChannel:
                badges.append(makeMetaPill(text: "高于在线通道", tint: Palette.sectionAccent(for: .verification), symbol: "sparkles"))
            }
        }
        if release.buildNumber > 0 {
            badges.append(makeMetaPill(text: "Build \(release.buildNumber)", tint: Palette.metaInk, symbol: "hammer.fill", neutral: true))
        }
        if let dateText = document.publishedDateText, !dateText.isEmpty {
            badges.append(makeMetaPill(text: dateText, tint: Palette.metaInk, symbol: "calendar", neutral: true))
        }
        let isIos14Pkg = release.downloadUrl.hasSuffix("-ios14-unsigned.ipa")
            || (!release.downloadUrl.contains("-ios") && AppUpdateService.prefersIos14CompatPackage())
        let channelText = isIos14Pkg ? "iOS 14.0+ 兼容包" : "iOS 15+ 原生包"
        badges.append(makeMetaPill(text: channelText, tint: Palette.sectionAccent(for: .packages), symbol: nil))

        let badgesFlow = ChangelogBadgeFlowView(badges: badges)

        let stack = UIStackView(arrangedSubviews: [topRow, badgesFlow])
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .fill
        stack.spacing = 13
        card.addSubview(stack)

        NSLayoutConstraint.activate([
            iconContainer.widthAnchor.constraint(equalToConstant: 52),
            iconContainer.heightAnchor.constraint(equalToConstant: 52),
            iconView.topAnchor.constraint(equalTo: iconContainer.topAnchor),
            iconView.leadingAnchor.constraint(equalTo: iconContainer.leadingAnchor),
            iconView.trailingAnchor.constraint(equalTo: iconContainer.trailingAnchor),
            iconView.bottomAnchor.constraint(equalTo: iconContainer.bottomAnchor),

            stack.topAnchor.constraint(equalTo: card.topAnchor, constant: 16),
            stack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 16),
            stack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -16),
            stack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -16),
        ])
        return card
    }

    private func makeMetaPill(text: String, tint: UIColor, symbol: String?, neutral: Bool = false) -> UIView {
        let resolvedTint = tint.resolvedColor(with: traitCollection)
        let pill = UIView()
        if neutral {
            pill.backgroundColor = Palette.nestedCardSurface.resolvedColor(with: traitCollection)
            pill.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))
        } else {
            pill.backgroundColor = resolvedTint.withAlphaComponent(traitCollection.userInterfaceStyle == .dark ? 0.18 : 0.11)
        }
        pill.applyContinuousCorners(8)

        let row = UIStackView()
        row.translatesAutoresizingMaskIntoConstraints = false
        row.axis = .horizontal
        row.alignment = .center
        row.spacing = 4.5

        if let symbol = symbol,
           let img = MarcoSymbols.image(symbol, pointSize: 10.5, weight: .semibold, hierarchicalColor: resolvedTint)
        {
            let iv = UIImageView(image: img)
            iv.tintColor = resolvedTint
            iv.contentMode = .scaleAspectFit
            iv.setContentHuggingPriority(.required, for: .horizontal)
            iv.setContentCompressionResistancePriority(.required, for: .horizontal)
            row.addArrangedSubview(iv)
        }

        let label = UILabel()
        label.font = MarcoTypography.monospacedDigits(size: 11.5, weight: .semibold, textStyle: .caption1)
        label.textColor = neutral ? Palette.metaInk : resolvedTint
        label.text = text
        label.numberOfLines = 1
        label.adjustsFontSizeToFitWidth = true
        label.minimumScaleFactor = 0.82
        label.setContentHuggingPriority(.defaultHigh, for: .horizontal)
        label.setContentCompressionResistancePriority(.defaultHigh, for: .horizontal)
        row.addArrangedSubview(label)

        pill.addSubview(row)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: pill.topAnchor, constant: 4.5),
            row.leadingAnchor.constraint(equalTo: pill.leadingAnchor, constant: 8.5),
            row.trailingAnchor.constraint(equalTo: pill.trailingAnchor, constant: -8.5),
            row.bottomAnchor.constraint(equalTo: pill.bottomAnchor, constant: -4.5),
        ])
        return pill
    }

    private func makeSectionCard(
        _ section: AppUpdateService.ReleaseChangelogDocument.Section,
        sectionIndex: Int
    ) -> UIView {
        let card = UIView()
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(18)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))
        card.accessibilityIdentifier = "marco.settings.changelog.section_\(sectionIndex)"

        let accent = Palette.sectionAccent(for: section.kind).resolvedColor(with: traitCollection)

        // Section Header Row
        let badgeWrap = UIView()
        badgeWrap.translatesAutoresizingMaskIntoConstraints = false
        badgeWrap.backgroundColor = accent.withAlphaComponent(traitCollection.userInterfaceStyle == .dark ? 0.18 : 0.11)
        badgeWrap.applyContinuousCorners(8)

        let badgeIcon = UIImageView(
            image: MarcoSymbols.image(
                Palette.sectionSymbol(for: section.kind),
                pointSize: 13.5,
                weight: .semibold,
                hierarchicalColor: accent
            )
        )
        badgeIcon.translatesAutoresizingMaskIntoConstraints = false
        badgeIcon.tintColor = accent
        badgeIcon.contentMode = .scaleAspectFit
        badgeWrap.addSubview(badgeIcon)

        let sectionTitleLabel = UILabel()
        sectionTitleLabel.font = scaledFont(size: 16.5, weight: .bold, textStyle: .headline, maxSize: 23)
        sectionTitleLabel.textColor = Palette.headingInk
        sectionTitleLabel.numberOfLines = 2
        sectionTitleLabel.text = section.title

        let headerRow = UIStackView(arrangedSubviews: [badgeWrap, sectionTitleLabel])
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 10

        let divider = UIView()
        divider.translatesAutoresizingMaskIntoConstraints = false
        divider.backgroundColor = MarcoColors.separator
        divider.heightAnchor.constraint(equalToConstant: 1.0 / max(UIScreen.main.scale, 1.0)).isActive = true

        let bodyStack = UIStackView()
        bodyStack.axis = .vertical
        bodyStack.alignment = .fill
        bodyStack.spacing = 12

        for block in section.blocks {
            switch block {
            case let .featureList(items):
                for (itemIdx, item) in items.enumerated() {
                    bodyStack.addArrangedSubview(makeFeatureItemCard(item, index: itemIdx + 1, accent: accent))
                }
            case let .bulletList(items):
                let listStack = UIStackView()
                listStack.axis = .vertical
                listStack.alignment = .fill
                listStack.spacing = 9
                for runs in items {
                    let row = makeHangingBulletRow(runs: runs, dotColor: accent, fontSize: 14.2, lineSpacing: 5.2)
                    listStack.addArrangedSubview(wrapWithExternalLinkIfPresent(row, runs: runs))
                }
                bodyStack.addArrangedSubview(listStack)
            case let .paragraph(runs):
                let label = UILabel()
                label.numberOfLines = 0
                label.attributedText = buildAttributedText(
                    runs: runs,
                    baseSize: 14.2,
                    baseWeight: .regular,
                    baseColor: Palette.bodyInk,
                    lineSpacing: 5.5
                )
                bodyStack.addArrangedSubview(wrapWithExternalLinkIfPresent(label, runs: runs))
            case let .callout(runs):
                let callout = makeCalloutBox(runs: runs, accent: accent)
                bodyStack.addArrangedSubview(wrapWithExternalLinkIfPresent(callout, runs: runs))
            case let .codeBlock(code):
                bodyStack.addArrangedSubview(makeCodeBlockView(code: code))
            case let .table(_, rows):
                for row in rows where !row.cells.isEmpty {
                    bodyStack.addArrangedSubview(makeTableAssetCard(row: row, accent: accent))
                }
            }
        }

        let cardStack = UIStackView(arrangedSubviews: [headerRow, divider, bodyStack])
        cardStack.translatesAutoresizingMaskIntoConstraints = false
        cardStack.axis = .vertical
        cardStack.alignment = .fill
        cardStack.spacing = 13
        card.addSubview(cardStack)

        NSLayoutConstraint.activate([
            badgeWrap.widthAnchor.constraint(equalToConstant: 28),
            badgeWrap.heightAnchor.constraint(equalToConstant: 28),
            badgeIcon.centerXAnchor.constraint(equalTo: badgeWrap.centerXAnchor),
            badgeIcon.centerYAnchor.constraint(equalTo: badgeWrap.centerYAnchor),

            cardStack.topAnchor.constraint(equalTo: card.topAnchor, constant: 16),
            cardStack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 16),
            cardStack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -16),
            cardStack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -16),
        ])
        return card
    }

    private func makeFeatureItemCard(
        _ item: AppUpdateService.ReleaseChangelogDocument.FeatureItem,
        index: Int,
        accent: UIColor
    ) -> UIView {
        let box = UIView()
        box.backgroundColor = Palette.nestedCardSurface
        box.applyContinuousCorners(13)
        box.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))

        let indexBadge = UILabel()
        indexBadge.translatesAutoresizingMaskIntoConstraints = false
        indexBadge.font = MarcoTypography.monospacedDigits(size: 11.5, weight: .bold, textStyle: .caption1)
        indexBadge.textColor = accent
        indexBadge.textAlignment = .center
        indexBadge.backgroundColor = accent.withAlphaComponent(traitCollection.userInterfaceStyle == .dark ? 0.19 : 0.11)
        indexBadge.applyContinuousCorners(6, clipsToBounds: true)
        indexBadge.text = String(format: "%02d", index)
        indexBadge.setContentHuggingPriority(.required, for: .horizontal)
        indexBadge.setContentCompressionResistancePriority(.required, for: .horizontal)

        let titleLabel = UILabel()
        titleLabel.numberOfLines = 0
        titleLabel.attributedText = buildAttributedText(
            runs: item.titleRuns,
            baseSize: 15.2,
            baseWeight: .semibold,
            baseColor: Palette.headingInk,
            lineSpacing: 4.2
        )

        let titleRow = UIStackView(arrangedSubviews: [indexBadge, titleLabel])
        titleRow.axis = .horizontal
        titleRow.alignment = .top
        titleRow.spacing = 9

        let innerStack = UIStackView(arrangedSubviews: [titleRow])
        innerStack.translatesAutoresizingMaskIntoConstraints = false
        innerStack.axis = .vertical
        innerStack.alignment = .fill
        innerStack.spacing = 9

        if !item.summaryRuns.isEmpty {
            let summaryLabel = UILabel()
            summaryLabel.numberOfLines = 0
            summaryLabel.attributedText = buildAttributedText(
                runs: item.summaryRuns,
                baseSize: 14.0,
                baseWeight: .regular,
                baseColor: Palette.bodyInk,
                lineSpacing: 5.2
            )
            innerStack.addArrangedSubview(wrapWithExternalLinkIfPresent(summaryLabel, runs: item.summaryRuns))
        }

        if !item.details.isEmpty {
            let detailsStack = UIStackView()
            detailsStack.axis = .vertical
            detailsStack.alignment = .fill
            detailsStack.spacing = 7.5
            for subRuns in item.details {
                let row = makeHangingBulletRow(runs: subRuns, dotColor: accent, fontSize: 13.8, lineSpacing: 5.0)
                detailsStack.addArrangedSubview(wrapWithExternalLinkIfPresent(row, runs: subRuns))
            }
            innerStack.addArrangedSubview(detailsStack)
        }

        box.addSubview(innerStack)
        NSLayoutConstraint.activate([
            indexBadge.widthAnchor.constraint(greaterThanOrEqualToConstant: 26),
            indexBadge.heightAnchor.constraint(equalToConstant: 21),

            innerStack.topAnchor.constraint(equalTo: box.topAnchor, constant: 13),
            innerStack.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: 13),
            innerStack.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: -13),
            innerStack.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -13),
        ])
        return box
    }

    private func makeHangingBulletRow(
        runs: [AppUpdateService.ReleaseChangelogDocument.InlineRun],
        dotColor: UIColor,
        fontSize: CGFloat,
        lineSpacing: CGFloat
    ) -> UIView {
        let dotHost = UIView()
        dotHost.translatesAutoresizingMaskIntoConstraints = false

        let dot = UIView()
        dot.translatesAutoresizingMaskIntoConstraints = false
        dot.backgroundColor = dotColor
        dot.applyContinuousCorners(2.75)
        dotHost.addSubview(dot)

        let label = UILabel()
        label.numberOfLines = 0
        label.attributedText = buildAttributedText(
            runs: runs,
            baseSize: fontSize,
            baseWeight: .regular,
            baseColor: Palette.bodyInk,
            lineSpacing: lineSpacing
        )

        let row = UIStackView(arrangedSubviews: [dotHost, label])
        row.axis = .horizontal
        row.alignment = .top
        row.spacing = 6

        NSLayoutConstraint.activate([
            dotHost.widthAnchor.constraint(equalToConstant: 12),
            dotHost.heightAnchor.constraint(equalToConstant: 19),
            dot.widthAnchor.constraint(equalToConstant: 5.5),
            dot.heightAnchor.constraint(equalToConstant: 5.5),
            dot.centerXAnchor.constraint(equalTo: dotHost.centerXAnchor),
            dot.topAnchor.constraint(equalTo: dotHost.topAnchor, constant: 7.2),
        ])
        return row
    }

    private func makeCalloutBox(
        runs: [AppUpdateService.ReleaseChangelogDocument.InlineRun],
        accent: UIColor
    ) -> UIView {
        let container = UIView()
        container.backgroundColor = accent.withAlphaComponent(traitCollection.userInterfaceStyle == .dark ? 0.12 : 0.07)
        container.applyContinuousCorners(11)

        let bar = UIView()
        bar.translatesAutoresizingMaskIntoConstraints = false
        bar.backgroundColor = accent
        bar.applyContinuousCorners(1.75)

        let label = UILabel()
        label.translatesAutoresizingMaskIntoConstraints = false
        label.numberOfLines = 0
        label.attributedText = buildAttributedText(
            runs: runs,
            baseSize: 13.8,
            baseWeight: .regular,
            baseColor: Palette.bodyInk,
            lineSpacing: 5.0
        )

        container.addSubview(bar)
        container.addSubview(label)

        NSLayoutConstraint.activate([
            bar.widthAnchor.constraint(equalToConstant: 3.5),
            bar.topAnchor.constraint(equalTo: container.topAnchor, constant: 10),
            bar.bottomAnchor.constraint(equalTo: container.bottomAnchor, constant: -10),
            bar.leadingAnchor.constraint(equalTo: container.leadingAnchor, constant: 11),

            label.topAnchor.constraint(equalTo: container.topAnchor, constant: 10),
            label.leadingAnchor.constraint(equalTo: bar.trailingAnchor, constant: 10),
            label.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -12),
            label.bottomAnchor.constraint(equalTo: container.bottomAnchor, constant: -10),
        ])
        return container
    }

    private func makeCodeBlockView(code: String) -> UIView {
        let box = UIView()
        box.backgroundColor = Palette.digestBoxSurface
        box.applyContinuousCorners(10)
        box.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))

        let label = UILabel()
        label.translatesAutoresizingMaskIntoConstraints = false
        label.font = UIFontMetrics(forTextStyle: .footnote).scaledFont(
            for: UIFont.monospacedSystemFont(ofSize: 12.2, weight: .regular),
            maximumPointSize: 17
        )
        label.textColor = Palette.bodyInk
        label.numberOfLines = 0
        label.lineBreakMode = .byCharWrapping
        label.text = code
        box.addSubview(label)

        NSLayoutConstraint.activate([
            label.topAnchor.constraint(equalTo: box.topAnchor, constant: 10),
            label.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: 11),
            label.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: -11),
            label.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -10),
        ])
        return box
    }

    private func makeTableAssetCard(
        row: AppUpdateService.ReleaseChangelogDocument.TableRow,
        accent: UIColor
    ) -> UIView {
        let card = UIView()
        card.backgroundColor = Palette.nestedCardSurface
        card.applyContinuousCorners(12)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))

        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .fill
        stack.spacing = 6
        card.addSubview(stack)

        let primaryText = row.cells.first ?? ""
        let fileIcon = UIImageView(
            image: MarcoSymbols.image("arrow.down.doc.fill", pointSize: 13.5, weight: .semibold, hierarchicalColor: accent)
        )
        fileIcon.tintColor = accent
        fileIcon.contentMode = .scaleAspectFit
        fileIcon.setContentHuggingPriority(.required, for: .horizontal)
        fileIcon.setContentCompressionResistancePriority(.required, for: .horizontal)

        let fileLabel = UILabel()
        fileLabel.font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(
            for: UIFont.monospacedSystemFont(ofSize: 13.0, weight: .semibold),
            maximumPointSize: 18
        )
        fileLabel.textColor = Palette.headingInk
        fileLabel.numberOfLines = 0
        fileLabel.lineBreakMode = .byCharWrapping
        fileLabel.text = primaryText

        let fileHeader = UIStackView(arrangedSubviews: [fileIcon, fileLabel])
        fileHeader.axis = .horizontal
        fileHeader.alignment = .top
        fileHeader.spacing = 7
        stack.addArrangedSubview(fileHeader)

        if row.cells.count >= 2 {
            for cellIdx in 1..<row.cells.count {
                let rawCell = row.cells[cellIdx]
                if let sha256 = AppUpdateService.extractSha256HexDigest(rawCell) {
                    stack.addArrangedSubview(makeSha256CopyStrip(digest: sha256))
                } else {
                    let detailText = AppUpdateService.humanizedTableSizeDetail(rawCell)
                    guard !detailText.isEmpty else { continue }
                    let detailLabel = UILabel()
                    let isMetaCol = (cellIdx == 1)
                    detailLabel.font = scaledFont(
                        size: 12.6,
                        weight: isMetaCol ? .medium : .regular,
                        textStyle: .footnote,
                        maxSize: 17
                    )
                    detailLabel.textColor = isMetaCol ? Palette.metaInk : Palette.bodyInk
                    detailLabel.numberOfLines = 0
                    detailLabel.text = detailText
                    stack.addArrangedSubview(detailLabel)
                }
            }
        }

        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: card.topAnchor, constant: 12),
            stack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 12),
            stack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -12),
            stack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -12),
        ])
        return card
    }

    private func makeSha256CopyStrip(digest: String) -> UIView {
        let box = UIView()
        box.backgroundColor = Palette.digestBoxSurface
        box.applyContinuousCorners(9)
        box.applyHairlineBorder(color: MarcoColors.hairlineBorder.resolvedColor(with: traitCollection))

        let tagLabel = UILabel()
        tagLabel.font = UIFont.monospacedSystemFont(ofSize: 10.5, weight: .bold)
        tagLabel.textColor = Palette.metaInk
        tagLabel.text = "SHA-256"

        let copyPill = ChangelogMiniCopyControl(digest: digest)
        copyPill.accessibilityIdentifier = "marco.settings.changelog.copy_sha256"

        let topBar = UIStackView(arrangedSubviews: [tagLabel, UIView(), copyPill])
        topBar.axis = .horizontal
        topBar.alignment = .center

        let hashLabel = UILabel()
        hashLabel.font = UIFontMetrics(forTextStyle: .caption2).scaledFont(
            for: UIFont.monospacedSystemFont(ofSize: 11.5, weight: .regular),
            maximumPointSize: 15
        )
        hashLabel.textColor = Palette.bodyInk
        hashLabel.numberOfLines = 0
        hashLabel.lineBreakMode = .byCharWrapping
        hashLabel.text = digest

        let col = UIStackView(arrangedSubviews: [topBar, hashLabel])
        col.translatesAutoresizingMaskIntoConstraints = false
        col.axis = .vertical
        col.spacing = 4
        box.addSubview(col)

        NSLayoutConstraint.activate([
            col.topAnchor.constraint(equalTo: box.topAnchor, constant: 8),
            col.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: 10),
            col.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: -10),
            col.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -8),
        ])
        return box
    }

    private func wrapWithExternalLinkIfPresent(
        _ contentView: UIView,
        runs: [AppUpdateService.ReleaseChangelogDocument.InlineRun]
    ) -> UIView {
        for run in runs {
            if case let .link(_, rawUrl, _, _) = run,
               let parsed = URL(string: rawUrl),
               parsed.scheme?.lowercased() == "https",
               parsed.host != nil
            {
                return ChangelogExternalLinkControl(content: contentView, url: parsed)
            }
        }
        return contentView
    }

    // MARK: - Inline Attributed String Renderer

    private func buildAttributedText(
        runs: [AppUpdateService.ReleaseChangelogDocument.InlineRun],
        baseSize: CGFloat,
        baseWeight: UIFont.Weight,
        baseColor: UIColor,
        lineSpacing: CGFloat
    ) -> NSAttributedString {
        let resolvedBaseColor = baseColor.resolvedColor(with: traitCollection)
        let resolvedHeadingColor = Palette.headingInk.resolvedColor(with: traitCollection)
        let resolvedCodeInk = Palette.codeInk.resolvedColor(with: traitCollection)
        let resolvedCodeFill = Palette.codeFill.resolvedColor(with: traitCollection)
        let resolvedLinkInk = Palette.linkInk.resolvedColor(with: traitCollection)

        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = lineSpacing
        paragraph.lineBreakMode = .byWordWrapping

        let regularFont = scaledFont(size: baseSize, weight: baseWeight, textStyle: .body, maxSize: baseSize + 6)
        let boldWeight: UIFont.Weight = baseWeight == .semibold || baseWeight == .bold ? .bold : .semibold
        let boldFont = scaledFont(size: baseSize, weight: boldWeight, textStyle: .body, maxSize: baseSize + 6)

        let result = NSMutableAttributedString()
        for run in runs {
            switch run {
            case let .text(text, isBold):
                let attrs: [NSAttributedString.Key: Any] = [
                    .font: isBold ? boldFont : regularFont,
                    .foregroundColor: isBold ? resolvedHeadingColor : resolvedBaseColor,
                    .paragraphStyle: paragraph,
                ]
                result.append(NSAttributedString(string: text, attributes: attrs))

            case let .code(codeText, isBold):
                let monoBase = UIFont.monospacedSystemFont(
                    ofSize: max(12.0, baseSize - 1.0),
                    weight: isBold ? .semibold : .medium
                )
                let monoFont = UIFontMetrics(forTextStyle: .callout).scaledFont(
                    for: monoBase,
                    maximumPointSize: baseSize + 5
                )
                let attrs: [NSAttributedString.Key: Any] = [
                    .font: monoFont,
                    .foregroundColor: resolvedCodeInk,
                    .backgroundColor: resolvedCodeFill,
                    .paragraphStyle: paragraph,
                ]
                result.append(NSAttributedString(string: "\u{200A}\(codeText)\u{200A}", attributes: attrs))

            case let .link(label, _, isCode, isBold):
                if isCode {
                    let monoBase = UIFont.monospacedSystemFont(
                        ofSize: max(12.0, baseSize - 1.0),
                        weight: .semibold
                    )
                    let monoFont = UIFontMetrics(forTextStyle: .callout).scaledFont(
                        for: monoBase,
                        maximumPointSize: baseSize + 5
                    )
                    let attrs: [NSAttributedString.Key: Any] = [
                        .font: monoFont,
                        .foregroundColor: resolvedLinkInk,
                        .backgroundColor: resolvedCodeFill,
                        .paragraphStyle: paragraph,
                    ]
                    result.append(NSAttributedString(string: "\u{200A}\(label) ↗\u{200A}", attributes: attrs))
                } else {
                    let attrs: [NSAttributedString.Key: Any] = [
                        .font: isBold ? boldFont : scaledFont(size: baseSize, weight: .medium, textStyle: .body, maxSize: baseSize + 6),
                        .foregroundColor: resolvedLinkInk,
                        .paragraphStyle: paragraph,
                    ]
                    result.append(NSAttributedString(string: "\(label) ↗", attributes: attrs))
                }
            }
        }
        return result
    }

    private func scaledFont(
        size: CGFloat,
        weight: UIFont.Weight,
        textStyle: UIFont.TextStyle,
        maxSize: CGFloat
    ) -> UIFont {
        let base = UIFont.systemFont(ofSize: size, weight: weight)
        return UIFontMetrics(forTextStyle: textStyle).scaledFont(for: base, maximumPointSize: maxSize)
    }

    private static func loadBundleAppIcon() -> UIImage? {
        if let icons = Bundle.main.infoDictionary?["CFBundleIcons"] as? [String: Any],
           let primary = icons["CFBundlePrimaryIcon"] as? [String: Any],
           let files = primary["CFBundleIconFiles"] as? [String],
           let name = files.last,
           let img = UIImage(named: name)
        {
            return img
        }
        return UIImage(named: "AppIcon")
    }

    // MARK: - Testing Introspection Hooks

    public var renderedSectionTitlesForTesting: [String] {
        document.sections.map(\.title)
    }

    public var allRenderedVisibleTextsForTesting: [String] {
        var collected: [String] = []
        func walk(_ v: UIView) {
            guard !v.isHidden, v.alpha > 0.01 else { return }
            if let lbl = v as? UILabel {
                if let attr = lbl.attributedText?.string, !attr.isEmpty {
                    collected.append(attr)
                } else if let plain = lbl.text, !plain.isEmpty {
                    collected.append(plain)
                }
            }
            for sub in v.subviews {
                walk(sub)
            }
        }
        walk(contentStack)
        return collected
    }

    public var primaryBodyInkResolvedForTesting: UIColor {
        Palette.bodyInk.resolvedColor(with: traitCollection)
    }

    public var primaryHeadingInkResolvedForTesting: UIColor {
        Palette.headingInk.resolvedColor(with: traitCollection)
    }

    public var cardSurfaceResolvedForTesting: UIColor {
        MarcoColors.cardSurface.resolvedColor(with: traitCollection)
    }

    public func triggerCopyFullTextForTesting() {
        handleCopyAllTapped()
    }
}

// MARK: - Width-Reactive Flow Layout Container for Metadata Badges

private final class ChangelogBadgeFlowView: UIView {
    private let badges: [UIView]
    private let horizontalSpacing: CGFloat = 7
    private let verticalSpacing: CGFloat = 6
    private var lastLayoutWidth: CGFloat = -1
    private var computedHeight: CGFloat = 28

    init(badges: [UIView]) {
        self.badges = badges
        super.init(frame: .zero)
        for badge in badges {
            addSubview(badge)
        }
        setContentHuggingPriority(.required, for: .vertical)
        setContentCompressionResistancePriority(.required, for: .vertical)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override var intrinsicContentSize: CGSize {
        CGSize(width: UIView.noIntrinsicMetric, height: max(24, ceil(computedHeight)))
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let maxWidth = bounds.width
        guard maxWidth > 10 else { return }

        var cursorX: CGFloat = 0
        var cursorY: CGFloat = 0
        var currentRowHeight: CGFloat = 0

        for badge in badges {
            let natural = badge.systemLayoutSizeFitting(UIView.layoutFittingCompressedSize)
            let w = min(ceil(natural.width), maxWidth)
            let h = max(22, ceil(natural.height))

            if cursorX > 0 && (cursorX + w) > maxWidth {
                cursorX = 0
                cursorY += currentRowHeight + verticalSpacing
                currentRowHeight = 0
            }
            badge.frame = CGRect(x: cursorX, y: cursorY, width: w, height: h)
            cursorX += w + horizontalSpacing
            currentRowHeight = max(currentRowHeight, h)
        }

        let totalHeight = cursorY + currentRowHeight
        if abs(totalHeight - computedHeight) > 0.5 || abs(maxWidth - lastLayoutWidth) > 0.5 {
            computedHeight = totalHeight
            lastLayoutWidth = maxWidth
            invalidateIntrinsicContentSize()
        }
    }
}

// MARK: - Interactive Wrapper for Rows Containing HTTPS External Links

private final class ChangelogExternalLinkControl: UIControl {
    private let targetUrl: URL

    init(content: UIView, url: URL) {
        self.targetUrl = url
        super.init(frame: .zero)
        content.translatesAutoresizingMaskIntoConstraints = false
        content.isUserInteractionEnabled = false
        addSubview(content)
        NSLayoutConstraint.activate([
            content.topAnchor.constraint(equalTo: topAnchor),
            content.leadingAnchor.constraint(equalTo: leadingAnchor),
            content.trailingAnchor.constraint(equalTo: trailingAnchor),
            content.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
        addTarget(self, action: #selector(handleTap), for: .touchUpInside)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    @objc private func handleTap() {
        MarcoHaptics.selection()
        UIApplication.shared.open(targetUrl, options: [:], completionHandler: nil)
    }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: 0.12) {
                self.alpha = self.isHighlighted ? 0.70 : 1.0
            }
        }
    }
}

// MARK: - Mini Copy Pill Control for SHA-256 Digest Rows

private final class ChangelogMiniCopyControl: UIControl {
    private let digest: String
    private let label = UILabel()
    private var resetWorkItem: DispatchWorkItem?

    init(digest: String) {
        self.digest = digest
        super.init(frame: .zero)
        translatesAutoresizingMaskIntoConstraints = false
        backgroundColor = ReleaseChangelogViewController.Palette.linkInk.withAlphaComponent(0.12)
        applyContinuousCorners(6)

        label.translatesAutoresizingMaskIntoConstraints = false
        label.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
        label.textColor = ReleaseChangelogViewController.Palette.linkInk
        label.text = "复制校验值"
        label.isUserInteractionEnabled = false
        addSubview(label)

        NSLayoutConstraint.activate([
            label.topAnchor.constraint(equalTo: topAnchor, constant: 3),
            label.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 7.5),
            label.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -7.5),
            label.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -3),
        ])

        addTarget(self, action: #selector(handleTap), for: .touchUpInside)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        resetWorkItem?.cancel()
    }

    @objc private func handleTap() {
        MarcoHaptics.selection()
        UIPasteboard.general.string = digest
        label.text = "已复制 ✓"
        label.textColor = ReleaseChangelogViewController.Palette.pillSuccess
        backgroundColor = ReleaseChangelogViewController.Palette.pillSuccess.withAlphaComponent(0.14)

        resetWorkItem?.cancel()
        let item = DispatchWorkItem { [weak self] in
            guard let self = self else { return }
            self.label.text = "复制校验值"
            self.label.textColor = ReleaseChangelogViewController.Palette.linkInk
            self.backgroundColor = ReleaseChangelogViewController.Palette.linkInk.withAlphaComponent(0.12)
        }
        resetWorkItem = item
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5, execute: item)
    }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: 0.12) {
                self.alpha = self.isHighlighted ? 0.72 : 1.0
                self.transform = self.isHighlighted ? CGAffineTransform(scaleX: 0.96, y: 0.96) : .identity
            }
        }
    }
}
