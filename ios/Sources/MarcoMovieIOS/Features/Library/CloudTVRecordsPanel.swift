import UIKit
import MarcoIOSCore

@MainActor
final class CloudTVRecordsPanel: UITableViewController {
    private let owner: String
    private let library = CloudTVLibrary.shared
    private var status: CloudTVLibraryStatus?
    private var busy = false
    private var note: String?
    private static let days = ["周一","周二","周三","周四","周五","周六","周日"]

    init(owner: String) {
        self.owner = owner
        super.init(style: .insetGrouped)
        title = "记录与同步"
    }
    required init?(coder: NSCoder) { return nil }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.cellLayoutMarginsFollowReadableWidth = true
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .cloudTVLibraryChanged, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(changed), name: .cloudTVSessionChanged, object: nil)
        perform { await self.library.synchronize(owner: self.owner) }
    }

    @objc private func changed() {
        if CloudTVScope.shared.owner != owner {
            status = nil
            tableView.reloadData()
            navigationController?.popViewController(animated: true)
        } else if !busy { perform {} }
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        guard !busy, CloudTVScope.shared.owner == owner else { return }
        busy = true
        note = nil
        tableView.reloadData()
        Task {
            do { try await action() }
            catch CloudTVError.status(413) { note = "排期最多 200 部，请先移除不再追的作品。" }
            catch { note = "修改未确认，请核对输入或刷新后重试。" }
            status = try? await library.status(owner: owner)
            busy = false
            tableView.reloadData()
        }
    }

    override func numberOfSections(in tableView: UITableView) -> Int { 3 }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 1
        case 1: return status?.conflicts.count ?? 0
        default: return 1 + (status?.series.count ?? 0)
        }
    }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        ["网站观影库","待核对 \(status?.conflicts.count ?? 0) 项","我的追剧 · 排期"][section]
    }

    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        if section == 0 { return note ?? status?.note }
        return section == 2 ? "轻点剧名选择更新日，可多选。未选择日期表示未定档。" : nil
    }

    override func tableView(_ tableView: UITableView, cellForRowAt path: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        cell.isUserInteractionEnabled = !busy
        cell.accessoryType = .disclosureIndicator
        switch path.section {
        case 0:
            cell.textLabel?.text = busy ? "同步中…" : "立即同步"
            cell.detailTextLabel?.text = "历史、收藏、分集进度和排期 · 待处理 \(status?.pending ?? 0) 项"
        case 1:
            let issue = status?.conflicts[path.row]
            cell.textLabel?.text = issue?.title
            cell.detailTextLabel?.text = issue?.message
        default:
            if path.row == 0 { cell.textLabel?.text = "添加追剧" }
            else if let item = status?.series[path.row - 1] {
                cell.textLabel?.text = item.title
                let names = Self.days.enumerated().compactMap { i, name in item.days & (1 << i) != 0 ? name : nil }
                cell.detailTextLabel?.text = names.isEmpty ? "未定档" : names.joined(separator:"、")
            }
        }
        return cell
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt path: IndexPath) {
        tableView.deselectRow(at: path, animated: true)
        guard !busy else { return }
        if path.section == 0 { perform { await self.library.synchronize(owner: self.owner) }; return }
        if path.section == 1, let issue = status?.conflicts[path.row] {
            let alert = UIAlertController(title: issue.title, message: issue.message, preferredStyle:.alert)
            alert.addAction(UIAlertAction(title: "稍后处理", style: .cancel))
            for local in [false,true] {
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
        } else if let item = status?.series[path.row - 1] { edit(item) }
    }

    private func edit(_ item: CloudTVSeries) {
        let days = CloudTVDayPicker(item, labels: Self.days) { [weak self] value, remove in
            guard let self else { return }
            self.perform { try await self.library.update(value, owner:self.owner, remove:remove) }
        }
        navigationController?.pushViewController(days, animated:true)
    }
}

private final class CloudTVDayPicker: UITableViewController {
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
