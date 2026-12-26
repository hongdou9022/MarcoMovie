import UIKit
import MarcoIOSCore

@MainActor
final class CloudTVRecordsPanel: UITableViewController {
    private let owner: String
    private let store: AppStateStore
    private var selectedDay: Int?
    private var series: [CloudTVSeries] {
        let all = status?.series ?? []
        guard let day = selectedDay else { return all }
        return all.filter { day == 7 ? $0.days == 0 : $0.days & (1 << day) != 0 }
    }
    private let library = CloudTVLibrary.shared
    private var status: CloudTVLibraryStatus?
    private var busy = false
    private var note: String?
    static let days = ["周一","周二","周三","周四","周五","周六","周日"]

    init(owner: String, store: AppStateStore = .shared) {
        self.owner = owner
        self.store = store
        super.init(style: .insetGrouped)
        title = owner == "guest" ? "我的追剧" : "记录与同步"
        navigationItem.rightBarButtonItem = UIBarButtonItem(title:"全部",style:.plain,target:self,action:#selector(filterDay))
    }
    required init?(coder: NSCoder) { return nil }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.cellLayoutMarginsFollowReadableWidth = true
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .cloudTVLibraryChanged, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .cloudTVSessionChanged, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .marcoPrivacyDidChange, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .cloudTVSeriesChecked, object: nil)
        perform {
            await self.library.synchronize(owner: self.owner)
            self.store.checkSeries(owner: self.owner, force: false)
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        if status != nil { changed() }
    }

    @objc private func filterDay() {
        let dialog = UIAlertController(title:"按更新日筛选",message:nil,preferredStyle:.actionSheet)
        for (index,label) in (Self.days + ["未定档","全部"]).enumerated() {
            dialog.addAction(UIAlertAction(title:label,style:.default) { [weak self] _ in
                self?.selectedDay = index == 8 ? nil : index
                self?.navigationItem.rightBarButtonItem?.title = label
                self?.tableView.reloadData()
            })
        }
        dialog.addAction(UIAlertAction(title:"取消",style:.cancel))
        dialog.popoverPresentationController?.barButtonItem = navigationItem.rightBarButtonItem
        present(dialog,animated:true)
    }

    @objc private func changed() {
        if CloudTVLibrary.scheduleOwner != owner || store.isPrivacySpaceUnlocked {
            status = nil
            tableView.reloadData()
            navigationController?.popViewController(animated: true)
        } else if !busy { perform {} }
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        guard !busy, !store.isPrivacySpaceUnlocked, CloudTVLibrary.scheduleOwner == owner else { return }
        busy = true
        note = nil
        tableView.reloadData()
        Task {
            do { try await action() }
            catch CloudTVError.status(413) { note = "排期最多 200 部，请先移除不再追的作品。" }
            catch { note = "修改未确认，请核对输入或刷新后重试。" }
            let current = try? await library.status(owner: owner)
            status = !store.isPrivacySpaceUnlocked && owner == CloudTVLibrary.scheduleOwner ? current : nil
            busy = false
            tableView.reloadData()
        }
    }

