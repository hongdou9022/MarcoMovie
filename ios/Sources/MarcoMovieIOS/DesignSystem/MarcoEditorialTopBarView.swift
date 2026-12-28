// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Android-Aligned Persistent Editorial Top Bar for Dynamic Pill Mode

import MarcoIOSCore
import UIKit

/// Descriptor for a single segment inside the unified frosted top-right action capsule on
/// Live (`直播`) and Library (`我的`) when Dynamic Pill mode is active.
public struct MarcoEditorialTopAction: Sendable {
    public let id: String
    public let title: String
    public let symbolName: String
    public let accentHighlight: Bool
    public let onTap: @MainActor () -> Void

    public init(
        id: String,
        title: String,
        symbolName: String,
        accentHighlight: Bool = false,
        onTap: @escaping @MainActor () -> Void
    ) {
        self.id = id
        self.title = title
        self.symbolName = symbolName
        self.accentHighlight = accentHighlight
        self.onTap = onTap
    }
}

/// Persistent editorial top bar mounted on compact/bottom-dock devices when `IosBottomDockStyle.dynamicPill`
/// is active — faithfully matching Android's `MobileEditorialChrome.PersistentTopBarView` in pure UIKit:
///
/// - **Left**: Editorial 3-module tab strip (`发现 · 直播 · 我的`) with spring-gliding rounded underline
///   indicator + optional compact violet `隐私` exit chip when Privacy Space is unlocked.
/// - **Right (Home)**: Borderless official `BrandHorizontalDark` / `BrandHorizontalLight` wordmark
///   (tap opens consolidated Source / Depot / Config hub; long-press enters/exits Privacy Space).
/// - **Right (Live / Library)**: Unified frosted pill action capsule matching the bottom Dynamic Pill material.
public final class MarcoEditorialTopBarView: UIView {
    public static let contentHeight: CGFloat = 46.0
    public static let primarySections: [AppSection] = [.home, .live, .library]

    private static let tabTitles: [AppSection: String] = [
        .home: "发现",
        .live: "直播",
        .library: "我的",
    ]

    // MARK: - Callbacks

    public var onSelectSection: ((AppSection) -> Void)?
    public var onTapBrandHub: (() -> Void)?
    public var onLongPressBrandHub: (() -> Void)?
    public var onTapExitPrivacy: (() -> Void)?

    // MARK: - Public State

    public private(set) var selectedSection: AppSection = .home
    public private(set) var isOverDarkHero: Bool = true
    public private(set) var isContentScrolled: Bool = false

    // MARK: - Testing Hooks

    public var tabButtonsForTesting: [UIButton] { tabButtons }
    public var brandHubContainerForTesting: UIView { brandHubButton }
    public var usesBorderlessBrandWordmarkForTesting: Bool {
        !brandHubButton.isHidden && brandWordmarkImageView.image != nil
    }

    // MARK: - Subviews

    private let backdropBlurView = UIVisualEffectView(effect: UIBlurEffect(style: .systemChromeMaterial))
    private let backdropScrimGradientLayer = CAGradientLayer()
    private let backdropBlurMaskLayer = CAGradientLayer()
    private let backdropGradientLayer = CAGradientLayer()
    private let contentRow = UIView()

    private let tabsContainer = UIView()
    private var tabButtons: [UIButton] = []
    private let underlineIndicatorView = UIView()
    private let privacyExitButton = UIButton(type: .custom)
    private let privacyGradientLayer = CAGradientLayer()

    private let rightHostView = UIView()
    private let brandHubButton = UIButton(type: .custom)
    private let brandWordmarkImageView = UIImageView()

    private let actionCapsuleView = UIView()
    private let actionCapsuleBlurView = UIVisualEffectView(effect: nil)
    private let actionCapsuleStack = UIStackView()
    private var currentActions: [MarcoEditorialTopAction] = []
    private var actionSegmentButtons: [UIButton] = []
    private var actionDividerViews: [UIView] = []
    private var showsBrandHub: Bool = true

    private var indicatorCenterXConstraint: NSLayoutConstraint?
    private var compactRowConstraints: [NSLayoutConstraint] = []
    private var duoRowConstraints: [NSLayoutConstraint] = []
    private var duoRowCenterYConstraint: NSLayoutConstraint?
    private var duoRowLeadingConstraint: NSLayoutConstraint?
    private var duoRowTrailingConstraint: NSLayoutConstraint?
    private var isDuoHeaderLayoutActive: Bool = false

    public var isDuoHeaderLayoutActiveForTesting: Bool { isDuoHeaderLayoutActive }

    // MARK: - Init

