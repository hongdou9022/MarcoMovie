import UIKit
import MarcoIOSCore

@MainActor
final class CloudTVManagementPanel: UITableViewController, UISearchResultsUpdating {
    private typealias Work = CloudTVCollection.Work
    private typealias Source = CloudTVCollection.Source
    private let owner: String
    private let store: AppStateStore
    private var data: CloudTVCollection?
    private var visible = [Work]()
    private var selected = Set<String>()
    private var destination: ((Work) -> Void)?
    private var excluding: String?
    private var busy = false
    private let search = UISearchController(searchResultsController: nil)

    init(owner: String, store: AppStateStore) {
        self.owner = owner
        self.store = store
        super.init(style: .insetGrouped)
    }
    required init?(coder: NSCoder) { nil }

    override func viewDidLoad() {
        super.viewDidLoad()
        search.searchResultsUpdater = self
        search.obscuresBackgroundDuringPresentation = false
        search.searchBar.placeholder = "查找作品或来源"
        navigationItem.searchController = search
        definesPresentationContext = true
        tableView.cellLayoutMarginsFollowReadableWidth = true
        NotificationCenter.default.addObserver(self, selector: #selector(checkAccount), name: .cloudTVSessionChanged, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(checkAccount), name: .marcoPrivacyDidChange, object: nil)
        reload()
    }

    private var valid: Bool { owner == CloudTVScope.shared.owner && !store.isPrivacySpaceUnlocked }
    @objc private func checkAccount() {
        if valid { return }
        data = nil
        visible = []
        destination = nil
        tableView.reloadData()
        search.isActive = false
        presentedViewController?.dismiss(animated: false)
        navigationController?.popViewController(animated: false)
    }

    private func reload() {
        busy = true
        Task {
            data = try? await CloudTVLibrary.shared.collection(owner: owner)
            busy = false
            guard valid else { checkAccount(); return }
            resetSelection()
        }
    }

    private func resetSelection() {
        destination = nil
        excluding = nil
        selected.removeAll()
        title = "观影库管理"
        navigationItem.rightBarButtonItem = UIBarButtonItem(title:"批量",style:.plain,target:self,action:#selector(batch))
        updateSearchResults(for: search)
    }

    func updateSearchResults(for searchController: UISearchController) {
        let query = (searchController.searchBar.text ?? "").trimmingCharacters(in:.whitespacesAndNewlines)
        visible = (data?.works ?? []).filter { work in
            work.id != excluding && (query.isEmpty || work.title.localizedCaseInsensitiveContains(query) ||
                work.sources.contains { $0.label.localizedCaseInsensitiveContains(query) })
        }
        tableView.reloadData()
    }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int { visible.count }
    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if data == nil { return busy ? "正在读取…" : "请先返回同步网站观影库。" }
        return "网站观影库 v\(data?.schema ?? 1) · \(visible.count) 部。管理前请先处理待同步或待核对记录。"
    }
    override func tableView(_ tableView: UITableView, cellForRowAt index: IndexPath) -> UITableViewCell {
        let work = visible[index.row]
        let cell = UITableViewCell(style:.subtitle, reuseIdentifier:nil)
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        cell.textLabel?.text = work.title
        var tags = ["编号 " + String(work.id.prefix(8)), "\(work.sources.count) 来源", "\(work.progress) 条进度"]
        if work.favorite { tags.append(work.rank.map { "置顶 \($0)" } ?? "已收藏") }
        if work.history { tags.append("有历史") }
        if work.sources.contains(where: { $0.disputed }) { tags.append("来源有争议") }
        cell.detailTextLabel?.text = tags.joined(separator:" · ")
        cell.accessoryType = selected.contains(work.id) ? .checkmark : .disclosureIndicator
        return cell
    }
    private func menu(_ name: String, _ actions: [(String, () -> Void)]) {
        let sheet = UIAlertController(title:name, message:nil, preferredStyle:.actionSheet)
        for (label, perform) in actions {
            sheet.addAction(UIAlertAction(title:label, style:.default) { _ in perform() })
        }
        sheet.addAction(UIAlertAction(title:"取消",style:.cancel))
        sheet.popoverPresentationController?.sourceView = view
        sheet.popoverPresentationController?.sourceRect = CGRect(x:view.bounds.midX, y:view.bounds.midY, width:1, height:1)
        present(sheet,animated:true)
    }
    private func message(_ text: String) {
        let alert = UIAlertController(title:text,message:nil,preferredStyle:.alert)
        alert.addAction(UIAlertAction(title:"知道了",style:.default))
        present(alert,animated:true)
    }

    @objc private func batch() {
        guard valid, !busy else { return }
        if title != "批量管理" {
            title = "批量管理"
            navigationItem.rightBarButtonItem?.title = "操作 (0)"
            return
        }
        let works = (data?.works ?? []).filter { selected.contains($0.id) }
        let favorites = works.filter(\.favorite).map(\.id)
        let history = works.filter(\.history).map(\.id)
        var actions: [(String, () -> Void)] = [("退出批量管理", { self.resetSelection() })]
        if !favorites.isEmpty { actions.append(("移除 \(favorites.count) 个收藏", { self.confirm(.removeFavorites(favorites), "移除所选收藏") })) }
        if !history.isEmpty { actions.append(("移除 \(history.count) 条历史", { self.confirm(.removeHistory(history), "移除所选历史，保留进度") })) }
        menu("一次最多选择 8 部", actions)
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at:path,animated:true)
        guard valid, !busy, visible.indices.contains(path.row) else { return }
        let work = visible[path.row]
        if let choose = destination {
            resetSelection()
            choose(work)
            return
        }
        if title == "批量管理" {
            if selected.remove(work.id) == nil {
                guard selected.count < 8 else { message("一次最多选择 8 部"); return }
                selected.insert(work.id)
            }
            navigationItem.rightBarButtonItem?.title = "操作 (\(selected.count))"
            tableView.reloadData()
            return
        }
        var actions = [(String, () -> Void)]()
        if work.favorite {
            let rank = (1...10).first { candidate in self.data?.works.contains { $0.rank == candidate } == false }
            if work.rank != nil || rank != nil {
                let text = work.rank == nil ? "置顶收藏" : "取消置顶"
                actions.append((text, { self.confirm(.pin(work.id, work.rank == nil ? rank : nil),text) }))
            }
            actions.append(("移除收藏", { self.confirm(.removeFavorites([work.id]),"移除收藏") }))
        }
        if work.history { actions.append(("移除历史", { self.confirm(.removeHistory([work.id]),"移除历史，保留进度") })) }
        if work.progress > 0 { actions.append(("清除分集进度", { self.confirm(.clearProgress(work.id),"清除所有版本的分集进度") })) }
        if data?.schema == 1 {
            actions.append(("合并到其他作品", { self.chooseTarget(work.id) { [weak self] target in
                self?.confirm(.merge(work.id,target:target.id),"将《\(work.title)》合并到《\(target.title)》，不能撤销")
            } }))
        }
        for source in work.sources {
            actions.append((source.label, { self.sourceMenu(source, work:work) }))
        }
        if actions.isEmpty { message("此作品暂无可管理记录"); return }
        menu(work.title, actions)
    }

