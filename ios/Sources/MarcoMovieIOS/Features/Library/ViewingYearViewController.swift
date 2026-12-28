// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import MarcoIOSCore
import UIKit

private func viewingDuration(_ milliseconds: Int) -> String {
    let minutes = milliseconds / 60_000
    if minutes == 0 { return milliseconds > 0 ? "不足 1 分钟" : "0 分钟" }
    if minutes < 60 { return "\(minutes) 分钟" }
    let rest = minutes % 60
    return "\(minutes / 60) 小时" + (rest == 0 ? "" : " \(rest) 分钟")
}

@MainActor
private final class ViewingMonthChart: UIControl {
    private let values: [Int]
    private let accent = UIColor(red: 0.43, green: 0.94, blue: 0.84, alpha: 1)
    private(set) var selection: Int

    init(months: [Int]) {
        values = months
        selection = months.firstIndex(of: months.max() ?? 0) ?? 0
        super.init(frame: .zero)
        isOpaque = false
        isAccessibilityElement = true
        accessibilityTraits = .adjustable
        accessibilityLabel = "每月观影时长"
        accessibilityValue = summary
        heightAnchor.constraint(equalToConstant: 108).isActive = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    var summary: String { "\(selection + 1) 月  ·  \(viewingDuration(values[selection]))" }

    private func select(_ month: Int) {
        let next = max(0, min(11, month))
        guard next != selection else { return }
        selection = next
        accessibilityValue = summary
        setNeedsDisplay()
        sendActions(for: .valueChanged)
    }

    override func accessibilityIncrement() { select(selection + 1) }
    override func accessibilityDecrement() { select(selection - 1) }

    override func beginTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
        select(Int(touch.location(in: self).x * 12 / max(1, bounds.width)))
        return true
    }
    override func continueTracking(_ touch: UITouch, with event: UIEvent?) -> Bool {
        beginTracking(touch, with: event)
    }

    override func draw(_ rect: CGRect) {
        let step = bounds.width / 12
        let width = min(22, step * 0.56)
        let peak = CGFloat(max(1, values.max() ?? 0))
        for (index, duration) in values.enumerated() {
            let mid = (CGFloat(index) + 0.5) * step
            let h = max(3, CGFloat(duration) / peak * (bounds.height - 24))
            let bar = CGRect(x: mid - width / 2, y: bounds.height - 22 - h, width: width, height: h)
            let selected = index == selection
            let ink = selected ? accent : UIColor.white.withAlphaComponent(duration > 0 ? 0.57 : 0.18)
            ink.setFill()
            UIBezierPath(roundedRect: bar, cornerRadius: min(5, h / 2)).fill()
            let number = "\(index + 1)" as NSString
            let attrs: [NSAttributedString.Key: Any] = [
                .font: UIFont.monospacedDigitSystemFont(ofSize: 11, weight: .semibold),
                .foregroundColor: selected ? accent : UIColor.white.withAlphaComponent(0.72)
            ]
            number.draw(at: CGPoint(x: mid - number.size(withAttributes: attrs).width / 2, y: bounds.height - 16),
                        withAttributes: attrs)
        }
    }
}

@MainActor
final class ViewingYearViewController: UITableViewController {
    private let store: AppStateStore
    private var year = Calendar(identifier: .gregorian).component(.year, from: Date())
    private var report: ViewingYear?
    private var groups: [(String, [ViewingYear.Rank])] = []
    private var loadTask: Task<Void, Never>?