    public override init(frame: CGRect) {
        super.init(frame: frame)
        setupHierarchy()
        applyPolarityAndTypography(animated: false)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            applyPolarityAndTypography(animated: false)
        }
    }

    // MARK: - Hierarchy

    private func setupHierarchy() {
        backgroundColor = .clear
        isOpaque = false
        clipsToBounds = false
        accessibilityIdentifier = "marco.editorial_top_bar"

        // Progressive borderless frosted blur shield (exact same 4-stop feather mask as Classic Home)
        // Extends 32pt below bottomAnchor so there is NEVER a solid block or visible cutoff line.
        backdropBlurView.translatesAutoresizingMaskIntoConstraints = false
        backdropBlurView.isUserInteractionEnabled = false
        backdropBlurView.alpha = 0
        backdropScrimGradientLayer.startPoint = CGPoint(x: 0.5, y: 0.0)
        backdropScrimGradientLayer.endPoint = CGPoint(x: 0.5, y: 1.0)
        backdropScrimGradientLayer.locations = [0.0, 0.52, 0.84, 1.0]
        backdropBlurView.contentView.layer.addSublayer(backdropScrimGradientLayer)

        backdropBlurMaskLayer.startPoint = CGPoint(x: 0.5, y: 0.0)
        backdropBlurMaskLayer.endPoint = CGPoint(x: 0.5, y: 1.0)
        backdropBlurMaskLayer.locations = [0.0, 0.58, 0.85, 1.0]
        backdropBlurMaskLayer.colors = [
            UIColor.white.withAlphaComponent(1.0).cgColor,
            UIColor.white.withAlphaComponent(0.92).cgColor,
            UIColor.white.withAlphaComponent(0.34).cgColor,
            UIColor.white.withAlphaComponent(0.0).cgColor,
        ]
        backdropBlurView.layer.mask = backdropBlurMaskLayer
        addSubview(backdropBlurView)

        backdropGradientLayer.startPoint = CGPoint(x: 0.5, y: 0.0)
        backdropGradientLayer.endPoint = CGPoint(x: 0.5, y: 1.0)
        backdropGradientLayer.locations = [0.0, 0.38, 0.72, 1.0]
        layer.addSublayer(backdropGradientLayer)

        contentRow.translatesAutoresizingMaskIntoConstraints = false
        contentRow.backgroundColor = .clear
        addSubview(contentRow)

        tabsContainer.translatesAutoresizingMaskIntoConstraints = false
        tabsContainer.backgroundColor = .clear
        contentRow.addSubview(tabsContainer)

        var previousButton: UIButton?
        for (idx, section) in Self.primarySections.enumerated() {
            let btn = UIButton(type: .custom)
            btn.translatesAutoresizingMaskIntoConstraints = false
            btn.tag = idx
            btn.setTitle(Self.tabTitles[section] ?? section.title, for: .normal)
            btn.contentEdgeInsets = UIEdgeInsets(top: 6, left: 2, bottom: 10, right: 2)
            btn.accessibilityIdentifier = "marco.editorial_top_bar.tab.\(section.rawValue)"
            btn.accessibilityLabel = Self.tabTitles[section] ?? section.title
            btn.addTarget(self, action: #selector(handleTabTapped(_:)), for: .touchUpInside)
            tabsContainer.addSubview(btn)

            NSLayoutConstraint.activate([
                btn.topAnchor.constraint(equalTo: tabsContainer.topAnchor),
                btn.bottomAnchor.constraint(equalTo: tabsContainer.bottomAnchor),
            ])
            if let prev = previousButton {
                btn.leadingAnchor.constraint(equalTo: prev.trailingAnchor, constant: 15).isActive = true
            } else {
                btn.leadingAnchor.constraint(equalTo: tabsContainer.leadingAnchor).isActive = true
            }
            previousButton = btn
            tabButtons.append(btn)
        }
        if let lastBtn = previousButton {
            lastBtn.trailingAnchor.constraint(equalTo: tabsContainer.trailingAnchor).isActive = true
        }

        underlineIndicatorView.translatesAutoresizingMaskIntoConstraints = false
        underlineIndicatorView.layer.cornerRadius = 1.4
        underlineIndicatorView.isUserInteractionEnabled = false
        tabsContainer.addSubview(underlineIndicatorView)

        let initCenter = underlineIndicatorView.centerXAnchor.constraint(
            equalTo: tabButtons[0].centerXAnchor
        )
        indicatorCenterXConstraint = initCenter
        NSLayoutConstraint.activate([
            underlineIndicatorView.bottomAnchor.constraint(equalTo: tabsContainer.bottomAnchor, constant: -2),
            underlineIndicatorView.widthAnchor.constraint(equalToConstant: 18),
            underlineIndicatorView.heightAnchor.constraint(equalToConstant: 2.8),
            initCenter,
        ])

        // Compact violet Privacy exit pill (only visible when Privacy Space is unlocked)
        privacyExitButton.translatesAutoresizingMaskIntoConstraints = false
        privacyExitButton.isHidden = true
        privacyExitButton.clipsToBounds = true
        privacyExitButton.layer.cornerCurve = .continuous
        privacyExitButton.layer.cornerRadius = 11
        privacyExitButton.layer.borderWidth = 0.6
        privacyExitButton.layer.borderColor = UIColor(red: 0.77, green: 0.71, blue: 0.99, alpha: 0.55).cgColor
        privacyExitButton.setTitle("隐私 · 退出", for: .normal)
        privacyExitButton.titleLabel?.font = UIFont.systemFont(ofSize: 10.5, weight: .bold)
        privacyExitButton.setTitleColor(.white, for: .normal)
        privacyExitButton.contentEdgeInsets = UIEdgeInsets(top: 4, left: 8, bottom: 4, right: 8)
        privacyExitButton.accessibilityIdentifier = "marco.editorial_top_bar.exit_privacy"
        privacyExitButton.addTarget(self, action: #selector(handleExitPrivacyTapped), for: .touchUpInside)

        privacyGradientLayer.colors = [
            UIColor(red: 0.486, green: 0.227, blue: 0.929, alpha: 1.0).cgColor,
            UIColor(red: 0.310, green: 0.275, blue: 0.898, alpha: 1.0).cgColor,
        ]
        privacyGradientLayer.startPoint = CGPoint(x: 0, y: 0.5)
        privacyGradientLayer.endPoint = CGPoint(x: 1, y: 0.5)
        privacyExitButton.layer.insertSublayer(privacyGradientLayer, at: 0)
        contentRow.addSubview(privacyExitButton)

        rightHostView.translatesAutoresizingMaskIntoConstraints = false
        rightHostView.backgroundColor = .clear
        contentRow.addSubview(rightHostView)

        // Borderless official Brand Wordmark trigger (Home right side, zero box/border/arrow)
        brandHubButton.translatesAutoresizingMaskIntoConstraints = false
        brandHubButton.backgroundColor = .clear
        brandHubButton.accessibilityIdentifier = "marco.editorial_top_bar.brand_hub"
        brandHubButton.accessibilityLabel = "Marco Movie 片源与配置"
        brandHubButton.accessibilityHint = "轻点打开片源与配置中心，长按切换隐私空间"
        brandHubButton.addTarget(self, action: #selector(handleBrandHubTapped), for: .touchUpInside)
        let brandLongPress = UILongPressGestureRecognizer(
            target: self,
            action: #selector(handleBrandHubLongPress(_:))
        )
        brandLongPress.minimumPressDuration = 0.45
        brandHubButton.addGestureRecognizer(brandLongPress)
        rightHostView.addSubview(brandHubButton)

        brandWordmarkImageView.translatesAutoresizingMaskIntoConstraints = false
        brandWordmarkImageView.contentMode = .scaleAspectFit
        brandWordmarkImageView.isUserInteractionEnabled = false
        brandHubButton.addSubview(brandWordmarkImageView)

        // Unified frosted right action capsule (Live / Library right side)
        actionCapsuleView.translatesAutoresizingMaskIntoConstraints = false
        actionCapsuleView.clipsToBounds = true
        actionCapsuleView.layer.cornerCurve = .continuous
        actionCapsuleView.layer.cornerRadius = 17
        actionCapsuleView.isHidden = true
        rightHostView.addSubview(actionCapsuleView)

        actionCapsuleBlurView.translatesAutoresizingMaskIntoConstraints = false
        actionCapsuleBlurView.isUserInteractionEnabled = false
        actionCapsuleView.addSubview(actionCapsuleBlurView)

        actionCapsuleStack.translatesAutoresizingMaskIntoConstraints = false
        actionCapsuleStack.axis = .horizontal
        actionCapsuleStack.alignment = .center
        actionCapsuleStack.spacing = 0
        actionCapsuleView.addSubview(actionCapsuleStack)

        let guide = safeAreaLayoutGuide
        let compactTop = contentRow.topAnchor.constraint(equalTo: guide.topAnchor, constant: 2)
        let compactLeading = contentRow.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 16)
        let compactTrailing = contentRow.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -14)
        compactRowConstraints = [compactTop, compactLeading, compactTrailing]

        let duoCY = contentRow.centerYAnchor.constraint(equalTo: topAnchor, constant: 48.0)
        let duoLead = contentRow.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 20.0)
        let duoTrail = contentRow.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -148.0)
        duoRowCenterYConstraint = duoCY
        duoRowLeadingConstraint = duoLead
        duoRowTrailingConstraint = duoTrail
        duoRowConstraints = [duoCY, duoLead, duoTrail]

        NSLayoutConstraint.activate([
            backdropBlurView.topAnchor.constraint(equalTo: topAnchor),
            backdropBlurView.leadingAnchor.constraint(equalTo: leadingAnchor),
            backdropBlurView.trailingAnchor.constraint(equalTo: trailingAnchor),
            backdropBlurView.bottomAnchor.constraint(equalTo: bottomAnchor, constant: 32),

            compactTop,
            compactLeading,
            compactTrailing,
            contentRow.heightAnchor.constraint(equalToConstant: Self.contentHeight),
            contentRow.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -4),

            tabsContainer.leadingAnchor.constraint(equalTo: contentRow.leadingAnchor),
            tabsContainer.centerYAnchor.constraint(equalTo: contentRow.centerYAnchor),

            privacyExitButton.leadingAnchor.constraint(equalTo: tabsContainer.trailingAnchor, constant: 8),
            privacyExitButton.centerYAnchor.constraint(equalTo: contentRow.centerYAnchor),
            privacyExitButton.heightAnchor.constraint(equalToConstant: 22),

            rightHostView.trailingAnchor.constraint(equalTo: contentRow.trailingAnchor),
            rightHostView.centerYAnchor.constraint(equalTo: contentRow.centerYAnchor),
            rightHostView.heightAnchor.constraint(equalToConstant: 36),
            rightHostView.leadingAnchor.constraint(greaterThanOrEqualTo: privacyExitButton.trailingAnchor, constant: 8),

            brandHubButton.topAnchor.constraint(equalTo: rightHostView.topAnchor),
            brandHubButton.bottomAnchor.constraint(equalTo: rightHostView.bottomAnchor),
            brandHubButton.trailingAnchor.constraint(equalTo: rightHostView.trailingAnchor),
            brandHubButton.leadingAnchor.constraint(equalTo: rightHostView.leadingAnchor),

            brandWordmarkImageView.trailingAnchor.constraint(equalTo: brandHubButton.trailingAnchor),
            brandWordmarkImageView.leadingAnchor.constraint(greaterThanOrEqualTo: brandHubButton.leadingAnchor, constant: 4),
            brandWordmarkImageView.centerYAnchor.constraint(equalTo: brandHubButton.centerYAnchor),
            brandWordmarkImageView.heightAnchor.constraint(equalToConstant: 26),
            brandWordmarkImageView.widthAnchor.constraint(lessThanOrEqualToConstant: 136),

            actionCapsuleView.trailingAnchor.constraint(equalTo: rightHostView.trailingAnchor),
            actionCapsuleView.leadingAnchor.constraint(greaterThanOrEqualTo: rightHostView.leadingAnchor),
            actionCapsuleView.centerYAnchor.constraint(equalTo: rightHostView.centerYAnchor),
            actionCapsuleView.heightAnchor.constraint(equalToConstant: 34),

            actionCapsuleBlurView.topAnchor.constraint(equalTo: actionCapsuleView.topAnchor),
            actionCapsuleBlurView.leadingAnchor.constraint(equalTo: actionCapsuleView.leadingAnchor),
            actionCapsuleBlurView.trailingAnchor.constraint(equalTo: actionCapsuleView.trailingAnchor),
            actionCapsuleBlurView.bottomAnchor.constraint(equalTo: actionCapsuleView.bottomAnchor),

            actionCapsuleStack.topAnchor.constraint(equalTo: actionCapsuleView.topAnchor),
            actionCapsuleStack.bottomAnchor.constraint(equalTo: actionCapsuleView.bottomAnchor),
            actionCapsuleStack.leadingAnchor.constraint(equalTo: actionCapsuleView.leadingAnchor, constant: 4),
            actionCapsuleStack.trailingAnchor.constraint(equalTo: actionCapsuleView.trailingAnchor, constant: -4),
        ])

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handlePrivacyChanged),
            name: .marcoPrivacyDidChange,
            object: nil
        )
        refreshPrivacyBadge()
    }

    public override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        backdropBlurMaskLayer.frame = backdropBlurView.bounds
        backdropScrimGradientLayer.frame = backdropBlurView.bounds
        backdropGradientLayer.frame = CGRect(
            x: 0,
            y: 0,
            width: bounds.width,
            height: bounds.height + 40.0
        )
        privacyGradientLayer.frame = privacyExitButton.bounds
        CATransaction.commit()
    }

    // MARK: - Public API

    /// Aligns `contentRow` directly to the hardware status / Wi-Fi / clock axis on iPhone Duo
    /// bottom-dock postures (`.duoInnerPortrait`, `.duoTabletop`), keeping compact iPhones pinned
    /// below `safeAreaLayoutGuide.topAnchor`.
    public func applyDuoHeaderLayout(
        isDuo: Bool,
        rowCenterY: CGFloat = 48.0,
        leadingAvoidance: CGFloat = 20.0,
        trailingAvoidance: CGFloat = 148.0
    ) {
        if isDuo {
            let clampedCY = max(Self.contentHeight * 0.5, rowCenterY)
            let clampedLead = max(16.0, leadingAvoidance)
            let clampedTrail = max(20.0, trailingAvoidance)
            var changed = !isDuoHeaderLayoutActive
            if let cy = duoRowCenterYConstraint, abs(cy.constant - clampedCY) > 0.5 {
                cy.constant = clampedCY
                changed = true
            }
            if let lead = duoRowLeadingConstraint, abs(lead.constant - clampedLead) > 0.5 {
                lead.constant = clampedLead
                changed = true
            }
            if let trail = duoRowTrailingConstraint, abs(trail.constant - (-clampedTrail)) > 0.5 {
                trail.constant = -clampedTrail
                changed = true
            }
            if !isDuoHeaderLayoutActive {
                NSLayoutConstraint.deactivate(compactRowConstraints)
                NSLayoutConstraint.activate(duoRowConstraints)
                isDuoHeaderLayoutActive = true
            }
            if changed {
                setNeedsLayout()
            }
        } else if isDuoHeaderLayoutActive {
            NSLayoutConstraint.deactivate(duoRowConstraints)
            NSLayoutConstraint.activate(compactRowConstraints)
            isDuoHeaderLayoutActive = false
            setNeedsLayout()
        }
    }

    public func setSelectedSection(_ section: AppSection, animated: Bool) {
        let normalized: AppSection = (section == .discover) ? .home : section
        guard let idx = Self.primarySections.firstIndex(of: normalized) else { return }
        selectedSection = normalized

        indicatorCenterXConstraint?.isActive = false
        let nextCenter = underlineIndicatorView.centerXAnchor.constraint(
            equalTo: tabButtons[idx].centerXAnchor
        )
        nextCenter.isActive = true
        indicatorCenterXConstraint = nextCenter

        applyPolarityAndTypography(animated: animated)
        if animated && !UIAccessibility.isReduceMotionEnabled {
            UIView.animate(
                withDuration: 0.30,
                delay: 0,
                usingSpringWithDamping: 0.80,
                initialSpringVelocity: 0.35,
                options: [.allowUserInteraction, .beginFromCurrentState]
            ) {
                self.tabsContainer.layoutIfNeeded()
            }
        } else {
            tabsContainer.layoutIfNeeded()
        }
    }

    public func setRightBrandHub() {
        showsBrandHub = true
        currentActions = []
        brandHubButton.isHidden = false
        actionCapsuleView.isHidden = true
        applyPolarityAndTypography(animated: false)
    }

    public func setRightActions(_ actions: [MarcoEditorialTopAction]) {
        showsBrandHub = false
        currentActions = actions
        brandHubButton.isHidden = true
        actionCapsuleView.isHidden = actions.isEmpty

        for view in actionCapsuleStack.arrangedSubviews {
            actionCapsuleStack.removeArrangedSubview(view)
            view.removeFromSuperview()
        }
        actionSegmentButtons.removeAll()
        actionDividerViews.removeAll()

        let scale = window?.screen.scale ?? UIScreen.main.scale
        let pixel = 1.0 / max(scale, 1.0)

        for (i, spec) in actions.enumerated() {
            if i > 0 {
                let divider = UIView()
                divider.translatesAutoresizingMaskIntoConstraints = false
                NSLayoutConstraint.activate([
                    divider.widthAnchor.constraint(equalToConstant: pixel),
                    divider.heightAnchor.constraint(equalToConstant: 14),
                ])
                actionCapsuleStack.addArrangedSubview(divider)
                actionDividerViews.append(divider)
            }
            let btn = UIButton(type: .system)
            btn.translatesAutoresizingMaskIntoConstraints = false
            btn.tag = i
            btn.accessibilityIdentifier = "marco.editorial_top_bar.action.\(spec.id)"
            btn.accessibilityLabel = spec.title
            btn.titleLabel?.font = UIFont.systemFont(ofSize: 12.0, weight: .semibold)
            btn.setTitle(spec.title.isEmpty ? nil : " \(spec.title)", for: .normal)
            btn.contentEdgeInsets = UIEdgeInsets(top: 0, left: 10, bottom: 0, right: 10)
            btn.heightAnchor.constraint(equalToConstant: 32).isActive = true
            btn.addTarget(self, action: #selector(handleActionSegmentTapped(_:)), for: .touchUpInside)
            actionCapsuleStack.addArrangedSubview(btn)
            actionSegmentButtons.append(btn)
        }
        applyPolarityAndTypography(animated: false)
    }

    public func setOverDarkHero(_ overHero: Bool, animated: Bool = true) {
        guard isOverDarkHero != overHero else { return }
        isOverDarkHero = overHero
        applyPolarityAndTypography(animated: animated)
    }

    public func setContentScrolled(_ scrolled: Bool, animated: Bool = true) {
        guard isContentScrolled != scrolled else { return }
        isContentScrolled = scrolled
        applyPolarityAndTypography(animated: animated)
    }

    public func refreshPrivacyBadge() {
        privacyExitButton.isHidden = !AppStateStore.shared.isPrivacySpaceUnlocked
    }

    // MARK: - Polarity & Styling

    private func applyPolarityAndTypography(animated: Bool) {
        let dark = (traitCollection.userInterfaceStyle == .dark)
        let lightInkOnHero = isOverDarkHero
        let useLightArtwork = lightInkOnHero || dark
        let accent = MarcoColors.accentTint.resolvedColor(with: traitCollection)
        let canvas = MarcoColors.canvasBackground.resolvedColor(with: traitCollection)
        let heroObsidian = UIColor(red: 0.03, green: 0.04, blue: 0.06, alpha: 1.0)

        let activeInk: UIColor = lightInkOnHero ? .white : MarcoColors.primaryText.resolvedColor(with: traitCollection)
        let inactiveInk: UIColor = lightInkOnHero
            ? UIColor.white.withAlphaComponent(0.82)
            : MarcoColors.secondaryText.resolvedColor(with: traitCollection)
        let barColor: UIColor = lightInkOnHero ? .white : accent

        let shouldAnimate = animated && !UIAccessibility.isReduceMotionEnabled
        let targetScrimColors: [CGColor] = lightInkOnHero
            ? [
                heroObsidian.withAlphaComponent(isContentScrolled ? 0.64 : 0.54).cgColor,
                heroObsidian.withAlphaComponent(isContentScrolled ? 0.38 : 0.30).cgColor,
                heroObsidian.withAlphaComponent(isContentScrolled ? 0.14 : 0.08).cgColor,
                heroObsidian.withAlphaComponent(0.0).cgColor,
            ]
            : [
                canvas.withAlphaComponent(dark ? 0.86 : 0.90).cgColor,
                canvas.withAlphaComponent(dark ? 0.62 : 0.72).cgColor,
                canvas.withAlphaComponent(dark ? 0.24 : 0.30).cgColor,
                canvas.withAlphaComponent(0.0).cgColor,
            ]
        let targetTopGradientColors: [CGColor] = lightInkOnHero
            ? [
                UIColor.black.withAlphaComponent(isContentScrolled ? 0.50 : 0.42).cgColor,
                UIColor.black.withAlphaComponent(isContentScrolled ? 0.26 : 0.20).cgColor,
                UIColor.black.withAlphaComponent(isContentScrolled ? 0.08 : 0.05).cgColor,
                UIColor.clear.cgColor,
            ]
            : [
                canvas.withAlphaComponent(dark ? 0.68 : 0.76).cgColor,
                canvas.withAlphaComponent(dark ? 0.44 : 0.52).cgColor,
                canvas.withAlphaComponent(dark ? 0.16 : 0.20).cgColor,
                canvas.withAlphaComponent(0.0).cgColor,
            ]

        // Seamless progressive scrim matching Classic Home's borderless gradient-masked blur (zero solid cutoff line).
        // CRITICAL: Over dark Hero in Light Mode, tint the blur scrim with deep cinema obsidian (NEVER light #F2F2F7 canvas!).
        CATransaction.begin()
        if shouldAnimate {
            CATransaction.setAnimationDuration(0.22)
        } else {
            CATransaction.setDisableActions(true)
        }
        backdropScrimGradientLayer.colors = targetScrimColors
        backdropGradientLayer.colors = targetTopGradientColors
        CATransaction.commit()

        let heroTextShadowOpacity: Float = lightInkOnHero ? 0.48 : 0.0
        let applyColors = {
            for (i, section) in Self.primarySections.enumerated() {
                let isSelected = (section == self.selectedSection)
                let btn = self.tabButtons[i]
                btn.setTitleColor(isSelected ? activeInk : inactiveInk, for: .normal)
                btn.titleLabel?.font = UIFont.systemFont(
                    ofSize: isSelected ? 18.0 : 15.0,
                    weight: isSelected ? .bold : .medium
                )
                btn.layer.shadowColor = UIColor.black.cgColor
                btn.layer.shadowOpacity = heroTextShadowOpacity
                btn.layer.shadowRadius = 3.0
                btn.layer.shadowOffset = CGSize(width: 0, height: 1.0)
            }
            self.underlineIndicatorView.backgroundColor = barColor
            self.brandWordmarkImageView.layer.shadowColor = UIColor.black.cgColor
            self.brandWordmarkImageView.layer.shadowOpacity = lightInkOnHero ? 0.42 : 0.0
            self.brandWordmarkImageView.layer.shadowRadius = 4.0
            self.brandWordmarkImageView.layer.shadowOffset = CGSize(width: 0, height: 1.0)

            let reduceTrans = UIAccessibility.isReduceTransparencyEnabled
            if self.isOverDarkHero {
                // Over full-bleed Hero: gentle progressive gradient blur fading smoothly to the top edge
                // so `发现 · 直播 · 我的` + logo remain unmistakably clear even over bright/detailed posters.
                self.backdropBlurView.effect = reduceTrans ? nil : UIBlurEffect(style: .systemUltraThinMaterialDark)
                self.backdropBlurView.alpha = self.isContentScrolled ? 0.84 : 0.68
            } else {
                // Scrolled off Hero OR Live / Library: soft gradient-masked progressive blur melting smoothly into canvas
                self.backdropBlurView.effect = reduceTrans ? nil : UIBlurEffect(style: dark ? .systemChromeMaterialDark : .systemChromeMaterialLight)
                self.backdropBlurView.alpha = self.isContentScrolled ? 0.96 : 0.88
            }
        }

        if shouldAnimate {
            UIView.animate(withDuration: 0.22, delay: 0, options: [.allowUserInteraction, .beginFromCurrentState], animations: applyColors)
        } else {
            applyColors()
        }

        // Borderless brand wordmark artwork matching current surface luminance
        let assetName = useLightArtwork ? "BrandHorizontalDark" : "BrandHorizontalLight"
        if let lockup = UIImage(named: assetName)?.withRenderingMode(.alwaysOriginal) {
            brandWordmarkImageView.image = lockup
        } else {
            brandWordmarkImageView.image = UIImage(named: "BrandLogoMark")?.withRenderingMode(.alwaysOriginal)
        }

        // Unified frosted right action capsule polarity
        let scale = window?.screen.scale ?? UIScreen.main.scale
        let pixel = 1.0 / max(scale, 1.0)
        actionCapsuleBlurView.effect = UIBlurEffect(
            style: (lightInkOnHero || dark) ? .systemChromeMaterialDark : .systemChromeMaterialLight
        )
        actionCapsuleView.backgroundColor = (lightInkOnHero || dark)
            ? UIColor(red: 0.09, green: 0.11, blue: 0.16, alpha: 0.62)
            : UIColor.white.withAlphaComponent(0.76)
        actionCapsuleView.layer.borderWidth = pixel
        actionCapsuleView.layer.borderColor = (lightInkOnHero || dark)
            ? UIColor.white.withAlphaComponent(0.22).cgColor
            : UIColor.black.withAlphaComponent(0.10).cgColor

        let capsuleInk: UIColor = (lightInkOnHero || dark) ? .white : MarcoColors.primaryText.resolvedColor(with: traitCollection)
        let capsuleAccent: UIColor = (lightInkOnHero || dark)
            ? UIColor(red: 0.49, green: 0.83, blue: 0.99, alpha: 1.0)
            : accent
        let divColor: UIColor = (lightInkOnHero || dark)
            ? UIColor.white.withAlphaComponent(0.18)
            : UIColor.black.withAlphaComponent(0.12)

        for (i, btn) in actionSegmentButtons.enumerated() where i < currentActions.count {
            let spec = currentActions[i]
            let ink = spec.accentHighlight ? capsuleAccent : capsuleInk
            let icon = MarcoSymbols.image(spec.symbolName, pointSize: 13.0, weight: .semibold, hierarchicalColor: ink)
            btn.setImage(icon, for: .normal)
            btn.tintColor = ink
            btn.setTitleColor(ink, for: .normal)
        }
        for div in actionDividerViews {
            div.backgroundColor = divColor
        }
    }

    // MARK: - Actions

    @objc private func handleTabTapped(_ sender: UIButton) {
        let idx = sender.tag
        guard Self.primarySections.indices.contains(idx) else { return }
        let target = Self.primarySections[idx]
        MarcoHaptics.selection()
        setSelectedSection(target, animated: true)
        onSelectSection?(target)
    }

    @objc private func handleBrandHubTapped() {
        MarcoHaptics.selection()
        onTapBrandHub?()
    }

    @objc private func handleBrandHubLongPress(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began else { return }
        MarcoHaptics.medium()
        onLongPressBrandHub?()
    }

    @objc private func handleExitPrivacyTapped() {
        MarcoHaptics.medium()
        onTapExitPrivacy?()
    }

    @objc private func handleActionSegmentTapped(_ sender: UIButton) {
        let idx = sender.tag
        guard currentActions.indices.contains(idx) else { return }
        MarcoHaptics.selection()
        currentActions[idx].onTap()
    }

    @objc private func handlePrivacyChanged() {
        refreshPrivacyBadge()
    }
}