    private func chooseTarget(_ id: String, action: @escaping (Work) -> Void) {
        title = "选择目标作品"
        excluding = id
        destination = action
        navigationItem.rightBarButtonItem = UIBarButtonItem(title:"取消",style:.plain,target:self,action:#selector(cancelTarget))
        search.searchBar.text = ""
        updateSearchResults(for:search)
    }
    @objc private func cancelTarget() { resetSelection() }

    private func sourceMenu(_ source: Source, work: Work) {
        let sid = source.id
        var actions = [(String, () -> Void)]()
        if data?.schema == 2 {
            actions.append(("确认来源", { self.confirm(.review(sid,confirm:true),"确认来源与作品一致") }))
            if !source.disputed {
                actions.append(("标记错误关联", { self.confirm(.review(sid,confirm:false),"标记争议并暂停此来源的进度同步") }))
                actions.append(("恢复原集号", { self.confirm(.identity(sid),"恢复原集号映射") }))
                actions.append(("设置分季映射", { self.numbers(["原起始集","原结束集","季号","映射起始集"]) { n in
                    self.confirm(.linear(sid,from:n[0],to:n[1],season:n[2],first:n[3]),"替换为第 \(n[2]) 季的线性映射")
                } }))
                actions.append(("逐集指定映射", { self.pairs(sid) }))
                if source.whole {
                    actions.append(("按集数拆分来源", { self.chooseTarget(work.id) { [weak self] target in
                        self?.numbers(["第一段起始集","第一段结束集","第二段结束集"]) { n in
                            self?.confirm(.split(sid,target:target.id,first:n[0],boundary:n[1],last:n[2]),
                                          "保留第 \(n[0]) 至 \(n[1]) 集，将后续至 \(n[2]) 集关联到《\(target.title)》。范围外集数不再关联。")
                        }
                    } }))
                }
            }
        }
        actions.append(("解除关联", { self.confirm(.unbind(sid),"解除《\(work.title)》与此来源的关联") }))
        menu(source.label, actions)
    }

    private func numbers(_ labels: [String], action: @escaping ([Int]) -> Void) {
        let form = UIAlertController(title:"输入集数范围",message:labels.joined(separator:"、"),preferredStyle:.alert)
        for label in labels { form.addTextField { $0.placeholder = label; $0.keyboardType = .numberPad } }
        form.addAction(UIAlertAction(title:"取消",style:.cancel))
        form.addAction(UIAlertAction(title:"下一步",style:.default) { [weak self,weak form] _ in
            let values = form?.textFields?.compactMap { Int($0.text ?? "") } ?? []
            guard values.count == labels.count else { self?.message("请填写全部数值"); return }
            action(values)
        })
        present(form,animated:true)
    }
    private func pairs(_ sid: String) {
        let form = UIAlertController(title:"逐集映射",message:"用英文逗号分隔，最多 16 对。仅列出的集数参与同步。",preferredStyle:.alert)
        form.addTextField { $0.placeholder = "1=s1-e1,2=s1-e2" }
        form.addAction(UIAlertAction(title:"取消",style:.cancel))
        form.addAction(UIAlertAction(title:"下一步",style:.default) { [weak self,weak form] _ in
            var pairs = [String:String]()
            for raw in (form?.textFields?.first?.text ?? "").components(separatedBy:",") {
                let entry = raw.components(separatedBy:"=").map { $0.trimmingCharacters(in:.whitespaces) }
                guard entry.count == 2, pairs[entry[0]] == nil else { self?.message("请检查重复集号或格式"); return }
                pairs[entry[0]] = entry[1]
            }
            self?.confirm(.explicit(sid,pairs:pairs),"替换为 \(pairs.count) 对逐集映射")
        })
        present(form,animated:true)
    }

    private func confirm(_ command: CloudTVManagement, _ text: String) {
        guard valid, let revision = data?.revision else { return }
        let alert = UIAlertController(title:text,message:"变更将同步到此账号的其他设备。",preferredStyle:.alert)
        alert.addAction(UIAlertAction(title:"取消",style:.cancel))
        alert.addAction(UIAlertAction(title:"确认",style:.destructive) { [weak self] _ in
            guard let self, self.valid, !self.busy else { return }
            self.busy = true
            Task {
                do { try await CloudTVLibrary.shared.manage(command,owner:self.owner,revision:revision) }
                catch CloudTVError.invalid { self.message("请检查范围、目标和映射格式。") }
                catch { self.message("变更尚未确认，请返回同步并检查待核对记录。") }
                self.reload()
            }
        })
        present(alert,animated:true)
    }
}
