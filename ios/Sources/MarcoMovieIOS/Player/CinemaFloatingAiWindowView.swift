// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import UIKit
import MarcoIOSCore

/// Draggable, expandable, collapsible non-modal smoked-glass AI companion floating window for fullscreen & inline playback.
/// - Never presents a full-screen modal or blocks video playback controls: `point(inside:with:)` passes through 100% of
///   touches outside `floatingCardSurface.frame`.
/// - Morphs smoothly across 3 postures:
///   1. `.collapsedPill` (`138 × 40pt` edge-snapped capsule with live green AI subtitle pulse dot)
///   2. `.compactWindow` (`318 × 262pt` iPhone / `358 × 306pt` iPad corner floating window)
///   3. `.expandedWindow` (`366 × 338pt` iPhone landscape / `416 × 436pt` iPad richer floating panel)
/// - Integrates 5 practical 1-tap tabs: `实时精译`, `伴看导览`, `情绪策展`, `观影问答`, and `AI 排障`.
final class CinemaFloatingAiWindowView: UIView, UITextFieldDelegate {

    enum DisplayMode: String, Equatable {
        case collapsedPill
        case compactWindow
        case expandedWindow
    }

    enum Tab: Int, CaseIterable {
        case liveTranslate = 0
        case sceneGuide = 1
        case moodCurator = 2
        case watchQA = 3
        case diagnostics = 4

        var shortTitle: String {
            switch self {
            case .liveTranslate: return "实时精译"
            case .sceneGuide: return "伴看导览"
            case .moodCurator: return "情绪策展"
            case .watchQA: return "观影问答"
            case .diagnostics: return "AI 排障"
            }
        }

        var symbolName: String {
            switch self {
            case .liveTranslate: return "captions.bubble.fill"
            case .sceneGuide: return "sparkles.tv"
            case .moodCurator: return "film.stack"
            case .watchQA: return "bubble.left.and.text.bubble.right.fill"
            case .diagnostics: return "stethoscope"
            }
        }
    }

    enum DiagnosticQuickFixAction: String, CaseIterable {
        case switchToMpvHardware
        case switchToAvPlayer
        case switchToSoftwareDecode
        case fastReconnectStream
        case toggleVocalBoost
        case switchBackupLine
        case autoHuntDanmu

        var titleZh: String {
            switch self {
            case .switchToMpvHardware: return "切换 libmpv 硬解"
            case .switchToAvPlayer: return "切换系统 AVPlayer"
            case .switchToSoftwareDecode: return "切换多核软解兜底"
            case .fastReconnectStream: return "极速重连刷新缓冲"
            case .toggleVocalBoost: return "增强人声对白"
            case .switchBackupLine: return "切换备用线路"
            case .autoHuntDanmu: return "AI 找弹幕挂载"
            }
        }

        var symbolName: String {
            switch self {
            case .switchToMpvHardware: return "cpu"
            case .switchToAvPlayer: return "play.tv"
            case .switchToSoftwareDecode: return "square.stack.3d.up"
            case .fastReconnectStream: return "bolt.horizontal.circle"
            case .toggleVocalBoost: return "waveform.badge.plus"
            case .switchBackupLine: return "arrow.triangle.swap"
            case .autoHuntDanmu: return "captions.bubble"
            }
        }

        static func fromSuggestedCode(_ code: String) -> DiagnosticQuickFixAction? {
            switch code {
            case "switch_to_mpv": return .switchToMpvHardware
            case "switch_to_avplayer": return .switchToAvPlayer
            case "enable_vocal_loudness": return .toggleVocalBoost
            case "switch_backup_line": return .switchBackupLine
            default: return nil
            }
        }
    }

    struct PlaybackTelemetrySnapshot: Equatable {
        var workTitle: String
        var year: String
        var overview: String
        var episodeName: String
        var episodeNumber: Int
        var positionMs: Int64
        var durationMs: Int64
        var engineLabel: String
        var mediaFormatLabel: String
        var isBuffering: Bool
        var lastErrorMessage: String
        var hasBackupLines: Bool
        var hasSoftSubtitleTrack: Bool
        var isRealTimeSubtitleActive: Bool
        var isRefiningSubtitles: Bool
        var subtitleStyle: AiSubtitleDisplayStyle
        var translatedCueCount: Int
        var statusHint: String
        var isPrivateSpace: Bool
    }

    private struct CuratedPlayableItem {
        let pick: AiCuratedPick
        let matchedVideo: CmsVideo?
    }

    // MARK: - Dependencies & Callbacks

    private let aiService: AiService
    private let translator: RealtimeAiSubtitleTranslator

    var onToggleRealtimeSubtitle: ((Bool) -> Void)?
    var onChangeSubtitleStyle: ((AiSubtitleDisplayStyle) -> Void)?
    var onRequestAutoSubtitleHunt: (() -> Void)?
    var onRequestManualSubtitleSearch: (() -> Void)?
    var onSeekToTimestampMs: ((Int64) -> Void)?
    var onPlayCuratedVideo: ((CmsVideo) -> Void)?
    var onSearchCuratedTitle: ((String) -> Void)?
    var onExecuteDiagnosticFix: ((DiagnosticQuickFixAction) -> Void)?
    var onOpenAiSettings: (() -> Void)?
    var onVisibilityOrModeChanged: ((Bool, DisplayMode) -> Void)?

    // MARK: - Public State

    private(set) var displayMode: DisplayMode = .compactWindow
    private(set) var activeTab: Tab = .liveTranslate
    var hingeAvoidanceRect: CGRect = .zero {
        didSet {
            if oldValue != hingeAvoidanceRect && !isHidden {
                clampCardFrameToSafeBounds(animated: false)
            }
        }
    }

    // MARK: - UI Hierarchy

    let floatingCardSurface = MarcoGlassSurfaceView(style: .chrome, cornerRadius: 20, isInteractive: true)
    private let darkVeilView = UIView()

    // Collapsed pill UI
    private let collapsedContainer = UIView()
    private let collapsedPulseDot = UIView()
    private let collapsedIconView = UIImageView()
    private let collapsedTitleLabel = UILabel()
    private let collapsedExpandChevron = UIImageView()
    private let collapsedTapButton = UIButton(type: .custom)

    // Window chrome UI (compact & expanded)
    private let windowContainer = UIView()
    private let headerBar = UIView()
    private let grabberPill = UIView()
    private let headerIconView = UIImageView()
    private let headerTitleLabel = UILabel()
    private let settingsIconButton = UIButton(type: .custom)
    private let collapseButton = UIButton(type: .custom)
    private let expandToggleButton = UIButton(type: .custom)
    private let closeButton = UIButton(type: .custom)

    private let tabScrollView = UIScrollView()
    private let tabStackView = UIStackView()
    private var tabButtons: [Tab: UIButton] = [:]

    private let bodyScrollView = UIScrollView()
    private let bodyStackView = UIStackView()
    private var bodyBottomConstraint: NSLayoutConstraint?

    // Tab 1: Live Translate subviews
    private let liveMasterRow = UIView()
    private let liveStatusDot = UIView()
    private let liveStatusLabel = UILabel()
    private let liveTranslateToggleButton = UIButton(type: .custom)
    private let styleChipsStack = UIStackView()
    private var styleChipButtons: [AiSubtitleDisplayStyle: UIButton] = [:]
    private let missingTrackBannerButton = UIButton(type: .custom)
    private let transcriptStack = UIStackView()
    private let explanationCard = UIView()
    private let explanationLabel = UILabel()

    // Shared output card for Scene Guide / Mood / Q&A / Diagnostics
    private let quickChipsScrollView = UIScrollView()
    private let quickChipsStack = UIStackView()
    private let loadingRow = UIStackView()
    private let loadingSpinner = UIActivityIndicatorView(style: .medium)
    private let loadingLabel = UILabel()
    private let resultCard = UIView()
    private let resultTextLabel = UILabel()
    private let dynamicCardsStack = UIStackView()

    // Q&A input bar
    private let qaInputContainer = UIView()
    private let qaTextField = UITextField()
    private let qaSendButton = UIButton(type: .custom)
    private var qaInputHeightConstraint: NSLayoutConstraint?

    // MARK: - Internal Layout & Task State

    private var telemetry: PlaybackTelemetrySnapshot
    private var transcriptEntries: [DialogueTranscriptEntry] = []
    private var qaTurns: [(String, String)] = []
    private var curatedItems: [CuratedPlayableItem] = []
    private var lastSceneResultText: String = ""
    private var lastMoodPortraitText: String = ""
    private var lastQaResultText: String = ""
    private var lastDiagnosticText: String = ""
    private var suggestedFixActions: [DiagnosticQuickFixAction] = []

    private var hasInitializedOrigin = false
    private var dragStartOrigin: CGPoint = .zero
    private var dockedToLeadingEdge = false
    private var lastKnownBoundsSize: CGSize = .zero
    private var keyboardOverlapHeight: CGFloat = 0

    private var activeAiTask: Task<Void, Never>?
    private var activeSlangTask: Task<Void, Never>?

    // MARK: - Init

    init(
        aiService: AiService,
        translator: RealtimeAiSubtitleTranslator,
        initialTelemetry: PlaybackTelemetrySnapshot
    ) {
        self.aiService = aiService
        self.translator = translator
        self.telemetry = initialTelemetry
        super.init(frame: .zero)
        overrideUserInterfaceStyle = .dark
        backgroundColor = .clear
        isHidden = true
        accessibilityIdentifier = "marco.player.floating_ai_window"
        setupViews()
        setupGesturesAndKeyboardObservers()
        refreshAllTabChrome()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        activeAiTask?.cancel()
        activeSlangTask?.cancel()
        NotificationCenter.default.removeObserver(self)
    }