// MARK: - Instant Non-Blocking Brand Hub Popover Menu (Dynamic Pill Top-Right Logo)

public enum MarcoEditorialBrandHubAction: String, CaseIterable {
    case switchSource = "switch_source"
    case switchDepot = "switch_depot"
    case openConfigCenter = "open_config_center"
    case refreshHome = "refresh_home"

    public var title: String {
        switch self {
        case .switchSource: return "切换片源"
        case .switchDepot: return "切换多仓子源"
        case .openConfigCenter: return "网盘与配置中心"
        case .refreshHome: return "刷新首页内容"
        }
    }

    public var symbolName: String {
        switch self {
        case .switchSource: return "rectangle.stack.fill"
        case .switchDepot: return "square.stack.3d.up.fill"
        case .openConfigCenter: return "icloud.fill"
        case .refreshHome: return "arrow.clockwise"
        }
    }

    public var accentColor: UIColor {
        switch self {
        case .switchSource: return MarcoColors.accentTint
        case .switchDepot: return UIColor(red: 0.44, green: 0.54, blue: 0.98, alpha: 1.0)
        case .openConfigCenter: return UIColor(red: 0.16, green: 0.76, blue: 0.58, alpha: 1.0)
        case .refreshHome: return UIColor(red: 0.56, green: 0.62, blue: 0.74, alpha: 1.0)
        }
    }
}

