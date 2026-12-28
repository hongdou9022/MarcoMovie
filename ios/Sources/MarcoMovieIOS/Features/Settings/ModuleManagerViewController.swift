// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — On-Demand Module Management Center (iPhone & iPadOS Adaptive)

import MarcoIOSCore
import UIKit

public final class ModuleManagerViewController: UIViewController, UITableViewDataSource, UITableViewDelegate {
    private enum FilterTab: Equatable {
        case all
        case installed
        case category(MarcoModuleCategory)

        var title: String {
            switch self {
            case .all: return "全部"
            case .installed: return "已安装"
            case .category(let cat): return cat.titleZh
            }
        }

        var identifierSuffix: String {
            switch self {
            case .all: return "all"
            case .installed: return "installed"
            case .category(let cat): return cat.rawValue
            }
        }
    }

    public static func presentModalSheet(from presenter: UIViewController, store: AppStateStore = .shared) {
        let vc = ModuleManagerViewController(store: store)
        vc.navigationItem.rightBarButtonItem = UIBarButtonItem(
            title: "完成",
            style: .done,
            target: vc,
            action: #selector(ModuleManagerViewController.dismissModalSheetTapped)
        )
        MarcoModalPresenter.present(
            vc,
            from: presenter,
            options: MarcoModalOptions(
                detents: [.large],
                preferredFormSheetSize: CGSize(width: 680, height: 720),
                prefersGrabberVisible: true,
                wrapInNavigationController: true
            )
        )
    }

    private let manager: MarcoModuleManager
    private let tableView = UITableView(frame: .zero, style: .plain)
    private let headerContainer = UIView()
    private let summaryCard = UIView()
    private let statsLabel = UILabel()
    private let recommendedButton = UIButton(type: .system)
    private let filterScrollView = UIScrollView()
    private let filterStack = UIStackView()
    private let statusBannerLabel = UILabel()

    private let filterTabs: [FilterTab] = [
        .all,
        .installed,
        .category(.coreEngine),
        .category(.mpvPlayback),
        .category(.pythonAdapter),
        .category(.jsMultiSource),
        .category(.streamSniffer),
        .category(.subtitleDanmaku),
    ]

    private var activeFilter: FilterTab = .all
    private var displayedItems: [MarcoModuleCatalogItem] = []
    private var installingModuleIds: Set<String> = []
    private var isInstallingRecommendedBundle = false
    private var filterChipButtons: [UIButton] = []
    private var moduleObserver: NSObjectProtocol?

    public init(store: AppStateStore = .shared, manager: MarcoModuleManager = .shared) {
        _ = store
        self.manager = manager
        super.init(nibName: nil, bundle: nil)
        self.title = "模块管理"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        if let obs = moduleObserver {
            NotificationCenter.default.removeObserver(obs)
        }
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = MarcoColors.canvasBackground
        view.accessibilityIdentifier = "marco.settings.modules.root"

        setupTableViewAndHeader()
        reloadCatalogAndHeader()

        moduleObserver = NotificationCenter.default.addObserver(
            forName: MarcoModuleManager.didChangeNotification,
            object: manager,
            queue: .main
        ) { [weak self] _ in
            self?.reloadCatalogAndHeader()
        }
    }

