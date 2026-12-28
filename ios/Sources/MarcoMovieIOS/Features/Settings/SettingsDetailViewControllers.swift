// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — Complete Functional Settings Detail View Controllers (All 10 Categories Upgraded)

import AuthenticationServices
import MarcoIOSCore
import UIKit
import UniformTypeIdentifiers

// MARK: - Shared Settings Table Base

public class MarcoBaseSettingsTableController: UITableViewController {
    public let store: AppStateStore
    private var visualDashboardHost: MarcoSettingsTableHeaderHostView?
    private var lastSizedDashboardWidth: CGFloat = 0

    public init(pageTitle: String, store: AppStateStore = .shared) {
        self.store = store
        super.init(style: .insetGrouped)
        self.title = pageTitle
    }

    @available(*, unavailable)
    public required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        tableView.backgroundColor = MarcoColors.canvasBackground
        tableView.rowHeight = UITableView.automaticDimension
        tableView.estimatedRowHeight = 52
        tableView.contentInset.bottom = 24
        tableView.verticalScrollIndicatorInsets.bottom = 24
        navigationItem.largeTitleDisplayMode = .never
    }

    public override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        resizeVisualDashboardHeaderIfNeeded(force: false)
    }

    func installVisualDashboard(_ dashboardView: UIView, accessibilityIdentifier: String) {
        let host = MarcoSettingsTableHeaderHostView(content: dashboardView)
        host.accessibilityIdentifier = accessibilityIdentifier
        visualDashboardHost = host
        tableView.tableHeaderView = host
        lastSizedDashboardWidth = 0
        resizeVisualDashboardHeaderIfNeeded(force: true)
    }

    func resizeVisualDashboardHeaderIfNeeded(force: Bool = false) {
        guard let host = visualDashboardHost else { return }
        let targetWidth = tableView.bounds.width
        guard targetWidth > 40 else { return }
        let inset = max(16, min(24, tableView.directionalLayoutMargins.leading))
        host.updateHorizontalInset(inset)
        if !force && abs(targetWidth - lastSizedDashboardWidth) < 0.5 {
            return
        }
        lastSizedDashboardWidth = targetWidth
        let fitting = host.systemLayoutSizeFitting(
            CGSize(width: targetWidth, height: UIView.layoutFittingCompressedSize.height),
            withHorizontalFittingPriority: .required,
            verticalFittingPriority: .fittingSizeLevel
        )
        let nextHeight = ceil(max(44, fitting.height))
        if abs(host.frame.height - nextHeight) > 0.5 || abs(host.frame.width - targetWidth) > 0.5 {
            host.frame = CGRect(x: 0, y: 0, width: targetWidth, height: nextHeight)
            tableView.tableHeaderView = host
        }
    }

    private static var settingsRowTitleFont: UIFont {
        let base = UIFont.systemFont(ofSize: 15, weight: .medium)
        return UIFontMetrics(forTextStyle: .body).scaledFont(for: base, maximumPointSize: 21)
    }

    func makeValueCell(title: String, detail: String? = nil, accessory: UITableViewCell.AccessoryType = .none) -> UITableViewCell {
        let cell = UITableViewCell(style: .value1, reuseIdentifier: nil)
        cell.backgroundColor = MarcoColors.cardSurface
        cell.preservesSuperviewLayoutMargins = false
        cell.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16)
        cell.contentView.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16)
        cell.textLabel?.text = title
        cell.textLabel?.font = Self.settingsRowTitleFont
        cell.textLabel?.textColor = MarcoColors.primaryText
        cell.detailTextLabel?.text = detail
        cell.detailTextLabel?.font = MarcoTypography.monospacedDigits(size: 13.5, weight: .regular, textStyle: .footnote)
        cell.detailTextLabel?.textColor = MarcoColors.secondaryText
        cell.accessoryType = accessory
        return cell
    }

    func makeSubtitleCell(title: String, subtitle: String, accessory: UITableViewCell.AccessoryType = .none) -> UITableViewCell {
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.backgroundColor = MarcoColors.cardSurface
        cell.preservesSuperviewLayoutMargins = false
        cell.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16)
        cell.contentView.directionalLayoutMargins = NSDirectionalEdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16)
        cell.textLabel?.text = title
        cell.textLabel?.font = Self.settingsRowTitleFont
        cell.textLabel?.textColor = MarcoColors.primaryText
        cell.detailTextLabel?.text = subtitle
        cell.detailTextLabel?.font = MarcoTypography.cardSubtitle
        cell.detailTextLabel?.textColor = MarcoColors.secondaryText
        cell.detailTextLabel?.numberOfLines = 0
        cell.accessoryType = accessory
        return cell
    }

    func makeToggleCell(title: String, subtitle: String? = nil, isOn: Bool, onChange: @escaping (Bool) -> Void) -> UITableViewCell {
        let cell = subtitle == nil
            ? makeValueCell(title: title)
            : makeSubtitleCell(title: title, subtitle: subtitle!)
        cell.selectionStyle = .none
        let toggle = UISwitch()
        toggle.isOn = isOn
        toggle.onTintColor = MarcoColors.accentTint
        toggle.addAction(UIAction { [weak toggle] _ in
            guard let toggle = toggle else { return }
            MarcoHaptics.selection()
            onChange(toggle.isOn)
        }, for: .valueChanged)
        cell.accessoryView = toggle
        return cell
    }

    /// Renders a crisp 28x28 rounded squircle SF Symbol badge image for settings rows.
    func makeIconBadgeImage(symbol: String, color: UIColor, side: CGFloat = 28) -> UIImage {
        let size = CGSize(width: side, height: side)
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { ctx in
            let rect = CGRect(origin: .zero, size: size)
            let path = UIBezierPath(roundedRect: rect, cornerRadius: side * 0.27)
            color.setFill()
            path.fill()

            let cg = ctx.cgContext
            cg.saveGState()
            path.addClip()
            if let grad = CGGradient(
                colorsSpace: CGColorSpaceCreateDeviceRGB(),
                colors: [
                    UIColor.white.withAlphaComponent(0.22).cgColor,
                    UIColor.clear.cgColor,
                    UIColor.black.withAlphaComponent(0.12).cgColor,
                ] as CFArray,
                locations: [0.0, 0.5, 1.0]
            ) {
                cg.drawLinearGradient(
                    grad,
                    start: CGPoint(x: size.width * 0.5, y: 0),
                    end: CGPoint(x: size.width * 0.5, y: size.height),
                    options: []
                )
            }
            cg.restoreGState()

            if let sym = MarcoSymbols.image(
                symbol,
                pointSize: side * 0.48,
                weight: .semibold,
                hierarchicalColor: .white
            ) {
                let symSize = sym.size
                let drawRect = CGRect(
                    x: (size.width - symSize.width) * 0.5,
                    y: (size.height - symSize.height) * 0.5,
                    width: symSize.width,
                    height: symSize.height
                )
                sym.draw(in: drawRect)
            }
        }
    }

    /// Renders a crisp 28x28 colored brand monogram tile (e.g. 豆 / TM / RT / IM / MC / TK / LB) for rating metrics.
    func makeMetricBadgeImage(
        monogram: String,
        background: UIColor,
        foreground: UIColor = .white,
        side: CGFloat = 28
    ) -> UIImage {
        let size = CGSize(width: side, height: side)
        let renderer = UIGraphicsImageRenderer(size: size)
        return renderer.image { _ in
            let rect = CGRect(origin: .zero, size: size)
            let path = UIBezierPath(roundedRect: rect, cornerRadius: side * 0.27)
            background.setFill()
            path.fill()

            let fontSize: CGFloat = monogram.count <= 1 ? side * 0.50 : side * 0.40
            let attrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: fontSize, weight: .heavy),
                .foregroundColor: foreground,
            ]
            let attr = NSAttributedString(string: monogram, attributes: attrs)
            let textSize = attr.size()
            let textRect = CGRect(
                x: (size.width - textSize.width) * 0.5,
                y: (size.height - textSize.height) * 0.5,
                width: textSize.width,
                height: textSize.height
            )
            attr.draw(in: textRect)
        }
    }

    func makeIconValueCell(
        title: String,
        detail: String? = nil,
        symbol: String,
        tint: UIColor,
        accessory: UITableViewCell.AccessoryType = .none
    ) -> UITableViewCell {
        let cell = makeValueCell(title: title, detail: detail, accessory: accessory)
        cell.imageView?.image = makeIconBadgeImage(symbol: symbol, color: tint)
        return cell
    }

    func makeIconSubtitleCell(
        title: String,
        subtitle: String,
        symbol: String,
        tint: UIColor,
        accessory: UITableViewCell.AccessoryType = .none
    ) -> UITableViewCell {
        let cell = makeSubtitleCell(title: title, subtitle: subtitle, accessory: accessory)
        cell.imageView?.image = makeIconBadgeImage(symbol: symbol, color: tint)
        return cell
    }

    func makeIconToggleCell(
        title: String,
        subtitle: String? = nil,
        symbol: String,
        tint: UIColor,
        isOn: Bool,
        onChange: @escaping (Bool) -> Void
    ) -> UITableViewCell {
        let cell = makeToggleCell(title: title, subtitle: subtitle, isOn: isOn, onChange: onChange)
        cell.imageView?.image = makeIconBadgeImage(symbol: symbol, color: tint)
        return cell
    }

    func showMessage(title: String, message: String) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "好的", style: .default))
        presentAlertSafely(alert)
    }

    /// Coordinated security-scoped reader for `UIDocumentPickerViewController` URLs (handles unmaterialized
    /// iCloud Drive / WeChat / Quark / Baidu FileProvider items cleanly with a hard byte cap).
    static func readSecurityScopedData(from url: URL, maxBytes: Int64 = 32 * 1024 * 1024) throws -> Data {
        let secured = url.startAccessingSecurityScopedResource()
        defer {
            if secured {
                url.stopAccessingSecurityScopedResource()
            }
        }
        if let vals = try? url.resourceValues(forKeys: [.fileSizeKey]),
           let size = vals.fileSize,
           Int64(size) > maxBytes
        {
            throw MarcoError.invalidFormat("所选文件超过 \(maxBytes / (1024 * 1024)) MB 上限")
        }
        var coordError: NSError?
        var readResult: Result<Data, Error>?
        let coordinator = NSFileCoordinator()
        coordinator.coordinate(readingItemAt: url, options: [], error: &coordError) { coordinatedUrl in
            do {
                let d = try Data(contentsOf: coordinatedUrl)
                if Int64(d.count) > maxBytes {
                    readResult = .failure(MarcoError.invalidFormat("所选文件超过 \(maxBytes / (1024 * 1024)) MB 上限"))
                } else {
                    readResult = .success(d)
                }
            } catch {
                readResult = .failure(error)
            }
        }
        if let res = readResult {
            return try res.get()
        }
        if let direct = try? Data(contentsOf: url) {
            guard Int64(direct.count) <= maxBytes else {
                throw MarcoError.invalidFormat("所选文件超过 \(maxBytes / (1024 * 1024)) MB 上限")
            }
            return direct
        }
        throw coordError ?? MarcoError.invalidFormat("无法读取所选本地文件")
    }

    /// Anchors an `.actionSheet` alert cleanly to the tapped cell on iPadOS instead of screen center.
    func anchorActionSheet(_ sheet: UIAlertController, to sourceView: UIView?) {
        anchorPopover(sheet.popoverPresentationController, to: sourceView)
    }

    /// Anchors any popover presentation controller (`UIActivityViewController`, `UIAlertController`, etc.)
    /// cleanly to the tapped view on iPadOS so presentations never crash or detach on iPad.
    func anchorPopover(_ popover: UIPopoverPresentationController?, to sourceView: UIView?) {
        guard let popover = popover else { return }
        let anchor = sourceView ?? view
        popover.sourceView = anchor
        popover.sourceRect = anchor?.bounds ?? CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
        popover.permittedArrowDirections = [.up, .down]
    }

    /// One-tap export of a lossless cross-platform `.json` backup file via native iOS Share Sheet
    /// (supports Save to Files, iCloud Drive, AirDrop, WeChat, Notes, etc. on iPhone, Duo, and iPad).
    func exportBackupFileNow(sourceView: UIView?) {
        do {
            let json = try store.storage.exportBackupJson()
            let fmt = DateFormatter()
            fmt.locale = Locale(identifier: "en_US_POSIX")
            fmt.dateFormat = "yyyyMMdd-HHmmss"
            let stamp = fmt.string(from: Date())
            let fileName = "MarcoMovie-Backup-\(stamp).json"
            let exportDir = FileManager.default.temporaryDirectory.appendingPathComponent("MarcoBackups", isDirectory: true)
            try FileManager.default.createDirectory(at: exportDir, withIntermediateDirectories: true)
            let fileUrl = exportDir.appendingPathComponent(fileName)
            try Data(json.utf8).write(to: fileUrl, options: .atomic)

            let activityVC = UIActivityViewController(activityItems: [fileUrl], applicationActivities: nil)
            anchorPopover(activityVC.popoverPresentationController, to: sourceView)
            present(activityVC, animated: true)
        } catch {
            showMessage(title: "导出备份失败", message: error.localizedDescription)
        }
    }

    func presentAlertSafely(_ alert: UIAlertController, retriesRemaining: Int = 30) {
        if let existing = presentedViewController {
            let clsName = String(describing: type(of: existing))
            let isTransientPicker = existing is UIDocumentPickerViewController
                || clsName.contains("DocumentPicker")
                || clsName.contains("PHPicker")
            if isTransientPicker || existing.isBeingDismissed || existing.isBeingPresented {
                if let coordinator = existing.transitionCoordinator {
                    coordinator.animate(alongsideTransition: nil) { [weak self] _ in
                        DispatchQueue.main.async {
                            self?.presentAlertSafely(alert, retriesRemaining: max(0, retriesRemaining - 1))
                        }
                    }
                    return
                }
                if retriesRemaining > 0 {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.04) { [weak self] in
                        self?.presentAlertSafely(alert, retriesRemaining: retriesRemaining - 1)
                    }
                    return
                }
            }
        }
        guard alert.presentingViewController == nil else { return }
        if presentedViewController == nil {
            present(alert, animated: true)
        } else if let top = presentedViewController,
                  !(top is UIDocumentPickerViewController),
                  !top.isBeingDismissed
        {
            top.present(alert, animated: true)
        }
    }

    func makeSliderCell(
        title: String,
        value: Float,
        min: Float,
        max: Float,
        format: @escaping (Float) -> String,
        onChange: @escaping (Float) -> Void
    ) -> UITableViewCell {
        let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
        cell.backgroundColor = MarcoColors.cardSurface
        cell.selectionStyle = .none

        let label = UILabel()
        label.translatesAutoresizingMaskIntoConstraints = false
        label.text = title
        label.font = MarcoTypography.cardTitle
        label.textColor = MarcoColors.primaryText

        let valLabel = UILabel()
        valLabel.translatesAutoresizingMaskIntoConstraints = false
        valLabel.text = format(value)
        valLabel.font = MarcoTypography.monospacedDigits(size: 13, weight: .medium)
        valLabel.textColor = MarcoColors.secondaryText

        let slider = UISlider()
        slider.translatesAutoresizingMaskIntoConstraints = false
        slider.minimumValue = min
        slider.maximumValue = max
        slider.value = value
        slider.minimumTrackTintColor = MarcoColors.accentTint
        slider.addAction(UIAction { [weak slider, weak valLabel] _ in
            guard let slider = slider else { return }
            valLabel?.text = format(slider.value)
            onChange(slider.value)
        }, for: .valueChanged)

        cell.contentView.addSubview(label)
        cell.contentView.addSubview(valLabel)
        cell.contentView.addSubview(slider)
        NSLayoutConstraint.activate([
            label.topAnchor.constraint(equalTo: cell.contentView.topAnchor, constant: 10),
            label.leadingAnchor.constraint(equalTo: cell.contentView.leadingAnchor, constant: 16),
            valLabel.centerYAnchor.constraint(equalTo: label.centerYAnchor),
            valLabel.trailingAnchor.constraint(equalTo: cell.contentView.trailingAnchor, constant: -16),
            slider.topAnchor.constraint(equalTo: label.bottomAnchor, constant: 6),
            slider.leadingAnchor.constraint(equalTo: cell.contentView.leadingAnchor, constant: 16),
            slider.trailingAnchor.constraint(equalTo: cell.contentView.trailingAnchor, constant: -16),
            slider.bottomAnchor.constraint(equalTo: cell.contentView.bottomAnchor, constant: -10),
        ])
        return cell
    }

    func applyAiLockedRowAppearance(to cell: UITableViewCell, isToggleRow: Bool = false) {
        cell.textLabel?.textColor = MarcoColors.tertiaryText
        cell.detailTextLabel?.textColor = MarcoColors.tertiaryText
        if !isToggleRow {
            cell.accessoryType = .none
            let lockIcon = UIImageView(
                image: MarcoSymbols.image(
                    "lock.fill",
                    pointSize: 13,
                    weight: .semibold,
                    hierarchicalColor: MarcoColors.tertiaryText
                )
            )
            lockIcon.sizeToFit()
            cell.accessoryView = lockIcon
        }
    }

    func aiCredentialSummary(for instance: AiProviderInstance) -> String {
        if instance.authMode == .localNoAuth || AiService.isLoopbackBaseUrl(instance.baseUrl) {
            return "本地免密钥"
        }
        if instance.authMode.isOAuthMode {
            if let bundle = store.storage.aiOAuthTokenBundle(forInstanceId: instance.id), bundle.hasAccessToken {
                let label = !instance.accountLabel.isEmpty ? instance.accountLabel : bundle.accountLabel
                return label.isEmpty ? "OAuth 已授权" : "已授权（\(label)）"
            }
            let fallbackSecret = store.storage.aiSecret(forProfileId: instance.id).trimmingCharacters(in: .whitespacesAndNewlines)
            if !fallbackSecret.isEmpty {
                return "OAuth 密钥已就绪"
            }
            return "未授权"
        }
        let secret = store.storage.aiSecret(forProfileId: instance.id).trimmingCharacters(in: .whitespacesAndNewlines)
        return secret.isEmpty ? "未填 API Key" : "API Key 已就绪"
    }

    func promptAiLabPasscodeUnlock(
        onBeforeClear: (() -> Void)? = nil,
        onStateChanged: (() -> Void)? = nil
    ) {
        let alert = UIAlertController(
            title: "Ed25519 AI 实验室口令",
            message: "粘贴官方签发的 MMAILAB1.<payload>.<signature> 口令进行离线验签。",
            preferredStyle: .alert
        )
        alert.addTextField {
            $0.placeholder = "MMAILAB1..."
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if store.isAiLabUnlocked {
            alert.addAction(UIAlertAction(title: "清除口令并锁定", style: .destructive) { [weak self] _ in
                onBeforeClear?()
                self?.store.clearAiLabPasscode()
                self?.tableView.reloadData()
                onStateChanged?()
            })
        }
        alert.addAction(UIAlertAction(title: "验签解锁", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let token = alert?.textFields?.first?.text ?? ""
            switch self.store.unlockAiLab(passcode: token) {
            case .success(let claims):
                MarcoHaptics.success()
                self.tableView.reloadData()
                onStateChanged?()
                self.showMessage(title: "解锁成功", message: "已通过 Ed25519 离线验签，欢迎使用 AI 观影实验室（\(claims.subject)）。")
            case .failure(let err):
                MarcoHaptics.error()
                self.showMessage(title: "验签失败", message: err.localizedDescription)
            }
        })
        presentAlertSafely(alert)
    }
}

// MARK: - 1. 订阅与片源管理 -> See SourcesSettingsViewController.swift

// MARK: - 2. 网盘账号（11 大网盘）

public final class NetdiskAccountsSettingsViewController: MarcoBaseSettingsTableController {
    private var orderedDrives: [NetdiskProvider] = NetdiskProvider.defaultOrder

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "网盘授权与配置中心", store: store)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        loadDriveOrder()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        loadDriveOrder()
    }

    private func loadDriveOrder() {
        let raw = store.storage.preferences().netdiskDriveOrder
        let mapped = raw.compactMap { NetdiskProvider.fromKey($0) }
        var result = mapped
        for p in NetdiskProvider.defaultOrder where !result.contains(p) {
            result.append(p)
        }
        orderedDrives = result
        tableView.reloadData()
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 3 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "统一配置中心与线路优先级"
        case 1: return "11 大网盘授权状态"
        case 2: return "选线策略"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        switch section {
        case 1: return "网盘凭据采用 Apple Keychain 加密存储，一次授权即可全片源复用。"
        case 2: return "开启后，多网盘分享线路并存时将自动优先排列已登录网盘。"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 2
        case 1: return orderedDrives.count
        case 2: return 1
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0 {
            if indexPath.row == 0 {
                return makeSubtitleCell(
                    title: "打开统一配置中心",
                    subtitle: "已授权 \(store.loggedInNetdiskCount)/\(NetdiskProvider.defaultOrder.count) · 支持网页登录、内嵌扫码与一键校验",
                    accessory: .disclosureIndicator
                )
            }
            let orderChain = orderedDrives.map(\.tvName).joined(separator: " > ")
            return makeSubtitleCell(
                title: "调整网盘线路优先级",
                subtitle: "当前顺序：\(orderChain)",
                accessory: .disclosureIndicator
            )
        }
        if indexPath.section == 1 {
            let provider = orderedDrives[indexPath.row]
            let loggedIn = store.storage.isNetdiskLoggedIn(provider.rawValue)
            let cell = makeValueCell(
                title: provider.displayName,
                detail: loggedIn ? "已登录" : "未登录",
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = loggedIn ? MarcoColors.success : MarcoColors.secondaryText
            return cell
        }
        let prefs = store.storage.preferences()
        return makeToggleCell(
            title: "优先选择已登录网盘线路",
            isOn: prefs.prioritizeLoggedInDrives
        ) { [weak self] on in
            guard let self = self else { return }
            self.store.storage.updatePreferences { $0.prioritizeLoggedInDrives = on }
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
        }
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        if indexPath.section == 0 {
            if indexPath.row == 0 {
                openConfigCenter(initialDriveFilter: nil)
            } else {
                IOSDrivePrioritySheetViewController.presentSheet(from: self, store: store) { [weak self] in
                    self?.loadDriveOrder()
                }
            }
        } else if indexPath.section == 1 {
            let provider = orderedDrives[indexPath.row]
            openConfigCenter(initialDriveFilter: provider)
        }
    }

    private func openConfigCenter(initialDriveFilter: NetdiskProvider?) {
        if let nav = navigationController {
            guard nav.topViewController === self, nav.transitionCoordinator == nil else {
                return
            }
            let center = ConfigCenterViewController(store: store, initialDriveFilter: initialDriveFilter)
            nav.pushViewController(center, animated: true)
        } else {
            ConfigCenterViewController.presentSheet(
                from: self,
                store: store,
                initialDriveFilter: initialDriveFilter
            )
        }
    }
}

// MARK: - 3. 媒体库与局域网（Emby / Jellyfin / Plex / WebDAV / AList / SMB2）

public final class MediaLibrarySettingsViewController: MarcoBaseSettingsTableController {
    private var embyAccounts: [EmbyAccount] = []
    private var otherAccounts: [MediaLibraryAccount] = []
    private let visualDashboard = MediaLibraryVisualDashboardView()

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "媒体库与局域网", store: store)
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onSelectProtocol = { [weak self] kind in
            self?.presentDirectConnectionForm(for: kind)
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.media.visual_dashboard")

        let nc = NotificationCenter.default
        nc.addObserver(self, selector: #selector(handlePrivacyOrStateChanged), name: .marcoPrivacyDidChange, object: nil)
        nc.addObserver(self, selector: #selector(handlePrivacyOrStateChanged), name: .marcoStateDidChange, object: nil)
        reloadAccounts()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reloadAccounts()
    }

    @objc private func handlePrivacyOrStateChanged() {
        reloadAccounts()
    }

    private func reloadAccounts() {
        let isPriv = store.isPrivacySpaceUnlocked
        embyAccounts = store.storage.embyAccounts(isPrivate: isPriv)
        otherAccounts = store.storage.mediaLibraryAccounts(isPrivate: isPriv)
        visualDashboard.update(embyCount: embyAccounts.count, mediaAccounts: otherAccounts)
        resizeVisualDashboardHeaderIfNeeded(force: true)
        tableView.reloadData()
    }

    private func presentDirectConnectionForm(for kind: MediaLibraryKind) {
        let form = MediaServerConnectionFormViewController(store: store, kind: kind) { [weak self] in
            self?.reloadAccounts()
        }
        if let nav = navigationController {
            nav.pushViewController(form, animated: true)
        } else {
            MarcoModalPresenter.present(
                form,
                from: self,
                options: MarcoModalOptions(
                    detents: [.large],
                    preferredFormSheetSize: CGSize(width: 560, height: 640),
                    prefersGrabberVisible: true,
                    wrapInNavigationController: true
                )
            )
        }
    }

    private static func protocolBadgeStyle(for kind: MediaLibraryKind) -> (symbol: String, tint: UIColor) {
        switch kind {
        case .emby:
            return ("tv.fill", UIColor(red: 0.24, green: 0.68, blue: 0.28, alpha: 1))
        case .jellyfin:
            return ("film.fill", UIColor(red: 0.54, green: 0.38, blue: 0.90, alpha: 1))
        case .plex:
            return ("play.rectangle.fill", UIColor(red: 0.92, green: 0.60, blue: 0.08, alpha: 1))
        case .webdav:
            return ("externaldrive.connected.to.line.below.fill", UIColor(red: 0.16, green: 0.56, blue: 0.92, alpha: 1))
        case .smb2:
            return ("server.rack", UIColor(red: 0.20, green: 0.58, blue: 0.68, alpha: 1))
        case .alist:
            return ("square.stack.3d.up.fill", UIColor(red: 0.16, green: 0.64, blue: 0.54, alpha: 1))
        default:
            return ("folder.fill", MarcoColors.accentTint)
        }
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 3 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "添加媒体服务器或局域网共享"
        case 1: return "Emby 服务器（\(embyAccounts.count)）"
        case 2: return "Jellyfin / Plex / WebDAV / AList / SMB2（\(otherAccounts.count)）"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 1
        case 1: return max(embyAccounts.count, 1)
        case 2: return max(otherAccounts.count, 1)
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0 {
            return makeIconSubtitleCell(
                title: "打开资源库添加向导",
                subtitle: "支持 Emby、Jellyfin、Plex、WebDAV、SMB、AList",
                symbol: "plus.rectangle.on.folder.fill",
                tint: MarcoColors.accentTint,
                accessory: .disclosureIndicator
            )
        }
        if indexPath.section == 1 {
            if embyAccounts.isEmpty {
                let c = makeValueCell(title: "未添加 Emby 账号")
                c.selectionStyle = .none
                c.textLabel?.textColor = MarcoColors.secondaryText
                return c
            }
            let acc = embyAccounts[indexPath.row]
            let badge = Self.protocolBadgeStyle(for: .emby)
            let cell = makeIconSubtitleCell(
                title: acc.label.isEmpty ? "Emby" : acc.label,
                subtitle: "\(acc.baseUrl) · 点击进入浏览（可点右侧「编辑」或左滑测速/移除）",
                symbol: badge.symbol,
                tint: badge.tint,
                accessory: .none
            )
            cell.accessoryView = makeInlineEditAccessoryButton(
                identifier: "marco.settings.media.edit_emby.\(indexPath.row)"
            ) { [weak self] in
                guard let self = self else { return }
                AddResourceLibraryViewController.presentEditSheet(from: self, store: self.store, emby: acc) { [weak self] in
                    self?.reloadAccounts()
                }
            }
            return cell
        }
        if otherAccounts.isEmpty {
            let c = makeValueCell(title: "未添加其他媒体库或 SMB 共享")
            c.selectionStyle = .none
            c.textLabel?.textColor = MarcoColors.secondaryText
            return c
        }
        let acc = otherAccounts[indexPath.row]
        let addr = acc.baseUrl.isEmpty ? (acc.host.isEmpty ? acc.path : "\(acc.host)/\(acc.shareName)") : acc.baseUrl
        let badge = Self.protocolBadgeStyle(for: acc.kind)
        let isEditable = (acc.kind != .local && acc.kind != .personalCloud)
        let cell = makeIconSubtitleCell(
            title: "[\(acc.kind.displayName)] \(acc.label)",
            subtitle: isEditable
                ? "\(addr) · 点击进入浏览（可点右侧「编辑」或左滑测速/移除）"
                : "\(addr) · 点击进入浏览（左滑测速/移除）",
            symbol: badge.symbol,
            tint: badge.tint,
            accessory: isEditable ? .none : .disclosureIndicator
        )
        if isEditable {
            cell.accessoryView = makeInlineEditAccessoryButton(
                identifier: "marco.settings.media.edit_account.\(indexPath.row)"
            ) { [weak self] in
                guard let self = self else { return }
                AddResourceLibraryViewController.presentEditSheet(from: self, store: self.store, mediaAccount: acc) { [weak self] in
                    self?.reloadAccounts()
                }
            }
        }
        return cell
    }

    private func makeInlineEditAccessoryButton(identifier: String, onTap: @escaping () -> Void) -> UIView {
        let container = UIView(frame: CGRect(x: 0, y: 0, width: 74, height: 30))
        let btn = UIButton(type: .system)
        btn.frame = CGRect(x: 0, y: 1, width: 54, height: 28)
        btn.setTitle("编辑", for: .normal)
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        btn.setTitleColor(MarcoColors.accentTint, for: .normal)
        btn.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
        btn.applyContinuousCorners(14)
        btn.accessibilityIdentifier = identifier
        btn.addAction(UIAction { _ in
            MarcoHaptics.selection()
            onTap()
        }, for: .touchUpInside)

        let chevron = UIImageView(image: UIImage(systemName: "chevron.right"))
        chevron.tintColor = MarcoColors.tertiaryText
        chevron.contentMode = .scaleAspectFit
        chevron.frame = CGRect(x: 62, y: 8, width: 10, height: 14)

        container.addSubview(btn)
        container.addSubview(chevron)
        return container
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        if indexPath.section == 0 {
            AddResourceLibraryViewController.presentSheet(from: self, store: store) { [weak self] in
                self?.reloadAccounts()
            }
        } else if indexPath.section == 1, indexPath.row < embyAccounts.count {
            let acc = embyAccounts[indexPath.row]
            let browser = store.makeBrowserViewController(for: .emby(acc))
            navigationController?.pushViewController(browser, animated: true)
        } else if indexPath.section == 2, indexPath.row < otherAccounts.count {
            let acc = otherAccounts[indexPath.row]
            let browser = store.makeBrowserViewController(for: .mediaAccount(acc))
            navigationController?.pushViewController(browser, animated: true)
        }
    }

    public override func tableView(_ tableView: UITableView, canEditRowAt indexPath: IndexPath) -> Bool {
        (indexPath.section == 1 && !embyAccounts.isEmpty) || (indexPath.section == 2 && !otherAccounts.isEmpty)
    }

    public override func tableView(
        _ tableView: UITableView,
        trailingSwipeActionsConfigurationForRowAt indexPath: IndexPath
    ) -> UISwipeActionsConfiguration? {
        if indexPath.section == 1, indexPath.row < embyAccounts.count {
            let acc = embyAccounts[indexPath.row]
            return makeSwipeActions(
                onDelete: { [weak self] in self?.removeEmbyAccount(acc) },
                onTest: { [weak self] in
                    guard let self = self else { return }
                    self.testConnection(site: self.store.makeMediaLibrarySite(forEmby: acc))
                },
                onEdit: { [weak self] in
                    guard let self = self else { return }
                    AddResourceLibraryViewController.presentEditSheet(from: self, store: self.store, emby: acc) { [weak self] in
                        self?.reloadAccounts()
                    }
                }
            )
        }
        if indexPath.section == 2, indexPath.row < otherAccounts.count {
            let acc = otherAccounts[indexPath.row]
            return makeSwipeActions(
                onDelete: { [weak self] in self?.removeMediaAccount(acc) },
                onTest: { [weak self] in
                    guard let self = self else { return }
                    self.testConnection(site: self.store.makeMediaLibrarySite(forMediaAccount: acc))
                },
                onEdit: (acc.kind == .local || acc.kind == .personalCloud) ? nil : { [weak self] in
                    guard let self = self else { return }
                    AddResourceLibraryViewController.presentEditSheet(from: self, store: self.store, mediaAccount: acc) { [weak self] in
                        self?.reloadAccounts()
                    }
                }
            )
        }
        return nil
    }

    public override func tableView(
        _ tableView: UITableView,
        contextMenuConfigurationForRowAt indexPath: IndexPath,
        point: CGPoint
    ) -> UIContextMenuConfiguration? {
        if indexPath.section == 1, indexPath.row < embyAccounts.count {
            let acc = embyAccounts[indexPath.row]
            return UIContextMenuConfiguration(identifier: nil, previewProvider: nil) { [weak self] _ in
                guard let self = self else { return nil }
                return UIMenu(title: acc.label, children: [
                    UIAction(title: "进入浏览", image: UIImage(systemName: "play.rectangle.on.rectangle")) { [weak self] _ in
                        guard let self = self else { return }
                        self.navigationController?.pushViewController(self.store.makeBrowserViewController(for: .emby(acc)), animated: true)
                    },
                    UIAction(title: "编辑参数", image: UIImage(systemName: "slider.horizontal.3")) { [weak self] _ in
                        guard let self = self else { return }
                        AddResourceLibraryViewController.presentEditSheet(from: self, store: self.store, emby: acc) { [weak self] in
                            self?.reloadAccounts()
                        }
                    },
                    UIAction(title: "测试连通性", image: UIImage(systemName: "bolt.horizontal")) { [weak self] _ in
                        guard let self = self else { return }
                        self.testConnection(site: self.store.makeMediaLibrarySite(forEmby: acc))
                    },
                    UIAction(title: "移除", image: UIImage(systemName: "trash"), attributes: .destructive) { [weak self] _ in
                        self?.removeEmbyAccount(acc)
                    },
                ])
            }
        }
        if indexPath.section == 2, indexPath.row < otherAccounts.count {
            let acc = otherAccounts[indexPath.row]
            return UIContextMenuConfiguration(identifier: nil, previewProvider: nil) { [weak self] _ in
                guard let self = self else { return nil }
                var actions: [UIAction] = [
                    UIAction(title: "进入浏览", image: UIImage(systemName: "folder.fill")) { [weak self] _ in
                        guard let self = self else { return }
                        self.navigationController?.pushViewController(self.store.makeBrowserViewController(for: .mediaAccount(acc)), animated: true)
                    },
                ]
                if acc.kind != .local && acc.kind != .personalCloud {
                    actions.append(UIAction(title: "编辑参数", image: UIImage(systemName: "slider.horizontal.3")) { [weak self] _ in
                        guard let self = self else { return }
                        AddResourceLibraryViewController.presentEditSheet(from: self, store: self.store, mediaAccount: acc) { [weak self] in
                            self?.reloadAccounts()
                        }
                    })
                }
                actions.append(UIAction(title: "测试连通性", image: UIImage(systemName: "bolt.horizontal")) { [weak self] _ in
                    guard let self = self else { return }
                    self.testConnection(site: self.store.makeMediaLibrarySite(forMediaAccount: acc))
                })
                actions.append(UIAction(title: "移除", image: UIImage(systemName: "trash"), attributes: .destructive) { [weak self] _ in
                    self?.removeMediaAccount(acc)
                })
                return UIMenu(title: acc.label, children: actions)
            }
        }
        return nil
    }

    private func makeSwipeActions(
        onDelete: @escaping () -> Void,
        onTest: @escaping () -> Void,
        onEdit: (() -> Void)?
    ) -> UISwipeActionsConfiguration {
        var actions: [UIContextualAction] = []
        let del = UIContextualAction(style: .destructive, title: "移除") { _, _, done in
            onDelete()
            done(true)
        }
        actions.append(del)
        let test = UIContextualAction(style: .normal, title: "测速") { _, _, done in
            onTest()
            done(true)
        }
        test.backgroundColor = MarcoColors.accentTint
        actions.append(test)
        if let onEdit = onEdit {
            let edit = UIContextualAction(style: .normal, title: "编辑") { _, _, done in
                onEdit()
                done(true)
            }
            edit.backgroundColor = .systemOrange
            actions.append(edit)
        }
        let cfg = UISwipeActionsConfiguration(actions: actions)
        cfg.performsFirstActionWithFullSwipe = false
        return cfg
    }

    private func removeEmbyAccount(_ acc: EmbyAccount) {
        store.storage.deleteEmbyAccount(key: acc.key)
        store.reloadConfig()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        reloadAccounts()
    }

    private func removeMediaAccount(_ acc: MediaLibraryAccount) {
        store.storage.deleteMediaLibraryAccount(kind: acc.kind, key: acc.key)
        store.reloadConfig()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        reloadAccounts()
    }

    private func testConnection(site: CmsSite) {
        Task { [weak self] in
            guard let self = self else { return }
            let started = Date()
            do {
                let home = try await self.store.cmsClient.fetchHome(site: site, storage: self.store.storage)
                let ms = max(1, Int(Date().timeIntervalSince(started) * 1000))
                self.showMessage(
                    title: "连接成功（\(ms) ms）",
                    message: "检测到 \(home.categories.count) 个分区，\(home.listing.videos.count) 项媒体条目。"
                )
            } catch {
                self.showMessage(title: "连接失败", message: error.localizedDescription)
            }
        }
    }
}

// MARK: - 4. 播放与解码内核

public final class PlaybackSettingsViewController: MarcoBaseSettingsTableController {
    private let visualDashboard = PlaybackVisualDashboardView()

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "播放与解码内核", store: store)
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onSelectEngine = { [weak self] mode in
            guard let self = self else { return }
            self.updatePlaybackPreference { $0.iosEngineMode = mode }
            self.refreshPlaybackDashboardAndTable()
        }
        visualDashboard.onTapScreenZone = { [weak self] zone, anchor in
            guard let self = self else { return }
            self.presentDoubleTapActionPicker(
                forZone: zone,
                indexPath: IndexPath(row: zone, section: 1),
                sourceView: anchor
            )
        }
        visualDashboard.onToggleEnhancement = { [weak self] index in
            guard let self = self else { return }
            self.updatePlaybackPreference { prefs in
                switch index {
                case 0: prefs.anime4kLightweight.toggle()
                case 1: prefs.iosMpvLargeBuffer.toggle()
                case 2: prefs.playerKernel = (prefs.playerKernel == "range_proxy") ? "avkit" : "range_proxy"
                default: prefs.hlsAdStripEnabled.toggle()
                }
            }
            self.refreshPlaybackDashboardAndTable()
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.playback.visual_dashboard")
        visualDashboard.update(with: store.storage.preferences())
        resizeVisualDashboardHeaderIfNeeded(force: true)

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleExternalStateChanged),
            name: .marcoStateDidChange,
            object: nil
        )
    }

    private func refreshPlaybackDashboardAndTable() {
        visualDashboard.update(with: store.storage.preferences())
        resizeVisualDashboardHeaderIfNeeded(force: true)
        tableView.reloadData()
    }

    @objc private func handleExternalStateChanged() {
        guard isViewLoaded else { return }
        refreshPlaybackDashboardAndTable()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshPlaybackDashboardAndTable()
    }

    private func updatePlaybackPreference(_ mutation: (inout PlaybackPreferences) -> Void) {
        store.storage.updatePreferences(mutation)
        if isViewLoaded {
            visualDashboard.update(with: store.storage.preferences())
        }
        NotificationCenter.default.post(name: .marcoStateDidChange, object: nil)
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 5 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "工具栏与线路策略"
        case 1: return "全屏播放双击手势自定义"
        case 2: return "双解码内核与画质音效"
        case 3: return "播放行为、HUD 与片头片尾"
        case 4: return "网络缓冲、缓存上限与去广告"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 1 {
            return "全屏播放时双击屏幕左 / 中 / 右区域可触发对应快捷操作，修改后立即同步至播放器。"
        }
        return nil
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 2
        case 1: return 3
        case 2: return 6
        case 3: return 10
        case 4: return 3
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let prefs = store.storage.preferences()

        switch indexPath.section {
        case 0:
            if indexPath.row == 0 {
                let count = PlayerToolbarItemDescriptor.normalize(prefs.iosPlayerToolbarItems).count
                return makeIconValueCell(
                    title: "自定义播放器工具栏",
                    detail: "已启用 \(count) 项",
                    symbol: "slider.horizontal.below.rectangle",
                    tint: UIColor(red: 0.14, green: 0.54, blue: 0.92, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }
            return makeIconValueCell(
                title: "网盘线路与来源优先级",
                detail: "排序与偏好",
                symbol: "arrow.up.arrow.down",
                tint: UIColor(red: 0.20, green: 0.64, blue: 0.86, alpha: 1.0),
                accessory: .disclosureIndicator
            )

        case 1:
            switch indexPath.row {
            case 0:
                let cell = makeIconValueCell(
                    title: "左区双击（< 33%）",
                    detail: prefs.doubleTapLeftAction.title,
                    symbol: "gobackward.10",
                    tint: UIColor(red: 0.90, green: 0.50, blue: 0.14, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.double_tap.left"
                return cell
            case 1:
                let cell = makeIconValueCell(
                    title: "中区双击（33%–67%）",
                    detail: prefs.doubleTapCenterAction.title,
                    symbol: "playpause.fill",
                    tint: UIColor(red: 0.84, green: 0.28, blue: 0.36, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.double_tap.center"
                return cell
            default:
                let cell = makeIconValueCell(
                    title: "右区双击（> 67%）",
                    detail: prefs.doubleTapRightAction.title,
                    symbol: "goforward.10",
                    tint: UIColor(red: 0.16, green: 0.66, blue: 0.46, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.double_tap.right"
                return cell
            }

        case 2:
            switch indexPath.row {
            case 0:
                let mpvHint = MarcoBuildCapabilities.hasMpv ? "" : "（仅 AVPlayer 可用）"
                return makeIconValueCell(
                    title: "默认播放内核",
                    detail: "\(prefs.iosEngineMode.shortLabel)\(mpvHint)",
                    symbol: "cpu",
                    tint: UIColor(red: 0.54, green: 0.34, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 1:
                return makeIconValueCell(
                    title: "HDR 色调映射",
                    detail: prefs.hdrToneMapping.labelZh,
                    symbol: "sun.max.fill",
                    tint: UIColor(red: 0.92, green: 0.60, blue: 0.14, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 2:
                return makeIconToggleCell(
                    title: "HDR10 原生 EDR 输出（实验）",
                    subtitle: "默认关闭（BT.2390 色彩直通）；开启后在 XDR/OLED 屏尝试实验性原生 EDR",
                    symbol: "tv.fill",
                    tint: UIColor(red: 0.86, green: 0.36, blue: 0.26, alpha: 1.0),
                    isOn: prefs.experimentalHdr10NativeEdr
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.experimentalHdr10NativeEdr = on }
                }
            case 3:
                return makeIconToggleCell(
                    title: "Anime4K 轻量化超分",
                    subtitle: "在 libmpv 模式下启用低功耗动漫锐化着色器",
                    symbol: "wand.and.stars",
                    tint: UIColor(red: 0.34, green: 0.42, blue: 0.90, alpha: 1.0),
                    isOn: prefs.anime4kLightweight
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.anime4kLightweight = on }
                }
            case 4:
                return makeIconToggleCell(
                    title: "libmpv 高内存大缓冲 (256 MiB)",
                    subtitle: "在 6 GB 及以上内存设备的 libmpv 模式下增大预读缓存，减少 4K 卡顿",
                    symbol: "memorychip",
                    tint: UIColor(red: 0.14, green: 0.62, blue: 0.52, alpha: 1.0),
                    isOn: prefs.iosMpvLargeBuffer
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.iosMpvLargeBuffer = on }
                }
            default:
                return makeIconValueCell(
                    title: "人声增强预设",
                    detail: prefs.vocalLoudness.labelZh,
                    symbol: "waveform",
                    tint: UIColor(red: 0.18, green: 0.54, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }

        case 3:
            switch indexPath.row {
            case 0:
                return makeIconToggleCell(
                    title: "自动连播下一集",
                    symbol: "forward.end.fill",
                    tint: UIColor(red: 0.20, green: 0.64, blue: 0.46, alpha: 1.0),
                    isOn: prefs.autoNext
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.autoNext = on }
                }
            case 1:
                let cell = makeIconValueCell(
                    title: "倍速仅当剧生效",
                    detail: "新剧自动 1.0x",
                    symbol: "speedometer",
                    tint: UIColor(red: 0.16, green: 0.56, blue: 0.94, alpha: 1.0),
                    accessory: .none
                )
                cell.selectionStyle = .none
                cell.accessibilityIdentifier = "marco.settings.playback.speed_scope"
                return cell
            case 2:
                return makeIconValueCell(
                    title: "默认画面缩放",
                    detail: MarcoVideoAspectMode.fromPreference(prefs.defaultAspectMode).displayTitle,
                    symbol: "aspectratio.fill",
                    tint: UIColor(red: 0.42, green: 0.44, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 3:
                return makeStepperCell(
                    title: "默认跳过片头",
                    symbol: "forward.frame.fill",
                    tint: UIColor(red: 0.90, green: 0.54, blue: 0.14, alpha: 1.0),
                    valueSec: prefs.skipIntroSec
                ) { [weak self] sec in
                    self?.updatePlaybackPreference { $0.skipIntroSec = sec }
                }
            case 4:
                return makeStepperCell(
                    title: "默认跳过片尾",
                    symbol: "backward.frame.fill",
                    tint: UIColor(red: 0.84, green: 0.36, blue: 0.28, alpha: 1.0),
                    valueSec: prefs.skipOutroSec
                ) { [weak self] sec in
                    self?.updatePlaybackPreference { $0.skipOutroSec = sec }
                }
            case 5:
                return makeIconToggleCell(
                    title: "常驻播放时间与当前时钟",
                    subtitle: "无 HUD 播放时在右上角简洁显示播放进度、总时长与当前时间",
                    symbol: "clock.fill",
                    tint: UIColor(red: 0.22, green: 0.56, blue: 0.86, alpha: 1.0),
                    isOn: prefs.playerAlwaysShowClock
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.playerAlwaysShowClock = on }
                }
            case 6:
                let cell = makeIconValueCell(
                    title: "播放页剧名艺术字显示",
                    detail: prefs.playerClearLogoVisibilityMode.labelZh,
                    symbol: "sparkles.rectangle.stack.fill",
                    tint: UIColor(red: 0.58, green: 0.36, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.playback.clear_logo_visibility"
                return cell
            case 7:
                let cell = makeIconValueCell(
                    title: "播放页剧名艺术字位置",
                    detail: prefs.playerClearLogoPosition.labelZh,
                    symbol: "rectangle.inset.topleft.filled",
                    tint: UIColor(red: 0.26, green: 0.52, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.playback.clear_logo_position"
                return cell
            case 8:
                let pct = Int((PlaybackPreferences.clampPlayerClearLogoScale(prefs.playerClearLogoScale) * 100.0).rounded())
                let ox = Int(PlaybackPreferences.clampPlayerClearLogoOffset(prefs.playerClearLogoOffsetX).rounded())
                let oy = Int(PlaybackPreferences.clampPlayerClearLogoOffset(prefs.playerClearLogoOffsetY).rounded())
                let summary = (ox == 0 && oy == 0) ? "\(pct)%" : "\(pct)% · (\(ox), \(oy))"
                let cell = makeIconValueCell(
                    title: "剧名艺术字大小与位置微调",
                    detail: summary,
                    symbol: "arrow.up.left.and.down.right.and.arrow.up.right.and.down.left",
                    tint: UIColor(red: 0.16, green: 0.62, blue: 0.66, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.playback.clear_logo_tuning"
                return cell
            default:
                let fontSize = Int(PlaybackPreferences.clampSubtitleFontSize(prefs.subtitleFontSize).rounded())
                let offsetY = Int(PlaybackPreferences.clampSubtitleBottomOffset(prefs.subtitleBottomOffsetPt).rounded())
                let posSummary = offsetY == 0 ? "默认位置" : (offsetY > 0 ? "上移 \(offsetY) pt" : "下移 \(-offsetY) pt")
                let cell = makeIconValueCell(
                    title: "字幕大小与位置（纯文字无背景框）",
                    detail: "\(fontSize) pt · \(posSummary)",
                    symbol: "captions.bubble.fill",
                    tint: UIColor(red: 0.14, green: 0.58, blue: 0.86, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.playback.subtitle_appearance"
                return cell
            }

        default:
            switch indexPath.row {
            case 0:
                return makeIconToggleCell(
                    title: "网盘 4K 并发分片缓冲代理",
                    subtitle: "启用本地 Range Proxy 以提升高码率网盘拖动与起播速度",
                    symbol: "bolt.horizontal.circle.fill",
                    tint: UIColor(red: 0.90, green: 0.52, blue: 0.14, alpha: 1.0),
                    isOn: prefs.playerKernel == "range_proxy"
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.playerKernel = on ? "range_proxy" : "avkit" }
                }
            case 1:
                return makeIconToggleCell(
                    title: "HLS 切片去广告过滤",
                    subtitle: "自动剥离 M3U8 中混入的第三方插播广告切片",
                    symbol: "shield.lefthalf.filled",
                    tint: UIColor(red: 0.18, green: 0.64, blue: 0.44, alpha: 1.0),
                    isOn: prefs.hlsAdStripEnabled
                ) { [weak self] on in
                    self?.updatePlaybackPreference { $0.hlsAdStripEnabled = on }
                }
            default:
                let capText = prefs.diskCacheMaxMb == 0 ? "关闭磁盘预缓" : "\(prefs.diskCacheMaxMb) MB"
                return makeIconValueCell(
                    title: "磁盘流媒体缓存上限",
                    detail: capText,
                    symbol: "internaldrive.fill",
                    tint: UIColor(red: 0.36, green: 0.46, blue: 0.84, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }
        }
    }

    private func makeStepperCell(
        title: String,
        symbol: String,
        tint: UIColor,
        valueSec: Int,
        onChange: @escaping (Int) -> Void
    ) -> UITableViewCell {
        let cell = makeIconValueCell(title: title, detail: "\(valueSec) 秒", symbol: symbol, tint: tint)
        cell.selectionStyle = .none
        let stepper = UIStepper()
        stepper.minimumValue = 0
        stepper.maximumValue = 300
        stepper.stepValue = 5
        stepper.value = Double(valueSec)
        stepper.addAction(UIAction { [weak stepper, weak cell] _ in
            guard let stepper = stepper else { return }
            MarcoHaptics.light()
            let sec = Int(stepper.value)
            cell?.detailTextLabel?.text = "\(sec) 秒"
            onChange(sec)
        }, for: .valueChanged)
        cell.accessoryView = stepper
        return cell
    }

    private func presentDoubleTapActionPicker(forZone zone: Int, indexPath: IndexPath, sourceView: UIView?) {
        let prefs = store.storage.preferences()
        let currentAction: DoubleTapZoneAction
        let title: String
        switch zone {
        case 0:
            currentAction = prefs.doubleTapLeftAction
            title = "左区双击（< 33%）"
        case 1:
            currentAction = prefs.doubleTapCenterAction
            title = "中区双击（33%–67%）"
        default:
            currentAction = prefs.doubleTapRightAction
            title = "右区双击（> 67%）"
        }

        let sheet = UIAlertController(
            title: title,
            message: "选择全屏播放时双击该区域执行的快捷操作",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)

        for action in DoubleTapZoneAction.allCases {
            let label = (action == currentAction) ? "✓ \(action.title)" : action.title
            sheet.addAction(UIAlertAction(title: label, style: .default) { [weak self] _ in
                guard let self = self else { return }
                MarcoHaptics.selection()
                self.updatePlaybackPreference { next in
                    switch zone {
                    case 0: next.doubleTapLeftAction = action
                    case 1: next.doubleTapCenterAction = action
                    default: next.doubleTapRightAction = action
                    }
                }
                self.tableView.reloadRows(at: [indexPath], with: .none)
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        let tappedCell = tableView.cellForRow(at: indexPath)

        switch (indexPath.section, indexPath.row) {
        case (0, 0):
            let vc = PlayerToolbarCustomizerViewController(store: store) { [weak self] _ in
                NotificationCenter.default.post(name: .marcoStateDidChange, object: nil)
                self?.tableView.reloadData()
            }
            navigationController?.pushViewController(vc, animated: true)

        case (0, 1):
            IOSDrivePrioritySheetViewController.presentSheet(from: self, store: store)

        case (1, 0), (1, 1), (1, 2):
            presentDoubleTapActionPicker(forZone: indexPath.row, indexPath: indexPath, sourceView: tappedCell)

        case (2, 0):
            let sheet = UIAlertController(title: "选择默认播放内核", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for mode in IosPlaybackEngineMode.allCases {
                sheet.addAction(UIAlertAction(title: mode.labelZh, style: .default) { [weak self] _ in
                    self?.updatePlaybackPreference { $0.iosEngineMode = mode }
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (2, 1):
            let sheet = UIAlertController(title: "HDR 色调映射算法", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for mode in IosHdrToneMappingMode.allCases {
                sheet.addAction(UIAlertAction(title: mode.labelZh, style: .default) { [weak self] _ in
                    self?.updatePlaybackPreference { $0.hdrToneMapping = mode }
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (2, 5):
            let sheet = UIAlertController(title: "人声增强预设", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for preset in VocalLoudnessPreset.allCases {
                sheet.addAction(UIAlertAction(title: preset.labelZh, style: .default) { [weak self] _ in
                    self?.updatePlaybackPreference { $0.vocalLoudness = preset }
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (3, 1):
            break

        case (3, 2):
            let sheet = UIAlertController(title: "默认画面缩放", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for mode in MarcoVideoAspectMode.allCases {
                sheet.addAction(UIAlertAction(title: mode.displayTitle, style: .default) { [weak self] _ in
                    self?.updatePlaybackPreference { $0.defaultAspectMode = mode.rawValue }
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (3, 6):
            let currentMode = store.storage.preferences().playerClearLogoVisibilityMode
            let sheet = UIAlertController(
                title: "播放页剧名艺术字显示",
                message: "选择全屏播放时透明剧名艺术字 ClearLogo 的显示策略；拉起 HUD 控制栏时艺术字会自动隐藏，避免遮挡操作区",
                preferredStyle: .actionSheet
            )
            anchorActionSheet(sheet, to: tappedCell)
            for mode in PlayerClearLogoVisibilityMode.allCases {
                let label = (mode == currentMode) ? "✓ \(mode.labelZh)" : mode.labelZh
                sheet.addAction(UIAlertAction(title: label, style: .default) { [weak self] _ in
                    MarcoHaptics.selection()
                    self?.updatePlaybackPreference { $0.playerClearLogoVisibilityMode = mode }
                    self?.tableView.reloadRows(at: [indexPath], with: .none)
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (3, 7):
            let currentPos = store.storage.preferences().playerClearLogoPosition
            let sheet = UIAlertController(
                title: "播放页剧名艺术字位置",
                message: "选择全屏播放时透明剧名艺术字停靠角落，位置固定不随 HUD 跳动并自动避让字幕与摄像头挖孔",
                preferredStyle: .actionSheet
            )
            anchorActionSheet(sheet, to: tappedCell)
            for pos in PlayerClearLogoPosition.allCases {
                let label = (pos == currentPos) ? "✓ \(pos.labelZh)" : pos.labelZh
                sheet.addAction(UIAlertAction(title: label, style: .default) { [weak self] _ in
                    MarcoHaptics.selection()
                    self?.updatePlaybackPreference { $0.playerClearLogoPosition = pos }
                    self?.tableView.reloadRows(at: [indexPath], with: .none)
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (3, 8):
            let vc = PlayerClearLogoTuningViewController(store: store) { [weak self] in
                self?.tableView.reloadRows(at: [indexPath], with: .none)
            }
            let nav = UINavigationController(rootViewController: vc)
            nav.modalPresentationStyle = .pageSheet
            if #available(iOS 15.0, *), let sheet = nav.sheetPresentationController {
                sheet.detents = [.medium(), .large()]
                sheet.prefersGrabberVisible = true
            }
            present(nav, animated: true)

        case (3, 9):
            let vc = SubtitleAppearanceSettingsViewController(store: store) { [weak self] in
                self?.tableView.reloadRows(at: [indexPath], with: .none)
            }
            let nav = UINavigationController(rootViewController: vc)
            nav.modalPresentationStyle = .pageSheet
            if #available(iOS 15.0, *), let sheet = nav.sheetPresentationController {
                sheet.detents = [.medium(), .large()]
                sheet.prefersGrabberVisible = true
            }
            present(nav, animated: true)

        case (4, 2):
            let options: [(Int, String)] = [(0, "关闭磁盘预缓"), (256, "256 MB"), (512, "512 MB（推荐）"), (1024, "1024 MB"), (2048, "2048 MB")]
            let sheet = UIAlertController(title: "磁盘流媒体缓存上限", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for (mb, label) in options {
                sheet.addAction(UIAlertAction(title: label, style: .default) { [weak self] _ in
                    self?.updatePlaybackPreference { $0.diskCacheMaxMb = mb }
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        default:
            break
        }
    }
}

/// Req #2: Interactive ClearLogo size slider + manual X/Y offset tuning sheet in Playback Settings.
private final class PlayerClearLogoTuningViewController: UIViewController {
    private let store: AppStateStore
    private let onChanged: () -> Void

    private let previewStageView = UIView()
    private let previewLogoChip = UILabel()
    private let scaleSlider = UISlider()
    private let scaleValueLabel = UILabel()
    private let offsetXSlider = UISlider()
    private let offsetXValueLabel = UILabel()
    private let offsetYSlider = UISlider()
    private let offsetYValueLabel = UILabel()

    init(store: AppStateStore, onChanged: @escaping () -> Void) {
        self.store = store
        self.onChanged = onChanged
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "剧名艺术字大小与位置"
        view.backgroundColor = .systemGroupedBackground

        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title: "恢复默认",
            style: .plain,
            target: self,
            action: #selector(handleReset)
        )
        navigationItem.rightBarButtonItem = UIBarButtonItem(
            title: "完成",
            style: .done,
            target: self,
            action: #selector(handleDone)
        )

        previewStageView.translatesAutoresizingMaskIntoConstraints = false
        previewStageView.backgroundColor = UIColor(red: 0.08, green: 0.10, blue: 0.14, alpha: 1.0)
        previewStageView.layer.cornerRadius = 16
        previewStageView.layer.cornerCurve = .continuous
        previewStageView.layer.borderWidth = 0.8
        previewStageView.layer.borderColor = UIColor.white.withAlphaComponent(0.14).cgColor
        previewStageView.clipsToBounds = true

        previewLogoChip.text = "MARCO MOVIE"
        previewLogoChip.font = UIFont.systemFont(ofSize: 15, weight: .heavy)
        previewLogoChip.textColor = .white
        previewLogoChip.textAlignment = .center
        previewLogoChip.backgroundColor = UIColor.white.withAlphaComponent(0.14)
        previewLogoChip.layer.cornerRadius = 8
        previewLogoChip.clipsToBounds = true
        previewLogoChip.adjustsFontSizeToFitWidth = true
        previewLogoChip.minimumScaleFactor = 0.55
        previewStageView.addSubview(previewLogoChip)

        let scaleRow = makeSliderCard(
            title: "显示大小",
            slider: scaleSlider,
            valueLabel: scaleValueLabel,
            minVal: Float(PlaybackPreferences.playerClearLogoMinScale),
            maxVal: Float(PlaybackPreferences.playerClearLogoMaxScale),
            accessibilityId: "marco.settings.clear_logo.scale_slider",
            action: #selector(handleSliderChanged)
        )
        let offsetXRow = makeSliderCard(
            title: "左右微调 X",
            slider: offsetXSlider,
            valueLabel: offsetXValueLabel,
            minVal: Float(-PlaybackPreferences.playerClearLogoMaxOffsetPt),
            maxVal: Float(PlaybackPreferences.playerClearLogoMaxOffsetPt),
            accessibilityId: "marco.settings.clear_logo.offset_x_slider",
            action: #selector(handleSliderChanged)
        )
        let offsetYRow = makeSliderCard(
            title: "上下微调 Y",
            slider: offsetYSlider,
            valueLabel: offsetYValueLabel,
            minVal: Float(-PlaybackPreferences.playerClearLogoMaxOffsetPt),
            maxVal: Float(PlaybackPreferences.playerClearLogoMaxOffsetPt),
            accessibilityId: "marco.settings.clear_logo.offset_y_slider",
            action: #selector(handleSliderChanged)
        )

        let hintLabel = UILabel()
        hintLabel.text = "艺术字固定停靠在画面安全区内，不会随播放器 HUD 显隐上下跳动。所有调整立即同步至播放器。"
        hintLabel.font = .preferredFont(forTextStyle: .footnote)
        hintLabel.textColor = .secondaryLabel
        hintLabel.numberOfLines = 0

        let stack = UIStackView(arrangedSubviews: [previewStageView, scaleRow, offsetXRow, offsetYRow, hintLabel])
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.spacing = 14
        view.addSubview(stack)

        NSLayoutConstraint.activate([
            previewStageView.heightAnchor.constraint(equalTo: previewStageView.widthAnchor, multiplier: 9.0 / 16.0),
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 16),
            stack.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 18),
            stack.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -18),
        ])

        syncFromPreferences()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        updatePreviewFrame()
    }

    private func makeSliderCard(
        title: String,
        slider: UISlider,
        valueLabel: UILabel,
        minVal: Float,
        maxVal: Float,
        accessibilityId: String,
        action: Selector
    ) -> UIView {
        let card = UIView()
        card.backgroundColor = .secondarySystemGroupedBackground
        card.layer.cornerRadius = 14
        card.layer.cornerCurve = .continuous

        let titleLabel = UILabel()
        titleLabel.text = title
        titleLabel.font = .systemFont(ofSize: 15, weight: .semibold)
        titleLabel.textColor = .label

        valueLabel.font = MarcoTypography.monospacedDigits(size: 13.5, weight: .semibold)
        valueLabel.textColor = .secondaryLabel
        valueLabel.textAlignment = .right

        let topRow = UIStackView(arrangedSubviews: [titleLabel, valueLabel])
        topRow.axis = .horizontal
        topRow.alignment = .center

        slider.minimumValue = minVal
        slider.maximumValue = maxVal
        slider.accessibilityIdentifier = accessibilityId
        slider.addTarget(self, action: action, for: .valueChanged)

        let vStack = UIStackView(arrangedSubviews: [topRow, slider])
        vStack.translatesAutoresizingMaskIntoConstraints = false
        vStack.axis = .vertical
        vStack.spacing = 8
        card.addSubview(vStack)

        NSLayoutConstraint.activate([
            vStack.topAnchor.constraint(equalTo: card.topAnchor, constant: 12),
            vStack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -12),
            vStack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 14),
            vStack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -14),
        ])
        return card
    }

    private func syncFromPreferences() {
        let prefs = store.storage.preferences()
        scaleSlider.value = Float(PlaybackPreferences.clampPlayerClearLogoScale(prefs.playerClearLogoScale))
        offsetXSlider.value = Float(PlaybackPreferences.clampPlayerClearLogoOffset(prefs.playerClearLogoOffsetX))
        offsetYSlider.value = Float(PlaybackPreferences.clampPlayerClearLogoOffset(prefs.playerClearLogoOffsetY))
        updateValueLabels()
        updatePreviewFrame()
    }

    private func updateValueLabels() {
        let pct = Int((Double(scaleSlider.value) * 100.0).rounded())
        let ox = Int(Double(offsetXSlider.value).rounded())
        let oy = Int(Double(offsetYSlider.value).rounded())
        scaleValueLabel.text = "\(pct)%"
        offsetXValueLabel.text = ox > 0 ? "+\(ox) pt" : "\(ox) pt"
        offsetYValueLabel.text = oy > 0 ? "+\(oy) pt" : "\(oy) pt"
    }

    private func updatePreviewFrame() {
        let stageW = Double(previewStageView.bounds.width)
        let stageH = Double(previewStageView.bounds.height)
        guard stageW > 40, stageH > 40 else { return }
        // Compute against a 844x390 reference cinema canvas and scale proportionally into previewStageView
        let refW = 844.0
        let refH = 390.0
        let prefs = store.storage.preferences()
        let refRect = DuoPostureLayoutMath.playerClearLogoOverlayRect(
            position: prefs.playerClearLogoPosition,
            stageRect: DuoLayoutRect(x: 0, y: 0, width: refW, height: refH),
            logoAspectRatio: 2.8,
            isPad: false,
            scale: Double(scaleSlider.value),
            manualOffsetX: Double(offsetXSlider.value),
            manualOffsetY: Double(offsetYSlider.value)
        )
        let sx = stageW / refW
        let sy = stageH / refH
        previewLogoChip.frame = CGRect(
            x: refRect.x * sx,
            y: refRect.y * sy,
            width: max(36.0, refRect.width * sx),
            height: max(14.0, refRect.height * sy)
        )
    }

    @objc private func handleSliderChanged() {
        let nextScale = PlaybackPreferences.clampPlayerClearLogoScale(Double(scaleSlider.value))
        let nextX = PlaybackPreferences.clampPlayerClearLogoOffset(Double(offsetXSlider.value))
        let nextY = PlaybackPreferences.clampPlayerClearLogoOffset(Double(offsetYSlider.value))
        updateValueLabels()
        store.storage.updatePreferences { prefs in
            prefs.playerClearLogoScale = nextScale
            prefs.playerClearLogoOffsetX = nextX
            prefs.playerClearLogoOffsetY = nextY
        }
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        updatePreviewFrame()
        onChanged()
    }

    @objc private func handleReset() {
        MarcoHaptics.selection()
        scaleSlider.value = 1.0
        offsetXSlider.value = 0.0
        offsetYSlider.value = 0.0
        handleSliderChanged()
    }

    @objc private func handleDone() {
        dismiss(animated: true)
    }
}

/// Interactive borderless pure-text subtitle size & vertical position sheet in Playback Settings.
private final class SubtitleAppearanceSettingsViewController: UIViewController {
    private let store: AppStateStore
    private let onChanged: () -> Void

    private let previewStageView = UIView()
    private let previewSubtitleLabel = UILabel()
    private var previewSubtitleBottomConstraint: NSLayoutConstraint?
    private let fontSizeSlider = UISlider()
    private let fontSizeValueLabel = UILabel()
    private let positionSlider = UISlider()
    private let positionValueLabel = UILabel()

    init(store: AppStateStore, onChanged: @escaping () -> Void) {
        self.store = store
        self.onChanged = onChanged
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "字幕大小与位置"
        view.backgroundColor = .systemGroupedBackground

        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title: "恢复默认",
            style: .plain,
            target: self,
            action: #selector(handleReset)
        )
        navigationItem.rightBarButtonItem = UIBarButtonItem(
            title: "完成",
            style: .done,
            target: self,
            action: #selector(handleDone)
        )

        previewStageView.translatesAutoresizingMaskIntoConstraints = false
        previewStageView.backgroundColor = UIColor(red: 0.08, green: 0.10, blue: 0.14, alpha: 1.0)
        previewStageView.layer.cornerRadius = 16
        previewStageView.layer.cornerCurve = .continuous
        previewStageView.layer.borderWidth = 0.8
        previewStageView.layer.borderColor = UIColor.white.withAlphaComponent(0.14).cgColor
        previewStageView.clipsToBounds = true

        previewSubtitleLabel.translatesAutoresizingMaskIntoConstraints = false
        previewSubtitleLabel.backgroundColor = .clear
        previewSubtitleLabel.numberOfLines = 3
        previewSubtitleLabel.textAlignment = .center
        previewSubtitleLabel.accessibilityIdentifier = "marco.settings.subtitle.preview_label"
        previewStageView.addSubview(previewSubtitleLabel)

        let bottomConstraint = previewSubtitleLabel.bottomAnchor.constraint(
            equalTo: previewStageView.bottomAnchor,
            constant: -16
        )
        previewSubtitleBottomConstraint = bottomConstraint
        NSLayoutConstraint.activate([
            previewSubtitleLabel.centerXAnchor.constraint(equalTo: previewStageView.centerXAnchor),
            previewSubtitleLabel.leadingAnchor.constraint(greaterThanOrEqualTo: previewStageView.leadingAnchor, constant: 12),
            previewSubtitleLabel.trailingAnchor.constraint(lessThanOrEqualTo: previewStageView.trailingAnchor, constant: -12),
            bottomConstraint,
        ])

        let sizeRow = makeSliderCard(
            title: "字体大小",
            slider: fontSizeSlider,
            valueLabel: fontSizeValueLabel,
            minVal: Float(PlaybackPreferences.subtitleMinFontSize),
            maxVal: Float(PlaybackPreferences.subtitleMaxFontSize),
            accessibilityId: "marco.settings.subtitle.font_size_slider",
            action: #selector(handleSliderChanged)
        )
        let positionRow = makeSliderCard(
            title: "垂直位置",
            slider: positionSlider,
            valueLabel: positionValueLabel,
            minVal: Float(PlaybackPreferences.subtitleMinBottomOffsetPt),
            maxVal: Float(PlaybackPreferences.subtitleMaxBottomOffsetPt),
            accessibilityId: "marco.settings.subtitle.position_slider",
            action: #selector(handleSliderChanged)
        )

        let hintLabel = UILabel()
        hintLabel.text = "字幕采用纯文字黑边投影渲染，不显示背景框；字体大小与垂直位置调整实时同步至播放器，也可在播放页「字幕/弹幕」菜单内随时微调。"
        hintLabel.font = .preferredFont(forTextStyle: .footnote)
        hintLabel.textColor = .secondaryLabel
        hintLabel.numberOfLines = 0

        let stack = UIStackView(arrangedSubviews: [previewStageView, sizeRow, positionRow, hintLabel])
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.spacing = 14
        view.addSubview(stack)

        NSLayoutConstraint.activate([
            previewStageView.heightAnchor.constraint(equalTo: previewStageView.widthAnchor, multiplier: 9.0 / 16.0),
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 16),
            stack.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 18),
            stack.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -18),
        ])

        syncFromPreferences()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        updatePreviewAppearance()
    }

    private func makeSliderCard(
        title: String,
        slider: UISlider,
        valueLabel: UILabel,
        minVal: Float,
        maxVal: Float,
        accessibilityId: String,
        action: Selector
    ) -> UIView {
        let card = UIView()
        card.backgroundColor = .secondarySystemGroupedBackground
        card.layer.cornerRadius = 14
        card.layer.cornerCurve = .continuous

        let titleLabel = UILabel()
        titleLabel.text = title
        titleLabel.font = .systemFont(ofSize: 15, weight: .semibold)
        titleLabel.textColor = .label

        valueLabel.font = MarcoTypography.monospacedDigits(size: 13.5, weight: .semibold)
        valueLabel.textColor = .secondaryLabel
        valueLabel.textAlignment = .right

        let topRow = UIStackView(arrangedSubviews: [titleLabel, valueLabel])
        topRow.axis = .horizontal
        topRow.alignment = .center

        slider.minimumValue = minVal
        slider.maximumValue = maxVal
        slider.accessibilityIdentifier = accessibilityId
        slider.addTarget(self, action: action, for: .valueChanged)

        let vStack = UIStackView(arrangedSubviews: [topRow, slider])
        vStack.translatesAutoresizingMaskIntoConstraints = false
        vStack.axis = .vertical
        vStack.spacing = 8
        card.addSubview(vStack)

        NSLayoutConstraint.activate([
            vStack.topAnchor.constraint(equalTo: card.topAnchor, constant: 12),
            vStack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -12),
            vStack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 14),
            vStack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -14),
        ])
        return card
    }

    private func syncFromPreferences() {
        let prefs = store.storage.preferences()
        fontSizeSlider.value = Float(PlaybackPreferences.clampSubtitleFontSize(prefs.subtitleFontSize))
        positionSlider.value = Float(PlaybackPreferences.clampSubtitleBottomOffset(prefs.subtitleBottomOffsetPt))
        updateValueLabels()
        updatePreviewAppearance()
    }

    private func updateValueLabels() {
        let sizePt = Int(Double(fontSizeSlider.value).rounded())
        let offsetY = Int(Double(positionSlider.value).rounded())
        fontSizeValueLabel.text = "\(sizePt) pt"
        if offsetY == 0 {
            positionValueLabel.text = "默认位置"
        } else if offsetY > 0 {
            positionValueLabel.text = "上移 +\(offsetY) pt"
        } else {
            positionValueLabel.text = "下移 \(offsetY) pt"
        }
    }

    private func updatePreviewAppearance() {
        let stageH = max(120.0, Double(previewStageView.bounds.height))
        let scale = min(1.0, max(0.50, stageH / 360.0))
        let rawFontPt = PlaybackPreferences.clampSubtitleFontSize(Double(fontSizeSlider.value))
        let previewFontPt = max(10.0, rawFontPt * scale)
        let offsetY = PlaybackPreferences.clampSubtitleBottomOffset(Double(positionSlider.value))

        let shadow = NSShadow()
        shadow.shadowColor = UIColor.black.withAlphaComponent(0.90)
        shadow.shadowBlurRadius = 3.5
        shadow.shadowOffset = CGSize(width: 0, height: 1.5)

        let paragraph = NSMutableParagraphStyle()
        paragraph.alignment = .center
        paragraph.lineSpacing = max(2.0, CGFloat(previewFontPt) * 0.14)

        let attributes: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: CGFloat(previewFontPt), weight: .semibold),
            .foregroundColor: UIColor.white,
            .strokeColor: UIColor.black.withAlphaComponent(0.92),
            .strokeWidth: -3.2,
            .shadow: shadow,
            .paragraphStyle: paragraph,
        ]
        previewSubtitleLabel.attributedText = NSAttributedString(
            string: "纯净无框字幕预览\nPure Text Borderless Subtitle",
            attributes: attributes
        )

        let baseBottom = 18.0 * scale
        let rawBottom = baseBottom + offsetY * scale
        let clampedBottom = min(max(rawBottom, 4.0), max(24.0, stageH - 46.0))
        previewSubtitleBottomConstraint?.constant = -CGFloat(clampedBottom)
    }

    @objc private func handleSliderChanged() {
        let nextSize = PlaybackPreferences.clampSubtitleFontSize(Double(fontSizeSlider.value).rounded())
        let nextOffset = PlaybackPreferences.clampSubtitleBottomOffset(Double(positionSlider.value).rounded())
        updateValueLabels()
        store.storage.updatePreferences { prefs in
            prefs.subtitleFontSize = nextSize
            prefs.subtitleBottomOffsetPt = nextOffset
        }
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        updatePreviewAppearance()
        onChanged()
    }

    @objc private func handleReset() {
        MarcoHaptics.selection()
        fontSizeSlider.value = Float(PlaybackPreferences.subtitleDefaultFontSize)
        positionSlider.value = 0.0
        handleSliderChanged()
    }

    @objc private func handleDone() {
        dismiss(animated: true)
    }
}

// MARK: - 5. 弹幕设置（三轨道 + 速度字号透明度 + 独立屏蔽词管理器 + 弹弹服务器）

private final class DanmuBlockRulesViewController: MarcoBaseSettingsTableController {
    private var rules: [String] = []

    init(store: AppStateStore) {
        super.init(pageTitle: "弹幕屏蔽词管理", store: store)
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        navigationItem.rightBarButtonItem = UIBarButtonItem(
            image: MarcoSymbols.image("plus", pointSize: 16, weight: .semibold),
            style: .plain,
            target: self,
            action: #selector(addRuleTapped)
        )
        reloadRules()
    }

    private func reloadRules() {
        rules = store.storage.danmuSettings().blockRules
        tableView.reloadData()
    }

    private func saveRules() {
        var next = store.storage.danmuSettings()
        next.blockRules = rules
        store.storage.saveDanmuSettings(next)
        tableView.reloadData()
    }

    @objc private func addRuleTapped() {
        let alert = UIAlertController(
            title: "添加屏蔽规则",
            message: "支持纯关键词（如：剧透）或 /正则/ 表达式（如：/广告\\d+/）。",
            preferredStyle: .alert
        )
        alert.addTextField { $0.placeholder = "关键词或 /正则/" }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "添加", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let rule = (alert?.textFields?.first?.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !rule.isEmpty, !self.rules.contains(rule) else { return }
            self.rules.append(rule)
            self.saveRules()
        })
        present(alert, animated: true)
    }

    override func numberOfSections(in tableView: UITableView) -> Int { rules.isEmpty ? 1 : 2 }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        section == 0 ? "已生效规则（\(rules.count) 条）" : nil
    }

    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        section == 0 ? "左滑任意规则可删除，支持关键词或 /正则/ 表达式。" : nil
    }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        if section == 0 { return max(rules.count, 1) }
        return 1
    }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0 {
            if rules.isEmpty {
                let c = makeValueCell(title: "暂无屏蔽规则，轻点右上角「+」添加")
                c.selectionStyle = .none
                c.textLabel?.textColor = MarcoColors.secondaryText
                return c
            }
            let rule = rules[indexPath.row]
            let isRegex = rule.hasPrefix("/") && rule.hasSuffix("/") && rule.count > 2
            let c = makeValueCell(title: rule, detail: isRegex ? "正则" : "关键词")
            c.selectionStyle = .none
            return c
        }
        let clearCell = UITableViewCell(style: .default, reuseIdentifier: nil)
        clearCell.backgroundColor = MarcoColors.cardSurface
        clearCell.textLabel?.text = "清空全部屏蔽规则"
        clearCell.textLabel?.font = MarcoTypography.bodySemibold
        clearCell.textLabel?.textColor = MarcoColors.destructive
        clearCell.textLabel?.textAlignment = .center
        return clearCell
    }

    override func tableView(_ tableView: UITableView, canEditRowAt indexPath: IndexPath) -> Bool {
        indexPath.section == 0 && !rules.isEmpty
    }

    override func tableView(_ tableView: UITableView, commit editingStyle: UITableViewCell.EditingStyle, forRowAt indexPath: IndexPath) {
        guard editingStyle == .delete, indexPath.section == 0, indexPath.row < rules.count else { return }
        rules.remove(at: indexPath.row)
        saveRules()
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        if indexPath.section == 1 {
            rules.removeAll()
            saveRules()
        }
    }
}

public final class DanmuSettingsViewController: MarcoBaseSettingsTableController {
    private let visualDashboard = DanmuVisualDashboardView()

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "弹幕与字幕", store: store)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onToggleTrackCard = { [weak self] idx in
            guard let self = self else { return }
            switch idx {
            case 0:
                self.updateDanmuSettings { $0.enabled.toggle() }
            case 1:
                self.updateDanmuSettings { $0.showScroll.toggle() }
            case 2:
                self.updateDanmuSettings { ds in
                    let next = !(ds.showTop && ds.showBottom)
                    ds.showTop = next
                    ds.showBottom = next
                }
            default:
                self.updateAiSubtitleConfig { $0.subtitleTranslateEnabled.toggle() }
            }
            self.refreshDanmuDashboardAndTable()
        }
        visualDashboard.onTapDanmuApiGateway = { [weak self] in
            self?.openDanmuApiGatewayConfig()
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.danmu.visual_dashboard")
        refreshDanmuDashboard()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshDanmuDashboardAndTable()
    }

    private func openDanmuApiGatewayConfig() {
        let gatewayVC = DanmuApiGatewayConfigViewController(store: store)
        gatewayVC.onConfigurationSaved = { [weak self] in
            self?.refreshDanmuDashboardAndTable()
        }
        if let nav = navigationController {
            nav.pushViewController(gatewayVC, animated: true)
        } else {
            let nav = UINavigationController(rootViewController: gatewayVC)
            present(nav, animated: true)
        }
    }

    private func refreshDanmuDashboard() {
        guard isViewLoaded else { return }
        visualDashboard.update(danmu: store.storage.danmuSettings(), aiCfg: store.storage.aiConfig())
        resizeVisualDashboardHeaderIfNeeded(force: true)
    }

    private func refreshDanmuDashboardAndTable() {
        refreshDanmuDashboard()
        tableView.reloadData()
    }

    private func updateDanmuSettings(_ mutation: (inout DanmuSettings) -> Void) {
        var next = store.storage.danmuSettings()
        mutation(&next)
        store.storage.saveDanmuSettings(next)
        refreshDanmuDashboard()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: nil)
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 6 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "聚合弹幕网关与弹弹服务器"
        case 1: return "三轨道过滤开关"
        case 2: return "屏蔽词与正则规则（\(store.storage.danmuSettings().blockRules.count) 条）"
        case 3: return "弹幕显示与排版参数"
        case 4: return "在线字幕搜索与 API 配置"
        case 5: return "AI 字幕精译与残缺覆盖"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 {
            return "不内置任何默认地址，支持接入自建 huangxd-/danmu_api 聚合网关（覆盖腾讯/爱奇艺/优酷/芒果/B站/弹弹等 20+ 平台）或兼容 DandanPlay v2 的自有服务器。"
        }
        if section == 4 {
            return "配置射手网 (ASSRT) Token、OpenSubtitles API Key 或自定义字幕搜索接口后，可在播放器「字幕/弹幕 → 在线搜索字幕…」中直接检索并挂载外挂字幕。"
        }
        if section == 5 {
            return "播放已有匹配字幕时可一键替换为 AI 精译版本；检测到未译、乱码或截断类残缺字幕时支持直接覆盖修正。"
        }
        return nil
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 4
        case 1: return 3
        case 2: return 1
        case 3: return 6
        case 4: return 1
        case 5: return 4
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let ds = store.storage.danmuSettings()
        switch indexPath.section {
        case 0:
            if indexPath.row == 0 {
                return makeIconToggleCell(
                    title: "启用弹幕渲染",
                    symbol: "text.bubble.fill",
                    tint: UIColor(red: 0.90, green: 0.52, blue: 0.14, alpha: 1.0),
                    isOn: ds.enabled
                ) { [weak self] on in
                    self?.updateDanmuSettings { $0.enabled = on }
                }
            }
            if indexPath.row == 1 {
                let rawBase = ds.danmuApiBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
                let summary: String
                if let resolved = DanmuService.resolvedDanmuApiOrigin(from: ds) {
                    summary = "已启用 · \(resolved)"
                } else if !rawBase.isEmpty {
                    summary = "已暂停 · \(rawBase)"
                } else {
                    summary = "未配置 · 接入自建 Docker / Workers / Vercel 多平台聚合弹幕"
                }
                let cell = makeIconSubtitleCell(
                    title: "danmu_api 多平台聚合弹幕网关",
                    subtitle: summary,
                    symbol: "network",
                    tint: UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.danmu.danmu_api_row"
                return cell
            }
            if indexPath.row == 2 {
                let count = DanmuService.parseConfiguredOrigins(ds.serverUrls).count
                return makeIconValueCell(
                    title: "自定义弹弹服务器",
                    detail: count == 0 ? "未配置" : "\(count) 个来源",
                    symbol: "server.rack",
                    tint: UIColor(red: 0.14, green: 0.54, blue: 0.92, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }
            return makeIconValueCell(
                title: "AppId / AppSecret（选填）",
                detail: ds.appId.isEmpty ? "未填写" : ds.appId,
                symbol: "key.fill",
                tint: UIColor(red: 0.34, green: 0.42, blue: 0.88, alpha: 1.0),
                accessory: .disclosureIndicator
            )

        case 1:
            switch indexPath.row {
            case 0:
                return makeIconToggleCell(
                    title: "滚动弹幕轨道",
                    symbol: "arrow.left.arrow.right",
                    tint: UIColor(red: 0.16, green: 0.64, blue: 0.48, alpha: 1.0),
                    isOn: ds.showScroll
                ) { [weak self] on in
                    self?.updateDanmuSettings { $0.showScroll = on }
                }
            case 1:
                return makeIconToggleCell(
                    title: "顶部固定弹幕轨道",
                    symbol: "arrow.up.to.line",
                    tint: UIColor(red: 0.22, green: 0.52, blue: 0.90, alpha: 1.0),
                    isOn: ds.showTop
                ) { [weak self] on in
                    self?.updateDanmuSettings { $0.showTop = on }
                }
            default:
                return makeIconToggleCell(
                    title: "底部固定弹幕轨道",
                    symbol: "arrow.down.to.line",
                    tint: UIColor(red: 0.56, green: 0.36, blue: 0.88, alpha: 1.0),
                    isOn: ds.showBottom
                ) { [weak self] on in
                    self?.updateDanmuSettings { $0.showBottom = on }
                }
            }

        case 2:
            let preview = ds.blockRules.isEmpty ? "暂无屏蔽规则 · 轻点添加关键词或 /正则/" : ds.blockRules.prefix(4).joined(separator: "、")
            return makeIconSubtitleCell(
                title: "管理屏蔽关键词与正则（\(ds.blockRules.count) 条）",
                subtitle: preview,
                symbol: "nosign",
                tint: UIColor(red: 0.86, green: 0.30, blue: 0.32, alpha: 1.0),
                accessory: .disclosureIndicator
            )

        case 3:
            switch indexPath.row {
            case 0:
                return makeSliderCell(title: "不透明度", value: Float(ds.opacity), min: 0.2, max: 1.0, format: { "\(Int($0 * 100))%" }) { [weak self] v in
                    self?.updateDanmuSettings { $0.opacity = Double(v) }
                }
            case 1:
                return makeSliderCell(title: "字体大小", value: Float(ds.fontSize), min: 14, max: 32, format: { "\(Int($0)) pt" }) { [weak self] v in
                    self?.updateDanmuSettings { $0.fontSize = Double(Int(v)) }
                }
            case 2:
                return makeSliderCell(title: "滚动速度", value: Float(ds.speedMultiplier), min: 0.75, max: 1.5, format: { String(format: "%.2fx", $0) }) { [weak self] v in
                    self?.updateDanmuSettings { $0.speedMultiplier = Double(v) }
                }
            case 3:
                return makeSliderCell(title: "显示区域", value: Float(ds.displayArea), min: 0.25, max: 1.0, format: { "\(Int($0 * 100))%" }) { [weak self] v in
                    self?.updateDanmuSettings { $0.displayArea = Double(v) }
                }
            case 4:
                return makeSliderCell(title: "最大同屏行数", value: Float(ds.maxRows), min: 2, max: 14, format: { "\(Int($0)) 行" }) { [weak self] v in
                    self?.updateDanmuSettings { $0.maxRows = Int(v) }
                }
            default:
                let secOffset = Double(ds.timeOffsetMs) / 1000.0
                let cell = makeIconValueCell(
                    title: "默认弹幕时间轴偏移",
                    detail: String(format: "%+.1f 秒", secOffset),
                    symbol: "clock.arrow.2.circlepath",
                    tint: UIColor(red: 0.44, green: 0.48, blue: 0.56, alpha: 1.0)
                )
                cell.selectionStyle = .none
                let stepper = UIStepper()
                stepper.minimumValue = -30.0
                stepper.maximumValue = 30.0
                stepper.stepValue = 0.5
                stepper.value = secOffset
                stepper.addAction(UIAction { [weak self, weak stepper, weak cell] _ in
                    guard let self = self, let stepper = stepper else { return }
                    MarcoHaptics.light()
                    let val = stepper.value
                    cell?.detailTextLabel?.text = String(format: "%+.1f 秒", val)
                    self.updateDanmuSettings { $0.timeOffsetMs = Int((val * 1000).rounded()) }
                }, for: .valueChanged)
                cell.accessoryView = stepper
                return cell
            }

        case 4:
            let creds = OnlineSubtitleCredentials.load(
                from: store.storage,
                isPrivateSpace: store.isPrivacySpaceUnlocked
            )
            let summary: String = {
                if creds.configuredProviders.isEmpty {
                    return "未配置 · 点击配置射手网 / OpenSubtitles / 自定义 API"
                }
                let names = creds.configuredProviders.map(\.shortLabel).joined(separator: " · ")
                return "已配置：\(names)"
            }()
            let cell = makeIconSubtitleCell(
                title: "在线字幕站 API 配置",
                subtitle: summary,
                symbol: "captions.bubble.fill",
                tint: UIColor(red: 0.10, green: 0.58, blue: 0.86, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.accessibilityIdentifier = "marco.settings.danmu.online_subtitle_api"
            return cell

        default:
            let aiCfg = store.storage.aiConfig()
            switch indexPath.row {
            case 0:
                return makeIconToggleCell(
                    title: "启用 AI 字幕精译",
                    subtitle: "将原匹配字幕润色精译为地道中文字幕",
                    symbol: "sparkles",
                    tint: UIColor(red: 0.54, green: 0.34, blue: 0.86, alpha: 1.0),
                    isOn: aiCfg.subtitleTranslateEnabled
                ) { [weak self] on in
                    self?.updateAiSubtitleConfig { $0.subtitleTranslateEnabled = on }
                }
            case 1:
                return makeIconValueCell(
                    title: "精译替换策略",
                    detail: aiCfg.subtitleRefinementMode.title,
                    symbol: "arrow.triangle.swap",
                    tint: UIColor(red: 0.22, green: 0.54, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 2:
                return makeIconToggleCell(
                    title: "残缺字幕自动直接覆盖",
                    subtitle: "检测到未译/乱码/中途截断字幕时直接覆盖修正",
                    symbol: "wand.and.rays",
                    tint: UIColor(red: 0.16, green: 0.64, blue: 0.46, alpha: 1.0),
                    isOn: aiCfg.autoOverwriteIncompleteSubtitles
                ) { [weak self] on in
                    self?.updateAiSubtitleConfig { $0.autoOverwriteIncompleteSubtitles = on }
                }
            default:
                return makeIconValueCell(
                    title: "精译字幕显示样式",
                    detail: aiCfg.subtitleDisplayStyle.title,
                    symbol: "textformat.size",
                    tint: UIColor(red: 0.90, green: 0.54, blue: 0.14, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }
        }
    }

    private func updateAiSubtitleConfig(_ mutation: (inout AiConfig) -> Void) {
        var next = store.storage.aiConfig()
        mutation(&next)
        store.storage.saveAiConfig(next)
        refreshDanmuDashboard()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        if indexPath.section == 0 && indexPath.row == 1 {
            openDanmuApiGatewayConfig()
        } else if indexPath.section == 0 && indexPath.row == 2 {
            let current = store.storage.danmuSettings().serverUrls
            let alert = UIAlertController(title: "配置自定义弹弹服务器", message: "输入兼容 DandanPlay 协议的自有服务器地址（多个可用逗号或换行分隔）。", preferredStyle: .alert)
            alert.addTextField {
                $0.placeholder = "https://danmu.example"
                $0.text = current
                $0.keyboardType = .URL
                $0.autocapitalizationType = .none
            }
            alert.addAction(UIAlertAction(title: "取消", style: .cancel))
            alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
                guard let self = self else { return }
                let raw = (alert?.textFields?.first?.text ?? "").replacingOccurrences(of: ",", with: "\n")
                var next = self.store.storage.danmuSettings()
                next.serverUrls = raw
                self.store.storage.saveDanmuSettings(next)
                if !self.store.isPrivacySpaceUnlocked {
                    let origins = DanmuService.parseConfiguredOrigins(raw).map { DanmuSourceEntry(url: $0) }
                    let doc = DanmuSourceSyncDocument(
                        updatedAt: Int64(Date().timeIntervalSince1970 * 1000),
                        revision: self.store.storage.danmuSyncDocument().revision + 1,
                        initialized: true,
                        sources: origins
                    )
                    self.store.storage.saveDanmuSyncDocuments(current: doc)
                }
                self.tableView.reloadData()
            })
            present(alert, animated: true)
        } else if indexPath.section == 0 && indexPath.row == 3 {
            let ds = store.storage.danmuSettings()
            let alert = UIAlertController(title: "弹幕鉴权信息（选填）", message: "仅当您的私有弹幕服务器需要签名鉴权时填写。", preferredStyle: .alert)
            alert.addTextField { $0.placeholder = "AppId"; $0.text = ds.appId }
            alert.addTextField { $0.placeholder = "AppSecret（存入钥匙串）"; $0.text = ds.appSecret; $0.isSecureTextEntry = true }
            alert.addAction(UIAlertAction(title: "取消", style: .cancel))
            alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
                guard let self = self else { return }
                var next = self.store.storage.danmuSettings()
                next.appId = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                next.appSecret = alert?.textFields?.last?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                self.store.storage.saveDanmuSettings(next)
                self.tableView.reloadData()
            })
            present(alert, animated: true)
        } else if indexPath.section == 2 {
            let rulesVC = DanmuBlockRulesViewController(store: store)
            navigationController?.pushViewController(rulesVC, animated: true)
        } else if indexPath.section == 4 {
            let apiConfigVC = OnlineSubtitleApiConfigViewController(
                store: store,
                isPrivateSpace: store.isPrivacySpaceUnlocked
            )
            apiConfigVC.onCredentialsChanged = { [weak self] in
                self?.tableView.reloadSections(IndexSet(integer: 4), with: .none)
            }
            navigationController?.pushViewController(apiConfigVC, animated: true)
        } else if indexPath.section == 5 && indexPath.row == 1 {
            let current = store.storage.aiConfig().subtitleRefinementMode
            let sheet = UIAlertController(title: "AI 字幕精译策略", message: "选择匹配字幕与残缺字幕的精译覆盖方式", preferredStyle: .actionSheet)
            for mode in AiSubtitleRefinementMode.allCases {
                let mark = mode == current ? " ✓" : ""
                sheet.addAction(UIAlertAction(title: "\(mode.title)\(mark)", style: .default) { [weak self] _ in
                    self?.updateAiSubtitleConfig { $0.subtitleRefinementMode = mode }
                    self?.tableView.reloadSections(IndexSet(integer: 5), with: .none)
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            anchorActionSheet(sheet, to: tableView.cellForRow(at: indexPath))
            present(sheet, animated: true)
        } else if indexPath.section == 5 && indexPath.row == 3 {
            let current = store.storage.aiConfig().subtitleDisplayStyle
            let sheet = UIAlertController(title: "精译字幕显示样式", message: nil, preferredStyle: .actionSheet)
            for style in AiSubtitleDisplayStyle.allCases {
                let mark = style == current ? " ✓" : ""
                sheet.addAction(UIAlertAction(title: "\(style.title)\(mark)", style: .default) { [weak self] _ in
                    self?.updateAiSubtitleConfig { $0.subtitleDisplayStyle = style }
                    self?.tableView.reloadSections(IndexSet(integer: 5), with: .none)
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            anchorActionSheet(sheet, to: tableView.cellForRow(at: indexPath))
            present(sheet, animated: true)
        }
    }
}

// MARK: - 5B. `huangxd-/danmu_api` 多平台聚合弹幕网关专属配置页

public final class DanmuApiGatewayConfigViewController: MarcoBaseSettingsTableController, UITextFieldDelegate {
    public var onConfigurationSaved: (() -> Void)?

    private var draftEnabled: Bool = true
    private var draftBaseUrl: String = ""
    private var draftToken: String = ""
    private var isProbing: Bool = false
    private var lastProbeReport: DanmuApiConnectivityReport?
    private var probeTask: Task<Void, Never>?

    private let urlTextField = UITextField()
    private let tokenTextField = UITextField()

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "danmu_api 聚合网关", store: store)
    }

    deinit {
        probeTask?.cancel()
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        let ds = store.storage.danmuSettings()
        draftEnabled = ds.danmuApiEnabled
        draftBaseUrl = ds.danmuApiBaseUrl
        draftToken = ds.danmuApiToken

        configureInputs()
        navigationItem.rightBarButtonItem = UIBarButtonItem(
            title: "保存",
            style: .done,
            target: self,
            action: #selector(saveTapped)
        )
        if navigationController?.viewControllers.first === self {
            navigationItem.leftBarButtonItem = UIBarButtonItem(
                barButtonSystemItem: .close,
                target: self,
                action: #selector(closeTapped)
            )
        }
        installVisualDashboard(buildVisualOverviewCard(), accessibilityIdentifier: "marco.settings.danmu_api.header_card")
    }

    private func configureInputs() {
        urlTextField.placeholder = "https://danmu.example 或 http://127.0.0.1:9321"
        urlTextField.text = draftBaseUrl
        urlTextField.font = UIFont.monospacedSystemFont(ofSize: 13.5, weight: .regular)
        urlTextField.textColor = MarcoColors.primaryText
        urlTextField.keyboardType = .URL
        urlTextField.autocapitalizationType = .none
        urlTextField.autocorrectionType = .no
        urlTextField.clearButtonMode = .whileEditing
        urlTextField.returnKeyType = .done
        urlTextField.delegate = self
        urlTextField.accessibilityIdentifier = "marco.settings.danmu_api.url_field"
        urlTextField.addAction(UIAction { [weak self] _ in
            guard let self = self else { return }
            self.draftBaseUrl = self.urlTextField.text ?? ""
            self.updateResolvedEndpointPreviewRow()
        }, for: .editingChanged)

        tokenTextField.placeholder = "默认 87654321 可留空；自设 TOKEN 存入钥匙串"
        tokenTextField.text = draftToken
        tokenTextField.font = UIFont.monospacedSystemFont(ofSize: 13.5, weight: .regular)
        tokenTextField.textColor = MarcoColors.primaryText
        tokenTextField.autocapitalizationType = .none
        tokenTextField.autocorrectionType = .no
        tokenTextField.isSecureTextEntry = true
        tokenTextField.clearButtonMode = .whileEditing
        tokenTextField.returnKeyType = .done
        tokenTextField.delegate = self
        tokenTextField.accessibilityIdentifier = "marco.settings.danmu_api.token_field"
        tokenTextField.addAction(UIAction { [weak self] _ in
            guard let self = self else { return }
            self.draftToken = self.tokenTextField.text ?? ""
            self.updateResolvedEndpointPreviewRow()
        }, for: .editingChanged)

        let eyeButton = UIButton(type: .system)
        eyeButton.frame = CGRect(x: 0, y: 0, width: 32, height: 28)
        eyeButton.tintColor = MarcoColors.secondaryText
        eyeButton.setImage(MarcoSymbols.image("eye.slash.fill", pointSize: 13, weight: .medium), for: .normal)
        eyeButton.addAction(UIAction { [weak self, weak eyeButton] _ in
            guard let self = self else { return }
            self.tokenTextField.isSecureTextEntry.toggle()
            let symbol = self.tokenTextField.isSecureTextEntry ? "eye.slash.fill" : "eye.fill"
            eyeButton?.setImage(MarcoSymbols.image(symbol, pointSize: 13, weight: .medium), for: .normal)
        }, for: .touchUpInside)
        tokenTextField.rightView = eyeButton
        tokenTextField.rightViewMode = .always
    }

    private func buildVisualOverviewCard() -> UIView {
        let card = UIView()
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(18)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder)

        let iconBox = UIView()
        iconBox.translatesAutoresizingMaskIntoConstraints = false
        iconBox.backgroundColor = UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 0.15)
        iconBox.applyContinuousCorners(12)

        let iconImg = UIImageView(
            image: MarcoSymbols.image(
                "network",
                pointSize: 20,
                weight: .bold,
                hierarchicalColor: UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 1.0)
            )
        )
        iconImg.translatesAutoresizingMaskIntoConstraints = false
        iconImg.contentMode = .scaleAspectFit
        iconBox.addSubview(iconImg)

        let titleLbl = UILabel()
        titleLbl.translatesAutoresizingMaskIntoConstraints = false
        titleLbl.text = "danmu_api 多平台聚合弹幕引擎"
        titleLbl.font = UIFont.systemFont(ofSize: 15.5, weight: .bold)
        titleLbl.textColor = MarcoColors.primaryText

        let subtitleLbl = UILabel()
        subtitleLbl.translatesAutoresizingMaskIntoConstraints = false
        subtitleLbl.text = "兼容 huangxd-/danmu_api 开源部署协议，支持 DandanPlay v2、官方视频链接直解、分段弹幕与 FongMi 聚合选源（不内置任何第三方服务地址）。"
        subtitleLbl.font = UIFont.systemFont(ofSize: 12, weight: .regular)
        subtitleLbl.textColor = MarcoColors.secondaryText
        subtitleLbl.numberOfLines = 0

        let platformTags = Self.makeBadgeRow(
            labels: ["腾讯", "爱奇艺", "优酷", "芒果", "B站", "弹弹", "人人", "韩剧TV", "巴哈"],
            tint: UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 1.0)
        )
        let deployTags = Self.makeBadgeRow(
            labels: ["Docker :9321", "Workers", "Vercel", "Netlify", "EdgeOne", "HF"],
            tint: UIColor(red: 0.16, green: 0.64, blue: 0.48, alpha: 1.0)
        )

        card.addSubview(iconBox)
        card.addSubview(titleLbl)
        card.addSubview(subtitleLbl)
        card.addSubview(platformTags)
        card.addSubview(deployTags)

        NSLayoutConstraint.activate([
            iconBox.topAnchor.constraint(equalTo: card.topAnchor, constant: 14),
            iconBox.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 14),
            iconBox.widthAnchor.constraint(equalToConstant: 40),
            iconBox.heightAnchor.constraint(equalToConstant: 40),

            iconImg.centerXAnchor.constraint(equalTo: iconBox.centerXAnchor),
            iconImg.centerYAnchor.constraint(equalTo: iconBox.centerYAnchor),

            titleLbl.topAnchor.constraint(equalTo: card.topAnchor, constant: 14),
            titleLbl.leadingAnchor.constraint(equalTo: iconBox.trailingAnchor, constant: 12),
            titleLbl.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -14),

            subtitleLbl.topAnchor.constraint(equalTo: titleLbl.bottomAnchor, constant: 4),
            subtitleLbl.leadingAnchor.constraint(equalTo: titleLbl.leadingAnchor),
            subtitleLbl.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -14),

            platformTags.topAnchor.constraint(equalTo: subtitleLbl.bottomAnchor, constant: 10),
            platformTags.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 14),
            platformTags.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -14),
            platformTags.heightAnchor.constraint(equalToConstant: 22),

            deployTags.topAnchor.constraint(equalTo: platformTags.bottomAnchor, constant: 6),
            deployTags.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 14),
            deployTags.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -14),
            deployTags.heightAnchor.constraint(equalToConstant: 22),
            deployTags.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -14),
        ])
        return card
    }

    private static func makeBadgeRow(labels: [String], tint: UIColor) -> UIScrollView {
        let scroll = UIScrollView()
        scroll.translatesAutoresizingMaskIntoConstraints = false
        scroll.showsHorizontalScrollIndicator = false
        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .horizontal
        stack.spacing = 6
        scroll.addSubview(stack)
        for text in labels {
            let pill = UILabel()
            pill.text = "  \(text)  "
            pill.font = UIFont.systemFont(ofSize: 10.5, weight: .semibold)
            pill.textColor = tint
            pill.backgroundColor = tint.withAlphaComponent(0.12)
            pill.applyContinuousCorners(6)
            pill.clipsToBounds = true
            stack.addArrangedSubview(pill)
        }
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
            stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
            stack.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor),
            stack.heightAnchor.constraint(equalTo: scroll.frameLayoutGuide.heightAnchor),
        ])
        return scroll
    }

    private func currentDraftSettings() -> DanmuSettings {
        var ds = store.storage.danmuSettings()
        ds.danmuApiEnabled = draftEnabled
        ds.danmuApiBaseUrl = (urlTextField.text ?? draftBaseUrl).trimmingCharacters(in: .whitespacesAndNewlines)
        ds.danmuApiToken = (tokenTextField.text ?? draftToken).trimmingCharacters(in: .whitespacesAndNewlines)
        return ds
    }

    private func resolvedPreviewSummary() -> String {
        var previewDs = currentDraftSettings()
        previewDs.danmuApiEnabled = true
        guard let origin = DanmuService.resolvedDanmuApiOrigin(from: previewDs) else {
            return "待填写有效的 HTTP / HTTPS 服务地址"
        }
        let statePrefix = draftEnabled ? "已启用" : "已暂停"
        return "\(statePrefix) · \(origin)/api/v2/* 与 /danmaku"
    }

    private func updateResolvedEndpointPreviewRow() {
        let idx = IndexPath(row: 3, section: 0)
        if let cell = tableView.cellForRow(at: idx) {
            cell.detailTextLabel?.text = resolvedPreviewSummary()
        }
    }

    public func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        textField.resignFirstResponder()
        return true
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 2 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        section == 0 ? "网关地址与路径令牌" : "连通性诊断与操作"
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 {
            return "提示：若服务端保持默认 TOKEN=87654321，令牌栏留空即可；若修改过环境变量 TOKEN，既可单独填入令牌栏（加密存入系统钥匙串），也可直接填在地址末尾。"
        }
        return nil
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        if section == 0 { return 4 }
        let hasSaved = !store.storage.danmuSettings().danmuApiBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            || !draftBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return hasSaved ? 3 : 2
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0 {
            switch indexPath.row {
            case 0:
                return makeIconToggleCell(
                    title: "启用 danmu_api 聚合网关",
                    symbol: "bolt.horizontal.circle.fill",
                    tint: UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 1.0),
                    isOn: draftEnabled
                ) { [weak self] on in
                    self?.draftEnabled = on
                    self?.updateResolvedEndpointPreviewRow()
                }
            case 1:
                return makeInlineInputCell(
                    label: "服务地址",
                    symbol: "server.rack",
                    tint: UIColor(red: 0.14, green: 0.54, blue: 0.92, alpha: 1.0),
                    textField: urlTextField
                )
            case 2:
                return makeInlineInputCell(
                    label: "访问 TOKEN",
                    symbol: "key.fill",
                    tint: UIColor(red: 0.34, green: 0.42, blue: 0.88, alpha: 1.0),
                    textField: tokenTextField
                )
            default:
                let cell = makeIconSubtitleCell(
                    title: "实际请求端点预览",
                    subtitle: resolvedPreviewSummary(),
                    symbol: "link",
                    tint: UIColor(red: 0.16, green: 0.64, blue: 0.48, alpha: 1.0)
                )
                cell.selectionStyle = .none
                cell.accessibilityIdentifier = "marco.settings.danmu_api.preview_row"
                return cell
            }
        }

        switch indexPath.row {
        case 0:
            let subtitle: String
            let tint: UIColor
            if isProbing {
                subtitle = "正在请求 /api/config 验证网关连通性与 TOKEN 权限…"
                tint = MarcoColors.accentTint
            } else if let report = lastProbeReport {
                subtitle = report.message
                tint = (report.isReachable && report.isAuthenticated)
                    ? UIColor(red: 0.16, green: 0.66, blue: 0.44, alpha: 1.0)
                    : UIColor(red: 0.88, green: 0.36, blue: 0.24, alpha: 1.0)
            } else {
                subtitle = "检测 /api/config 延迟、部署平台类型及路径 TOKEN 权限"
                tint = UIColor(red: 0.12, green: 0.56, blue: 0.94, alpha: 1.0)
            }
            let cell = makeIconSubtitleCell(
                title: isProbing ? "正在测试连通性…" : "测试连通性与鉴权",
                subtitle: subtitle,
                symbol: "checkmark.shield.fill",
                tint: tint
            )
            cell.accessibilityIdentifier = "marco.settings.danmu_api.probe_button"
            if isProbing {
                let act = UIActivityIndicatorView(style: .medium)
                act.startAnimating()
                cell.accessoryView = act
            }
            return cell
        case 1:
            let cell = makeIconValueCell(
                title: "保存并应用网关配置",
                detail: "立即生效",
                symbol: "checkmark.circle.fill",
                tint: UIColor(red: 0.16, green: 0.64, blue: 0.48, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.danmu_api.save_button"
            return cell
        default:
            let cell = makeIconValueCell(
                title: "清空网关地址与钥匙串令牌",
                symbol: "trash",
                tint: MarcoColors.destructive
            )
            cell.textLabel?.textColor = MarcoColors.destructive
            cell.accessibilityIdentifier = "marco.settings.danmu_api.clear_button"
            return cell
        }
    }

    private func makeInlineInputCell(
        label: String,
        symbol: String,
        tint: UIColor,
        textField: UITextField
    ) -> UITableViewCell {
        let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
        cell.backgroundColor = MarcoColors.cardSurface
        cell.selectionStyle = .none

        let iconView = UIImageView(image: makeIconBadgeImage(symbol: symbol, color: tint))
        iconView.translatesAutoresizingMaskIntoConstraints = false

        let titleLbl = UILabel()
        titleLbl.translatesAutoresizingMaskIntoConstraints = false
        titleLbl.text = label
        titleLbl.font = UIFont.systemFont(ofSize: 14.5, weight: .medium)
        titleLbl.textColor = MarcoColors.primaryText
        titleLbl.setContentHuggingPriority(.required, for: .horizontal)
        titleLbl.setContentCompressionResistancePriority(.required, for: .horizontal)

        textField.removeFromSuperview()
        textField.translatesAutoresizingMaskIntoConstraints = false

        cell.contentView.addSubview(iconView)
        cell.contentView.addSubview(titleLbl)
        cell.contentView.addSubview(textField)

        NSLayoutConstraint.activate([
            iconView.leadingAnchor.constraint(equalTo: cell.contentView.leadingAnchor, constant: 16),
            iconView.centerYAnchor.constraint(equalTo: cell.contentView.centerYAnchor),
            iconView.widthAnchor.constraint(equalToConstant: 28),
            iconView.heightAnchor.constraint(equalToConstant: 28),

            titleLbl.leadingAnchor.constraint(equalTo: iconView.trailingAnchor, constant: 12),
            titleLbl.centerYAnchor.constraint(equalTo: cell.contentView.centerYAnchor),
            titleLbl.widthAnchor.constraint(greaterThanOrEqualToConstant: 76),

            textField.leadingAnchor.constraint(equalTo: titleLbl.trailingAnchor, constant: 10),
            textField.trailingAnchor.constraint(equalTo: cell.contentView.trailingAnchor, constant: -14),
            textField.topAnchor.constraint(equalTo: cell.contentView.topAnchor, constant: 11),
            textField.bottomAnchor.constraint(equalTo: cell.contentView.bottomAnchor, constant: -11),
            textField.heightAnchor.constraint(greaterThanOrEqualToConstant: 28),
        ])
        return cell
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        if indexPath.section == 0 {
            if indexPath.row == 1 { urlTextField.becomeFirstResponder() }
            if indexPath.row == 2 { tokenTextField.becomeFirstResponder() }
            return
        }
        switch indexPath.row {
        case 0:
            runConnectivityProbe()
        case 1:
            saveTapped()
        default:
            clearConfiguration()
        }
    }

    private func runConnectivityProbe() {
        guard !isProbing else { return }
        view.endEditing(true)
        let draft = currentDraftSettings()
        isProbing = true
        tableView.reloadSections(IndexSet(integer: 1), with: .none)
        probeTask?.cancel()
        probeTask = Task { @MainActor [weak self] in
            let report = await DanmuService().probeDanmuApiConnectivity(settings: draft)
            guard let self = self, !Task.isCancelled else { return }
            self.isProbing = false
            self.lastProbeReport = report
            if report.isReachable && report.isAuthenticated {
                MarcoHaptics.success()
            } else {
                MarcoHaptics.warning()
            }
            self.tableView.reloadSections(IndexSet(integer: 1), with: .none)
        }
    }

    private func clearConfiguration() {
        view.endEditing(true)
        draftBaseUrl = ""
        draftToken = ""
        draftEnabled = true
        urlTextField.text = ""
        tokenTextField.text = ""
        lastProbeReport = nil
        var next = store.storage.danmuSettings()
        next.danmuApiBaseUrl = ""
        next.danmuApiToken = ""
        next.danmuApiEnabled = true
        store.storage.saveDanmuSettings(next)
        MarcoHaptics.light()
        onConfigurationSaved?()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        tableView.reloadData()
    }

    public func applyDraftForTesting(enabled: Bool, baseUrl: String, token: String) {
        loadViewIfNeeded()
        draftEnabled = enabled
        draftBaseUrl = baseUrl
        draftToken = token
        urlTextField.text = baseUrl
        tokenTextField.text = token
        tableView.reloadData()
    }

    public func saveConfiguration() {
        loadViewIfNeeded()
        view.endEditing(true)
        let next = currentDraftSettings()
        if !next.danmuApiBaseUrl.isEmpty, DanmuService.normalizeOrigin(next.danmuApiBaseUrl) == nil {
            MarcoHaptics.warning()
            let alert = UIAlertController(
                title: "服务地址格式无效",
                message: "请输入有效的 HTTP 或 HTTPS danmu_api 网关地址。",
                preferredStyle: .alert
            )
            alert.addAction(UIAlertAction(title: "好", style: .default))
            present(alert, animated: true)
            return
        }
        store.storage.saveDanmuSettings(next)
        MarcoHaptics.success()
        onConfigurationSaved?()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
    }

    @objc private func saveTapped() {
        let next = currentDraftSettings()
        if !next.danmuApiBaseUrl.isEmpty, DanmuService.normalizeOrigin(next.danmuApiBaseUrl) == nil {
            saveConfiguration()
            return
        }
        saveConfiguration()
        if let nav = navigationController, nav.viewControllers.first !== self {
            nav.popViewController(animated: true)
        } else if presentingViewController != nil {
            dismiss(animated: true)
        }
    }

    @objc private func closeTapped() {
        dismiss(animated: true)
    }
}

// MARK: - 6. 云同步与扫码快传（WebDAV Presets + Connectivity Test + LanConfigServer + QR Bind）

public final class CloudSyncAndLanSettingsViewController: MarcoBaseSettingsTableController {
    private static let webDavPresets: [(name: String, url: String, hint: String)] = [
        ("坚果云（Jianguoyun）", "https://dav.jianguoyun.com/dav/MarcoMovie/", "请填写注册邮箱与坚果云「应用专用密码」"),
        ("Nextcloud", "https://nextcloud.example/remote.php/dav/files/username/MarcoMovie/", "替换域名与 username 为您的 Nextcloud 路径"),
        ("群晖 Synology NAS", "https://nas.example:5006/MarcoMovie/", "群晖 WebDAV Server 默认 HTTPS 端口 5006"),
        ("AList / OpenList WebDAV", "http://alist.example:5244/dav/MarcoMovie/", "使用 AList 具备写入权限的账号密码"),
        ("自定义 WebDAV 地址", "", "填写任意兼容 WebDAV 的 HTTPS/HTTP 目录地址"),
    ]

    private let visualDashboard = CloudSyncVisualDashboardView()
    private var activeLanBindUrl: String?
    private var activeLanWebUrl: String?
    private var syncStatusNote: String = ""
    private var testStatusNote: String = "点击一键验证 WebDAV 连通性与账号权限"
    private var isTestingWebDav = false

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "云同步与局域网快传", store: store)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onTapWebDavCard = { [weak self] in
            guard let self = self else { return }
            if self.store.storage.loadWebDavConfig().isConfigured {
                self.runSyncNow()
            } else {
                self.promptWebDavConfig(prefillUrl: nil, hint: nil)
            }
        }
        visualDashboard.onTapLanCard = { [weak self] in
            self?.startLanTransferServer()
        }
        visualDashboard.onTapExportCard = { [weak self] anchor in
            self?.exportBackupFileNow(sourceView: anchor)
        }
        visualDashboard.onTapImportCard = { [weak self] in
            self?.presentBackupFileImporter()
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.cloud.visual_dashboard")
        refreshCloudDashboard()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshCloudDashboard()
        tableView.reloadData()
    }

    private func refreshCloudDashboard() {
        guard isViewLoaded else { return }
        visualDashboard.update(webDav: store.storage.loadWebDavConfig(), isLanActive: activeLanBindUrl != nil)
        resizeVisualDashboardHeaderIfNeeded(force: true)
    }

    public override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        if isMovingFromParent {
            store.lanServer.stop()
        }
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 3 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "WebDAV 跨端双向云同步"
        case 1: return "局域网扫码快传与接收码"
        case 2: return "本地备份与恢复"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 7
        case 1: return activeLanBindUrl == nil ? 2 : 3
        case 2: return 4
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cfg = store.storage.loadWebDavConfig()
        if indexPath.section == 0 && indexPath.row == 0 {
            visualDashboard.update(webDav: cfg, isLanActive: activeLanBindUrl != nil)
        }

        switch indexPath.section {
        case 0:
            switch indexPath.row {
            case 0:
                return makeIconSubtitleCell(
                    title: "常用 WebDAV 预设模板",
                    subtitle: "坚果云 / Nextcloud / 群晖 NAS / AList / 自定义",
                    symbol: "square.grid.2x2.fill",
                    tint: UIColor(red: 0.16, green: 0.56, blue: 0.92, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 1:
                return makeIconValueCell(
                    title: "WebDAV 地址与账号",
                    detail: cfg.isConfigured ? cfg.url : "未配置",
                    symbol: "externaldrive.connected.to.line.below.fill",
                    tint: UIColor(red: 0.24, green: 0.50, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 2:
                return makeIconSubtitleCell(
                    title: isTestingWebDav ? "正在测试 WebDAV 连通性…" : "一键测试 WebDAV 连通性",
                    subtitle: testStatusNote,
                    symbol: "bolt.horizontal.circle.fill",
                    tint: UIColor(red: 0.18, green: 0.64, blue: 0.46, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 3:
                return makeIconToggleCell(
                    title: "自动同步",
                    subtitle: "启动及收藏、观看记录、订阅或网盘授权变动时自动与 WebDAV 双向同步",
                    symbol: "icloud.and.arrow.up",
                    tint: UIColor(red: 0.14, green: 0.58, blue: 0.88, alpha: 1.0),
                    isOn: cfg.autoSync
                ) { [weak self] on in
                    guard let self = self else { return }
                    var next = self.store.storage.loadWebDavConfig()
                    next.autoSync = on
                    try? self.store.storage.saveWebDavConfig(next)
                    if on {
                        self.store.scheduleAutoSyncIfEnabled(delaySeconds: 0.5)
                    }
                }
            case 4:
                return makeIconToggleCell(
                    title: "同步弹幕源清单（.danmu.json）",
                    symbol: "text.bubble.fill",
                    tint: UIColor(red: 0.90, green: 0.52, blue: 0.14, alpha: 1.0),
                    isOn: cfg.syncDanmu
                ) { [weak self] on in
                    guard let self = self else { return }
                    var next = self.store.storage.loadWebDavConfig()
                    next.syncDanmu = on
                    try? self.store.storage.saveWebDavConfig(next)
                }
            case 5:
                let ndSub: String = {
                    if !cfg.lastNetdiskSyncStatus.isEmpty {
                        return "\(cfg.lastNetdiskSyncStatus) · AES-256-GCM 端到端加密（隐私空间凭证永不上传）"
                    }
                    return "AES-256-GCM 加密同步 11 家公开网盘 Cookie / Token（隐私空间凭证永不上传）"
                }()
                let cell = makeIconToggleCell(
                    title: "同步网盘登录凭证（.netdisk.json）",
                    subtitle: ndSub,
                    symbol: "key.icloud.fill",
                    tint: UIColor(red: 0.14, green: 0.72, blue: 0.54, alpha: 1.0),
                    isOn: cfg.syncNetdiskCookies
                ) { [weak self] on in
                    guard let self = self else { return }
                    var next = self.store.storage.loadWebDavConfig()
                    next.syncNetdiskCookies = on
                    try? self.store.storage.saveWebDavConfig(next)
                    if on {
                        self.store.scheduleAutoSyncIfEnabled(delaySeconds: 0.5)
                    }
                }
                cell.accessibilityIdentifier = "marco.settings.cloud.sync_netdisk_cookies"
                return cell
            default:
                let status = !syncStatusNote.isEmpty ? syncStatusNote : (cfg.lastSyncStatus.isEmpty ? "就绪" : cfg.lastSyncStatus)
                return makeIconSubtitleCell(
                    title: "立即同步到 WebDAV",
                    subtitle: status,
                    symbol: "icloud.and.arrow.up.fill",
                    tint: MarcoColors.accentTint,
                    accessory: .disclosureIndicator
                )
            }

        case 1:
            if indexPath.row == 0 {
                return makeIconSubtitleCell(
                    title: activeLanBindUrl == nil ? "启动局域网快传与接收码" : "刷新局域网接收码",
                    subtitle: activeLanWebUrl ?? "开启本机临时 HTTP 服务，支持电视/电脑扫码互传配置",
                    symbol: "wifi.router.fill",
                    tint: UIColor(red: 0.16, green: 0.64, blue: 0.50, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }
            if indexPath.row == 1 && activeLanBindUrl != nil, let qrPayload = activeLanBindUrl {
                let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
                cell.backgroundColor = MarcoColors.cardSurface
                cell.selectionStyle = .none

                let qrImg = MarcoQrCodeGenerator.image(for: qrPayload, size: CGSize(width: 180, height: 180))
                let iv = UIImageView(image: qrImg)
                iv.translatesAutoresizingMaskIntoConstraints = false
                iv.contentMode = .scaleAspectFit
                iv.applyContinuousCorners(12)

                let hint = UILabel()
                hint.translatesAutoresizingMaskIntoConstraints = false
                hint.text = "使用另一台 Marco Movie 扫描此加密绑定码\n浏览器访问：\(activeLanWebUrl ?? "")"
                hint.font = MarcoTypography.caption
                hint.textColor = MarcoColors.secondaryText
                hint.textAlignment = .center
                hint.numberOfLines = 0

                cell.contentView.addSubview(iv)
                cell.contentView.addSubview(hint)
                NSLayoutConstraint.activate([
                    iv.topAnchor.constraint(equalTo: cell.contentView.topAnchor, constant: 16),
                    iv.centerXAnchor.constraint(equalTo: cell.contentView.centerXAnchor),
                    iv.widthAnchor.constraint(equalToConstant: 176),
                    iv.heightAnchor.constraint(equalToConstant: 176),

                    hint.topAnchor.constraint(equalTo: iv.bottomAnchor, constant: 10),
                    hint.leadingAnchor.constraint(equalTo: cell.contentView.leadingAnchor, constant: 16),
                    hint.trailingAnchor.constraint(equalTo: cell.contentView.trailingAnchor, constant: -16),
                    hint.bottomAnchor.constraint(equalTo: cell.contentView.bottomAnchor, constant: -14),
                ])
                return cell
            }
            return makeIconSubtitleCell(
                title: "扫描电视 / 电脑端绑定二维码",
                subtitle: "调用原生相机扫码绑定 WebDAV 或接收配置",
                symbol: "qrcode.viewfinder",
                tint: UIColor(red: 0.52, green: 0.36, blue: 0.88, alpha: 1.0),
                accessory: .disclosureIndicator
            )

        default:
            switch indexPath.row {
            case 0:
                let cell = makeIconSubtitleCell(
                    title: "一键导出备份文件（.json）",
                    subtitle: "导出订阅、收藏、历史与偏好为 JSON 文件，可一键存至「文件」/ iCloud / 隔空投送",
                    symbol: "square.and.arrow.up.fill",
                    tint: MarcoColors.accentTint,
                    accessory: .disclosureIndicator
                )
                cell.textLabel?.textColor = MarcoColors.accentTint
                cell.accessibilityIdentifier = "marco.settings.backup.export_file"
                return cell
            case 1:
                let cell = makeIconSubtitleCell(
                    title: "从备份文件一键恢复（.json）",
                    subtitle: "从「文件」或 iCloud 选择 Marco Movie JSON 备份文件立即还原",
                    symbol: "square.and.arrow.down.fill",
                    tint: UIColor(red: 0.90, green: 0.54, blue: 0.14, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.backup.import_file"
                return cell
            case 2:
                return makeIconValueCell(
                    title: "复制公开备份 JSON 到剪贴板",
                    symbol: "doc.on.clipboard.fill",
                    tint: UIColor(red: 0.24, green: 0.56, blue: 0.86, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            default:
                return makeIconValueCell(
                    title: "从剪贴板恢复备份 JSON",
                    symbol: "arrow.down.doc.fill",
                    tint: UIColor(red: 0.42, green: 0.44, blue: 0.86, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            }
        }
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        let tappedCell = tableView.cellForRow(at: indexPath)
        switch indexPath.section {
        case 0 where indexPath.row == 0:
            presentWebDavPresetPicker(sourceView: tappedCell)
        case 0 where indexPath.row == 1:
            promptWebDavConfig(prefillUrl: nil, hint: nil)
        case 0 where indexPath.row == 2:
            testWebDavConnectivity()
        case 0 where indexPath.row == 6:
            runSyncNow()
        case 1 where indexPath.row == 0:
            startLanTransferServer()
        case 1:
            if (activeLanBindUrl == nil && indexPath.row == 1) || (activeLanBindUrl != nil && indexPath.row == 2) {
                openQrBinder()
            }
        case 2 where indexPath.row == 0:
            MarcoHaptics.selection()
            exportBackupFileNow(sourceView: tappedCell)
        case 2 where indexPath.row == 1:
            MarcoHaptics.selection()
            presentBackupFileImporter()
        case 2 where indexPath.row == 2:
            do {
                let json = try store.storage.exportBackupJson()
                UIPasteboard.general.string = json
                let message = store.isPrivacySpaceUnlocked
                    ? "公开备份（自动剥离隐私数据）已复制到剪贴板。"
                    : "备份已复制到剪贴板。"
                showMessage(title: "已导出", message: message)
            } catch {
                showMessage(title: "导出失败", message: error.localizedDescription)
            }
        case 2 where indexPath.row == 3:
            let raw = UIPasteboard.general.string ?? ""
            do {
                _ = try store.storage.importBackupJson(raw)
                store.reloadConfig()
                showMessage(title: "恢复成功", message: "已从剪贴板恢复订阅、收藏与历史记录。")
            } catch {
                showMessage(title: "恢复失败", message: error.localizedDescription)
            }
        default:
            break
        }
    }

    private func presentBackupFileImporter() {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.json], asCopy: true)
        picker.delegate = self
        picker.allowsMultipleSelection = false
        present(picker, animated: true)
    }

    private func presentWebDavPresetPicker(sourceView: UIView?) {
        let sheet = UIAlertController(title: "选择常用 WebDAV 预设", message: "选择模板后填入您的服务器地址与应用密码。", preferredStyle: .actionSheet)
        anchorActionSheet(sheet, to: sourceView)
        for preset in Self.webDavPresets {
            sheet.addAction(UIAlertAction(title: preset.name, style: .default) { [weak self] _ in
                self?.promptWebDavConfig(prefillUrl: preset.url.isEmpty ? nil : preset.url, hint: preset.hint)
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    private func promptWebDavConfig(prefillUrl: String?, hint: String?) {
        let cfg = store.storage.loadWebDavConfig()
        let message = hint ?? "密码存入 Apple Keychain，不以明文落盘。"
        let alert = UIAlertController(title: "WebDAV 配置", message: message, preferredStyle: .alert)
        alert.addTextField {
            $0.placeholder = "https://dav.example/MarcoMovie/"
            $0.text = prefillUrl ?? cfg.url
            $0.keyboardType = .URL
            $0.autocapitalizationType = .none
        }
        alert.addTextField {
            $0.placeholder = "用户名"
            $0.text = cfg.username
            $0.autocapitalizationType = .none
        }
        alert.addTextField {
            $0.placeholder = "应用密码"
            $0.text = cfg.password
            $0.isSecureTextEntry = true
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self, let fields = alert?.textFields, fields.count == 3 else { return }
            var next = cfg
            next.url = fields[0].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            next.username = fields[1].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            next.password = fields[2].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            try? self.store.storage.saveWebDavConfig(next)
            self.tableView.reloadData()
        })
        present(alert, animated: true)
    }

    private func testWebDavConnectivity() {
        guard !isTestingWebDav else { return }
        let cfg = store.storage.loadWebDavConfig()
        guard cfg.isConfigured else {
            showMessage(title: "尚未配置 WebDAV", message: "请先选择预设或填写 WebDAV 地址与账号密码。")
            return
        }

        isTestingWebDav = true
        testStatusNote = "正在连接 \(cfg.url)…"
        tableView.reloadSections(IndexSet(integer: 0), with: .none)

        Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.isTestingWebDav = false
                self.tableView.reloadSections(IndexSet(integer: 0), with: .none)
            }
            let start = Date()
            do {
                let targetStr = try WebDavSyncService.resolveWebdavFileUrl(cfg.url)
                guard let url = URL(string: targetStr) else {
                    throw MarcoError.invalidFormat("无效的 WebDAV 目标地址")
                }
                var headers: [String: String] = ["Accept": "application/json,*/*;q=0.8"]
                if !cfg.username.isEmpty || !cfg.password.isEmpty {
                    let rawAuth = "\(cfg.username):\(cfg.password)"
                    let b64 = Data(rawAuth.utf8).base64EncodedString()
                    headers["Authorization"] = "Basic \(b64)"
                }
                let transport = URLSessionWebDavTransport(timeoutSeconds: 10)
                let resp = try await transport.send(method: "GET", url: url, headers: headers, body: nil)
                let ms = max(1, Int(Date().timeIntervalSince(start) * 1000))

                if (200...299).contains(resp.statusCode) {
                    MarcoHaptics.success()
                    self.testStatusNote = "连接成功（\(ms) ms · 已检测到远端同步文件）"
                    self.showMessage(title: "WebDAV 连通正常", message: "响应耗时 \(ms) ms，已发现现有同步文件（HTTP \(resp.statusCode)）。")
                } else if resp.statusCode == 404 {
                    MarcoHaptics.success()
                    self.testStatusNote = "连接与认证通过（\(ms) ms · 首次同步将自动创建文件）"
                    self.showMessage(title: "WebDAV 连通正常", message: "认证通过（耗时 \(ms) ms），目标同步文件尚未创建，点击「立即同步」将自动生成。")
                } else if resp.statusCode == 401 || resp.statusCode == 403 {
                    MarcoHaptics.error()
                    self.testStatusNote = "认证失败（HTTP \(resp.statusCode)）：请检查账号与应用专用密码"
                    self.showMessage(title: "WebDAV 认证失败", message: "服务器返回 HTTP \(resp.statusCode)，请检查用户名及应用专用密码。")
                } else {
                    MarcoHaptics.error()
                    self.testStatusNote = "服务器响应异常（HTTP \(resp.statusCode)）"
                    self.showMessage(title: "连接异常", message: "WebDAV 服务器返回 HTTP \(resp.statusCode)。")
                }
            } catch {
                MarcoHaptics.error()
                self.testStatusNote = "连接失败：\(error.localizedDescription)"
                self.showMessage(title: "连接失败", message: error.localizedDescription)
            }
        }
    }

    private func runSyncNow() {
        syncStatusNote = "正在与 WebDAV 双向合并同步…"
        tableView.reloadData()
        Task { [weak self] in
            guard let self = self else { return }
            do {
                let summary = try await self.store.webDavSync.syncNow()
                self.store.reloadConfig()
                let netdiskPart = summary.netdiskSyncedCount.map { " / \($0) 网盘" } ?? ""
                self.syncStatusNote = "同步完成：\(summary.subscriptionCount) 订阅 / \(summary.favoriteCount) 收藏 / \(summary.historyCount) 历史\(netdiskPart)"
                self.tableView.reloadData()
                MarcoHaptics.success()
            } catch {
                self.syncStatusNote = "同步失败：\(error.localizedDescription)"
                self.tableView.reloadData()
                MarcoHaptics.error()
            }
        }
    }

    private func startLanTransferServer() {
        Task { [weak self] in
            guard let self = self else { return }
            do {
                let server = self.store.freshLanServer()
                _ = try await server.start(loopbackOnly: false)
                let host = LanConfigServer.discoverLanAddresses().first ?? "127.0.0.1"
                self.activeLanWebUrl = server.configureUrl(forHost: host)
                self.activeLanBindUrl = server.bindQrUrl(forHost: host)
                self.tableView.reloadData()
            } catch {
                self.showMessage(title: "启动失败", message: error.localizedDescription)
            }
        }
    }

    private func openQrBinder() {
        QrScannerViewController.present(
            from: self,
            title: "扫码绑定 WebDAV",
            subtitle: "对准电视或电脑端接收码二维码自动绑定"
        ) { [weak self] raw in
            guard let self = self,
                  let cleaned = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !cleaned.isEmpty
            else { return }

            if let parsed = WebdavBindCrypto.parseBindQrInput(cleaned) {
                self.syncStatusNote = "正在与对端执行加密绑定同步…"
                self.tableView.reloadData()
                Task { [weak self] in
                    guard let self = self else { return }
                    do {
                        let msg = try await self.store.executeBindTarget(parsed)
                        self.syncStatusNote = msg
                        self.tableView.reloadData()
                        self.showMessage(title: "扫码绑定完成", message: msg)
                    } catch {
                        self.syncStatusNote = "绑定失败：\(error.localizedDescription)"
                        self.tableView.reloadData()
                        self.showMessage(title: "扫码绑定失败", message: error.localizedDescription)
                    }
                }
            } else if let url = URL(string: cleaned), url.scheme?.lowercased() == "marcomovie" {
                Task { [weak self] in
                    guard let self = self else { return }
                    do {
                        if let msg = try await self.store.handleDeepLink(url) {
                            self.syncStatusNote = msg
                            self.tableView.reloadData()
                            self.showMessage(title: "绑定完成", message: msg)
                        } else {
                            self.showMessage(title: "已读取二维码", message: cleaned)
                        }
                    } catch {
                        self.showMessage(title: "绑定失败", message: error.localizedDescription)
                    }
                }
            } else {
                self.showMessage(title: "已读取二维码", message: cleaned)
            }
        }
    }
}

extension CloudSyncAndLanSettingsViewController: UIDocumentPickerDelegate {
    public func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        guard let url = urls.first else { return }
        do {
            let data = try Self.readSecurityScopedData(from: url, maxBytes: 32 * 1024 * 1024)
            let raw = ConfigDecoder.decodeText(data).trimmingCharacters(in: .whitespacesAndNewlines)
            guard !raw.isEmpty else {
                showMessage(title: "恢复失败", message: "所选文件为空或编码格式无效。")
                return
            }
            if BackupCodec.isBackupPayload(raw) {
                _ = try store.storage.importBackupJson(raw)
                store.reloadConfig()
                showMessage(title: "恢复成功", message: "已从备份文件「\(url.lastPathComponent)」恢复订阅、收藏、观看记录与偏好设置。")
                return
            }
            let fileStem = url.deletingPathExtension().lastPathComponent
            let defaultGroup = store.isPrivacySpaceUnlocked ? "隐私分组" : "默认分组"
            let alert = UIAlertController(
                title: "识别为片源订阅配置",
                message: "「\(url.lastPathComponent)」不是备份归档，是否直接作为片源订阅配置导入？",
                preferredStyle: .alert
            )
            alert.addTextField {
                $0.placeholder = "所属分组（留空为「\(defaultGroup)」）"
                $0.clearButtonMode = .whileEditing
            }
            alert.addAction(UIAlertAction(title: "取消", style: .cancel))
            alert.addAction(UIAlertAction(title: "作为订阅源导入", style: .default) { [weak self, weak alert] _ in
                guard let self = self else { return }
                let rawGroup = (alert?.textFields?.first?.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                let resolvedGroup = rawGroup.isEmpty ? defaultGroup : rawGroup
                Task { [weak self] in
                    guard let self = self else { return }
                    do {
                        _ = try await self.store.addSubscriptionFromRawInput(
                            raw,
                            name: fileStem.isEmpty ? "本地配置" : fileStem,
                            group: resolvedGroup,
                            isPrivate: self.store.isPrivacySpaceUnlocked
                        )
                        self.showMessage(title: "订阅导入成功", message: "已从本地文件导入「\(url.lastPathComponent)」（分组：\(resolvedGroup)）。")
                    } catch {
                        self.showMessage(title: "导入失败", message: error.localizedDescription)
                    }
                }
            })
            presentAlertSafely(alert)
        } catch {
            showMessage(title: "恢复失败", message: error.localizedDescription)
        }
    }
}

// MARK: - 7. AI 观影实验室（Connectivity Test + 13 Model Presets + Ed25519 Passcode）

private final class AiRemoteModelPickerViewController: UITableViewController, UISearchResultsUpdating {
    private let instanceName: String
    private let currentMainModel: String
    private let currentFastModel: String
    private let allModels: [AiRemoteModelInfo]
    private var filteredModels: [AiRemoteModelInfo]
    private let targetSelector = UISegmentedControl(items: ["设为主模型", "设为快模型"])
    private let searchController = UISearchController(searchResultsController: nil)
    private let onSelectModel: (AiRemoteModelInfo, Bool) -> Void

    init(
        instanceName: String,
        currentMainModel: String,
        currentFastModel: String,
        models: [AiRemoteModelInfo],
        onSelectModel: @escaping (AiRemoteModelInfo, Bool) -> Void
    ) {
        self.instanceName = instanceName
        self.currentMainModel = currentMainModel
        self.currentFastModel = currentFastModel
        self.allModels = models
        self.filteredModels = models
        self.onSelectModel = onSelectModel
        super.init(style: .insetGrouped)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.backgroundColor = MarcoColors.canvasBackground
        navigationItem.largeTitleDisplayMode = .never
        targetSelector.selectedSegmentIndex = 0
        targetSelector.addTarget(self, action: #selector(handleTargetChanged), for: .valueChanged)
        navigationItem.titleView = targetSelector
        navigationItem.rightBarButtonItem = UIBarButtonItem(
            title: "关闭",
            style: .done,
            target: self,
            action: #selector(handleCloseTapped)
        )

        searchController.searchResultsUpdater = self
        searchController.obscuresBackgroundDuringPresentation = false
        searchController.searchBar.placeholder = "筛选模型 ID 或厂商（共 \(allModels.count) 个）"
        navigationItem.searchController = searchController
        navigationItem.hidesSearchBarWhenScrolling = false
        definesPresentationContext = true
    }

    @objc private func handleCloseTapped() {
        dismiss(animated: true)
    }

    @objc private func handleTargetChanged() {
        tableView.reloadData()
    }

    func updateSearchResults(for searchController: UISearchController) {
        let query = (searchController.searchBar.text ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        if query.isEmpty {
            filteredModels = allModels
        } else {
            filteredModels = allModels.filter { model in
                model.id.lowercased().contains(query)
                    || model.displayName.lowercased().contains(query)
                    || model.ownedBy.lowercased().contains(query)
            }
        }
        tableView.reloadData()
    }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        let targetText = targetSelector.selectedSegmentIndex == 0 ? "主模型" : "轻量快模型（fastModel）"
        return "\(instanceName) · 轻点将模型设为\(targetText)（\(filteredModels.count)/\(allModels.count)）"
    }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        max(filteredModels.count, 1)
    }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        guard !filteredModels.isEmpty else {
            let empty = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
            empty.backgroundColor = MarcoColors.cardSurface
            empty.selectionStyle = .none
            empty.textLabel?.text = "无匹配模型"
            empty.textLabel?.textColor = MarcoColors.secondaryText
            empty.detailTextLabel?.text = "请调整搜索关键词"
            empty.detailTextLabel?.textColor = MarcoColors.tertiaryText
            return empty
        }
        let info = filteredModels[indexPath.row]
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.backgroundColor = MarcoColors.cardSurface
        cell.textLabel?.text = info.id
        cell.textLabel?.font = MarcoTypography.monospacedDigits(size: 14, weight: .medium, textStyle: .body)
        cell.textLabel?.textColor = MarcoColors.primaryText
        cell.textLabel?.numberOfLines = 2
        var parts: [String] = []
        if info.displayName != info.id && !info.displayName.isEmpty {
            parts.append(info.displayName)
        }
        if !info.ownedBy.isEmpty {
            parts.append(info.ownedBy)
        }
        cell.detailTextLabel?.text = parts.isEmpty ? nil : parts.joined(separator: " · ")
        cell.detailTextLabel?.font = MarcoTypography.caption
        cell.detailTextLabel?.textColor = MarcoColors.secondaryText
        let activeTargetModel = targetSelector.selectedSegmentIndex == 0 ? currentMainModel : currentFastModel
        cell.accessoryType = (info.id == activeTargetModel) ? .checkmark : .none
        return cell
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        guard indexPath.row < filteredModels.count else { return }
        let chosen = filteredModels[indexPath.row]
        let isFastTarget = (targetSelector.selectedSegmentIndex == 1)
        MarcoHaptics.selection()
        let callback = onSelectModel
        if searchController.isActive {
            searchController.isActive = false
        }
        dismiss(animated: true) {
            callback(chosen, isFastTarget)
        }
    }
}

// MARK: - AI Subscription Account Quota Card Cell (Native iOS Inset-Grouped)

private final class AiSubscriptionQuotaCardCell: UITableViewCell {
    static let reuseIdentifier = "AiSubscriptionQuotaCardCell"

    private let iconBadge = UIView()
    private let iconView = UIImageView()
    private let nameLabel = UILabel()
    private let planBadgeLabel = UILabel()
    private let accountLabel = UILabel()
    private let refreshButton = UIButton(type: .system)
    private let refreshSpinner = UIActivityIndicatorView(style: .medium)
    private let metricsStack = UIStackView()
    private let noteLabel = UILabel()
    private var onRefreshTapped: (() -> Void)?

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        setupHierarchy()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setupHierarchy() {
        selectionStyle = .none
        backgroundColor = MarcoColors.cardSurface
        accessibilityIdentifier = "marco.settings.ai.quota_card"

        iconBadge.translatesAutoresizingMaskIntoConstraints = false
        iconBadge.layer.cornerCurve = .continuous
        iconBadge.layer.cornerRadius = 10
        iconBadge.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.14)

        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        iconBadge.addSubview(iconView)

        nameLabel.font = UIFont.systemFont(ofSize: 15.5, weight: .semibold)
        nameLabel.textColor = MarcoColors.primaryText
        nameLabel.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)

        planBadgeLabel.font = UIFont.systemFont(ofSize: 11.0, weight: .bold)
        planBadgeLabel.textColor = MarcoColors.accentTint
        planBadgeLabel.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.14)
        planBadgeLabel.layer.cornerCurve = .continuous
        planBadgeLabel.layer.cornerRadius = 9
        planBadgeLabel.clipsToBounds = true
        planBadgeLabel.textAlignment = .center
        planBadgeLabel.setContentHuggingPriority(.required, for: .horizontal)
        planBadgeLabel.setContentCompressionResistancePriority(.required, for: .horizontal)

        let titleRow = UIStackView(arrangedSubviews: [nameLabel, planBadgeLabel, UIView()])
        titleRow.axis = .horizontal
        titleRow.alignment = .center
        titleRow.spacing = 6

        accountLabel.font = UIFont.systemFont(ofSize: 12.0, weight: .regular)
        accountLabel.textColor = MarcoColors.secondaryText
        accountLabel.lineBreakMode = .byTruncatingMiddle

        let titleCol = UIStackView(arrangedSubviews: [titleRow, accountLabel])
        titleCol.axis = .vertical
        titleCol.spacing = 2

        refreshButton.translatesAutoresizingMaskIntoConstraints = false
        refreshButton.setTitle("刷新", for: .normal)
        refreshButton.setImage(
            MarcoSymbols.image("arrow.clockwise", pointSize: 11.0, weight: .semibold)?.withRenderingMode(.alwaysTemplate),
            for: .normal
        )
        refreshButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.0, weight: .semibold)
        refreshButton.tintColor = MarcoColors.accentTint
        refreshButton.setTitleColor(MarcoColors.accentTint, for: .normal)
        refreshButton.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
        refreshButton.layer.cornerCurve = .continuous
        refreshButton.layer.cornerRadius = 13
        refreshButton.contentEdgeInsets = UIEdgeInsets(top: 5, left: 9, bottom: 5, right: 10)
        refreshButton.imageEdgeInsets = UIEdgeInsets(top: 0, left: -2, bottom: 0, right: 2)
        refreshButton.titleEdgeInsets = UIEdgeInsets(top: 0, left: 2, bottom: 0, right: -2)
        refreshButton.setContentHuggingPriority(.required, for: .horizontal)
        refreshButton.setContentCompressionResistancePriority(.required, for: .horizontal)
        refreshButton.addTarget(self, action: #selector(handleRefreshTap), for: .touchUpInside)

        refreshSpinner.translatesAutoresizingMaskIntoConstraints = false
        refreshSpinner.hidesWhenStopped = true
        refreshSpinner.transform = CGAffineTransform(scaleX: 0.78, y: 0.78)
        refreshSpinner.color = MarcoColors.accentTint

        let headerRow = UIStackView(arrangedSubviews: [iconBadge, titleCol, refreshButton, refreshSpinner])
        headerRow.translatesAutoresizingMaskIntoConstraints = false
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 10

        metricsStack.translatesAutoresizingMaskIntoConstraints = false
        metricsStack.axis = .vertical
        metricsStack.spacing = 9

        noteLabel.translatesAutoresizingMaskIntoConstraints = false
        noteLabel.font = UIFont.systemFont(ofSize: 11.5, weight: .regular)
        noteLabel.textColor = MarcoColors.tertiaryText
        noteLabel.numberOfLines = 0

        let rootStack = UIStackView(arrangedSubviews: [headerRow, metricsStack, noteLabel])
        rootStack.translatesAutoresizingMaskIntoConstraints = false
        rootStack.axis = .vertical
        rootStack.spacing = 11
        contentView.addSubview(rootStack)

        NSLayoutConstraint.activate([
            iconBadge.widthAnchor.constraint(equalToConstant: 36),
            iconBadge.heightAnchor.constraint(equalToConstant: 36),
            iconView.centerXAnchor.constraint(equalTo: iconBadge.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: iconBadge.centerYAnchor),
            iconView.widthAnchor.constraint(equalToConstant: 18),
            iconView.heightAnchor.constraint(equalToConstant: 18),

            rootStack.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 13),
            rootStack.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16),
            rootStack.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16),
            rootStack.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -13),
        ])
    }

    func configure(
        instance: AiProviderInstance,
        credentialSummary: String,
        snapshot: AiSubscriptionQuotaSnapshot?,
        isUnlocked: Bool,
        isLoading: Bool,
        errorNote: String?,
        onRefresh: @escaping () -> Void
    ) {
        onRefreshTapped = onRefresh

        let symbolName: String
        switch instance.authMode {
        case .localNoAuth: symbolName = "desktopcomputer"
        case .codexOAuth, .claudeOAuth, .geminiOAuth, .kimiOAuth, .oauth: symbolName = "sparkles"
        case .githubCopilotDeviceFlow: symbolName = "chevron.left.forwardslash.chevron.right"
        case .openRouterOAuth: symbolName = "network"
        case .apiKey: symbolName = "key.fill"
        }
        iconView.image = MarcoSymbols.image(symbolName, pointSize: 16.5, weight: .semibold, hierarchicalColor: MarcoColors.accentTint)

        let displayName = instance.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "未命名 AI 实例"
            : instance.name
        nameLabel.text = isUnlocked ? displayName : "订阅额度已锁定"

        let planText = isUnlocked
            ? ((snapshot?.planLabel.isEmpty == false) ? (snapshot?.planLabel ?? "") : instance.authMode.displayLabelZh)
            : "需解锁"
        planBadgeLabel.text = "  \(planText)  "
        planBadgeLabel.isHidden = planText.isEmpty

        if !isUnlocked {
            accountLabel.text = "输入 Ed25519 口令解锁后自动同步订阅账号与剩余额度"
        } else if let acct = snapshot?.accountLabel, !acct.isEmpty {
            accountLabel.text = "\(acct) · \(credentialSummary)"
        } else {
            let modelPart = instance.model.isEmpty ? "未设模型" : instance.model
            accountLabel.text = "\(modelPart) · \(credentialSummary)"
        }

        refreshButton.isHidden = !isUnlocked || isLoading
        if isUnlocked && isLoading {
            refreshSpinner.startAnimating()
        } else {
            refreshSpinner.stopAnimating()
        }

        for sub in metricsStack.arrangedSubviews {
            metricsStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }

        if isUnlocked, let snap = snapshot {
            if let primary = snap.primaryWindow {
                metricsStack.addArrangedSubview(makeWindowProgressView(primary))
            }
            if let secondary = snap.secondaryWindow {
                metricsStack.addArrangedSubview(makeWindowProgressView(secondary))
            }
            if let credits = snap.creditsSummary, !credits.isEmpty {
                metricsStack.addArrangedSubview(makeInfoPillRow(symbol: "creditcard.fill", text: credits))
            }
            if let rate = snap.rateLimitSummary, !rate.isEmpty, snap.primaryWindow == nil {
                metricsStack.addArrangedSubview(makeInfoPillRow(symbol: "gauge", text: rate))
            }
        }
        metricsStack.isHidden = metricsStack.arrangedSubviews.isEmpty

        if !isUnlocked {
            noteLabel.text = "支持 ChatGPT (Codex) / GitHub Copilot / OpenRouter / DeepSeek 实时订阅额度与余额展示"
            noteLabel.textColor = MarcoColors.tertiaryText
        } else if let err = errorNote, !err.isEmpty {
            noteLabel.text = err
            noteLabel.textColor = UIColor.systemOrange
        } else if isLoading {
            noteLabel.text = "正在同步订阅账号实时额度…"
            noteLabel.textColor = MarcoColors.secondaryText
        } else if let snap = snapshot {
            let df = DateFormatter()
            df.locale = Locale(identifier: "en_US_POSIX")
            df.dateFormat = "HH:mm"
            let timeStr = df.string(from: Date(timeIntervalSince1970: TimeInterval(snap.fetchedAtUnix)))
            noteLabel.text = "\(snap.statusNote) · \(timeStr) 更新"
            noteLabel.textColor = MarcoColors.tertiaryText
        } else {
            noteLabel.text = "轻点右上角「刷新」查询当前订阅账号剩余额度与周期重置时间"
            noteLabel.textColor = MarcoColors.tertiaryText
        }
    }

    private func makeWindowProgressView(_ window: AiSubscriptionQuotaWindow) -> UIView {
        let box = UIView()
        let titleLbl = UILabel()
        titleLbl.font = UIFont.systemFont(ofSize: 12.5, weight: .medium)
        titleLbl.textColor = MarcoColors.primaryText
        titleLbl.text = window.label

        let detailLbl = UILabel()
        detailLbl.font = UIFont.monospacedDigitSystemFont(ofSize: 12.0, weight: .semibold)
        detailLbl.textAlignment = .right
        detailLbl.text = window.detailText.isEmpty ? "剩余 \(Int(window.remainingPercent.rounded()))%" : window.detailText

        let remainingRatio = CGFloat(min(1.0, max(0.0, window.remainingPercent / 100.0)))
        let barColor: UIColor
        if window.remainingPercent <= 15.0 {
            barColor = UIColor.systemRed
        } else if window.remainingPercent <= 35.0 {
            barColor = UIColor.systemOrange
        } else {
            barColor = MarcoColors.success
        }
        detailLbl.textColor = barColor

        let header = UIStackView(arrangedSubviews: [titleLbl, detailLbl])
        header.translatesAutoresizingMaskIntoConstraints = false
        header.axis = .horizontal
        header.alignment = .center
        header.spacing = 8

        let track = UIView()
        track.translatesAutoresizingMaskIntoConstraints = false
        track.backgroundColor = UIColor.tertiarySystemFill
        track.layer.cornerCurve = .continuous
        track.layer.cornerRadius = 3.5
        track.clipsToBounds = true

        let fill = UIView()
        fill.translatesAutoresizingMaskIntoConstraints = false
        fill.backgroundColor = barColor
        fill.layer.cornerCurve = .continuous
        fill.layer.cornerRadius = 3.5
        track.addSubview(fill)

        box.addSubview(header)
        box.addSubview(track)

        NSLayoutConstraint.activate([
            header.topAnchor.constraint(equalTo: box.topAnchor),
            header.leadingAnchor.constraint(equalTo: box.leadingAnchor),
            header.trailingAnchor.constraint(equalTo: box.trailingAnchor),

            track.topAnchor.constraint(equalTo: header.bottomAnchor, constant: 5),
            track.leadingAnchor.constraint(equalTo: box.leadingAnchor),
            track.trailingAnchor.constraint(equalTo: box.trailingAnchor),
            track.heightAnchor.constraint(equalToConstant: 7),
            track.bottomAnchor.constraint(equalTo: box.bottomAnchor),

            fill.topAnchor.constraint(equalTo: track.topAnchor),
            fill.leadingAnchor.constraint(equalTo: track.leadingAnchor),
            fill.bottomAnchor.constraint(equalTo: track.bottomAnchor),
            fill.widthAnchor.constraint(equalTo: track.widthAnchor, multiplier: max(0.02, remainingRatio)),
        ])
        return box
    }

    private func makeInfoPillRow(symbol: String, text: String) -> UIView {
        let pill = UIView()
        pill.backgroundColor = MarcoColors.subtleFill
        pill.layer.cornerCurve = .continuous
        pill.layer.cornerRadius = 10

        let iv = UIImageView()
        iv.translatesAutoresizingMaskIntoConstraints = false
        iv.contentMode = .scaleAspectFit
        iv.image = MarcoSymbols.image(symbol, pointSize: 13.0, weight: .semibold, hierarchicalColor: MarcoColors.accentTint)

        let lbl = UILabel()
        lbl.translatesAutoresizingMaskIntoConstraints = false
        lbl.font = UIFont.monospacedDigitSystemFont(ofSize: 12.5, weight: .semibold)
        lbl.textColor = MarcoColors.primaryText
        lbl.numberOfLines = 0
        lbl.text = text

        pill.addSubview(iv)
        pill.addSubview(lbl)

        NSLayoutConstraint.activate([
            iv.leadingAnchor.constraint(equalTo: pill.leadingAnchor, constant: 10),
            iv.centerYAnchor.constraint(equalTo: pill.centerYAnchor),
            iv.widthAnchor.constraint(equalToConstant: 16),
            iv.heightAnchor.constraint(equalToConstant: 16),

            lbl.topAnchor.constraint(equalTo: pill.topAnchor, constant: 8),
            lbl.bottomAnchor.constraint(equalTo: pill.bottomAnchor, constant: -8),
            lbl.leadingAnchor.constraint(equalTo: iv.trailingAnchor, constant: 8),
            lbl.trailingAnchor.constraint(equalTo: pill.trailingAnchor, constant: -10),
        ])
        return pill
    }

    @objc private func handleRefreshTap() {
        MarcoHaptics.selection()
        onRefreshTapped?()
    }
}

public final class AiLabSettingsViewController: MarcoBaseSettingsTableController {
    private let onDismissed: (() -> Void)?
    private var isFetchingQuota = false
    private var quotaErrorNote: String?
    private var quotaTask: Task<Void, Never>?

    public init(
        store: AppStateStore = .shared,
        onDismissed: (() -> Void)? = nil
    ) {
        self.onDismissed = onDismissed
        super.init(pageTitle: "AI 观影实验室", store: store)
    }

    deinit {
        quotaTask?.cancel()
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        tableView.register(AiSubscriptionQuotaCardCell.self, forCellReuseIdentifier: AiSubscriptionQuotaCardCell.reuseIdentifier)
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleStateOrPrivacyDidChange),
            name: .marcoPrivacyDidChange,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleStateOrPrivacyDidChange),
            name: .marcoStateDidChange,
            object: nil
        )
        if presentingViewController != nil, navigationController?.viewControllers.first === self {
            navigationItem.rightBarButtonItem = UIBarButtonItem(
                title: "完成",
                style: .done,
                target: self,
                action: #selector(handleModalDoneTapped)
            )
        }
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshQuotaIfStale(force: false)
    }

    @objc private func handleModalDoneTapped() {
        let cb = onDismissed
        dismiss(animated: true) {
            cb?()
        }
    }

    @objc private func handleStateOrPrivacyDidChange() {
        guard isViewLoaded else { return }
        tableView.reloadData()
        refreshQuotaIfStale(force: false)
    }

    override func showMessage(title: String, message: String) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "好的", style: .default))
        presentAlertSafely(alert)
    }

    private func resolvedActiveInstance() -> AiProviderInstance {
        let saved = store.storage.aiProviderInstances()
        let activeId = store.storage.aiConfig().activeProfileId
        if let matched = saved.first(where: { $0.id == activeId }) {
            return matched
        }
        return saved.first ?? store.aiService.activeProviderInstance()
    }

    private func refreshQuotaIfStale(force: Bool) {
        guard store.isAiLabUnlocked, !store.isPrivacySpaceUnlocked, !isFetchingQuota else { return }
        let active = resolvedActiveInstance()
        guard active.authMode == .localNoAuth || store.aiService.hasUsableCredentials(for: active) else {
            return
        }
        if !force, let cached = store.aiService.cachedQuotaSnapshot(forInstanceId: active.id) {
            let age = Int64(Date().timeIntervalSince1970) - cached.fetchedAtUnix
            if age >= 0 && age < 60 {
                return
            }
        }
        quotaTask?.cancel()
        isFetchingQuota = true
        quotaErrorNote = nil
        if isViewLoaded {
            tableView.reloadData()
        }
        quotaTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                _ = try await self.store.aiService.fetchSubscriptionQuota(
                    for: active,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                await MainActor.run {
                    self.isFetchingQuota = false
                    self.quotaErrorNote = nil
                    if self.isViewLoaded {
                        self.tableView.reloadData()
                    }
                }
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                await MainActor.run {
                    self.isFetchingQuota = false
                    self.quotaErrorNote = "额度同步失败：\(msg)"
                    if self.isViewLoaded {
                        self.tableView.reloadData()
                    }
                }
            }
        }
    }

    private func enabledFeatureSummary(for cfg: AiConfig) -> String {
        guard cfg.enabled else {
            return "AI 总开关未开启 · 含智能弹幕猎手 / 字幕猎手 / 精译策略"
        }
        let toggles: [Bool] = [
            cfg.nlSearchEnabled,
            cfg.danmuMatchEnabled,
            cfg.subtitleTranslateEnabled,
            cfg.autoOverwriteIncompleteSubtitles,
            cfg.spoilerFreeRecapEnabled,
            cfg.moodCurationEnabled,
            cfg.smartDiagnosticsEnabled,
        ]
        let onCount = toggles.filter { $0 }.count
        return "已启用 \(onCount)/\(toggles.count) 项能力 · 智能弹幕 / 字幕猎手 / 精译策略"
    }

    // MARK: - UITableViewDataSource

    public override func numberOfSections(in tableView: UITableView) -> Int { 4 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "通行证与总控"
        case 1: return "当前账号与订阅额度"
        case 2: return "观影智能能力与工坊"
        case 3: return "本地用量统计"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 {
            guard store.isPrivacySpaceUnlocked else { return nil }
            return "隐私空间安全硬熔断生效中：当前处于隐私空间，所有外部 AI 联网请求已被强制拦截。"
        }
        return nil
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        let unlocked = store.isAiLabUnlocked
        switch section {
        case 0: return unlocked ? 2 : 1
        case 1: return 2
        case 2: return 2
        case 3: return (unlocked && store.storage.aiUsage().totalTokens > 0) ? 2 : 1
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let unlocked = store.isAiLabUnlocked
        let cfg = store.storage.aiConfig()

        switch indexPath.section {
        case 0:
            if indexPath.row == 0 {
                let sub: String
                if unlocked {
                    let subject = store.cachedAiLabClaims?.subject ?? "AI Lab"
                    let expiryPart: String = {
                        if let exp = store.cachedAiLabClaims?.expiresAtUnix, exp > 0 {
                            let df = DateFormatter()
                            df.locale = Locale(identifier: "en_US_POSIX")
                            df.dateFormat = "yyyy-MM-dd"
                            return " · 至 \(df.string(from: Date(timeIntervalSince1970: TimeInterval(exp))))"
                        }
                        return " · 永久有效"
                    }()
                    sub = "\(subject)\(expiryPart) · 点击管理口令"
                } else {
                    sub = "粘贴 MMAILAB1 口令离线验签解锁"
                }
                return makeIconSubtitleCell(
                    title: unlocked ? "AI 实验室已解锁" : "输入 Ed25519 口令解锁",
                    subtitle: sub,
                    symbol: unlocked ? "checkmark.seal.fill" : "lock.shield.fill",
                    tint: unlocked ? MarcoColors.success : MarcoColors.accentTint,
                    accessory: .disclosureIndicator
                )
            }
            return makeIconToggleCell(
                title: "启用 AI 观影能力",
                subtitle: cfg.enabled ? "搜索找片、字幕精译与弹幕增强已就绪" : "已暂停所有 AI 辅助调用",
                symbol: "sparkles",
                tint: MarcoColors.accentTint,
                isOn: cfg.enabled
            ) { [weak self] on in
                guard let self = self else { return }
                var next = self.store.storage.aiConfig()
                next.enabled = on
                self.store.storage.saveAiConfig(next)
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            }

        case 1:
            let active = resolvedActiveInstance()
            if indexPath.row == 0 {
                let cell = tableView.dequeueReusableCell(
                    withIdentifier: AiSubscriptionQuotaCardCell.reuseIdentifier,
                    for: indexPath
                ) as! AiSubscriptionQuotaCardCell
                let snap = store.aiService.cachedQuotaSnapshot(forInstanceId: active.id)
                cell.configure(
                    instance: active,
                    credentialSummary: aiCredentialSummary(for: active),
                    snapshot: snap,
                    isUnlocked: unlocked,
                    isLoading: isFetchingQuota,
                    errorNote: quotaErrorNote
                ) { [weak self] in
                    self?.refreshQuotaIfStale(force: true)
                }
                return cell
            }
            let allInst = store.storage.aiProviderInstances()
            let totalInst = max(1, allInst.count)
            let enabledInst = allInst.isEmpty ? 1 : allInst.filter(\.isEnabled).count
            let instName = active.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "默认实例" : active.name
            let cell = makeIconSubtitleCell(
                title: "AI 模型与账号卡包",
                subtitle: unlocked
                    ? "主力：\(instName) · \(enabledInst)/\(totalInst) 张卡片按序容灾"
                    : "解锁后以堆叠卡包管理多账号与自定义排序",
                symbol: "rectangle.stack.person.crop.fill",
                tint: UIColor(red: 0.36, green: 0.44, blue: 0.96, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.accessibilityIdentifier = "marco.settings.ai.portal.configuration"
            if !unlocked { applyAiLockedRowAppearance(to: cell) }
            return cell

        case 2:
            if indexPath.row == 0 {
                let cell = makeIconSubtitleCell(
                    title: "AI 智能功能中心",
                    subtitle: unlocked
                        ? enabledFeatureSummary(for: cfg)
                        : "解锁后配置找片、字幕精译与弹幕猎手",
                    symbol: "wand.and.stars",
                    tint: UIColor(red: 0.16, green: 0.68, blue: 0.56, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.ai.portal.features"
                if !unlocked { applyAiLockedRowAppearance(to: cell) }
                return cell
            }
            let cell = makeIconSubtitleCell(
                title: "AI 多格式智能造源工坊",
                subtitle: unlocked
                    ? "解析 .zip / .py / .js / .json / .m3u · 6 路测速合成"
                    : "解锁后支持多格式脚本解析与测速合成",
                symbol: "hammer.fill",
                tint: UIColor(red: 0.92, green: 0.54, blue: 0.16, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.accessibilityIdentifier = "marco.settings.ai.portal.workshop"
            if !unlocked { applyAiLockedRowAppearance(to: cell) }
            return cell

        default:
            if indexPath.row == 0 {
                let usage = store.storage.aiUsage()
                let c = makeIconValueCell(
                    title: "本月累计 Tokens",
                    detail: "\(usage.totalTokens) · \(usage.requestCount) 次",
                    symbol: "chart.bar.fill",
                    tint: UIColor(red: 0.24, green: 0.56, blue: 0.92, alpha: 1.0)
                )
                c.selectionStyle = .none
                return c
            }
            let resetCell = makeIconValueCell(
                title: "重置本月本地用量计数",
                detail: "",
                symbol: "arrow.counterclockwise",
                tint: MarcoColors.destructive,
                accessory: .none
            )
            resetCell.textLabel?.textColor = MarcoColors.destructive
            return resetCell
        }
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)

        if indexPath.section == 0 && indexPath.row == 0 {
            promptAiLabPasscodeUnlock()
            return
        }

        guard store.isAiLabUnlocked else {
            if indexPath.section != 3 {
                promptAiLabPasscodeUnlock()
            }
            return
        }

        switch (indexPath.section, indexPath.row) {
        case (1, 0):
            refreshQuotaIfStale(force: true)
        case (1, 1):
            let vc = AiConfigurationSubpageViewController(store: store)
            navigationController?.pushViewController(vc, animated: true)
        case (2, 0):
            let vc = AiFeaturesSubpageViewController(store: store)
            navigationController?.pushViewController(vc, animated: true)
        case (2, 1):
            let vc = AiSourceWorkshopViewController(store: store)
            navigationController?.pushViewController(vc, animated: true)
        case (3, 1):
            let alert = UIAlertController(
                title: "重置本月本地用量计数？",
                message: "仅清空本机累计 Token 与请求次数统计，不影响远端订阅账户额度。",
                preferredStyle: .alert
            )
            alert.addAction(UIAlertAction(title: "取消", style: .cancel))
            alert.addAction(UIAlertAction(title: "重置", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                let old = self.store.storage.aiUsage()
                self.store.storage.saveAiUsage(AiUsageSummary(monthKey: old.monthKey))
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            })
            presentAlertSafely(alert)
        default:
            break
        }
    }
}

// MARK: - Brand Poster Theme & Visual Styling for AI Wallet Cards

private struct AiBrandCardTheme {
    let posterPattern: MarcoWalletPosterPattern
    let monogram: String
    let symbolName: String
    let colorStart: UIColor
    let colorEnd: UIColor
    let shortAuthTag: String

    static func resolve(for instance: AiProviderInstance) -> AiBrandCardTheme {
        let hay = "\(instance.presetId) \(instance.oauthProviderId) \(instance.name) \(instance.baseUrl)".lowercased()
        let authTag: String = {
            switch instance.authMode {
            case .localNoAuth: return "本地"
            case .apiKey: return "API"
            default: return "OAuth"
            }
        }()

        if hay.contains("deepseek") {
            return AiBrandCardTheme(
                posterPattern: .diagonalRibbon,
                monogram: "DS",
                symbolName: "waveform.path.ecg",
                colorStart: UIColor(red: 0.14, green: 0.38, blue: 0.94, alpha: 1.0),
                colorEnd: UIColor(red: 0.08, green: 0.22, blue: 0.68, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("claude") || hay.contains("anthropic") || instance.protocolType == .anthropicMessages {
            return AiBrandCardTheme(
                posterPattern: .editorialMonogram,
                monogram: "CLD",
                symbolName: "sparkles.rectangle.stack.fill",
                colorStart: UIColor(red: 0.88, green: 0.42, blue: 0.24, alpha: 1.0),
                colorEnd: UIColor(red: 0.68, green: 0.26, blue: 0.16, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("gemini") || hay.contains("google") || instance.protocolType == .geminiGenerateContent {
            return AiBrandCardTheme(
                posterPattern: .orbit,
                monogram: "GMN",
                symbolName: "sparkle",
                colorStart: UIColor(red: 0.22, green: 0.44, blue: 0.96, alpha: 1.0),
                colorEnd: UIColor(red: 0.48, green: 0.28, blue: 0.92, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("openrouter") {
            return AiBrandCardTheme(
                posterPattern: .pebbles,
                monogram: "OR",
                symbolName: "point.3.connected.trianglepath.dotted",
                colorStart: UIColor(red: 0.52, green: 0.32, blue: 0.94, alpha: 1.0),
                colorEnd: UIColor(red: 0.34, green: 0.18, blue: 0.74, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("copilot") || hay.contains("github") {
            return AiBrandCardTheme(
                posterPattern: .swissGrid,
                monogram: "GH",
                symbolName: "chevron.left.forwardslash.chevron.right",
                colorStart: UIColor(red: 0.16, green: 0.20, blue: 0.28, alpha: 1.0),
                colorEnd: UIColor(red: 0.07, green: 0.09, blue: 0.14, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("kimi") || hay.contains("moonshot") {
            return AiBrandCardTheme(
                posterPattern: .folds,
                monogram: "KIMI",
                symbolName: "moon.stars.fill",
                colorStart: UIColor(red: 0.46, green: 0.16, blue: 0.44, alpha: 1.0),
                colorEnd: UIColor(red: 0.24, green: 0.08, blue: 0.28, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("qwen") || hay.contains("dashscope") || hay.contains("通义") || hay.contains("ali") {
            return AiBrandCardTheme(
                posterPattern: .burst,
                monogram: "QWEN",
                symbolName: "bolt.shield.fill",
                colorStart: UIColor(red: 0.94, green: 0.66, blue: 0.12, alpha: 1.0),
                colorEnd: UIColor(red: 0.78, green: 0.42, blue: 0.08, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("silicon") || hay.contains("硅基") {
            return AiBrandCardTheme(
                posterPattern: .arches,
                monogram: "SF",
                symbolName: "cpu.fill",
                colorStart: UIColor(red: 0.22, green: 0.52, blue: 0.94, alpha: 1.0),
                colorEnd: UIColor(red: 0.14, green: 0.32, blue: 0.76, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("zhipu") || hay.contains("glm") || hay.contains("智谱") || hay.contains("bigmodel") {
            return AiBrandCardTheme(
                posterPattern: .gingham,
                monogram: "GLM",
                symbolName: "cube.transparent.fill",
                colorStart: UIColor(red: 0.76, green: 0.20, blue: 0.24, alpha: 1.0),
                colorEnd: UIColor(red: 0.54, green: 0.12, blue: 0.16, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("groq") {
            return AiBrandCardTheme(
                posterPattern: .studioCircles,
                monogram: "GROQ",
                symbolName: "hare.fill",
                colorStart: UIColor(red: 0.94, green: 0.40, blue: 0.32, alpha: 1.0),
                colorEnd: UIColor(red: 0.74, green: 0.20, blue: 0.22, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if hay.contains("xai") || hay.contains("grok") {
            return AiBrandCardTheme(
                posterPattern: .swissGrid,
                monogram: "XAI",
                symbolName: "bolt.horizontal.fill",
                colorStart: UIColor(red: 0.20, green: 0.22, blue: 0.26, alpha: 1.0),
                colorEnd: UIColor(red: 0.08, green: 0.09, blue: 0.12, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        if instance.authMode == .localNoAuth || hay.contains("ollama") || hay.contains("lmstudio") || hay.contains("127.0.0.1") || hay.contains("localhost") {
            return AiBrandCardTheme(
                posterPattern: .arches,
                monogram: "LOC",
                symbolName: "desktopcomputer",
                colorStart: UIColor(red: 0.14, green: 0.68, blue: 0.52, alpha: 1.0),
                colorEnd: UIColor(red: 0.08, green: 0.46, blue: 0.38, alpha: 1.0),
                shortAuthTag: "本地"
            )
        }
        if hay.contains("openai") || hay.contains("codex") || hay.contains("chatgpt") {
            return AiBrandCardTheme(
                posterPattern: .waves,
                monogram: "OAI",
                symbolName: "sparkles",
                colorStart: UIColor(red: 0.06, green: 0.56, blue: 0.42, alpha: 1.0),
                colorEnd: UIColor(red: 0.02, green: 0.34, blue: 0.26, alpha: 1.0),
                shortAuthTag: authTag
            )
        }
        let cleaned = instance.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let monogram = cleaned.isEmpty ? "AI" : String(cleaned.prefix(3)).uppercased()
        return AiBrandCardTheme(
            posterPattern: .orbit,
            monogram: monogram,
            symbolName: "network",
            colorStart: UIColor(red: 0.28, green: 0.40, blue: 0.90, alpha: 1.0),
            colorEnd: UIColor(red: 0.18, green: 0.24, blue: 0.66, alpha: 1.0),
            shortAuthTag: authTag
        )
    }
}

// MARK: - Drag-and-Drop Custom Priority Reorder Sheet for AI Accounts & APIs

private final class AiInstanceReorderSheetViewController: UIViewController, UITableViewDataSource, UITableViewDelegate {
    private var instances: [AiProviderInstance]
    private var activeId: String
    private let credentialStatusProvider: (AiProviderInstance) -> (text: String, ready: Bool)
    private let onCommitOrderAndActive: ([AiProviderInstance], String) -> Void

    private let headerBar = UIView()
    private let subtitleBanner = UIView()
    private let tableView = UITableView(frame: .zero, style: .insetGrouped)

    init(
        instances: [AiProviderInstance],
        activeId: String,
        credentialStatusProvider: @escaping (AiProviderInstance) -> (text: String, ready: Bool),
        onCommitOrderAndActive: @escaping ([AiProviderInstance], String) -> Void
    ) {
        self.instances = instances
        self.activeId = activeId
        self.credentialStatusProvider = credentialStatusProvider
        self.onCommitOrderAndActive = onCommitOrderAndActive
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = MarcoColors.canvasBackground
        view.accessibilityIdentifier = "marco.ai.wallet.reorder_sheet"

        headerBar.translatesAutoresizingMaskIntoConstraints = false
        headerBar.backgroundColor = MarcoColors.cardSurface
        view.addSubview(headerBar)

        let titleLbl = UILabel()
        titleLbl.translatesAutoresizingMaskIntoConstraints = false
        titleLbl.text = "自定义账号与 API 顺位"
        titleLbl.font = UIFont.systemFont(ofSize: 16.5, weight: .bold)
        titleLbl.textColor = MarcoColors.primaryText
        headerBar.addSubview(titleLbl)

        let promoteTopBtn = UIButton(type: .system)
        promoteTopBtn.translatesAutoresizingMaskIntoConstraints = false
        promoteTopBtn.setTitle("首卡设为主力", for: .normal)
        promoteTopBtn.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        promoteTopBtn.setTitleColor(MarcoColors.accentTint, for: .normal)
        promoteTopBtn.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.12)
        promoteTopBtn.applyContinuousCorners(13, clipsToBounds: true)
        promoteTopBtn.contentEdgeInsets = UIEdgeInsets(top: 5, left: 10, bottom: 5, right: 10)
        promoteTopBtn.addTarget(self, action: #selector(promoteFirstAsPrimaryTapped), for: .touchUpInside)
        headerBar.addSubview(promoteTopBtn)

        let doneBtn = UIButton(type: .system)
        doneBtn.translatesAutoresizingMaskIntoConstraints = false
        doneBtn.setTitle("完成", for: .normal)
        doneBtn.titleLabel?.font = UIFont.systemFont(ofSize: 15, weight: .bold)
        doneBtn.setTitleColor(MarcoColors.accentTint, for: .normal)
        doneBtn.addTarget(self, action: #selector(doneTapped), for: .touchUpInside)
        headerBar.addSubview(doneBtn)

        let hairline = UIView()
        hairline.translatesAutoresizingMaskIntoConstraints = false
        hairline.backgroundColor = MarcoColors.hairlineBorder
        headerBar.addSubview(hairline)

        subtitleBanner.translatesAutoresizingMaskIntoConstraints = false
        subtitleBanner.backgroundColor = MarcoColors.cardSurface
        subtitleBanner.applyContinuousCorners(14, clipsToBounds: true)
        subtitleBanner.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        view.addSubview(subtitleBanner)

        let tipIcon = UIImageView(image: MarcoSymbols.image(
            "arrow.up.arrow.down.circle.fill",
            pointSize: 16,
            weight: .semibold,
            hierarchicalColor: MarcoColors.accentTint
        ))
        tipIcon.translatesAutoresizingMaskIntoConstraints = false
        tipIcon.contentMode = .scaleAspectFit
        subtitleBanner.addSubview(tipIcon)

        let tipLbl = UILabel()
        tipLbl.translatesAutoresizingMaskIntoConstraints = false
        tipLbl.text = "按住右侧手柄拖拽调整卡包顺序；当主力账号限流或异常时，将按 #1 → #2 → #3 顺位自动容灾切换。"
        tipLbl.font = UIFont.systemFont(ofSize: 12, weight: .medium)
        tipLbl.textColor = MarcoColors.secondaryText
        tipLbl.numberOfLines = 2
        subtitleBanner.addSubview(tipLbl)

        tableView.translatesAutoresizingMaskIntoConstraints = false
        tableView.backgroundColor = .clear
        tableView.dataSource = self
        tableView.delegate = self
        tableView.rowHeight = 68
        tableView.isEditing = true
        tableView.allowsSelectionDuringEditing = true
        view.addSubview(tableView)

        let px = 1.0 / max(UIScreen.main.scale, 1.0)
        NSLayoutConstraint.activate([
            headerBar.topAnchor.constraint(equalTo: view.topAnchor),
            headerBar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            headerBar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            headerBar.heightAnchor.constraint(equalToConstant: 56),

            titleLbl.leadingAnchor.constraint(equalTo: headerBar.leadingAnchor, constant: 18),
            titleLbl.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            doneBtn.trailingAnchor.constraint(equalTo: headerBar.trailingAnchor, constant: -18),
            doneBtn.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            promoteTopBtn.trailingAnchor.constraint(equalTo: doneBtn.leadingAnchor, constant: -12),
            promoteTopBtn.centerYAnchor.constraint(equalTo: headerBar.centerYAnchor),

            hairline.leadingAnchor.constraint(equalTo: headerBar.leadingAnchor),
            hairline.trailingAnchor.constraint(equalTo: headerBar.trailingAnchor),
            hairline.bottomAnchor.constraint(equalTo: headerBar.bottomAnchor),
            hairline.heightAnchor.constraint(equalToConstant: px),

            subtitleBanner.topAnchor.constraint(equalTo: headerBar.bottomAnchor, constant: 12),
            subtitleBanner.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 16),
            subtitleBanner.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -16),

            tipIcon.leadingAnchor.constraint(equalTo: subtitleBanner.leadingAnchor, constant: 12),
            tipIcon.centerYAnchor.constraint(equalTo: subtitleBanner.centerYAnchor),
            tipIcon.widthAnchor.constraint(equalToConstant: 18),
            tipIcon.heightAnchor.constraint(equalToConstant: 18),

            tipLbl.topAnchor.constraint(equalTo: subtitleBanner.topAnchor, constant: 10),
            tipLbl.bottomAnchor.constraint(equalTo: subtitleBanner.bottomAnchor, constant: -10),
            tipLbl.leadingAnchor.constraint(equalTo: tipIcon.trailingAnchor, constant: 8),
            tipLbl.trailingAnchor.constraint(equalTo: subtitleBanner.trailingAnchor, constant: -12),

            tableView.topAnchor.constraint(equalTo: subtitleBanner.bottomAnchor, constant: 4),
            tableView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            tableView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            tableView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
    }

    @objc private func promoteFirstAsPrimaryTapped() {
        guard let first = instances.first(where: \.isEnabled) ?? instances.first else { return }
        MarcoHaptics.selection()
        activeId = first.id
        onCommitOrderAndActive(instances, activeId)
        tableView.reloadData()
    }

    @objc private func doneTapped() {
        onCommitOrderAndActive(instances, activeId)
        dismiss(animated: true)
    }

    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        instances.count
    }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
        cell.backgroundColor = MarcoColors.cardSurface
        cell.showsReorderControl = true
        cell.selectionStyle = .none

        let inst = instances[indexPath.row]
        let isPrimary = (inst.id == activeId)
        let theme = AiBrandCardTheme.resolve(for: inst)
        let credInfo = credentialStatusProvider(inst)

        let rankPill = UILabel()
        rankPill.translatesAutoresizingMaskIntoConstraints = false
        rankPill.text = "#\(indexPath.row + 1)"
        rankPill.font = UIFont.monospacedDigitSystemFont(ofSize: 12, weight: .bold)
        rankPill.textAlignment = .center
        rankPill.textColor = isPrimary ? UIColor.white : MarcoColors.secondaryText
        rankPill.backgroundColor = isPrimary ? MarcoColors.accentTint : MarcoColors.subtleFill
        rankPill.applyContinuousCorners(9, clipsToBounds: true)

        let badge = MarcoGradientSquircleView(cornerRadius: 10, iconSize: 17)
        badge.translatesAutoresizingMaskIntoConstraints = false
        badge.configure(
            colorStart: theme.colorStart,
            colorEnd: theme.colorEnd,
            image: MarcoSymbols.image(theme.symbolName, pointSize: 16, weight: .semibold, hierarchicalColor: .white)
        )
        badge.alpha = inst.isEnabled ? 1.0 : 0.45

        let titleStack = UIStackView()
        titleStack.translatesAutoresizingMaskIntoConstraints = false
        titleStack.axis = .vertical
        titleStack.spacing = 2

        let nameLbl = UILabel()
        nameLbl.text = inst.name.isEmpty ? "AI 账号" : inst.name
        nameLbl.font = UIFont.systemFont(ofSize: 14.5, weight: .bold)
        nameLbl.textColor = inst.isEnabled ? MarcoColors.primaryText : MarcoColors.tertiaryText

        let modelText = inst.model.isEmpty ? theme.shortAuthTag : inst.model
        let stateSuffix = inst.isEnabled ? credInfo.text : "已停用"
        let subLbl = UILabel()
        subLbl.text = "\(modelText) · \(stateSuffix)"
        subLbl.font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
        subLbl.textColor = (!inst.isEnabled || !credInfo.ready) ? MarcoColors.tertiaryText : MarcoColors.secondaryText
        subLbl.lineBreakMode = .byTruncatingMiddle

        titleStack.addArrangedSubview(nameLbl)
        titleStack.addArrangedSubview(subLbl)

        let starBtn = UIButton(type: .system)
        starBtn.translatesAutoresizingMaskIntoConstraints = false
        let starTitle = isPrimary ? "★ 主力" : "设主力"
        starBtn.setTitle(starTitle, for: .normal)
        starBtn.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .bold)
        if isPrimary {
            starBtn.setTitleColor(UIColor(red: 0.72, green: 0.48, blue: 0.04, alpha: 1.0), for: .normal)
            starBtn.backgroundColor = UIColor(red: 0.98, green: 0.78, blue: 0.20, alpha: 0.22)
        } else {
            starBtn.setTitleColor(MarcoColors.secondaryText, for: .normal)
            starBtn.backgroundColor = MarcoColors.subtleFill
        }
        starBtn.applyContinuousCorners(11, clipsToBounds: true)
        starBtn.contentEdgeInsets = UIEdgeInsets(top: 5, left: 9, bottom: 5, right: 9)
        starBtn.setContentHuggingPriority(.required, for: .horizontal)
        starBtn.setContentCompressionResistancePriority(.required, for: .horizontal)
        starBtn.addAction(UIAction { [weak self] _ in
            guard let self = self else { return }
            MarcoHaptics.selection()
            self.activeId = inst.id
            self.onCommitOrderAndActive(self.instances, self.activeId)
            self.tableView.reloadData()
        }, for: .touchUpInside)

        cell.contentView.addSubview(rankPill)
        cell.contentView.addSubview(badge)
        cell.contentView.addSubview(titleStack)
        cell.contentView.addSubview(starBtn)

        NSLayoutConstraint.activate([
            rankPill.leadingAnchor.constraint(equalTo: cell.contentView.leadingAnchor, constant: 12),
            rankPill.centerYAnchor.constraint(equalTo: cell.contentView.centerYAnchor),
            rankPill.widthAnchor.constraint(equalToConstant: 30),
            rankPill.heightAnchor.constraint(equalToConstant: 22),

            badge.leadingAnchor.constraint(equalTo: rankPill.trailingAnchor, constant: 9),
            badge.centerYAnchor.constraint(equalTo: cell.contentView.centerYAnchor),
            badge.widthAnchor.constraint(equalToConstant: 34),
            badge.heightAnchor.constraint(equalToConstant: 34),

            titleStack.leadingAnchor.constraint(equalTo: badge.trailingAnchor, constant: 10),
            titleStack.centerYAnchor.constraint(equalTo: cell.contentView.centerYAnchor),
            titleStack.trailingAnchor.constraint(lessThanOrEqualTo: starBtn.leadingAnchor, constant: -8),

            starBtn.trailingAnchor.constraint(equalTo: cell.contentView.trailingAnchor, constant: -10),
            starBtn.centerYAnchor.constraint(equalTo: cell.contentView.centerYAnchor),
        ])
        return cell
    }

    func tableView(_ tableView: UITableView, editingStyleForRowAt indexPath: IndexPath) -> UITableViewCell.EditingStyle {
        .none
    }

    func tableView(_ tableView: UITableView, shouldIndentWhileEditingRowAt indexPath: IndexPath) -> Bool {
        false
    }

    func tableView(_ tableView: UITableView, canMoveRowAt indexPath: IndexPath) -> Bool {
        instances.count > 1
    }

    func tableView(_ tableView: UITableView, moveRowAt sourceIndexPath: IndexPath, to destinationIndexPath: IndexPath) {
        guard sourceIndexPath.row != destinationIndexPath.row,
              instances.indices.contains(sourceIndexPath.row),
              destinationIndexPath.row >= 0 && destinationIndexPath.row < instances.count
        else { return }
        let moved = instances.remove(at: sourceIndexPath.row)
        instances.insert(moved, at: destinationIndexPath.row)
        MarcoHaptics.selection()
        onCommitOrderAndActive(instances, activeId)
        DispatchQueue.main.async { [weak self] in
            self?.tableView.reloadData()
        }
    }
}

// MARK: - Lifted AI Wallet Card Visual Bento Detail View (Zero Dense Prose)

private final class AiInstanceExpandedBentoView: UIView {
    struct Actions {
        let onTapCredential: (UIView) -> Void
        let onTapRefreshQuota: () -> Void
        let onTapEditModelsAndEndpoint: () -> Void
        let onTapSwitchPreset: (UIView) -> Void
        let onToggleAppendV1: (Bool) -> Void
        let onTapMoveUp: () -> Void
        let onTapMoveDown: () -> Void
        let onTapOpenReorderSheet: () -> Void
        let onToggleEnabled: (Bool) -> Void
        let onTapCustomUserAgent: () -> Void
        let onTapClearOrDelete: (UIView) -> Void
    }

    private let rootStack = UIStackView()

    func configure(
        instance: AiProviderInstance,
        rankIndex: Int,
        totalCount: Int,
        isPrimary: Bool,
        credentialText: String,
        isCredentialReady: Bool,
        quotaSnapshot: AiSubscriptionQuotaSnapshot?,
        isFetchingQuota: Bool,
        quotaError: String?,
        diagnosticNote: String?,
        isBusyTestingOrFetching: Bool,
        actions: Actions
    ) {
        if rootStack.superview == nil {
            rootStack.translatesAutoresizingMaskIntoConstraints = false
            rootStack.axis = .vertical
            rootStack.spacing = 12
            addSubview(rootStack)
            NSLayoutConstraint.activate([
                rootStack.topAnchor.constraint(equalTo: topAnchor),
                rootStack.leadingAnchor.constraint(equalTo: leadingAnchor),
                rootStack.trailingAnchor.constraint(equalTo: trailingAnchor),
                rootStack.bottomAnchor.constraint(equalTo: bottomAnchor),
            ])
        }

        for sub in rootStack.arrangedSubviews {
            rootStack.removeArrangedSubview(sub)
            sub.removeFromSuperview()
        }

        let theme = AiBrandCardTheme.resolve(for: instance)

        // Optional live test / model fetch diagnostic capsule
        if let note = diagnosticNote, !note.isEmpty {
            rootStack.addArrangedSubview(makeDiagnosticCapsule(text: note, isBusy: isBusyTestingOrFetching))
        }

        // Bento 1: Keychain Credential & Live Subscription Quota
        rootStack.addArrangedSubview(
            makeCredentialAndQuotaCard(
                instance: instance,
                theme: theme,
                credentialText: credentialText,
                isCredentialReady: isCredentialReady,
                quotaSnapshot: quotaSnapshot,
                isFetchingQuota: isFetchingQuota,
                quotaError: quotaError,
                actions: actions
            )
        )

        // Bento 2: Dual-Model Visual Tiles + Gateway Endpoint Chips
        rootStack.addArrangedSubview(
            makeModelAndEndpointBentoCard(
                instance: instance,
                actions: actions
            )
        )

        // Bento 3: Custom Priority Order, Failover Switch & Lifecycle Strip
        rootStack.addArrangedSubview(
            makePriorityAndLifecycleCard(
                instance: instance,
                rankIndex: rankIndex,
                totalCount: totalCount,
                isPrimary: isPrimary,
                actions: actions
            )
        )
    }

    private func makeBentoShell() -> UIView {
        let card = UIView()
        card.translatesAutoresizingMaskIntoConstraints = false
        card.backgroundColor = MarcoColors.cardSurface
        card.applyContinuousCorners(18, clipsToBounds: true)
        card.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        return card
    }

    private func makeDiagnosticCapsule(text: String, isBusy: Bool) -> UIView {
        let pill = UIView()
        pill.translatesAutoresizingMaskIntoConstraints = false
        pill.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.11)
        pill.applyContinuousCorners(14, clipsToBounds: true)

        let hStack = UIStackView()
        hStack.translatesAutoresizingMaskIntoConstraints = false
        hStack.axis = .horizontal
        hStack.alignment = .center
        hStack.spacing = 8
        pill.addSubview(hStack)

        if isBusy {
            let spinner = UIActivityIndicatorView(style: .medium)
            spinner.transform = CGAffineTransform(scaleX: 0.82, y: 0.82)
            spinner.startAnimating()
            hStack.addArrangedSubview(spinner)
        } else {
            let icon = UIImageView(image: MarcoSymbols.image(
                "waveform.badge.magnifyingglass",
                pointSize: 13.5,
                weight: .semibold,
                hierarchicalColor: MarcoColors.accentTint
            ))
            icon.contentMode = .scaleAspectFit
            icon.setContentHuggingPriority(.required, for: .horizontal)
            hStack.addArrangedSubview(icon)
        }

        let lbl = UILabel()
        lbl.text = text
        lbl.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        lbl.textColor = MarcoColors.primaryText
        lbl.numberOfLines = 2
        hStack.addArrangedSubview(lbl)

        NSLayoutConstraint.activate([
            hStack.topAnchor.constraint(equalTo: pill.topAnchor, constant: 9),
            hStack.bottomAnchor.constraint(equalTo: pill.bottomAnchor, constant: -9),
            hStack.leadingAnchor.constraint(equalTo: pill.leadingAnchor, constant: 12),
            hStack.trailingAnchor.constraint(equalTo: pill.trailingAnchor, constant: -12),
        ])
        return pill
    }

    private func makeCredentialAndQuotaCard(
        instance: AiProviderInstance,
        theme: AiBrandCardTheme,
        credentialText: String,
        isCredentialReady: Bool,
        quotaSnapshot: AiSubscriptionQuotaSnapshot?,
        isFetchingQuota: Bool,
        quotaError: String?,
        actions: Actions
    ) -> UIView {
        let card = makeBentoShell()
        let vStack = UIStackView()
        vStack.translatesAutoresizingMaskIntoConstraints = false
        vStack.axis = .vertical
        vStack.spacing = 10
        card.addSubview(vStack)

        let topRow = UIStackView()
        topRow.axis = .horizontal
        topRow.alignment = .center
        topRow.spacing = 10

        let squircle = MarcoGradientSquircleView(cornerRadius: 11, iconSize: 17)
        squircle.translatesAutoresizingMaskIntoConstraints = false
        squircle.configure(
            colorStart: theme.colorStart,
            colorEnd: theme.colorEnd,
            image: MarcoSymbols.image(theme.symbolName, pointSize: 16, weight: .semibold, hierarchicalColor: .white)
        )
        squircle.widthAnchor.constraint(equalToConstant: 36).isActive = true
        squircle.heightAnchor.constraint(equalToConstant: 36).isActive = true

        let titleCol = UIStackView()
        titleCol.axis = .vertical
        titleCol.spacing = 2

        let modeLbl = UILabel()
        modeLbl.text = instance.authMode.displayLabelZh
        modeLbl.font = UIFont.systemFont(ofSize: 13.5, weight: .bold)
        modeLbl.textColor = MarcoColors.primaryText

        let credLbl = UILabel()
        credLbl.text = credentialText
        credLbl.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        credLbl.textColor = isCredentialReady ? MarcoColors.success : UIColor.systemOrange

        titleCol.addArrangedSubview(modeLbl)
        titleCol.addArrangedSubview(credLbl)

        let credActionBtn = UIButton(type: .system)
        let credBtnTitle: String = {
            if instance.authMode == .localNoAuth { return "免密直连" }
            if instance.authMode.isOAuthMode { return isCredentialReady ? "管理授权" : "立即登录" }
            return isCredentialReady ? "更新密钥" : "填写密钥"
        }()
        credActionBtn.setTitle(credBtnTitle, for: .normal)
        credActionBtn.titleLabel?.font = UIFont.systemFont(ofSize: 12, weight: .bold)
        credActionBtn.setTitleColor(isCredentialReady ? MarcoColors.accentTint : UIColor.white, for: .normal)
        credActionBtn.backgroundColor = isCredentialReady
            ? MarcoColors.accentTint.withAlphaComponent(0.13)
            : MarcoColors.accentTint
        credActionBtn.applyContinuousCorners(12, clipsToBounds: true)
        credActionBtn.contentEdgeInsets = UIEdgeInsets(top: 6, left: 11, bottom: 6, right: 11)
        credActionBtn.setContentHuggingPriority(.required, for: .horizontal)
        credActionBtn.addAction(UIAction { [weak credActionBtn] _ in
            guard let anchor = credActionBtn else { return }
            actions.onTapCredential(anchor)
        }, for: .touchUpInside)

        topRow.addArrangedSubview(squircle)
        topRow.addArrangedSubview(titleCol)
        topRow.addArrangedSubview(credActionBtn)
        vStack.addArrangedSubview(topRow)

        if let snap = quotaSnapshot {
            if let primary = snap.primaryWindow {
                vStack.addArrangedSubview(makeQuotaBar(primary))
            }
            if let secondary = snap.secondaryWindow {
                vStack.addArrangedSubview(makeQuotaBar(secondary))
            }
            if let credits = snap.creditsSummary, !credits.isEmpty {
                vStack.addArrangedSubview(makeCompactChipBanner(symbol: "creditcard.fill", text: credits, actionTitle: isFetchingQuota ? "同步中" : "刷新", onAction: actions.onTapRefreshQuota))
            } else {
                let df = DateFormatter()
                df.locale = Locale(identifier: "en_US_POSIX")
                df.dateFormat = "HH:mm"
                let stamp = df.string(from: Date(timeIntervalSince1970: TimeInterval(snap.fetchedAtUnix)))
                vStack.addArrangedSubview(makeCompactChipBanner(symbol: "chart.pie.fill", text: "\(snap.statusNote) · \(stamp)", actionTitle: isFetchingQuota ? "同步中" : "刷新", onAction: actions.onTapRefreshQuota))
            }
        } else if isCredentialReady && instance.authMode != .localNoAuth {
            let statusMsg: String
            if isFetchingQuota {
                statusMsg = "正在查询实时额度与余额…"
            } else if let err = quotaError, !err.isEmpty {
                statusMsg = err
            } else {
                statusMsg = "密钥已隔离存入系统 Keychain · 可查询实时额度"
            }
            vStack.addArrangedSubview(makeCompactChipBanner(symbol: "lock.shield.fill", text: statusMsg, actionTitle: isFetchingQuota ? "查询中" : "查额度", onAction: actions.onTapRefreshQuota))
        }

        NSLayoutConstraint.activate([
            vStack.topAnchor.constraint(equalTo: card.topAnchor, constant: 13),
            vStack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -13),
            vStack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 13),
            vStack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -13),
        ])
        return card
    }

    private func makeQuotaBar(_ window: AiSubscriptionQuotaWindow) -> UIView {
        let wrap = UIView()
        let lbl = UILabel()
        lbl.text = window.label
        lbl.font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
        lbl.textColor = MarcoColors.secondaryText

        let ratio = CGFloat(min(1.0, max(0.0, window.remainingPercent / 100.0)))
        let barColor: UIColor = window.remainingPercent <= 15 ? .systemRed : (window.remainingPercent <= 35 ? .systemOrange : MarcoColors.success)

        let valLbl = UILabel()
        valLbl.text = window.detailText.isEmpty ? "余 \(Int(window.remainingPercent.rounded()))%" : window.detailText
        valLbl.font = UIFont.monospacedDigitSystemFont(ofSize: 11.5, weight: .bold)
        valLbl.textColor = barColor
        valLbl.textAlignment = .right

        let head = UIStackView(arrangedSubviews: [lbl, valLbl])
        head.translatesAutoresizingMaskIntoConstraints = false
        head.axis = .horizontal
        head.spacing = 6

        let track = UIView()
        track.translatesAutoresizingMaskIntoConstraints = false
        track.backgroundColor = MarcoColors.subtleFill
        track.applyContinuousCorners(3.5, clipsToBounds: true)

        let fill = UIView()
        fill.translatesAutoresizingMaskIntoConstraints = false
        fill.backgroundColor = barColor
        fill.applyContinuousCorners(3.5, clipsToBounds: true)
        track.addSubview(fill)

        wrap.addSubview(head)
        wrap.addSubview(track)
        NSLayoutConstraint.activate([
            head.topAnchor.constraint(equalTo: wrap.topAnchor),
            head.leadingAnchor.constraint(equalTo: wrap.leadingAnchor),
            head.trailingAnchor.constraint(equalTo: wrap.trailingAnchor),
            track.topAnchor.constraint(equalTo: head.bottomAnchor, constant: 4),
            track.leadingAnchor.constraint(equalTo: wrap.leadingAnchor),
            track.trailingAnchor.constraint(equalTo: wrap.trailingAnchor),
            track.heightAnchor.constraint(equalToConstant: 6.5),
            track.bottomAnchor.constraint(equalTo: wrap.bottomAnchor),
            fill.topAnchor.constraint(equalTo: track.topAnchor),
            fill.leadingAnchor.constraint(equalTo: track.leadingAnchor),
            fill.bottomAnchor.constraint(equalTo: track.bottomAnchor),
            fill.widthAnchor.constraint(equalTo: track.widthAnchor, multiplier: max(0.03, ratio)),
        ])
        return wrap
    }

    private func makeCompactChipBanner(symbol: String, text: String, actionTitle: String, onAction: @escaping () -> Void) -> UIView {
        let box = UIView()
        box.translatesAutoresizingMaskIntoConstraints = false
        box.backgroundColor = MarcoColors.subtleFill
        box.applyContinuousCorners(11, clipsToBounds: true)

        let row = UIStackView()
        row.translatesAutoresizingMaskIntoConstraints = false
        row.axis = .horizontal
        row.alignment = .center
        row.spacing = 7
        box.addSubview(row)

        let iv = UIImageView(image: MarcoSymbols.image(symbol, pointSize: 12, weight: .semibold, hierarchicalColor: MarcoColors.accentTint))
        iv.contentMode = .scaleAspectFit
        iv.setContentHuggingPriority(.required, for: .horizontal)

        let lbl = UILabel()
        lbl.text = text
        lbl.font = UIFont.systemFont(ofSize: 11.5, weight: .medium)
        lbl.textColor = MarcoColors.secondaryText
        lbl.numberOfLines = 2

        let btn = UIButton(type: .system)
        btn.setTitle(actionTitle, for: .normal)
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .bold)
        btn.setTitleColor(MarcoColors.accentTint, for: .normal)
        btn.setContentHuggingPriority(.required, for: .horizontal)
        btn.addAction(UIAction { _ in onAction() }, for: .touchUpInside)

        row.addArrangedSubview(iv)
        row.addArrangedSubview(lbl)
        row.addArrangedSubview(btn)
        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: box.topAnchor, constant: 7),
            row.bottomAnchor.constraint(equalTo: box.bottomAnchor, constant: -7),
            row.leadingAnchor.constraint(equalTo: box.leadingAnchor, constant: 10),
            row.trailingAnchor.constraint(equalTo: box.trailingAnchor, constant: -10),
        ])
        return box
    }

    private func makeModelAndEndpointBentoCard(
        instance: AiProviderInstance,
        actions: Actions
    ) -> UIView {
        let card = makeBentoShell()
        let vStack = UIStackView()
        vStack.translatesAutoresizingMaskIntoConstraints = false
        vStack.axis = .vertical
        vStack.spacing = 10
        card.addSubview(vStack)

        let grid = UIStackView()
        grid.axis = .horizontal
        grid.spacing = 9
        grid.distribution = .fillEqually

        let mainModelVal = instance.model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "点击设定" : instance.model
        let fastModelTrim = instance.fastModel.trimmingCharacters(in: .whitespacesAndNewlines)
        let fastModelVal = fastModelTrim.isEmpty ? "跟随主模型" : fastModelTrim

        grid.addArrangedSubview(makeMiniModelTile(
            eyebrow: "主力推理模型",
            symbol: "cpu.fill",
            value: mainModelVal,
            tint: MarcoColors.accentTint,
            onTap: actions.onTapEditModelsAndEndpoint
        ))
        grid.addArrangedSubview(makeMiniModelTile(
            eyebrow: "轻量快模型",
            symbol: "hare.fill",
            value: fastModelVal,
            tint: UIColor(red: 0.16, green: 0.68, blue: 0.54, alpha: 1.0),
            onTap: actions.onTapEditModelsAndEndpoint
        ))
        vStack.addArrangedSubview(grid)

        // Endpoint bar
        let epControl = UIControl()
        epControl.translatesAutoresizingMaskIntoConstraints = false
        epControl.backgroundColor = MarcoColors.subtleFill
        epControl.applyContinuousCorners(12, clipsToBounds: true)
        epControl.addAction(UIAction { _ in actions.onTapEditModelsAndEndpoint() }, for: .touchUpInside)

        let epRow = UIStackView()
        epRow.translatesAutoresizingMaskIntoConstraints = false
        epRow.axis = .horizontal
        epRow.alignment = .center
        epRow.spacing = 7
        epRow.isUserInteractionEnabled = false
        epControl.addSubview(epRow)

        let globe = UIImageView(image: MarcoSymbols.image("globe", pointSize: 12.5, weight: .semibold, hierarchicalColor: MarcoColors.secondaryText))
        globe.setContentHuggingPriority(.required, for: .horizontal)

        let resolvedUrl = instance.resolvedBaseUrlString()
        let urlLbl = UILabel()
        urlLbl.text = resolvedUrl.isEmpty ? "点击填写接口 Base URL" : resolvedUrl
        urlLbl.font = UIFont.monospacedSystemFont(ofSize: 11.5, weight: .medium)
        urlLbl.textColor = resolvedUrl.isEmpty ? MarcoColors.tertiaryText : MarcoColors.primaryText
        urlLbl.lineBreakMode = .byTruncatingMiddle

        let editTag = UILabel()
        editTag.text = "编辑"
        editTag.font = UIFont.systemFont(ofSize: 11.5, weight: .bold)
        editTag.textColor = MarcoColors.accentTint
        editTag.setContentHuggingPriority(.required, for: .horizontal)

        epRow.addArrangedSubview(globe)
        epRow.addArrangedSubview(urlLbl)
        epRow.addArrangedSubview(editTag)
        NSLayoutConstraint.activate([
            epRow.topAnchor.constraint(equalTo: epControl.topAnchor, constant: 9),
            epRow.bottomAnchor.constraint(equalTo: epControl.bottomAnchor, constant: -9),
            epRow.leadingAnchor.constraint(equalTo: epControl.leadingAnchor, constant: 10),
            epRow.trailingAnchor.constraint(equalTo: epControl.trailingAnchor, constant: -10),
        ])
        vStack.addArrangedSubview(epControl)

        // Protocol & Preset chip row
        let chipRow = UIStackView()
        chipRow.axis = .horizontal
        chipRow.spacing = 8
        chipRow.alignment = .center

        let presetBtn = makeSmallChipButton(
            title: "预设模板",
            symbol: "square.grid.2x2.fill",
            highlighted: false
        ) { anchor in
            actions.onTapSwitchPreset(anchor)
        }
        chipRow.addArrangedSubview(presetBtn)

        if instance.protocolType == .openaiCompatible {
            let v1Btn = makeSmallChipButton(
                title: instance.appendV1Suffix ? "/v1 自动补全 · 开" : "/v1 自动补全 · 关",
                symbol: instance.appendV1Suffix ? "checkmark.circle.fill" : "circle",
                highlighted: instance.appendV1Suffix
            ) { _ in
                actions.onToggleAppendV1(!instance.appendV1Suffix)
            }
            chipRow.addArrangedSubview(v1Btn)
        }

        let spacer = UIView()
        chipRow.addArrangedSubview(spacer)
        vStack.addArrangedSubview(chipRow)

        NSLayoutConstraint.activate([
            vStack.topAnchor.constraint(equalTo: card.topAnchor, constant: 13),
            vStack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -13),
            vStack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 13),
            vStack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -13),
        ])
        return card
    }

    private func makeMiniModelTile(
        eyebrow: String,
        symbol: String,
        value: String,
        tint: UIColor,
        onTap: @escaping () -> Void
    ) -> UIControl {
        let tile = UIControl()
        tile.translatesAutoresizingMaskIntoConstraints = false
        tile.backgroundColor = MarcoColors.subtleFill
        tile.applyContinuousCorners(13, clipsToBounds: true)
        tile.addAction(UIAction { _ in
            MarcoHaptics.selection()
            onTap()
        }, for: .touchUpInside)

        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.spacing = 5
        stack.isUserInteractionEnabled = false
        tile.addSubview(stack)

        let head = UIStackView()
        head.axis = .horizontal
        head.alignment = .center
        head.spacing = 5

        let iv = UIImageView(image: MarcoSymbols.image(symbol, pointSize: 11.5, weight: .semibold, hierarchicalColor: tint))
        iv.setContentHuggingPriority(.required, for: .horizontal)

        let eyeLbl = UILabel()
        eyeLbl.text = eyebrow
        eyeLbl.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
        eyeLbl.textColor = MarcoColors.secondaryText

        head.addArrangedSubview(iv)
        head.addArrangedSubview(eyeLbl)

        let valLbl = UILabel()
        valLbl.text = value
        valLbl.font = UIFont.monospacedSystemFont(ofSize: 12.5, weight: .bold)
        valLbl.textColor = MarcoColors.primaryText
        valLbl.numberOfLines = 1
        valLbl.lineBreakMode = .byTruncatingMiddle

        stack.addArrangedSubview(head)
        stack.addArrangedSubview(valLbl)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: tile.topAnchor, constant: 10),
            stack.bottomAnchor.constraint(equalTo: tile.bottomAnchor, constant: -10),
            stack.leadingAnchor.constraint(equalTo: tile.leadingAnchor, constant: 10),
            stack.trailingAnchor.constraint(equalTo: tile.trailingAnchor, constant: -10),
        ])
        return tile
    }

    private func makePriorityAndLifecycleCard(
        instance: AiProviderInstance,
        rankIndex: Int,
        totalCount: Int,
        isPrimary: Bool,
        actions: Actions
    ) -> UIView {
        let card = makeBentoShell()
        let vStack = UIStackView()
        vStack.translatesAutoresizingMaskIntoConstraints = false
        vStack.axis = .vertical
        vStack.spacing = 10
        card.addSubview(vStack)

        let topRow = UIStackView()
        topRow.axis = .horizontal
        topRow.alignment = .center
        topRow.spacing = 8

        let rankBadge = UILabel()
        rankBadge.text = isPrimary ? "★ 主力 · 顺位 #\(rankIndex + 1)" : "顺位 #\(rankIndex + 1) / \(totalCount)"
        rankBadge.font = UIFont.systemFont(ofSize: 13, weight: .bold)
        rankBadge.textColor = isPrimary ? MarcoColors.accentTint : MarcoColors.primaryText

        let toggleLbl = UILabel()
        toggleLbl.text = instance.isEnabled ? "参与容灾" : "已停用"
        toggleLbl.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        toggleLbl.textColor = instance.isEnabled ? MarcoColors.secondaryText : MarcoColors.tertiaryText
        toggleLbl.setContentHuggingPriority(.required, for: .horizontal)

        let sw = UISwitch()
        sw.isOn = instance.isEnabled
        sw.onTintColor = MarcoColors.accentTint
        sw.transform = CGAffineTransform(scaleX: 0.84, y: 0.84)
        sw.addAction(UIAction { [weak sw] _ in
            guard let sw = sw else { return }
            actions.onToggleEnabled(sw.isOn)
        }, for: .valueChanged)

        topRow.addArrangedSubview(rankBadge)
        topRow.addArrangedSubview(UIView())
        topRow.addArrangedSubview(toggleLbl)
        topRow.addArrangedSubview(sw)
        vStack.addArrangedSubview(topRow)

        // Ordering & maintenance pill row
        let btnRow = UIStackView()
        btnRow.axis = .horizontal
        btnRow.spacing = 7
        btnRow.distribution = .fillProportionally

        if totalCount > 1 {
            let upBtn = makeSmallChipButton(title: "上移", symbol: "arrow.up", highlighted: false) { _ in
                actions.onTapMoveUp()
            }
            upBtn.isEnabled = rankIndex > 0
            upBtn.alpha = rankIndex > 0 ? 1.0 : 0.42
            btnRow.addArrangedSubview(upBtn)

            let downBtn = makeSmallChipButton(title: "下移", symbol: "arrow.down", highlighted: false) { _ in
                actions.onTapMoveDown()
            }
            downBtn.isEnabled = rankIndex < (totalCount - 1)
            downBtn.alpha = rankIndex < (totalCount - 1) ? 1.0 : 0.42
            btnRow.addArrangedSubview(downBtn)

            let sortSheetBtn = makeSmallChipButton(title: "拖拽排序", symbol: "arrow.up.arrow.down", highlighted: true) { _ in
                actions.onTapOpenReorderSheet()
            }
            btnRow.addArrangedSubview(sortSheetBtn)
        }

        let uaTrim = instance.customUserAgent.trimmingCharacters(in: .whitespacesAndNewlines)
        let uaBtn = makeSmallChipButton(title: uaTrim.isEmpty ? "UA" : "自定义UA", symbol: "safari", highlighted: !uaTrim.isEmpty) { _ in
            actions.onTapCustomUserAgent()
        }
        btnRow.addArrangedSubview(uaBtn)

        let delBtn = makeSmallChipButton(title: totalCount > 1 ? "移除" : "清凭据", symbol: "trash", highlighted: false, destructive: true) { anchor in
            actions.onTapClearOrDelete(anchor)
        }
        btnRow.addArrangedSubview(delBtn)

        vStack.addArrangedSubview(btnRow)

        NSLayoutConstraint.activate([
            vStack.topAnchor.constraint(equalTo: card.topAnchor, constant: 12),
            vStack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -12),
            vStack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 13),
            vStack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -13),
        ])
        return card
    }

    private func makeSmallChipButton(
        title: String,
        symbol: String,
        highlighted: Bool,
        destructive: Bool = false,
        onTap: @escaping (UIView) -> Void
    ) -> UIButton {
        let btn = UIButton(type: .system)
        let fg: UIColor = destructive
            ? MarcoColors.destructive
            : (highlighted ? MarcoColors.accentTint : MarcoColors.primaryText)
        btn.setTitle(" \(title)", for: .normal)
        btn.setImage(MarcoSymbols.image(symbol, pointSize: 11, weight: .semibold, hierarchicalColor: fg), for: .normal)
        btn.tintColor = fg
        btn.setTitleColor(fg, for: .normal)
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 11.5, weight: .semibold)
        btn.backgroundColor = destructive
            ? MarcoColors.destructive.withAlphaComponent(0.10)
            : (highlighted ? MarcoColors.accentTint.withAlphaComponent(0.13) : MarcoColors.subtleFill)
        btn.applyContinuousCorners(10.5, clipsToBounds: true)
        btn.contentEdgeInsets = UIEdgeInsets(top: 6.5, left: 9, bottom: 6.5, right: 9)
        btn.addAction(UIAction { [weak btn] _ in
            guard let anchor = btn else { return }
            MarcoHaptics.selection()
            onTap(anchor)
        }, for: .touchUpInside)
        return btn
    }
}

// MARK: - AI Model & Multi-Account Wallet Card Deck View Controller

public final class AiConfigurationSubpageViewController: UIViewController, ASWebAuthenticationPresentationContextProviding {
    private struct PendingPkceContext {
        let request: AiPkceAuthorizationRequest
        let instanceId: String
        let termsConfirmed: Bool
    }

    public let store: AppStateStore
    private let onDismissed: (() -> Void)?

    private let walletDeck = MarcoWalletCardStackView()
    private let topCommandCapsule = UIView()
    private let topStatusDotHalo = UIView()
    private let topStatusDot = UIView()
    private let topEyebrowLabel = UILabel()
    private let topHeadlineLabel = UILabel()
    private let reorderPillButton = UIButton(type: .system)
    private let addPillButton = UIButton(type: .system)

    private var mountedBentoViews: [String: WeakBentoBox] = [:]
    private final class WeakBentoBox {
        weak var view: AiInstanceExpandedBentoView?
        init(_ view: AiInstanceExpandedBentoView) { self.view = view }
    }

    private var isTestingAi = false
    private var testingInstanceId: String?
    private var aiTestNotesById: [String: String] = [:]
    private var isFetchingModels = false
    private var fetchingModelsInstanceId: String?
    private var modelsNotesById: [String: String] = [:]
    private var oauthStatusNote = ""
    private var isFetchingQuota = false
    private var quotaErrorNote: String?
    private var quotaTask: Task<Void, Never>?
    private var activeAuthSession: ASWebAuthenticationSession?
    private var codexLoopbackServer: AiOAuthLoopbackCallbackServer?
    private var pendingPkceFlow: PendingPkceContext?
    private var deviceCodePollTask: Task<Void, Never>?
    private var activeDeviceFlowProvider: AiOAuthProviderKind?

    // Testing Hooks
    public var walletDeckForTesting: MarcoWalletCardStackView { walletDeck }
    public var orderedInstanceIdsForTesting: [String] { loadAllInstances().map(\.id) }

    public init(
        store: AppStateStore = .shared,
        onDismissed: (() -> Void)? = nil
    ) {
        self.store = store
        self.onDismissed = onDismissed
        super.init(nibName: nil, bundle: nil)
        self.title = "AI 模型与账号卡包"
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    deinit {
        quotaTask?.cancel()
        deviceCodePollTask?.cancel()
        activeAuthSession?.cancel()
        codexLoopbackServer?.stop()
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = MarcoColors.canvasBackground
        navigationItem.largeTitleDisplayMode = .never
        setupNavigationItems()
        setupDeckAndCommandCapsule()

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleStateOrPrivacyDidChange),
            name: .marcoPrivacyDidChange,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleStateOrPrivacyDidChange),
            name: .marcoStateDidChange,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleOAuthCallbackNotification(_:)),
            name: AppStateStore.aiOAuthCallbackNotification,
            object: nil
        )

        refreshDeckUI(animatedTransition: false)
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshDeckUI(animatedTransition: false)
        refreshQuota(force: false)
    }

    private func setupNavigationItems() {
        var rightItems: [UIBarButtonItem] = []
        if presentingViewController != nil, navigationController?.viewControllers.first === self {
            rightItems.append(UIBarButtonItem(
                title: "完成",
                style: .done,
                target: self,
                action: #selector(handleModalDoneTapped)
            ))
        }
        let densityItem = UIBarButtonItem(
            image: MarcoSymbols.image("rectangle.stack", pointSize: 15, weight: .semibold),
            style: .plain,
            target: self,
            action: #selector(cycleDeckSpacingTapped)
        )
        densityItem.accessibilityIdentifier = "marco.ai.wallet.density_button"
        densityItem.accessibilityLabel = "切换卡包叠放间距"
        rightItems.append(densityItem)
        navigationItem.rightBarButtonItems = rightItems
    }

    private func setupDeckAndCommandCapsule() {
        walletDeck.translatesAutoresizingMaskIntoConstraints = false
        walletDeck.accessibilityIdentifier = "marco.ai.wallet.deck"
        walletDeck.floatingStageHostView = view
        walletDeck.deckTopInset = 82
        walletDeck.deckBottomInset = 44
        view.addSubview(walletDeck)

        topCommandCapsule.translatesAutoresizingMaskIntoConstraints = false
        topCommandCapsule.accessibilityIdentifier = "marco.ai.wallet.command_capsule"
        topCommandCapsule.backgroundColor = MarcoColors.cardSurface.withAlphaComponent(0.94)
        topCommandCapsule.applyContinuousCorners(20, clipsToBounds: true)
        topCommandCapsule.applyHairlineBorder(color: MarcoColors.hairlineBorder)
        view.addSubview(topCommandCapsule)

        let statusTapControl = UIControl()
        statusTapControl.translatesAutoresizingMaskIntoConstraints = false
        statusTapControl.addTarget(self, action: #selector(handleTopStatusTapped), for: .touchUpInside)
        topCommandCapsule.addSubview(statusTapControl)

        topStatusDotHalo.translatesAutoresizingMaskIntoConstraints = false
        topStatusDotHalo.layer.cornerRadius = 7.5
        topStatusDotHalo.isUserInteractionEnabled = false
        statusTapControl.addSubview(topStatusDotHalo)

        topStatusDot.translatesAutoresizingMaskIntoConstraints = false
        topStatusDot.layer.cornerRadius = 3.5
        topStatusDot.isUserInteractionEnabled = false
        statusTapControl.addSubview(topStatusDot)

        let textCol = UIStackView()
        textCol.translatesAutoresizingMaskIntoConstraints = false
        textCol.axis = .vertical
        textCol.spacing = 1.5
        textCol.isUserInteractionEnabled = false
        statusTapControl.addSubview(textCol)

        topEyebrowLabel.font = UIFont.systemFont(ofSize: 10.5, weight: .semibold)
        topEyebrowLabel.textColor = MarcoColors.secondaryText
        topEyebrowLabel.numberOfLines = 1

        topHeadlineLabel.font = UIFont.systemFont(ofSize: 13.5, weight: .bold)
        topHeadlineLabel.textColor = MarcoColors.primaryText
        topHeadlineLabel.numberOfLines = 1
        topHeadlineLabel.lineBreakMode = .byTruncatingTail

        textCol.addArrangedSubview(topEyebrowLabel)
        textCol.addArrangedSubview(topHeadlineLabel)

        let actionsRow = UIStackView()
        actionsRow.translatesAutoresizingMaskIntoConstraints = false
        actionsRow.axis = .horizontal
        actionsRow.alignment = .center
        actionsRow.spacing = 7
        topCommandCapsule.addSubview(actionsRow)

        reorderPillButton.accessibilityIdentifier = "marco.ai.wallet.reorder_button"
        reorderPillButton.setTitle(" 排序", for: .normal)
        reorderPillButton.setImage(
            MarcoSymbols.image("arrow.up.arrow.down", pointSize: 11.5, weight: .bold, hierarchicalColor: MarcoColors.primaryText),
            for: .normal
        )
        reorderPillButton.tintColor = MarcoColors.primaryText
        reorderPillButton.setTitleColor(MarcoColors.primaryText, for: .normal)
        reorderPillButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .bold)
        reorderPillButton.backgroundColor = MarcoColors.subtleFill
        reorderPillButton.applyContinuousCorners(14, clipsToBounds: true)
        reorderPillButton.contentEdgeInsets = UIEdgeInsets(top: 7.5, left: 11, bottom: 7.5, right: 11)
        reorderPillButton.addTarget(self, action: #selector(presentReorderSheetTapped), for: .touchUpInside)

        addPillButton.accessibilityIdentifier = "marco.ai.wallet.add_button"
        addPillButton.setTitle(" 添加", for: .normal)
        addPillButton.setImage(
            MarcoSymbols.image("plus", pointSize: 11.5, weight: .bold, hierarchicalColor: .white),
            for: .normal
        )
        addPillButton.tintColor = .white
        addPillButton.setTitleColor(.white, for: .normal)
        addPillButton.titleLabel?.font = UIFont.systemFont(ofSize: 12.5, weight: .bold)
        addPillButton.backgroundColor = MarcoColors.accentTint
        addPillButton.applyContinuousCorners(14, clipsToBounds: true)
        addPillButton.contentEdgeInsets = UIEdgeInsets(top: 7.5, left: 12, bottom: 7.5, right: 12)
        addPillButton.addTarget(self, action: #selector(presentAddAccountTapped), for: .touchUpInside)

        actionsRow.addArrangedSubview(reorderPillButton)
        actionsRow.addArrangedSubview(addPillButton)

        NSLayoutConstraint.activate([
            walletDeck.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            walletDeck.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            walletDeck.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            walletDeck.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            topCommandCapsule.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 8),
            topCommandCapsule.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor, constant: 14),
            topCommandCapsule.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -14),
            topCommandCapsule.heightAnchor.constraint(equalToConstant: 56),

            statusTapControl.topAnchor.constraint(equalTo: topCommandCapsule.topAnchor),
            statusTapControl.bottomAnchor.constraint(equalTo: topCommandCapsule.bottomAnchor),
            statusTapControl.leadingAnchor.constraint(equalTo: topCommandCapsule.leadingAnchor, constant: 12),
            statusTapControl.trailingAnchor.constraint(lessThanOrEqualTo: actionsRow.leadingAnchor, constant: -8),

            topStatusDotHalo.leadingAnchor.constraint(equalTo: statusTapControl.leadingAnchor),
            topStatusDotHalo.centerYAnchor.constraint(equalTo: statusTapControl.centerYAnchor),
            topStatusDotHalo.widthAnchor.constraint(equalToConstant: 15),
            topStatusDotHalo.heightAnchor.constraint(equalToConstant: 15),

            topStatusDot.centerXAnchor.constraint(equalTo: topStatusDotHalo.centerXAnchor),
            topStatusDot.centerYAnchor.constraint(equalTo: topStatusDotHalo.centerYAnchor),
            topStatusDot.widthAnchor.constraint(equalToConstant: 7),
            topStatusDot.heightAnchor.constraint(equalToConstant: 7),

            textCol.leadingAnchor.constraint(equalTo: topStatusDotHalo.trailingAnchor, constant: 9),
            textCol.trailingAnchor.constraint(equalTo: statusTapControl.trailingAnchor),
            textCol.centerYAnchor.constraint(equalTo: statusTapControl.centerYAnchor),

            actionsRow.trailingAnchor.constraint(equalTo: topCommandCapsule.trailingAnchor, constant: -10),
            actionsRow.centerYAnchor.constraint(equalTo: topCommandCapsule.centerYAnchor),
        ])
    }

    @objc private func handleModalDoneTapped() {
        walletDeck.putBackLiftedCard(animated: false)
        let cb = onDismissed
        dismiss(animated: true) {
            cb?()
        }
    }

    @objc private func cycleDeckSpacingTapped() {
        MarcoHaptics.selection()
        let nextMode: MarcoDeckSpacingMode
        switch walletDeck.currentSpacingMode {
        case .tightDeck: nextMode = .fannedStack
        case .fannedStack: nextMode = .spacedGallery
        case .spacedGallery, .scattered: nextMode = .tightDeck
        }
        walletDeck.setSpacingMode(nextMode, animated: true, showHud: true)
    }

    @objc private func handleTopStatusTapped() {
        if !store.isAiLabUnlocked {
            promptPasscodeUnlock()
            return
        }
        if activeDeviceFlowProvider != nil {
            cancelActiveDeviceCodePoll(showNotice: true)
            return
        }
        let active = resolvedActiveInstance()
        _ = walletDeck.liftCard(withId: active.id, animated: true)
    }

    @objc private func presentReorderSheetTapped() {
        guard store.isAiLabUnlocked else {
            promptPasscodeUnlock()
            return
        }
        walletDeck.putBackLiftedCard(animated: false)
        let instances = ensurePersistedInstances()
        let active = resolvedActiveInstance(from: instances)
        let sheet = AiInstanceReorderSheetViewController(
            instances: instances,
            activeId: active.id,
            credentialStatusProvider: { [weak self] inst in
                guard let self = self else { return ("", false) }
                return (self.credentialSummary(for: inst), self.isInstanceCredentialReady(inst))
            },
            onCommitOrderAndActive: { [weak self] nextOrder, nextActiveId in
                self?.commitCustomOrder(nextOrder, activeId: nextActiveId)
            }
        )
        MarcoModalPresenter.present(
            sheet,
            from: self,
            options: MarcoModalOptions(
                detents: [.medium, .large],
                preferredFormSheetSize: CGSize(width: 500, height: 560),
                wrapInNavigationController: false
            )
        )
    }

    @objc private func presentAddAccountTapped() {
        guard store.isAiLabUnlocked else {
            promptPasscodeUnlock()
            return
        }
        walletDeck.putBackLiftedCard(animated: false)
        presentAddInstanceSheet(sourceView: addPillButton)
    }

    @objc private func handleStateOrPrivacyDidChange() {
        guard isViewLoaded else { return }
        refreshDeckUI(animatedTransition: false)
    }

    // MARK: - Wallet Deck Rendering & Live Bento Refresh

    private func isInstanceCredentialReady(_ instance: AiProviderInstance) -> Bool {
        instance.authMode == .localNoAuth || store.aiService.hasUsableCredentials(for: instance)
    }

    private func credentialSummary(for instance: AiProviderInstance) -> String {
        if instance.authMode == .localNoAuth || AiService.isLoopbackBaseUrl(instance.baseUrl) {
            return "本地免密钥"
        }
        if instance.authMode.isOAuthMode {
            if let bundle = store.storage.aiOAuthTokenBundle(forInstanceId: instance.id), bundle.hasAccessToken {
                let label = !instance.accountLabel.isEmpty ? instance.accountLabel : bundle.accountLabel
                return label.isEmpty ? "OAuth 已授权" : "已授权 · \(label)"
            }
            let fallbackSecret = store.storage.aiSecret(forProfileId: instance.id).trimmingCharacters(in: .whitespacesAndNewlines)
            if !fallbackSecret.isEmpty {
                return "OAuth 密钥已就绪"
            }
            return "待登录授权"
        }
        let secret = store.storage.aiSecret(forProfileId: instance.id).trimmingCharacters(in: .whitespacesAndNewlines)
        return secret.isEmpty ? "待填 API Key" : "Keychain 已就绪"
    }

    private func refreshDeckUI(animatedTransition: Bool = false) {
        guard isViewLoaded else { return }
        let unlocked = store.isAiLabUnlocked
        let isPrivacy = store.isPrivacySpaceUnlocked
        let instances = loadAllInstances()
        let active = resolvedActiveInstance(from: instances)
        let readyCount = instances.filter { $0.isEnabled && isInstanceCredentialReady($0) }.count

        // Update Top Command Capsule
        let dotColor: UIColor
        if isPrivacy {
            dotColor = UIColor(red: 0.68, green: 0.46, blue: 1.0, alpha: 1.0)
            topEyebrowLabel.text = "隐私空间安全熔断中"
            topHeadlineLabel.text = "已阻断全部外部 AI 请求"
        } else if !unlocked {
            dotColor = UIColor.systemOrange
            topEyebrowLabel.text = "AI 观影实验室已锁定"
            topHeadlineLabel.text = "轻点输入 Ed25519 口令解锁"
        } else if let devProvider = activeDeviceFlowProvider {
            dotColor = MarcoColors.accentTint
            topEyebrowLabel.text = "\(devProvider.displayNameZh) 授权进行中（点此取消）"
            topHeadlineLabel.text = oauthStatusNote.isEmpty ? "等待浏览器完成授权…" : oauthStatusNote
        } else {
            dotColor = readyCount > 0 ? MarcoColors.success : UIColor.systemOrange
            topEyebrowLabel.text = instances.count > 1 ? "按卡包顺位自动容灾 · 双指捏合调距" : "支持多账号 / 多 API 顺位容灾"
            let cleanActive = active.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "AI 账号" : active.name
            topHeadlineLabel.text = "主力 · \(cleanActive)（\(readyCount)/\(instances.count) 就绪）"
        }
        topStatusDot.backgroundColor = dotColor
        topStatusDotHalo.backgroundColor = dotColor.withAlphaComponent(0.20)
        reorderPillButton.isHidden = !unlocked || instances.count < 2

        if !unlocked {
            let lockedCard = MarcoWalletCardSpec(
                id: "ai_lab_locked_gate",
                title: "解锁 AI 账号卡包",
                tag: "ED25519",
                subtitle: "管理多组 API Key · OAuth 订阅 · 自定义顺位容灾",
                statusText: "点此解锁",
                monogramText: "AI",
                posterPattern: .swissGrid,
                isStarred: false,
                accessibilityIdentifier: "marco.ai.wallet.locked_card"
            ) { [weak self] in
                self?.promptPasscodeUnlock()
            }
            walletDeck.setCards([lockedCard], animatedTransition: animatedTransition)
            return
        }

        let specs: [MarcoWalletCardSpec] = instances.enumerated().map { idx, inst in
            buildCardSpec(for: inst, index: idx, totalCount: instances.count, activeId: active.id)
        }
        walletDeck.setCards(
            specs,
            emptyState: (
                icon: "sparkles.rectangle.stack.fill",
                title: "尚未添加 AI 账号或 API",
                subtitle: "轻点右上角「添加」接入 13 家主流预设、OpenRouter / Copilot OAuth 或本地模型",
                onTap: { [weak self] in
                    self?.presentAddAccountTapped()
                }
            ),
            animatedTransition: animatedTransition
        )

        // Live-refresh any currently lifted bento body in place
        if let liftedId = walletDeck.liftedCardId,
           let idx = instances.firstIndex(where: { $0.id == liftedId }),
           let bento = mountedBentoViews[liftedId]?.view
        {
            let inst = instances[idx]
            configureBentoView(bento, for: inst, index: idx, totalCount: instances.count, isPrimary: inst.id == active.id)
            walletDeck.refreshFloatingCardLayout(animated: true)
        }
    }

    private func buildCardSpec(
        for instance: AiProviderInstance,
        index: Int,
        totalCount: Int,
        activeId: String
    ) -> MarcoWalletCardSpec {
        let isPrimary = (instance.id == activeId)
        let theme = AiBrandCardTheme.resolve(for: instance)
        let ready = isInstanceCredentialReady(instance)

        let cleanName = instance.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "AI 账号 #\(index + 1)" : instance.name
        let modelTrim = instance.model.trimmingCharacters(in: .whitespacesAndNewlines)
        let fastTrim = instance.fastModel.trimmingCharacters(in: .whitespacesAndNewlines)
        let modelLine: String = {
            if modelTrim.isEmpty { return instance.authMode.displayLabelZh }
            if !fastTrim.isEmpty && fastTrim != modelTrim {
                return "\(modelTrim) · 快 \(fastTrim)"
            }
            return modelTrim
        }()

        let statusText: String = {
            if !instance.isEnabled { return "已停用" }
            if ready { return isPrimary ? "主力就绪" : "顺位待命" }
            return instance.authMode.isOAuthMode ? "待授权" : "待填密钥"
        }()

        let quickActions: [MarcoWalletQuickActionSpec] = [
            MarcoWalletQuickActionSpec(
                title: isPrimary ? "当前主力" : "设为主力",
                symbolName: isPrimary ? "star.fill" : "star",
                tint: isPrimary ? UIColor(red: 0.94, green: 0.68, blue: 0.12, alpha: 1.0) : MarcoColors.accentTint,
                accessibilityIdentifier: "marco.ai.wallet.quick.primary.\(instance.id)"
            ) { [weak self] in
                guard let self = self else { return }
                let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                self.switchActiveInstance(to: latest)
            },
            MarcoWalletQuickActionSpec(
                title: instance.authMode == .localNoAuth ? "编辑参数" : (instance.authMode.isOAuthMode ? "账号授权" : "配置密钥"),
                symbolName: instance.authMode.isOAuthMode ? "person.badge.key.fill" : "key.fill",
                tint: ready ? MarcoColors.success : MarcoColors.accentTint,
                accessibilityIdentifier: "marco.ai.wallet.quick.credential.\(instance.id)"
            ) { [weak self] in
                guard let self = self else { return }
                let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                if latest.authMode == .localNoAuth {
                    self.promptModelEndpoints(for: latest)
                } else if latest.authMode.isOAuthMode {
                    self.presentOAuthCredentialActionSheet(for: latest, sourceView: self.view)
                } else {
                    self.promptApiKey(for: latest)
                }
            },
            MarcoWalletQuickActionSpec(
                title: "拉取模型",
                symbolName: "square.stack.3d.up.fill",
                tint: UIColor(red: 0.44, green: 0.48, blue: 0.96, alpha: 1.0),
                accessibilityIdentifier: "marco.ai.wallet.quick.models.\(instance.id)"
            ) { [weak self] in
                guard let self = self else { return }
                let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                self.fetchRemoteModels(for: latest)
            },
            MarcoWalletQuickActionSpec(
                title: "连通测速",
                symbolName: "bolt.horizontal.circle.fill",
                tint: UIColor(red: 0.14, green: 0.70, blue: 0.54, alpha: 1.0),
                accessibilityIdentifier: "marco.ai.wallet.quick.test.\(instance.id)"
            ) { [weak self] in
                guard let self = self else { return }
                let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                self.testAiConnectivity(for: latest)
            },
        ]

        return MarcoWalletCardSpec(
            id: instance.id,
            title: cleanName,
            tag: "#\(index + 1) · \(theme.shortAuthTag)",
            subtitle: modelLine,
            statusText: statusText,
            monogramText: theme.monogram,
            posterPattern: theme.posterPattern,
            detailTitle: cleanName,
            detailSubtitle: "顺位 #\(index + 1) · \(credentialSummary(for: instance))",
            isStarred: isPrimary,
            quickActions: quickActions,
            accessibilityIdentifier: "marco.ai.wallet.card.\(instance.id)",
            expandedBodyBuilder: { [weak self] in
                guard let self = self else { return UIView() }
                let bento = AiInstanceExpandedBentoView()
                self.mountedBentoViews[instance.id] = WeakBentoBox(bento)
                let all = self.loadAllInstances()
                let curIdx = all.firstIndex(where: { $0.id == instance.id }) ?? index
                let curInst = all.indices.contains(curIdx) ? all[curIdx] : instance
                let curActive = self.resolvedActiveInstance(from: all)
                self.configureBentoView(
                    bento,
                    for: curInst,
                    index: curIdx,
                    totalCount: all.count,
                    isPrimary: curInst.id == curActive.id
                )
                return bento
            },
            onTap: {}
        )
    }

    private func configureBentoView(
        _ bento: AiInstanceExpandedBentoView,
        for instance: AiProviderInstance,
        index: Int,
        totalCount: Int,
        isPrimary: Bool
    ) {
        let diagNote: String? = {
            if isTestingAi && testingInstanceId == instance.id {
                return aiTestNotesById[instance.id]
            }
            if isFetchingModels && fetchingModelsInstanceId == instance.id {
                return modelsNotesById[instance.id]
            }
            return aiTestNotesById[instance.id] ?? modelsNotesById[instance.id]
        }()
        let busy = (isTestingAi && testingInstanceId == instance.id)
            || (isFetchingModels && fetchingModelsInstanceId == instance.id)

        bento.configure(
            instance: instance,
            rankIndex: index,
            totalCount: totalCount,
            isPrimary: isPrimary,
            credentialText: credentialSummary(for: instance),
            isCredentialReady: isInstanceCredentialReady(instance),
            quotaSnapshot: store.aiService.cachedQuotaSnapshot(forInstanceId: instance.id),
            isFetchingQuota: isFetchingQuota && isPrimary,
            quotaError: isPrimary ? quotaErrorNote : nil,
            diagnosticNote: diagNote,
            isBusyTestingOrFetching: busy,
            actions: AiInstanceExpandedBentoView.Actions(
                onTapCredential: { [weak self] anchor in
                    guard let self = self else { return }
                    let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    if latest.authMode == .localNoAuth {
                        self.showMessage(title: "本地免密直连", message: "本地回环模型（Ollama / LM Studio）无需配置 API Key。")
                    } else if latest.authMode.isOAuthMode {
                        self.presentOAuthCredentialActionSheet(for: latest, sourceView: anchor)
                    } else {
                        self.promptApiKey(for: latest)
                    }
                },
                onTapRefreshQuota: { [weak self] in
                    guard let self = self else { return }
                    let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    self.refreshQuota(for: latest, force: true)
                },
                onTapEditModelsAndEndpoint: { [weak self] in
                    guard let self = self else { return }
                    let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    self.promptModelEndpoints(for: latest)
                },
                onTapSwitchPreset: { [weak self] anchor in
                    guard let self = self else { return }
                    let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    self.presentPresetPicker(for: latest, creatingNewInstance: false, sourceView: anchor)
                },
                onToggleAppendV1: { [weak self] on in
                    guard let self = self else { return }
                    var latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    latest.appendV1Suffix = on
                    self.upsertInstance(latest, makeActive: isPrimary)
                },
                onTapMoveUp: { [weak self] in
                    self?.moveInstance(id: instance.id, delta: -1)
                },
                onTapMoveDown: { [weak self] in
                    self?.moveInstance(id: instance.id, delta: 1)
                },
                onTapOpenReorderSheet: { [weak self] in
                    self?.presentReorderSheetTapped()
                },
                onToggleEnabled: { [weak self] enabled in
                    self?.setInstanceEnabled(id: instance.id, isEnabled: enabled)
                },
                onTapCustomUserAgent: { [weak self] in
                    guard let self = self else { return }
                    let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    self.promptCustomUserAgent(for: latest)
                },
                onTapClearOrDelete: { [weak self] anchor in
                    guard let self = self else { return }
                    let latest = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    self.presentClearOrDeleteInstanceSheet(for: latest, sourceView: anchor)
                }
            )
        )
    }

    // MARK: - Quota & Presentation Helpers

    private func refreshQuota(for specificInstance: AiProviderInstance? = nil, force: Bool) {
        guard store.isAiLabUnlocked, !store.isPrivacySpaceUnlocked, !isFetchingQuota else { return }
        let target = specificInstance ?? resolvedActiveInstance()
        guard target.authMode == .localNoAuth || store.aiService.hasUsableCredentials(for: target) else {
            return
        }
        if !force, let cached = store.aiService.cachedQuotaSnapshot(forInstanceId: target.id) {
            let age = Int64(Date().timeIntervalSince1970) - cached.fetchedAtUnix
            if age >= 0 && age < 60 {
                return
            }
        }
        quotaTask?.cancel()
        isFetchingQuota = true
        quotaErrorNote = nil
        refreshDeckUI(animatedTransition: false)

        quotaTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                _ = try await self.store.aiService.fetchSubscriptionQuota(
                    for: target,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                await MainActor.run {
                    self.isFetchingQuota = false
                    self.quotaErrorNote = nil
                    self.refreshDeckUI(animatedTransition: false)
                }
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                await MainActor.run {
                    self.isFetchingQuota = false
                    self.quotaErrorNote = "额度同步失败：\(msg)"
                    self.refreshDeckUI(animatedTransition: false)
                }
            }
        }
    }

    public func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        if let window = view.window {
            return window
        }
        let sceneWindow = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)
        return sceneWindow ?? UIWindow()
    }

    private func anchorActionSheet(_ sheet: UIAlertController, to sourceView: UIView?) {
        guard let popover = sheet.popoverPresentationController else { return }
        let anchor = sourceView ?? view
        popover.sourceView = anchor
        popover.sourceRect = anchor?.bounds ?? CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
        popover.permittedArrowDirections = [.up, .down]
    }

    private func presentAlertSafely(_ alert: UIAlertController, retriesRemaining: Int = 25) {
        if let existing = presentedViewController {
            if existing.isBeingDismissed || existing.isBeingPresented {
                if retriesRemaining > 0 {
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.04) { [weak self] in
                        self?.presentAlertSafely(alert, retriesRemaining: retriesRemaining - 1)
                    }
                }
                return
            }
            existing.present(alert, animated: true)
            return
        }
        guard alert.presentingViewController == nil else { return }
        present(alert, animated: true)
    }

    private func showMessage(title: String, message: String) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "好的", style: .default))
        presentAlertSafely(alert)
    }

    private func promptPasscodeUnlock() {
        let alert = UIAlertController(
            title: "Ed25519 AI 实验室口令",
            message: "粘贴官方签发的 MMAILAB1.<payload>.<signature> 口令进行离线验签。",
            preferredStyle: .alert
        )
        alert.addTextField {
            $0.placeholder = "MMAILAB1..."
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if store.isAiLabUnlocked {
            alert.addAction(UIAlertAction(title: "清除口令并锁定", style: .destructive) { [weak self] _ in
                self?.cancelActiveDeviceCodePoll(showNotice: false)
                self?.store.clearAiLabPasscode()
                self?.refreshDeckUI(animatedTransition: true)
            })
        }
        alert.addAction(UIAlertAction(title: "验签解锁", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let token = alert?.textFields?.first?.text ?? ""
            switch self.store.unlockAiLab(passcode: token) {
            case .success(let claims):
                MarcoHaptics.success()
                self.refreshDeckUI(animatedTransition: true)
                self.showMessage(title: "解锁成功", message: "已通过 Ed25519 离线验签（\(claims.subject)）。")
            case .failure(let err):
                MarcoHaptics.error()
                self.showMessage(title: "验签失败", message: err.localizedDescription)
            }
        })
        presentAlertSafely(alert)
    }

    // MARK: - Instance Ordering, Enablement & Persistence

    private func loadAllInstances() -> [AiProviderInstance] {
        let saved = store.storage.aiProviderInstances()
        if !saved.isEmpty {
            return saved
        }
        return [store.aiService.activeProviderInstance()]
    }

    private func ensurePersistedInstances() -> [AiProviderInstance] {
        let saved = store.storage.aiProviderInstances()
        if !saved.isEmpty { return saved }
        let initial = store.aiService.activeProviderInstance()
        store.storage.saveAiProviderInstances([initial])
        return [initial]
    }

    private func resolvedActiveInstance(from instances: [AiProviderInstance]? = nil) -> AiProviderInstance {
        let list = instances ?? loadAllInstances()
        let activeId = store.storage.aiConfig().activeProfileId
        if let matched = list.first(where: { $0.id == activeId && $0.isEnabled }) {
            return matched
        }
        if let firstEnabled = list.first(where: \.isEnabled) {
            return firstEnabled
        }
        if let matchedAny = list.first(where: { $0.id == activeId }) {
            return matchedAny
        }
        return list.first ?? store.aiService.activeProviderInstance()
    }

    private func syncAiConfigMirror(to primary: AiProviderInstance, enableAiIfReady: Bool = false) {
        var cfg = store.storage.aiConfig()
        cfg.activeProfileId = primary.id
        cfg.authMode = primary.authMode
        cfg.protocolType = primary.protocolType
        cfg.baseUrl = primary.baseUrl
        cfg.model = primary.model
        cfg.fastModel = primary.fastModel
        if enableAiIfReady && isInstanceCredentialReady(primary) {
            cfg.enabled = true
            cfg.subtitleTranslateEnabled = true
        }
        store.storage.saveAiConfig(cfg)
    }

    private func commitCustomOrder(_ nextOrder: [AiProviderInstance], activeId: String) {
        guard !nextOrder.isEmpty else { return }
        store.storage.saveAiProviderInstances(nextOrder)
        let primary = nextOrder.first(where: { $0.id == activeId }) ?? nextOrder[0]
        syncAiConfigMirror(to: primary)
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        refreshDeckUI(animatedTransition: true)
    }

    private func moveInstance(id: String, delta: Int) {
        var list = ensurePersistedInstances()
        guard let idx = list.firstIndex(where: { $0.id == id }) else { return }
        let dest = idx + delta
        guard list.indices.contains(dest) else { return }
        let item = list.remove(at: idx)
        list.insert(item, at: dest)
        MarcoHaptics.selection()
        store.storage.saveAiProviderInstances(list)
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        refreshDeckUI(animatedTransition: true)
    }

    private func setInstanceEnabled(id: String, isEnabled: Bool) {
        var list = ensurePersistedInstances()
        guard let idx = list.firstIndex(where: { $0.id == id }) else { return }
        list[idx].isEnabled = isEnabled
        list[idx].updatedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        store.storage.saveAiProviderInstances(list)

        let activeId = store.storage.aiConfig().activeProfileId
        if !isEnabled && activeId == id, let fallback = list.first(where: \.isEnabled) {
            syncAiConfigMirror(to: fallback)
        }
        MarcoHaptics.selection()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        refreshDeckUI(animatedTransition: false)
    }

    public func reorderInstancesForTesting(from sourceIndex: Int, to destinationIndex: Int) {
        var list = ensurePersistedInstances()
        guard list.indices.contains(sourceIndex), list.indices.contains(destinationIndex) else { return }
        let moved = list.remove(at: sourceIndex)
        list.insert(moved, at: destinationIndex)
        let active = resolvedActiveInstance(from: list)
        commitCustomOrder(list, activeId: active.id)
    }

    public func moveInstanceForTesting(id: String, delta: Int) {
        moveInstance(id: id, delta: delta)
    }

    public func setInstanceEnabledForTesting(id: String, isEnabled: Bool) {
        setInstanceEnabled(id: id, isEnabled: isEnabled)
    }

    private func upsertInstance(
        _ instance: AiProviderInstance,
        makeActive: Bool = true,
        enableAiIfReady: Bool = false
    ) {
        guard store.isAiLabUnlocked else {
            promptPasscodeUnlock()
            return
        }
        var copy = instance
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        if copy.createdAtMs <= 0 { copy.createdAtMs = nowMs }
        copy.updatedAtMs = nowMs

        var list = ensurePersistedInstances()
        if let idx = list.firstIndex(where: { $0.id == copy.id }) {
            list[idx] = copy
        } else {
            list.append(copy)
        }
        store.storage.saveAiProviderInstances(list)

        if makeActive {
            syncAiConfigMirror(to: copy, enableAiIfReady: enableAiIfReady)
        } else if enableAiIfReady && isInstanceCredentialReady(copy) {
            var cfg = store.storage.aiConfig()
            cfg.enabled = true
            store.storage.saveAiConfig(cfg)
        }
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        refreshDeckUI(animatedTransition: false)
        if makeActive {
            refreshQuota(for: copy, force: true)
        }
    }

    private func switchActiveInstance(to instance: AiProviderInstance) {
        guard store.isAiLabUnlocked else {
            promptPasscodeUnlock()
            return
        }
        var target = instance
        if !target.isEnabled {
            target.isEnabled = true
            var list = ensurePersistedInstances()
            if let idx = list.firstIndex(where: { $0.id == target.id }) {
                list[idx] = target
                store.storage.saveAiProviderInstances(list)
            }
        }
        syncAiConfigMirror(to: target)
        quotaErrorNote = nil
        MarcoHaptics.selection()
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        refreshDeckUI(animatedTransition: false)
        refreshQuota(for: target, force: false)
    }

    private func deleteInstance(_ instance: AiProviderInstance) {
        guard store.isAiLabUnlocked else {
            promptPasscodeUnlock()
            return
        }
        if walletDeck.liftedCardId == instance.id {
            walletDeck.putBackLiftedCard(animated: false)
        }
        store.storage.clearAiCredentials(forInstanceId: instance.id)
        store.aiService.oauthCoordinator.clearSessionCache(forInstanceId: instance.id)
        store.aiService.clearQuotaCache(forInstanceId: instance.id)
        let list = store.storage.aiProviderInstances().filter { $0.id != instance.id }
        store.storage.saveAiProviderInstances(list)

        let cfg = store.storage.aiConfig()
        if cfg.activeProfileId == instance.id || list.isEmpty {
            if let next = list.first(where: \.isEnabled) ?? list.first {
                syncAiConfigMirror(to: next)
            } else {
                var clearedCfg = cfg
                clearedCfg.activeProfileId = ""
                store.storage.saveAiConfig(clearedCfg)
            }
        }
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
        refreshDeckUI(animatedTransition: true)
    }

    // MARK: - Multi-Instance Creation, Presets, BYOK, GET /models & Connectivity Test

    private func presentAddInstanceSheet(sourceView: UIView?) {
        let sheet = UIAlertController(
            title: "添加 AI 账号或 API 卡片",
            message: "支持同时添加多张同厂商或跨厂商卡片，并按自定义顺位自动容灾。",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        sheet.addAction(UIAlertAction(title: "从 \(AiService.presets.count) 家主流预设添加（BYOK / 本地）", style: .default) { [weak self] _ in
            guard let self = self else { return }
            self.presentPresetPicker(for: nil, creatingNewInstance: true, sourceView: sourceView)
        })
        sheet.addAction(UIAlertAction(title: "添加自定义兼容接口（OpenAI / Claude / Gemini）", style: .default) { [weak self] _ in
            self?.promptCreateCustomProtocolInstance(sourceView: sourceView)
        })
        sheet.addAction(UIAlertAction(title: "OpenRouter PKCE 一键授权添加", style: .default) { [weak self] _ in
            self?.launchOAuthFlow(for: .openRouter, existingInstance: nil, createDistinctNewCard: true)
        })
        sheet.addAction(UIAlertAction(title: "GitHub Copilot 设备码授权添加", style: .default) { [weak self] _ in
            self?.startDeviceCodeFlow(for: .githubCopilot, existingInstance: nil, termsConfirmed: false, createDistinctNewCard: true)
        })
        sheet.addAction(UIAlertAction(title: "ChatGPT / Claude / Gemini / Kimi 订阅登录", style: .default) { [weak self] _ in
            self?.presentThirdPartySubscriptionPicker(sourceView: sourceView, createDistinctNewCard: true)
        })
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        presentAlertSafely(sheet)
    }

    private func promptCreateCustomProtocolInstance(sourceView: UIView?) {
        let sheet = UIAlertController(title: "选择接口协议", message: nil, preferredStyle: .actionSheet)
        anchorActionSheet(sheet, to: sourceView)
        let protocols: [(AiApiProtocol, String)] = [
            (.openaiCompatible, "OpenAI 兼容协议（/chat/completions）"),
            (.anthropicMessages, "Anthropic Messages 协议（/v1/messages）"),
            (.geminiGenerateContent, "Google Gemini 协议（generateContent）"),
        ]
        for (proto, title) in protocols {
            sheet.addAction(UIAlertAction(title: title, style: .default) { [weak self] _ in
                guard let self = self else { return }
                let existingCount = self.loadAllInstances().count
                let protoShort = proto == .openaiCompatible ? "OpenAI" : (proto == .anthropicMessages ? "Claude" : "Gemini")
                let newInst = AiProviderInstance(
                    id: "custom_\(UUID().uuidString.prefix(8).lowercased())",
                    name: "自定义 \(protoShort) #\(existingCount + 1)",
                    presetId: "custom",
                    protocolType: proto,
                    authMode: .apiKey,
                    baseUrl: "",
                    model: "",
                    fastModel: "",
                    appendV1Suffix: proto == .openaiCompatible
                )
                self.upsertInstance(newInst, makeActive: true)
                self.promptModelEndpoints(for: newInst)
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        presentAlertSafely(sheet)
    }

    private func presentPresetPicker(
        for targetInstance: AiProviderInstance?,
        creatingNewInstance: Bool,
        sourceView: UIView?
    ) {
        let sheet = UIAlertController(
            title: creatingNewInstance ? "选择预设新增卡片（\(AiService.presets.count) 家）" : "切换服务商预设（\(AiService.presets.count) 家）",
            message: nil,
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        for preset in AiService.presets {
            sheet.addAction(UIAlertAction(title: "\(preset.name) · \(preset.authMode.displayLabelZh)", style: .default) { [weak self] _ in
                guard let self = self else { return }
                if creatingNewInstance {
                    let samePresetCount = self.loadAllInstances().filter { $0.presetId == preset.id }.count
                    let displayName = samePresetCount > 0 ? "\(preset.name) #\(samePresetCount + 1)" : preset.name
                    let id = "\(preset.id)_\(UUID().uuidString.prefix(6).lowercased())"
                    let created = AiProviderInstance(
                        id: id,
                        name: displayName,
                        presetId: preset.id,
                        protocolType: preset.protocolType,
                        authMode: preset.authMode,
                        baseUrl: preset.defaultBaseUrl,
                        model: preset.defaultModel,
                        fastModel: preset.defaultFastModel,
                        appendV1Suffix: preset.protocolType == .openaiCompatible,
                        oauthProviderId: AiOAuthProviderKind.from(authMode: preset.authMode, providerId: preset.id)?.rawValue ?? ""
                    )
                    self.upsertInstance(created, makeActive: true, enableAiIfReady: preset.authMode == .localNoAuth)
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { [weak self] in
                        _ = self?.walletDeck.liftCard(withId: created.id, animated: true)
                    }
                } else {
                    var updated = targetInstance ?? self.resolvedActiveInstance()
                    updated.name = preset.name
                    updated.presetId = preset.id
                    updated.protocolType = preset.protocolType
                    updated.authMode = preset.authMode
                    if !preset.defaultBaseUrl.isEmpty { updated.baseUrl = preset.defaultBaseUrl }
                    if !preset.defaultModel.isEmpty { updated.model = preset.defaultModel }
                    updated.fastModel = preset.defaultFastModel
                    updated.oauthProviderId = AiOAuthProviderKind.from(authMode: preset.authMode, providerId: preset.id)?.rawValue ?? ""
                    let isActive = (updated.id == self.resolvedActiveInstance().id)
                    self.upsertInstance(updated, makeActive: isActive, enableAiIfReady: preset.authMode == .localNoAuth)
                }
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        presentAlertSafely(sheet)
    }

    private func promptApiKey(for instance: AiProviderInstance) {
        let existingHasKey = !store.storage.aiSecret(forProfileId: instance.id).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let alert = UIAlertController(
            title: "配置 API Key（\(instance.name)）",
            message: "密钥按卡片隔离存储于本机系统 Keychain。",
            preferredStyle: .alert
        )
        alert.addTextField {
            $0.placeholder = existingHasKey ? "已存密钥（留空保存可清空）" : "粘贴 sk-... API Key"
            $0.isSecureTextEntry = true
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let key = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            try? self.store.storage.setAiSecret(key, forProfileId: instance.id)
            var next = instance
            if !key.isEmpty && (next.baseUrl.isEmpty || next.model.isEmpty),
               let fallbackPreset = AiService.presets.first(where: { $0.id == "deepseek" }) ?? AiService.presets.first
            {
                if next.baseUrl.isEmpty { next.baseUrl = fallbackPreset.defaultBaseUrl }
                if next.model.isEmpty { next.model = fallbackPreset.defaultModel }
                if next.fastModel.isEmpty { next.fastModel = fallbackPreset.defaultFastModel }
                next.protocolType = fallbackPreset.protocolType
                next.authMode = .apiKey
            }
            let isPrimary = (next.id == self.resolvedActiveInstance().id)
            self.upsertInstance(next, makeActive: isPrimary, enableAiIfReady: !key.isEmpty)
        })
        presentAlertSafely(alert)
    }

    private func promptModelEndpoints(for instance: AiProviderInstance) {
        let alert = UIAlertController(
            title: "卡片名称、接口与双模型",
            message: nil,
            preferredStyle: .alert
        )
        alert.addTextField { $0.placeholder = "卡片名称（如 DeepSeek 主力 / 备用 #2）"; $0.text = instance.name }
        alert.addTextField {
            $0.placeholder = "Base URL"
            $0.text = instance.baseUrl
            $0.keyboardType = .URL
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addTextField {
            $0.placeholder = "主模型（如 deepseek-chat / gpt-4o）"
            $0.text = instance.model
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addTextField {
            $0.placeholder = "轻量快模型（选填，留空跟随主模型）"
            $0.text = instance.fastModel
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self, let fields = alert?.textFields, fields.count == 4 else { return }
            var next = instance
            let trimmedName = fields[0].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if !trimmedName.isEmpty { next.name = trimmedName }
            next.baseUrl = fields[1].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            next.model = fields[2].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            next.fastModel = fields[3].text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let isPrimary = (next.id == self.resolvedActiveInstance().id)
            self.upsertInstance(next, makeActive: isPrimary, enableAiIfReady: true)
        })
        presentAlertSafely(alert)
    }

    private func promptCustomUserAgent(for instance: AiProviderInstance) {
        let alert = UIAlertController(
            title: "自定义 User-Agent",
            message: "留空使用默认标识；部分自建网关可按需指定。",
            preferredStyle: .alert
        )
        alert.addTextField {
            $0.placeholder = "留空使用默认"
            $0.text = instance.customUserAgent
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            var next = instance
            next.customUserAgent = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let isPrimary = (next.id == self.resolvedActiveInstance().id)
            self.upsertInstance(next, makeActive: isPrimary)
        })
        presentAlertSafely(alert)
    }

    private func fetchRemoteModels(for instance: AiProviderInstance) {
        guard !isFetchingModels else { return }
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 外部请求均被拦截。")
            return
        }
        isFetchingModels = true
        fetchingModelsInstanceId = instance.id
        modelsNotesById[instance.id] = "正在调用 GET /models 拉取可用模型…"
        refreshDeckUI(animatedTransition: false)

        Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.isFetchingModels = false
                self.fetchingModelsInstanceId = nil
                if self.isViewLoaded {
                    self.refreshDeckUI(animatedTransition: false)
                }
            }
            do {
                let models = try await self.store.aiService.fetchModels(
                    for: instance,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                guard !models.isEmpty else {
                    self.modelsNotesById[instance.id] = "服务端返回了空模型列表，可手动填写"
                    self.showMessage(title: "模型列表为空", message: "当前接口返回了空的模型列表，可直接在卡片中手动输入模型名称。")
                    return
                }
                self.modelsNotesById[instance.id] = "已获取 \(models.count) 个模型"
                MarcoHaptics.success()
                let picker = AiRemoteModelPickerViewController(
                    instanceName: instance.name,
                    currentMainModel: instance.model,
                    currentFastModel: instance.fastModel,
                    models: models
                ) { [weak self] chosen, isFastTarget in
                    guard let self = self else { return }
                    var updated = self.loadAllInstances().first(where: { $0.id == instance.id }) ?? instance
                    if isFastTarget {
                        updated.fastModel = chosen.id
                    } else {
                        updated.model = chosen.id
                    }
                    let isPrimary = (updated.id == self.resolvedActiveInstance().id)
                    self.upsertInstance(updated, makeActive: isPrimary, enableAiIfReady: true)
                }
                MarcoModalPresenter.present(
                    picker,
                    from: self,
                    options: MarcoModalOptions(
                        detents: [.medium, .large],
                        preferredFormSheetSize: CGSize(width: 520, height: 600),
                        wrapInNavigationController: true
                    )
                )
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                self.modelsNotesById[instance.id] = "拉取失败：\(msg)"
                MarcoHaptics.error()
                self.showMessage(title: "拉取模型列表失败", message: msg)
            }
        }
    }

    private func testAiConnectivity(for instance: AiProviderInstance) {
        guard !isTestingAi else { return }
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，为保护观影隐私所有 AI 外部请求均被拦截。")
            return
        }

        isTestingAi = true
        testingInstanceId = instance.id
        aiTestNotesById[instance.id] = "正在向 \(instance.name) 发送探测请求…"
        refreshDeckUI(animatedTransition: false)

        Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.isTestingAi = false
                self.testingInstanceId = nil
                if self.isViewLoaded {
                    self.refreshDeckUI(animatedTransition: false)
                }
            }
            do {
                let res = try await self.store.aiService.testConnectivity(
                    for: instance,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                let preview = AiService.redactSecret(res.replyPreview)
                self.aiTestNotesById[instance.id] = "连通正常 · \(res.latencyMs) ms · \(res.resolvedModel)"
                MarcoHaptics.success()
                self.showMessage(
                    title: "AI 接口连通正常",
                    message: "卡片：\(res.instanceName)\n耗时：\(res.latencyMs) ms\n模型：\(res.resolvedModel)\n响应：\(preview)"
                )
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                self.aiTestNotesById[instance.id] = "连通异常：\(msg)"
                MarcoHaptics.error()
                self.showMessage(title: "AI 连通性测试失败", message: msg)
            }
        }
    }

    private func presentOAuthCredentialActionSheet(for instance: AiProviderInstance, sourceView: UIView?) {
        let provider = AiOAuthProviderKind.from(authMode: instance.authMode, providerId: instance.oauthProviderId)
        let sheet = UIAlertController(
            title: "OAuth 凭据（\(instance.name)）",
            message: credentialSummary(for: instance),
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        if let provider {
            sheet.addAction(UIAlertAction(title: "重新登录 / 刷新授权（\(provider.displayNameZh)）", style: .default) { [weak self] _ in
                self?.launchOAuthFlow(for: provider, existingInstance: instance, createDistinctNewCard: false)
            })
        }
        sheet.addAction(UIAlertAction(title: "切换为手动 API Key（BYOK）", style: .default) { [weak self] _ in
            var copy = instance
            copy.authMode = .apiKey
            self?.promptApiKey(for: copy)
        })
        sheet.addAction(UIAlertAction(title: "清除此卡 OAuth 令牌与密钥", style: .destructive) { [weak self] _ in
            guard let self = self else { return }
            self.store.storage.clearAiCredentials(forInstanceId: instance.id)
            self.store.aiService.oauthCoordinator.clearSessionCache(forInstanceId: instance.id)
            var cleared = instance
            cleared.accountLabel = ""
            let isPrimary = (cleared.id == self.resolvedActiveInstance().id)
            self.upsertInstance(cleared, makeActive: isPrimary)
        })
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        presentAlertSafely(sheet)
    }

    private func presentClearOrDeleteInstanceSheet(for instance: AiProviderInstance, sourceView: UIView?) {
        let instances = loadAllInstances()
        let sheet = UIAlertController(
            title: "管理卡片「\(instance.name)」",
            message: "清除凭据将立即从系统 Keychain 移除此卡片的密钥与令牌。",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        sheet.addAction(UIAlertAction(title: "仅清除本卡 Keychain 凭据", style: .destructive) { [weak self] _ in
            guard let self = self else { return }
            self.store.storage.clearAiCredentials(forInstanceId: instance.id)
            self.store.aiService.oauthCoordinator.clearSessionCache(forInstanceId: instance.id)
            var cleared = instance
            cleared.accountLabel = ""
            let isPrimary = (cleared.id == self.resolvedActiveInstance().id)
            self.upsertInstance(cleared, makeActive: isPrimary)
            self.showMessage(title: "已清除凭据", message: "已从系统 Keychain 移除「\(instance.name)」的密钥与 OAuth 令牌。")
        })
        if instances.count > 1 {
            sheet.addAction(UIAlertAction(title: "从卡包删除此 AI 卡片", style: .destructive) { [weak self] _ in
                self?.deleteInstance(instance)
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        presentAlertSafely(sheet)
    }

    // MARK: - Layer 2: OAuth PKCE (ASWebAuthenticationSession iOS 12+) & RFC 8628 Device Code + Terms Risk Gate

    private func ensureOAuthInstance(
        for provider: AiOAuthProviderKind,
        existingInstance: AiProviderInstance? = nil,
        customClientId: String? = nil,
        termsAcceptedAtMs: Int64? = nil,
        createDistinctNewCard: Bool = false
    ) -> AiProviderInstance {
        let list = store.storage.aiProviderInstances()
        var target: AiProviderInstance
        if let existing = existingInstance {
            target = existing
        } else if !createDistinctNewCard,
                  let matched = list.first(where: { $0.oauthProviderId == provider.rawValue || $0.authMode == provider.authMode })
        {
            target = matched
        } else {
            let sameProviderCount = list.filter { $0.oauthProviderId == provider.rawValue || $0.authMode == provider.authMode }.count
            let cardName = sameProviderCount > 0 ? "\(provider.displayNameZh) #\(sameProviderCount + 1)" : provider.displayNameZh
            target = AiProviderInstance(
                id: "oauth_\(provider.rawValue)_\(UUID().uuidString.prefix(6).lowercased())",
                name: cardName,
                presetId: provider.defaultPresetId,
                protocolType: provider.defaultProtocol,
                authMode: provider.authMode,
                baseUrl: provider.defaultBaseUrl,
                model: provider.defaultModel,
                fastModel: provider.defaultFastModel,
                appendV1Suffix: provider.defaultProtocol == .openaiCompatible && provider != .codex,
                oauthProviderId: provider.rawValue
            )
        }
        target.authMode = provider.authMode
        target.oauthProviderId = provider.rawValue
        if provider == .codex {
            target.appendV1Suffix = false
            let lowerBase = target.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if lowerBase.isEmpty || lowerBase == "https://api.openai.com/v1" || lowerBase == "https://api.openai.com" {
                target.baseUrl = provider.defaultBaseUrl
            }
        }
        if target.baseUrl.isEmpty { target.baseUrl = provider.defaultBaseUrl }
        if target.model.isEmpty { target.model = provider.defaultModel }
        if target.fastModel.isEmpty { target.fastModel = provider.defaultFastModel }
        if let cid = customClientId?.trimmingCharacters(in: .whitespacesAndNewlines) {
            target.oauthClientId = cid
        }
        if let acceptedMs = termsAcceptedAtMs, acceptedMs > 0 {
            target.oauthTermsAcceptedAtMs = acceptedMs
        }
        upsertInstance(target, makeActive: true)
        return target
    }

    private func launchOAuthFlow(
        for provider: AiOAuthProviderKind,
        existingInstance: AiProviderInstance? = nil,
        createDistinctNewCard: Bool = false
    ) {
        guard store.isAiLabUnlocked else {
            promptPasscodeUnlock()
            return
        }
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 订阅登录与外部请求均被拦截。")
            return
        }
        if provider.requiresTermsRiskConfirmation {
            presentTermsRiskConfirmation(
                for: provider,
                existingInstance: existingInstance,
                createDistinctNewCard: createDistinctNewCard
            )
        } else if provider.isDeviceFlow {
            startDeviceCodeFlow(
                for: provider,
                existingInstance: existingInstance,
                termsConfirmed: false,
                createDistinctNewCard: createDistinctNewCard
            )
        } else {
            startPkceFlow(
                for: provider,
                existingInstance: existingInstance,
                customClientId: nil,
                termsConfirmed: false,
                createDistinctNewCard: createDistinctNewCard
            )
        }
    }

    private func presentThirdPartySubscriptionPicker(
        sourceView: UIView?,
        createDistinctNewCard: Bool = false
    ) {
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 订阅登录与外部请求均被拦截。")
            return
        }
        let sheet = UIAlertController(
            title: "第三方订阅账号登录",
            message: "请选择要授权的订阅服务（登录前将展示条款与账号风险确认）",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        let thirdPartyProviders: [AiOAuthProviderKind] = [.kimi, .codex, .claude, .gemini]
        for provider in thirdPartyProviders {
            let flowHint = provider.isDeviceFlow ? "设备码" : "PKCE 授权"
            sheet.addAction(UIAlertAction(title: "\(provider.displayNameZh)（\(flowHint)）", style: .default) { [weak self] _ in
                self?.presentTermsRiskConfirmation(
                    for: provider,
                    existingInstance: nil,
                    createDistinctNewCard: createDistinctNewCard
                )
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        presentAlertSafely(sheet)
    }

    private func presentTermsRiskConfirmation(
        for provider: AiOAuthProviderKind,
        existingInstance: AiProviderInstance?,
        createDistinctNewCard: Bool = false
    ) {
        let alert = UIAlertController(
            title: "条款与账号风险确认 · \(provider.displayNameZh)",
            message: provider.termsRiskWarningZh,
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "我已知悉风险并继续", style: .destructive) { [weak self] _ in
            guard let self = self else { return }
            let acceptedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
            let instance = self.ensureOAuthInstance(
                for: provider,
                existingInstance: existingInstance,
                termsAcceptedAtMs: acceptedAtMs,
                createDistinctNewCard: createDistinctNewCard
            )
            if provider.isDeviceFlow {
                self.startDeviceCodeFlow(for: provider, existingInstance: instance, termsConfirmed: true)
            } else {
                self.promptThirdPartyPkceLaunchOptions(for: provider, instance: instance)
            }
        })
        presentAlertSafely(alert)
    }

    private func promptThirdPartyPkceLaunchOptions(
        for provider: AiOAuthProviderKind,
        instance: AiProviderInstance
    ) {
        let alert = UIAlertController(
            title: "\(provider.displayNameZh) PKCE 登录",
            message: "可直接使用默认配置一键打开浏览器授权，或按需填写自定义 Client ID；若浏览器未自动跳转回应用，也可选择手动粘贴回调 URL。",
            preferredStyle: .alert
        )
        alert.addTextField {
            $0.placeholder = "自定义 Client ID（留空使用内置默认）"
            $0.text = instance.oauthClientId
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "打开浏览器一键授权（PKCE）", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let customCid = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let updated = self.ensureOAuthInstance(
                for: provider,
                existingInstance: instance,
                customClientId: customCid,
                termsAcceptedAtMs: max(instance.oauthTermsAcceptedAtMs, Int64(Date().timeIntervalSince1970 * 1000))
            )
            self.startPkceFlow(
                for: provider,
                existingInstance: updated,
                customClientId: customCid.isEmpty ? nil : customCid,
                termsConfirmed: true
            )
        })
        alert.addAction(UIAlertAction(title: "打开授权页并手动粘贴回调 URL", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let customCid = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let updated = self.ensureOAuthInstance(
                for: provider,
                existingInstance: instance,
                customClientId: customCid,
                termsAcceptedAtMs: max(instance.oauthTermsAcceptedAtMs, Int64(Date().timeIntervalSince1970 * 1000))
            )
            self.startManualCallbackPkceFlow(
                for: provider,
                instance: updated,
                customClientId: customCid.isEmpty ? nil : customCid,
                termsConfirmed: true
            )
        })
        presentAlertSafely(alert)
    }

    private func startOpenRouterPkceFlow() {
        launchOAuthFlow(for: .openRouter, existingInstance: nil, createDistinctNewCard: true)
    }

    private func startPkceFlow(
        for provider: AiOAuthProviderKind,
        existingInstance: AiProviderInstance?,
        customClientId: String?,
        termsConfirmed: Bool,
        createDistinctNewCard: Bool = false
    ) {
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 订阅登录与外部请求均被拦截。")
            return
        }
        let instance = ensureOAuthInstance(
            for: provider,
            existingInstance: existingInstance,
            customClientId: customClientId,
            termsAcceptedAtMs: termsConfirmed ? Int64(Date().timeIntervalSince1970 * 1000) : nil,
            createDistinctNewCard: createDistinctNewCard
        )
        do {
            let pkceReq = try store.aiService.oauthCoordinator.buildPkceRequest(
                provider: provider,
                callbackUrl: provider.defaultCallbackUrl,
                clientId: customClientId ?? (instance.oauthClientId.isEmpty ? nil : instance.oauthClientId),
                termsRiskConfirmed: termsConfirmed,
                isPrivateSpace: store.isPrivacySpaceUnlocked
            )
            pendingPkceFlow = PendingPkceContext(
                request: pkceReq,
                instanceId: instance.id,
                termsConfirmed: termsConfirmed
            )
            codexLoopbackServer?.stop()
            codexLoopbackServer = nil
            if provider == .codex {
                let bridge = AiOAuthLoopbackCallbackServer(
                    port: AiOAuthCoordinator.codexLoopbackPort,
                    redirectToAppScheme: "marcomovie://oauth/callback"
                ) { [weak self] callbackURL in
                    DispatchQueue.main.async {
                        guard let self = self, let pending = self.pendingPkceFlow,
                              pending.request.state == pkceReq.state
                        else { return }
                        self.pendingPkceFlow = nil
                        self.activeAuthSession?.cancel()
                        self.activeAuthSession = nil
                        self.codexLoopbackServer?.stop()
                        self.codexLoopbackServer = nil
                        self.completePendingPkceCallback(
                            url: callbackURL,
                            request: pending.request,
                            instanceId: pending.instanceId,
                            termsConfirmed: pending.termsConfirmed
                        )
                    }
                }
                if bridge.start() {
                    codexLoopbackServer = bridge
                }
            }
            activeAuthSession?.cancel()
            let authSession = ASWebAuthenticationSession(
                url: pkceReq.authorizationUrl,
                callbackURLScheme: pkceReq.callbackScheme
            ) { [weak self] callbackURL, error in
                DispatchQueue.main.async {
                    guard let self = self else { return }
                    self.activeAuthSession = nil
                    self.codexLoopbackServer?.stop()
                    self.codexLoopbackServer = nil
                    if let url = callbackURL {
                        guard self.pendingPkceFlow?.request.state == pkceReq.state else { return }
                        self.pendingPkceFlow = nil
                        self.completePendingPkceCallback(
                            url: url,
                            request: pkceReq,
                            instanceId: instance.id,
                            termsConfirmed: termsConfirmed
                        )
                        return
                    }
                    // If the loopback callback server already captured and consumed the code, do not prompt again.
                    guard self.pendingPkceFlow?.request.state == pkceReq.state else { return }
                    if let authErr = error as? ASWebAuthenticationSessionError,
                       authErr.code == .canceledLogin
                    {
                        self.pendingPkceFlow = nil
                        return
                    }
                    let errMsg = AiService.redactSecret(error?.localizedDescription ?? "未收到 OAuth 回调地址")
                    self.promptManualCallbackFallback(
                        title: "\(provider.displayNameZh) 浏览器回调未完成",
                        message: provider == .codex
                            ? "\(errMsg)\n\n如果浏览器已跳转到 localhost:1455 回调页，可复制地址栏完整 URL（或 Codex auth.json）粘贴到下方完成登录。"
                            : "\(errMsg)\n\n如果您已在浏览器中获得完整回调 URL，可直接粘贴到下方完成授权。",
                        request: pkceReq,
                        instanceId: instance.id,
                        termsConfirmed: termsConfirmed
                    )
                }
            }
            authSession.presentationContextProvider = self
            authSession.prefersEphemeralWebBrowserSession = false
            activeAuthSession = authSession
            if !authSession.start() {
                activeAuthSession = nil
                promptManualCallbackFallback(
                    title: "无法启动系统认证会话",
                    message: "请点击下方按钮在 Safari 中打开授权页，完成后粘贴回调 URL。",
                    request: pkceReq,
                    instanceId: instance.id,
                    termsConfirmed: termsConfirmed
                )
            }
        } catch {
            showMessage(title: "无法发起 OAuth 授权", message: AiService.redactSecret(error.localizedDescription))
        }
    }

    private func startManualCallbackPkceFlow(
        for provider: AiOAuthProviderKind,
        instance: AiProviderInstance,
        customClientId: String?,
        termsConfirmed: Bool
    ) {
        do {
            let pkceReq = try store.aiService.oauthCoordinator.buildPkceRequest(
                provider: provider,
                callbackUrl: provider.defaultCallbackUrl,
                clientId: customClientId ?? (instance.oauthClientId.isEmpty ? nil : instance.oauthClientId),
                termsRiskConfirmed: termsConfirmed,
                isPrivateSpace: store.isPrivacySpaceUnlocked
            )
            pendingPkceFlow = PendingPkceContext(
                request: pkceReq,
                instanceId: instance.id,
                termsConfirmed: termsConfirmed
            )
            codexLoopbackServer?.stop()
            codexLoopbackServer = nil
            if provider == .codex {
                let bridge = AiOAuthLoopbackCallbackServer(
                    port: AiOAuthCoordinator.codexLoopbackPort,
                    redirectToAppScheme: "marcomovie://oauth/callback"
                ) { [weak self] callbackURL in
                    DispatchQueue.main.async {
                        guard let self = self, let pending = self.pendingPkceFlow,
                              pending.request.state == pkceReq.state
                        else { return }
                        self.pendingPkceFlow = nil
                        self.codexLoopbackServer?.stop()
                        self.codexLoopbackServer = nil
                        self.completePendingPkceCallback(
                            url: callbackURL,
                            request: pending.request,
                            instanceId: pending.instanceId,
                            termsConfirmed: pending.termsConfirmed
                        )
                    }
                }
                if bridge.start() {
                    codexLoopbackServer = bridge
                }
            }
            UIApplication.shared.open(pkceReq.authorizationUrl, options: [:], completionHandler: nil)
            promptManualCallbackFallback(
                title: "粘贴 \(provider.displayNameZh) 回调 URL",
                message: provider == .codex
                    ? "已在浏览器打开授权页面。登录完成后若未自动返回应用，请复制浏览器地址栏完整的 http://localhost:1455/auth/callback?code=... 链接（或粘贴 Codex auth.json）到下方即可完成登录。"
                    : "已在浏览器打开授权页面。登录完成后，将包含 code 与 state 的完整回调 URL 粘贴到下方即可完成本地换取令牌。",
                request: pkceReq,
                instanceId: instance.id,
                termsConfirmed: termsConfirmed
            )
        } catch {
            showMessage(title: "无法构建授权链接", message: AiService.redactSecret(error.localizedDescription))
        }
    }

    private func promptManualCallbackFallback(
        title: String,
        message: String,
        request: AiPkceAuthorizationRequest,
        instanceId: String,
        termsConfirmed: Bool
    ) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addTextField {
            $0.placeholder = request.provider == .codex
                ? "http://localhost:1455/auth/callback?code=... 或 auth.json"
                : "marcomovie://oauth/callback?code=...&state=..."
            $0.keyboardType = .URL
            $0.autocapitalizationType = .none
            $0.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: "在浏览器重新打开授权页", style: .default) { [weak self] _ in
            UIApplication.shared.open(request.authorizationUrl, options: [:], completionHandler: nil)
            self?.promptManualCallbackFallback(
                title: title,
                message: message,
                request: request,
                instanceId: instanceId,
                termsConfirmed: termsConfirmed
            )
        })
        alert.addAction(UIAlertAction(title: "取消", style: .cancel) { [weak self] _ in
            self?.pendingPkceFlow = nil
            self?.codexLoopbackServer?.stop()
            self?.codexLoopbackServer = nil
        })
        alert.addAction(UIAlertAction(title: "提交回调完成授权", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !raw.isEmpty else {
                self.showMessage(title: "回调内容为空", message: "请粘贴包含 code 参数的完整回调 URL。")
                return
            }
            self.pendingPkceFlow = nil
            self.codexLoopbackServer?.stop()
            self.codexLoopbackServer = nil
            if request.provider == .codex {
                self.completeManualCodexCallback(
                    rawInput: raw,
                    request: request,
                    instanceId: instanceId,
                    termsConfirmed: termsConfirmed
                )
                return
            }
            guard let url = URL(string: raw) else {
                self.showMessage(title: "回调地址无效", message: "请粘贴包含 code 参数的完整回调 URL。")
                return
            }
            self.completePendingPkceCallback(
                url: url,
                request: request,
                instanceId: instanceId,
                termsConfirmed: termsConfirmed
            )
        })
        presentAlertSafely(alert)
    }

    private func completeManualCodexCallback(
        rawInput: String,
        request: AiPkceAuthorizationRequest,
        instanceId: String,
        termsConfirmed: Bool
    ) {
        oauthStatusNote = "正在与 \(request.provider.displayNameZh) 交换本地授权令牌…"
        refreshDeckUI(animatedTransition: false)
        Task { [weak self] in
            guard let self = self else { return }
            do {
                let bundle = try await self.store.aiService.oauthCoordinator.completeManualCodexInput(
                    rawInput,
                    pendingRequest: request,
                    instanceId: instanceId,
                    termsRiskConfirmed: termsConfirmed,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                self.applyCompletedOAuthTokenBundle(
                    bundle,
                    provider: request.provider,
                    instanceId: instanceId,
                    termsConfirmed: termsConfirmed
                )
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                self.oauthStatusNote = "授权失败：\(msg)"
                MarcoHaptics.error()
                self.refreshDeckUI(animatedTransition: false)
                self.showMessage(title: "\(request.provider.displayNameZh) 授权失败", message: msg)
            }
        }
    }

    @objc private func handleOAuthCallbackNotification(_ note: Notification) {
        let callbackUrl: URL? = (note.object as? URL)
            ?? (note.userInfo?["url"] as? URL)
            ?? ((note.userInfo?["url"] as? String).flatMap(URL.init(string:)))
        guard let url = callbackUrl, let pending = pendingPkceFlow else { return }
        pendingPkceFlow = nil
        activeAuthSession?.cancel()
        activeAuthSession = nil
        codexLoopbackServer?.stop()
        codexLoopbackServer = nil
        completePendingPkceCallback(
            url: url,
            request: pending.request,
            instanceId: pending.instanceId,
            termsConfirmed: pending.termsConfirmed
        )
    }

    private func completePendingPkceCallback(
        url: URL,
        request: AiPkceAuthorizationRequest,
        instanceId: String,
        termsConfirmed: Bool
    ) {
        oauthStatusNote = "正在与 \(request.provider.displayNameZh) 交换本地授权令牌…"
        refreshDeckUI(animatedTransition: false)
        Task { [weak self] in
            guard let self = self else { return }
            do {
                let bundle = try await self.store.aiService.oauthCoordinator.completePkceAuthorization(
                    request: request,
                    callbackUrl: url,
                    instanceId: instanceId,
                    termsRiskConfirmed: termsConfirmed,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                self.applyCompletedOAuthTokenBundle(
                    bundle,
                    provider: request.provider,
                    instanceId: instanceId,
                    termsConfirmed: termsConfirmed
                )
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                self.oauthStatusNote = "授权失败：\(msg)"
                MarcoHaptics.error()
                self.refreshDeckUI(animatedTransition: false)
                self.showMessage(title: "\(request.provider.displayNameZh) 授权失败", message: msg)
            }
        }
    }

    private func startDeviceCodeFlow(
        for provider: AiOAuthProviderKind,
        existingInstance: AiProviderInstance? = nil,
        termsConfirmed: Bool,
        createDistinctNewCard: Bool = false
    ) {
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 订阅登录与外部请求均被拦截。")
            return
        }
        cancelActiveDeviceCodePoll(showNotice: false)
        let instance = ensureOAuthInstance(
            for: provider,
            existingInstance: existingInstance,
            termsAcceptedAtMs: termsConfirmed ? Int64(Date().timeIntervalSince1970 * 1000) : nil,
            createDistinctNewCard: createDistinctNewCard
        )
        activeDeviceFlowProvider = provider
        oauthStatusNote = "正在向 \(provider.displayNameZh) 申请一次性设备授权码…"
        refreshDeckUI(animatedTransition: false)

        deviceCodePollTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let deviceSession = try await self.store.aiService.oauthCoordinator.requestDeviceCode(
                    provider: provider,
                    clientId: instance.oauthClientId.isEmpty ? nil : instance.oauthClientId,
                    termsRiskConfirmed: termsConfirmed,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                guard !Task.isCancelled else { return }
                self.oauthStatusNote = "授权码：\(deviceSession.userCode)"
                self.refreshDeckUI(animatedTransition: false)
                self.presentDeviceCodeAlert(deviceSession: deviceSession, provider: provider)

                let bundle = try await self.store.aiService.oauthCoordinator.pollDeviceCodeToken(
                    session: deviceSession,
                    instanceId: instance.id,
                    termsRiskConfirmed: termsConfirmed,
                    isPrivateSpace: self.store.isPrivacySpaceUnlocked
                )
                guard !Task.isCancelled else { return }
                self.activeDeviceFlowProvider = nil
                self.deviceCodePollTask = nil
                self.applyCompletedOAuthTokenBundle(
                    bundle,
                    provider: provider,
                    instanceId: instance.id,
                    termsConfirmed: termsConfirmed
                )
            } catch is CancellationError {
                self.activeDeviceFlowProvider = nil
                self.deviceCodePollTask = nil
                self.oauthStatusNote = "已取消设备码授权"
                if self.isViewLoaded {
                    self.refreshDeckUI(animatedTransition: false)
                }
            } catch {
                self.activeDeviceFlowProvider = nil
                self.deviceCodePollTask = nil
                let msg = AiService.redactSecret(error.localizedDescription)
                self.oauthStatusNote = "设备码登录失败：\(msg)"
                MarcoHaptics.error()
                if self.isViewLoaded {
                    self.refreshDeckUI(animatedTransition: false)
                    self.showMessage(title: "\(provider.displayNameZh) 设备码登录失败", message: msg)
                }
            }
        }
    }

    private func presentDeviceCodeAlert(
        deviceSession: AiDeviceCodeSession,
        provider: AiOAuthProviderKind
    ) {
        let targetUri = deviceSession.verificationUriComplete.isEmpty
            ? deviceSession.verificationUri
            : deviceSession.verificationUriComplete
        let alert = UIAlertController(
            title: "\(provider.displayNameZh) 设备码授权",
            message: "请在浏览器中打开：\n\(deviceSession.verificationUri)\n\n并输入一次性授权码：\n\(deviceSession.userCode)\n\n本页将在后台自动等待授权完成。",
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "复制授权码并打开浏览器", style: .default) { _ in
            UIPasteboard.general.string = deviceSession.userCode
            if let url = URL(string: targetUri) {
                UIApplication.shared.open(url, options: [:], completionHandler: nil)
            }
        })
        alert.addAction(UIAlertAction(title: "仅复制授权码", style: .default) { _ in
            UIPasteboard.general.string = deviceSession.userCode
        })
        alert.addAction(UIAlertAction(title: "取消授权", style: .cancel) { [weak self] _ in
            self?.cancelActiveDeviceCodePoll(showNotice: false)
        })
        presentAlertSafely(alert)
    }

    private func cancelActiveDeviceCodePoll(showNotice: Bool) {
        deviceCodePollTask?.cancel()
        deviceCodePollTask = nil
        let hadActive = activeDeviceFlowProvider != nil
        activeDeviceFlowProvider = nil
        if hadActive {
            oauthStatusNote = "已取消设备码授权"
            if isViewLoaded {
                refreshDeckUI(animatedTransition: false)
            }
            if showNotice {
                showMessage(title: "已取消授权", message: "设备码后台轮询已停止。")
            }
        }
    }

    private func applyCompletedOAuthTokenBundle(
        _ bundle: AiOAuthTokenBundle,
        provider: AiOAuthProviderKind,
        instanceId: String,
        termsConfirmed: Bool
    ) {
        let instances = loadAllInstances()
        var target = instances.first(where: { $0.id == instanceId })
            ?? ensureOAuthInstance(for: provider)
        if !bundle.accountLabel.isEmpty {
            target.accountLabel = bundle.accountLabel
        }
        if !bundle.apiBaseUrlOverride.isEmpty {
            target.baseUrl = bundle.apiBaseUrlOverride
        }
        if provider == .codex {
            target.appendV1Suffix = false
            let lowerBase = target.baseUrl.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if lowerBase.isEmpty || lowerBase == "https://api.openai.com/v1" || lowerBase == "https://api.openai.com" {
                target.baseUrl = AiOAuthCoordinator.codexBackendBaseUrl
            }
            let legacyPlaceholderModels: Set<String> = ["", "gpt-4o-mini", "gpt-4o", "o3-mini"]
            if legacyPlaceholderModels.contains(target.model.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()) {
                target.model = provider.defaultModel
            }
            if legacyPlaceholderModels.contains(target.fastModel.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()) {
                target.fastModel = provider.defaultFastModel
            }
        }
        if termsConfirmed && target.oauthTermsAcceptedAtMs <= 0 {
            target.oauthTermsAcceptedAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        }
        upsertInstance(target, makeActive: true, enableAiIfReady: true)
        oauthStatusNote = "\(provider.displayNameZh) 授权成功 · 令牌已存入系统 Keychain"
        MarcoHaptics.success()
        let acctSuffix = target.accountLabel.isEmpty ? "" : "\n账号：\(target.accountLabel)"
        showMessage(
            title: "\(provider.displayNameZh) 授权成功",
            message: "已切换至「\(target.name)」并启用 AI 观影能力，令牌仅保存在本机系统 Keychain。\(acctSuffix)"
        )
    }
}

public final class AiFeaturesSubpageViewController: MarcoBaseSettingsTableController {
    private let onDismissed: (() -> Void)?
    private var isHuntingDanmu: Bool = false
    private var danmuHunterNote: String = "AI 规范片名集号 · 并发搜自定弹幕源、弹弹Play 与 B站番剧"
    private var danmuHuntTask: Task<Void, Never>?

    private var isHuntingSubtitle: Bool = false
    private var subtitleHunterNote: String = "公网搜索在线字幕 · 自动解包转码 UTF-8 并可选 AI 双语精译"
    private var subtitleHuntTask: Task<Void, Never>?

    public init(
        store: AppStateStore = .shared,
        onDismissed: (() -> Void)? = nil
    ) {
        self.onDismissed = onDismissed
        super.init(pageTitle: "AI 智能功能中心", store: store)
    }

    deinit {
        danmuHuntTask?.cancel()
        subtitleHuntTask?.cancel()
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleStateOrPrivacyDidChange),
            name: .marcoPrivacyDidChange,
            object: nil
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleStateOrPrivacyDidChange),
            name: .marcoStateDidChange,
            object: nil
        )
        if presentingViewController != nil, navigationController?.viewControllers.first === self {
            navigationItem.rightBarButtonItem = UIBarButtonItem(
                title: "完成",
                style: .done,
                target: self,
                action: #selector(handleModalDoneTapped)
            )
        }
    }

    @objc private func handleModalDoneTapped() {
        let cb = onDismissed
        dismiss(animated: true) {
            cb?()
        }
    }

    @objc private func handleStateOrPrivacyDidChange() {
        guard isViewLoaded else { return }
        tableView.reloadData()
    }

    override func showMessage(title: String, message: String) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "好的", style: .default))
        presentAlertSafely(alert)
    }

    private func updateAiToggle(_ on: Bool, mutation: (inout AiConfig) -> Void) {
        guard store.isAiLabUnlocked else {
            tableView.reloadData()
            promptAiLabPasscodeUnlock()
            return
        }
        var next = store.storage.aiConfig()
        mutation(&next)
        store.storage.saveAiConfig(next)
        NotificationCenter.default.post(name: .marcoStateDidChange, object: store)
    }

    // MARK: - UITableViewDataSource

    public override func numberOfSections(in tableView: UITableView) -> Int { 4 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "总控与智能发现"
        case 1: return "字幕与弹幕增强"
        case 2: return "播放智能诊断"
        case 3: return "AI 实战智能工具"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 {
            guard store.isPrivacySpaceUnlocked else { return nil }
            return "隐私空间安全硬熔断生效中：当前处于隐私空间，所有外部 AI 联网请求与智能检索已被强制拦截。"
        }
        return nil
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 4
        case 1: return 4
        case 2: return 1
        case 3: return 3
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let unlocked = store.isAiLabUnlocked
        let cfg = store.storage.aiConfig()

        switch indexPath.section {
        case 0:
            switch indexPath.row {
            case 0:
                let cell = makeToggleCell(
                    title: "启用 AI 观影能力",
                    subtitle: unlocked ? nil : "需先输入 Ed25519 口令解锁实验室",
                    isOn: unlocked && cfg.enabled
                ) { [weak self] on in
                    self?.updateAiToggle(on) { $0.enabled = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            case 1:
                let cell = makeToggleCell(title: "AI 自然语言语义找片", isOn: unlocked && cfg.nlSearchEnabled) { [weak self] on in
                    self?.updateAiToggle(on) { $0.nlSearchEnabled = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            case 2:
                let cell = makeToggleCell(title: "AI 情绪片单策展", isOn: unlocked && cfg.moodCurationEnabled) { [weak self] on in
                    self?.updateAiToggle(on) { $0.moodCurationEnabled = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            default:
                let cell = makeToggleCell(title: "无剧透观影导览", isOn: unlocked && cfg.spoilerFreeRecapEnabled) { [weak self] on in
                    self?.updateAiToggle(on) { $0.spoilerFreeRecapEnabled = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            }

        case 1:
            switch indexPath.row {
            case 0:
                let cell = makeToggleCell(title: "智能弹幕剧集匹配", isOn: unlocked && cfg.danmuMatchEnabled) { [weak self] on in
                    self?.updateAiToggle(on) { $0.danmuMatchEnabled = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            case 1:
                let cell = makeToggleCell(
                    title: "AI 字幕精译（替换 / 残缺覆盖）",
                    subtitle: "已有匹配字幕可替换为 AI 精译版，残缺字幕直接覆盖",
                    isOn: unlocked && cfg.subtitleTranslateEnabled
                ) { [weak self] on in
                    self?.updateAiToggle(on) { $0.subtitleTranslateEnabled = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            case 2:
                let cell = makeValueCell(
                    title: "AI 字幕精译策略",
                    detail: unlocked ? cfg.subtitleRefinementMode.title : "需先解锁",
                    accessory: .disclosureIndicator
                )
                if !unlocked { applyAiLockedRowAppearance(to: cell) }
                return cell
            default:
                let cell = makeToggleCell(
                    title: "残缺字幕自动直接覆盖",
                    isOn: unlocked && cfg.autoOverwriteIncompleteSubtitles
                ) { [weak self] on in
                    self?.updateAiToggle(on) { $0.autoOverwriteIncompleteSubtitles = on }
                }
                if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
                return cell
            }

        case 2:
            let cell = makeToggleCell(title: "AI 播放异常智能诊断", isOn: unlocked && cfg.smartDiagnosticsEnabled) { [weak self] on in
                self?.updateAiToggle(on) { $0.smartDiagnosticsEnabled = on }
            }
            if !unlocked { applyAiLockedRowAppearance(to: cell, isToggleRow: true) }
            return cell

        default:
            switch indexPath.row {
            case 0:
                let cell = makeSubtitleCell(
                    title: isHuntingDanmu ? "AI 智能弹幕猎手（检索中…）" : "AI 智能弹幕猎手",
                    subtitle: unlocked ? danmuHunterNote : "需先输入 Ed25519 口令解锁",
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.ai.features.danmu_hunter"
                if !unlocked { applyAiLockedRowAppearance(to: cell) }
                return cell

            case 1:
                let cell = makeSubtitleCell(
                    title: isHuntingSubtitle ? "AI 智能字幕猎手（检索与精译中…）" : "AI 智能字幕猎手",
                    subtitle: unlocked ? subtitleHunterNote : "需先输入 Ed25519 口令解锁",
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.ai.features.subtitle_hunter"
                if !unlocked { applyAiLockedRowAppearance(to: cell) }
                return cell

            default:
                let cell = makeSubtitleCell(
                    title: "AI 多格式智能造源工坊",
                    subtitle: unlocked
                        ? "上传 .zip/.py/.js/.json/.txt/.m3u/.md · 6 路并发探活合成导入"
                        : "需先输入 Ed25519 口令解锁",
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.ai.features.source_workshop"
                if !unlocked { applyAiLockedRowAppearance(to: cell) }
                return cell
            }
        }
    }

    // MARK: - UITableViewDelegate

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)

        guard store.isAiLabUnlocked else {
            promptAiLabPasscodeUnlock()
            return
        }

        let tappedCell = tableView.cellForRow(at: indexPath)
        switch (indexPath.section, indexPath.row) {
        case (1, 2):
            let current = store.storage.aiConfig().subtitleRefinementMode
            let sheet = UIAlertController(
                title: "AI 字幕精译策略",
                message: "选择已有匹配字幕与残缺字幕的处理策略",
                preferredStyle: .actionSheet
            )
            for mode in AiSubtitleRefinementMode.allCases {
                let mark = mode == current ? " ✓" : ""
                sheet.addAction(UIAlertAction(title: "\(mode.title)\(mark)", style: .default) { [weak self] _ in
                    self?.updateAiToggle(true) { $0.subtitleRefinementMode = mode }
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            anchorActionSheet(sheet, to: tappedCell)
            present(sheet, animated: true)

        case (3, 0):
            promptSmartDanmuHunter()

        case (3, 1):
            promptSmartSubtitleHunter()

        case (3, 2):
            let vc = AiSourceWorkshopViewController(store: store)
            navigationController?.pushViewController(vc, animated: true)

        default:
            break
        }
    }

    // MARK: - AI Live Tools (Smart Danmu Hunter & Smart Subtitle Hunter)

    private func promptSmartDanmuHunter() {
        guard !isHuntingDanmu else {
            showMessage(title: "正在检索弹幕", message: "AI 智能弹幕猎手正在并发检索中，请稍候。")
            return
        }
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 外部请求与弹幕猎手均被拦截。")
            return
        }

        let alert = UIAlertController(
            title: "AI 智能弹幕猎手",
            message: "输入剧名与集数，AI 将规范片名/别名并并发检索自定弹幕源、弹弹Play 与哔哩哔哩番剧弹幕。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = "剧名（如：三体 / 葬送的芙莉莲）"
            field.clearButtonMode = .whileEditing
        }
        alert.addTextField { field in
            field.placeholder = "集数（默认 1）"
            field.text = "1"
            field.keyboardType = .numberPad
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "开始搜弹幕", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let rawTitle = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !rawTitle.isEmpty else {
                self.showMessage(title: "请输入剧名", message: "剧名不能为空。")
                return
            }
            let rawEp = alert?.textFields?.last?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "1"
            let epIndex = max(1, Int(rawEp) ?? 1)
            self.runSmartDanmuHunter(title: rawTitle, episodeIndex: epIndex)
        })
        presentAlertSafely(alert)
    }

    private func runSmartDanmuHunter(title: String, episodeIndex: Int) {
        danmuHuntTask?.cancel()
        isHuntingDanmu = true
        danmuHunterNote = "正在为《\(title)》第 \(episodeIndex) 集并发搜弹幕…"
        tableView.reloadData()

        let hunter = AiSmartDanmuHunterService(
            aiService: store.aiService,
            danmuService: store.danmuService
        )
        let settings = store.storage.danmuSettings()
        let isPriv = store.isPrivacySpaceUnlocked
        danmuHuntTask = Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.isHuntingDanmu = false
                if self.isViewLoaded {
                    self.tableView.reloadData()
                }
            }
            do {
                let result = try await hunter.huntAndMountComments(
                    rawTitle: title,
                    episodeIndex: episodeIndex,
                    settings: settings,
                    includePublicFallback: true,
                    isPrivateSpace: isPriv
                )
                guard !Task.isCancelled else { return }
                self.danmuHunterNote = result.sourceSummary
                MarcoHaptics.success()

                let sourceLabel = result.selectedCandidate?.sourceKind.labelZh ?? "未命中"
                let seasonPart = result.plan.seasonNumber.map { "第 \($0) 季 · " } ?? ""
                let aiTag = result.plan.usedAiNormalization ? "已启用 AI 规范化" : "本地规则规范化"
                self.showMessage(
                    title: "AI 智能弹幕猎手结果",
                    message: "规范剧名：《\(result.plan.canonicalTitle)》（\(seasonPart)第 \(result.plan.episodeIndex) 集 · \(aiTag)）\n命中来源：\(sourceLabel)\n候选总数：\(result.candidates.count) 条\n拉取弹幕：\(result.comments.count) 条\n\n\(result.sourceSummary)"
                )
            } catch is CancellationError {
                return
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                self.danmuHunterNote = "检索失败：\(msg)"
                MarcoHaptics.error()
                self.showMessage(title: "AI 智能弹幕猎手失败", message: msg)
            }
        }
    }

    private func promptSmartSubtitleHunter() {
        guard !isHuntingSubtitle else {
            showMessage(title: "正在检索字幕", message: "AI 智能字幕猎手正在搜索并精译字幕，请稍候。")
            return
        }
        guard !store.isPrivacySpaceUnlocked else {
            showMessage(title: "隐私空间已熔断", message: "隐私空间解锁期间，所有 AI 外部请求与字幕猎手均被拦截。")
            return
        }

        let alert = UIAlertController(
            title: "AI 智能字幕猎手",
            message: "输入剧名与集数，将并发搜索公网字幕、自动解包转码 UTF-8 并按设置执行 AI 双语精译。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = "剧名（如：沙丘 / 权力的游戏）"
            field.clearButtonMode = .whileEditing
        }
        alert.addTextField { field in
            field.placeholder = "集数（电影可留空，剧集填数字）"
            field.keyboardType = .numberPad
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        alert.addAction(UIAlertAction(title: "开始找字幕", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let rawTitle = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard !rawTitle.isEmpty else {
                self.showMessage(title: "请输入剧名", message: "剧名不能为空。")
                return
            }
            let rawEp = alert?.textFields?.last?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let epIndex: Int? = Int(rawEp).flatMap { $0 > 0 ? $0 : nil }
            self.runSmartSubtitleHunter(title: rawTitle, episodeIndex: epIndex)
        })
        presentAlertSafely(alert)
    }

    private func runSmartSubtitleHunter(title: String, episodeIndex: Int?) {
        subtitleHuntTask?.cancel()
        isHuntingSubtitle = true
        let epText = episodeIndex.map { "第 \($0) 集" } ?? "正片"
        subtitleHunterNote = "正在为《\(title)》（\(epText)）检索并精译字幕…"
        tableView.reloadData()

        let refiner = AiSubtitleRefinementService(aiService: store.aiService)
        let hunter = AiSmartSubtitleHunterService(
            aiService: store.aiService,
            refinementService: refiner
        )
        let cfg = store.storage.aiConfig()
        let isPriv = store.isPrivacySpaceUnlocked
        let assrtToken = store.storage.assrtApiToken(isPrivateSpace: isPriv)
        let openSubtitlesApiKey = store.storage.openSubtitlesApiKey(isPrivateSpace: isPriv)
        subtitleHuntTask = Task { [weak self] in
            guard let self = self else { return }
            defer {
                self.isHuntingSubtitle = false
                if self.isViewLoaded {
                    self.tableView.reloadData()
                }
            }
            do {
                let result = try await hunter.huntAndRefineSubtitle(
                    rawTitle: title,
                    episodeIndex: episodeIndex,
                    enableBilingualRefinement: true,
                    displayStyle: cfg.subtitleDisplayStyle,
                    refinementMode: cfg.subtitleRefinementMode == .off ? .overwriteIncomplete : cfg.subtitleRefinementMode,
                    assrtToken: assrtToken,
                    openSubtitlesApiKey: openSubtitlesApiKey,
                    isPrivateSpace: isPriv
                )
                guard !Task.isCancelled else { return }
                self.subtitleHunterNote = result.sourceSummary
                MarcoHaptics.success()

                let provider = result.selectedCandidate?.provider ?? "公网字幕源"
                let matchedName = result.selectedCandidate?.title ?? result.track.title
                let unpackLabel = result.wasArchiveUnpacked ? "已自动解包压缩包" : "直链字幕文件"
                let refineLabel = result.wasAiRefined ? "已完成 AI 双语精译" : "已转码标准 UTF-8"
                self.showMessage(
                    title: "AI 智能字幕猎手结果",
                    message: "匹配字幕：\(matchedName)\n来源平台：\(provider)\n编码转换：\(result.detectedEncoding) → UTF-8（\(unpackLabel)）\n处理状态：\(refineLabel)\n时间轴条目：\(result.cues.count) 条\n\n\(result.sourceSummary)"
                )
            } catch is CancellationError {
                return
            } catch {
                let msg = AiService.redactSecret(error.localizedDescription)
                self.subtitleHunterNote = "检索失败：\(msg)"
                MarcoHaptics.error()
                self.showMessage(title: "AI 智能字幕猎手失败", message: msg)
            }
        }
    }
}

// MARK: - 8. 外观与主题（Grid Density + Card Subtitle Mode + HomeSectionsOrder + TMDB + Cache）

public final class AppearanceSettingsViewController: MarcoBaseSettingsTableController {
    private static let gridDensityLabels: [(id: String, title: String)] = [
        ("compact", "紧凑（高密度海报）"),
        ("standard", "标准（推荐）"),
        ("comfortable", "舒展（大海报视图）"),
    ]

    private static let cardSubtitleLabels: [(id: String, title: String)] = [
        ("remarks", "更新状态 / 集数"),
        ("year_area", "年份与地区"),
        ("site", "所属片源名称"),
        ("none", "隐藏副标题（极简）"),
    ]

    private let visualDashboard = AppearanceVisualDashboardView()
    private var cacheSizeText = "计算中…"
    private var tmdbConnectivitySummary = "点击检测"
    private var isTestingTmdbConnectivity = false
    private var tmdbConnectivityTask: Task<Void, Never>?

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "外观与首页定制", store: store)
    }

    deinit {
        tmdbConnectivityTask?.cancel()
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onSelectTheme = { [weak self] mode in
            guard let self = self else { return }
            self.store.applyThemeMode(mode, animated: true)
            self.refreshAppearanceDashboard()
            self.tableView.reloadData()
        }
        visualDashboard.onSelectGridDensity = { [weak self] densityId in
            guard let self = self else { return }
            self.store.storage.updatePreferences { $0.gridDensity = densityId }
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.refreshAppearanceDashboard()
            self.tableView.reloadData()
        }
        visualDashboard.onSelectDockStyle = { [weak self] style in
            guard let self = self else { return }
            self.store.savePlaybackPreferences { $0.iosBottomDockStyle = style }
            self.refreshAppearanceDashboard()
            self.tableView.reloadData()
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.appearance.visual_dashboard")
        refreshAppearanceDashboard()
        refreshCacheSize()
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshAppearanceDashboard()
        tableView.reloadData()
    }

    private func refreshAppearanceDashboard() {
        guard isViewLoaded else { return }
        visualDashboard.update(with: store.storage.preferences())
        resizeVisualDashboardHeaderIfNeeded(force: true)
    }

    private func refreshCacheSize() {
        PosterImageLoader.shared.diskCacheByteCount { [weak self] bytes in
            self?.cacheSizeText = ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
            self?.tableView.reloadData()
        }
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 4 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "深浅外观模式"
        case 1: return "首页排版与海报网格"
        case 2: return "片方艺术字标与高清剧照"
        case 3: return "图像与规则缓存"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        switch section {
        case 2:
            return "可选填写个人 TMDB v3 API Key 及自建 API / 图片镜像以加速高清 clearlogo 透明片名与分集剧照加载；留空默认官方直连与内置加密 DoH 加速（3.2 秒探测，连续 3 次失败熔断），绝不内置第三方密钥。"
        default:
            return nil
        }
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 3
        case 1: return 6
        case 2: return 4
        case 3: return 1
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let prefs = store.storage.preferences()
        if indexPath.section == 0 && indexPath.row == 0 {
            visualDashboard.update(with: prefs)
        }

        switch indexPath.section {
        case 0:
            let modes: [(AppThemeMode, String, String, UIColor)] = [
                (.system, "跟随系统", "circle.lefthalf.fill", UIColor(red: 0.34, green: 0.44, blue: 0.86, alpha: 1.0)),
                (.light, "浅色外观（纯白卡片）", "sun.max.fill", UIColor(red: 0.94, green: 0.62, blue: 0.12, alpha: 1.0)),
                (.dark, "深色影院（曜石黑）", "moon.stars.fill", UIColor(red: 0.24, green: 0.28, blue: 0.44, alpha: 1.0)),
            ]
            let entry = modes[indexPath.row]
            return makeIconValueCell(
                title: entry.1,
                symbol: entry.2,
                tint: entry.3,
                accessory: prefs.appThemeMode == entry.0 ? .checkmark : .none
            )

        case 1:
            switch indexPath.row {
            case 0:
                let hidden = Set(prefs.homeSectionHidden)
                let visibleCount = prefs.effectiveHomeSectionOrder().filter { key in
                    if hidden.contains(key) { return false }
                    if key == "mounted_libraries" && !prefs.isMountedLibrariesVisibleOnHome { return false }
                    return true
                }.count
                return makeIconValueCell(
                    title: "首页板块开关与顺序",
                    detail: "已显示 \(visibleCount) 项",
                    symbol: "square.grid.2x2.fill",
                    tint: UIColor(red: 0.14, green: 0.54, blue: 0.92, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 1:
                let opts = prefs.heroMetadataDisplayOptions
                let ratingsOn = [
                    opts.showDoubanRating,
                    opts.showTmdbRating,
                    opts.showRottenTomatoesRating,
                    opts.showRtAudienceRating,
                    opts.showImdbRating,
                    opts.showMetacriticRating,
                    opts.showTraktRating,
                    opts.showLetterboxdRating,
                ].filter { $0 }.count
                let metaOn = [opts.showMediaCategory, opts.showCountryArea, opts.showGenres, opts.showYear].filter { $0 }.count
                let cell = makeIconValueCell(
                    title: "首页推荐铭牌与评分数据源",
                    detail: "评分 \(ratingsOn)/8 · 信息 \(metaOn)/4",
                    symbol: "star.bubble.fill",
                    tint: UIColor(red: 0.90, green: 0.58, blue: 0.12, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.home.hero_ratings"
                return cell
            case 2:
                let cell = makeIconToggleCell(
                    title: "首页显示「我的资源库」",
                    subtitle: "关闭后仍可在底部「我的」标签访问已挂载媒体库",
                    symbol: "folder.fill",
                    tint: UIColor(red: 0.34, green: 0.38, blue: 0.84, alpha: 1.0),
                    isOn: prefs.isMountedLibrariesVisibleOnHome
                ) { [weak self] isOn in
                    guard let self = self else { return }
                    self.store.savePlaybackPreferences { $0.setMountedLibrariesVisibleOnHome(isOn) }
                    if self.tableView.window != nil {
                        self.tableView.reloadRows(at: [IndexPath(row: 0, section: 1)], with: .none)
                    } else {
                        self.tableView.reloadData()
                    }
                }
                cell.accessibilityIdentifier = "marco.settings.home.show_mounted_libraries"
                return cell
            case 3:
                let label = Self.gridDensityLabels.first(where: { $0.id == prefs.gridDensity })?.title ?? "标准（推荐）"
                return makeIconValueCell(
                    title: "海报网格密度",
                    detail: label,
                    symbol: "rectangle.grid.3x2.fill",
                    tint: UIColor(red: 0.16, green: 0.66, blue: 0.48, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            case 4:
                let label = Self.cardSubtitleLabels.first(where: { $0.id == prefs.cardSubtitleMode })?.title ?? "更新状态 / 集数"
                return makeIconValueCell(
                    title: "卡片副标题模式",
                    detail: label,
                    symbol: "text.below.photo.fill",
                    tint: UIColor(red: 0.56, green: 0.36, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
            default:
                let cell = makeIconValueCell(
                    title: "底部导航栏样式",
                    detail: prefs.iosBottomDockStyle.displayTitle,
                    symbol: "dock.rectangle",
                    tint: UIColor(red: 0.18, green: 0.56, blue: 0.86, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.appearance.bottom_dock_style"
                return cell
            }

        case 2:
            switch indexPath.row {
            case 0:
                let configured = store.storage.hasTmdbApiKey
                let cell = makeIconValueCell(
                    title: "个人 TMDB API Key（可选）",
                    detail: configured ? "已配置" : "未填写（免 Key 模式）",
                    symbol: "key.fill",
                    tint: UIColor(red: 0.08, green: 0.62, blue: 0.72, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.detailTextLabel?.textColor = configured ? MarcoColors.success : MarcoColors.secondaryText
                return cell

            case 1:
                let apiMirror = store.storage.tmdbApiMirror()
                let cell = makeIconValueCell(
                    title: "TMDB API 镜像（可选）",
                    detail: apiMirror.isEmpty ? "官方直连（3.2s / 连续 3 次失败熔断）" : apiMirror,
                    symbol: "network",
                    tint: UIColor(red: 0.14, green: 0.52, blue: 0.88, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.detailTextLabel?.lineBreakMode = .byTruncatingMiddle
                cell.detailTextLabel?.textColor = apiMirror.isEmpty ? MarcoColors.secondaryText : MarcoColors.success
                return cell

            case 2:
                let imageMirror = store.storage.tmdbImageMirror()
                let cell = makeIconValueCell(
                    title: "TMDB 图片镜像（可选）",
                    detail: imageMirror.isEmpty ? "官方直连（w1280/w500）" : imageMirror,
                    symbol: "photo.on.rectangle.angled",
                    tint: UIColor(red: 0.44, green: 0.36, blue: 0.86, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.detailTextLabel?.lineBreakMode = .byTruncatingMiddle
                cell.detailTextLabel?.textColor = imageMirror.isEmpty ? MarcoColors.secondaryText : MarcoColors.success
                return cell

            default:
                let cell = makeIconValueCell(
                    title: "测试 TMDB 连通性（API / 反代 / 图床）",
                    detail: isTestingTmdbConnectivity ? "检测中…" : tmdbConnectivitySummary,
                    symbol: "waveform.path.ecg",
                    tint: UIColor(red: 0.16, green: 0.64, blue: 0.44, alpha: 1.0),
                    accessory: .disclosureIndicator
                )
                cell.accessibilityIdentifier = "marco.settings.tmdb.test_connectivity"
                cell.detailTextLabel?.lineBreakMode = .byTruncatingMiddle
                if tmdbConnectivitySummary.contains("✕") {
                    cell.detailTextLabel?.textColor = MarcoColors.destructive
                } else if tmdbConnectivitySummary.contains("✓") {
                    cell.detailTextLabel?.textColor = MarcoColors.success
                } else {
                    cell.detailTextLabel?.textColor = MarcoColors.secondaryText
                }
                return cell
            }

        default:
            return makeIconValueCell(
                title: "清理海报与广告拦截缓存",
                detail: cacheSizeText,
                symbol: "trash.fill",
                tint: UIColor(red: 0.86, green: 0.32, blue: 0.30, alpha: 1.0),
                accessory: .disclosureIndicator
            )
        }
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        let tappedCell = tableView.cellForRow(at: indexPath)

        switch (indexPath.section, indexPath.row) {
        case (0, _):
            let modes: [AppThemeMode] = [.system, .light, .dark]
            store.applyThemeMode(modes[indexPath.row], animated: true)
            tableView.reloadData()

        case (1, 0):
            let orderVC = HomeSectionsOrderViewController(store: store)
            navigationController?.pushViewController(orderVC, animated: true)

        case (1, 1):
            let heroRatingsVC = HeroRatingsSettingsViewController(store: store)
            navigationController?.pushViewController(heroRatingsVC, animated: true)

        case (1, 2):
            break

        case (1, 3):
            let sheet = UIAlertController(title: "选择海报网格密度", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for item in Self.gridDensityLabels {
                sheet.addAction(UIAlertAction(title: item.title, style: .default) { [weak self] _ in
                    guard let self = self else { return }
                    self.store.storage.updatePreferences { $0.gridDensity = item.id }
                    NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                    self.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (1, 4):
            let sheet = UIAlertController(title: "选择卡片副标题模式", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for item in Self.cardSubtitleLabels {
                sheet.addAction(UIAlertAction(title: item.title, style: .default) { [weak self] _ in
                    guard let self = self else { return }
                    self.store.storage.updatePreferences { $0.cardSubtitleMode = item.id }
                    NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                    self.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (1, 5):
            let sheet = UIAlertController(
                title: "选择底部导航栏样式",
                message: "仅作用于 iPhone 及紧凑竖屏底部栏，切换后即时生效。",
                preferredStyle: .actionSheet
            )
            anchorActionSheet(sheet, to: tappedCell)
            for style in IosBottomDockStyle.allCases {
                sheet.addAction(UIAlertAction(title: style.displayTitle, style: .default) { [weak self] _ in
                    guard let self = self else { return }
                    self.store.storage.updatePreferences { $0.iosBottomDockStyle = style }
                    NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                    self.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case (2, 0):
            promptTmdbApiKey()

        case (2, 1):
            promptTmdbApiMirror()

        case (2, 2):
            promptTmdbImageMirror()

        case (2, 3):
            runTmdbConnectivityTest()

        case (3, 0):
            DohResolver.shared.clearCache()
            TmdbNetworkCoordinator.shared.resetCircuitBreakers()
            StylizedTitleLogoService.shared.clearAllCaches()
            CinemaDepthTitleView.clearAllDecodedLogoCaches()
            PosterImageLoader.shared.clearAllCaches { [weak self] in
                HeadlessMediaWebSniffer.clearAdBlockCache {
                    self?.refreshCacheSize()
                    self?.showMessage(title: "已清理", message: "海报磁盘缓存、艺术字标缓存与广告拦截规则缓存已清空。")
                }
            }

        default:
            break
        }
    }

    private func validatedMirrorBaseUrl(_ raw: String, kind: TmdbHostKind) -> String? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return ""
        }
        guard !trimmed.contains(where: { $0.isWhitespace }) else {
            return nil
        }
        let candidate = trimmed.contains("://") ? trimmed : "https://\(trimmed)"
        guard let comps = URLComponents(string: candidate),
              let scheme = comps.scheme?.lowercased(),
              (scheme == "http" || scheme == "https"),
              let host = comps.host?.trimmingCharacters(in: .whitespacesAndNewlines),
              !host.isEmpty,
              (host.contains(".") || host.contains(":") || host.lowercased() == "localhost")
        else {
            return nil
        }
        switch kind {
        case .api:
            return TmdbNetworkCoordinator.normalizeApiMirrorBaseUrl(candidate)
        case .image:
            return TmdbNetworkCoordinator.normalizeImageMirrorBaseUrl(candidate)
        }
    }

    private func runTmdbConnectivityTest() {
        guard !isTestingTmdbConnectivity else { return }
        isTestingTmdbConnectivity = true
        tmdbConnectivitySummary = "检测中…"
        tableView.reloadSections(IndexSet(integer: 2), with: .none)

        let apiKey = store.storage.tmdbApiKey()
        let storage = store.storage
        tmdbConnectivityTask?.cancel()
        tmdbConnectivityTask = Task { [weak self] in
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 6
            cfg.timeoutIntervalForResource = 12
            let probeSession = URLSession(configuration: cfg)
            defer { probeSession.finishTasksAndInvalidate() }

            let report = await TmdbNetworkCoordinator.shared.testConnectivity(
                apiKey: apiKey,
                session: probeSession,
                storage: storage
            )
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self = self else { return }
                self.isTestingTmdbConnectivity = false
                self.tmdbConnectivitySummary = report.summaryText
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
                let title = (report.apiOk && report.imageOk)
                    ? "TMDB 连通正常"
                    : "TMDB 连通性诊断"
                let detail = """
                API 通道：\(report.apiMessage)（\(report.apiRoute)，\(report.apiLatencyMs)ms）
                图床通道：\(report.imageMessage)（\(report.imageRoute)，\(report.imageLatencyMs)ms）
                """
                self.showMessage(title: title, message: detail)
            }
        }
    }

    private func promptTmdbApiKey() {
        let hasKey = store.storage.hasTmdbApiKey
        let alert = UIAlertController(
            title: "个人 TMDB API Key（可选）",
            message: "可选填写个人 TMDB v3 API Key 以优先拉取高清官方 clearlogo 透明片名与分集剧照；密钥仅加密存储于系统 Keychain，留空也可免 Key 自动匹配。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = hasKey ? "已配置（重新输入以覆盖）" : "输入 TMDB v3 API Key"
            field.isSecureTextEntry = true
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if hasKey {
            alert.addAction(UIAlertAction(title: "清除", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.saveTmdbApiKey("")
                self.tmdbConnectivitySummary = "点击检测"
                DohResolver.shared.clearCache()
                TmdbNetworkCoordinator.shared.resetCircuitBreakers()
                StylizedTitleLogoService.shared.clearAllCaches()
                CinemaDepthTitleView.clearAllDecodedLogoCaches()
                PosterImageLoader.shared.clearTransientFailureCachesForRefresh()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            self.store.storage.saveTmdbApiKey(raw)
            self.tmdbConnectivitySummary = "点击检测"
            DohResolver.shared.clearCache()
            TmdbNetworkCoordinator.shared.resetCircuitBreakers()
            StylizedTitleLogoService.shared.clearAllCaches()
            CinemaDepthTitleView.clearAllDecodedLogoCaches()
            PosterImageLoader.shared.clearTransientFailureCachesForRefresh()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
        })
        present(alert, animated: true)
    }

    private func promptTmdbApiMirror() {
        let current = store.storage.tmdbApiMirror()
        let alert = UIAlertController(
            title: "TMDB API 镜像（可选）",
            message: "填写您自建的 TMDB API 反向代理域名或根地址（自动补全 https:// 并剔除多余 /3 后缀；留空恢复官方直连与 3.2s 探测、连续 3 次失败自动熔断）。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = "https://tmdb-api.example"
            field.text = current
            field.keyboardType = .URL
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if !current.isEmpty {
            alert.addAction(UIAlertAction(title: "恢复官方直连", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.setTmdbMirrors(
                    apiMirror: "",
                    imageMirror: self.store.storage.tmdbImageMirror()
                )
                self.tmdbConnectivitySummary = "点击检测"
                DohResolver.shared.clearCache()
                TmdbNetworkCoordinator.shared.resetCircuitBreakers()
                StylizedTitleLogoService.shared.clearAllCaches()
                CinemaDepthTitleView.clearAllDecodedLogoCaches()
                PosterImageLoader.shared.clearTransientFailureCachesForRefresh()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text ?? ""
            guard let normalized = self.validatedMirrorBaseUrl(raw, kind: .api) else {
                self.showMessage(
                    title: "镜像地址格式无效",
                    message: "请输入有效的反代域名或 http(s):// 地址，或留空恢复官方直连。"
                )
                return
            }
            self.store.storage.setTmdbMirrors(
                apiMirror: normalized,
                imageMirror: self.store.storage.tmdbImageMirror()
            )
            self.tmdbConnectivitySummary = "点击检测"
            DohResolver.shared.clearCache()
            TmdbNetworkCoordinator.shared.resetCircuitBreakers()
            StylizedTitleLogoService.shared.clearAllCaches()
            CinemaDepthTitleView.clearAllDecodedLogoCaches()
            PosterImageLoader.shared.clearTransientFailureCachesForRefresh()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
        })
        present(alert, animated: true)
    }

    private func promptTmdbImageMirror() {
        let current = store.storage.tmdbImageMirror()
        let alert = UIAlertController(
            title: "TMDB 图片镜像（可选）",
            message: "填写您自建的 TMDB 图片反向代理域名或根地址（自动补全 https:// 并剔除多余 /t/p 后缀；留空恢复官方直连 w1280/w500）。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = "https://tmdb-img.example"
            field.text = current
            field.keyboardType = .URL
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if !current.isEmpty {
            alert.addAction(UIAlertAction(title: "恢复官方直连", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.setTmdbMirrors(
                    apiMirror: self.store.storage.tmdbApiMirror(),
                    imageMirror: ""
                )
                self.tmdbConnectivitySummary = "点击检测"
                DohResolver.shared.clearCache()
                TmdbNetworkCoordinator.shared.resetCircuitBreakers()
                StylizedTitleLogoService.shared.clearAllCaches()
                CinemaDepthTitleView.clearAllDecodedLogoCaches()
                PosterImageLoader.shared.clearTransientFailureCachesForRefresh()
                PosterImageLoader.shared.clearAllCaches { [weak self] in
                    self?.refreshCacheSize()
                }
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text ?? ""
            guard let normalized = self.validatedMirrorBaseUrl(raw, kind: .image) else {
                self.showMessage(
                    title: "镜像地址格式无效",
                    message: "请输入有效的反代域名或 http(s):// 地址，或留空恢复官方直连。"
                )
                return
            }
            self.store.storage.setTmdbMirrors(
                apiMirror: self.store.storage.tmdbApiMirror(),
                imageMirror: normalized
            )
            self.tmdbConnectivitySummary = "点击检测"
            DohResolver.shared.clearCache()
            TmdbNetworkCoordinator.shared.resetCircuitBreakers()
            StylizedTitleLogoService.shared.clearAllCaches()
            CinemaDepthTitleView.clearAllDecodedLogoCaches()
            PosterImageLoader.shared.clearTransientFailureCachesForRefresh()
            PosterImageLoader.shared.clearAllCaches { [weak self] in
                self?.refreshCacheSize()
            }
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
        })
        present(alert, animated: true)
    }
}

// MARK: - 8B. 评分铭牌与多源 API 线路（8 项权威评分 + 剧集元数据 + TMDB / MDBList / OMDb / Trakt 自配 API 与反代镜像）

public final class HeroRatingsSettingsViewController: MarcoBaseSettingsTableController {
    private static let routePriorityOptions: [(id: String, title: String, subtitle: String)] = [
        ("auto", "自动均衡（推荐）", "MDBList 聚合为主，缺失字段自动由 OMDb 与 Trakt 补全"),
        ("mdblist_first", "MDBList 优先", "优先通过 MDBList 单次拉取烂番茄 / IMDb / Metacritic / Trakt / Letterboxd"),
        ("omdb_first", "OMDb 优先", "优先直连 OMDb 获取 IMDb / 烂番茄 / Metacritic，再由 MDBList 与 Trakt 补充"),
    ]

    private let visualDashboard = HeroRatingsVisualDashboardView()
    private var tmdbConnectivitySummary = ""
    private var isTestingTmdbConnectivity = false
    private var tmdbConnectivityTask: Task<Void, Never>?

    private var mdblistConnectivitySummary = ""
    private var isTestingMdblistConnectivity = false
    private var mdblistConnectivityTask: Task<Void, Never>?

    private var omdbConnectivitySummary = ""
    private var isTestingOmdbConnectivity = false
    private var omdbConnectivityTask: Task<Void, Never>?

    private var traktConnectivitySummary = ""
    private var isTestingTraktConnectivity = false
    private var traktConnectivityTask: Task<Void, Never>?

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "评分铭牌与 API 线路", store: store)
    }

    deinit {
        tmdbConnectivityTask?.cancel()
        mdblistConnectivityTask?.cancel()
        omdbConnectivityTask?.cancel()
        traktConnectivityTask?.cancel()
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onToggleMetricIndex = { [weak self] idx in
            guard let self = self else { return }
            self.store.savePlaybackPreferences { prefs in
                switch idx {
                case 0: prefs.heroShowDoubanRating.toggle()
                case 1: prefs.heroShowTmdbRating.toggle()
                case 2: prefs.heroShowRottenTomatoesRating.toggle()
                case 3: prefs.heroShowRtAudienceRating.toggle()
                case 4: prefs.heroShowImdbRating.toggle()
                case 5: prefs.heroShowMetacriticRating.toggle()
                case 6: prefs.heroShowTraktRating.toggle()
                default: prefs.heroShowLetterboxdRating.toggle()
                }
            }
            self.refreshHeroRatingsDashboard()
            self.tableView.reloadData()
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.hero.visual_dashboard")
        refreshHeroRatingsDashboard()
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleRatingsStateDidChange),
            name: .marcoStateDidChange,
            object: nil
        )
    }

    @objc private func handleRatingsStateDidChange() {
        guard isViewLoaded else { return }
        refreshHeroRatingsDashboard()
    }

    private func refreshHeroRatingsDashboard() {
        guard isViewLoaded else { return }
        visualDashboard.update(
            prefs: store.storage.preferences(),
            hasTmdbKey: store.storage.hasTmdbApiKey,
            hasMdblistKey: store.storage.hasMdblistApiKey,
            hasOmdbKey: store.storage.hasOmdbApiKey,
            hasTraktId: store.storage.hasTraktClientId
        )
        resizeVisualDashboardHeaderIfNeeded(force: true)
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshHeroRatingsDashboard()
        tableView.reloadData()
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 3 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "首页评分铭牌显示（8 项权威指数）"
        case 1: return "首页剧集信息展示"
        case 2: return "评分 API 线路与自配密钥"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        switch section {
        case 0:
            return "关闭任意开关后立即隐藏对应无框铭牌，并跳过冗余接口查询。"
        case 1:
            return "自由组合首页大海报底部的剧集类别、地区、类型与上映年份。"
        case 2:
            return "点击任意数据源即可弹窗配置个人免费 API Key、自定义反代镜像与一键测通。所有密钥仅加密存于本机 Apple Keychain，绝不上传第三方。"
        default:
            return nil
        }
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 8
        case 1: return 4
        case 2: return 7
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let prefs = store.storage.preferences()
        if indexPath.section == 0 && indexPath.row == 0 {
            refreshHeroRatingsDashboard()
        }

        switch indexPath.section {
        case 0:
            return makeRatingToggleRow(indexPath.row, prefs: prefs)

        case 1:
            return makeTaxonomyToggleRow(indexPath.row, prefs: prefs)

        default:
            return makeApiRouteRow(indexPath.row)
        }
    }

    private func makeRatingToggleRow(_ row: Int, prefs: PlaybackPreferences) -> UITableViewCell {
        switch row {
        case 0:
            let cell = makeToggleCell(
                title: "豆瓣评分",
                subtitle: "免登录免 Key · 自动直连豆瓣公开元数据",
                isOn: prefs.heroShowDoubanRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowDoubanRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "豆",
                background: UIColor(red: 0.00, green: 0.68, blue: 0.28, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.douban"
            return cell

        case 1:
            let cell = makeToggleCell(
                title: "TMDB 评分",
                subtitle: store.storage.hasTmdbApiKey ? "官方高速直连 · 已配 API Key" : "内置免 Key 兜底 · 可配个人 Key 提速",
                isOn: prefs.heroShowTmdbRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowTmdbRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "TM",
                background: UIColor(red: 0.01, green: 0.62, blue: 0.78, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.tmdb"
            return cell

        case 2:
            let hasRoute = store.storage.hasMdblistApiKey || store.storage.hasOmdbApiKey
            let cell = makeToggleCell(
                title: "烂番茄新鲜度（Tomatometer）",
                subtitle: hasRoute ? "专业影评指数 · MDBList / OMDb 已就绪" : "默认免 Key 匹配 · 建议下方配置 MDBList 或 OMDb Key",
                isOn: prefs.heroShowRottenTomatoesRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowRottenTomatoesRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "RT",
                background: UIColor(red: 0.88, green: 0.16, blue: 0.18, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.rt"
            return cell

        case 3:
            let cell = makeToggleCell(
                title: "烂番茄爆米花（Popcornmeter）",
                subtitle: store.storage.hasMdblistApiKey ? "观众好评度 · MDBList 稳定直连" : "需在下方配置免费 MDBList API Key",
                isOn: prefs.heroShowRtAudienceRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowRtAudienceRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "爆",
                background: UIColor(red: 0.94, green: 0.66, blue: 0.10, alpha: 1.0),
                foreground: UIColor(red: 0.16, green: 0.11, blue: 0.02, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.rt_audience"
            return cell

        case 4:
            let hasRoute = store.storage.hasMdblistApiKey || store.storage.hasOmdbApiKey
            let cell = makeToggleCell(
                title: "IMDb 评分",
                subtitle: hasRoute ? "全球影库均分 · MDBList / OMDb 已就绪" : "支持 MDBList 或 OMDb 免费 Key 稳定获取",
                isOn: prefs.heroShowImdbRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowImdbRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "IM",
                background: UIColor(red: 0.96, green: 0.77, blue: 0.09, alpha: 1.0),
                foreground: .black
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.imdb"
            return cell

        case 5:
            let hasRoute = store.storage.hasMdblistApiKey || store.storage.hasOmdbApiKey
            let cell = makeToggleCell(
                title: "Metacritic 媒体均分",
                subtitle: hasRoute ? "权威媒体百分制 · MDBList / OMDb 已就绪" : "支持 MDBList 或 OMDb 免费 Key 获取",
                isOn: prefs.heroShowMetacriticRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowMetacriticRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "MC",
                background: UIColor(red: 0.24, green: 0.66, blue: 0.26, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.metacritic"
            return cell

        case 6:
            let hasRoute = store.storage.hasTraktClientId || store.storage.hasMdblistApiKey
            let cell = makeToggleCell(
                title: "Trakt 观众指数",
                subtitle: hasRoute ? "剧迷社区好评率 · Trakt / MDBList 已就绪" : "支持配置 Trakt Client ID 或 MDBList Key",
                isOn: prefs.heroShowTraktRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowTraktRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "TK",
                background: UIColor(red: 0.90, green: 0.20, blue: 0.24, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.trakt"
            return cell

        default:
            let cell = makeToggleCell(
                title: "Letterboxd 影迷评分",
                subtitle: store.storage.hasMdblistApiKey ? "5 分制影迷口碑 · MDBList 已就绪" : "配置免费 MDBList API Key 后自动显示",
                isOn: prefs.heroShowLetterboxdRating
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowLetterboxdRating = isOn }
            }
            cell.imageView?.image = makeMetricBadgeImage(
                monogram: "LB",
                background: UIColor(red: 0.16, green: 0.56, blue: 0.72, alpha: 1.0)
            )
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.letterboxd"
            return cell
        }
    }

    private func makeTaxonomyToggleRow(_ row: Int, prefs: PlaybackPreferences) -> UITableViewCell {
        switch row {
        case 0:
            let cell = makeIconToggleCell(
                title: "剧集类别",
                subtitle: "电影 / 剧集 / 动漫 / 综艺 / 纪录片",
                symbol: "film.fill",
                tint: UIColor(red: 0.20, green: 0.52, blue: 0.92, alpha: 1.0),
                isOn: prefs.heroShowMediaCategory
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowMediaCategory = isOn }
            }
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.category"
            return cell

        case 1:
            let cell = makeIconToggleCell(
                title: "国家地区",
                subtitle: "中国大陆 / 美国 / 日本 / 韩国 / 英国",
                symbol: "globe",
                tint: UIColor(red: 0.14, green: 0.66, blue: 0.50, alpha: 1.0),
                isOn: prefs.heroShowCountryArea
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowCountryArea = isOn }
            }
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.area"
            return cell

        case 2:
            let cell = makeIconToggleCell(
                title: "剧集类型",
                subtitle: "科幻 · 悬疑 · 动作 · 喜剧",
                symbol: "tag.fill",
                tint: UIColor(red: 0.56, green: 0.36, blue: 0.88, alpha: 1.0),
                isOn: prefs.heroShowGenres
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowGenres = isOn }
            }
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.genres"
            return cell

        default:
            let cell = makeIconToggleCell(
                title: "上映年份",
                subtitle: "如：2026",
                symbol: "calendar",
                tint: UIColor(red: 0.90, green: 0.50, blue: 0.14, alpha: 1.0),
                isOn: prefs.heroShowYear
            ) { [weak self] isOn in
                self?.store.savePlaybackPreferences { $0.heroShowYear = isOn }
            }
            cell.accessibilityIdentifier = "marco.settings.hero.toggle.year"
            return cell
        }
    }

    private func makeApiRouteRow(_ row: Int) -> UITableViewCell {
        switch row {
        case 0:
            let currentId = store.storage.ratingApiRoutePriority()
            let currentTitle = Self.routePriorityOptions.first(where: { $0.id == currentId })?.title ?? "自动均衡（推荐）"
            let cell = makeIconValueCell(
                title: "评分聚合路由优先级",
                detail: currentTitle,
                symbol: "arrow.triangle.branch",
                tint: UIColor(red: 0.34, green: 0.42, blue: 0.90, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.accessibilityIdentifier = "marco.settings.hero.route_priority"
            return cell

        case 1:
            let hasKey = store.storage.hasTmdbApiKey
            let hasMirror = !store.storage.tmdbApiMirror().isEmpty
            let status: String = {
                if isTestingTmdbConnectivity { return "检测中…" }
                if !tmdbConnectivitySummary.isEmpty { return tmdbConnectivitySummary }
                if hasKey && hasMirror { return "已配 Key · 自建镜像" }
                if hasKey { return "已配 Key" }
                if hasMirror { return "免 Key · 自建镜像" }
                return "免 Key 兜底"
            }()
            let cell = makeIconValueCell(
                title: "TMDB 线路（Key / 反代 / 测通）",
                detail: status,
                symbol: "tv.fill",
                tint: UIColor(red: 0.01, green: 0.62, blue: 0.78, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = statusColor(for: status, isConfigured: hasKey || hasMirror)
            cell.accessibilityIdentifier = "marco.settings.hero.tmdb_key"
            return cell

        case 2:
            let hasKey = store.storage.hasMdblistApiKey
            let hasMirror = !store.storage.mdblistApiMirror().isEmpty
            let status: String = {
                if isTestingMdblistConnectivity { return "检测中…" }
                if !mdblistConnectivitySummary.isEmpty { return mdblistConnectivitySummary }
                if hasKey && hasMirror { return "已配 Key · 自建镜像" }
                if hasKey { return "已配 Key" }
                return "未填写（点击配置）"
            }()
            let cell = makeIconValueCell(
                title: "MDBList 聚合线路（烂番茄/IMDb/MC/LB）",
                detail: status,
                symbol: "flame.fill",
                tint: UIColor(red: 0.88, green: 0.18, blue: 0.22, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = statusColor(for: status, isConfigured: hasKey)
            cell.accessibilityIdentifier = "marco.settings.hero.mdblist_key"
            return cell

        case 3:
            let hasKey = store.storage.hasOmdbApiKey
            let hasMirror = !store.storage.omdbApiMirror().isEmpty
            let status: String = {
                if isTestingOmdbConnectivity { return "检测中…" }
                if !omdbConnectivitySummary.isEmpty { return omdbConnectivitySummary }
                if hasKey && hasMirror { return "已配 Key · 自建镜像" }
                if hasKey { return "已配 Key" }
                return "未填写（点击配置）"
            }()
            let cell = makeIconValueCell(
                title: "OMDb 独立线路（IMDb/烂番茄/MC）",
                detail: status,
                symbol: "film.fill",
                tint: UIColor(red: 0.90, green: 0.62, blue: 0.10, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = statusColor(for: status, isConfigured: hasKey)
            cell.accessibilityIdentifier = "marco.settings.hero.omdb_key"
            return cell

        case 4:
            let hasClient = store.storage.hasTraktClientId
            let hasMirror = !store.storage.traktApiMirror().isEmpty
            let status: String = {
                if isTestingTraktConnectivity { return "检测中…" }
                if !traktConnectivitySummary.isEmpty { return traktConnectivitySummary }
                if hasClient && hasMirror { return "已配 ID · 自建镜像" }
                if hasClient { return "已配 Client ID" }
                return "未填写（点击配置）"
            }()
            let cell = makeIconValueCell(
                title: "Trakt 独立线路（Trakt 评分）",
                detail: status,
                symbol: "chart.bar.fill",
                tint: UIColor(red: 0.86, green: 0.22, blue: 0.30, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = statusColor(for: status, isConfigured: hasClient)
            cell.accessibilityIdentifier = "marco.settings.hero.trakt_key"
            return cell

        case 5:
            let cell = makeIconValueCell(
                title: "豆瓣公开评分通道",
                detail: "免 Key 已就绪",
                symbol: "leaf.fill",
                tint: UIColor(red: 0.00, green: 0.68, blue: 0.28, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = MarcoColors.success
            cell.accessibilityIdentifier = "marco.settings.hero.douban_status"
            return cell

        default:
            let cell = makeIconValueCell(
                title: "免费 API Key 申请与线路指引",
                detail: "查看步骤",
                symbol: "book.closed.fill",
                tint: UIColor(red: 0.14, green: 0.50, blue: 0.92, alpha: 1.0),
                accessory: .disclosureIndicator
            )
            cell.accessibilityIdentifier = "marco.settings.hero.datasource_guide"
            return cell
        }
    }

    private func statusColor(for text: String, isConfigured: Bool) -> UIColor {
        if text.contains("✕") { return MarcoColors.destructive }
        if text.contains("✓") || isConfigured { return MarcoColors.success }
        return MarcoColors.secondaryText
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        guard indexPath.section == 2 else { return }
        let tappedCell = tableView.cellForRow(at: indexPath)

        switch indexPath.row {
        case 0:
            presentRoutePrioritySheet(sourceView: tappedCell)
        case 1:
            presentTmdbRouteSheet(sourceView: tappedCell)
        case 2:
            presentMdblistRouteSheet(sourceView: tappedCell)
        case 3:
            presentOmdbRouteSheet(sourceView: tappedCell)
        case 4:
            presentTraktRouteSheet(sourceView: tappedCell)
        case 5:
            showMessage(
                title: "豆瓣评分（免登录免 Key）",
                message: "豆瓣评分通道已内置公开元数据直连，无需登录豆瓣账号也无需填写 API Key，会自动识别译名别名并补全豆瓣评分、国家地区、剧集类别与剧集类型。"
            )
        default:
            showDataSourceGuide()
        }
    }

    // MARK: - Route Priority & Per-Provider Action Sheets

    private func presentRoutePrioritySheet(sourceView: UIView?) {
        let current = store.storage.ratingApiRoutePriority()
        let sheet = UIAlertController(
            title: "选择评分聚合路由优先级",
            message: "决定首页大海报多评分指标（烂番茄、IMDb、Metacritic、Trakt、Letterboxd）的优先查询顺序。",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        for opt in Self.routePriorityOptions {
            let prefix = (opt.id == current) ? "✓ " : ""
            sheet.addAction(UIAlertAction(title: "\(prefix)\(opt.title)", style: .default) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.setRatingApiRoutePriority(opt.id)
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
            })
        }
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    private func presentTmdbRouteSheet(sourceView: UIView?) {
        let hasKey = store.storage.hasTmdbApiKey
        let mirror = store.storage.tmdbApiMirror()
        let sheet = UIAlertController(
            title: "TMDB 线路配置",
            message: "Key：\(hasKey ? "已配置" : "免 Key 兜底") · 反代：\(mirror.isEmpty ? "官方直连" : mirror)",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        sheet.addAction(UIAlertAction(title: hasKey ? "修改 / 清除 TMDB API Key" : "填写 TMDB API Key（官方免费）", style: .default) { [weak self] _ in
            self?.promptTmdbApiKey()
        })
        sheet.addAction(UIAlertAction(title: mirror.isEmpty ? "配置 TMDB API 反代镜像" : "修改 / 恢复官方直连镜像", style: .default) { [weak self] _ in
            self?.promptTmdbApiMirror()
        })
        sheet.addAction(UIAlertAction(title: "立即测试 TMDB 连通性", style: .default) { [weak self] _ in
            self?.runTmdbConnectivityTest()
        })
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    private func presentMdblistRouteSheet(sourceView: UIView?) {
        let hasKey = store.storage.hasMdblistApiKey
        let mirror = store.storage.mdblistApiMirror()
        let sheet = UIAlertController(
            title: "MDBList 聚合线路",
            message: "单接口聚合烂番茄新鲜度/爆米花、IMDb、Metacritic、Trakt 与 Letterboxd。\nKey：\(hasKey ? "已配置" : "未填写") · 镜像：\(mirror.isEmpty ? "官方直连" : mirror)",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        sheet.addAction(UIAlertAction(title: hasKey ? "修改 / 清除 MDBList API Key" : "填写 MDBList API Key（免费）", style: .default) { [weak self] _ in
            self?.promptMdblistApiKey()
        })
        sheet.addAction(UIAlertAction(title: mirror.isEmpty ? "配置自定义反代镜像" : "修改 / 恢复官方直连", style: .default) { [weak self] _ in
            self?.promptRatingMirror(
                title: "MDBList 自定义反代镜像",
                placeholder: "https://mdblist-mirror.example",
                current: mirror
            ) { [weak self] normalized in
                guard let self = self else { return }
                self.store.storage.setMdblistApiMirror(normalized)
                self.mdblistConnectivitySummary = ""
                StylizedTitleLogoService.clearMdblistCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            }
        })
        sheet.addAction(UIAlertAction(title: "立即测试 MDBList 连通性", style: .default) { [weak self] _ in
            self?.runMdblistConnectivityTest()
        })
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    private func presentOmdbRouteSheet(sourceView: UIView?) {
        let hasKey = store.storage.hasOmdbApiKey
        let mirror = store.storage.omdbApiMirror()
        let sheet = UIAlertController(
            title: "OMDb 独立线路",
            message: "直连获取 IMDb、烂番茄新鲜度与 Metacritic 评分。\nKey：\(hasKey ? "已配置" : "未填写") · 镜像：\(mirror.isEmpty ? "官方直连" : mirror)",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        sheet.addAction(UIAlertAction(title: hasKey ? "修改 / 清除 OMDb API Key" : "填写 OMDb API Key（免费）", style: .default) { [weak self] _ in
            self?.promptOmdbApiKey()
        })
        sheet.addAction(UIAlertAction(title: mirror.isEmpty ? "配置自定义反代镜像" : "修改 / 恢复官方直连", style: .default) { [weak self] _ in
            self?.promptRatingMirror(
                title: "OMDb 自定义反代镜像",
                placeholder: "https://omdb-mirror.example",
                current: mirror
            ) { [weak self] normalized in
                guard let self = self else { return }
                self.store.storage.setOmdbApiMirror(normalized)
                self.omdbConnectivitySummary = ""
                StylizedTitleLogoService.clearOmdbCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            }
        })
        sheet.addAction(UIAlertAction(title: "立即测试 OMDb 连通性", style: .default) { [weak self] _ in
            self?.runOmdbConnectivityTest()
        })
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    private func presentTraktRouteSheet(sourceView: UIView?) {
        let hasClient = store.storage.hasTraktClientId
        let mirror = store.storage.traktApiMirror()
        let sheet = UIAlertController(
            title: "Trakt 独立线路",
            message: "直连获取 Trakt 剧迷社区评分指数与 IMDb 映射。\nClient ID：\(hasClient ? "已配置" : "未填写") · 镜像：\(mirror.isEmpty ? "官方直连" : mirror)",
            preferredStyle: .actionSheet
        )
        anchorActionSheet(sheet, to: sourceView)
        sheet.addAction(UIAlertAction(title: hasClient ? "修改 / 清除 Trakt Client ID" : "填写 Trakt Client ID（免费）", style: .default) { [weak self] _ in
            self?.promptTraktClientId()
        })
        sheet.addAction(UIAlertAction(title: mirror.isEmpty ? "配置自定义反代镜像" : "修改 / 恢复官方直连", style: .default) { [weak self] _ in
            self?.promptRatingMirror(
                title: "Trakt 自定义反代镜像",
                placeholder: "https://trakt-mirror.example",
                current: mirror
            ) { [weak self] normalized in
                guard let self = self else { return }
                self.store.storage.setTraktApiMirror(normalized)
                self.traktConnectivitySummary = ""
                StylizedTitleLogoService.clearTraktCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            }
        })
        sheet.addAction(UIAlertAction(title: "立即测试 Trakt 连通性", style: .default) { [weak self] _ in
            self?.runTraktConnectivityTest()
        })
        sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(sheet, animated: true)
    }

    private func showDataSourceGuide() {
        let guide = """
        1. 豆瓣评分：完全免登录、免 API Key，开箱即用。

        2. TMDB（剧照 / 艺术字标 / TMDB 评分）：
        • 前往 themoviedb.org 注册免费账号 → 设置 → API → 创建 Developer Key，复制 v3 API Key 填入。

        3. MDBList（一站式聚合 5 项评分，最推荐）：
        • 一次查询即可同时返回「烂番茄新鲜度 + 烂番茄爆米花 + IMDb + Metacritic + Trakt + Letterboxd」。
        • 前往 mdblist.com 免费登录 → Preferences → API Key 新建免费密钥（每日 1000 次额度）。

        4. OMDb（IMDb / 烂番茄 / Metacritic 独立线路）：
        • 前往 omdbapi.com 申请免费 API Key（每日 1000 次额度），作为独立线路或 MDBList 互补兜底。

        5. Trakt（Trakt 观众指数独立线路）：
        • 前往 trakt.tv 登录后进入 Settings → Your API Apps → New Application，创建应用后复制 Client ID 填入即可。

        提示：每个接口均支持填入个人自建反代镜像域名，留空即使用官方直连。
        """
        showMessage(title: "多评分 API Key 获取与线路指引", message: guide)
    }

    private func promptRatingMirror(
        title: String,
        placeholder: String,
        current: String,
        onSave: @escaping (String) -> Void
    ) {
        let alert = UIAlertController(
            title: title,
            message: "可选填入您的自建反向代理域名或完整 https:// 地址，留空即恢复官方直连。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = placeholder
            field.text = current
            field.keyboardType = .URL
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if !current.isEmpty {
            alert.addAction(UIAlertAction(title: "恢复官方直连", style: .destructive) { _ in
                onSave("")
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if raw.isEmpty {
                onSave("")
                return
            }
            guard let normalized = StylizedTitleLogoService.normalizeRatingMirrorBaseUrl(raw)?.absoluteString else {
                self?.showMessage(title: "镜像地址格式无效", message: "请输入有效的反代域名或 http(s):// 地址，或留空恢复官方直连。")
                return
            }
            onSave(normalized)
        })
        present(alert, animated: true)
    }

    // MARK: - Key Prompts & Connectivity Tests

    private func promptTmdbApiKey() {
        let hasKey = store.storage.hasTmdbApiKey
        let alert = UIAlertController(
            title: "TMDB API Key（官方免费）",
            message: "前往 themoviedb.org 注册免费账号 → 设置 → API → 申请 Developer Key 并复制 v3 API Key。留空将使用内置免 Key 兜底模式。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = hasKey ? "已配置（重新输入以覆盖）" : "粘贴 TMDB v3 API Key"
            field.isSecureTextEntry = true
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if hasKey {
            alert.addAction(UIAlertAction(title: "清除", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.saveTmdbApiKey("")
                self.tmdbConnectivitySummary = ""
                DohResolver.shared.clearCache()
                TmdbNetworkCoordinator.shared.resetCircuitBreakers()
                TmdbNetworkCoordinator.clearTmdbFastMetadataCache()
                StylizedTitleLogoService.shared.clearAllCaches()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            self.store.storage.saveTmdbApiKey(raw)
            self.tmdbConnectivitySummary = ""
            DohResolver.shared.clearCache()
            TmdbNetworkCoordinator.shared.resetCircuitBreakers()
            TmdbNetworkCoordinator.clearTmdbFastMetadataCache()
            StylizedTitleLogoService.shared.clearAllCaches()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadData()
        })
        present(alert, animated: true)
    }

    private func promptTmdbApiMirror() {
        let current = store.storage.tmdbApiMirror()
        let alert = UIAlertController(
            title: "TMDB API 反代镜像（可选）",
            message: "填写自建 TMDB API 反代域名（自动补全 https:// 并剔除多余 /3）；留空恢复官方直连。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = "https://tmdb-api.example"
            field.text = current
            field.keyboardType = .URL
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if !current.isEmpty {
            alert.addAction(UIAlertAction(title: "恢复官方直连", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.setTmdbMirrors(
                    apiMirror: "",
                    imageMirror: self.store.storage.tmdbImageMirror()
                )
                self.tmdbConnectivitySummary = ""
                TmdbNetworkCoordinator.clearTmdbFastMetadataCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if raw.isEmpty {
                self.store.storage.setTmdbMirrors(
                    apiMirror: "",
                    imageMirror: self.store.storage.tmdbImageMirror()
                )
            } else {
                let candidate = raw.contains("://") ? raw : "https://\(raw)"
                guard let comps = URLComponents(string: candidate),
                      let scheme = comps.scheme?.lowercased(),
                      (scheme == "http" || scheme == "https"),
                      let host = comps.host?.trimmingCharacters(in: .whitespacesAndNewlines),
                      !host.isEmpty,
                      (host.contains(".") || host.contains(":") || host.lowercased() == "localhost")
                else {
                    self.showMessage(title: "镜像地址格式无效", message: "请输入有效的反代域名或 http(s):// 地址，或留空恢复官方直连。")
                    return
                }
                let normalized = TmdbNetworkCoordinator.normalizeApiMirrorBaseUrl(candidate)
                self.store.storage.setTmdbMirrors(
                    apiMirror: normalized,
                    imageMirror: self.store.storage.tmdbImageMirror()
                )
            }
            self.tmdbConnectivitySummary = ""
            TmdbNetworkCoordinator.clearTmdbFastMetadataCache()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadData()
        })
        present(alert, animated: true)
    }

    private func runTmdbConnectivityTest() {
        guard !isTestingTmdbConnectivity else { return }
        isTestingTmdbConnectivity = true
        tableView.reloadSections(IndexSet(integer: 2), with: .none)

        let apiKey = store.storage.tmdbApiKey()
        let storage = store.storage
        tmdbConnectivityTask?.cancel()
        tmdbConnectivityTask = Task { [weak self] in
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 6
            cfg.timeoutIntervalForResource = 12
            let probeSession = URLSession(configuration: cfg)
            defer { probeSession.finishTasksAndInvalidate() }

            let report = await TmdbNetworkCoordinator.shared.testConnectivity(
                apiKey: apiKey,
                session: probeSession,
                storage: storage
            )
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self = self else { return }
                self.isTestingTmdbConnectivity = false
                self.tmdbConnectivitySummary = report.summaryText
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
                let title = (report.apiOk && report.imageOk) ? "TMDB 数据源连通正常" : "TMDB 连通性诊断"
                let detail = """
                API 通道：\(report.apiMessage)（\(report.apiRoute)，\(report.apiLatencyMs)ms）
                图床通道：\(report.imageMessage)（\(report.imageRoute)，\(report.imageLatencyMs)ms）
                """
                self.showMessage(title: title, message: detail)
            }
        }
    }

    private func promptMdblistApiKey() {
        let hasKey = store.storage.hasMdblistApiKey
        let alert = UIAlertController(
            title: "MDBList API Key（聚合多评分）",
            message: "前往 mdblist.com 免费登录 → Preferences → API Key 新建免费密钥（每日 1000 次免费额度），即可一站获取烂番茄新鲜度/爆米花、IMDb、Metacritic、Trakt 与 Letterboxd 评分。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = hasKey ? "已配置（重新输入以覆盖）" : "粘贴 MDBList API Key"
            field.isSecureTextEntry = true
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if hasKey {
            alert.addAction(UIAlertAction(title: "清除", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.saveMdblistApiKey("")
                self.mdblistConnectivitySummary = ""
                StylizedTitleLogoService.clearMdblistCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            self.store.storage.saveMdblistApiKey(raw)
            self.mdblistConnectivitySummary = ""
            StylizedTitleLogoService.clearMdblistCache()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadData()
        })
        present(alert, animated: true)
    }

    private func runMdblistConnectivityTest() {
        guard !isTestingMdblistConnectivity else { return }
        let key = store.storage.mdblistApiKey()
        let mirror = store.storage.mdblistApiMirror()
        guard !key.isEmpty else {
            showMessage(
                title: "尚未填写 MDBList Key",
                message: "请先填写从 mdblist.com 申请的免费 API Key，再点击连通性检测。"
            )
            return
        }
        isTestingMdblistConnectivity = true
        tableView.reloadSections(IndexSet(integer: 2), with: .none)

        mdblistConnectivityTask?.cancel()
        mdblistConnectivityTask = Task { [weak self] in
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 8
            cfg.timeoutIntervalForResource = 12
            let probeSession = URLSession(configuration: cfg)
            defer { probeSession.finishTasksAndInvalidate() }

            let result = await StylizedTitleLogoService.testMdblistConnectivity(
                apiKey: key,
                session: probeSession,
                mirrorBaseUrl: mirror
            )
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self = self else { return }
                self.isTestingMdblistConnectivity = false
                self.mdblistConnectivitySummary = result.ok ? "✓ 接口可用" : "✕ 检测失败"
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
                self.showMessage(
                    title: result.ok ? "MDBList 连通正常" : "MDBList 检测失败",
                    message: result.message
                )
            }
        }
    }

    private func promptOmdbApiKey() {
        let hasKey = store.storage.hasOmdbApiKey
        let alert = UIAlertController(
            title: "OMDb API Key（官方免费）",
            message: "前往 omdbapi.com 申请免费 API Key（每日 1000 次免费额度），支持直连获取 IMDb、烂番茄新鲜度与 Metacritic 媒体评分。密钥仅加密存储于本机 Keychain。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = hasKey ? "已配置（重新输入以覆盖）" : "粘贴 OMDb API Key"
            field.isSecureTextEntry = true
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if hasKey {
            alert.addAction(UIAlertAction(title: "清除", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.saveOmdbApiKey("")
                self.omdbConnectivitySummary = ""
                StylizedTitleLogoService.clearOmdbCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            self.store.storage.saveOmdbApiKey(raw)
            self.omdbConnectivitySummary = ""
            StylizedTitleLogoService.clearOmdbCache()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadData()
        })
        present(alert, animated: true)
    }

    private func runOmdbConnectivityTest() {
        guard !isTestingOmdbConnectivity else { return }
        let key = store.storage.omdbApiKey()
        let mirror = store.storage.omdbApiMirror()
        guard !key.isEmpty else {
            showMessage(
                title: "尚未填写 OMDb Key",
                message: "请先填写从 omdbapi.com 申请的免费 API Key，再点击连通性检测。"
            )
            return
        }
        isTestingOmdbConnectivity = true
        tableView.reloadSections(IndexSet(integer: 2), with: .none)

        omdbConnectivityTask?.cancel()
        omdbConnectivityTask = Task { [weak self] in
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 8
            cfg.timeoutIntervalForResource = 12
            let probeSession = URLSession(configuration: cfg)
            defer { probeSession.finishTasksAndInvalidate() }

            let result = await StylizedTitleLogoService.testOmdbConnectivity(
                apiKey: key,
                mirrorBaseUrl: mirror,
                session: probeSession
            )
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self = self else { return }
                self.isTestingOmdbConnectivity = false
                self.omdbConnectivitySummary = result.ok ? "✓ 接口可用" : "✕ 检测失败"
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
                self.showMessage(
                    title: result.ok ? "OMDb 连通正常" : "OMDb 检测失败",
                    message: result.message
                )
            }
        }
    }

    private func promptTraktClientId() {
        let hasClient = store.storage.hasTraktClientId
        let alert = UIAlertController(
            title: "Trakt Client ID（官方免费）",
            message: "前往 trakt.tv 登录后进入 Settings → Your API Apps → New Application 创建应用，复制 Client ID 粘贴至此处即可直连拉取 Trakt 观众指数。",
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = hasClient ? "已配置（重新输入以覆盖）" : "粘贴 Trakt Client ID"
            field.isSecureTextEntry = true
            field.autocapitalizationType = .none
            field.autocorrectionType = .no
            field.clearButtonMode = .whileEditing
        }
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        if hasClient {
            alert.addAction(UIAlertAction(title: "清除", style: .destructive) { [weak self] _ in
                guard let self = self else { return }
                self.store.storage.saveTraktClientId("")
                self.traktConnectivitySummary = ""
                StylizedTitleLogoService.clearTraktCache()
                NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
                self.tableView.reloadData()
            })
        }
        alert.addAction(UIAlertAction(title: "保存", style: .default) { [weak self, weak alert] _ in
            guard let self = self else { return }
            let raw = alert?.textFields?.first?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            self.store.storage.saveTraktClientId(raw)
            self.traktConnectivitySummary = ""
            StylizedTitleLogoService.clearTraktCache()
            NotificationCenter.default.post(name: .marcoStateDidChange, object: self.store)
            self.tableView.reloadData()
        })
        present(alert, animated: true)
    }

    private func runTraktConnectivityTest() {
        guard !isTestingTraktConnectivity else { return }
        let clientId = store.storage.traktClientId()
        let mirror = store.storage.traktApiMirror()
        guard !clientId.isEmpty else {
            showMessage(
                title: "尚未填写 Trakt Client ID",
                message: "请先在 trakt.tv 创建免费 API App 并填入 Client ID，再点击连通性检测。"
            )
            return
        }
        isTestingTraktConnectivity = true
        tableView.reloadSections(IndexSet(integer: 2), with: .none)

        traktConnectivityTask?.cancel()
        traktConnectivityTask = Task { [weak self] in
            let cfg = URLSessionConfiguration.ephemeral
            cfg.timeoutIntervalForRequest = 8
            cfg.timeoutIntervalForResource = 12
            let probeSession = URLSession(configuration: cfg)
            defer { probeSession.finishTasksAndInvalidate() }

            let result = await StylizedTitleLogoService.testTraktConnectivity(
                clientId: clientId,
                mirrorBaseUrl: mirror,
                session: probeSession
            )
            guard !Task.isCancelled else { return }
            await MainActor.run { [weak self] in
                guard let self = self else { return }
                self.isTestingTraktConnectivity = false
                self.traktConnectivitySummary = result.ok ? "✓ 接口可用" : "✕ 检测失败"
                self.tableView.reloadSections(IndexSet(integer: 2), with: .none)
                self.showMessage(
                    title: result.ok ? "Trakt 连通正常" : "Trakt 检测失败",
                    message: result.message
                )
            }
        }
    }
}

// MARK: - 9. 隐私空间（Auto-Lock Timeout + PIN Length + Biometrics + Lock/Unlock）

public final class PrivacySpaceSettingsViewController: MarcoBaseSettingsTableController {
    private static let autoLockSecondsKey = "marco_ios_privacy_autolock_sec"
    private static let pinLengthKey = "marco_ios_privacy_pin_length"

    private static let autoLockOptions: [(seconds: Int, label: String)] = [
        (0, "切入后台立即锁定"),
        (60, "1 分钟后自动锁定"),
        (300, "5 分钟后自动锁定"),
        (900, "15 分钟后自动锁定"),
        (-1, "仅手动锁定"),
    ]

    private let visualDashboard = PrivacySpaceVisualDashboardView()

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "隐私空间", store: store)
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        visualDashboard.onToggleVaultLock = { [weak self] in
            guard let self = self else { return }
            if self.store.isPrivacySpaceUnlocked {
                self.store.lockPrivacySpace()
                self.refreshPrivacyDashboardAndTable()
            } else {
                self.store.promptUnlockPrivacySpace(from: self) { [weak self] _ in
                    self?.refreshPrivacyDashboardAndTable()
                }
            }
        }
        visualDashboard.onTapCloneOuter = { [weak self] anchor in
            guard let self = self else { return }
            self.store.presentImportOuterSettingsSheet(from: self, sourceView: anchor) { [weak self] _ in
                self?.refreshPrivacyDashboardAndTable()
            }
        }
        visualDashboard.onToggleBiometric = { [weak self] in
            guard let self = self else { return }
            let bio = BiometricPrivacyAuth.availableBiometry()
            guard bio != .none else { return }
            self.store.isBiometricUnlockEnabled.toggle()
            self.refreshPrivacyDashboardAndTable()
        }
        installVisualDashboard(visualDashboard, accessibilityIdentifier: "marco.settings.privacy.visual_dashboard")
        refreshPrivacyDashboard()

        let nc = NotificationCenter.default
        nc.addObserver(self, selector: #selector(handleSpaceOrStateChanged), name: .marcoPrivacyDidChange, object: nil)
        nc.addObserver(self, selector: #selector(handleSpaceOrStateChanged), name: .marcoStateDidChange, object: nil)
    }

    public override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        refreshPrivacyDashboardAndTable()
    }

    private func refreshPrivacyDashboard() {
        guard isViewLoaded else { return }
        let bio = BiometricPrivacyAuth.availableBiometry()
        visualDashboard.update(
            isUnlocked: store.isPrivacySpaceUnlocked,
            hasPin: store.storage.hasPrivacyPin(),
            biometryName: bio.displayName,
            biometricEnabled: store.isBiometricUnlockEnabled && bio != .none
        )
        resizeVisualDashboardHeaderIfNeeded(force: true)
    }

    private func refreshPrivacyDashboardAndTable() {
        refreshPrivacyDashboard()
        tableView.reloadData()
    }

    @objc private func handleSpaceOrStateChanged() {
        refreshPrivacyDashboardAndTable()
    }

    private var selectedAutoLockSeconds: Int {
        get {
            if store.storage.defaults.object(forKey: Self.autoLockSecondsKey) == nil { return 0 }
            return store.storage.defaults.integer(forKey: Self.autoLockSecondsKey)
        }
        set {
            store.storage.defaults.set(newValue, forKey: Self.autoLockSecondsKey)
        }
    }

    private var preferredPinLength: Int {
        get {
            let stored = store.storage.defaults.integer(forKey: Self.pinLengthKey)
            if stored == 6 { return 6 }
            if stored == 4 { return 4 }
            if store.storage.hasPrivacyPin() {
                return store.storage.privacyPinExpectedLength() >= 6 ? 6 : 4
            }
            return 4
        }
        set {
            store.storage.defaults.set(newValue, forKey: Self.pinLengthKey)
        }
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 2 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "独立空间配置同步"
        default: return "身份锁、自动锁定与生物识别"
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        switch section {
        case 0:
            return "隐私空间拥有独立的外观主题、首页板块、播放解码、弹幕、网盘授权与片源列表；一键读取外部设置后，隐私空间内的后续修改仍完全独立，绝不影响外部空间。"
        default:
            return "五连击品牌 Logo 隐蔽切换：在首页左上角连续点击 5 次 Marco Movie 标志（1.8 秒内）即可唤起隐私空间验证；锁定后立即清空内存海报缓存并自动与 WebDAV 云端隔离。"
        }
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 1
        default: return 5
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0 {
            refreshPrivacyDashboard()
            let cell = makeIconSubtitleCell(
                title: "一键读取外部空间设置",
                subtitle: "读取外部外观、首页板块、播放、弹幕、网盘授权与 TMDB，或克隆片源副本",
                symbol: "square.and.arrow.down.fill",
                tint: MarcoColors.ratingGold,
                accessory: .disclosureIndicator
            )
            cell.accessibilityIdentifier = "marco.privacy.import_outer_settings_button"
            cell.textLabel?.font = MarcoTypography.bodySemibold
            cell.textLabel?.textColor = MarcoColors.ratingGold
            return cell
        }

        switch indexPath.row {
        case 0:
            let title = store.isPrivacySpaceUnlocked ? "立即锁定隐私空间" : "解锁进入隐私空间"
            let detail = store.isPrivacySpaceUnlocked ? "当前已解锁" : "当前已锁定"
            let cell = makeIconValueCell(
                title: title,
                detail: detail,
                symbol: store.isPrivacySpaceUnlocked ? "lock.open.fill" : "lock.fill",
                tint: store.isPrivacySpaceUnlocked ? MarcoColors.ratingGold : MarcoColors.accentTint,
                accessory: .disclosureIndicator
            )
            cell.detailTextLabel?.textColor = store.isPrivacySpaceUnlocked ? MarcoColors.ratingGold : MarcoColors.secondaryText
            return cell
        case 1:
            let autoLabel = Self.autoLockOptions.first(where: { $0.seconds == selectedAutoLockSeconds })?.label ?? "切入后台立即锁定"
            return makeIconValueCell(
                title: "自动锁定超时",
                detail: autoLabel,
                symbol: "timer",
                tint: UIColor(red: 0.20, green: 0.56, blue: 0.90, alpha: 1.0),
                accessory: .disclosureIndicator
            )
        case 2:
            return makeIconValueCell(
                title: "PIN 密码位数",
                detail: "\(preferredPinLength) 位数字",
                symbol: "number.square.fill",
                tint: UIColor(red: 0.48, green: 0.38, blue: 0.88, alpha: 1.0),
                accessory: .disclosureIndicator
            )
        case 3:
            let hasPin = store.storage.hasPrivacyPin()
            return makeIconValueCell(
                title: hasPin ? "修改 PBKDF2 PIN 密码" : "设置 PBKDF2 PIN 密码",
                detail: hasPin ? "已设置" : "未设置",
                symbol: "key.shield.fill",
                tint: UIColor(red: 0.90, green: 0.52, blue: 0.14, alpha: 1.0),
                accessory: .disclosureIndicator
            )
        default:
            let bio = BiometricPrivacyAuth.availableBiometry()
            return makeIconToggleCell(
                title: "使用 \(bio.displayName) 快速解锁",
                subtitle: bio == .none ? "当前设备未启用生物识别" : "验证 PIN 时自动触发 \(bio.displayName)",
                symbol: "faceid",
                tint: UIColor(red: 0.18, green: 0.64, blue: 0.48, alpha: 1.0),
                isOn: store.isBiometricUnlockEnabled && bio != .none
            ) { [weak self] on in
                self?.store.isBiometricUnlockEnabled = on
                self?.refreshPrivacyDashboard()
            }
        }
    }

    public override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        let tappedCell = tableView.cellForRow(at: indexPath)

        if indexPath.section == 0 {
            MarcoHaptics.selection()
            store.presentImportOuterSettingsSheet(from: self, sourceView: tappedCell) { [weak self] _ in
                self?.tableView.reloadData()
            }
            return
        }

        guard indexPath.section == 1 else { return }

        switch indexPath.row {
        case 0:
            if store.isPrivacySpaceUnlocked {
                store.lockPrivacySpace()
                tableView.reloadData()
            } else {
                store.promptUnlockPrivacySpace(from: self) { [weak self] _ in
                    self?.tableView.reloadData()
                }
            }

        case 1:
            let sheet = UIAlertController(title: "隐私空间自动锁定超时", message: nil, preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for opt in Self.autoLockOptions {
                sheet.addAction(UIAlertAction(title: opt.label, style: .default) { [weak self] _ in
                    self?.selectedAutoLockSeconds = opt.seconds
                    self?.tableView.reloadData()
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case 2:
            let sheet = UIAlertController(title: "选择 PIN 密码长度", message: "更换位数后将引导重新设置 PBKDF2 PIN 密码。", preferredStyle: .actionSheet)
            anchorActionSheet(sheet, to: tappedCell)
            for len in [4, 6] {
                sheet.addAction(UIAlertAction(title: "\(len) 位数字 PIN", style: .default) { [weak self] _ in
                    guard let self = self else { return }
                    self.preferredPinLength = len
                    self.tableView.reloadData()
                    if self.store.storage.hasPrivacyPin() {
                        self.presentPinSetup(length: len)
                    }
                })
            }
            sheet.addAction(UIAlertAction(title: "取消", style: .cancel))
            present(sheet, animated: true)

        case 3:
            presentPinSetup(length: preferredPinLength)

        default:
            break
        }
    }

    private func presentPinSetup(length: Int) {
        PrivacyPinViewController.present(
            from: self,
            mode: .setup,
            pinLength: length,
            allowsBiometrics: false,
            autoPromptBiometrics: false
        ) { [weak self] result in
            guard let self = self else { return }
            if case .created(let pin) = result {
                try? self.store.storage.setPrivacyPin(pin)
                self.tableView.reloadData()
                self.showMessage(title: "PIN 已更新", message: "\(length) 位隐私密码已采用 PBKDF2-SHA256 加密存入 Keychain。")
            }
        }
    }
}

// MARK: - 10. 软件更新与关于（紧凑图形卡片 + 主 CTA + 三图标工具栏 + 实用工具三格卡片）

private final class SoftwareUpdateSummaryCell: UITableViewCell {
    static let reuseIdentifier = "SoftwareUpdateSummaryCell"

    enum StatusTone {
        case normal
        case success
        case error
    }

    // Calibrated opaque light/dark surface and ink pairs (> 9:1 WCAG AAA contrast in both modes).
    private static let metaTextColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.239, green: 0.259, blue: 0.310, alpha: 1.0),
        dark: UIColor(red: 0.780, green: 0.812, blue: 0.878, alpha: 1.0)
    )
    private static let notesSurfaceColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.945, green: 0.953, blue: 0.973, alpha: 1.0),
        dark: UIColor(red: 0.118, green: 0.133, blue: 0.176, alpha: 1.0)
    )
    private static let notesBodyTextColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.141, green: 0.157, blue: 0.200, alpha: 1.0),
        dark: UIColor(red: 0.890, green: 0.910, blue: 0.957, alpha: 1.0)
    )
    private static let channelPillTextColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.000, green: 0.349, blue: 0.722, alpha: 1.0),
        dark: UIColor(red: 0.471, green: 0.722, blue: 1.000, alpha: 1.0)
    )
    private static let channelPillSurfaceColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.000, green: 0.443, blue: 0.890, alpha: 0.11),
        dark: UIColor(red: 0.369, green: 0.659, blue: 1.000, alpha: 0.18)
    )
    private static let progressTrackColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.000, green: 0.000, blue: 0.000, alpha: 0.10),
        dark: UIColor(red: 1.000, green: 1.000, blue: 1.000, alpha: 0.16)
    )
    private static let dockTileSurfaceColor: UIColor = MarcoColors.dynamic(
        light: UIColor(red: 0.945, green: 0.955, blue: 0.976, alpha: 1.0),
        dark: UIColor(red: 0.133, green: 0.149, blue: 0.196, alpha: 1.0)
    )

    var onPrimaryTrollStoreTap: ((UIView) -> Void)?
    var onEsignShareTap: ((UIView) -> Void)?
    var onSaveLocalTap: ((UIView) -> Void)?
    var onBrowserDownloadTap: (() -> Void)?
    var onCheckUpdatesTap: (() -> Void)?
    var onCancelTap: (() -> Void)?
    var onViewFullNotesTap: (() -> Void)?

    private let appIconContainer = UIView()
    private let appIconImageView = UIImageView()
    private let titleLabel = UILabel()
    private let metaLabel = UILabel()
    private let channelPill = UILabel()
    private let statusIconView = UIImageView()
    private let spinner = UIActivityIndicatorView(style: .medium)
    private let progressView = UIProgressView(progressViewStyle: .default)
    private let statusLabel = UILabel()
    private let notesContainer = SoftwareUpdateNotesBoxControl()
    private let notesHeaderLabel = UILabel()
    private let notesExpandButton = UIButton(type: .system)
    private let notesBodyLabel = UILabel()

    // Compact Graphic Action Controls (replaces bloated text button rows)
    private let primaryCtaButton = UIButton(type: .system)
    private let cancelButton = UIButton(type: .system)
    private let checkButton = UIButton(type: .system)
    private let iconDockRow = UIStackView()
    private let esignTile = SoftwareUpdateMiniActionTile()
    private let saveLocalTile = SoftwareUpdateMiniActionTile()
    private let browserTile = SoftwareUpdateMiniActionTile()

    private let mainStack = UIStackView()

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        setupHierarchy()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func traitCollectionDidChange(_ previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if previousTraitCollection?.hasDifferentColorAppearance(comparedTo: traitCollection) == true {
            refreshDynamicBorders()
        }
    }

    private func refreshDynamicBorders() {
        let resolvedBorder = MarcoColors.hairlineBorder.resolvedColor(with: traitCollection)
        appIconContainer.applyHairlineBorder(color: resolvedBorder)
        notesContainer.applyHairlineBorder(color: resolvedBorder)
        esignTile.applyHairlineBorder(color: resolvedBorder)
        saveLocalTile.applyHairlineBorder(color: resolvedBorder)
        browserTile.applyHairlineBorder(color: resolvedBorder)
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

    private func setupHierarchy() {
        backgroundColor = MarcoColors.cardSurface
        contentView.backgroundColor = .clear
        selectionStyle = .none
        accessibilityIdentifier = "marco.settings.software_update.summary_card"

        appIconContainer.translatesAutoresizingMaskIntoConstraints = false
        appIconContainer.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.14)
        appIconContainer.applyContinuousCorners(14, clipsToBounds: true)

        appIconImageView.translatesAutoresizingMaskIntoConstraints = false
        if let icon = Self.loadBundleAppIcon() {
            appIconImageView.image = icon
            appIconImageView.contentMode = .scaleAspectFill
        } else {
            appIconImageView.image = MarcoSymbols.image("film.fill", pointSize: 22, weight: .semibold)?
                .withRenderingMode(.alwaysTemplate)
            appIconImageView.tintColor = MarcoColors.accentTint
            appIconImageView.contentMode = .center
        }
        appIconContainer.addSubview(appIconImageView)

        titleLabel.font = UIFont.systemFont(ofSize: 17.5, weight: .bold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 2

        metaLabel.font = MarcoTypography.monospacedDigits(size: 12.5, weight: .medium)
        metaLabel.textColor = Self.metaTextColor
        metaLabel.numberOfLines = 2

        channelPill.font = UIFont.systemFont(ofSize: 11, weight: .semibold)
        channelPill.textColor = Self.channelPillTextColor
        channelPill.backgroundColor = Self.channelPillSurfaceColor
        channelPill.applyContinuousCorners(6, clipsToBounds: true)
        channelPill.isHidden = true

        let titleMetaStack = UIStackView(arrangedSubviews: [titleLabel, metaLabel, channelPill])
        titleMetaStack.axis = .vertical
        titleMetaStack.alignment = .leading
        titleMetaStack.spacing = 4

        statusIconView.translatesAutoresizingMaskIntoConstraints = false
        statusIconView.contentMode = .scaleAspectFit
        spinner.translatesAutoresizingMaskIntoConstraints = false
        spinner.hidesWhenStopped = true
        spinner.color = Self.metaTextColor

        let trailingStatusBox = UIView()
        trailingStatusBox.translatesAutoresizingMaskIntoConstraints = false
        trailingStatusBox.addSubview(statusIconView)
        trailingStatusBox.addSubview(spinner)

        let headerRow = UIStackView(arrangedSubviews: [appIconContainer, titleMetaStack, trailingStatusBox])
        headerRow.axis = .horizontal
        headerRow.alignment = .center
        headerRow.spacing = 14

        progressView.translatesAutoresizingMaskIntoConstraints = false
        progressView.trackTintColor = Self.progressTrackColor
        progressView.progressTintColor = MarcoColors.accentTint
        progressView.layer.cornerRadius = 2.5
        progressView.clipsToBounds = true
        progressView.isHidden = true

        statusLabel.font = UIFont.systemFont(ofSize: 13, weight: .regular)
        statusLabel.textColor = Self.metaTextColor
        statusLabel.numberOfLines = 0
        statusLabel.accessibilityIdentifier = "marco.settings.software_update.status"

        // Condensed Release Notes Box with "完整日志" subpage push trigger (single UIControl target)
        notesContainer.backgroundColor = Self.notesSurfaceColor
        notesContainer.applyContinuousCorners(12, clipsToBounds: true)
        notesContainer.isHidden = true
        notesContainer.addTarget(self, action: #selector(handleViewFullNotes), for: .touchUpInside)

        notesHeaderLabel.text = "更新亮点"
        notesHeaderLabel.font = UIFont.systemFont(ofSize: 12.5, weight: .semibold)
        notesHeaderLabel.textColor = MarcoColors.primaryText

        notesExpandButton.accessibilityIdentifier = "marco.settings.software_update.view_full_notes"
        notesExpandButton.setTitle("  完整日志 ▸  ", for: .normal)
        notesExpandButton.setTitleColor(MarcoColors.accentTint, for: .normal)
        notesExpandButton.titleLabel?.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        notesExpandButton.backgroundColor = MarcoColors.accentTint.withAlphaComponent(0.11)
        notesExpandButton.applyContinuousCorners(7)
        notesExpandButton.setContentHuggingPriority(.required, for: .horizontal)
        notesExpandButton.isUserInteractionEnabled = false

        let notesHeaderRow = UIStackView(arrangedSubviews: [notesHeaderLabel, notesExpandButton])
        notesHeaderRow.axis = .horizontal
        notesHeaderRow.alignment = .center

        notesBodyLabel.font = UIFont.systemFont(ofSize: 13, weight: .regular)
        notesBodyLabel.textColor = Self.notesBodyTextColor
        notesBodyLabel.numberOfLines = 4
        notesBodyLabel.lineBreakMode = .byTruncatingTail
        notesBodyLabel.accessibilityIdentifier = "marco.settings.software_update.notes"

        let notesStack = UIStackView(arrangedSubviews: [notesHeaderRow, notesBodyLabel])
        notesStack.translatesAutoresizingMaskIntoConstraints = false
        notesStack.axis = .vertical
        notesStack.spacing = 6
        notesStack.isUserInteractionEnabled = false
        notesContainer.addSubview(notesStack)

        // Primary Pill CTA (TrollStore)
        primaryCtaButton.accessibilityIdentifier = "marco.settings.software_update.trollstore"
        primaryCtaButton.setTitle(" 巨魔一键更新", for: .normal)
        primaryCtaButton.setTitleColor(.white, for: .normal)
        primaryCtaButton.tintColor = .white
        primaryCtaButton.titleLabel?.font = UIFont.systemFont(ofSize: 15, weight: .semibold)
        primaryCtaButton.setImage(
            MarcoSymbols.image("arrow.down.app.fill", pointSize: 15, weight: .semibold, hierarchicalColor: .white),
            for: .normal
        )
        primaryCtaButton.backgroundColor = MarcoColors.accentTint
        primaryCtaButton.applyContinuousCorners(13)
        primaryCtaButton.addTarget(self, action: #selector(handlePrimaryTrollStore), for: .touchUpInside)
        primaryCtaButton.isHidden = true

        // Compact 3-Icon Horizontal Dock (轻松签 / 存本地 / 浏览器)
        esignTile.accessibilityIdentifier = "marco.settings.software_update.esign_share"
        esignTile.backgroundColor = Self.dockTileSurfaceColor
        esignTile.configure(
            symbol: "square.and.arrow.up",
            title: "轻松签",
            tint: MarcoColors.accentTint
        )
        esignTile.addTarget(self, action: #selector(handleEsignShare), for: .touchUpInside)

        saveLocalTile.accessibilityIdentifier = "marco.settings.software_update.save_local"
        saveLocalTile.backgroundColor = Self.dockTileSurfaceColor
        saveLocalTile.configure(
            symbol: "arrow.down.doc",
            title: "存本地",
            tint: UIColor(red: 0.16, green: 0.64, blue: 0.46, alpha: 1.0)
        )
        saveLocalTile.addTarget(self, action: #selector(handleSaveLocal), for: .touchUpInside)

        browserTile.accessibilityIdentifier = "marco.settings.software_update.browser"
        browserTile.backgroundColor = Self.dockTileSurfaceColor
        browserTile.configure(
            symbol: "safari",
            title: "浏览器",
            tint: UIColor(red: 0.44, green: 0.40, blue: 0.88, alpha: 1.0)
        )
        browserTile.addTarget(self, action: #selector(handleBrowserDownload), for: .touchUpInside)

        iconDockRow.axis = .horizontal
        iconDockRow.spacing = 10
        iconDockRow.distribution = .fillEqually
        iconDockRow.addArrangedSubview(esignTile)
        iconDockRow.addArrangedSubview(saveLocalTile)
        iconDockRow.addArrangedSubview(browserTile)
        iconDockRow.isHidden = true

        // Cancel Pill Button (when checking / downloading)
        cancelButton.setTitle(" 取消操作", for: .normal)
        cancelButton.setTitleColor(MarcoColors.destructive, for: .normal)
        cancelButton.tintColor = MarcoColors.destructive
        cancelButton.titleLabel?.font = UIFont.systemFont(ofSize: 14.5, weight: .semibold)
        cancelButton.setImage(
            MarcoSymbols.image("xmark.circle.fill", pointSize: 15, weight: .semibold, hierarchicalColor: MarcoColors.destructive),
            for: .normal
        )
        cancelButton.backgroundColor = MarcoColors.destructive.withAlphaComponent(0.12)
        cancelButton.applyContinuousCorners(13)
        cancelButton.addTarget(self, action: #selector(handleCancel), for: .touchUpInside)
        cancelButton.isHidden = true

        // Check Updates Pill Button (when idle without downloadable package)
        checkButton.setTitle(" 检查版本更新", for: .normal)
        checkButton.setTitleColor(.white, for: .normal)
        checkButton.tintColor = .white
        checkButton.titleLabel?.font = UIFont.systemFont(ofSize: 14.5, weight: .semibold)
        checkButton.setImage(
            MarcoSymbols.image("arrow.clockwise", pointSize: 14, weight: .semibold, hierarchicalColor: .white),
            for: .normal
        )
        checkButton.backgroundColor = MarcoColors.accentTint
        checkButton.applyContinuousCorners(13)
        checkButton.addTarget(self, action: #selector(handleCheckUpdates), for: .touchUpInside)
        checkButton.isHidden = true

        mainStack.translatesAutoresizingMaskIntoConstraints = false
        mainStack.axis = .vertical
        mainStack.spacing = 12
        mainStack.addArrangedSubview(headerRow)
        mainStack.addArrangedSubview(progressView)
        mainStack.addArrangedSubview(statusLabel)
        mainStack.addArrangedSubview(notesContainer)
        mainStack.addArrangedSubview(primaryCtaButton)
        mainStack.addArrangedSubview(iconDockRow)
        mainStack.addArrangedSubview(cancelButton)
        mainStack.addArrangedSubview(checkButton)
        contentView.addSubview(mainStack)

        refreshDynamicBorders()

        NSLayoutConstraint.activate([
            appIconContainer.widthAnchor.constraint(equalToConstant: 56),
            appIconContainer.heightAnchor.constraint(equalToConstant: 56),
            appIconImageView.topAnchor.constraint(equalTo: appIconContainer.topAnchor),
            appIconImageView.leadingAnchor.constraint(equalTo: appIconContainer.leadingAnchor),
            appIconImageView.trailingAnchor.constraint(equalTo: appIconContainer.trailingAnchor),
            appIconImageView.bottomAnchor.constraint(equalTo: appIconContainer.bottomAnchor),

            trailingStatusBox.widthAnchor.constraint(equalToConstant: 26),
            trailingStatusBox.heightAnchor.constraint(equalToConstant: 26),
            statusIconView.centerXAnchor.constraint(equalTo: trailingStatusBox.centerXAnchor),
            statusIconView.centerYAnchor.constraint(equalTo: trailingStatusBox.centerYAnchor),
            statusIconView.widthAnchor.constraint(equalToConstant: 22),
            statusIconView.heightAnchor.constraint(equalToConstant: 22),
            spinner.centerXAnchor.constraint(equalTo: trailingStatusBox.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: trailingStatusBox.centerYAnchor),

            progressView.heightAnchor.constraint(equalToConstant: 5),
            primaryCtaButton.heightAnchor.constraint(equalToConstant: 44),
            cancelButton.heightAnchor.constraint(equalToConstant: 42),
            checkButton.heightAnchor.constraint(equalToConstant: 42),

            notesStack.topAnchor.constraint(equalTo: notesContainer.topAnchor, constant: 10),
            notesStack.leadingAnchor.constraint(equalTo: notesContainer.leadingAnchor, constant: 12),
            notesStack.trailingAnchor.constraint(equalTo: notesContainer.trailingAnchor, constant: -12),
            notesStack.bottomAnchor.constraint(equalTo: notesContainer.bottomAnchor, constant: -10),

            mainStack.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 16),
            mainStack.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 16),
            mainStack.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -16),
            mainStack.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -16),
        ])
    }

    @objc private func handlePrimaryTrollStore() { onPrimaryTrollStoreTap?(primaryCtaButton) }
    @objc private func handleEsignShare() { onEsignShareTap?(esignTile) }
    @objc private func handleSaveLocal() { onSaveLocalTap?(saveLocalTile) }
    @objc private func handleBrowserDownload() { onBrowserDownloadTap?() }
    @objc private func handleCheckUpdates() { onCheckUpdatesTap?() }
    @objc private func handleCancel() { onCancelTap?() }
    @objc private func handleViewFullNotes() { onViewFullNotesTap?() }

    private func applyStatusTone(_ tone: StatusTone) {
        switch tone {
        case .normal:
            statusLabel.textColor = Self.metaTextColor
        case .success:
            statusLabel.textColor = MarcoColors.success
        case .error:
            statusLabel.textColor = MarcoColors.destructive
        }
    }

    func configure(
        title: String,
        meta: String,
        channelBadge: String?,
        isBusy: Bool,
        isUpdateAvailable: Bool,
        isUpToDate: Bool,
        hasDownloadableRelease: Bool,
        hasSavedLocalIpa: Bool,
        progress: Float?,
        statusText: String,
        statusTone: StatusTone = .normal,
        releaseNotes: String
    ) {
        titleLabel.text = title
        metaLabel.text = meta

        if let badge = channelBadge, !badge.isEmpty {
            channelPill.text = "  \(badge)  "
            channelPill.isHidden = false
        } else {
            channelPill.isHidden = true
        }

        if isBusy {
            statusIconView.isHidden = true
            spinner.startAnimating()
        } else {
            spinner.stopAnimating()
            if isUpdateAvailable {
                statusIconView.image = MarcoSymbols.image("arrow.down.circle.fill", pointSize: 21, weight: .semibold)?
                    .withRenderingMode(.alwaysTemplate)
                statusIconView.tintColor = MarcoColors.accentTint
                statusIconView.isHidden = false
            } else if isUpToDate {
                statusIconView.image = MarcoSymbols.image("checkmark.seal.fill", pointSize: 21, weight: .semibold)?
                    .withRenderingMode(.alwaysTemplate)
                statusIconView.tintColor = MarcoColors.success
                statusIconView.isHidden = false
            } else {
                statusIconView.image = MarcoSymbols.image("info.circle.fill", pointSize: 21, weight: .medium)?
                    .withRenderingMode(.alwaysTemplate)
                statusIconView.tintColor = Self.metaTextColor
                statusIconView.isHidden = false
            }
        }

        if let prog = progress {
            progressView.isHidden = false
            progressView.setProgress(min(max(prog, 0.02), 1.0), animated: true)
        } else {
            progressView.isHidden = true
        }

        applyStatusTone(statusTone)
        statusLabel.text = statusText
        statusLabel.isHidden = statusText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty

        let condensedNotes = AppUpdateService.summarizeReleaseNotes(releaseNotes, maxItems: 3, maxLineLength: 42)
        if !condensedNotes.isEmpty {
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineSpacing = 3.5
            paragraph.paragraphSpacing = 2.5
            paragraph.lineBreakMode = .byTruncatingTail
            notesBodyLabel.attributedText = NSAttributedString(
                string: condensedNotes,
                attributes: [
                    .font: UIFont.systemFont(ofSize: 13, weight: .regular),
                    .foregroundColor: Self.notesBodyTextColor,
                    .paragraphStyle: paragraph,
                ]
            )
            notesContainer.isHidden = false
        } else {
            notesBodyLabel.attributedText = nil
            notesContainer.isHidden = true
        }

        // Compact graphic action buttons visibility
        primaryCtaButton.setTitle(
            hasSavedLocalIpa ? " 立即用巨魔安装" : " 巨魔一键更新",
            for: .normal
        )
        saveLocalTile.updateTitle(hasSavedLocalIpa ? "校验 IPA" : "存本地")

        let showDownloadControls = hasDownloadableRelease && !isBusy
        primaryCtaButton.isHidden = !showDownloadControls
        iconDockRow.isHidden = !showDownloadControls
        cancelButton.isHidden = !isBusy
        checkButton.isHidden = isBusy || showDownloadControls
    }

    func updateLiveDownloadProgress(_ progress: Float, statusText: String, statusTone: StatusTone = .normal) {
        progressView.isHidden = false
        progressView.setProgress(min(max(progress, 0.02), 1.0), animated: false)
        applyStatusTone(statusTone)
        statusLabel.text = statusText
        statusLabel.isHidden = false
    }
}

private final class SoftwareUpdateNotesBoxControl: UIControl {
    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: 0.13) {
                self.alpha = self.isHighlighted ? 0.80 : 1.0
                self.transform = self.isHighlighted ? CGAffineTransform(scaleX: 0.985, y: 0.985) : .identity
            }
        }
    }
}

private final class SoftwareUpdateMiniActionTile: UIControl {
    private let iconView = UIImageView()
    private let label = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        applyContinuousCorners(12)

        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 4
        stack.isUserInteractionEnabled = false
        addSubview(stack)

        iconView.contentMode = .scaleAspectFit
        label.font = UIFont.systemFont(ofSize: 12, weight: .semibold)
        label.textColor = MarcoColors.primaryText
        label.numberOfLines = 1

        stack.addArrangedSubview(iconView)
        stack.addArrangedSubview(label)

        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: topAnchor, constant: 10),
            stack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 6),
            stack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -6),
            stack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -10),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(symbol: String, title: String, tint: UIColor) {
        iconView.image = MarcoSymbols.image(symbol, pointSize: 17, weight: .semibold, hierarchicalColor: tint)
        label.text = title
    }

    func updateTitle(_ title: String) {
        label.text = title
    }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: 0.14) {
                self.transform = self.isHighlighted ? CGAffineTransform(scaleX: 0.96, y: 0.96) : .identity
                self.alpha = self.isHighlighted ? 0.78 : 1.0
            }
        }
    }
}

private final class AboutUtilityTilesCell: UITableViewCell {
    static let reuseIdentifier = "AboutUtilityTilesCell"

    var onExportBackup: ((UIView) -> Void)?
    var onOpenOfficialSite: (() -> Void)?
    var onShowMigrationReport: (() -> Void)?

    private let backupTile = AboutUtilityTileControl()
    private let officialTile = AboutUtilityTileControl()
    private let migrationTile = AboutUtilityTileControl()

    override init(style: UITableViewCell.CellStyle, reuseIdentifier: String?) {
        super.init(style: style, reuseIdentifier: reuseIdentifier)
        setup()
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    private func setup() {
        backgroundColor = MarcoColors.cardSurface
        contentView.backgroundColor = .clear
        selectionStyle = .none

        backupTile.accessibilityIdentifier = "marco.settings.about.export_backup"
        backupTile.configure(
            symbol: "square.and.arrow.up.fill",
            tint: MarcoColors.accentTint,
            title: "导出备份",
            subtitle: "本地 .json"
        )
        backupTile.addTarget(self, action: #selector(backupTapped), for: .touchUpInside)

        officialTile.accessibilityIdentifier = "marco.settings.about.official_site"
        officialTile.configure(
            symbol: "globe",
            tint: UIColor(red: 0.36, green: 0.42, blue: 0.90, alpha: 1.0),
            title: "官方下载",
            subtitle: "Releases"
        )
        officialTile.addTarget(self, action: #selector(officialTapped), for: .touchUpInside)

        migrationTile.accessibilityIdentifier = "marco.settings.about.migration_report"
        migrationTile.configure(
            symbol: "checkmark.shield.fill",
            tint: MarcoColors.success,
            title: "覆盖迁移",
            subtitle: "无损保留"
        )
        migrationTile.addTarget(self, action: #selector(migrationTapped), for: .touchUpInside)

        let row = UIStackView(arrangedSubviews: [backupTile, officialTile, migrationTile])
        row.translatesAutoresizingMaskIntoConstraints = false
        row.axis = .horizontal
        row.spacing = 10
        row.distribution = .fillEqually
        contentView.addSubview(row)

        NSLayoutConstraint.activate([
            row.topAnchor.constraint(equalTo: contentView.topAnchor, constant: 12),
            row.leadingAnchor.constraint(equalTo: contentView.leadingAnchor, constant: 12),
            row.trailingAnchor.constraint(equalTo: contentView.trailingAnchor, constant: -12),
            row.bottomAnchor.constraint(equalTo: contentView.bottomAnchor, constant: -12),
        ])
    }

    func updateMigrationSubtitle(_ subtitle: String) {
        migrationTile.updateSubtitle(subtitle)
    }

    @objc private func backupTapped() { onExportBackup?(backupTile) }
    @objc private func officialTapped() { onOpenOfficialSite?() }
    @objc private func migrationTapped() { onShowMigrationReport?() }
}

private final class AboutUtilityTileControl: UIControl {
    private let iconWrap = UIView()
    private let iconView = UIImageView()
    private let titleLabel = UILabel()
    private let subtitleLabel = UILabel()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = MarcoColors.subtleFill
        applyContinuousCorners(13)

        let stack = UIStackView()
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.axis = .vertical
        stack.alignment = .center
        stack.spacing = 4
        stack.isUserInteractionEnabled = false
        addSubview(stack)

        iconWrap.translatesAutoresizingMaskIntoConstraints = false
        iconWrap.applyContinuousCorners(10)
        iconView.translatesAutoresizingMaskIntoConstraints = false
        iconView.contentMode = .scaleAspectFit
        iconWrap.addSubview(iconView)

        titleLabel.font = UIFont.systemFont(ofSize: 13, weight: .semibold)
        titleLabel.textColor = MarcoColors.primaryText
        titleLabel.numberOfLines = 1

        subtitleLabel.font = UIFont.systemFont(ofSize: 11, weight: .regular)
        subtitleLabel.textColor = MarcoColors.secondaryText
        subtitleLabel.numberOfLines = 1

        stack.addArrangedSubview(iconWrap)
        stack.addArrangedSubview(titleLabel)
        stack.addArrangedSubview(subtitleLabel)

        NSLayoutConstraint.activate([
            iconWrap.widthAnchor.constraint(equalToConstant: 34),
            iconWrap.heightAnchor.constraint(equalToConstant: 34),
            iconView.centerXAnchor.constraint(equalTo: iconWrap.centerXAnchor),
            iconView.centerYAnchor.constraint(equalTo: iconWrap.centerYAnchor),

            stack.topAnchor.constraint(equalTo: topAnchor, constant: 11),
            stack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 6),
            stack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -6),
            stack.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -11),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    func configure(symbol: String, tint: UIColor, title: String, subtitle: String) {
        iconWrap.backgroundColor = tint.withAlphaComponent(0.15)
        iconView.image = MarcoSymbols.image(symbol, pointSize: 16, weight: .semibold, hierarchicalColor: tint)
        titleLabel.text = title
        subtitleLabel.text = subtitle
    }

    func updateSubtitle(_ subtitle: String) {
        subtitleLabel.text = subtitle
    }

    override var isHighlighted: Bool {
        didSet {
            UIView.animate(withDuration: 0.14) {
                self.transform = self.isHighlighted ? CGAffineTransform(scaleX: 0.96, y: 0.96) : .identity
                self.alpha = self.isHighlighted ? 0.80 : 1.0
            }
        }
    }
}

public final class AboutAndUpdateSettingsViewController: MarcoBaseSettingsTableController {
    private enum PostDownloadTarget {
        case none
        case trollStore
        case signingToolShareSheet
    }

    private var activeTask: Task<Void, Never>?
    private var fetchedRelease: AppUpdateRelease?
    private var fetchedRelation: UpdateVersionRelation?
    private var savedIpaUrl: URL?
    private var isChecking = false
    private var isDownloading = false
    private var downloadProgress: Float?
    private var statusText = "自动匹配国内镜像与 GitHub Releases，校验后支持巨魔 / 轻松签一键导入。"
    private var statusTone: SoftwareUpdateSummaryCell.StatusTone = .normal
    private var hasAutoCheckedOnAppear = false
    private var lastProgressPaintTime: TimeInterval = 0
    private var downloadBackgroundTaskId: UIBackgroundTaskIdentifier = .invalid
    private var didDisableIdleTimer = false

    public init(store: AppStateStore = .shared) {
        super.init(pageTitle: "软件更新与关于", store: store)
    }

    deinit {
        activeTask?.cancel()
    }

    public override func viewDidLoad() {
        super.viewDidLoad()
        tableView.register(SoftwareUpdateSummaryCell.self, forCellReuseIdentifier: SoftwareUpdateSummaryCell.reuseIdentifier)
        tableView.register(AboutUtilityTilesCell.self, forCellReuseIdentifier: AboutUtilityTilesCell.reuseIdentifier)
        updateNavigationRefreshButton()
    }

    public override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        if !hasAutoCheckedOnAppear && !isChecking && fetchedRelease == nil {
            hasAutoCheckedOnAppear = true
            checkUpdatesNow()
        }
    }

    public override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        if isMovingFromParent || isBeingDismissed {
            activeTask?.cancel()
            activeTask = nil
            endDownloadProtection()
        }
    }

    private func updateNavigationRefreshButton() {
        let symbol = isBusy ? "xmark.circle" : "arrow.clockwise"
        let item = UIBarButtonItem(
            image: MarcoSymbols.image(symbol, pointSize: 15, weight: .semibold),
            style: .plain,
            target: self,
            action: #selector(navActionTapped)
        )
        item.tintColor = isBusy ? MarcoColors.destructive : MarcoColors.accentTint
        item.accessibilityIdentifier = "marco.settings.software_update.check_or_cancel"
        navigationItem.rightBarButtonItem = item
    }

    @objc private func navActionTapped() {
        if isBusy {
            MarcoHaptics.light()
            cancelActiveOperation()
        } else {
            MarcoHaptics.selection()
            checkUpdatesNow()
        }
    }

    private static let downloadAwakeOwner = "AboutAndUpdateIpaDownload"

    private func beginDownloadProtection() {
        if !didDisableIdleTimer {
            MarcoScreenAwakeGuard.shared.setAwake(true, owner: Self.downloadAwakeOwner)
            didDisableIdleTimer = true
        }
        if downloadBackgroundTaskId == .invalid {
            downloadBackgroundTaskId = UIApplication.shared.beginBackgroundTask(withName: "MarcoMovieIpaUpdateDownload") { [weak self] in
                Task { @MainActor [weak self] in
                    self?.endBackgroundTaskOnly()
                }
            }
        }
    }

    private func endBackgroundTaskOnly() {
        if downloadBackgroundTaskId != .invalid {
            let taskId = downloadBackgroundTaskId
            downloadBackgroundTaskId = .invalid
            UIApplication.shared.endBackgroundTask(taskId)
        }
    }

    private func endDownloadProtection() {
        if didDisableIdleTimer {
            MarcoScreenAwakeGuard.shared.release(owner: Self.downloadAwakeOwner)
            didDisableIdleTimer = false
        }
        endBackgroundTaskOnly()
    }

    private var currentVersionString: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "0.9.4"
    }

    private var currentBuildNumber: Int {
        if let raw = Bundle.main.infoDictionary?["CFBundleVersion"] as? String, let n = Int(raw) {
            return n
        }
        return 132
    }

    private var isBusy: Bool {
        isChecking || isDownloading
    }

    private var hasDownloadableRelease: Bool {
        guard let release = fetchedRelease, fetchedRelation != .aheadOfChannel else { return false }
        return !release.downloadUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func formattedRemoteVersion(_ release: AppUpdateRelease) -> String {
        if release.buildNumber > 0 {
            return "v\(release.version) (\(release.buildNumber))"
        }
        return "v\(release.version)"
    }

    private func friendlyNetworkErrorDescription(_ error: Error) -> String {
        let nsErr = error as NSError
        if nsErr.domain == NSURLErrorDomain {
            switch nsErr.code {
            case NSURLErrorTimedOut:
                return "请求超时（GitHub 下载线路较慢）"
            case NSURLErrorNetworkConnectionLost:
                return "网络连接意外中断"
            case NSURLErrorNotConnectedToInternet:
                return "当前无网络连接"
            case NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed:
                return "域名解析失败"
            case NSURLErrorCannotConnectToHost:
                return "无法连接到下载服务器"
            default:
                break
            }
        }
        return error.localizedDescription
    }

    public override func numberOfSections(in tableView: UITableView) -> Int { 2 }

    public override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch section {
        case 0: return "软件更新"
        case 1: return "工具与数据保障"
        default: return nil
        }
    }

    public override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 {
            return "安装包保存于「文件 → Marco Movie → Updates」，支持断点续传与 SHA-256 校验。"
        }
        return "GPL-3.0 开源本地客户端声明：本应用不内置、不提供、不托管任何影视内容或片源。"
    }

    public override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 1
        case 1: return 1
        default: return 0
        }
    }

    public override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0 {
            let cell = tableView.dequeueReusableCell(
                withIdentifier: SoftwareUpdateSummaryCell.reuseIdentifier,
                for: indexPath
            ) as! SoftwareUpdateSummaryCell
            configureSummaryCell(cell)
            cell.onPrimaryTrollStoreTap = { [weak self] src in
                MarcoHaptics.selection()
                self?.handleInstallWithTrollStore(sourceView: src)
            }
            cell.onEsignShareTap = { [weak self] src in
                MarcoHaptics.selection()
                self?.handleImportIntoSigningTool(sourceView: src)
            }
            cell.onSaveLocalTap = { [weak self] src in
                MarcoHaptics.selection()
                self?.startVerifiedIpaDownload(postAction: .none, sourceView: src)
            }
            cell.onBrowserDownloadTap = { [weak self] in
                MarcoHaptics.selection()
                if let raw = self?.fetchedRelease?.downloadUrl, let url = URL(string: raw) {
                    self?.openExternalUrlOrCopy(url)
                }
            }
            cell.onCheckUpdatesTap = { [weak self] in
                MarcoHaptics.selection()
                self?.checkUpdatesNow()
            }
            cell.onCancelTap = { [weak self] in
                MarcoHaptics.light()
                self?.cancelActiveOperation()
            }
            cell.onViewFullNotesTap = { [weak self] in
                guard let self = self, let release = self.fetchedRelease else { return }
                MarcoHaptics.selection()
                self.openFullChangelogSubpage(for: release)
            }
            return cell
        }

        let cell = tableView.dequeueReusableCell(
            withIdentifier: AboutUtilityTilesCell.reuseIdentifier,
            for: indexPath
        ) as! AboutUtilityTilesCell
        if let r = store.lastMigrationReport, r.performed {
            cell.updateMigrationSubtitle("已迁移 \(r.subscriptionsMigrated) 订阅")
        } else {
            cell.updateMigrationSubtitle("无损保留")
        }
        cell.onExportBackup = { [weak self] src in
            MarcoHaptics.selection()
            self?.exportBackupFileNow(sourceView: src)
        }
        cell.onOpenOfficialSite = { [weak self] in
            MarcoHaptics.selection()
            if let url = URL(string: AppUpdateService.officialDownloadPageUrl) {
                self?.openExternalUrlOrCopy(url)
            }
        }
        cell.onShowMigrationReport = { [weak self] in
            guard let self = self else { return }
            MarcoHaptics.selection()
            let summary: String
            if let r = self.store.lastMigrationReport, r.performed {
                summary = "已自动完成覆盖升级迁移：\n• 订阅源：\(r.subscriptionsMigrated)\n• 观影历史：\(r.watchHistoryMigrated)\n• 收藏记录：\(r.favoritesMigrated)\n• 密钥凭证：\(r.credentialsMigrated)\n• 离线下载记录：\(r.downloadsMigrated)"
            } else {
                summary = "已完成覆盖升级无损迁移检查，所有本地订阅、收藏、网盘授权及 WebDAV 凭证均无缝保留。"
            }
            self.showMessage(title: "覆盖升级无损迁移引擎", message: summary)
        }
        return cell
    }

    private func configureSummaryCell(_ cell: SoftwareUpdateSummaryCell) {
        let curVer = currentVersionString
        let curBuild = currentBuildNumber
        let isIos14Pkg = fetchedRelease?.downloadUrl.hasSuffix("-ios14-unsigned.ipa")
            ?? AppUpdateService.prefersIos14CompatPackage()
        let channelLabel = isIos14Pkg ? "iOS 14.0+ 兼容通道" : "iOS 15+ 原生通道"

        let title: String
        let meta: String
        let isUpdateAvail = (fetchedRelation == .updateAvailable)
        let isUpToDate = (fetchedRelation == .upToDate || fetchedRelation == .aheadOfChannel)

        if isChecking {
            title = "正在检查软件更新…"
            meta = "当前 v\(curVer) (\(curBuild))"
        } else if let release = fetchedRelease {
            let remoteLabel = formattedRemoteVersion(release)
            if isUpdateAvail {
                title = "Marco Movie v\(release.version)"
                let datePart = release.publishedAt.isEmpty ? "" : " · \(String(release.publishedAt.prefix(10)))"
                meta = "v\(curVer) (\(curBuild)) → \(remoteLabel)\(datePart)"
            } else {
                title = "已是最新版本"
                meta = "当前 v\(curVer) (\(curBuild)) · 通道最新 \(remoteLabel)"
            }
        } else {
            title = "Marco Movie iOS"
            meta = "当前版本 v\(curVer) (\(curBuild))"
        }

        cell.configure(
            title: title,
            meta: meta,
            channelBadge: channelLabel,
            isBusy: isBusy,
            isUpdateAvailable: isUpdateAvail,
            isUpToDate: isUpToDate,
            hasDownloadableRelease: hasDownloadableRelease,
            hasSavedLocalIpa: savedIpaUrl != nil,
            progress: isDownloading ? (downloadProgress ?? 0.05) : nil,
            statusText: statusText,
            statusTone: statusTone,
            releaseNotes: fetchedRelease?.releaseNotes ?? ""
        )
    }

    private func updatesStorageDirectory() throws -> URL {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let dir = docs.appendingPathComponent("Updates", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func cancelActiveOperation() {
        let wasDownloading = isDownloading
        activeTask?.cancel()
        activeTask = nil
        isChecking = false
        isDownloading = false
        downloadProgress = nil
        endDownloadProtection()
        updateNavigationRefreshButton()
        statusTone = .normal
        if wasDownloading,
           let release = fetchedRelease,
           let dir = try? updatesStorageDirectory()
        {
            let partial = AppUpdateService.partialDownloadBytes(for: release, in: dir)
            if partial > 0 {
                let mb = Double(partial) / 1_048_576.0
                statusText = String(format: "已暂停下载（保留 %.1f MB），再次点击可断点续传。", mb)
            } else {
                statusText = "已取消当前操作。"
            }
        } else {
            statusText = "已取消当前操作。"
        }
        tableView.reloadSections(IndexSet(integer: 0), with: .automatic)
    }

    private func checkUpdatesNow() {
        activeTask?.cancel()
        isChecking = true
        isDownloading = false
        downloadProgress = nil
        savedIpaUrl = nil
        statusTone = .normal
        statusText = "正在连接国内镜像与 GitHub Releases 检查更新…"
        updateNavigationRefreshButton()
        tableView.reloadSections(IndexSet(integer: 0), with: .none)

        let ver = currentVersionString
        let build = currentBuildNumber
        let service = store.appUpdateService

        activeTask = Task { [weak self] in
            guard let self = self else { return }
            do {
                let outcome = try await service.checkForUpdate(
                    currentVersion: ver,
                    currentBuild: build
                )
                guard !Task.isCancelled else { return }
                self.fetchedRelease = outcome.release
                self.fetchedRelation = outcome.relation
                self.isChecking = false
                self.statusTone = .normal
                self.updateNavigationRefreshButton()
                let hasUrl = !outcome.release.downloadUrl
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .isEmpty
                switch outcome.relation {
                case .updateAvailable:
                    let versionLabel = self.formattedRemoteVersion(outcome.release)
                    self.statusText = hasUrl
                        ? "发现新版本 \(versionLabel)，可一键用巨魔更新或导入轻松签。"
                        : "发现新版本 \(versionLabel)，请前往官方下载站手动下载并覆盖安装（本地配置与收藏完整保留）。"
                case .upToDate:
                    self.statusText = hasUrl
                        ? "当前已是最新版本，也可随时重新下载安装包覆盖或备份。"
                        : "当前已是最新版本。"
                case .aheadOfChannel:
                    self.statusText = "当前版本高于在线通道版本。"
                }
                self.tableView.reloadSections(IndexSet(integer: 0), with: .automatic)
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                self.isChecking = false
                self.statusTone = .error
                self.updateNavigationRefreshButton()
                self.statusText = "检查更新失败：\(self.friendlyNetworkErrorDescription(error))。"
                self.tableView.reloadSections(IndexSet(integer: 0), with: .automatic)
            }
        }
    }

    private func handleInstallWithTrollStore(sourceView: UIView?) {
        if let fileUrl = savedIpaUrl, FileManager.default.fileExists(atPath: fileUrl.path) {
            launchTrollStoreOrFallbackShare(fileUrl: fileUrl, sourceView: sourceView)
            return
        }
        startVerifiedIpaDownload(postAction: .trollStore, sourceView: sourceView)
    }

    private func handleImportIntoSigningTool(sourceView: UIView?) {
        if let fileUrl = savedIpaUrl, FileManager.default.fileExists(atPath: fileUrl.path) {
            shareLocalIpaFile(fileUrl, forTrollStore: false, sourceView: sourceView)
            return
        }
        startVerifiedIpaDownload(postAction: .signingToolShareSheet, sourceView: sourceView)
    }

    private func startVerifiedIpaDownload(postAction: PostDownloadTarget, sourceView: UIView?) {
        guard let release = fetchedRelease, !isDownloading else { return }
        activeTask?.cancel()
        isDownloading = true
        isChecking = false
        downloadProgress = 0.02
        lastProgressPaintTime = 0
        statusTone = .normal
        if let dir = try? updatesStorageDirectory() {
            let resumedBytes = AppUpdateService.partialDownloadBytes(for: release, in: dir)
            if resumedBytes > 0 {
                statusText = String(format: "正在从 %.1f MB 继续断点续传安装包…", Double(resumedBytes) / 1_048_576.0)
            } else {
                statusText = "正在连接已发布的 IPA 安装包…"
            }
        } else {
            statusText = "正在连接已发布的 IPA 安装包…"
        }
        beginDownloadProtection()
        updateNavigationRefreshButton()
        tableView.reloadSections(IndexSet(integer: 0), with: .none)

        let service = store.appUpdateService
        activeTask = Task { [weak self] in
            guard let self = self else { return }
            defer { self.endDownloadProtection() }
            do {
                let targetDir = try self.updatesStorageDirectory()
                let verifiedUrl = try await service.downloadVerifiedIpa(
                    release: release,
                    destinationDirectory: targetDir,
                    onProgress: { [weak self] prog in
                        Task { @MainActor [weak self] in
                            self?.handleDownloadProgress(prog)
                        }
                    }
                )
                guard !Task.isCancelled else { return }
                self.isDownloading = false
                self.downloadProgress = nil
                self.savedIpaUrl = verifiedUrl
                self.statusTone = .success
                self.updateNavigationRefreshButton()
                self.statusText = "IPA 已通过 SHA-256 完整性校验，可直接导入巨魔或轻松签。"
                self.tableView.reloadSections(IndexSet(integer: 0), with: .automatic)

                switch postAction {
                case .trollStore:
                    self.launchTrollStoreOrFallbackShare(fileUrl: verifiedUrl, sourceView: sourceView)
                case .signingToolShareSheet:
                    self.shareLocalIpaFile(verifiedUrl, forTrollStore: false, sourceView: sourceView)
                case .none:
                    break
                }
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                self.isDownloading = false
                self.downloadProgress = nil
                self.statusTone = .error
                self.updateNavigationRefreshButton()
                let reason = self.friendlyNetworkErrorDescription(error)
                let savedBytes = (try? self.updatesStorageDirectory()).map {
                    AppUpdateService.partialDownloadBytes(for: release, in: $0)
                } ?? 0
                if savedBytes > 0 {
                    let savedMbText = String(format: "%.1f", Double(savedBytes) / 1_048_576.0)
                    self.statusText = "下载未完成（已保留 \(savedMbText) MB）：\(reason)。可继续断点续传或用浏览器下载。"
                } else {
                    self.statusText = "下载未完成：\(reason)。请重试或用浏览器下载。"
                }
                self.tableView.reloadSections(IndexSet(integer: 0), with: .automatic)
            }
        }
    }

    private func handleDownloadProgress(_ prog: UpdateDownloadProgress) {
        guard isDownloading else { return }
        let now = Date().timeIntervalSinceReferenceDate
        let isFinal = prog.isVerifyingSha256
            || prog.retryAttempt > 0
            || (prog.totalBytesExpected > 0 && prog.bytesWritten >= prog.totalBytesExpected)
        if !isFinal && (now - lastProgressPaintTime) < 0.12 {
            return
        }
        lastProgressPaintTime = now

        let fraction = Float(prog.fractionCompleted ?? 0.05)
        downloadProgress = prog.isVerifyingSha256 ? 1.0 : fraction
        statusTone = .normal
        if prog.isVerifyingSha256 {
            statusText = "下载完成，正在校验 SHA-256 完整性…"
        } else if prog.retryAttempt > 0 {
            let recMb = Double(prog.bytesWritten) / 1_048_576.0
            let totalRetries = max(1, prog.maxRetries)
            if prog.totalBytesExpected > 0 {
                let totMb = Double(prog.totalBytesExpected) / 1_048_576.0
                statusText = String(
                    format: "网络波动，断点续传中（第 %d/%d 次 · %.1f / %.1f MB）…",
                    prog.retryAttempt,
                    totalRetries,
                    recMb,
                    totMb
                )
            } else if prog.bytesWritten > 0 {
                statusText = String(
                    format: "网络波动，断点续传中（第 %d/%d 次 · %.1f MB）…",
                    prog.retryAttempt,
                    totalRetries,
                    recMb
                )
            } else {
                statusText = "连接超时，正在重连（第 \(prog.retryAttempt)/\(totalRetries) 次）…"
            }
        } else if prog.totalBytesExpected > 0 {
            let recMb = Double(prog.bytesWritten) / 1_048_576.0
            let totMb = Double(prog.totalBytesExpected) / 1_048_576.0
            statusText = String(format: "正在下载安装包 %.1f / %.1f MB…", recMb, totMb)
        } else {
            let recMb = Double(prog.bytesWritten) / 1_048_576.0
            statusText = String(format: "正在下载安装包 %.1f MB…", recMb)
        }

        if let summaryCell = tableView.cellForRow(at: IndexPath(row: 0, section: 0)) as? SoftwareUpdateSummaryCell {
            summaryCell.updateLiveDownloadProgress(downloadProgress ?? 0.05, statusText: statusText, statusTone: statusTone)
        }
    }

    private func launchTrollStoreOrFallbackShare(fileUrl: URL, sourceView: UIView?) {
        let localTrollUrl = try? AppUpdateService.trollStoreInstallUrl(for: fileUrl)
        let remoteTrollUrl: URL? = {
            guard let raw = fetchedRelease?.downloadUrl, let remote = URL(string: raw) else { return nil }
            return try? AppUpdateService.trollStoreInstallUrl(for: remote)
        }()

        if let trollUrl = localTrollUrl, UIApplication.shared.canOpenURL(trollUrl) {
            UIApplication.shared.open(trollUrl, options: [:]) { [weak self] opened in
                guard let self = self else { return }
                if opened {
                    self.statusText = "已请求巨魔（TrollStore）打开本地已校验 IPA，请在巨魔中确认安装。"
                    self.tableView.reloadRows(at: [IndexPath(row: 0, section: 0)], with: .none)
                } else if let fallbackRemote = remoteTrollUrl, UIApplication.shared.canOpenURL(fallbackRemote) {
                    UIApplication.shared.open(fallbackRemote, options: [:]) { [weak self] openedRemote in
                        if !openedRemote {
                            self?.shareLocalIpaFile(fileUrl, forTrollStore: true, sourceView: sourceView)
                        }
                    }
                } else {
                    self.shareLocalIpaFile(fileUrl, forTrollStore: true, sourceView: sourceView)
                }
            }
            return
        }

        if let fallbackRemote = remoteTrollUrl, UIApplication.shared.canOpenURL(fallbackRemote) {
            UIApplication.shared.open(fallbackRemote, options: [:]) { [weak self] opened in
                if !opened {
                    self?.shareLocalIpaFile(fileUrl, forTrollStore: true, sourceView: sourceView)
                }
            }
            return
        }

        shareLocalIpaFile(fileUrl, forTrollStore: true, sourceView: sourceView)
    }

    private func shareLocalIpaFile(_ fileUrl: URL, forTrollStore: Bool, sourceView: UIView?) {
        statusText = forTrollStore
            ? "请在系统菜单中选择 TrollStore（巨魔）完成更新。"
            : "请在系统菜单中选择轻松签（ESign）或其他签名工具导入 IPA。"
        tableView.reloadRows(at: [IndexPath(row: 0, section: 0)], with: .none)

        let activityVC = UIActivityViewController(activityItems: [fileUrl], applicationActivities: nil)
        anchorPopover(activityVC.popoverPresentationController, to: sourceView)
        present(activityVC, animated: true)
    }

    private func openFullChangelogSubpage(for release: AppUpdateRelease, animated: Bool = true) {
        if let nav = navigationController {
            guard !(nav.topViewController is ReleaseChangelogViewController),
                  !(nav.viewControllers.last is ReleaseChangelogViewController)
            else {
                return
            }
            let changelogVC = ReleaseChangelogViewController(
                release: release,
                currentVersion: currentVersionString,
                currentBuild: currentBuildNumber,
                relation: fetchedRelation
            )
            nav.pushViewController(changelogVC, animated: animated)
        } else {
            guard presentedViewController == nil else { return }
            let changelogVC = ReleaseChangelogViewController(
                release: release,
                currentVersion: currentVersionString,
                currentBuild: currentBuildNumber,
                relation: fetchedRelation
            )
            changelogVC.installModalDismissButtonIfNeeded()
            let nav = UINavigationController(rootViewController: changelogVC)
            nav.modalPresentationStyle = .pageSheet
            present(nav, animated: animated)
        }
    }

    private func openExternalUrlOrCopy(_ url: URL) {
        UIApplication.shared.open(url, options: [:]) { [weak self] opened in
            guard let self = self, !opened else { return }
            UIPasteboard.general.string = url.absoluteString
            self.statusText = "已复制下载地址到剪贴板，请粘贴到 Safari 打开。"
            self.tableView.reloadRows(at: [IndexPath(row: 0, section: 0)], with: .none)
        }
    }

    // MARK: - Testing Hooks

    public func injectFetchedReleaseForTesting(
        _ release: AppUpdateRelease,
        relation: UpdateVersionRelation = .updateAvailable
    ) {
        activeTask?.cancel()
        activeTask = nil
        hasAutoCheckedOnAppear = true
        isChecking = false
        isDownloading = false
        fetchedRelease = release
        fetchedRelation = relation
        statusTone = .normal
        statusText = "发现新版本 \(formattedRemoteVersion(release))，可一键用巨魔更新或导入轻松签。"
        loadViewIfNeeded()
        tableView.reloadData()
        tableView.layoutIfNeeded()
    }

    public func triggerViewFullChangelogForTesting(animated: Bool = false) {
        guard let release = fetchedRelease else { return }
        openFullChangelogSubpage(for: release, animated: animated)
    }
}