/// Lightweight Liquid Glass floating capsule menu anchored directly below the Dynamic Pill top-right logo.
/// Shares the exact smoked-obsidian / pearlescent-frost glass palette, specular rim, and top highlight
/// of `MarcoDynamicPillDockView`, uses zero full-screen scrim dimming, does NOT occupy `presentedViewController`,
/// and invokes its selected action on the exact same frame (`0ms` blocking delay).
public final class MarcoEditorialBrandHubMenuOverlayView: UIView {
    public static let bubbleCornerRadius: CGFloat = 26.0

    private let backdropButton = UIButton(type: .custom)
    private let cardShadowContainer = UIView()
    private let cardClipView = UIView()
    private let blurView = UIVisualEffectView(effect: nil)
    private let glassGradientLayer = CAGradientLayer()
    private let topHighlightLayer = CAGradientLayer()
    private let rimGradientLayer = CAGradientLayer()
    private let rimMaskLayer = CAShapeLayer()

    private let contentStack = UIStackView()
    private let statusCapsuleView = UIView()
    private let statusDotHaloView = UIView()
    private let statusDotView = UIView()
    private let statusEyebrowLabel = UILabel()
    private let statusSiteLabel = UILabel()
    private let statusCountChipLabel = UILabel()
    private let groupDividerView = UIView()

