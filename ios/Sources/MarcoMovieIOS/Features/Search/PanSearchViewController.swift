// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Dedicated Pan-Search (盘搜) Hub Across 11 Cloud Drives & All Pan-Search Spiders

import MarcoIOSCore
import UIKit

/// Dedicated native Netdisk Search ("盘搜") controller that aggregates all pan-search spiders
/// (`搜索|全盘`, `搜索|盘搜`, `搜索|百度`, `搜索|九七`, `搜索|泽索`, `csp_PanSou`, `易搜`, etc.)
/// separately from regular VOD poster search, automatically unfolds drive folder buckets
/// (`夸克 (300)` / `迅雷 (18)` / `光鸭 (4)`), filters across all 11 cloud drives, and hands off
/// directly to `VideoDetailViewController` for native 11-drive episode expansion & `libmpv` playback.
public final class PanSearchViewController: UIViewController,
    UISearchBarDelegate,
    UITableViewDataSource,
    UITableViewDelegate
{
    public struct ResourceHit: Hashable {
        public let id: String
        public let site: CmsSite
        public let lineBadgeName: String
        public let video: CmsVideo
        public let provider: NetdiskProvider?
        public let isFolder: Bool
    }

    private struct FolderBucket {
        let id: String
        let site: CmsSite
        let lineBadgeName: String
        let folderVideo: CmsVideo
        let provider: NetdiskProvider?
        let estimatedCount: Int?
        var loadedPage: Int
        var hasMore: Bool
        var isLoading: Bool
    }

    private let store: AppStateStore
    private let initialQuery: String?
    private let prefillQuery: String?
    private var didConsumeInitialQuery = false

    // UI Hierarchy
    private let topControlsStack = UIStackView()
    private let searchBar = UISearchBar()
    private let lineScroll = UIScrollView()
    private let lineStack = UIStackView()
    private let driveScroll = UIScrollView()
    private let driveStack = UIStackView()
    private let statusContainer = UIView()
    private let statusSpinner = UIActivityIndicatorView(style: .medium)
    private let statusLabel = UILabel()
    private let tableView = UITableView(frame: .zero, style: .plain)

    // Zero / Empty State
    private let emptyStateContainer = UIView()
    private let emptyIconSquircle = MarcoGradientSquircleView(
        colorStart: MarcoResourceBrandIcon.quark.colorStart,
        colorEnd: MarcoResourceBrandIcon.pikpak.colorEnd,
        cornerRadius: 18,
        iconSize: 28
    )
    private let emptyTitleLabel = UILabel()
    private let emptySubtitleLabel = UILabel()
    private let emptyActionButton = UIButton(type: .system)
    private let historyWrapStack = UIStackView()

    // Search State
    private var activeSearchTask: Task<Void, Never>?
    private var folderUnfoldTasks: [String: Task<Void, Never>] = [:]
    private var searchGeneration: UInt64 = 0
    private var currentQuery: String = ""
    private var hasPerformedSearch = false
    private var isSearching = false
    private var isPrimarySearchRunning = false

    private var activeLineSiteKey: String? = nil
    private var activeDriveFilter: NetdiskProvider? = nil

    private var allHits: [ResourceHit] = []
    private var seenDedupeKeys: Set<String> = []
    private var folderBuckets: [String: FolderBucket] = [:]
    private var displayedHits: [ResourceHit] = []
    private var keyboardBottomOverlap: CGFloat = 0

    // MARK: - Testing Hooks

    public var searchBarForTesting: UISearchBar { searchBar }
    public var activeDriveFilterForTesting: NetdiskProvider? { activeDriveFilter }
    public var activeLineFilterKeyForTesting: String? { activeLineSiteKey }
    public var displayedItemsCountForTesting: Int { displayedHits.count }
    public var displayedProvidersForTesting: [NetdiskProvider?] { displayedHits.map(\.provider) }
    public var allHitsCountForTesting: Int { allHits.count }

    public func selectDriveFilterForTesting(_ provider: NetdiskProvider?) {
        setDriveFilter(provider)
    }

    public func selectLineFilterForTesting(_ siteKey: String?) {
        setLineFilter(siteKey)
    }

    public func injectHitsForTesting(site: CmsSite, query: String = "测试资源", videos: [CmsVideo]) {
        cancelAllSearchTasks()
        currentQuery = query
        searchBar.text = query
        hasPerformedSearch = true
        isSearching = false
        allHits.removeAll()
        seenDedupeKeys.removeAll()
        folderBuckets.removeAll()
        let badge = disambiguatedLineName(for: site, among: [site])
        ingestVideos(videos, from: site, lineBadgeName: badge, fallbackProvider: nil, autoUnfoldFolders: false)
        refreshDisplayedResults()
    }

    // MARK: - Discovery of Eligible Pan-Search Lines

    public static func eligiblePanSearchSites(store: AppStateStore) -> [CmsSite] {
        #if DEBUG || targetEnvironment(simulator)
        if store.isSimulatorDemoMode {
            let realPanSites = store.visibleAvailableSites().filter {
                $0.supported && !$0.isBannerNoticeSite && !$0.isPickerHiddenUtilitySite && !$0.isConfigCenterSite && $0.isPanSearchSite
            }
            if !realPanSites.isEmpty {
                return realPanSites
            }
            return [
                CmsSite(
                    key: "demo_pan_quanpan",
                    name: "搜索|全盘",
                    type: 3,
                    api: "csp_PanSou",
                    searchable: true
                ),
                CmsSite(
                    key: "demo_pan_jiuqi",
                    name: "搜索|九七",
                    type: 3,
                    api: "csp_soaipansoo",
                    searchable: true
                ),
            ]
        }
        #endif
        let filtered = store.visibleAvailableSites().filter { site in
            site.supported
                && !site.isBannerNoticeSite
                && !site.isPickerHiddenUtilitySite
                && !site.isConfigCenterSite
                && site.isPanSearchSite
        }
        let pinnedKeys = Set(store.storage.pickerSiteOrder())
        return SiteLatencyTracker.shared.sortBySpeed(filtered, pinnedKeys: pinnedKeys)
    }

    private func eligiblePanSites() -> [CmsSite] {
        Self.eligiblePanSearchSites(store: store)
    }

    // MARK: - Init & Lifecycle

    public init(
        store: AppStateStore = .shared,
        initialQuery: String? = nil,
        prefillQuery: String? = nil
    ) {
        self.store = store
        let trimmedInitial = initialQuery?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.initialQuery = (trimmedInitial?.isEmpty == false) ? trimmedInitial : nil
        let trimmedPrefill = prefillQuery?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.prefillQuery = (trimmedPrefill?.isEmpty == false) ? trimmedPrefill : nil
        super.init(nibName: nil, bundle: nil)
        self.title = "盘搜"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        activeSearchTask?.cancel()
        for task in folderUnfoldTasks.values {
            task.cancel()
        }
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = MarcoColors.canvasBackground
        view.accessibilityIdentifier = "marco.pan_search.root"
        navigationItem.title = "盘搜"
        navigationItem.largeTitleDisplayMode = .never

        let authButton = UIBarButtonItem(
            image: MarcoSymbols.image("icloud.and.arrow.up", pointSize: 16, weight: .semibold),
            style: .plain,
            target: self,
            action: #selector(openNetdiskWalletTapped)
        )
        authButton.accessibilityIdentifier = "marco.pan_search.open_wallet_button"
        authButton.accessibilityLabel = "网盘卡包授权"
        navigationItem.rightBarButtonItem = authButton

        setupTopControls()
        setupTableView()
        setupEmptyState()

        rebuildLineStrip()
        rebuildDriveStrip()
        refreshEmptyAndHistoryView()

        let nc = NotificationCenter.default
        nc.addObserver(self, selector: #selector(handleStateDidChange), name: .marcoStateDidChange, object: nil)
        nc.addObserver(self, selector: #selector(handleStateDidChange), name: .marcoPrivacyDidChange, object: nil)
        nc.addObserver(self, selector: #selector(handleKeyboardFrame(_:)), name: UIResponder.keyboardWillChangeFrameNotification, object: nil)
        nc.addObserver(self, selector: #selector(handleKeyboardHide(_:)), name: UIResponder.keyboardWillHideNotification, object: nil)

        if !didConsumeInitialQuery {
            didConsumeInitialQuery = true
            if let q = initialQuery, !q.isEmpty {
                searchBar.text = q
                startPanSearch(query: q)
            } else if let prefill = prefillQuery, !prefill.isEmpty {
                searchBar.text = prefill
            }
        }
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        if let nav = navigationController, nav.isNavigationBarHidden {
            nav.setNavigationBarHidden(false, animated: animated)
        }
        rebuildDriveStrip()
        tableView.reloadData()
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        guard isViewLoaded else { return }
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            rebuildLineStrip()
            rebuildDriveStrip()
            tableView.reloadData()
        }
    }

    public func applyPanSearchQuery(_ query: String) {
        loadViewIfNeeded()
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        searchBar.text = q
        startPanSearch(query: q)
    }

    // MARK: - UI Setup

    private func setupTopControls() {
        topControlsStack.translatesAutoresizingMaskIntoConstraints = false
        topControlsStack.axis = .vertical
        topControlsStack.spacing = 8
        topControlsStack.alignment = .fill
        view.addSubview(topControlsStack)

        searchBar.translatesAutoresizingMaskIntoConstraints = false
        searchBar.accessibilityIdentifier = "marco.pan_search.search_bar"
        searchBar.searchBarStyle = .minimal
        searchBar.placeholder = "搜索全网 11 大网盘资源（片名 / 剧名 / 演员）…"
        searchBar.returnKeyType = .search
        searchBar.delegate = self

        let searchHost = UIView()
        searchHost.translatesAutoresizingMaskIntoConstraints = false
        searchHost.addSubview(searchBar)
        NSLayoutConstraint.activate([
            searchBar.topAnchor.constraint(equalTo: searchHost.topAnchor),
            searchBar.bottomAnchor.constraint(equalTo: searchHost.bottomAnchor),
            searchBar.leadingAnchor.constraint(equalTo: searchHost.leadingAnchor, constant: 8),
            searchBar.trailingAnchor.constraint(equalTo: searchHost.trailingAnchor, constant: -8),
        ])
        topControlsStack.addArrangedSubview(searchHost)

        // Pan-search line filter strip (`全部线路 (N)`, `搜索|全盘`, `搜索|盘搜`, `搜索|九七`, ...)
        lineScroll.showsHorizontalScrollIndicator = false
        lineScroll.contentInsetAdjustmentBehavior = .never
        lineScroll.accessibilityIdentifier = "marco.pan_search.line_strip"
        lineScroll.heightAnchor.constraint(equalToConstant: 32).isActive = true

        lineStack.translatesAutoresizingMaskIntoConstraints = false
        lineStack.axis = .horizontal
        lineStack.spacing = 7
        lineStack.alignment = .center
        lineScroll.addSubview(lineStack)
        NSLayoutConstraint.activate([
            lineStack.topAnchor.constraint(equalTo: lineScroll.topAnchor),
            lineStack.bottomAnchor.constraint(equalTo: lineScroll.bottomAnchor),
            lineStack.leadingAnchor.constraint(equalTo: lineScroll.leadingAnchor, constant: 16),
            lineStack.trailingAnchor.constraint(equalTo: lineScroll.trailingAnchor, constant: -16),
            lineStack.heightAnchor.constraint(equalTo: lineScroll.heightAnchor),
        ])
        topControlsStack.addArrangedSubview(lineScroll)

        // 11-Drive filter strip (`全部`, `夸克`, `百度`, `UC`, `阿里`, `迅雷`, `光鸭`, ...)
        driveScroll.showsHorizontalScrollIndicator = false
        driveScroll.contentInsetAdjustmentBehavior = .never
        driveScroll.accessibilityIdentifier = "marco.pan_search.drive_strip"
        driveScroll.heightAnchor.constraint(equalToConstant: 34).isActive = true

        driveStack.translatesAutoresizingMaskIntoConstraints = false
        driveStack.axis = .horizontal
        driveStack.spacing = 7
        driveStack.alignment = .center
        driveScroll.addSubview(driveStack)
        NSLayoutConstraint.activate([
            driveStack.topAnchor.constraint(equalTo: driveScroll.topAnchor),
            driveStack.bottomAnchor.constraint(equalTo: driveScroll.bottomAnchor),
            driveStack.leadingAnchor.constraint(equalTo: driveScroll.leadingAnchor, constant: 16),
            driveStack.trailingAnchor.constraint(equalTo: driveScroll.trailingAnchor, constant: -16),
            driveStack.heightAnchor.constraint(equalTo: driveScroll.heightAnchor),
        ])
        topControlsStack.addArrangedSubview(driveScroll)

        // Live progress pill
        statusContainer.isHidden = true
        let pill = UIView()
        pill.translatesAutoresizingMaskIntoConstraints = false
        pill.backgroundColor = MarcoColors.subtleFill
        pill.applyContinuousCorners(12)
        statusContainer.addSubview(pill)

        statusSpinner.translatesAutoresizingMaskIntoConstraints = false
        statusSpinner.hidesWhenStopped = true
        statusSpinner.transform = CGAffineTransform(scaleX: 0.72, y: 0.72)

        statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusLabel.font = MarcoTypography.caption
        statusLabel.textColor = MarcoColors.secondaryText

        let statusRow = UIStackView(arrangedSubviews: [statusSpinner, statusLabel])
        statusRow.translatesAutoresizingMaskIntoConstraints = false
        statusRow.axis = .horizontal
        statusRow.spacing = 6
        statusRow.alignment = .center
        pill.addSubview(statusRow)

        NSLayoutConstraint.activate([
            pill.topAnchor.constraint(equalTo: statusContainer.topAnchor),
            pill.bottomAnchor.constraint(equalTo: statusContainer.bottomAnchor),
            pill.leadingAnchor.constraint(equalTo: statusContainer.leadingAnchor, constant: 16),
            pill.trailingAnchor.constraint(lessThanOrEqualTo: statusContainer.trailingAnchor, constant: -16),

            statusRow.topAnchor.constraint(equalTo: pill.topAnchor, constant: 5),
            statusRow.bottomAnchor.constraint(equalTo: pill.bottomAnchor, constant: -5),
            statusRow.leadingAnchor.constraint(equalTo: pill.leadingAnchor, constant: 11),
            statusRow.trailingAnchor.constraint(equalTo: pill.trailingAnchor, constant: -11),
        ])
        topControlsStack.addArrangedSubview(statusContainer)

        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            topControlsStack.topAnchor.constraint(equalTo: guide.topAnchor, constant: 2),
            topControlsStack.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            topControlsStack.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
        ])
    }

    private func setupTableView() {
        tableView.translatesAutoresizingMaskIntoConstraints = false
        tableView.accessibilityIdentifier = "marco.pan_search.table"
        tableView.backgroundColor = .clear
        tableView.separatorStyle = .none
        tableView.keyboardDismissMode = .onDrag
        tableView.rowHeight = UITableView.automaticDimension
        tableView.estimatedRowHeight = 84
        tableView.contentInset = UIEdgeInsets(top: 6, left: 0, bottom: 32, right: 0)
        tableView.dataSource = self
        tableView.delegate = self
        tableView.register(PanSearchResourceCell.self, forCellReuseIdentifier: PanSearchResourceCell.reuseIdentifier)
        tableView.register(PanSearchLoadMoreCell.self, forCellReuseIdentifier: PanSearchLoadMoreCell.reuseIdentifier)
        view.addSubview(tableView)

        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            tableView.topAnchor.constraint(equalTo: topControlsStack.bottomAnchor, constant: 6),
            tableView.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            tableView.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
            tableView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
    }

    private func setupEmptyState() {
        emptyStateContainer.translatesAutoresizingMaskIntoConstraints = false
        emptyStateContainer.backgroundColor = .clear
        view.addSubview(emptyStateContainer)

        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 12
        emptyStateContainer.addSubview(stack)

        emptyIconSquircle.translatesAutoresizingMaskIntoConstraints = false
        emptyIconSquircle.iconImageView.image = MarcoSymbols.image(
            "externaldrive.badge.icloud",
            pointSize: 24,
            weight: .semibold,
            hierarchicalColor: .white
        )
        NSLayoutConstraint.activate([
            emptyIconSquircle.widthAnchor.constraint(equalToConstant: 56),
            emptyIconSquircle.heightAnchor.constraint(equalToConstant: 56),
        ])
        stack.addArrangedSubview(emptyIconSquircle)

        emptyTitleLabel.font = UIFont.systemFont(ofSize: 17, weight: .bold)
        emptyTitleLabel.textColor = MarcoColors.primaryText
        emptyTitleLabel.textAlignment = .center
        emptyTitleLabel.numberOfLines = 2
        stack.addArrangedSubview(emptyTitleLabel)

        emptySubtitleLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .regular)
        emptySubtitleLabel.textColor = MarcoColors.secondaryText
        emptySubtitleLabel.textAlignment = .center
        emptySubtitleLabel.numberOfLines = 0
        stack.addArrangedSubview(emptySubtitleLabel)

        emptyActionButton.translatesAutoresizingMaskIntoConstraints = false
        emptyActionButton.titleLabel?.font = UIFont.systemFont(ofSize: 14, weight: .semibold)
        emptyActionButton.setTitleColor(.white, for: .normal)
        emptyActionButton.backgroundColor = MarcoColors.accentTint
        emptyActionButton.applyContinuousCorners(17)
        emptyActionButton.contentEdgeInsets = UIEdgeInsets(top: 8, left: 18, bottom: 8, right: 18)
        emptyActionButton.addTarget(self, action: #selector(handleEmptyActionTapped), for: .touchUpInside)
        stack.addArrangedSubview(emptyActionButton)

        historyWrapStack.axis = .vertical
        historyWrapStack.alignment = .center
        historyWrapStack.spacing = 8
        stack.addArrangedSubview(historyWrapStack)

        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            emptyStateContainer.topAnchor.constraint(equalTo: topControlsStack.bottomAnchor, constant: 12),
            emptyStateContainer.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 24),
            emptyStateContainer.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -24),
            emptyStateContainer.bottomAnchor.constraint(lessThanOrEqualTo: guide.bottomAnchor, constant: -24),

            stack.topAnchor.constraint(equalTo: emptyStateContainer.topAnchor, constant: 36),
            stack.leadingAnchor.constraint(equalTo: emptyStateContainer.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: emptyStateContainer.trailingAnchor),
            stack.bottomAnchor.constraint(equalTo: emptyStateContainer.bottomAnchor),
        ])
    }

    // MARK: - Filter Strips (Pan-Search Lines & 11 Cloud Drives)

    private func orderedProvidersForStrip() -> [NetdiskProvider] {
        let prefs = store.storage.preferences()
        let loggedIn = Set(store.storage.loggedInNetdiskDrives())
        let configuredOrder: [NetdiskProvider] = {
            let mapped = prefs.netdiskDriveOrder.compactMap { NetdiskProvider.fromKey($0) }
            var result = mapped
            for p in NetdiskProvider.defaultOrder where !result.contains(p) {
                result.append(p)
            }
            return result
        }()
        guard prefs.prioritizeLoggedInDrives else { return configuredOrder }
        let authed = configuredOrder.filter { loggedIn.contains($0.rawValue) }
        let rest = configuredOrder.filter { !loggedIn.contains($0.rawValue) }
        return authed + rest
    }

    private func disambiguatedLineName(for site: CmsSite, among sites: [CmsSite]) -> String {
        let clean = site.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let duplicates = sites.filter { $0.name.trimmingCharacters(in: .whitespacesAndNewlines) == clean }
        guard duplicates.count > 1 else { return clean }
        if let sub = store.storage.subscriptions().first(where: { $0.id == site.subscriptionId }) {
            let subShort = String(sub.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(6))
            if !subShort.isEmpty {
                return "\(clean)·\(subShort)"
            }
        }
        return clean
    }

    private func makeFilterChip(
        title: String,
        isSelected: Bool,
        accentColor: UIColor = MarcoColors.accentTint,
        showsAuthedDot: Bool = false,
        accessibilityId: String? = nil,
        onTap: @escaping () -> Void
    ) -> UIControl {
        let button = PanChipControl(onTap: onTap)
        button.translatesAutoresizingMaskIntoConstraints = false
        button.accessibilityIdentifier = accessibilityId
        button.accessibilityLabel = title
        button.accessibilityTraits = isSelected ? [.button, .selected] : [.button]
        button.applyContinuousCorners(15)

        let isDark = traitCollection.userInterfaceStyle == .dark
        if isSelected {
            button.backgroundColor = accentColor.withAlphaComponent(isDark ? 0.26 : 0.16)
            button.layer.borderWidth = 1.0
            button.layer.borderColor = accentColor.withAlphaComponent(isDark ? 0.65 : 0.45).cgColor
        } else {
            button.backgroundColor = MarcoColors.subtleFill
            button.layer.borderWidth = 0.6
            button.layer.borderColor = MarcoColors.hairlineBorder.resolvedColor(with: traitCollection).cgColor
        }

        let row = UIStackView()
        row.translatesAutoresizingMaskIntoConstraints = false
        row.axis = .horizontal
        row.spacing = 5
        row.alignment = .center
        row.isUserInteractionEnabled = false
        button.addSubview(row)

        if showsAuthedDot {
            let dot = UIView()
            dot.translatesAutoresizingMaskIntoConstraints = false
            dot.backgroundColor = MarcoColors.success
            dot.layer.cornerRadius = 3
            NSLayoutConstraint.activate([
                dot.widthAnchor.constraint(equalToConstant: 6),
                dot.heightAnchor.constraint(equalToConstant: 6),
            ])
            row.addArrangedSubview(dot)
        }

        let lbl = UILabel()
        lbl.text = title
        lbl.font = UIFont.systemFont(ofSize: 12.5, weight: isSelected ? .bold : .medium)
        lbl.textColor = isSelected
            ? (isDark ? UIColor.white : accentColor)
            : MarcoColors.primaryText
        row.addArrangedSubview(lbl)

        NSLayoutConstraint.activate([
            button.heightAnchor.constraint(equalToConstant: 30),
            row.leadingAnchor.constraint(equalTo: button.leadingAnchor, constant: 11),
            row.trailingAnchor.constraint(equalTo: button.trailingAnchor, constant: -11),
            row.centerYAnchor.constraint(equalTo: button.centerYAnchor),
        ])
        return button
    }

    private func rebuildLineStrip() {
        for sub in lineStack.arrangedSubviews {
            lineStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }
        let sites = eligiblePanSites()
        if let activeKey = activeLineSiteKey, !sites.contains(where: { $0.key == activeKey }) {
            activeLineSiteKey = nil
        }

        let allTitle = hasPerformedSearch && !allHits.isEmpty
            ? "全部线路 (\(allHits.count))"
            : "全部线路 (\(sites.count))"
        lineStack.addArrangedSubview(
            makeFilterChip(
                title: allTitle,
                isSelected: activeLineSiteKey == nil,
                accessibilityId: "marco.pan_search.line.all"
            ) { [weak self] in
                self?.setLineFilter(nil)
            }
        )

        var countsBySite: [String: Int] = [:]
        for hit in allHits {
            countsBySite[hit.site.key, default: 0] += 1
        }

        for site in sites {
            let base = disambiguatedLineName(for: site, among: sites)
            let count = countsBySite[site.key] ?? 0
            let title = (hasPerformedSearch && count > 0) ? "\(base) \(count)" : base
            lineStack.addArrangedSubview(
                makeFilterChip(
                    title: title,
                    isSelected: activeLineSiteKey == site.key,
                    accessibilityId: "marco.pan_search.line.\(site.rawKey)"
                ) { [weak self, key = site.key] in
                    self?.setLineFilter(key)
                }
            )
        }
    }

    private func rebuildDriveStrip() {
        for sub in driveStack.arrangedSubviews {
            driveStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }

        let lineScopedHits: [ResourceHit] = {
            if let siteKey = activeLineSiteKey {
                return allHits.filter { $0.site.key == siteKey }
            }
            return allHits
        }()

        var countsByDrive: [NetdiskProvider: Int] = [:]
        for hit in lineScopedHits {
            if let p = hit.provider {
                countsByDrive[p, default: 0] += 1
            }
        }
        // Also reflect pending folder-bucket estimated counts when a bucket hasn't been unfolded yet
        for bucket in folderBuckets.values {
            if let siteKey = activeLineSiteKey, bucket.site.key != siteKey { continue }
            if let p = bucket.provider, countsByDrive[p, default: 0] == 0, let est = bucket.estimatedCount {
                countsByDrive[p] = est
            }
        }

        let loggedIn = Set(store.storage.loggedInNetdiskDrives())
        let allTitle = hasPerformedSearch && !lineScopedHits.isEmpty
            ? "全部网盘 (\(lineScopedHits.count))"
            : "全部网盘"
        driveStack.addArrangedSubview(
            makeFilterChip(
                title: allTitle,
                isSelected: activeDriveFilter == nil,
                accessibilityId: "marco.pan_search.drive.all"
            ) { [weak self] in
                self?.setDriveFilter(nil)
            }
        )

        for provider in orderedProvidersForStrip() {
            let count = countsByDrive[provider] ?? 0
            let title = (hasPerformedSearch && count > 0)
                ? "\(provider.shortFilterName) \(count)"
                : provider.shortFilterName
            let brand = MarcoResourceBrandIcon.from(provider: provider)
            driveStack.addArrangedSubview(
                makeFilterChip(
                    title: title,
                    isSelected: activeDriveFilter == provider,
                    accentColor: brand.colorEnd,
                    showsAuthedDot: loggedIn.contains(provider.rawValue),
                    accessibilityId: "marco.pan_search.drive.\(provider.rawValue)"
                ) { [weak self] in
                    self?.setDriveFilter(provider)
                }
            )
        }
    }

    private func setLineFilter(_ siteKey: String?) {
        guard activeLineSiteKey != siteKey else { return }
        MarcoHaptics.selection()
        activeLineSiteKey = siteKey
        rebuildLineStrip()
        rebuildDriveStrip()
        refreshDisplayedResults()
    }

    private func setDriveFilter(_ provider: NetdiskProvider?) {
        guard activeDriveFilter != provider else { return }
        MarcoHaptics.selection()
        activeDriveFilter = provider
        rebuildDriveStrip()
        // If user specifically filtered to a drive that has an un-unfolded folder bucket, unfold it right now!
        if let targetProvider = provider {
            unfoldPendingBucketsIfNeeded(matching: targetProvider)
        }
        refreshDisplayedResults()
    }

    // MARK: - Concurrent Streaming Search & Folder Auto-Unfolding

    private func cancelAllSearchTasks() {
        searchGeneration &+= 1
        isPrimarySearchRunning = false
        activeSearchTask?.cancel()
        activeSearchTask = nil
        for task in folderUnfoldTasks.values {
            task.cancel()
        }
        folderUnfoldTasks.removeAll()
    }

    private func startPanSearch(query rawQuery: String) {
        let q = rawQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return }
        searchBar.resignFirstResponder()

        cancelAllSearchTasks()
        let generation = searchGeneration
        currentQuery = q
        hasPerformedSearch = true
        isSearching = true
        allHits.removeAll()
        seenDedupeKeys.removeAll()
        folderBuckets.removeAll()
        displayedHits.removeAll()

        store.storage.addSearchKeyword(q, isPrivateSpace: store.isPrivacySpaceUnlocked)

        let sites = eligiblePanSites()
        guard !sites.isEmpty else {
            isSearching = false
            updateProgressBanner(text: nil, spinning: false)
            refreshDisplayedResults()
            return
        }

        #if DEBUG || targetEnvironment(simulator)
        if store.isSimulatorDemoMode && sites.first?.key.hasPrefix("demo_pan_") == true {
            let demoVideos: [CmsVideo] = [
                CmsVideo(
                    id: "https://pan.quark.cn/s/demo_quark_4k",
                    title: "\(q) 4K HDR 杜比视界全集",
                    remarks: "夸克 4K 原盘"
                ),
                CmsVideo(
                    id: "https://pan.baidu.com/s/demo_baidu_4k",
                    title: "\(q) 1080P 高码率珍藏版",
                    remarks: "百度网盘"
                ),
                CmsVideo(
                    id: "https://drive.uc.cn/s/demo_uc_4k",
                    title: "\(q) UC 免登极速源",
                    remarks: "UC 网盘"
                ),
                CmsVideo(
                    id: "https://www.alipan.com/s/demo_ali_4k",
                    title: "\(q) 阿里云盘臻彩无损",
                    remarks: "阿里云盘"
                ),
            ]
            ingestVideos(
                demoVideos,
                from: sites[0],
                lineBadgeName: sites[0].name,
                fallbackProvider: nil,
                autoUnfoldFolders: false
            )
            isSearching = false
            updateProgressBanner(text: nil, spinning: false)
            refreshDisplayedResults()
            return
        }
        #endif

        updateProgressBanner(text: "正在并发检索 \(sites.count) 条盘搜线路…", spinning: true)
        refreshDisplayedResults()

        isPrimarySearchRunning = true
        activeSearchTask = Task { @MainActor [weak self] in
            guard let self = self else { return }
            let totalSites = sites.count
            var finishedSites = 0
            let maxConcurrent = 5

            await withTaskGroup(of: (CmsSite, [CmsVideo]).self) { group in
                var iterator = sites.makeIterator()
                for _ in 0..<min(maxConcurrent, totalSites) {
                    if let nextSite = iterator.next() {
                        group.addTask { [store = self.store] in
                            let started = CFAbsoluteTimeGetCurrent()
                            let list = (try? await store.cmsClient.search(
                                site: nextSite,
                                keyword: q,
                                page: 1,
                                storage: store.storage
                            )) ?? []
                            let elapsedMs = (CFAbsoluteTimeGetCurrent() - started) * 1000
                            if !list.isEmpty {
                                SiteLatencyTracker.shared.record(siteKey: nextSite.key, latencyMs: elapsedMs, succeeded: true)
                            }
                            return (nextSite, list)
                        }
                    }
                }

                while let (site, videos) = await group.next() {
                    if Task.isCancelled || self.searchGeneration != generation {
                        group.cancelAll()
                        return
                    }
                    finishedSites += 1
                    if !videos.isEmpty {
                        let badge = self.disambiguatedLineName(for: site, among: sites)
                        self.ingestVideos(
                            videos,
                            from: site,
                            lineBadgeName: badge,
                            fallbackProvider: nil,
                            autoUnfoldFolders: true
                        )
                    }
                    self.updateProgressBanner(
                        text: "已响应 \(finishedSites)/\(totalSites) 条盘搜线路 · 发现 \(self.allHits.count) 条网盘资源",
                        spinning: true
                    )
                    self.refreshDisplayedResults()

                    if let nextSite = iterator.next() {
                        group.addTask { [store = self.store] in
                            let started = CFAbsoluteTimeGetCurrent()
                            let list = (try? await store.cmsClient.search(
                                site: nextSite,
                                keyword: q,
                                page: 1,
                                storage: store.storage
                            )) ?? []
                            let elapsedMs = (CFAbsoluteTimeGetCurrent() - started) * 1000
                            if !list.isEmpty {
                                SiteLatencyTracker.shared.record(siteKey: nextSite.key, latencyMs: elapsedMs, succeeded: true)
                            }
                            return (nextSite, list)
                        }
                    }
                }
            }

            guard !Task.isCancelled, self.searchGeneration == generation else { return }
            self.isPrimarySearchRunning = false
            self.reconcileSearchSpinState()
            self.refreshDisplayedResults()
        }
    }

    private func canonicalDedupeKey(for video: CmsVideo, site: CmsSite) -> String {
        if let direct = CmsClient.extractDirectCloudShareFromVideoId(video.id) {
            let pKey = NetdiskShareResolver.detectDriveKey(for: direct.url) ?? "cloud"
            return "share|\(pKey)|\(direct.url.lowercased())"
        }
        return "item|\(site.key)|\(video.id)"
    }

    private func ingestVideos(
        _ videos: [CmsVideo],
        from site: CmsSite,
        lineBadgeName: String,
        fallbackProvider: NetdiskProvider?,
        autoUnfoldFolders: Bool
    ) {
        var bucketsToAutoUnfold: [String] = []
        let loggedIn = Set(store.storage.loggedInNetdiskDrives())

        for video in videos {
            let detected = PanSearchDriveClassifier.detectDrive(for: video, fallback: fallbackProvider)
            if video.isBrowsableFolderItem && fallbackProvider == nil {
                // Top-level drive folder bucket (e.g. `夸克 (300)`, `百度 (27)`, `迅雷 (18)`)
                let bucketId = "\(site.key)|\(video.id)"
                if folderBuckets[bucketId] == nil {
                    let est = PanSearchDriveClassifier.estimatedFolderCount(from: video.title)
                    folderBuckets[bucketId] = FolderBucket(
                        id: bucketId,
                        site: site,
                        lineBadgeName: lineBadgeName,
                        folderVideo: video,
                        provider: detected,
                        estimatedCount: est,
                        loadedPage: 0,
                        hasMore: true,
                        isLoading: false
                    )
                    if autoUnfoldFolders {
                        bucketsToAutoUnfold.append(bucketId)
                    }
                }
                continue
            }

            let dedupe = canonicalDedupeKey(for: video, site: site)
            guard seenDedupeKeys.insert(dedupe).inserted else { continue }
            allHits.append(
                ResourceHit(
                    id: dedupe,
                    site: site,
                    lineBadgeName: lineBadgeName,
                    video: video,
                    provider: detected,
                    isFolder: video.isBrowsableFolderItem
                )
            )
        }

        if autoUnfoldFolders && !bucketsToAutoUnfold.isEmpty {
            // Prioritize unfolding buckets matching active filter or logged-in drives first (up to 6 immediate buckets;
            // remaining buckets unfold automatically when user taps their drive chip or taps "加载更多")
            let sortedBucketIds = bucketsToAutoUnfold.sorted { a, b in
                let ba = folderBuckets[a]
                let bb = folderBuckets[b]
                let aMatch = (activeDriveFilter != nil && ba?.provider == activeDriveFilter) ? 0 : 1
                let bMatch = (activeDriveFilter != nil && bb?.provider == activeDriveFilter) ? 0 : 1
                if aMatch != bMatch { return aMatch < bMatch }
                let aAuthed = (ba?.provider.map { loggedIn.contains($0.rawValue) } == true) ? 0 : 1
                let bAuthed = (bb?.provider.map { loggedIn.contains($0.rawValue) } == true) ? 0 : 1
                return aAuthed < bAuthed
            }
            for bucketId in sortedBucketIds.prefix(6) {
                unfoldNextPage(forBucketId: bucketId)
            }
        }
    }

    private func unfoldPendingBucketsIfNeeded(matching provider: NetdiskProvider) {
        for (bucketId, bucket) in folderBuckets where bucket.provider == provider && bucket.loadedPage == 0 && !bucket.isLoading {
            unfoldNextPage(forBucketId: bucketId)
        }
    }

    private func unfoldNextPage(forBucketId bucketId: String) {
        guard var bucket = folderBuckets[bucketId], !bucket.isLoading, bucket.hasMore else { return }
        let nextPage = bucket.loadedPage + 1
        let generation = searchGeneration
        bucket.isLoading = true
        folderBuckets[bucketId] = bucket
        updateProgressBanner(
            text: "正在展开 \(bucket.provider?.shortFilterName ?? bucket.folderVideo.title) 目录资源…",
            spinning: true
        )

        let task = Task { @MainActor [weak self] in
            guard let self = self else { return }
            let result = try? await self.store.cmsClient.fetchFolderListing(
                site: bucket.site,
                folderId: bucket.folderVideo.id,
                fallbackVideo: bucket.folderVideo,
                page: nextPage,
                storage: self.store.storage
            )
            guard !Task.isCancelled, self.searchGeneration == generation else { return }
            self.folderUnfoldTasks.removeValue(forKey: bucketId)

            let items: [CmsVideo]
            let resolvedPageCount: Int?
            switch result {
            case .listing(let cmsListing):
                items = cmsListing.videos
                resolvedPageCount = cmsListing.pageCount
            case .playableVideo(let singleVideo):
                items = [singleVideo]
                resolvedPageCount = 1
            case nil:
                items = []
                resolvedPageCount = nil
            }

            if var current = self.folderBuckets[bucketId] {
                current.isLoading = false
                current.loadedPage = nextPage
                if items.isEmpty {
                    current.hasMore = false
                } else if let pageCount = resolvedPageCount, pageCount > 0 {
                    current.hasMore = nextPage < pageCount
                } else {
                    current.hasMore = items.count >= 12
                }
                self.folderBuckets[bucketId] = current
            }

            if !items.isEmpty {
                self.ingestVideos(
                    items,
                    from: bucket.site,
                    lineBadgeName: bucket.lineBadgeName,
                    fallbackProvider: bucket.provider,
                    autoUnfoldFolders: false
                )
            } else if nextPage == 1 {
                // If spider folder listing yielded nothing directly, surface the folder entry itself so user can still inspect it
                let dedupe = "folder|\(bucket.site.key)|\(bucket.folderVideo.id)"
                if self.seenDedupeKeys.insert(dedupe).inserted {
                    self.allHits.append(
                        ResourceHit(
                            id: dedupe,
                            site: bucket.site,
                            lineBadgeName: bucket.lineBadgeName,
                            video: bucket.folderVideo,
                            provider: bucket.provider,
                            isFolder: true
                        )
                    )
                }
            }
            self.reconcileSearchSpinState()
            self.refreshDisplayedResults()
        }
        folderUnfoldTasks[bucketId] = task
    }

    private func reconcileSearchSpinState() {
        let anyBucketLoading = folderBuckets.values.contains(where: \.isLoading)
        if !isPrimarySearchRunning && !anyBucketLoading {
            isSearching = false
            updateProgressBanner(text: nil, spinning: false)
        } else {
            updateProgressBanner(
                text: "正在展开网盘资源 · 已就绪 \(allHits.count) 条…",
                spinning: true
            )
        }
    }

    private func updateProgressBanner(text: String?, spinning: Bool) {
        if let text = text, !text.isEmpty {
            statusContainer.isHidden = false
            statusLabel.text = text
            if spinning {
                statusSpinner.startAnimating()
            } else {
                statusSpinner.stopAnimating()
            }
        } else {
            statusSpinner.stopAnimating()
            statusContainer.isHidden = true
        }
    }

    // MARK: - Filtering, Prioritized Sorting & Refresh

    private var expandableBucketIdsForCurrentFilter: [String] {
        folderBuckets.values
            .filter { bucket in
                guard bucket.hasMore && !bucket.isLoading else { return false }
                if let siteKey = activeLineSiteKey, bucket.site.key != siteKey { return false }
                if let drive = activeDriveFilter, bucket.provider != drive { return false }
                return true
            }
            .map(\.id)
    }

    private func refreshDisplayedResults() {
        rebuildLineStrip()
        rebuildDriveStrip()

        let prefs = store.storage.preferences()
        let loggedIn = Set(store.storage.loggedInNetdiskDrives())
        let orderedDrives = orderedProvidersForStrip()
        var driveRank: [NetdiskProvider: Int] = [:]
        for (idx, p) in orderedDrives.enumerated() {
            driveRank[p] = idx
        }

        let lowerQuery = currentQuery.lowercased()
        let filtered = allHits.filter { hit in
            if let siteKey = activeLineSiteKey, hit.site.key != siteKey { return false }
            if let drive = activeDriveFilter, hit.provider != drive { return false }
            return true
        }

        displayedHits = filtered.enumerated().sorted { lhs, rhs in
            let a = lhs.element
            let b = rhs.element

            if prefs.prioritizeLoggedInDrives {
                let aAuthed = (a.provider.map { loggedIn.contains($0.rawValue) } == true) ? 0 : 1
                let bAuthed = (b.provider.map { loggedIn.contains($0.rawValue) } == true) ? 0 : 1
                if aAuthed != bAuthed { return aAuthed < bAuthed }
            }

            if !lowerQuery.isEmpty {
                let aExact = a.video.title.lowercased().contains(lowerQuery) ? 0 : 1
                let bExact = b.video.title.lowercased().contains(lowerQuery) ? 0 : 1
                if aExact != bExact { return aExact < bExact }
            }

            let aRank = a.provider.flatMap { driveRank[$0] } ?? 99
            let bRank = b.provider.flatMap { driveRank[$0] } ?? 99
            if aRank != bRank { return aRank < bRank }

            return lhs.offset < rhs.offset
        }.map(\.element)

        tableView.reloadData()
        refreshEmptyAndHistoryView()
    }

    private func refreshEmptyAndHistoryView() {
        let panSites = eligiblePanSites()
        for sub in historyWrapStack.arrangedSubviews {
            historyWrapStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }

        if panSites.isEmpty {
            tableView.isHidden = true
            emptyStateContainer.isHidden = false
            emptyTitleLabel.text = "当前未发现盘搜线路"
            emptySubtitleLabel.text = "你已添加的订阅源中暂无独立盘搜线路（如 搜索|全盘、盘搜、易搜 等）。可在订阅源卡包中导入包含网盘搜索的订阅配置。"
            emptyActionButton.isHidden = false
            emptyActionButton.setTitle("前往订阅源卡包", for: .normal)
            return
        }

        if !hasPerformedSearch {
            tableView.isHidden = true
            emptyStateContainer.isHidden = false
            let authedCount = store.storage.loggedInNetdiskDrives().count
            emptyTitleLabel.text = "全网 11 大网盘资源直达"
            emptySubtitleLabel.text = "已就绪 \(panSites.count) 条盘搜线路 · 已授权 \(authedCount)/11 个网盘\n输入关键词自动并发检索并展开各网盘分享目录"
            emptyActionButton.isHidden = true
            buildRecentHistoryChips()
            return
        }

        let anyLoading = isSearching || folderBuckets.values.contains(where: \.isLoading)
        if displayedHits.isEmpty && !anyLoading {
            tableView.isHidden = true
            emptyStateContainer.isHidden = false
            if let drive = activeDriveFilter {
                emptyTitleLabel.text = "未找到「\(drive.displayName)」下的相关分享"
                emptySubtitleLabel.text = "可切换上方其他网盘标签，或查看「全部网盘」结果"
                emptyActionButton.isHidden = false
                emptyActionButton.setTitle("查看全部网盘结果", for: .normal)
            } else {
                emptyTitleLabel.text = "未搜到「\(currentQuery)」网盘资源"
                emptySubtitleLabel.text = "可尝试精简关键词（例如只搜剧名主体，去掉年份或季数）后重试"
                emptyActionButton.isHidden = true
            }
            return
        }

        emptyStateContainer.isHidden = true
        tableView.isHidden = false
    }

    private func buildRecentHistoryChips() {
        let history = Array(store.storage.searchHistory(isPrivateSpace: store.isPrivacySpaceUnlocked).prefix(8))
        guard !history.isEmpty else { return }

        let header = UILabel()
        header.text = "最近搜索"
        header.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        header.textColor = MarcoColors.tertiaryText
        historyWrapStack.addArrangedSubview(header)

        let rowScroll = UIScrollView()
        rowScroll.translatesAutoresizingMaskIntoConstraints = false
        rowScroll.showsHorizontalScrollIndicator = false
        rowScroll.heightAnchor.constraint(equalToConstant: 32).isActive = true
        rowScroll.widthAnchor.constraint(equalToConstant: min(UIScreen.main.bounds.width - 48, 460)).isActive = true

        let row = UIStackView()
        row.translatesAutoresizingMaskIntoConstraints = false
        row.axis = .horizontal
        row.spacing = 7
        row.alignment = .center
        rowScroll.addSubview(row)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: rowScroll.topAnchor),
            row.bottomAnchor.constraint(equalTo: rowScroll.bottomAnchor),
            row.leadingAnchor.constraint(equalTo: rowScroll.leadingAnchor, constant: 4),
            row.trailingAnchor.constraint(equalTo: rowScroll.trailingAnchor, constant: -4),
            row.heightAnchor.constraint(equalTo: rowScroll.heightAnchor),
        ])

        for kw in history {
            row.addArrangedSubview(
                makeFilterChip(title: kw, isSelected: false) { [weak self] in
                    self?.searchBar.text = kw
                    self?.startPanSearch(query: kw)
                }
            )
        }
        historyWrapStack.addArrangedSubview(rowScroll)
    }

    // MARK: - Actions & Table Delegate

    @objc private func openNetdiskWalletTapped() {
        MarcoHaptics.selection()
        ConfigCenterViewController.presentSheet(from: self, store: store, initialTab: .netdisk)
    }

    @objc private func handleEmptyActionTapped() {
        MarcoHaptics.selection()
        if eligiblePanSites().isEmpty {
            ConfigCenterViewController.presentSheet(from: self, store: store, initialTab: .subscriptions)
        } else if activeDriveFilter != nil {
            setDriveFilter(nil)
        }
    }

    @objc private func handleStateDidChange() {
        guard isViewLoaded else { return }
        rebuildLineStrip()
        rebuildDriveStrip()
        refreshEmptyAndHistoryView()
        tableView.reloadData()
    }

    @objc private func handleKeyboardFrame(_ note: Notification) {
        guard let endScreen = note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect else { return }
        let local = view.convert(endScreen, from: nil)
        keyboardBottomOverlap = max(0, view.bounds.maxY - local.minY)
        tableView.contentInset.bottom = max(32, keyboardBottomOverlap + 12)
    }

    @objc private func handleKeyboardHide(_ note: Notification) {
        keyboardBottomOverlap = 0
        tableView.contentInset.bottom = 32
    }

    public func searchBarSearchButtonClicked(_ searchBar: UISearchBar) {
        guard let text = searchBar.text else { return }
        startPanSearch(query: text)
    }

    public func searchBar(_ searchBar: UISearchBar, textDidChange searchText: String) {
        if searchText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && hasPerformedSearch {
            cancelAllSearchTasks()
            currentQuery = ""
            hasPerformedSearch = false
            isSearching = false
            allHits.removeAll()
            seenDedupeKeys.removeAll()
            folderBuckets.removeAll()
            displayedHits.removeAll()
            updateProgressBanner(text: nil, spinning: false)
            rebuildLineStrip()
            rebuildDriveStrip()
            tableView.reloadData()
            refreshEmptyAndHistoryView()
        }
    }

    public func numberOfSections(in tableView: UITableView) -> Int {
        2
    }

    public func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        if section == 0 {
            return displayedHits.count
        }
        return (!displayedHits.isEmpty && !expandableBucketIdsForCurrentFilter.isEmpty) ? 1 : 0
    }

    public func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 1 {
            let cell = tableView.dequeueReusableCell(
                withIdentifier: PanSearchLoadMoreCell.reuseIdentifier,
                for: indexPath
            ) as! PanSearchLoadMoreCell
            let isLoadingMore = folderBuckets.values.contains(where: \.isLoading)
            cell.configure(isLoading: isLoadingMore, remainingBuckets: expandableBucketIdsForCurrentFilter.count)
            return cell
        }

        let cell = tableView.dequeueReusableCell(
            withIdentifier: PanSearchResourceCell.reuseIdentifier,
            for: indexPath
        ) as! PanSearchResourceCell
        let hit = displayedHits[indexPath.row]
        let isLoggedIn = hit.provider.map { store.storage.loggedInNetdiskDrives().contains($0.rawValue) } ?? false
        cell.configure(hit: hit, isDriveLoggedIn: isLoggedIn)
        return cell
    }

    public func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        MarcoHaptics.selection()

        if indexPath.section == 1 {
            for bucketId in expandableBucketIdsForCurrentFilter.prefix(4) {
                unfoldNextPage(forBucketId: bucketId)
            }
            tableView.reloadSections(IndexSet(integer: 1), with: .none)
            return
        }

        guard displayedHits.indices.contains(indexPath.row) else { return }
        let hit = displayedHits[indexPath.row]
        if hit.isFolder {
            let browser = NetdiskAndMediaBrowserViewController(
                mode: .mediaLibrary(site: hit.site, categoryId: hit.video.id, title: hit.video.title),
                fallbackVideo: hit.video
            )
            navigationController?.pushViewController(browser, animated: true)
            return
        }

        let ref = WorkSourceRef(
            site: hit.site,
            video: hit.video,
            identity: WorkAggregationService.extractIdentity(from: hit.video)
        )
        let detail = VideoDetailViewController(
            store: store,
            site: hit.site,
            video: hit.video,
            initialSources: [ref]
        )
        navigationController?.pushViewController(detail, animated: true)
    }
}