    public override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        updateTableHeaderHeightIfNeeded()
    }

    public override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        guard isViewLoaded else { return }
        if previousTraitCollection?.userInterfaceStyle != traitCollection.userInterfaceStyle {
            summaryCard.applyHairlineBorder(color: MarcoColors.hairlineBorder)
            refreshFilterChipStyles()
            reloadCatalogAndHeader()
        }
    }

    @objc private func dismissModalSheetTapped() {
        dismiss(animated: true)
    }

    // MARK: - Header & Filter Bar Construction

    private func setupTableViewAndHeader() {
        tableView.translatesAutoresizingMaskIntoConstraints = false
        tableView.backgroundColor = MarcoColors.canvasBackground
        tableView.separatorStyle = .none
        tableView.dataSource = self
        tableView.delegate = self
        tableView.rowHeight = UITableView.automaticDimension
        tableView.estimatedRowHeight = 196
        tableView.contentInset = UIEdgeInsets(top: 0, left: 0, bottom: 28, right: 0)
        tableView.accessibilityIdentifier = "marco.modules.table"
        tableView.register(ModuleCatalogCardCell.self, forCellReuseIdentifier: ModuleCatalogCardCell.reuseIdentifier)
        view.addSubview(tableView)

        NSLayoutConstraint.activate([
            tableView.topAnchor.constraint(equalTo: view.topAnchor),
            tableView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            tableView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            tableView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])

        buildHeaderView()
    }

    private func buildHeaderView() {
        headerContainer.backgroundColor = .clear

        let outerStack = UIStackView()
        outerStack.translatesAutoresizingMaskIntoConstraints = false
        outerStack.axis = .vertical
        outerStack.spacing = 12
        headerContainer.addSubview(outerStack)

        NSLayoutConstraint.activate([
            outerStack.topAnchor.constraint(equalTo: headerContainer.topAnchor, constant: 12),
            outerStack.leadingAnchor.constraint(equalTo: headerContainer.leadingAnchor, constant: 16),
            outerStack.trailingAnchor.constraint(equalTo: headerContainer.trailingAnchor, constant: -16),
            outerStack.bottomAnchor.constraint(equalTo: headerContainer.bottomAnchor, constant: -10),
        ])

        summaryCard.accessibilityIdentifier = "marco.modules.summary_card"
        summaryCard.backgroundColor = MarcoColors.cardSurface
        summaryCard.applyContinuousCorners(16)
        summaryCard.applyHairlineBorder(color: MarcoColors.hairlineBorder)

        let cardStack = UIStackView()
        cardStack.translatesAutoresizingMaskIntoConstraints = false
        cardStack.axis = .vertical
        cardStack.spacing = 10
        summaryCard.addSubview(cardStack)

        NSLayoutConstraint.activate([
            cardStack.topAnchor.constraint(equalTo: summaryCard.topAnchor, constant: 14),
            cardStack.leadingAnchor.constraint(equalTo: summaryCard.leadingAnchor, constant: 14),
            cardStack.trailingAnchor.constraint(equalTo: summaryCard.trailingAnchor, constant: -14),
            cardStack.bottomAnchor.constraint(equalTo: summaryCard.bottomAnchor, constant: -14),
        ])

        let headlineRow = UIStackView()
        headlineRow.axis = .horizontal
        headlineRow.spacing = 10
        headlineRow.alignment = .center

        let badgeView = UIView()
        badgeView.translatesAutoresizingMaskIntoConstraints = false
        badgeView.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.14)
        badgeView.applyContinuousCorners(10)
        let badgeIcon = UIImageView(
            image: MarcoSymbols.image("puzzlepiece.extension.fill", pointSize: 18, weight: .semibold)
        )
        badgeIcon.translatesAutoresizingMaskIntoConstraints = false
        badgeIcon.tintColor = MarcoColors.accentTint
        badgeIcon.contentMode = .scaleAspectFit
        badgeView.addSubview(badgeIcon)
        NSLayoutConstraint.activate([
            badgeView.widthAnchor.constraint(equalToConstant: 36),
            badgeView.heightAnchor.constraint(equalToConstant: 36),
            badgeIcon.centerXAnchor.constraint(equalTo: badgeView.centerXAnchor),
            badgeIcon.centerYAnchor.constraint(equalTo: badgeView.centerYAnchor),
            badgeIcon.widthAnchor.constraint(equalToConstant: 20),
            badgeIcon.heightAnchor.constraint(equalToConstant: 20),
        ])

        let titleCol = UIStackView()
        titleCol.axis = .vertical
        titleCol.spacing = 2
        let titleLbl = UILabel()
        titleLbl.text = "多源与播放内核模块中心"
        titleLbl.font = UIFont.systemFont(ofSize: 16, weight: .bold)
        titleLbl.textColor = MarcoColors.primaryText
        statsLabel.font = UIFont.systemFont(ofSize: 12.5, weight: .medium)
        statsLabel.textColor = MarcoColors.secondaryText
        statsLabel.numberOfLines = 0
        statsLabel.accessibilityIdentifier = "marco.modules.stats_label"
        titleCol.addArrangedSubview(titleLbl)
        titleCol.addArrangedSubview(statsLabel)

        headlineRow.addArrangedSubview(badgeView)
        headlineRow.addArrangedSubview(titleCol)
        cardStack.addArrangedSubview(headlineRow)

        let descLbl = UILabel()
        descLbl.text = "按需下载并挂载 MPV 超分着色器、多声道人声动态增强、Python 高阶爬虫兼容库、DRPY/CSP 本地转译及 HLS 去广告指纹模块，所有模块均经过 SHA-256 校验并立即热生效。"
        descLbl.font = UIFont.systemFont(ofSize: 12.5, weight: .regular)
        descLbl.textColor = MarcoColors.secondaryText
        descLbl.numberOfLines = 0
        cardStack.addArrangedSubview(descLbl)

        recommendedButton.translatesAutoresizingMaskIntoConstraints = false
        recommendedButton.heightAnchor.constraint(equalToConstant: 40).isActive = true
        recommendedButton.titleLabel?.font = UIFont.systemFont(ofSize: 14, weight: .semibold)
        recommendedButton.applyContinuousCorners(12)
        recommendedButton.accessibilityIdentifier = "marco.modules.install_recommended_button"
        recommendedButton.addTarget(self, action: #selector(installRecommendedTapped), for: .touchUpInside)
        cardStack.addArrangedSubview(recommendedButton)

        let actionRow = UIStackView()
        actionRow.axis = .horizontal
        actionRow.spacing = 8
        actionRow.distribution = .fillEqually

        let importBtn = makeUtilityButton(
            title: "导入模块",
            symbol: "square.and.arrow.down",
            identifier: "marco.modules.import_button",
            action: #selector(importModuleTapped)
        )
        let repoBtn = makeUtilityButton(
            title: "自定义仓库",
            symbol: "globe",
            identifier: "marco.modules.repos_button",
            action: #selector(manageRepositoriesTapped)
        )
        let resetBtn = makeUtilityButton(
            title: "重置默认",
            symbol: "arrow.counterclockwise",
            identifier: "marco.modules.reset_button",
            action: #selector(resetDefaultsTapped)
        )
        actionRow.addArrangedSubview(importBtn)
        actionRow.addArrangedSubview(repoBtn)
        actionRow.addArrangedSubview(resetBtn)
        cardStack.addArrangedSubview(actionRow)

        statusBannerLabel.font = UIFont.systemFont(ofSize: 12, weight: .medium)
        statusBannerLabel.textColor = MarcoColors.accentTint
        statusBannerLabel.numberOfLines = 0
        statusBannerLabel.isHidden = true
        statusBannerLabel.accessibilityIdentifier = "marco.modules.status_banner"
        cardStack.addArrangedSubview(statusBannerLabel)

        outerStack.addArrangedSubview(summaryCard)

        filterScrollView.showsHorizontalScrollIndicator = false
        filterScrollView.translatesAutoresizingMaskIntoConstraints = false
        filterScrollView.heightAnchor.constraint(equalToConstant: 34).isActive = true
        filterScrollView.accessibilityIdentifier = "marco.modules.filter_bar"

        filterStack.translatesAutoresizingMaskIntoConstraints = false
        filterStack.axis = .horizontal
        filterStack.spacing = 8
        filterScrollView.addSubview(filterStack)

        NSLayoutConstraint.activate([
            filterStack.topAnchor.constraint(equalTo: filterScrollView.contentLayoutGuide.topAnchor),
            filterStack.leadingAnchor.constraint(equalTo: filterScrollView.contentLayoutGuide.leadingAnchor),
            filterStack.trailingAnchor.constraint(equalTo: filterScrollView.contentLayoutGuide.trailingAnchor),
            filterStack.bottomAnchor.constraint(equalTo: filterScrollView.contentLayoutGuide.bottomAnchor),
            filterStack.heightAnchor.constraint(equalTo: filterScrollView.frameLayoutGuide.heightAnchor),
        ])

        filterChipButtons.removeAll()
        for (idx, tab) in filterTabs.enumerated() {
            let chip = UIButton(type: .system)
            chip.tag = idx
            chip.setTitle("  \(tab.title)  ", for: .normal)
            chip.titleLabel?.font = UIFont.systemFont(ofSize: 13, weight: .semibold)
            chip.applyContinuousCorners(17)
            chip.accessibilityIdentifier = "marco.modules.filter.\(tab.identifierSuffix)"
            chip.addTarget(self, action: #selector(filterChipTapped(_:)), for: .touchUpInside)
            filterChipButtons.append(chip)
            filterStack.addArrangedSubview(chip)
        }
        refreshFilterChipStyles()
        outerStack.addArrangedSubview(filterScrollView)

        tableView.tableHeaderView = headerContainer
        updateTableHeaderHeightIfNeeded()
    }

    private func makeUtilityButton(title: String, symbol: String, identifier: String, action: Selector) -> UIButton {
        let btn = UIButton(type: .system)
        btn.translatesAutoresizingMaskIntoConstraints = false
        btn.heightAnchor.constraint(equalToConstant: 34).isActive = true
        btn.setTitle(" \(title)", for: .normal)
        btn.setImage(MarcoSymbols.image(symbol, pointSize: 12.5, weight: .semibold), for: .normal)
        btn.tintColor = MarcoColors.primaryText
        btn.setTitleColor(MarcoColors.primaryText, for: .normal)
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .medium)
        btn.backgroundColor = MarcoColors.subtleFill
        btn.applyContinuousCorners(10)
        btn.accessibilityIdentifier = identifier
        btn.addTarget(self, action: action, for: .touchUpInside)
        return btn
    }

    private func refreshFilterChipStyles() {
        for (idx, btn) in filterChipButtons.enumerated() where idx < filterTabs.count {
            let selected = filterTabs[idx] == activeFilter
            if selected {
                btn.backgroundColor = MarcoColors.primaryActionFill
                btn.setTitleColor(MarcoColors.primaryActionForeground, for: .normal)
                btn.layer.borderWidth = 0
            } else {
                btn.backgroundColor = MarcoColors.cardSurface
                btn.setTitleColor(MarcoColors.primaryText, for: .normal)
                btn.applyHairlineBorder(color: MarcoColors.hairlineBorder)
            }
        }
    }

    private func updateTableHeaderHeightIfNeeded() {
        guard let header = tableView.tableHeaderView, tableView.bounds.width > 0 else { return }
        let targetWidth = tableView.bounds.width
        let fitting = header.systemLayoutSizeFitting(
            CGSize(width: targetWidth, height: UIView.layoutFittingCompressedSize.height),
            withHorizontalFittingPriority: .required,
            verticalFittingPriority: .fittingSizeLevel
        )
        if abs(header.frame.width - targetWidth) > 0.5 || abs(header.frame.height - fitting.height) > 0.5 {
            header.frame = CGRect(x: 0, y: 0, width: targetWidth, height: ceil(fitting.height))
            tableView.tableHeaderView = header
        }
    }

    // MARK: - State Reload & Formatting

    public func reloadCatalogAndHeader() {
        let allItems = manager.allCatalogItems()
        let expansionItems = allItems.filter { !$0.descriptor.isCoreEngine }
        let installedCount = expansionItems.filter(\.isInstalledOrCore).count
        let enabledCoreCount = allItems.filter { $0.descriptor.isCoreEngine && $0.isEnabled }.count
        let usedBytes = manager.totalInstalledDiskBytes
        let repoCount = manager.customRepositories.count

        var statsParts = [
            "核心引擎 \(enabledCoreCount)/3 启用",
            "扩展模块 \(installedCount)/\(expansionItems.count) 已装",
            "占用 \(Self.formatBytes(usedBytes))"
        ]
        if repoCount > 0 {
            statsParts.append("\(repoCount) 仓库")
        }
        statsLabel.text = statsParts.joined(separator: " · ")

        let pendingRecommended = expansionItems.filter { $0.descriptor.isRecommended && !$0.isInstalledOrCore }
        if isInstallingRecommendedBundle {
            recommendedButton.isEnabled = false
            recommendedButton.backgroundColor = MarcoColors.primaryActionFill.withAlphaComponent(0.65)
            recommendedButton.setTitleColor(MarcoColors.primaryActionForeground, for: .normal)
            recommendedButton.setTitle("正在下载并校验推荐模块…", for: .normal)
        } else if pendingRecommended.isEmpty {
            recommendedButton.isEnabled = false
            recommendedButton.backgroundColor = MarcoColors.subtleFill
            recommendedButton.setTitleColor(MarcoColors.secondaryText, for: .normal)
            recommendedButton.setTitle("✓ 推荐全套适配模块已安装就绪", for: .normal)
        } else {
            recommendedButton.isEnabled = true
            recommendedButton.backgroundColor = MarcoColors.primaryActionFill
            recommendedButton.setTitleColor(MarcoColors.primaryActionForeground, for: .normal)
            recommendedButton.setTitle("一键安装推荐全套适配模块（\(pendingRecommended.count) 项）", for: .normal)
        }

        switch activeFilter {
        case .all:
            displayedItems = allItems
        case .installed:
            displayedItems = allItems.filter { !$0.descriptor.isCoreEngine && $0.isInstalledOrCore }
        case .category(let cat):
            displayedItems = manager.allCatalogItems(category: cat)
        }

        tableView.reloadData()
        updateTableHeaderHeightIfNeeded()
    }

    private func showStatusBanner(_ message: String, isError: Bool = false) {
        statusBannerLabel.text = message
        statusBannerLabel.textColor = isError ? MarcoColors.destructive : MarcoColors.accentTint
        statusBannerLabel.isHidden = message.isEmpty
        updateTableHeaderHeightIfNeeded()
    }

    fileprivate static func formatBytes(_ bytes: Int) -> String {
        if bytes <= 0 { return "0 KB" }
        if bytes < 1024 { return "\(bytes) B" }
        let kb = Double(bytes) / 1024.0
        if kb < 1024.0 {
            return String(format: "%.1f KB", kb)
        }
        return String(format: "%.2f MB", kb / 1024.0)
    }

    // MARK: - Actions

    @objc private func filterChipTapped(_ sender: UIButton) {
        guard sender.tag >= 0, sender.tag < filterTabs.count else { return }
        MarcoHaptics.selection()
        activeFilter = filterTabs[sender.tag]
        refreshFilterChipStyles()
        reloadCatalogAndHeader()
    }

    @objc private func installRecommendedTapped() {
        guard !isInstallingRecommendedBundle else { return }
        MarcoHaptics.selection()
        isInstallingRecommendedBundle = true
        reloadCatalogAndHeader()

        Task { @MainActor [weak self] in
            guard let self = self else { return }
            do {
                let records = try await self.manager.installRecommendedBundle()
                self.isInstallingRecommendedBundle = false
                MarcoHaptics.success()
                self.showStatusBanner("✓ 已成功安装并启用 \(records.count) 项推荐适配模块（SHA-256 校验通过）")
                self.reloadCatalogAndHeader()
            } catch {
                self.isInstallingRecommendedBundle = false
                self.showStatusBanner("安装失败：\(error.localizedDescription)", isError: true)
                self.reloadCatalogAndHeader()
            }
        }
    }

    @objc private func importModuleTapped() {
        MarcoHaptics.selection()
        let alert = UIAlertController(
            title: "导入扩展模块包",
            message: "支持输入模块包 HTTPS 下载链接、Marco 模块 JSON 或 SpiderAdapterPack 转译规则 JSON。",
            preferredStyle: .alert
        )
        alert.addTextField { tf in
            tf.placeholder = "粘贴 HTTPS 模块包链接或 JSON 内容"
            tf.autocapitalizationType = .none
            tf.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "安装输入内容", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text ?? ""
            self.performModuleImport(rawInput: raw)
        })
        alert.addAction(UIAlertAction(title: "从剪贴板粘贴并安装", style: .default) { [weak self] _ in
            guard let self = self else { return }
            let clip = UIPasteboard.general.string ?? ""
            self.performModuleImport(rawInput: clip)
        })
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(alert, animated: true)
    }

    private func performModuleImport(rawInput: String) {
        Task { @MainActor [weak self] in
            guard let self = self else { return }
            do {
                let rec = try await self.manager.importModulePackage(fromJsonOrUrl: rawInput)
                MarcoHaptics.success()
                self.showStatusBanner("✓ 模块「\(rec.moduleId)」已安装启用（\(Self.formatBytes(rec.installedBytes))）")
                self.reloadCatalogAndHeader()
            } catch {
                self.showStatusBanner("导入失败：\(error.localizedDescription)", isError: true)
            }
        }
    }

    @objc private func manageRepositoriesTapped() {
        MarcoHaptics.selection()
        let repos = manager.customRepositories
        let msg = repos.isEmpty
            ? "当前使用内置官方模块目录。可添加第三方 HTTPS 模块索引 JSON 地址扩展更多源适配包。"
            : "已订阅 \(repos.count) 个自定义模块仓库：\n" + repos.map { "• \($0.name)（\($0.lastSyncedCount) 项）" }.joined(separator: "\n")

        let sheet = UIAlertController(title: "自定义模块仓库", message: msg, preferredStyle: .actionSheet)
        sheet.addAction(UIAlertAction(title: "添加并同步仓库 URL", style: .default) { [weak self] _ in
            self?.presentAddRepositoryAlert()
        })
        for repo in repos {
            sheet.addAction(UIAlertAction(title: "移除「\(repo.name)」", style: .destructive) { [weak self] _ in
                self?.manager.removeCustomRepository(url: repo.url)
                self?.showStatusBanner("已移除自定义模块仓库：\(repo.name)")
                self?.reloadCatalogAndHeader()
            })
        }
        sheet.addAction(UIAlertAction(title: "关闭", style: .cancel))
        if let pop = sheet.popoverPresentationController {
            pop.sourceView = summaryCard
            pop.sourceRect = summaryCard.bounds
        }
        present(sheet, animated: true)
    }

    private func presentAddRepositoryAlert() {
        let alert = UIAlertController(
            title: "添加自定义模块仓库",
            message: "请输入返回模块索引 JSON 的 HTTPS 地址：",
            preferredStyle: .alert
        )
        alert.addTextField { tf in
            tf.placeholder = "输入 HTTPS 模块仓库索引地址"
            tf.keyboardType = .URL
            tf.autocapitalizationType = .none
            tf.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "同步仓库", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let url = alert?.textFields?.first?.text ?? ""
            Task { @MainActor [weak self] in
                guard let self = self else { return }
                do {
                    let count = try await self.manager.syncCustomRepository(url: url)
                    MarcoHaptics.success()
                    self.showStatusBanner("✓ 仓库同步成功，新增 / 更新 \(count) 个可用模块")
                    self.reloadCatalogAndHeader()
                } catch {
                    self.showStatusBanner("仓库同步失败：\(error.localizedDescription)", isError: true)
                }
            }
        })
        present(alert, animated: true)
    }

    @objc private func resetDefaultsTapped() {
        MarcoHaptics.selection()
        let alert = UIAlertController(
            title: "恢复默认模块配置",
            message: "将卸载所有已下载的扩展模块并恢复核心引擎默认智能调度策略，是否继续？",
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "恢复默认", style: .destructive) { [weak self] _ in
            guard let self = self else { return }
            self.manager.resetAllModulesToDefaults()
            MarcoHaptics.success()
            self.showStatusBanner("✓ 已恢复全部核心引擎与扩展模块默认状态")
            self.reloadCatalogAndHeader()
        })
        present(alert, animated: true)
    }

    private func handleInstallOrUninstall(item: MarcoModuleCatalogItem) {
        let modId = item.descriptor.id
        guard !item.descriptor.isCoreEngine, !installingModuleIds.contains(modId) else { return }
        MarcoHaptics.selection()

        if case .installed(_, let hasUpdate) = item.status, !hasUpdate {
            do {
                try manager.uninstallModule(id: modId)
                showStatusBanner("已卸载模块「\(item.descriptor.title)」")
                reloadCatalogAndHeader()
            } catch {
                showStatusBanner(error.localizedDescription, isError: true)
            }
            return
        }

        installingModuleIds.insert(modId)
        reloadCatalogAndHeader()
        Task { @MainActor [weak self] in
            guard let self = self else { return }
            do {
                let rec = try await self.manager.installModule(id: modId)
                self.installingModuleIds.remove(modId)
                MarcoHaptics.success()
                self.showStatusBanner("✓ 「\(item.descriptor.title)」安装完成（SHA-256 \(rec.sha256.prefix(8))…）")
                self.reloadCatalogAndHeader()
            } catch {
                self.installingModuleIds.remove(modId)
                self.showStatusBanner("安装「\(item.descriptor.title)」失败：\(error.localizedDescription)", isError: true)
                self.reloadCatalogAndHeader()
            }
        }
    }

    private func handleToggleEnabled(item: MarcoModuleCatalogItem, isOn: Bool) {
        do {
            try manager.setModuleEnabled(id: item.descriptor.id, enabled: isOn)
            MarcoHaptics.selection()
            showStatusBanner("\(isOn ? "✓ 已启用" : "已停用")「\(item.descriptor.title)」")
            reloadCatalogAndHeader()
        } catch {
            showStatusBanner(error.localizedDescription, isError: true)
            reloadCatalogAndHeader()
        }
    }

    private func presentPresetPicker(for item: MarcoModuleCatalogItem, anchorView: UIView) {
        guard !item.descriptor.presets.isEmpty else { return }
        MarcoHaptics.selection()
        let currentPreset = item.activePresetId
        let sheet = UIAlertController(
            title: "\(item.descriptor.title) · 工作预设",
            message: "切换后立即对后续及当前播放/源解析会话生效",
            preferredStyle: .actionSheet
        )
        for preset in item.descriptor.presets {
            let prefix = (preset.id == currentPreset) ? "✓ " : ""
            sheet.addAction(UIAlertAction(title: "\(prefix)\(preset.title)", style: .default) { [weak self] _ in
                guard let self = self else { return }
                do {
                    try self.manager.setModuleActivePreset(id: item.descriptor.id, presetId: preset.id)
                    MarcoHaptics.selection()
                    self.showStatusBanner("✓ 「\(item.descriptor.title)」已切换为：\(preset.title)")
                    self.reloadCatalogAndHeader()
                } catch {
                    self.showStatusBanner(error.localizedDescription, isError: true)
                }
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        if let pop = sheet.popoverPresentationController {
            pop.sourceView = anchorView
            pop.sourceRect = anchorView.bounds
        }
        present(sheet, animated: true)
    }

    // MARK: - UITableViewDataSource & Delegate

    public func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        displayedItems.count
    }

    public func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(
            withIdentifier: ModuleCatalogCardCell.reuseIdentifier,
            for: indexPath
        ) as! ModuleCatalogCardCell
        let item = displayedItems[indexPath.row]
        let isInstalling = installingModuleIds.contains(item.descriptor.id)
        cell.configure(
            with: item,
            isInstalling: isInstalling,
            onPrimaryAction: { [weak self] in
                self?.handleInstallOrUninstall(item: item)
            },
            onToggleEnabled: { [weak self] isOn in
                self?.handleToggleEnabled(item: item, isOn: isOn)
            },
            onSelectPreset: { [weak self] sourceView in
                self?.presentPresetPicker(for: item, anchorView: sourceView)
            }
        )
        return cell
    }

    // MARK: - Testing Hooks

    public var displayedModuleIdsForTesting: [String] {
        displayedItems.map(\.descriptor.id)
    }
}