    private struct RowThemeRefs {
        let row: UIControl
        let orbView: UIView
        let iconView: UIImageView
        let titleLabel: UILabel
        let metaPillView: UIView
        let metaLabel: UILabel
        let isPositiveMeta: Bool
    }
    private var rowButtons: [MarcoEditorialBrandHubAction: UIControl] = [:]
    private var rowThemeRefs: [MarcoEditorialBrandHubAction: RowThemeRefs] = [:]

    private let activeSiteName: String
    private let activeDepotName: String
    private let availableSiteCount: Int
    private let loggedInNetdiskCount: Int
    private let overDarkHero: Bool
    private let isPrivacySpace: Bool
    private let onSelectAction: (MarcoEditorialBrandHubAction) -> Void
    private let onDismissed: () -> Void
    private var isDismissing = false

    public var backdropColorForTesting: UIColor? { backdropButton.backgroundColor }
    public var bubbleCornerRadiusForTesting: CGFloat { cardClipView.layer.cornerRadius }
    public var statusSiteTextForTesting: String { statusSiteLabel.text ?? "" }
    public var hasChevronAccessoriesForTesting: Bool { false }

    public init(
        activeSiteName: String,
        activeDepotName: String = "",
        availableSiteCount: Int = 0,
        loggedInNetdiskCount: Int = 0,
        overDarkHero: Bool = false,
        isPrivacySpace: Bool = false,
        onSelectAction: @escaping (MarcoEditorialBrandHubAction) -> Void,
        onDismissed: @escaping () -> Void
    ) {
        self.activeSiteName = activeSiteName
        self.activeDepotName = activeDepotName
        self.availableSiteCount = availableSiteCount
        self.loggedInNetdiskCount = loggedInNetdiskCount
        self.overDarkHero = overDarkHero
        self.isPrivacySpace = isPrivacySpace
        self.onSelectAction = onSelectAction
        self.onDismissed = onDismissed
        super.init(frame: .zero)
        setup()
        refreshGlassAppearance()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private var effectiveDarkAppearance: Bool {
        overDarkHero || traitCollection.userInterfaceStyle == .dark
    }

    private static func hexColor(_ argb: UInt32) -> UIColor {
        let a = CGFloat((argb >> 24) & 0xFF) / 255.0
        let r = CGFloat((argb >> 16) & 0xFF) / 255.0
        let g = CGFloat((argb >> 8) & 0xFF) / 255.0
        let b = CGFloat(argb & 0xFF) / 255.0
        return UIColor(red: r, green: g, blue: b, alpha: a)
    }

    private func setup() {
        accessibilityIdentifier = "marco.editorial_brand_hub.overlay"
        backgroundColor = .clear

        // Pure transparent tap-outside catcher — never dims or muddies the cinema Hero backdrop.
        backdropButton.translatesAutoresizingMaskIntoConstraints = false
        backdropButton.backgroundColor = .clear
        backdropButton.accessibilityIdentifier = "marco.editorial_brand_hub.backdrop"
        backdropButton.accessibilityLabel = "关闭快捷菜单"
        backdropButton.addTarget(self, action: #selector(handleBackdropTapped), for: .touchUpInside)
        addSubview(backdropButton)

        cardShadowContainer.translatesAutoresizingMaskIntoConstraints = false
        cardShadowContainer.backgroundColor = .clear
        cardShadowContainer.accessibilityIdentifier = "marco.editorial_brand_hub.card"
        addSubview(cardShadowContainer)

        cardClipView.translatesAutoresizingMaskIntoConstraints = false
        cardClipView.applyContinuousCorners(Self.bubbleCornerRadius, clipsToBounds: true)
        cardShadowContainer.addSubview(cardClipView)

        blurView.translatesAutoresizingMaskIntoConstraints = false
        blurView.isUserInteractionEnabled = false
        cardClipView.addSubview(blurView)

        glassGradientLayer.startPoint = CGPoint(x: 0.18, y: 0.0)
        glassGradientLayer.endPoint = CGPoint(x: 0.82, y: 1.0)
        cardClipView.layer.addSublayer(glassGradientLayer)

        topHighlightLayer.startPoint = CGPoint(x: 0.0, y: 0.5)
        topHighlightLayer.endPoint = CGPoint(x: 1.0, y: 0.5)
        topHighlightLayer.locations = [0.0, 0.22, 0.78, 1.0]
        cardClipView.layer.addSublayer(topHighlightLayer)

        contentStack.translatesAutoresizingMaskIntoConstraints = false
        contentStack.axis = .vertical
        contentStack.spacing = 3
        contentStack.isLayoutMarginsRelativeArrangement = true
        contentStack.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 8, leading: 7, bottom: 7, trailing: 7)
        cardClipView.addSubview(contentStack)

        rimGradientLayer.startPoint = CGPoint(x: 0.15, y: 0.0)
        rimGradientLayer.endPoint = CGPoint(x: 0.85, y: 1.0)
        rimMaskLayer.fillColor = UIColor.clear.cgColor
        rimMaskLayer.lineWidth = 1.0
        rimGradientLayer.mask = rimMaskLayer
        cardClipView.layer.addSublayer(rimGradientLayer)

        configureStatusCapsule()
        contentStack.addArrangedSubview(statusCapsuleView)
        contentStack.setCustomSpacing(6, after: statusCapsuleView)

        let primaryActions: [MarcoEditorialBrandHubAction] = [.switchSource, .switchDepot, .openConfigCenter]
        for action in primaryActions {
            let row = makeActionRow(for: action)
            rowButtons[action] = row
            contentStack.addArrangedSubview(row)
        }

        // Delicate inset separator before refresh action
        let dividerWrap = UIView()
        dividerWrap.translatesAutoresizingMaskIntoConstraints = false
        groupDividerView.translatesAutoresizingMaskIntoConstraints = false
        dividerWrap.addSubview(groupDividerView)
        let pixel = 1.0 / max(UIScreen.main.scale, 1.0)
        NSLayoutConstraint.activate([
            dividerWrap.heightAnchor.constraint(equalToConstant: 9),
            groupDividerView.centerYAnchor.constraint(equalTo: dividerWrap.centerYAnchor),
            groupDividerView.leadingAnchor.constraint(equalTo: dividerWrap.leadingAnchor, constant: 12),
            groupDividerView.trailingAnchor.constraint(equalTo: dividerWrap.trailingAnchor, constant: -12),
            groupDividerView.heightAnchor.constraint(equalToConstant: pixel),
        ])
        contentStack.addArrangedSubview(dividerWrap)

        let refreshRow = makeActionRow(for: .refreshHome)
        rowButtons[.refreshHome] = refreshRow
        contentStack.addArrangedSubview(refreshRow)

        NSLayoutConstraint.activate([
            backdropButton.topAnchor.constraint(equalTo: topAnchor),
            backdropButton.leadingAnchor.constraint(equalTo: leadingAnchor),
            backdropButton.trailingAnchor.constraint(equalTo: trailingAnchor),
            backdropButton.bottomAnchor.constraint(equalTo: bottomAnchor),

            cardClipView.topAnchor.constraint(equalTo: cardShadowContainer.topAnchor),
            cardClipView.leadingAnchor.constraint(equalTo: cardShadowContainer.leadingAnchor),
            cardClipView.trailingAnchor.constraint(equalTo: cardShadowContainer.trailingAnchor),
            cardClipView.bottomAnchor.constraint(equalTo: cardShadowContainer.bottomAnchor),

            blurView.topAnchor.constraint(equalTo: cardClipView.topAnchor),
            blurView.leadingAnchor.constraint(equalTo: cardClipView.leadingAnchor),
            blurView.trailingAnchor.constraint(equalTo: cardClipView.trailingAnchor),
            blurView.bottomAnchor.constraint(equalTo: cardClipView.bottomAnchor),

            contentStack.topAnchor.constraint(equalTo: cardClipView.topAnchor),
            contentStack.leadingAnchor.constraint(equalTo: cardClipView.leadingAnchor),
            contentStack.trailingAnchor.constraint(equalTo: cardClipView.trailingAnchor),
            contentStack.bottomAnchor.constraint(equalTo: cardClipView.bottomAnchor),
        ])
    }

    private func configureStatusCapsule() {
        statusCapsuleView.translatesAutoresizingMaskIntoConstraints = false
        statusCapsuleView.applyContinuousCorners(18, clipsToBounds: true)

        statusDotHaloView.translatesAutoresizingMaskIntoConstraints = false
        statusDotHaloView.layer.cornerRadius = 7.5
        statusCapsuleView.addSubview(statusDotHaloView)

        statusDotView.translatesAutoresizingMaskIntoConstraints = false
        statusDotView.layer.cornerRadius = 3.5
        statusCapsuleView.addSubview(statusDotView)

        let textStack = UIStackView()
        textStack.translatesAutoresizingMaskIntoConstraints = false
        textStack.axis = .vertical
        textStack.spacing = 1.5

        let cleanDepot = activeDepotName.trimmingCharacters(in: .whitespacesAndNewlines)
        if isPrivacySpace {
            statusEyebrowLabel.text = cleanDepot.isEmpty ? "隐私空间 · 当前片源" : "隐私空间 · \(cleanDepot)"
        } else {
            statusEyebrowLabel.text = cleanDepot.isEmpty ? "当前活跃片源" : "多仓 · \(cleanDepot)"
        }
        statusEyebrowLabel.font = UIFont.systemFont(ofSize: 10.5, weight: .semibold)
        statusEyebrowLabel.numberOfLines = 1
        statusEyebrowLabel.lineBreakMode = .byTruncatingTail

        let cleanSite = activeSiteName.trimmingCharacters(in: .whitespacesAndNewlines)
        statusSiteLabel.text = cleanSite.isEmpty ? "尚未选择片源" : cleanSite
        statusSiteLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .bold)
        statusSiteLabel.numberOfLines = 1
        statusSiteLabel.lineBreakMode = .byTruncatingTail

        textStack.addArrangedSubview(statusEyebrowLabel)
        textStack.addArrangedSubview(statusSiteLabel)
        statusCapsuleView.addSubview(textStack)

        let chipWrap = UIView()
        chipWrap.translatesAutoresizingMaskIntoConstraints = false
        chipWrap.applyContinuousCorners(9, clipsToBounds: true)
        chipWrap.tag = 901
        statusCountChipLabel.translatesAutoresizingMaskIntoConstraints = false
        statusCountChipLabel.text = availableSiteCount > 0 ? "\(availableSiteCount) 源" : "就绪"
        statusCountChipLabel.font = UIFont.monospacedDigitSystemFont(ofSize: 10.5, weight: .semibold)
        statusCountChipLabel.setContentHuggingPriority(.required, for: .horizontal)
        statusCountChipLabel.setContentCompressionResistancePriority(.required, for: .horizontal)
        chipWrap.addSubview(statusCountChipLabel)
        statusCapsuleView.addSubview(chipWrap)

        NSLayoutConstraint.activate([
            statusDotHaloView.leadingAnchor.constraint(equalTo: statusCapsuleView.leadingAnchor, constant: 11),
            statusDotHaloView.centerYAnchor.constraint(equalTo: statusCapsuleView.centerYAnchor),
            statusDotHaloView.widthAnchor.constraint(equalToConstant: 15),
            statusDotHaloView.heightAnchor.constraint(equalToConstant: 15),

            statusDotView.centerXAnchor.constraint(equalTo: statusDotHaloView.centerXAnchor),
            statusDotView.centerYAnchor.constraint(equalTo: statusDotHaloView.centerYAnchor),
            statusDotView.widthAnchor.constraint(equalToConstant: 7),
            statusDotView.heightAnchor.constraint(equalToConstant: 7),

            textStack.topAnchor.constraint(equalTo: statusCapsuleView.topAnchor, constant: 8.5),
            textStack.bottomAnchor.constraint(equalTo: statusCapsuleView.bottomAnchor, constant: -8.5),
            textStack.leadingAnchor.constraint(equalTo: statusDotHaloView.trailingAnchor, constant: 8),
            textStack.trailingAnchor.constraint(lessThanOrEqualTo: chipWrap.leadingAnchor, constant: -8),

            chipWrap.trailingAnchor.constraint(equalTo: statusCapsuleView.trailingAnchor, constant: -10),
            chipWrap.centerYAnchor.constraint(equalTo: statusCapsuleView.centerYAnchor),
            statusCountChipLabel.topAnchor.constraint(equalTo: chipWrap.topAnchor, constant: 3.5),
            statusCountChipLabel.bottomAnchor.constraint(equalTo: chipWrap.bottomAnchor, constant: -3.5),
            statusCountChipLabel.leadingAnchor.constraint(equalTo: chipWrap.leadingAnchor, constant: 7.5),
            statusCountChipLabel.trailingAnchor.constraint(equalTo: chipWrap.trailingAnchor, constant: -7.5),
        ])
    }