// MARK: - Lightweight Interactive Chip Control

private final class PanChipControl: UIControl {
    private let onTapHandler: () -> Void

    init(onTap: @escaping () -> Void) {
        self.onTapHandler = onTap
        super.init(frame: .zero)
        addTarget(self, action: #selector(tapped), for: .touchUpInside)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override var isHighlighted: Bool {
        didSet {
            alpha = isHighlighted ? 0.68 : 1.0
        }
    }

    @objc private func tapped() {
        onTapHandler()
    }
}

// MARK: - Purpose-Built 11-Drive Resource Row Cell

private final class PanSearchResourceCell: UITableViewCell {
    static let reuseIdentifier = "PanSearchResourceCell"

    private let cardView = UIView()
    private let driveSquircle = MarcoGradientSquircleView(cornerRadius: 13, iconSize: 26)
    private let titleLabel = UILabel()
    private let driveBadge = UILabel()
    private let authBadge = UILabel()
    private let lineBadge = UILabel()
    private let remarkLabel = UILabel()
    private let actionIcon = UIImageView()

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        selectionStyle = .none
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        cardView.translatesAutoresizingMaskIntoConstraints = false
        cardView.backgroundColor = MarcoColors.cardSurface
        cardView.applyContinuousCorners(16)
        cardView.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        contentView.addSubview(cardView)