    override func numberOfSections(in tableView: UITableView) -> Int { 3 }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return owner == "guest" ? 1 : 3
        case 1: return status?.conflicts.count ?? 0
        default: return 1 + series.count
        }
    }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        [owner == "guest" ? "本机排期" : "网站观影库","待核对 \(status?.conflicts.count ?? 0) 项","我的追剧 · 排期"][section]
    }

    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 { return note ?? status?.note }
        return section == 2 ? "轻点剧名播放、搜索或修改更新日，可多选。未选择日期表示未定档。" : nil
    }

    override func tableView(_ tableView: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        cell.isUserInteractionEnabled = !busy
        cell.accessoryType = .disclosureIndicator
        switch path.section {
        case 0:
            if owner == "guest" {
                cell.textLabel?.text = "登录 CloudTV"
                break
            }
            if path.row == 2 {
                cell.textLabel?.text = "管理收藏、历史与来源"
                break
            }
            if path.row == 1 {
                cell.textLabel?.text = store.checkingSeries ? "正在检查更新…" : "检查追剧更新"
                let unread = status?.observations.values.filter { $0.unread > 0 }.count ?? 0
                cell.detailTextLabel?.text = "有更新 \(unread) 部 · 检查失败 \(store.failedSeries.count) 部"
                break
            }
            cell.textLabel?.text = busy ? "同步中…" : "立即同步"
            cell.detailTextLabel?.text = "历史、收藏、分集进度和排期 · 待处理 \(status?.pending ?? 0) 项"
        case 1:
            let issue = status?.conflicts[path.row]
            cell.textLabel?.text = issue?.title
            cell.detailTextLabel?.text = issue?.message
        default:
            if path.row == 0 { cell.textLabel?.text = "添加追剧" }
            else if series.indices.contains(path.row - 1) {
                let item = series[path.row - 1]
                cell.textLabel?.text = item.title
                let names = Self.days.enumerated().compactMap { i, name in item.days & (1 << i) != 0 ? name : nil }
                var info = [names.isEmpty ? "未定档" : names.joined(separator:"、")]
                if let checked = status?.observations[item.title] {
                    if checked.unread > 0 { info.append("新 \(checked.unread) 集") }
                    info.append("共 \(checked.count) 集")
                } else { info.append(item.site == nil ? "搜索片名关联片源" : "待检查") }
                if store.failedSeries.contains(item.title) { info.append("检查失败") }
                cell.detailTextLabel?.text = info.joined(separator:" · ")
            }
        }
        return cell
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at: path, animated: true)
        guard !busy else { return }
        if path.section == 0 {
            if owner == "guest" { navigationController?.pushViewController(CloudTVAccountPanel(store:store),animated:true) }
            else if path.row == 2 {
                navigationController?.pushViewController(CloudTVManagementPanel(owner: owner, store: store), animated: true)
            } else if path.row == 1 {
                store.checkSeries(owner: owner, force: true)
                tableView.reloadData()
            } else { perform { await self.library.synchronize(owner:self.owner) } }
            return
        }
        if path.section == 1, let issue = status?.conflicts[path.row] {
            let alert = UIAlertController(title: issue.title, message: issue.message, preferredStyle:.alert)
            alert.addAction(UIAlertAction(title: "稍后处理", style: .cancel))
            for local in issue.canReplay ? [false,true] : [false] {
                alert.addAction(UIAlertAction(title: local ? "提交本机这项变更" : "采用网站记录", style: .default) { [weak self] _ in
                    guard let self else { return }
                    self.perform { try await self.library.resolve(issue, owner:self.owner, keepLocal:local) }
                })
            }
            present(alert, animated:true)
            return
        }
        if path.row == 0 {
            let form = UIAlertController(title:"添加追剧", message:"输入剧名后选择每周更新日。", preferredStyle:.alert)
            form.addTextField { $0.placeholder = "剧名" }
            form.addAction(UIAlertAction(title:"取消", style:.cancel))
            form.addAction(UIAlertAction(title:"下一步", style:.default) { [weak self, weak form] _ in
                guard let self, let title = form?.textFields?.first?.text?.trimmingCharacters(in:.whitespacesAndNewlines),
                      !title.isEmpty else { return }
                self.edit(self.status?.series.first { $0.title == title } ?? CloudTVSeries(title:title, days:0))
            })
            present(form, animated:true)
        } else if series.indices.contains(path.row - 1) {
            let item = series[path.row - 1]
            let actions = UIAlertController(title:item.title,message:nil,preferredStyle:.alert)
            if let line = item.site, let vod = item.vod,
               let site = store.storage.resolveSite(matching:CmsSite.canonicalScopedKey(rawKey:line,subscriptionId:CloudTVScope.prefix + owner),
                                                    in:store.visibleAvailableSites()) {
                actions.addAction(UIAlertAction(title:"播放",style:.default) { [weak self] _ in
                    guard let self, CloudTVScope.shared.accepts(site.subscriptionId) else { return }
                    let video = CmsVideo(id:vod,title:item.title,poster:"")
                    let page = VideoDetailViewController(store:self.store,site:site,video:video)
                    self.navigationController?.pushViewController(page,animated:true)
                })
            }
            actions.addAction(UIAlertAction(title:"按剧名搜索",style:.default) { [weak self] _ in
                guard let self else { return }
                self.navigationController?.pushViewController(SearchViewController(store:self.store,initialQuery:item.title),animated:true)
            })
            actions.addAction(UIAlertAction(title:"编辑排期",style:.default) { [weak self] _ in self?.edit(item) })
            actions.addAction(UIAlertAction(title:"取消",style:.cancel))
            present(actions,animated:true)
        }
    }

    private func edit(_ item: CloudTVSeries) {
        let days = CloudTVDayPicker(item, labels: Self.days) { [weak self] value, remove in
            guard let self else { return }
            self.perform { try await self.library.update(value, owner:self.owner, remove:remove) }
        }
        navigationController?.pushViewController(days, animated:true)
    }
}