    private func metadataTag(for action: MarcoEditorialBrandHubAction) -> (text: String, positive: Bool) {
        switch action {
        case .switchSource:
            return (availableSiteCount > 0 ? "片源库" : "导入", false)
        case .switchDepot:
            let cleanDepot = activeDepotName.trimmingCharacters(in: .whitespacesAndNewlines)
            return (cleanDepot.isEmpty ? "多仓" : "已选仓", !cleanDepot.isEmpty)
        case .openConfigCenter:
            if loggedInNetdiskCount > 0 {
                return ("\(loggedInNetdiskCount) 盘已连", true)
            }
            return ("卡包", false)
        case .refreshHome:
            return ("重载", false)
        }
    }

    private func makeActionRow(for action: MarcoEditorialBrandHubAction) -> UIControl {
        let row = UIControl()
        row.translatesAutoresizingMaskIntoConstraints = false
        row.backgroundColor = .clear
        row.applyContinuousCorners(16, clipsToBounds: true)
        row.accessibilityIdentifier = "marco.editorial_brand_hub.action.\(action.rawValue)"
        row.accessibilityLabel = action.title

        let hStack = UIStackView()
        hStack.translatesAutoresizingMaskIntoConstraints = false
        hStack.axis = .horizontal
        hStack.alignment = .center
        hStack.spacing = 10
        hStack.isUserInteractionEnabled = false
        row.addSubview(hStack)

        let orb = UIView()
        orb.translatesAutoresizingMaskIntoConstraints = false
        orb.layer.cornerRadius = 15
        orb.layer.masksToBounds = true
        orb.widthAnchor.constraint(equalToConstant: 30).isActive = true
        orb.heightAnchor.constraint(equalToConstant: 30).isActive = true

        let icon = UIImageView()
        icon.translatesAutoresizingMaskIntoConstraints = false
        icon.contentMode = .scaleAspectFit
        orb.addSubview(icon)

        let title = UILabel()
        title.text = action.title
        title.font = UIFont.systemFont(ofSize: 14.5, weight: .semibold)

        let metaMeta = metadataTag(for: action)
        let metaPill = UIView()
        metaPill.translatesAutoresizingMaskIntoConstraints = false
        metaPill.applyContinuousCorners(8.5, clipsToBounds: true)
        metaPill.setContentHuggingPriority(.required, for: .horizontal)

        let metaLabel = UILabel()
        metaLabel.translatesAutoresizingMaskIntoConstraints = false
        metaLabel.text = metaMeta.text
        metaLabel.font = UIFont.systemFont(ofSize: 10.5, weight: .semibold)
        metaLabel.setContentHuggingPriority(.required, for: .horizontal)
        metaLabel.setContentCompressionResistancePriority(.required, for: .horizontal)
        metaPill.addSubview(metaLabel)

        hStack.addArrangedSubview(orb)
        hStack.addArrangedSubview(title)
        hStack.addArrangedSubview(metaPill)

        NSLayoutConstraint.activate([
            row.heightAnchor.constraint(equalToConstant: 44),
            icon.centerXAnchor.constraint(equalTo: orb.centerXAnchor),
            icon.centerYAnchor.constraint(equalTo: orb.centerYAnchor),
            icon.widthAnchor.constraint(equalToConstant: 15),
            icon.heightAnchor.constraint(equalToConstant: 15),

            metaLabel.topAnchor.constraint(equalTo: metaPill.topAnchor, constant: 3),
            metaLabel.bottomAnchor.constraint(equalTo: metaPill.bottomAnchor, constant: -3),
            metaLabel.leadingAnchor.constraint(equalTo: metaPill.leadingAnchor, constant: 7),
            metaLabel.trailingAnchor.constraint(equalTo: metaPill.trailingAnchor, constant: -7),

            hStack.topAnchor.constraint(equalTo: row.topAnchor),
            hStack.bottomAnchor.constraint(equalTo: row.bottomAnchor),
            hStack.leadingAnchor.constraint(equalTo: row.leadingAnchor, constant: 8),
            hStack.trailingAnchor.constraint(equalTo: row.trailingAnchor, constant: -8),
        ])

        rowThemeRefs[action] = RowThemeRefs(
            row: row,
            orbView: orb,
            iconView: icon,
            titleLabel: title,
            metaPillView: metaPill,
            metaLabel: metaLabel,
            isPositiveMeta: metaMeta.positive
        )

        row.addAction(UIAction { [weak self, weak row] _ in
            guard let self = self, let row = row else { return }
            let dark = self.effectiveDarkAppearance
            row.backgroundColor = dark
                ? UIColor.white.withAlphaComponent(0.11)
                : Self.hexColor(0xFF0F172A).withAlphaComponent(0.07)
            if !UIAccessibility.isReduceMotionEnabled {
                UIView.animate(withDuration: 0.10, delay: 0, options: [.beginFromCurrentState, .allowUserInteraction]) {
                    row.transform = CGAffineTransform(scaleX: 0.975, y: 0.975)
                }
            }
        }, for: [.touchDown, .touchDragEnter])

        row.addAction(UIAction { [weak row] _ in
            row?.backgroundColor = .clear
            row?.transform = .identity
        }, for: [.touchDragExit, .touchCancel, .touchUpOutside])

        row.addAction(UIAction { [weak self, weak row] _ in
            row?.backgroundColor = .clear
            row?.transform = .identity
            self?.triggerAction(action)
        }, for: .touchUpInside)

        return row
    }

