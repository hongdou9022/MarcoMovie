import MarcoIOSCore
import UIKit

final class CloudTVRoutePanel: UITableViewController {
    private let store: AppStateStore
    private var rows: [(CmsSite,CloudTVRoutes.Summary)] = []

    init(store: AppStateStore) {
        self.store = store
        super.init(style:.insetGrouped)
        title = "线路评分"
    }
    required init?(coder: NSCoder) { return nil }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reload()
    }
    private func reload() {
        rows = store.visibleAvailableSites().compactMap { site in
            CloudTVRoutes.summary(site).map { (site,$0) }
        }.sorted { $0.1.score > $1.1.score }
        tableView.reloadData()
    }
    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        rows.isEmpty ? "当前账号和网络暂无样本" : "本机当前网络 · 最近 14 天"
    }
    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        "点击片源可重置本网络下该片源的样本。手选线路、历史和指定偏好优先。"
    }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { rows.count }
    override func tableView(_ tableView: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let (site,s) = rows[path.row]
        let cell = UITableViewCell(style:.subtitle, reuseIdentifier:nil)
        cell.textLabel?.text = "\(site.name) · \(s.score) 分"
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        var parts = ["成功 \(s.successes) 次", "失败 \(s.failures) 次", "缓冲 \(s.stalls) 次"]
        if let ms = s.frame, ms >= 0 { parts.append("最近首帧 \(ms) ms") }
        if let px = s.pixels, px > 0 { parts.append("短边 \(px) px") }
        if let rate = s.deliveryPercent { parts.append("带宽满足度 \(rate)%") }
        cell.detailTextLabel?.text = parts.joined(separator:" · ")
        return cell
    }
    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at:path, animated:true)
        let site = rows[path.row].0
        let network = CloudTVRoutes.network
        let alert = UIAlertController(title:"重置此片源评分？",message:site.name,preferredStyle:.alert)
        alert.addAction(UIAlertAction(title:"取消",style:.cancel))
        alert.addAction(UIAlertAction(title:"重置",style:.destructive) { [weak self] _ in
            guard network == CloudTVRoutes.network else { self?.reload(); return }
            CloudTVRoutes.reset(site) { [weak self] in Task { @MainActor in self?.reload() } }
        })
        present(alert,animated:true)
    }
}