// MARK: - Module Card Cell

private final class ModuleCatalogCardCell: UITableViewCell {
    static let reuseIdentifier = "ModuleCatalogCardCell"

    private let cardView = UIView()
    private let iconContainer = UIView()
    private let iconImageView = UIImageView()
    private let titleLabel = UILabel()
    private let metaBadgeLabel = UILabel()
    private let summaryLabel = UILabel()
    private let tagsLabel = UILabel()
    private let presetButton = UIButton(type: .system)
    private let statusFootLabel = UILabel()
    private let enableSwitch = UISwitch()
    private let actionButton = UIButton(type: .system)

    private var onPrimaryAction: (() -> Void)?
    private var onToggleEnabled: ((Bool) -> Void)?
    private var onSelectPreset: ((UIView) -> Void)?

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        selectionStyle = .none
        backgroundColor = .clear
        contentView.backgroundColor = .clear

        cardView.translatesAutoresizingMaskIntoConstraints = false
        cardView.backgroundColor = MarcoColors.cardSurface
        cardView.applyContinuousCorners(16)
        cardView.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        contentView.addSubview(cardView)

        let vStack = UIStackView()
        vStack.translatesAutoresizingMaskIntoConstraints = false
        vStack.axis = .vertical
        vStack.spacing = 9
        cardView.addSubview(vStack)

