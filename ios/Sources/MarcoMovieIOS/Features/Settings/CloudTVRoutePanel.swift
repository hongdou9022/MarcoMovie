import MarcoIOSCore
import UIKit

final class CloudTVRoutePanel: UITableViewController {
    private let store: AppStateStore
    private var rows = [CloudTVSearchStats.Row]()
    private var generation = UUID()

    init(store: AppStateStore) {
        self.store = store
        super.init(style:.insetGrouped)
        title = "线路评分与搜索统计"
    }
    required init?(coder: NSCoder) { return nil }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reload()
    }
    private func reload() {
        let ticket = UUID()
        generation = ticket
        let sites = store.visibleAvailableSites()
        let context = CloudTVSearchContext()
        rows.removeAll()
        tableView.reloadData()
        Task { [weak self] in
            let result = await CloudTVSearchStats.shared.rows(sites, context: context)
            guard let self, ticket == self.generation, context.current, !self.store.isPrivacySpaceUnlocked else { return }
            self.rows = result.sorted { ($0.route?.score ?? -1) > ($1.route?.score ?? -1) }
            self.tableView.reloadData()
        }
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        NotificationCenter.default.addObserver(self, selector: #selector(accountChanged),
                                               name: .cloudTVSessionChanged, object: nil)
    }

    @objc private func accountChanged() { reload() }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        rows.isEmpty ? "当前账号和网络暂无可用片源" : "当前网络 · 播放评分取最近 14 天"
    }
    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        "聚合搜索只统计页面接收的实际请求。缓存、取消和人机验证不计入。点击片源可分别重置播放评分和搜索统计。"
    }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { rows.count }
    override func tableView(_ tableView: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let row = rows[path.row]
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.textLabel?.text = row.site.name + (row.route.map { " · \($0.score) 分" } ?? "")
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        var lines = [String]()
        if let s = row.route {
            var parts = ["播放成功 \(s.successes)", "失败 \(s.failures)", "缓冲 \(s.stalls)"]
            if let ms = s.frame, ms >= 0 { parts.append("最近首帧 \(ms) ms") }
            if let px = s.pixels, px > 0 { parts.append("短边 \(px) px") }
            if let rate = s.deliveryPercent { parts.append("带宽满足度 \(rate)%") }
            lines.append(parts.joined(separator: " · "))
        }
        if let s = row.counts, s.total > 0 {
            let mean = s.meanMs.map { " · 平均 \($0) ms" } ?? ""
            lines.append("搜索成功 \(s.successful)/\(s.total)（\(s.successful * 100 / s.total)%）" + mean)
            lines.append("命中 \(s.hits)（\(s.hits * 100 / s.total)%） · 无匹配 \(s.empty) · 失败 \(s.failures) · 超时 \(s.timeouts)")
        } else { lines.append("暂无搜索样本") }
        cell.detailTextLabel?.text = lines.joined(separator: "\n")
        cell.selectionStyle = row.counts == nil && row.route == nil ? .none : .default
        return cell
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at: path, animated: true)
        let row = rows[path.row]
        guard row.counts != nil || row.route != nil else { return }
        let alert = UIAlertController(title: row.site.name, message: "仅重置当前网络下该片源的指定数据。", preferredStyle: .alert)
        let cancel = UIAlertAction(title: "取消", style: .cancel)
        alert.addAction(cancel)
        alert.preferredAction = cancel
        if row.counts != nil {
            alert.addAction(UIAlertAction(title: "重置搜索统计", style: .destructive) { [weak self] _ in
                guard let self, self.store.visibleAvailableSites().contains(row.site) else { return }
                Task {
                    let cleared = await CloudTVSearchStats.shared.reset(row)
                    self.reload()
                    if !cleared {
                        let message = UIAlertController(title: "统计已更新，保留最新样本", message: nil, preferredStyle: .alert)
                        message.addAction(UIAlertAction(title: "知道了", style: .default))
                        self.present(message, animated: true)
                    }
                }
            })
        }
        if row.route != nil {
            alert.addAction(UIAlertAction(title: "重置线路评分", style: .destructive) { [weak self] _ in
                guard let self, row.context.current, self.store.visibleAvailableSites().contains(row.site) else {
                    self?.reload()
                    return
                }
                CloudTVRoutes.reset(row.site) { [weak self] in Task { @MainActor in self?.reload() } }
            })
        }
        present(alert, animated: true)
    }
}