    private func refreshGlassAppearance() {
        let dark = effectiveDarkAppearance
        let reduceTrans = UIAccessibility.isReduceTransparencyEnabled

        let darkTop = Self.hexColor(0xFF171B26)
        let darkBot = Self.hexColor(0xFF0A0D15)
        let lightTop = Self.hexColor(0xFFF3F6FC)
        let lightBot = Self.hexColor(0xFFE3EAF5)

        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if reduceTrans {
            blurView.effect = nil
            glassGradientLayer.colors = dark
                ? [darkTop.cgColor, darkBot.cgColor]
                : [lightTop.cgColor, lightBot.cgColor]
        } else {
            blurView.effect = UIBlurEffect(style: dark ? .systemChromeMaterialDark : .systemChromeMaterialLight)
            glassGradientLayer.colors = dark
                ? [darkTop.withAlphaComponent(0.84).cgColor, darkBot.withAlphaComponent(0.91).cgColor]
                : [lightTop.withAlphaComponent(0.86).cgColor, lightBot.withAlphaComponent(0.91).cgColor]
        }

        topHighlightLayer.colors = [
            UIColor.clear.cgColor,
            UIColor.white.withAlphaComponent(dark ? 0.18 : 0.78).cgColor,
            UIColor.white.withAlphaComponent(dark ? 0.11 : 0.48).cgColor,
            UIColor.clear.cgColor,
        ]
        rimGradientLayer.colors = dark
            ? [UIColor.white.withAlphaComponent(0.25).cgColor, UIColor.white.withAlphaComponent(0.07).cgColor]
            : [UIColor.white.withAlphaComponent(0.96).cgColor, Self.hexColor(0x260F172A).cgColor]
        CATransaction.commit()

        cardShadowContainer.layer.shadowColor = UIColor.black.cgColor
        cardShadowContainer.layer.shadowOpacity = dark ? 0.38 : 0.16
        cardShadowContainer.layer.shadowRadius = dark ? 24.0 : 18.0
        cardShadowContainer.layer.shadowOffset = CGSize(width: 0, height: dark ? 11.0 : 8.0)

        let primaryInk = dark
            ? UIColor.white.withAlphaComponent(0.95)
            : Self.hexColor(0xFF0F172A)
        let secondaryInk = dark
            ? UIColor.white.withAlphaComponent(0.58)
            : Self.hexColor(0xFF475569)

        statusCapsuleView.backgroundColor = dark
            ? UIColor.white.withAlphaComponent(0.075)
            : Self.hexColor(0xFF0F172A).withAlphaComponent(0.045)
        statusCapsuleView.layer.borderWidth = 1.0 / max(UIScreen.main.scale, 1.0)
        statusCapsuleView.layer.borderColor = (dark
            ? UIColor.white.withAlphaComponent(0.12)
            : Self.hexColor(0xFF0F172A).withAlphaComponent(0.08)).cgColor

        let hasActiveSite = !activeSiteName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let dotColor: UIColor
        if isPrivacySpace {
            dotColor = UIColor(red: 0.68, green: 0.46, blue: 1.0, alpha: 1.0)
        } else if hasActiveSite {
            dotColor = UIColor(red: 0.20, green: 0.84, blue: 0.56, alpha: 1.0)
        } else {
            dotColor = UIColor(red: 0.96, green: 0.68, blue: 0.22, alpha: 1.0)
        }
        statusDotView.backgroundColor = dotColor
        statusDotHaloView.backgroundColor = dotColor.withAlphaComponent(dark ? 0.22 : 0.16)
        statusEyebrowLabel.textColor = secondaryInk
        statusSiteLabel.textColor = primaryInk

        if let chipWrap = statusCapsuleView.viewWithTag(901) {
            chipWrap.backgroundColor = dark
                ? UIColor.white.withAlphaComponent(0.09)
                : UIColor.white.withAlphaComponent(0.75)
        }
        statusCountChipLabel.textColor = dark
            ? UIColor.white.withAlphaComponent(0.82)
            : Self.hexColor(0xFF334155)

        groupDividerView.backgroundColor = dark
            ? UIColor.white.withAlphaComponent(0.11)
            : Self.hexColor(0xFF0F172A).withAlphaComponent(0.09)

        let emerald = UIColor(red: 0.18, green: 0.82, blue: 0.56, alpha: 1.0)
        for (action, refs) in rowThemeRefs {
            refs.titleLabel.textColor = primaryInk
            refs.orbView.backgroundColor = dark
                ? UIColor.white.withAlphaComponent(0.085)
                : UIColor.white.withAlphaComponent(0.72)
            refs.orbView.layer.borderWidth = 1.0 / max(UIScreen.main.scale, 1.0)
            refs.orbView.layer.borderColor = (dark
                ? UIColor.white.withAlphaComponent(0.14)
                : Self.hexColor(0xFF0F172A).withAlphaComponent(0.07)).cgColor

            let symbolTint: UIColor
            if action == .openConfigCenter && loggedInNetdiskCount > 0 {
                symbolTint = emerald
            } else {
                symbolTint = dark
                    ? UIColor.white.withAlphaComponent(0.90)
                    : Self.hexColor(0xFF1E293B)
            }
            refs.iconView.image = MarcoSymbols.image(
                action.symbolName,
                pointSize: 13.5,
                weight: .semibold,
                hierarchicalColor: symbolTint
            )

            if refs.isPositiveMeta {
                refs.metaPillView.backgroundColor = emerald.withAlphaComponent(dark ? 0.18 : 0.14)
                refs.metaLabel.textColor = dark
                    ? UIColor(red: 0.36, green: 0.92, blue: 0.68, alpha: 1.0)
                    : UIColor(red: 0.06, green: 0.56, blue: 0.38, alpha: 1.0)
            } else {
                refs.metaPillView.backgroundColor = dark
                    ? UIColor.white.withAlphaComponent(0.07)
                    : Self.hexColor(0xFF0F172A).withAlphaComponent(0.05)
                refs.metaLabel.textColor = secondaryInk
            }
        }
    }