        driveSquircle.translatesAutoresizingMaskIntoConstraints = false
        cardView.addSubview(driveSquircle)

        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        titleLabel.font = UIFont.systemFont(ofSize: 15, weight: .semibold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 2

        for pill in [driveBadge, authBadge, lineBadge] {
            pill.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
            pill.textAlignment = .center
            pill.applyContinuousCorners(6, clipsToBounds: true)
            pill.setContentHuggingPriority(.required, for: .horizontal)
            pill.setContentCompressionResistancePriority(.required, for: .horizontal)
        }

        remarkLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .regular)
        remarkLabel.textColor = MarcoColors.secondaryText
        remarkLabel.lineBreakMode = .byTruncatingTail

        let metaRow = UIStackView(arrangedSubviews: [driveBadge, authBadge, lineBadge, remarkLabel, UIView()])
        metaRow.axis = .horizontal
        metaRow.spacing = 6
        metaRow.alignment = .center

        let textStack = UIStackView(arrangedSubviews: [titleLabel, metaRow])
        textStack.translatesAutoresizingMaskIntoConstraints = false
        textStack.axis = .vertical
        textStack.spacing = 7
        cardView.addSubview(textStack)

        actionIcon.translatesAutoresizingMaskIntoConstraints = false
        actionIcon.contentMode = .scaleAspectFit
        cardView.addSubview(actionIcon)