final class CloudTVDayPicker: UITableViewController {
    private var item: CloudTVSeries
    private let labels: [String]
    private let action: (CloudTVSeries,Bool) -> Void

    init(_ item: CloudTVSeries, labels: [String], action: @escaping (CloudTVSeries,Bool) -> Void) {
        self.item = item
        self.labels = labels
        self.action = action
        super.init(style:.insetGrouped)
        title = item.title
        navigationItem.rightBarButtonItem = UIBarButtonItem(barButtonSystemItem:.save, target:self, action:#selector(save))
    }
    required init?(coder: NSCoder) { return nil }

    @objc private func save() {
        action(item,false)
        navigationController?.popViewController(animated:true)
    }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { 8 }
    override func tableView(_ tableView: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style:.default, reuseIdentifier:nil)
        if path.row == 7 {
            cell.textLabel?.text = "取消追剧"
            cell.textLabel?.textColor = .systemRed
        } else {
            cell.textLabel?.text = labels[path.row]
            cell.accessoryType = item.days & (1 << path.row) == 0 ? .none : .checkmark
        }
        return cell
    }
    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at:path, animated:true)
        if path.row < 7 {
            item.days ^= 1 << path.row
            tableView.reloadRows(at:[path], with:.none)
        } else {
            let dialog = UIAlertController(title:"取消追剧？", message:item.title, preferredStyle:.alert)
            dialog.addAction(UIAlertAction(title:"保留",style:.cancel))
            dialog.addAction(UIAlertAction(title:"移除排期",style:.destructive) { [weak self] _ in
                guard let self else { return }
                self.action(self.item,true)
                self.navigationController?.popViewController(animated:true)
            })
            present(dialog, animated:true)
        }
    }
}

@MainActor
extension UIViewController {
    func offerCloudSourceSearch(store: AppStateStore, title: String) {
        let dialog = UIAlertController(title:"原片源暂不可用",message:"已保留原记录。可按剧名搜索，再核对版本和集号。",preferredStyle:.alert)
        dialog.addAction(UIAlertAction(title:"取消",style:.cancel))
        dialog.addAction(UIAlertAction(title:"搜索",style:.default) { [weak self] _ in
            self?.navigationController?.pushViewController(SearchViewController(store:store,initialQuery:title),animated:true)
        })
        present(dialog,animated:true)
    }

    func editCloudTVSchedule(store: AppStateStore, title: String, site: String, vod: String, year: String = "") {
        guard !store.isPrivacySpaceUnlocked, CloudTVScope.shared.acceptsSite(site) else { return }
        let owner = CloudTVLibrary.scheduleOwner
        Task { [weak self] in
            let library = CloudTVLibrary.shared
            guard let status = try? await library.status(owner:owner), let self,
                  self.viewIfLoaded?.window != nil, owner == CloudTVLibrary.scheduleOwner else { return }
            var seed = CloudTVSeries(title:title,siteKey:site,video:vod,owner:owner,year:year)
            if let old = status.series.first(where:{ $0.title == seed.title }) {
                if seed.site == nil { seed = old } else { seed.days = old.days }
            }
            let picker = CloudTVDayPicker(seed,labels:CloudTVRecordsPanel.days) { [weak self] value,remove in
                Task { [weak self] in
                    guard let self, !store.isPrivacySpaceUnlocked, owner == CloudTVLibrary.scheduleOwner else { return }
                    do {
                        try await library.update(value,owner:owner,remove:remove)
                    } catch {
                        let alert = UIAlertController(title:"排期未保存",message:"请检查剧名、账号和排期数量后重试。",preferredStyle:.alert)
                        alert.addAction(UIAlertAction(title:"知道了",style:.default))
                        self.present(alert,animated:true)
                    }
                }
            }
            self.navigationController?.pushViewController(picker,animated:true)
        }
    }
}