    public override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        let b = cardClipView.bounds
        glassGradientLayer.frame = b
        topHighlightLayer.frame = CGRect(x: 16, y: 0, width: max(0, b.width - 32), height: 1.2)
        rimGradientLayer.frame = b
        if b.width > 2 && b.height > 2 {
            rimMaskLayer.path = UIBezierPath(
                roundedRect: b.insetBy(dx: 0.5, dy: 0.5),
                cornerRadius: max(0, Self.bubbleCornerRadius - 0.5)
            ).cgPath
        }
        CATransaction.commit()
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            refreshGlassAppearance()
        }
    }

    public func present(in hostView: UIView, anchoredTo anchorView: UIView?, animated: Bool = true) {
        translatesAutoresizingMaskIntoConstraints = false
        hostView.addSubview(self)
        NSLayoutConstraint.activate([
            topAnchor.constraint(equalTo: hostView.topAnchor),
            leadingAnchor.constraint(equalTo: hostView.leadingAnchor),
            trailingAnchor.constraint(equalTo: hostView.trailingAnchor),
            bottomAnchor.constraint(equalTo: hostView.bottomAnchor),
        ])

        let menuWidth: CGFloat = min(252.0, max(216.0, hostView.bounds.width - 28.0))
        let topOffset: CGFloat
        let trailingInset: CGFloat
        if let anchor = anchorView, anchor.window != nil {
            let anchorFrame = anchor.convert(anchor.bounds, to: hostView)
            topOffset = max(hostView.safeAreaInsets.top + 8.0, anchorFrame.maxY + 8.0)
            trailingInset = max(12.0, hostView.bounds.width - anchorFrame.maxX)
        } else {
            topOffset = hostView.safeAreaInsets.top + MarcoEditorialTopBarView.contentHeight + 8.0
            trailingInset = 14.0
        }

        NSLayoutConstraint.activate([
            cardShadowContainer.widthAnchor.constraint(equalToConstant: menuWidth),
            cardShadowContainer.topAnchor.constraint(equalTo: topAnchor, constant: topOffset),
            cardShadowContainer.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -trailingInset),
            cardShadowContainer.leadingAnchor.constraint(greaterThanOrEqualTo: safeAreaLayoutGuide.leadingAnchor, constant: 12),
        ])

        layoutIfNeeded()
        if animated && !UIAccessibility.isReduceMotionEnabled {
            cardShadowContainer.alpha = 0
            cardShadowContainer.transform = CGAffineTransform(translationX: 12, y: -12).scaledBy(x: 0.88, y: 0.88)
            UIView.animate(
                withDuration: 0.24,
                delay: 0,
                usingSpringWithDamping: 0.82,
                initialSpringVelocity: 0.55,
                options: [.allowUserInteraction, .beginFromCurrentState]
            ) {
                self.cardShadowContainer.alpha = 1
                self.cardShadowContainer.transform = .identity
            }
        }
    }

    public func triggerAction(_ action: MarcoEditorialBrandHubAction) {
        guard !isDismissing else { return }
        MarcoHaptics.selection()
        // Modal sheet launches (switchSource / switchDepot / openConfigCenter) do not compete
        // with a concurrent UIVisualEffectView blur fade on the same frame.
        let animateDismiss = (action == .refreshHome)
        dismiss(animated: animateDismiss)
        onSelectAction(action)
    }

    public func dismiss(animated: Bool) {
        guard !isDismissing else { return }
        isDismissing = true
        isUserInteractionEnabled = false
        onDismissed()
        if animated && !UIAccessibility.isReduceMotionEnabled {
            UIView.animate(
                withDuration: 0.15,
                delay: 0,
                options: [.curveEaseOut, .beginFromCurrentState]
            ) {
                self.cardShadowContainer.alpha = 0
                self.cardShadowContainer.transform = CGAffineTransform(translationX: 8, y: -8).scaledBy(x: 0.92, y: 0.92)
            } completion: { _ in
                self.removeFromSuperview()
            }
        } else {
            removeFromSuperview()
        }
    }

    @objc private func handleBackdropTapped() {
        dismiss(animated: true)
    }
}