        NSLayoutConstraint.activate([
            cardView.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 5),
            cardView.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -5),
            cardView.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16),
            cardView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16),

            driveSquircle.leadingAnchor.constraint(equalTo: cardView.leadingAnchor, constant: 12),
            driveSquircle.centerYAnchor.constraint(equalTo: cardView.centerYAnchor),
            driveSquircle.widthAnchor.constraint(equalToConstant: 44),
            driveSquircle.heightAnchor.constraint(equalToConstant: 44),

            textStack.topAnchor.constraint(equalTo: cardView.topAnchor, constant: 12),
            textStack.bottomAnchor.constraint(equalTo: cardView.bottomAnchor, constant: -12),
            textStack.leadingAnchor.constraint(equalTo: driveSquircle.trailingAnchor, constant: 12),
            textStack.trailingAnchor.constraint(equalTo: actionIcon.leadingAnchor, constant: -10),

            actionIcon.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -12),
            actionIcon.centerYAnchor.constraint(equalTo: cardView.centerYAnchor),
            actionIcon.widthAnchor.constraint(equalToConstant: 24),
            actionIcon.heightAnchor.constraint(equalToConstant: 24),
        ])
    }

    func configure(hit: PanSearchViewController.ResourceHit, isDriveLoggedIn: Bool) {
        let cleanTitle = hit.video.title.trimmingCharacters(in: .whitespacesAndNewlines)
        titleLabel.text = cleanTitle.isEmpty ? "未命名网盘分享资源" : cleanTitle

        let brand: MarcoResourceBrandIcon = hit.provider.map { MarcoResourceBrandIcon.from(provider: $0) } ?? .alist
        let glyph = MarcoResourceBrandIcons.glyphImage(for: brand, size: CGSize(width: 26, height: 26))
        driveSquircle.configure(
            colorStart: brand.colorStart,
            colorEnd: brand.colorEnd,
            image: glyph,
            iconSize: 26,
            cornerRadius: 13
        )

        let driveTitle = hit.provider?.shortFilterName ?? "网盘"
        driveBadge.text = "  \(driveTitle)  "
        driveBadge.textColor = brand.colorEnd
        driveBadge.backgroundColor = brand.colorEnd.withAlphaComponent(0.14)

        if isDriveLoggedIn {
            authBadge.isHidden = false
            authBadge.text = "  已授权  "
            authBadge.textColor = MarcoColors.success
            authBadge.backgroundColor = MarcoColors.success.withAlphaComponent(0.14)
        } else if hit.provider == .uc || hit.provider == .pan123 {
            authBadge.isHidden = false
            authBadge.text = "  可免登  "
            authBadge.textColor = MarcoColors.accentTint
            authBadge.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
        } else {
            authBadge.isHidden = true
        }

        lineBadge.text = "  \(hit.lineBadgeName)  "
        lineBadge.textColor = MarcoColors.secondaryText
        lineBadge.backgroundColor = MarcoColors.subtleFill

        let rawRemark = hit.video.remarks.trimmingCharacters(in: .whitespacesAndNewlines)
        if !rawRemark.isEmpty && rawRemark != driveTitle && rawRemark != hit.provider?.displayName {
            remarkLabel.isHidden = false
            remarkLabel.text = rawRemark
        } else {
            remarkLabel.isHidden = true
        }

        let iconName = hit.isFolder ? "folder.fill" : "play.circle.fill"
        actionIcon.image = MarcoSymbols.image(
            iconName,
            pointSize: 21,
            weight: .semibold,
            hierarchicalColor: MarcoColors.accentTint
        )
        cardView.applyHairlineBorder(color: MarcoColors.hairlineBorder)
    }
}