        NSLayoutConstraint.activate([
            cardView.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 6),
            cardView.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16),
            cardView.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16),
            cardView.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -6),

            vStack.topAnchor.constraint(equalTo: cardView.topAnchor, constant: 14),
            vStack.leadingAnchor.constraint(equalTo: cardView.leadingAnchor, constant: 14),
            vStack.trailingAnchor.constraint(equalTo: cardView.trailingAnchor, constant: -14),
            vStack.bottomAnchor.constraint(equalTo: cardView.bottomAnchor, constant: -14),
        ])

        let topRow = UIStackView()
        topRow.axis = .horizontal
        topRow.spacing = 10
        topRow.alignment = .center

        iconContainer.translatesAutoresizingMaskIntoConstraints = false
        iconContainer.applyContinuousCorners(10)
        iconImageView.translatesAutoresizingMaskIntoConstraints = false
        iconImageView.contentMode = .scaleAspectFit
        iconContainer.addSubview(iconImageView)
        NSLayoutConstraint.activate([
            iconContainer.widthAnchor.constraint(equalToConstant: 36),
            iconContainer.heightAnchor.constraint(equalToConstant: 36),
            iconImageView.centerXAnchor.constraint(equalTo: iconContainer.centerXAnchor),
            iconImageView.centerYAnchor.constraint(equalTo: iconContainer.centerYAnchor),
            iconImageView.widthAnchor.constraint(equalToConstant: 19),
            iconImageView.heightAnchor.constraint(equalToConstant: 19),
        ])

        let titleStack = UIStackView()
        titleStack.axis = .vertical
        titleStack.spacing = 2
        titleLabel.font = UIFont.systemFont(ofSize: 15, weight: .semibold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 2
        metaBadgeLabel.font = UIFont.monospacedSystemFont(ofSize: 11.5, weight: .medium)
        metaBadgeLabel.textColor = MarcoColors.secondaryText
        metaBadgeLabel.numberOfLines = 1
        titleStack.addArrangedSubview(titleLabel)
        titleStack.addArrangedSubview(metaBadgeLabel)

        enableSwitch.addTarget(self, action: #selector(switchChanged(_:)), for: .valueChanged)

        topRow.addArrangedSubview(iconContainer)
        topRow.addArrangedSubview(titleStack)
        topRow.addArrangedSubview(enableSwitch)
        vStack.addArrangedSubview(topRow)

        summaryLabel.font = UIFont.systemFont(ofSize: 13, weight: .regular)
        summaryLabel.textColor = MarcoColors.secondaryText
        summaryLabel.numberOfLines = 0
        vStack.addArrangedSubview(summaryLabel)

        tagsLabel.font = UIFont.systemFont(ofSize: 12, weight: .medium)
        tagsLabel.numberOfLines = 2
        vStack.addArrangedSubview(tagsLabel)

        presetButton.contentHorizontalAlignment = .left
        presetButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        presetButton.backgroundColor = MarcoColors.subtleFill
        presetButton.contentEdgeInsets = UIEdgeInsets(top: 7, left: 10, bottom: 7, right: 10)
        presetButton.applyContinuousCorners(9)
        presetButton.addTarget(self, action: #selector(presetTapped), for: .touchUpInside)
        vStack.addArrangedSubview(presetButton)

        let bottomRow = UIStackView()
        bottomRow.axis = .horizontal
        bottomRow.spacing = 8
        bottomRow.alignment = .center

        statusFootLabel.font = UIFont.systemFont(ofSize: 12, weight: .medium)
        statusFootLabel.textColor = MarcoColors.secondaryText
        statusFootLabel.numberOfLines = 1
        statusFootLabel.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        actionButton.translatesAutoresizingMaskIntoConstraints = false
        actionButton.heightAnchor.constraint(equalToConstant: 32).isActive = true
        actionButton.contentEdgeInsets = UIEdgeInsets(top: 0, left: 14, bottom: 0, right: 14)
        actionButton.titleLabel?.font = UIFont.systemFont(ofSize: 13, weight: .semibold)
        actionButton.applyContinuousCorners(16)
        actionButton.setContentHuggingPriority(.required, for: .horizontal)
        actionButton.setContentCompressionResistancePriority(.required, for: .horizontal)
        actionButton.addTarget(self, action: #selector(primaryActionTapped), for: .touchUpInside)

        bottomRow.addArrangedSubview(statusFootLabel)
        bottomRow.addArrangedSubview(actionButton)
        vStack.addArrangedSubview(bottomRow)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(
        with item: MarcoModuleCatalogItem,
        isInstalling: Bool,
        onPrimaryAction: @escaping () -> Void,
        onToggleEnabled: @escaping (Bool) -> Void,
        onSelectPreset: @escaping (UIView) -> Void
    ) {
        self.onPrimaryAction = onPrimaryAction
        self.onToggleEnabled = onToggleEnabled
        self.onSelectPreset = onSelectPreset

        let desc = item.descriptor
        accessibilityIdentifier = "marco.modules.card.\(desc.id)"
        cardView.applyHairlineBorder(color: MarcoColors.hairlineBorder)

        let tint = Self.categoryTint(for: desc.category)
        iconContainer.backgroundColor = tint.withAlphaComponent(0.14)
        iconImageView.image = MarcoSymbols.image(desc.symbolName, pointSize: 16, weight: .semibold)
            ?? MarcoSymbols.image(desc.category.symbolName, pointSize: 16, weight: .semibold)
        iconImageView.tintColor = tint

        titleLabel.text = desc.title
        let recPrefix = desc.isRecommended ? "★ 推荐 · " : ""
        metaBadgeLabel.text = "\(recPrefix)\(desc.category.titleZh) · v\(desc.version) · \(desc.licenseSpdx)"
        summaryLabel.text = desc.summary

        tagsLabel.text = desc.adaptedTargets.map { "[\($0)]" }.joined(separator: "  ")
        tagsLabel.textColor = tint

        enableSwitch.accessibilityIdentifier = "marco.modules.switch.\(desc.id)"
        actionButton.accessibilityIdentifier = "marco.modules.action.\(desc.id)"
        presetButton.accessibilityIdentifier = "marco.modules.preset.\(desc.id)"

        if !desc.presets.isEmpty && item.isInstalledOrCore {
            let activeTitle = desc.presets.first(where: { $0.id == item.activePresetId })?.title ?? item.activePresetId
            presetButton.isHidden = false
            presetButton.setTitle("当前策略：\(activeTitle)  ▾", for: .normal)
            presetButton.setTitleColor(MarcoColors.primaryText, for: .normal)
        } else {
            presetButton.isHidden = true
        }

        switch item.status {
        case .coreReady(let enabled, _):
            enableSwitch.isHidden = false
            enableSwitch.isOn = enabled
            enableSwitch.onTintColor = tint
            statusFootLabel.text = enabled ? "● 原生签名框架已就绪" : "○ 已在模块管理中停用"
            actionButton.isHidden = true

        case .coreLiteMode(let enabled, _):
            enableSwitch.isHidden = false
            enableSwitch.isOn = enabled
            enableSwitch.onTintColor = tint
            statusFootLabel.text = "轻量构建桩模式（真机完整版已内嵌）"
            actionButton.isHidden = true

        case .notInstalled:
            enableSwitch.isHidden = true
            actionButton.isHidden = false
            statusFootLabel.text = "按需下载 · 约 \(ModuleManagerViewController.formatBytes(desc.estimatedSizeBytes))"
            if isInstalling {
                actionButton.isEnabled = false
                actionButton.setTitle("安装中…", for: .normal)
                actionButton.backgroundColor = MarcoColors.primaryActionFill.withAlphaComponent(0.6)
                actionButton.setTitleColor(MarcoColors.primaryActionForeground, for: .normal)
                actionButton.layer.borderWidth = 0
            } else {
                actionButton.isEnabled = true
                actionButton.setTitle("下载安装", for: .normal)
                actionButton.backgroundColor = MarcoColors.primaryActionFill
                actionButton.setTitleColor(MarcoColors.primaryActionForeground, for: .normal)
                actionButton.layer.borderWidth = 0
            }

        case .installed(let rec, let hasUpdate):
            enableSwitch.isHidden = false
            enableSwitch.isOn = rec.isEnabled
            enableSwitch.onTintColor = tint
            actionButton.isHidden = false
            actionButton.isEnabled = !isInstalling
            let statePrefix = rec.isEnabled ? "✓ 已挂载生效" : "已暂停挂载"
            statusFootLabel.text = "\(statePrefix) · \(ModuleManagerViewController.formatBytes(rec.installedBytes)) · SHA-256 已验"
            if hasUpdate {
                actionButton.setTitle("更新", for: .normal)
                actionButton.backgroundColor = MarcoColors.primaryActionFill
                actionButton.setTitleColor(MarcoColors.primaryActionForeground, for: .normal)
                actionButton.layer.borderWidth = 0
            } else {
                actionButton.setTitle("卸载", for: .normal)
                actionButton.backgroundColor = MarcoColors.subtleFill
                actionButton.setTitleColor(MarcoColors.destructive, for: .normal)
                actionButton.applyHairlineBorder(color: MarcoColors.hairlineBorder)
            }
        }
    }

    private static func categoryTint(for category: MarcoModuleCategory) -> UIColor {
        switch category {
        case .coreEngine: return UIColor(red: 0.14, green: 0.62, blue: 0.44, alpha: 1.0)
        case .mpvPlayback: return UIColor(red: 0.56, green: 0.34, blue: 0.88, alpha: 1.0)
        case .pythonAdapter: return UIColor(red: 0.16, green: 0.50, blue: 0.90, alpha: 1.0)
        case .jsMultiSource: return UIColor(red: 0.90, green: 0.52, blue: 0.12, alpha: 1.0)
        case .streamSniffer: return UIColor(red: 0.06, green: 0.58, blue: 0.68, alpha: 1.0)
        case .subtitleDanmaku: return UIColor(red: 0.84, green: 0.28, blue: 0.42, alpha: 1.0)
        }
    }

    @objc private func primaryActionTapped() {
        onPrimaryAction?()
    }

    @objc private func switchChanged(_ sender: UISwitch) {
        onToggleEnabled?(sender.isOn)
    }

    @objc private func presetTapped() {
        onSelectPreset?(presetButton)
    }
}