    init(store: AppStateStore) {
        self.store = store
        super.init(style: .insetGrouped)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    deinit { loadTask?.cancel() }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "观影年度报告"
        navigationItem.largeTitleDisplayMode = .never
        tableView.accessibilityIdentifier = "marco.viewing.year"
        tableView.rowHeight = UITableView.automaticDimension
        tableView.estimatedRowHeight = 64
        for name in [Notification.Name.marcoPrivacyDidChange, .marcoStateDidChange] {
            NotificationCenter.default.addObserver(self, selector: #selector(reload), name: name, object: nil)
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        navigationController?.setNavigationBarHidden(false, animated: animated)
        reload()
    }

    @objc private func reload() {
        loadTask?.cancel()
        guard !store.isPrivacySpaceUnlocked, !store.isSimulatorDemoMode else {
            report = nil
            groups = []
            navigationItem.rightBarButtonItem = nil
            tableView.reloadData()
            if navigationController?.topViewController === self { navigationController?.popViewController(animated: false) }
            return
        }
        let storage = store.storage
        let config = store.config
        let requested = year
        loadTask = Task { [weak self] in
            let (years, value) = await Task.detached(priority: .userInitiated) {
                let journal = storage.visibleViewingJournal(for: config)
                let current = Calendar(identifier: .gregorian).component(.year, from: Date())
                let years = Set(journal.years + [current]).sorted(by: >)
                return (years, journal.report(year: years.contains(requested) ? requested : current))
            }.value
            guard !Task.isCancelled, let self, !self.store.isPrivacySpaceUnlocked else { return }
            self.year = value.year
            self.report = value
            self.groups = value.total == 0 ? [] : [
                ("偏好类型", value.genres), ("常看演员", value.actors), ("常看导演", value.directors)
            ]
            let options = years.map { year in
                UIAction(title: "\(year) 年", state: year == value.year ? .on : .off) { [weak self] _ in
                    self?.year = year
                    self?.reload()
                }
            }
            self.navigationItem.rightBarButtonItem = UIBarButtonItem(
                title: "\(value.year) 年", image: nil, primaryAction: nil, menu: UIMenu(children: options)
            )
            self.tableView.reloadData()
        }
    }

    private func overview(_ value: ViewingYear) -> UITableViewCell {
        let cell = UITableViewCell(style: .default, reuseIdentifier: nil)
        cell.selectionStyle = .none
        cell.backgroundColor = UIColor(red: 0.055, green: 0.115, blue: 0.20, alpha: 1)
        let stack = UIStackView()
        stack.axis = .vertical
        stack.spacing = 10
        stack.translatesAutoresizingMaskIntoConstraints = false
        cell.contentView.addSubview(stack)
        let guide = cell.contentView.layoutMarginsGuide
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: guide.trailingAnchor),
            stack.topAnchor.constraint(equalTo: guide.topAnchor, constant: 12),
            stack.bottomAnchor.constraint(equalTo: guide.bottomAnchor, constant: -12)
        ])
        func line(_ text: String, _ style: UIFont.TextStyle, _ color: UIColor) -> UILabel {
            let label = UILabel()
            label.font = UIFont.preferredFont(forTextStyle: style)
            label.adjustsFontForContentSizeCategory = true
            label.numberOfLines = 0
            label.text = text
            label.textColor = color
            stack.addArrangedSubview(label)
            return label
        }
        let mint = UIColor(red: 0.43, green: 0.94, blue: 0.84, alpha: 1)
        _ = line("\(value.year)  /  我的观影时光", .headline, mint)
        _ = line(viewingDuration(value.total), .largeTitle, .white)
        if value.total > 0 {
            let stats = line("共看过 \(value.workCount) 部作品，观影 \(value.activeDays) 天", .subheadline, .white)
            stack.setCustomSpacing(22, after: stats)
            let chart = ViewingMonthChart(months: value.monthly)
            stack.addArrangedSubview(chart)
            let summary = line(chart.summary, .headline, mint)
            chart.addAction(UIAction { [weak chart, weak summary] _ in summary?.text = chart?.summary }, for: .valueChanged)
            _ = line("轻点月份查看时长", .caption1, .white.withAlphaComponent(0.7))
        } else {
            _ = line("开始播放后，这里会记录你的观影时光。历史续播进度无法还原实际观看时长。", .body, .white)
        }
        return cell
    }

    override func numberOfSections(in tableView: UITableView) -> Int { report == nil ? 0 : 1 + groups.count }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        section == 0 ? 1 : max(1, min(groups[section - 1].1.count, 5))
    }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        section == 0 ? nil : groups[section - 1].0
    }

    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        guard section == groups.count else { return nil }
        return "仅统计本机公开观影记录中实际播放的时间，删除记录会同步移除对应统计。按关联作品的观影时长排名，同一部作品可计入多个类型和演职员。"
    }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        if indexPath.section == 0, let report { return overview(report) }
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.selectionStyle = .none
        let list = groups[indexPath.section - 1].1
        guard list.indices.contains(indexPath.row) else {
            cell.textLabel?.text = "已看作品暂无相关资料"
            cell.textLabel?.textColor = .secondaryLabel
            return cell
        }
        let rank = list[indexPath.row]
        cell.textLabel?.text = String(format: "%02d   ", indexPath.row + 1) + rank.name
        cell.textLabel?.numberOfLines = 0
        cell.textLabel?.font = .preferredFont(forTextStyle: .headline)
        cell.detailTextLabel?.font = .preferredFont(forTextStyle: .subheadline)
        cell.detailTextLabel?.text = "\(rank.works) 部作品  ·  \(viewingDuration(rank.milliseconds))"
        cell.detailTextLabel?.textColor = .secondaryLabel
        cell.detailTextLabel?.numberOfLines = 0
        cell.imageView?.image = UIImage(systemName: indexPath.row == 0 ? "star.fill" : "star")
        cell.imageView?.tintColor = indexPath.row == 0 ? .systemOrange : .tertiaryLabel
        return cell
    }
}