// MARK: - Load More Folder Buckets Footer Cell

private final class PanSearchLoadMoreCell: UITableViewCell {
    static let reuseIdentifier = "PanSearchLoadMoreCell"

    private let pill = UIView()
    private let label = UILabel()
    private let spinner = UIActivityIndicatorView(style: .medium)

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        backgroundColor = .clear
        selectionStyle = .none

        pill.translatesAutoresizingMaskIntoConstraints = false
        pill.backgroundColor = MarcoColors.subtleFill
        pill.applyContinuousCorners(16)
        pill.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        contentView.addSubview(pill)

        spinner.translatesAutoresizingMaskIntoConstraints = false
        spinner.hidesWhenStopped = true
        spinner.transform = CGAffineTransform(scaleX: 0.78, y: 0.78)

        label.translatesAutoresizingMaskIntoConstraints = false
        label.font = UIFont.systemFont(ofSize: 13.5, weight: .semibold)
        label.textColor = MarcoColors.accentTint

        let row = UIStackView(arrangedSubviews: [spinner, label])
        row.translatesAutoresizingMaskIntoConstraints = false
        row.axis = .horizontal
        row.spacing = 7
        row.alignment = .center
        pill.addSubview(row)

        NSLayoutConstraint.activate([
            pill.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 8),
            pill.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -12),
            pill.centerXAnchor.constraint(equalTo: contentView.centerXAnchor),
            pill.heightAnchor.constraint(equalToConstant: 36),

            row.leadingAnchor.constraint(equalTo: pill.leadingAnchor, constant: 18),
            row.trailingAnchor.constraint(equalTo: pill.trailingAnchor, constant: -18),
            row.centerYAnchor.constraint(equalTo: pill.centerYAnchor),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(isLoading: Bool, remainingBuckets: Int) {
        if isLoading {
            spinner.startAnimating()
            label.text = "正在继续展开更多网盘资源…"
        } else {
            spinner.stopAnimating()
            label.text = "继续展开更多网盘资源（\(remainingBuckets) 条线路）"
        }
    }
}