    // MARK: - Non-Blocking Touch Passthrough

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        guard !isHidden, alpha > 0.01, isUserInteractionEnabled else {
            return false
        }
        return floatingCardSurface.frame.insetBy(dx: -6, dy: -6).contains(point)
    }

    // MARK: - Public Presentation & Updates

    func presentFloating(
        mode: DisplayMode? = nil,
        tab: Tab? = nil,
        autoRunInitialTabAction: Bool = false,
        animated: Bool = true
    ) {
        if let tab {
            activeTab = tab
        }
        let targetMode = mode ?? (displayMode == .collapsedPill ? .compactWindow : displayMode)
        let wasHidden = isHidden
        isHidden = false
        setNeedsLayout()
        layoutIfNeeded()

        applyDisplayMode(targetMode, animated: animated && !wasHidden)
        if wasHidden && animated {
            floatingCardSurface.alpha = 0
            floatingCardSurface.transform = CGAffineTransform(scaleX: 0.92, y: 0.92)
            UIView.animate(
                withDuration: 0.24,
                delay: 0,
                usingSpringWithDamping: 0.84,
                initialSpringVelocity: 0.4,
                options: [.allowUserInteraction, .beginFromCurrentState]
            ) {
                self.floatingCardSurface.alpha = 1
                self.floatingCardSurface.transform = .identity
            }
        } else {
            floatingCardSurface.alpha = 1
            floatingCardSurface.transform = .identity
        }
        refreshAllTabChrome()
        onVisibilityOrModeChanged?(true, displayMode)

        if autoRunInitialTabAction && displayMode != .collapsedPill {
            triggerDefaultActionForCurrentTabIfEmpty()
        }
    }

    func collapseToEdgePill(animated: Bool = true) {
        guard !isHidden else { return }
        qaTextField.resignFirstResponder()
        keyboardOverlapHeight = 0
        applyDisplayMode(.collapsedPill, animated: animated)
        onVisibilityOrModeChanged?(true, .collapsedPill)
    }

    func dismissFloating(animated: Bool = true) {
        qaTextField.resignFirstResponder()
        keyboardOverlapHeight = 0
        activeAiTask?.cancel()
        activeSlangTask?.cancel()
        guard !isHidden else { return }
        if animated {
            UIView.animate(withDuration: 0.18, animations: {
                self.floatingCardSurface.alpha = 0
                self.floatingCardSurface.transform = CGAffineTransform(scaleX: 0.92, y: 0.92)
            }, completion: { _ in
                self.isHidden = true
                self.floatingCardSurface.alpha = 1
                self.floatingCardSurface.transform = .identity
                self.onVisibilityOrModeChanged?(false, self.displayMode)
            })
        } else {
            isHidden = true
            onVisibilityOrModeChanged?(false, displayMode)
        }
    }

    func updateTelemetry(_ next: PlaybackTelemetrySnapshot) {
        let workChanged = (next.workTitle != telemetry.workTitle || next.episodeNumber != telemetry.episodeNumber)
        telemetry = next
        if workChanged {
            lastSceneResultText = ""
            lastDiagnosticText = ""
            qaTurns.removeAll()
            lastQaResultText = ""
            explanationCard.isHidden = true
        }
        updateHeaderAndLiveControls()
        if activeTab == .diagnostics && !isHidden && displayMode != .collapsedPill {
            rebuildActiveTabBody()
        }
    }

    func updateTranscript(_ entries: [DialogueTranscriptEntry], totalTranslatedCount: Int) {
        transcriptEntries = entries
        telemetry.translatedCueCount = totalTranslatedCount
        updateHeaderAndLiveControls()
        if !isHidden && displayMode != .collapsedPill && activeTab == .liveTranslate {
            rebuildTranscriptRows()
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.width > 40, bounds.height > 40 else { return }
        if !hasInitializedOrigin {
            hasInitializedOrigin = true
            lastKnownBoundsSize = bounds.size
            let targetSize = desiredCardSize(for: displayMode)
            let safe = effectiveSafeAreaInsets()
            let x = max(safe.left + 12, bounds.width - safe.right - targetSize.width - 14)
            let y = max(safe.top + 54, min(bounds.height - safe.bottom - targetSize.height - 16, safe.top + 60))
            floatingCardSurface.frame = CGRect(origin: CGPoint(x: x, y: y), size: targetSize)
            dockedToLeadingEdge = false
            clampCardFrameToSafeBounds(animated: false)
        } else if bounds.size != lastKnownBoundsSize {
            lastKnownBoundsSize = bounds.size
            let newSize = desiredCardSize(for: displayMode)
            var frame = floatingCardSurface.frame
            frame.size = newSize
            if displayMode == .collapsedPill {
                let safe = effectiveSafeAreaInsets()
                frame.origin.x = dockedToLeadingEdge
                    ? safe.left + 12
                    : bounds.width - safe.right - newSize.width - 12
            }
            floatingCardSurface.frame = frame
            clampCardFrameToSafeBounds(animated: false)
        }
    }

    // MARK: - View Construction

    private func setupViews() {
        floatingCardSurface.translatesAutoresizingMaskIntoConstraints = true
        floatingCardSurface.accessibilityIdentifier = "marco.player.floating_ai_card"
        floatingCardSurface.layer.shadowColor = UIColor.black.cgColor
        floatingCardSurface.layer.shadowOpacity = 0.42
        floatingCardSurface.layer.shadowRadius = 18
        floatingCardSurface.layer.shadowOffset = CGSize(width: 0, height: 8)
        addSubview(floatingCardSurface)

        darkVeilView.translatesAutoresizingMaskIntoConstraints = false
        darkVeilView.isUserInteractionEnabled = false
        darkVeilView.backgroundColor = UIColor(red: 0.05, green: 0.06, blue: 0.10, alpha: 0.64)
        floatingCardSurface.contentView.addSubview(darkVeilView)

        collapsedContainer.translatesAutoresizingMaskIntoConstraints = false
        floatingCardSurface.contentView.addSubview(collapsedContainer)

        windowContainer.translatesAutoresizingMaskIntoConstraints = false
        floatingCardSurface.contentView.addSubview(windowContainer)

        NSLayoutConstraint.activate([
            darkVeilView.topAnchor.constraint(equalTo: floatingCardSurface.contentView.topAnchor),
            darkVeilView.leadingAnchor.constraint(equalTo: floatingCardSurface.contentView.leadingAnchor),
            darkVeilView.trailingAnchor.constraint(equalTo: floatingCardSurface.contentView.trailingAnchor),
            darkVeilView.bottomAnchor.constraint(equalTo: floatingCardSurface.contentView.bottomAnchor),

            collapsedContainer.topAnchor.constraint(equalTo: floatingCardSurface.contentView.topAnchor),
            collapsedContainer.leadingAnchor.constraint(equalTo: floatingCardSurface.contentView.leadingAnchor),
            collapsedContainer.trailingAnchor.constraint(equalTo: floatingCardSurface.contentView.trailingAnchor),
            collapsedContainer.bottomAnchor.constraint(equalTo: floatingCardSurface.contentView.bottomAnchor),

            windowContainer.topAnchor.constraint(equalTo: floatingCardSurface.contentView.topAnchor),
            windowContainer.leadingAnchor.constraint(equalTo: floatingCardSurface.contentView.leadingAnchor),
            windowContainer.trailingAnchor.constraint(equalTo: floatingCardSurface.contentView.trailingAnchor),
            windowContainer.bottomAnchor.constraint(equalTo: floatingCardSurface.contentView.bottomAnchor),
        ])

        setupCollapsedPillViews()
        setupWindowChromeViews()
        setupTabBodyViews()
    }

    private func setupCollapsedPillViews() {
        collapsedPulseDot.translatesAutoresizingMaskIntoConstraints = false
        collapsedPulseDot.layer.cornerRadius = 4
        collapsedPulseDot.backgroundColor = UIColor(red: 0.22, green: 0.86, blue: 0.54, alpha: 1.0)

        collapsedIconView.translatesAutoresizingMaskIntoConstraints = false
        collapsedIconView.image = MarcoSymbols.image("sparkles", pointSize: 13, weight: .semibold)
        collapsedIconView.tintColor = MarcoColors.accentTint
        collapsedIconView.contentMode = .scaleAspectFit

        collapsedTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        collapsedTitleLabel.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        collapsedTitleLabel.textColor = .white
        collapsedTitleLabel.text = "AI 伴看"

        collapsedExpandChevron.translatesAutoresizingMaskIntoConstraints = false
        collapsedExpandChevron.image = MarcoSymbols.image("chevron.up.chevron.down", pointSize: 10.5, weight: .bold)
        collapsedExpandChevron.tintColor = UIColor.white.withAlphaComponent(0.72)
        collapsedExpandChevron.contentMode = .scaleAspectFit

        collapsedTapButton.translatesAutoresizingMaskIntoConstraints = false
        collapsedTapButton.accessibilityIdentifier = "marco.player.floating_ai_collapsed_pill"
        collapsedTapButton.accessibilityLabel = "展开 AI 观影悬浮窗"
        collapsedTapButton.addTarget(self, action: #selector(handleCollapsedPillTapped), for: .touchUpInside)

        collapsedContainer.addSubview(collapsedPulseDot)
        collapsedContainer.addSubview(collapsedIconView)
        collapsedContainer.addSubview(collapsedTitleLabel)
        collapsedContainer.addSubview(collapsedExpandChevron)
        collapsedContainer.addSubview(collapsedTapButton)

        NSLayoutConstraint.activate([
            collapsedPulseDot.leadingAnchor.constraint(equalTo: collapsedContainer.leadingAnchor, constant: 12),
            collapsedPulseDot.centerYAnchor.constraint(equalTo: collapsedContainer.centerYAnchor),
            collapsedPulseDot.widthAnchor.constraint(equalToConstant: 8),
            collapsedPulseDot.heightAnchor.constraint(equalToConstant: 8),

            collapsedIconView.leadingAnchor.constraint(equalTo: collapsedPulseDot.trailingAnchor, constant: 6),
            collapsedIconView.centerYAnchor.constraint(equalTo: collapsedContainer.centerYAnchor),
            collapsedIconView.widthAnchor.constraint(equalToConstant: 15),
            collapsedIconView.heightAnchor.constraint(equalToConstant: 15),

            collapsedTitleLabel.leadingAnchor.constraint(equalTo: collapsedIconView.trailingAnchor, constant: 5),
            collapsedTitleLabel.centerYAnchor.constraint(equalTo: collapsedContainer.centerYAnchor),

            collapsedExpandChevron.leadingAnchor.constraint(greaterThanOrEqualTo: collapsedTitleLabel.trailingAnchor, constant: 4),
            collapsedExpandChevron.trailingAnchor.constraint(equalTo: collapsedContainer.trailingAnchor, constant: -11),
            collapsedExpandChevron.centerYAnchor.constraint(equalTo: collapsedContainer.centerYAnchor),
            collapsedExpandChevron.widthAnchor.constraint(equalToConstant: 12),

            collapsedTapButton.topAnchor.constraint(equalTo: collapsedContainer.topAnchor),
            collapsedTapButton.leadingAnchor.constraint(equalTo: collapsedContainer.leadingAnchor),
            collapsedTapButton.trailingAnchor.constraint(equalTo: collapsedContainer.trailingAnchor),
            collapsedTapButton.bottomAnchor.constraint(equalTo: collapsedContainer.bottomAnchor),
        ])
    }

    private func setupWindowChromeViews() {
        headerBar.translatesAutoresizingMaskIntoConstraints = false
        windowContainer.addSubview(headerBar)

        grabberPill.translatesAutoresizingMaskIntoConstraints = false
        grabberPill.backgroundColor = UIColor.white.withAlphaComponent(0.28)
        grabberPill.layer.cornerRadius = 2
        headerBar.addSubview(grabberPill)

        headerIconView.translatesAutoresizingMaskIntoConstraints = false
        headerIconView.image = MarcoSymbols.image("sparkles", pointSize: 13, weight: .semibold)
        headerIconView.tintColor = MarcoColors.accentTint
        headerBar.addSubview(headerIconView)

        headerTitleLabel.translatesAutoresizingMaskIntoConstraints = false
        headerTitleLabel.font = UIFont.systemFont(ofSize: 13, weight: .bold)
        headerTitleLabel.textColor = .white
        headerTitleLabel.text = "AI 观影伴侣"
        headerTitleLabel.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        headerBar.addSubview(headerTitleLabel)

        configureHeaderChromeButton(
            settingsIconButton,
            symbol: "slider.horizontal.3",
            accessibilityLabel: "AI 模型配置",
            identifier: "marco.player.floating_ai_settings_button",
            action: #selector(handleSettingsTapped)
        )
        configureHeaderChromeButton(
            collapseButton,
            symbol: "minus",
            accessibilityLabel: "收纳为边缘悬浮胶囊",
            identifier: "marco.player.floating_ai_collapse_button",
            action: #selector(handleCollapseTapped)
        )
        configureHeaderChromeButton(
            expandToggleButton,
            symbol: "arrow.up.left.and.arrow.down.right",
            accessibilityLabel: "展开或紧凑悬浮窗",
            identifier: "marco.player.floating_ai_expand_button",
            action: #selector(handleExpandToggleTapped)
        )
        configureHeaderChromeButton(
            closeButton,
            symbol: "xmark",
            accessibilityLabel: "关闭悬浮窗",
            identifier: "marco.player.floating_ai_close_button",
            action: #selector(handleCloseTapped)
        )

        let rightControls = UIStackView(arrangedSubviews: [settingsIconButton, collapseButton, expandToggleButton, closeButton])
        rightControls.translatesAutoresizingMaskIntoConstraints = false
        rightControls.axis = .horizontal
        rightControls.spacing = 4
        rightControls.alignment = .center
        headerBar.addSubview(rightControls)

        tabScrollView.translatesAutoresizingMaskIntoConstraints = false
        tabScrollView.showsHorizontalScrollIndicator = false
        tabScrollView.alwaysBounceHorizontal = true
        windowContainer.addSubview(tabScrollView)

        tabStackView.translatesAutoresizingMaskIntoConstraints = false
        tabStackView.axis = .horizontal
        tabStackView.spacing = 6
        tabStackView.alignment = .center
        tabScrollView.addSubview(tabStackView)

        for tab in Tab.allCases {
            let btn = UIButton(type: .custom)
            btn.translatesAutoresizingMaskIntoConstraints = false
            btn.tag = tab.rawValue
            btn.layer.cornerRadius = 12
            btn.layer.cornerCurve = .continuous
            btn.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
            btn.contentEdgeInsets = UIEdgeInsets(top: 5, left: 10, bottom: 5, right: 10)
            btn.setTitle(tab.shortTitle, for: .normal)
            btn.accessibilityIdentifier = "marco.player.floating_ai_tab_\(tab.rawValue)"
            btn.addTarget(self, action: #selector(handleTabButtonTapped(_:)), for: .touchUpInside)
            tabButtons[tab] = btn
            tabStackView.addArrangedSubview(btn)
        }

        bodyScrollView.translatesAutoresizingMaskIntoConstraints = false
        bodyScrollView.showsVerticalScrollIndicator = true
        bodyScrollView.keyboardDismissMode = .interactive
        windowContainer.addSubview(bodyScrollView)

        bodyStackView.translatesAutoresizingMaskIntoConstraints = false
        bodyStackView.axis = .vertical
        bodyStackView.spacing = 8
        bodyScrollView.addSubview(bodyStackView)

        qaInputContainer.translatesAutoresizingMaskIntoConstraints = false
        qaInputContainer.backgroundColor = UIColor.white.withAlphaComponent(0.08)
        qaInputContainer.layer.cornerRadius = 14
        qaInputContainer.layer.cornerCurve = .continuous
        qaInputContainer.layer.borderWidth = 0.5
        qaInputContainer.layer.borderColor = UIColor.white.withAlphaComponent(0.16).cgColor
        qaInputContainer.isHidden = true
        windowContainer.addSubview(qaInputContainer)

        qaTextField.translatesAutoresizingMaskIntoConstraints = false
        qaTextField.font = UIFont.systemFont(ofSize: 12.5)
        qaTextField.textColor = .white
        qaTextField.returnKeyType = .send
        qaTextField.delegate = self
        qaTextField.attributedPlaceholder = NSAttributedString(
            string: "结合当前画面与台词提问（零剧透）…",
            attributes: [.foregroundColor: UIColor.white.withAlphaComponent(0.45)]
        )
        qaInputContainer.addSubview(qaTextField)

        qaSendButton.translatesAutoresizingMaskIntoConstraints = false
        qaSendButton.setImage(MarcoSymbols.image("arrow.up.circle.fill", pointSize: 20, weight: .semibold), for: .normal)
        qaSendButton.tintColor = MarcoColors.accentTint
        qaSendButton.addTarget(self, action: #selector(handleQaSendTapped), for: .touchUpInside)
        qaInputContainer.addSubview(qaSendButton)

        let bodyBottom = bodyScrollView.bottomAnchor.constraint(equalTo: qaInputContainer.topAnchor, constant: 0)
        let qaHeight = qaInputContainer.heightAnchor.constraint(equalToConstant: 0)
        self.bodyBottomConstraint = bodyBottom
        self.qaInputHeightConstraint = qaHeight

        NSLayoutConstraint.activate([
            headerBar.topAnchor.constraint(equalTo: windowContainer.topAnchor),
            headerBar.leadingAnchor.constraint(equalTo: windowContainer.leadingAnchor),
            headerBar.trailingAnchor.constraint(equalTo: windowContainer.trailingAnchor),
            headerBar.heightAnchor.constraint(equalToConstant: 40),

            grabberPill.topAnchor.constraint(equalTo: headerBar.topAnchor, constant: 5),
            grabberPill.centerXAnchor.constraint(equalTo: headerBar.centerXAnchor),
            grabberPill.widthAnchor.constraint(equalToConstant: 32),
            grabberPill.heightAnchor.constraint(equalToConstant: 3.5),

            headerIconView.leadingAnchor.constraint(equalTo: headerBar.leadingAnchor, constant: 12),
            headerIconView.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor, constant: 2),
            headerIconView.widthAnchor.constraint(equalToConstant: 14),
            headerIconView.heightAnchor.constraint(equalToConstant: 14),

            headerTitleLabel.leadingAnchor.constraint(equalTo: headerIconView.trailingAnchor, constant: 6),
            headerTitleLabel.centerYAnchor.constraint(equalTo: headerIconView.centerYAnchor),
            headerTitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: rightControls.leadingAnchor, constant: -6),

            rightControls.trailingAnchor.constraint(equalTo: headerBar.trailingAnchor, constant: -8),
            rightControls.centerYAnchor.constraint(equalTo: headerIconView.centerYAnchor),

            tabScrollView.topAnchor.constraint(equalTo: headerBar.bottomAnchor),
            tabScrollView.leadingAnchor.constraint(equalTo: windowContainer.leadingAnchor),
            tabScrollView.trailingAnchor.constraint(equalTo: windowContainer.trailingAnchor),
            tabScrollView.heightAnchor.constraint(equalToConstant: 30),

            tabStackView.topAnchor.constraint(equalTo: tabScrollView.contentLayoutGuide.topAnchor),
            tabStackView.bottomAnchor.constraint(equalTo: tabScrollView.contentLayoutGuide.bottomAnchor),
            tabStackView.leadingAnchor.constraint(equalTo: tabScrollView.contentLayoutGuide.leadingAnchor, constant: 10),
            tabStackView.trailingAnchor.constraint(equalTo: tabScrollView.contentLayoutGuide.trailingAnchor, constant: -10),
            tabStackView.centerYAnchor.constraint(equalTo: tabScrollView.frameLayoutGuide.centerYAnchor),

            bodyScrollView.topAnchor.constraint(equalTo: tabScrollView.bottomAnchor, constant: 4),
            bodyScrollView.leadingAnchor.constraint(equalTo: windowContainer.leadingAnchor),
            bodyScrollView.trailingAnchor.constraint(equalTo: windowContainer.trailingAnchor),
            bodyBottom,

            bodyStackView.topAnchor.constraint(equalTo: bodyScrollView.contentLayoutGuide.topAnchor, constant: 4),
            bodyStackView.bottomAnchor.constraint(equalTo: bodyScrollView.contentLayoutGuide.bottomAnchor, constant: -10),
            bodyStackView.leadingAnchor.constraint(equalTo: bodyScrollView.frameLayoutGuide.leadingAnchor, constant: 10),
            bodyStackView.trailingAnchor.constraint(equalTo: bodyScrollView.frameLayoutGuide.trailingAnchor, constant: -10),

            qaInputContainer.leadingAnchor.constraint(equalTo: windowContainer.leadingAnchor, constant: 10),
            qaInputContainer.trailingAnchor.constraint(equalTo: windowContainer.trailingAnchor, constant: -10),
            qaInputContainer.bottomAnchor.constraint(equalTo: windowContainer.bottomAnchor, constant: -8),
            qaHeight,

            qaTextField.leadingAnchor.constraint(equalTo: qaInputContainer.leadingAnchor, constant: 10),
            qaTextField.centerYAnchor.constraint(equalTo: qaInputContainer.centerYAnchor),
            qaTextField.trailingAnchor.constraint(equalTo: qaSendButton.leadingAnchor, constant: -6),

            qaSendButton.trailingAnchor.constraint(equalTo: qaInputContainer.trailingAnchor, constant: -6),
            qaSendButton.centerYAnchor.constraint(equalTo: qaInputContainer.centerYAnchor),
            qaSendButton.widthAnchor.constraint(equalToConstant: 26),
            qaSendButton.heightAnchor.constraint(equalToConstant: 26),
        ])
    }

    private func setupTabBodyViews() {
        // Live Translate Controls
        liveMasterRow.translatesAutoresizingMaskIntoConstraints = false
        liveMasterRow.backgroundColor = UIColor.white.withAlphaComponent(0.07)
        liveMasterRow.layer.cornerRadius = 12
        liveMasterRow.layer.cornerCurve = .continuous

        liveStatusDot.translatesAutoresizingMaskIntoConstraints = false
        liveStatusDot.layer.cornerRadius = 4

        liveStatusLabel.translatesAutoresizingMaskIntoConstraints = false
        liveStatusLabel.font = UIFont.systemFont(ofSize: 12, weight: .medium)
        liveStatusLabel.textColor = UIColor.white.withAlphaComponent(0.88)
        liveStatusLabel.numberOfLines = 2

        liveTranslateToggleButton.translatesAutoresizingMaskIntoConstraints = false
        liveTranslateToggleButton.accessibilityIdentifier = "marco.player.floating_ai_live_translate_toggle"
        liveTranslateToggleButton.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .bold)
        liveTranslateToggleButton.layer.cornerRadius = 12
        liveTranslateToggleButton.layer.cornerCurve = .continuous
        liveTranslateToggleButton.contentEdgeInsets = UIEdgeInsets(top: 6, left: 10, bottom: 6, right: 10)
        liveTranslateToggleButton.setContentHuggingPriority(.required, for: .horizontal)
        liveTranslateToggleButton.setContentCompressionResistancePriority(.required, for: .horizontal)
        liveTranslateToggleButton.addTarget(self, action: #selector(handleLiveTranslateToggleTapped), for: .touchUpInside)

        liveMasterRow.addSubview(liveStatusDot)
        liveMasterRow.addSubview(liveStatusLabel)
        liveMasterRow.addSubview(liveTranslateToggleButton)

        NSLayoutConstraint.activate([
            liveStatusDot.leadingAnchor.constraint(equalTo: liveMasterRow.leadingAnchor, constant: 10),
            liveStatusDot.centerYAnchor.constraint(equalTo: liveMasterRow.centerYAnchor),
            liveStatusDot.widthAnchor.constraint(equalToConstant: 8),
            liveStatusDot.heightAnchor.constraint(equalToConstant: 8),

            liveStatusLabel.leadingAnchor.constraint(equalTo: liveStatusDot.trailingAnchor, constant: 8),
            liveStatusLabel.topAnchor.constraint(equalTo: liveMasterRow.topAnchor, constant: 8),
            liveStatusLabel.bottomAnchor.constraint(equalTo: liveMasterRow.bottomAnchor, constant: -8),
            liveStatusLabel.trailingAnchor.constraint(lessThanOrEqualTo: liveTranslateToggleButton.leadingAnchor, constant: -8),

            liveTranslateToggleButton.trailingAnchor.constraint(equalTo: liveMasterRow.trailingAnchor, constant: -8),
            liveTranslateToggleButton.centerYAnchor.constraint(equalTo: liveMasterRow.centerYAnchor),
        ])

        styleChipsStack.axis = .horizontal
        styleChipsStack.spacing = 6
        styleChipsStack.distribution = .fillEqually
        for style in AiSubtitleDisplayStyle.allCases {
            let btn = UIButton(type: .custom)
            btn.titleLabel?.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
            btn.layer.cornerRadius = 10
            btn.layer.cornerCurve = .continuous
            btn.contentEdgeInsets = UIEdgeInsets(top: 5, left: 6, bottom: 5, right: 6)
            let shortLabel: String = {
                switch style {
                case .bilingualZhTop: return "双语(中上)"
                case .chineseOnly: return "仅精译中文"
                case .bilingualOrigTop: return "双语(原上)"
                }
            }()
            btn.setTitle(shortLabel, for: .normal)
            btn.addActionForControlEvent { [weak self] in
                MarcoHaptics.selection()
                self?.onChangeSubtitleStyle?(style)
            }
            styleChipButtons[style] = btn
            styleChipsStack.addArrangedSubview(btn)
        }

        missingTrackBannerButton.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        missingTrackBannerButton.titleLabel?.numberOfLines = 2
        missingTrackBannerButton.setTitleColor(UIColor(red: 1.0, green: 0.88, blue: 0.56, alpha: 1.0), for: .normal)
        missingTrackBannerButton.backgroundColor = UIColor(red: 0.95, green: 0.68, blue: 0.18, alpha: 0.16)
        missingTrackBannerButton.layer.cornerRadius = 10
        missingTrackBannerButton.layer.borderWidth = 0.5
        missingTrackBannerButton.layer.borderColor = UIColor(red: 1.0, green: 0.82, blue: 0.40, alpha: 0.35).cgColor
        missingTrackBannerButton.contentEdgeInsets = UIEdgeInsets(top: 7, left: 10, bottom: 7, right: 10)
        missingTrackBannerButton.addTarget(self, action: #selector(handleMissingTrackBannerTapped), for: .touchUpInside)

        transcriptStack.axis = .vertical
        transcriptStack.spacing = 6

        explanationCard.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.16)
        explanationCard.layer.cornerRadius = 11
        explanationCard.layer.borderWidth = 0.5
        explanationCard.layer.borderColor = MarcoColors.accentTint.withAlphaComponent(0.45).cgColor
        explanationCard.isHidden = true

        explanationLabel.translatesAutoresizingMaskIntoConstraints = false
        explanationLabel.font = UIFont.systemFont(ofSize: 11.5)
        explanationLabel.textColor = .white
        explanationLabel.numberOfLines = 0
        explanationCard.addSubview(explanationLabel)
        NSLayoutConstraint.activate([
            explanationLabel.topAnchor.constraint(equalTo: explanationCard.topAnchor, constant: 8),
            explanationLabel.bottomAnchor.constraint(equalTo: explanationCard.bottomAnchor, constant: -8),
            explanationLabel.leadingAnchor.constraint(equalTo: explanationCard.leadingAnchor, constant: 10),
            explanationLabel.trailingAnchor.constraint(equalTo: explanationCard.trailingAnchor, constant: -10),
        ])

        // Quick chips row for tabs 2–5
        quickChipsScrollView.showsHorizontalScrollIndicator = false
        quickChipsScrollView.heightAnchor.constraint(equalToConstant: 30).isActive = true

        quickChipsStack.translatesAutoresizingMaskIntoConstraints = false
        quickChipsStack.axis = .horizontal
        quickChipsStack.spacing = 6
        quickChipsScrollView.addSubview(quickChipsStack)
        NSLayoutConstraint.activate([
            quickChipsStack.topAnchor.constraint(equalTo: quickChipsScrollView.contentLayoutGuide.topAnchor),
            quickChipsStack.bottomAnchor.constraint(equalTo: quickChipsScrollView.contentLayoutGuide.bottomAnchor),
            quickChipsStack.leadingAnchor.constraint(equalTo: quickChipsScrollView.contentLayoutGuide.leadingAnchor),
            quickChipsStack.trailingAnchor.constraint(equalTo: quickChipsScrollView.contentLayoutGuide.trailingAnchor),
            quickChipsStack.centerYAnchor.constraint(equalTo: quickChipsScrollView.frameLayoutGuide.centerYAnchor),
        ])

        loadingSpinner.color = MarcoColors.accentTint
        loadingLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
        loadingLabel.textColor = UIColor.white.withAlphaComponent(0.76)
        loadingRow.axis = .horizontal
        loadingRow.spacing = 6
        loadingRow.alignment = .center
        loadingRow.addArrangedSubview(loadingSpinner)
        loadingRow.addArrangedSubview(loadingLabel)
        loadingRow.isHidden = true

        resultCard.backgroundColor = UIColor.white.withAlphaComponent(0.06)
        resultCard.layer.cornerRadius = 12
        resultCard.layer.cornerCurve = .continuous
        resultTextLabel.translatesAutoresizingMaskIntoConstraints = false
        resultTextLabel.font = UIFont.systemFont(ofSize: 12, weight: .regular)
        resultTextLabel.textColor = UIColor.white.withAlphaComponent(0.92)
        resultTextLabel.numberOfLines = 0
        resultCard.addSubview(resultTextLabel)
        NSLayoutConstraint.activate([
            resultTextLabel.topAnchor.constraint(equalTo: resultCard.topAnchor, constant: 9),
            resultTextLabel.bottomAnchor.constraint(equalTo: resultCard.bottomAnchor, constant: -9),
            resultTextLabel.leadingAnchor.constraint(equalTo: resultCard.leadingAnchor, constant: 10),
            resultTextLabel.trailingAnchor.constraint(equalTo: resultCard.trailingAnchor, constant: -10),
        ])

        dynamicCardsStack.axis = .vertical
        dynamicCardsStack.spacing = 6
    }

    private func configureHeaderChromeButton(
        _ button: UIButton,
        symbol: String,
        accessibilityLabel: String,
        identifier: String,
        action: Selector
    ) {
        button.translatesAutoresizingMaskIntoConstraints = false
        button.setImage(MarcoSymbols.image(symbol, pointSize: 11.5, weight: .bold), for: .normal)
        button.tintColor = UIColor.white.withAlphaComponent(0.86)
        button.backgroundColor = UIColor.white.withAlphaComponent(0.10)
        button.layer.cornerRadius = 13
        button.accessibilityLabel = accessibilityLabel
        button.accessibilityIdentifier = identifier
        button.addTarget(self, action: action, for: .touchUpInside)
        NSLayoutConstraint.activate([
            button.widthAnchor.constraint(equalToConstant: 26),
            button.heightAnchor.constraint(equalToConstant: 26),
        ])
    }

    // MARK: - Free 2D Drag & Safe-Area / Hinge / Magnetic Clamping

    private func setupGesturesAndKeyboardObservers() {
        let headerPan = UIPanGestureRecognizer(target: self, action: #selector(handleDragPan(_:)))
        headerBar.addGestureRecognizer(headerPan)

        let pillPan = UIPanGestureRecognizer(target: self, action: #selector(handleDragPan(_:)))
        collapsedContainer.addGestureRecognizer(pillPan)

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleKeyboardWillChangeFrame(_:)),
            name: UIResponder.keyboardWillChangeFrameNotification,
            object: nil
        )
    }

    @objc private func handleDragPan(_ recognizer: UIPanGestureRecognizer) {
        switch recognizer.state {
        case .began:
            dragStartOrigin = floatingCardSurface.frame.origin
        case .changed:
            let delta = recognizer.translation(in: self)
            var next = floatingCardSurface.frame
            next.origin = CGPoint(x: dragStartOrigin.x + delta.x, y: dragStartOrigin.y + delta.y)
            floatingCardSurface.frame = clampedFrame(for: next, snapPillToEdge: false)
        case .ended, .cancelled, .failed:
            let vel = recognizer.velocity(in: self)
            var projected = floatingCardSurface.frame
            projected.origin.x += max(-90, min(90, vel.x * 0.08))
            projected.origin.y += max(-70, min(70, vel.y * 0.06))
            let snapped = clampedFrame(for: projected, snapPillToEdge: displayMode == .collapsedPill)
            dockedToLeadingEdge = (snapped.midX < bounds.midX)
            UIView.animate(
                withDuration: 0.24,
                delay: 0,
                usingSpringWithDamping: 0.82,
                initialSpringVelocity: 0.4,
                options: [.allowUserInteraction, .beginFromCurrentState]
            ) {
                self.floatingCardSurface.frame = snapped
            }
        default:
            break
        }
    }

    @objc private func handleKeyboardWillChangeFrame(_ note: Notification) {
        guard let endVal = note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? NSValue else {
            return
        }
        let endInSelf = convert(endVal.cgRectValue, from: nil)
        let overlap = max(0, bounds.maxY - endInSelf.minY)
        keyboardOverlapHeight = overlap
        guard !isHidden else { return }
        clampCardFrameToSafeBounds(animated: true)
    }

    private func effectiveSafeAreaInsets() -> UIEdgeInsets {
        var insets = safeAreaInsets
        insets.top = max(insets.top, 8)
        insets.bottom = max(insets.bottom, 8) + keyboardOverlapHeight
        insets.left = max(insets.left, 8)
        insets.right = max(insets.right, 8)
        return insets
    }

    private func desiredCardSize(for mode: DisplayMode) -> CGSize {
        let safe = effectiveSafeAreaInsets()
        let availW = max(200, bounds.width - safe.left - safe.right - 16)
        let availH = max(140, bounds.height - safe.top - safe.bottom - 16)
        let isPad = traitCollection.userInterfaceIdiom == .pad

        switch mode {
        case .collapsedPill:
            return CGSize(width: 142, height: 40)
        case .compactWindow:
            let w: CGFloat = isPad ? 356 : 316
            let h: CGFloat = isPad ? 302 : 254
            return CGSize(width: min(w, availW), height: min(h, availH))
        case .expandedWindow:
            let w: CGFloat = isPad ? 418 : 368
            let h: CGFloat = isPad ? 436 : 338
            return CGSize(width: min(w, availW), height: min(h, availH))
        }
    }

    private func clampedFrame(for proposed: CGRect, snapPillToEdge: Bool) -> CGRect {
        guard bounds.width > 40, bounds.height > 40 else { return proposed }
        let safe = effectiveSafeAreaInsets()
        let minX = safe.left + 8
        let maxX = max(minX, bounds.width - safe.right - proposed.width - 8)
        let minY = safe.top + 8
        let maxY = max(minY, bounds.height - safe.bottom - proposed.height - 8)

        var x = min(max(proposed.origin.x, minX), maxX)
        let y = min(max(proposed.origin.y, minY), maxY)

        if snapPillToEdge {
            x = (proposed.midX < bounds.midX) ? minX : maxX
        }

        var rect = CGRect(x: x, y: y, width: proposed.width, height: proposed.height)
        if !hingeAvoidanceRect.isEmpty && rect.intersects(hingeAvoidanceRect) {
            if rect.midY < hingeAvoidanceRect.midY && hingeAvoidanceRect.minY - rect.height >= minY {
                rect.origin.y = hingeAvoidanceRect.minY - rect.height - 6
            } else if hingeAvoidanceRect.maxY + rect.height <= maxY + rect.height {
                rect.origin.y = min(maxY, hingeAvoidanceRect.maxY + 6)
            }
        }
        return rect
    }

    private func clampCardFrameToSafeBounds(animated: Bool) {
        let size = desiredCardSize(for: displayMode)
        var target = floatingCardSurface.frame
        target.size = size
        target = clampedFrame(for: target, snapPillToEdge: displayMode == .collapsedPill)
        if animated {
            UIView.animate(withDuration: 0.22, delay: 0, options: [.allowUserInteraction, .beginFromCurrentState]) {
                self.floatingCardSurface.frame = target
            }
        } else {
            floatingCardSurface.frame = target
        }
    }

    private func applyDisplayMode(_ nextMode: DisplayMode, animated: Bool) {
        let prevCenter = floatingCardSurface.center
        displayMode = nextMode
        let nextSize = desiredCardSize(for: nextMode)
        var nextFrame = CGRect(
            x: prevCenter.x - nextSize.width * 0.5,
            y: floatingCardSurface.frame.minY,
            width: nextSize.width,
            height: nextSize.height
        )
        if nextMode == .collapsedPill {
            dockedToLeadingEdge = (prevCenter.x < bounds.midX)
        }
        nextFrame = clampedFrame(for: nextFrame, snapPillToEdge: nextMode == .collapsedPill)

        let isPill = (nextMode == .collapsedPill)
        floatingCardSurface.cornerRadius = isPill ? 20 : 18
        let expandSymbol = (nextMode == .expandedWindow)
            ? "arrow.down.right.and.arrow.up.left"
            : "arrow.up.left.and.arrow.down.right"
        expandToggleButton.setImage(MarcoSymbols.image(expandSymbol, pointSize: 11.5, weight: .bold), for: .normal)

        let updates = {
            self.floatingCardSurface.frame = nextFrame
            self.collapsedContainer.isHidden = !isPill
            self.windowContainer.isHidden = isPill
            self.collapsedContainer.alpha = isPill ? 1 : 0
            self.windowContainer.alpha = isPill ? 0 : 1
        }
        if animated {
            collapsedContainer.isHidden = false
            windowContainer.isHidden = false
            UIView.animate(
                withDuration: 0.25,
                delay: 0,
                usingSpringWithDamping: 0.85,
                initialSpringVelocity: 0.35,
                options: [.allowUserInteraction, .beginFromCurrentState],
                animations: updates
            ) { _ in
                let currentIsPill = (self.displayMode == .collapsedPill)
                self.collapsedContainer.isHidden = !currentIsPill
                self.windowContainer.isHidden = currentIsPill
            }
        } else {
            updates()
        }
    }

    // MARK: - Chrome & Tab Content Rendering

    private func refreshAllTabChrome() {
        updateHeaderAndLiveControls()
        for (tab, btn) in tabButtons {
            let selected = (tab == activeTab)
            btn.backgroundColor = selected
                ? MarcoColors.accentTint.withAlphaComponent(0.92)
                : UIColor.white.withAlphaComponent(0.08)
            btn.setTitleColor(selected ? .white : UIColor.white.withAlphaComponent(0.76), for: .normal)
        }
        let isQA = (activeTab == .watchQA)
        qaInputContainer.isHidden = !isQA
        qaInputContainer.alpha = isQA ? 1.0 : 0.0
        qaInputHeightConstraint?.constant = isQA ? 34 : 0
        bodyBottomConstraint?.constant = isQA ? -6 : 0
        rebuildActiveTabBody()
    }

    private func updateHeaderAndLiveControls() {
        let isLiveOn = telemetry.isRealTimeSubtitleActive
        let green = UIColor(red: 0.22, green: 0.88, blue: 0.54, alpha: 1.0)
        let idle = UIColor.white.withAlphaComponent(0.35)

        collapsedPulseDot.backgroundColor = isLiveOn ? green : idle
        collapsedTitleLabel.text = isLiveOn
            ? (telemetry.translatedCueCount > 0 ? "精译中 · \(telemetry.translatedCueCount)" : "AI 精译中")
            : "AI 伴看"

        let epSuffix = telemetry.episodeName.isEmpty ? "" : " · \(telemetry.episodeName)"
        headerTitleLabel.text = telemetry.workTitle.isEmpty
            ? "AI 观影伴侣"
            : "AI 伴看\(epSuffix)"

        liveStatusDot.backgroundColor = isLiveOn ? green : idle
        if !telemetry.statusHint.isEmpty {
            liveStatusLabel.text = telemetry.statusHint
        } else if isLiveOn {
            if telemetry.isRefiningSubtitles {
                liveStatusLabel.text = "正在优先精译当前片段（已完成 \(telemetry.translatedCueCount) 句）"
            } else if telemetry.translatedCueCount > 0 {
                liveStatusLabel.text = "实时双语精译运行中 · 已精译 \(telemetry.translatedCueCount) 句"
            } else {
                liveStatusLabel.text = "实时监听对白队列中，出现字幕即自动双语精译"
            }
        } else {
            liveStatusLabel.text = "一键开启边播边译（不中断请求队列，自动衔接前后文）"
        }

        liveTranslateToggleButton.setTitle(isLiveOn ? "关闭精译" : "开启实时精译", for: .normal)
        liveTranslateToggleButton.backgroundColor = isLiveOn
            ? UIColor.white.withAlphaComponent(0.14)
            : MarcoColors.accentTint
        liveTranslateToggleButton.setTitleColor(.white, for: .normal)

        for (style, btn) in styleChipButtons {
            let active = (style == telemetry.subtitleStyle)
            btn.backgroundColor = active
                ? MarcoColors.accentTint.withAlphaComponent(0.30)
                : UIColor.white.withAlphaComponent(0.06)
            btn.layer.borderWidth = active ? 1.0 : 0.5
            btn.layer.borderColor = active
                ? MarcoColors.accentTint.withAlphaComponent(0.85).cgColor
                : UIColor.white.withAlphaComponent(0.14).cgColor
            btn.setTitleColor(active ? .white : UIColor.white.withAlphaComponent(0.75), for: .normal)
        }

        let noSoftTrack = !telemetry.hasSoftSubtitleTrack && transcriptEntries.isEmpty
        missingTrackBannerButton.isHidden = !noSoftTrack
        if noSoftTrack {
            missingTrackBannerButton.setTitle("当前片源暂无内嵌软字幕 · 点此一键搜挂在线字幕并自动精译", for: .normal)
        }
    }

    private func rebuildActiveTabBody() {
        for sub in bodyStackView.arrangedSubviews {
            bodyStackView.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }
        for sub in quickChipsStack.arrangedSubviews {
            quickChipsStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }
        for sub in dynamicCardsStack.arrangedSubviews {
            dynamicCardsStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }

        switch activeTab {
        case .liveTranslate:
            bodyStackView.addArrangedSubview(liveMasterRow)
            bodyStackView.addArrangedSubview(styleChipsStack)
            if !missingTrackBannerButton.isHidden {
                bodyStackView.addArrangedSubview(missingTrackBannerButton)
            }
            if !explanationCard.isHidden {
                bodyStackView.addArrangedSubview(explanationCard)
            }
            bodyStackView.addArrangedSubview(transcriptStack)
            rebuildTranscriptRows()

        case .sceneGuide:
            addQuickChip(title: "🎬 解读当前片段", isAccent: true) { [weak self] in
                self?.runLiveSceneInsight()
            }
            addQuickChip(title: "🛡️ 无剧透前情") { [weak self] in
                self?.runEpisodeSpoilerFreeRecap()
            }
            addQuickChip(title: "✨ 零剧透看点") { [weak self] in
                self?.runWorkWatchBrief()
            }
            bodyStackView.addArrangedSubview(quickChipsScrollView)
            bodyStackView.addArrangedSubview(loadingRow)
            resultTextLabel.text = lastSceneResultText.isEmpty
                ? "轻点上方「解读当前片段」，AI 将结合当前播放时间点（\(RealtimeAiSubtitleTranslator.formatTimestamp(ms: telemetry.positionMs))）与刚刚出现的真实字幕对白为您实时解读，零剧透不挡画面。"
                : lastSceneResultText
            bodyStackView.addArrangedSubview(resultCard)

        case .moodCurator:
            let currentTitle = telemetry.workTitle
            let similarPrompt = currentTitle.isEmpty
                ? "契合我近期口味的高分口碑佳作"
                : "与《\(currentTitle)》气质和叙事氛围相近的高分佳作"
            addQuickChip(title: "✨ 同款氛围", isAccent: true) { [weak self] in
                self?.runMoodCurator(prompt: similarPrompt)
            }
            addQuickChip(title: "🧠 烧脑反转") { [weak self] in
                self?.runMoodCurator(prompt: "悬疑烧脑、高能反转、节奏紧凑的佳作")
            }
            addQuickChip(title: "🍚 轻松下饭") { [weak self] in
                self?.runMoodCurator(prompt: "轻松幽默、解压下饭的喜剧或日常剧集")
            }
            addQuickChip(title: "🔥 高燃爽片") { [weak self] in
                self?.runMoodCurator(prompt: "动作凌厉、节奏高燃的视觉大片")
            }
            addQuickChip(title: "🌙 深夜治愈") { [weak self] in
                self?.runMoodCurator(prompt: "温暖治愈、情感细腻的深夜口碑佳作")
            }
            bodyStackView.addArrangedSubview(quickChipsScrollView)
            bodyStackView.addArrangedSubview(loadingRow)
            resultTextLabel.text = lastMoodPortraitText.isEmpty
                ? "悬浮情绪策展：不退出当前播放，一键按氛围生成私人片单，并在当前片源站内直接匹配可播条目。"
                : lastMoodPortraitText
            bodyStackView.addArrangedSubview(resultCard)
            rebuildCuratedPickCards()
            bodyStackView.addArrangedSubview(dynamicCardsStack)

        case .watchQA:
            addQuickChip(title: "刚才那句什么意思？", isAccent: true) { [weak self] in
                self?.submitWatchQuestion("结合上下文，刚刚出现的台词潜台词或梗是什么意思？")
            }
            addQuickChip(title: "梳理当前人物关系") { [weak self] in
                self?.submitWatchQuestion("不剧透后续剧情，帮我梳理目前出场主要人物的立场和关系。")
            }
            addQuickChip(title: "科普设定与伏笔") { [weak self] in
                self?.submitWatchQuestion("不剧透结局，讲讲这一段的背景设定与前面的伏笔呼应。")
            }
            bodyStackView.addArrangedSubview(quickChipsScrollView)
            bodyStackView.addArrangedSubview(loadingRow)
            resultTextLabel.text = lastQaResultText.isEmpty
                ? "已自动绑定当前播放时间点与最近 10 句实时对白，直接点选快捷问题或在下方输入即可。"
                : lastQaResultText
            bodyStackView.addArrangedSubview(resultCard)

        case .diagnostics:
            addQuickChip(title: "🩺 AI 智能诊断", isAccent: true) { [weak self] in
                self?.runPlaybackDiagnostics()
            }
            addQuickChip(title: "⚡ 极速重连缓冲") { [weak self] in
                self?.onExecuteDiagnosticFix?(.fastReconnectStream)
            }
            addQuickChip(title: "🎙️ 增强人声对白") { [weak self] in
                self?.onExecuteDiagnosticFix?(.toggleVocalBoost)
            }
            bodyStackView.addArrangedSubview(quickChipsScrollView)
            bodyStackView.addArrangedSubview(loadingRow)

            let errSummary = telemetry.lastErrorMessage.isEmpty
                ? (telemetry.isBuffering ? "正在缓冲中" : "播放流运行正常")
                : telemetry.lastErrorMessage
            let headerTelemetry = "内核：\(telemetry.engineLabel) · 规格：\(telemetry.mediaFormatLabel.isEmpty ? "自动探测" : telemetry.mediaFormatLabel)\n状态：\(errSummary)"
            resultTextLabel.text = lastDiagnosticText.isEmpty
                ? "\(headerTelemetry)\n\n遇到掉帧、音画不同步、黑屏无声或缓冲慢？点上方「AI 智能诊断」或直接一键执行下方修复动作："
                : "\(headerTelemetry)\n\n\(lastDiagnosticText)"
            bodyStackView.addArrangedSubview(resultCard)
            rebuildDiagnosticActionButtons()
            bodyStackView.addArrangedSubview(dynamicCardsStack)
        }
    }

    private func rebuildTranscriptRows() {
        for sub in transcriptStack.arrangedSubviews {
            transcriptStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }

        let recent = Array(transcriptEntries.suffix(displayMode == .expandedWindow ? 10 : 6).reversed())
        if recent.isEmpty {
            let emptyLabel = UILabel()
            emptyLabel.font = UIFont.systemFont(ofSize: 11.5)
            emptyLabel.textColor = UIColor.white.withAlphaComponent(0.56)
            emptyLabel.numberOfLines = 0
            emptyLabel.text = telemetry.hasSoftSubtitleTrack
                ? "等待对白出现…开启「实时精译」后，每一句原文字幕与 AI 精译双语都将实时滚动呈现在此，点任意台词可一键解析俚语与潜台词。"
                : "当前视频未检出软字幕轨。可点上方横幅自动搜挂在线字幕，或点下方手动搜索外挂字幕后实时双语精译。"
            transcriptStack.addArrangedSubview(emptyLabel)

            let manualSearchBtn = makeCompactActionRowButton(
                title: "手动搜索并挂载在线字幕（自动衔接精译）",
                symbol: "magnifyingglass"
            ) { [weak self] in
                self?.onRequestManualSubtitleSearch?()
            }
            transcriptStack.addArrangedSubview(manualSearchBtn)
            return
        }

        for entry in recent {
            let card = UIView()
            card.backgroundColor = UIColor.white.withAlphaComponent(0.06)
            card.layer.cornerRadius = 10
            card.layer.cornerCurve = .continuous

            let timeBtn = UIButton(type: .custom)
            timeBtn.translatesAutoresizingMaskIntoConstraints = false
            timeBtn.setTitle(entry.formattedTimestamp, for: .normal)
            timeBtn.setTitleColor(MarcoColors.accentTint, for: .normal)
            timeBtn.titleLabel?.font = UIFont.monospacedDigitSystemFont(ofSize: 10.5, weight: .semibold)
            let seekMs = entry.timestampMs
            timeBtn.addActionForControlEvent { [weak self] in
                MarcoHaptics.selection()
                self?.onSeekToTimestampMs?(seekMs)
            }

            let explainBtn = UIButton(type: .custom)
            explainBtn.translatesAutoresizingMaskIntoConstraints = false
            explainBtn.setTitle("💡 台词梗解析", for: .normal)
            explainBtn.setTitleColor(UIColor.white.withAlphaComponent(0.82), for: .normal)
            explainBtn.titleLabel?.font = UIFont.systemFont(ofSize: 10.5, weight: .semibold)
            explainBtn.backgroundColor = UIColor.white.withAlphaComponent(0.10)
            explainBtn.layer.cornerRadius = 8
            explainBtn.contentEdgeInsets = UIEdgeInsets(top: 3, left: 7, bottom: 3, right: 7)
            explainBtn.addActionForControlEvent { [weak self] in
                MarcoHaptics.selection()
                self?.runExplainDialogueEntry(entry)
            }

            let textLabel = UILabel()
            textLabel.translatesAutoresizingMaskIntoConstraints = false
            textLabel.numberOfLines = 3
            textLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
            textLabel.textColor = .white
            if !entry.translatedText.isEmpty && entry.translatedText != entry.sourceText {
                textLabel.text = "\(entry.translatedText)\n\(entry.sourceText)"
            } else if telemetry.isRealTimeSubtitleActive && !entry.isRefined {
                textLabel.text = "\(entry.sourceText)\n⏳ AI 实时精译中…"
            } else {
                textLabel.text = entry.sourceText
            }

            card.addSubview(timeBtn)
            card.addSubview(explainBtn)
            card.addSubview(textLabel)

            NSLayoutConstraint.activate([
                timeBtn.topAnchor.constraint(equalTo: card.topAnchor, constant: 6),
                timeBtn.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 8),

                explainBtn.centerYAnchor.constraint(equalTo: timeBtn.centerYAnchor),
                explainBtn.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -8),

                textLabel.topAnchor.constraint(equalTo: timeBtn.bottomAnchor, constant: 4),
                textLabel.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 8),
                textLabel.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -8),
                textLabel.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -7),
            ])
            transcriptStack.addArrangedSubview(card)
        }
    }

    private func rebuildCuratedPickCards() {
        for item in curatedItems {
            let card = UIView()
            card.backgroundColor = UIColor.white.withAlphaComponent(0.07)
            card.layer.cornerRadius = 11
            card.layer.cornerCurve = .continuous

            let titleLabel = UILabel()
            titleLabel.translatesAutoresizingMaskIntoConstraints = false
            titleLabel.font = UIFont.systemFont(ofSize: 12, weight: .bold)
            titleLabel.textColor = .white
            let yearText = item.pick.year.isEmpty ? "" : " (\(item.pick.year))"
            let tagText = item.pick.moodTag.isEmpty ? "" : " · \(item.pick.moodTag)"
            titleLabel.text = "\(item.pick.title)\(yearText)\(tagText)"
            titleLabel.numberOfLines = 1

            let reasonLabel = UILabel()
            reasonLabel.translatesAutoresizingMaskIntoConstraints = false
            reasonLabel.font = UIFont.systemFont(ofSize: 11)
            reasonLabel.textColor = UIColor.white.withAlphaComponent(0.75)
            reasonLabel.numberOfLines = 2
            reasonLabel.text = item.pick.reason

            let actionBtn = UIButton(type: .custom)
            actionBtn.translatesAutoresizingMaskIntoConstraints = false
            actionBtn.titleLabel?.font = UIFont.systemFont(ofSize: 11, weight: .bold)
            actionBtn.layer.cornerRadius = 10
            actionBtn.contentEdgeInsets = UIEdgeInsets(top: 5, left: 9, bottom: 5, right: 9)
            actionBtn.setContentHuggingPriority(.required, for: .horizontal)
            actionBtn.setContentCompressionResistancePriority(.required, for: .horizontal)

            if let matched = item.matchedVideo {
                actionBtn.setTitle("▶ 立即播放", for: .normal)
                actionBtn.backgroundColor = MarcoColors.accentTint
                actionBtn.setTitleColor(.white, for: .normal)
                actionBtn.addActionForControlEvent { [weak self] in
                    MarcoHaptics.selection()
                    self?.onPlayCuratedVideo?(matched)
                }
            } else {
                actionBtn.setTitle("站内检索", for: .normal)
                actionBtn.backgroundColor = UIColor.white.withAlphaComponent(0.14)
                actionBtn.setTitleColor(.white, for: .normal)
                let query = item.pick.title
                actionBtn.addActionForControlEvent { [weak self] in
                    MarcoHaptics.selection()
                    self?.onSearchCuratedTitle?(query)
                }
            }

            card.addSubview(titleLabel)
            card.addSubview(reasonLabel)
            card.addSubview(actionBtn)

            NSLayoutConstraint.activate([
                titleLabel.topAnchor.constraint(equalTo: card.topAnchor, constant: 8),
                titleLabel.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 10),
                titleLabel.trailingAnchor.constraint(lessThanOrEqualTo: actionBtn.leadingAnchor, constant: -8),

                reasonLabel.topAnchor.constraint(equalTo: titleLabel.bottomAnchor, constant: 3),
                reasonLabel.leadingAnchor.constraint(equalTo: titleLabel.leadingAnchor),
                reasonLabel.trailingAnchor.constraint(lessThanOrEqualTo: actionBtn.leadingAnchor, constant: -8),
                reasonLabel.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -8),

                actionBtn.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -8),
                actionBtn.centerYAnchor.constraint(equalTo: card.centerYAnchor),
            ])
            dynamicCardsStack.addArrangedSubview(card)
        }
    }

    private func rebuildDiagnosticActionButtons() {
        var actions: [DiagnosticQuickFixAction] = suggestedFixActions
        for fallback in [
            DiagnosticQuickFixAction.fastReconnectStream,
            .switchToMpvHardware,
            .switchToSoftwareDecode,
            .switchToAvPlayer,
            .toggleVocalBoost,
        ] where !actions.contains(fallback) {
            actions.append(fallback)
        }
        if telemetry.hasBackupLines && !actions.contains(.switchBackupLine) {
            actions.insert(.switchBackupLine, at: min(1, actions.count))
        }
        if !actions.contains(.autoHuntDanmu) {
            actions.append(.autoHuntDanmu)
        }

        for fix in actions.prefix(5) {
            let isRecommended = suggestedFixActions.contains(fix)
            let title = isRecommended ? "推荐 · \(fix.titleZh)" : fix.titleZh
            let btn = makeCompactActionRowButton(
                title: title,
                symbol: fix.symbolName,
                isAccent: isRecommended
            ) { [weak self] in
                MarcoHaptics.selection()
                self?.onExecuteDiagnosticFix?(fix)
            }
            dynamicCardsStack.addArrangedSubview(btn)
        }
    }

    private func addQuickChip(title: String, isAccent: Bool = false, action: @escaping () -> Void) {
        let btn = UIButton(type: .custom)
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
        btn.setTitle(title, for: .normal)
        btn.setTitleColor(.white, for: .normal)
        btn.backgroundColor = isAccent
            ? MarcoColors.accentTint.withAlphaComponent(0.32)
            : UIColor.white.withAlphaComponent(0.10)
        btn.layer.cornerRadius = 11
        btn.layer.cornerCurve = .continuous
        btn.layer.borderWidth = 0.5
        btn.layer.borderColor = isAccent
            ? MarcoColors.accentTint.withAlphaComponent(0.80).cgColor
            : UIColor.white.withAlphaComponent(0.16).cgColor
        btn.contentEdgeInsets = UIEdgeInsets(top: 5, left: 10, bottom: 5, right: 10)
        btn.addActionForControlEvent {
            MarcoHaptics.selection()
            action()
        }
        quickChipsStack.addArrangedSubview(btn)
    }

    private func makeCompactActionRowButton(
        title: String,
        symbol: String,
        isAccent: Bool = false,
        action: @escaping () -> Void
    ) -> UIButton {
        let btn = UIButton(type: .custom)
        btn.contentHorizontalAlignment = .leading
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        btn.setTitle("  \(title)", for: .normal)
        btn.setImage(MarcoSymbols.image(symbol, pointSize: 11.5, weight: .semibold), for: .normal)
        btn.tintColor = isAccent ? MarcoColors.accentTint : UIColor.white.withAlphaComponent(0.85)
        btn.setTitleColor(.white, for: .normal)
        btn.backgroundColor = isAccent
            ? MarcoColors.accentTint.withAlphaComponent(0.22)
            : UIColor.white.withAlphaComponent(0.08)
        btn.layer.cornerRadius = 10
        btn.layer.borderWidth = 0.5
        btn.layer.borderColor = isAccent
            ? MarcoColors.accentTint.withAlphaComponent(0.65).cgColor
            : UIColor.white.withAlphaComponent(0.14).cgColor
        btn.contentEdgeInsets = UIEdgeInsets(top: 7, left: 10, bottom: 7, right: 10)
        btn.addActionForControlEvent(action)
        return btn
    }

    // MARK: - AI Task Execution

    private func triggerDefaultActionForCurrentTabIfEmpty() {
        switch activeTab {
        case .liveTranslate:
            break
        case .sceneGuide:
            if lastSceneResultText.isEmpty { runLiveSceneInsight() }
        case .moodCurator:
            if curatedItems.isEmpty && lastMoodPortraitText.isEmpty {
                let title = telemetry.workTitle
                let prompt = title.isEmpty
                    ? "契合我近期口味的高口碑佳作"
                    : "与《\(title)》风格氛围相近的高分佳作"
                runMoodCurator(prompt: prompt)
            }
        case .watchQA:
            break
        case .diagnostics:
            if lastDiagnosticText.isEmpty && !telemetry.lastErrorMessage.isEmpty {
                runPlaybackDiagnostics()
            }
        }
    }

    private func setLoading(_ loading: Bool, message: String = "AI 正在分析…") {
        loadingRow.isHidden = !loading
        loadingLabel.text = message
        if loading {
            loadingSpinner.startAnimating()
        } else {
            loadingSpinner.stopAnimating()
        }
    }

    private func runExplainDialogueEntry(_ entry: DialogueTranscriptEntry) {
        activeSlangTask?.cancel()
        explanationCard.isHidden = false
        explanationLabel.text = "⏳ 正在解析「\(entry.sourceText)」的语境与台词梗…"
        if explanationCard.superview == nil {
            rebuildActiveTabBody()
        }
        let snap = telemetry
        activeSlangTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let res = try await self.translator.explainDialogueCue(
                    cueText: entry.sourceText,
                    translatedText: entry.translatedText,
                    workTitle: snap.workTitle,
                    episodeName: snap.episodeName,
                    timestampMs: entry.timestampMs,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.explanationCard.isHidden = false
                    self.explanationLabel.text = """
                    💡 台词：\(res.sourceText)
                    • 地道释义：\(res.literalMeaningZh)
                    • 剧情潜台词：\(res.contextAndSubtextZh)
                    • 语境/文化梗：\(res.culturalOrSlangNoteZh)
                    """
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.explanationLabel.text = "解析失败：\(AiService.redactSecret(error.localizedDescription))"
                }
            }
        }
    }

    private func runLiveSceneInsight() {
        activeAiTask?.cancel()
        let snap = telemetry
        let spoilerFree = AppStateStore.shared.storage.aiConfig().spoilerFreeRecapEnabled
        setLoading(true, message: "正在结合 \(RealtimeAiSubtitleTranslator.formatTimestamp(ms: snap.positionMs)) 实时对白解读…")
        activeAiTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let insight = try await self.translator.analyzeCurrentScene(
                    workTitle: snap.workTitle,
                    episodeName: snap.episodeName,
                    episodeNumber: snap.episodeNumber,
                    timestampMs: snap.positionMs,
                    overview: snap.overview,
                    spoilerFree: spoilerFree,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    self.lastSceneResultText = """
                    🎬 片段导览 @ \(insight.timestampLabel) · \(insight.emotionToneZh)
                    \(insight.sceneSummaryZh)

                    🔍 潜台词与细节伏笔：
                    \(insight.subtextAndForeshadowingZh)
                    """
                    if self.activeTab == .sceneGuide {
                        self.resultTextLabel.text = self.lastSceneResultText
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    let msg = "片段导览生成失败：\(AiService.redactSecret(error.localizedDescription))"
                    self.lastSceneResultText = msg
                    if self.activeTab == .sceneGuide {
                        self.resultTextLabel.text = msg
                    }
                }
            }
        }
    }

    private func runEpisodeSpoilerFreeRecap() {
        activeAiTask?.cancel()
        let snap = telemetry
        setLoading(true, message: "正在生成严守边界的前情与人物图谱…")
        activeAiTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let companion = try await self.aiService.generateEpisodeCompanion(
                    title: snap.workTitle,
                    year: snap.year,
                    currentEpisodeNumber: max(1, snap.episodeNumber),
                    overview: snap.overview,
                    includeCurrentEpisodePostWatch: false,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    var lines: [String] = [
                        "🛡️ 防剧透边界：\(companion.boundaryLabel)",
                        companion.recap,
                    ]
                    if !companion.characters.isEmpty {
                        lines.append("\n👥 核心人物关系：")
                        for c in companion.characters.prefix(5) {
                            let role = c.factionOrRole.isEmpty ? "" : "（\(c.factionOrRole)）"
                            lines.append("• \(c.name)\(role)：\(c.summary)")
                        }
                    }
                    if !companion.trivia.isEmpty {
                        lines.append("\n🎞️ 幕后看点：\(companion.trivia)")
                    }
                    self.lastSceneResultText = lines.joined(separator: "\n")
                    if self.activeTab == .sceneGuide {
                        self.resultTextLabel.text = self.lastSceneResultText
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    let msg = "前情导览生成失败：\(AiService.redactSecret(error.localizedDescription))"
                    self.lastSceneResultText = msg
                    if self.activeTab == .sceneGuide {
                        self.resultTextLabel.text = msg
                    }
                }
            }
        }
    }

    private func runWorkWatchBrief() {
        activeAiTask?.cancel()
        let snap = telemetry
        setLoading(true, message: "正在提炼零剧透看点…")
        activeAiTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let brief = try await self.aiService.generateWatchBrief(
                    title: snap.workTitle,
                    year: snap.year,
                    overview: snap.overview,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    var lines: [String] = ["✨ \(brief.oneLineHook)"]
                    for item in brief.highlights.prefix(3) {
                        lines.append("• \(item)")
                    }
                    if !brief.viewingNote.isEmpty {
                        lines.append("\n💡 观赏贴士：\(brief.viewingNote)")
                    }
                    self.lastSceneResultText = lines.joined(separator: "\n")
                    if self.activeTab == .sceneGuide {
                        self.resultTextLabel.text = self.lastSceneResultText
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    let msg = "看点生成失败：\(AiService.redactSecret(error.localizedDescription))"
                    self.lastSceneResultText = msg
                    if self.activeTab == .sceneGuide {
                        self.resultTextLabel.text = msg
                    }
                }
            }
        }
    }

    private func runMoodCurator(prompt: String) {
        activeAiTask?.cancel()
        let snap = telemetry
        let store = AppStateStore.shared
        let historyTitles = store.storage.watchHistory().prefix(12).map(\.title)
        let favItems = snap.isPrivateSpace ? store.storage.privateFavorites() : store.storage.favorites()
        let favTitles = favItems.prefix(12).map(\.title)
        let catalogVideos = store.activeSiteHomeVideos
        let catalogTitles = catalogVideos.prefix(50).map(\.title)
        let activeSiteSnap = store.activeSite

        setLoading(true, message: "正在按情绪策展并匹配片库…")
        activeAiTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let curated = try await self.aiService.curateMoodWatchlist(
                    recentHistoryTitles: Array(historyTitles),
                    favoriteTitles: Array(favTitles),
                    availableCatalogTitles: Array(catalogTitles),
                    moodPrompt: prompt,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }

                // Cross-match curated picks against home catalog & active site quick search (up to 3 lookups)
                var resolvedItems: [CuratedPlayableItem] = []
                for pick in curated.picks.prefix(5) {
                    let cleanPick = pick.title.trimmingCharacters(in: .whitespacesAndNewlines)
                    let localHit = catalogVideos.first {
                        $0.title == cleanPick || $0.title.localizedCaseInsensitiveContains(cleanPick)
                    }
                    if let localHit {
                        resolvedItems.append(CuratedPlayableItem(pick: pick, matchedVideo: localHit))
                    } else if let site = activeSiteSnap,
                              resolvedItems.filter({ $0.matchedVideo != nil }).count < 3,
                              let searched = try? await store.cmsClient.search(
                                  site: site,
                                  keyword: cleanPick,
                                  page: 1,
                                  storage: store.storage
                              ).first
                    {
                        resolvedItems.append(CuratedPlayableItem(pick: pick, matchedVideo: searched))
                    } else {
                        resolvedItems.append(CuratedPlayableItem(pick: pick, matchedVideo: nil))
                    }
                }
                guard !Task.isCancelled else { return }

                await MainActor.run {
                    self.setLoading(false)
                    self.lastMoodPortraitText = "🎞️ 口味画像：\(curated.tastePortrait)"
                    self.curatedItems = resolvedItems
                    if self.activeTab == .moodCurator {
                        self.rebuildActiveTabBody()
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    let msg = "情绪策展失败：\(AiService.redactSecret(error.localizedDescription))"
                    self.lastMoodPortraitText = msg
                    if self.activeTab == .moodCurator {
                        self.resultTextLabel.text = msg
                    }
                }
            }
        }
    }

    private func submitWatchQuestion(_ rawQuestion: String) {
        let q = rawQuestion.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        qaTextField.text = ""
        qaTextField.resignFirstResponder()
        activeAiTask?.cancel()

        let snap = telemetry
        let previous = qaTurns
        let spoilerFree = AppStateStore.shared.storage.aiConfig().spoilerFreeRecapEnabled
        setLoading(true, message: "正在结合当前画面进度思考…")

        activeAiTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let ans = try await self.translator.askContextualWatchQuestion(
                    question: q,
                    workTitle: snap.workTitle,
                    episodeName: snap.episodeName,
                    episodeNumber: snap.episodeNumber,
                    timestampMs: snap.positionMs,
                    overview: snap.overview,
                    spoilerFree: spoilerFree,
                    previousTurns: previous,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    self.qaTurns.append((ans.question, ans.answerZh))
                    if self.qaTurns.count > 4 {
                        self.qaTurns.removeFirst(self.qaTurns.count - 4)
                    }
                    self.lastQaResultText = self.qaTurns.reversed().map {
                        "🙋 \($0.0)\n✨ \($0.1)"
                    }.joined(separator: "\n\n")
                    if self.activeTab == .watchQA {
                        self.resultTextLabel.text = self.lastQaResultText
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    let msg = "回答失败：\(AiService.redactSecret(error.localizedDescription))"
                    self.lastQaResultText = msg
                    if self.activeTab == .watchQA {
                        self.resultTextLabel.text = msg
                    }
                }
            }
        }
    }

    private func runPlaybackDiagnostics() {
        activeAiTask?.cancel()
        let snap = telemetry
        let rawIssue = snap.lastErrorMessage.isEmpty
            ? (snap.isBuffering ? "视频正在缓冲或网络抖动" : "用户主动发起播放流畅度、音画同步与解码健康度巡检")
            : snap.lastErrorMessage
        setLoading(true, message: "正在分析播放内核与流媒体链路…")
        activeAiTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let report = try await self.aiService.diagnosePlaybackIssue(
                    rawErrorText: rawIssue,
                    engineName: snap.engineLabel,
                    mediaFormatHint: snap.mediaFormatLabel,
                    hasBackupLines: snap.hasBackupLines,
                    isPrivateSpace: snap.isPrivateSpace
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    let steps = report.stepsZh.prefix(3).map { "• \($0)" }.joined(separator: "\n")
                    self.lastDiagnosticText = "🩺 诊断结论：\(report.rootCauseZh)\n\(steps)"
                    self.suggestedFixActions = report.suggestedActions.compactMap {
                        DiagnosticQuickFixAction.fromSuggestedCode($0)
                    }
                    if self.activeTab == .diagnostics {
                        self.rebuildActiveTabBody()
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    self.setLoading(false)
                    self.lastDiagnosticText = "AI 联网诊断暂不可用（\(AiService.redactSecret(error.localizedDescription))），您可直接点下方一键修复："
                    if self.activeTab == .diagnostics {
                        self.rebuildActiveTabBody()
                    }
                }
            }
        }
    }

    // MARK: - Actions & UITextFieldDelegate

    @objc private func handleCollapsedPillTapped() {
        MarcoHaptics.selection()
        applyDisplayMode(.compactWindow, animated: true)
        refreshAllTabChrome()
        onVisibilityOrModeChanged?(true, .compactWindow)
    }

    @objc private func handleSettingsTapped() {
        MarcoHaptics.selection()
        onOpenAiSettings?()
    }

    @objc private func handleCollapseTapped() {
        MarcoHaptics.selection()
        collapseToEdgePill(animated: true)
    }

    @objc private func handleExpandToggleTapped() {
        MarcoHaptics.selection()
        let next: DisplayMode = (displayMode == .expandedWindow) ? .compactWindow : .expandedWindow
        applyDisplayMode(next, animated: true)
        if activeTab == .liveTranslate {
            rebuildTranscriptRows()
        }
        onVisibilityOrModeChanged?(true, next)
    }

    @objc private func handleCloseTapped() {
        MarcoHaptics.selection()
        if telemetry.isRealTimeSubtitleActive {
            // When real-time translation is actively running, collapse to unobtrusive edge pill so live control stays 1-tap away
            collapseToEdgePill(animated: true)
        } else {
            dismissFloating(animated: true)
        }
    }

    @objc private func handleTabButtonTapped(_ sender: UIButton) {
        guard let nextTab = Tab(rawValue: sender.tag), nextTab != activeTab else { return }
        MarcoHaptics.selection()
        if nextTab != .watchQA {
            qaTextField.resignFirstResponder()
        }
        activeTab = nextTab
        refreshAllTabChrome()
        triggerDefaultActionForCurrentTabIfEmpty()
    }

    @objc private func handleLiveTranslateToggleTapped() {
        MarcoHaptics.selection()
        onToggleRealtimeSubtitle?(!telemetry.isRealTimeSubtitleActive)
    }

    @objc private func handleMissingTrackBannerTapped() {
        MarcoHaptics.selection()
        onRequestAutoSubtitleHunt?()
    }

    @objc private func handleQaSendTapped() {
        MarcoHaptics.selection()
        submitWatchQuestion(qaTextField.text ?? "")
    }

    func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        submitWatchQuestion(textField.text ?? "")
        return true
    }
}

// MARK: - Closure Target Helper (iOS 14.0+ Compatible)

private final class FloatingAiControlClosureSleeve: NSObject {
    private let closure: () -> Void
    init(_ closure: @escaping () -> Void) {
        self.closure = closure
    }
    @objc func invoke() {
        closure()
    }
}

#if compiler(>=6.0)
nonisolated(unsafe) private var floatingAiClosureAssociationKey: UInt8 = 0
#else
private var floatingAiClosureAssociationKey: UInt8 = 0
#endif

private extension UIControl {
    func addActionForControlEvent(_ closure: @escaping () -> Void) {
        let sleeve = FloatingAiControlClosureSleeve(closure)
        objc_setAssociatedObject(self, &floatingAiClosureAssociationKey, sleeve, .OBJC_ASSOCIATION_RETAIN_NONATOMIC)
        removeTarget(nil, action: nil, for: .touchUpInside)
        addTarget(sleeve, action: #selector(FloatingAiControlClosureSleeve.invoke), for: .touchUpInside)
    }
}
