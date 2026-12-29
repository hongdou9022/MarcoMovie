import UIKit
import MarcoIOSCore

@MainActor
final class CloudTVDanmuPicker: UITableViewController, UISearchResultsUpdating {
    private var choices: [DanmuMatchCandidate]
    private var lookup: Task<Void, Never>?
    private var stopped = false
    private var term = ""
    private var rows: [DanmuMatchCandidate]
    private let selection: (DanmuMatchCandidate) -> Void
    private let search = UISearchController(searchResultsController:nil)

    init(_ candidates: [DanmuMatchCandidate], selection: @escaping (DanmuMatchCandidate) -> Void) {
        choices = candidates
        rows = candidates
        self.selection = selection
        super.init(style:.insetGrouped)
    }
    required init?(coder: NSCoder) { nil }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "选择弹幕分集"
        search.searchResultsUpdater = self
        search.obscuresBackgroundDuringPresentation = false
        search.searchBar.placeholder = "输入剧名或集号筛选"
        navigationItem.searchController = search
        navigationItem.leftBarButtonItem = UIBarButtonItem(barButtonSystemItem:.cancel,target:self,action:#selector(close))
        tableView.cellLayoutMarginsFollowReadableWidth = true
        NotificationCenter.default.addObserver(self,selector:#selector(close),name:.cloudTVSessionChanged,object:nil)
        NotificationCenter.default.addObserver(self,selector:#selector(close),name:.marcoPrivacyDidChange,object:nil)
    }
    deinit { lookup?.cancel() }

    func start(title: String, service: DanmuService, settings: DanmuSettings, subscription: String) {
        guard !stopped, lookup == nil, settings.enabled else { return }
        let indicator = UIActivityIndicatorView(style: .medium)
        indicator.startAnimating()
        navigationItem.rightBarButtonItem = UIBarButtonItem(customView: indicator)
        lookup = Task { [weak self] in
            try? await service.manualMatches(title: title, settings: settings, subscription: subscription,
                                             isPrivate: false) { [weak self] batch in
                guard !Task.isCancelled, !AppStateStore.shared.isPrivacySpaceUnlocked,
                      CloudTVScope.shared.accepts(subscription) else { return }
                self?.append(batch)
            }
            guard let self, !Task.isCancelled, !self.stopped else { return }
            self.navigationItem.rightBarButtonItem = nil
            if self.choices.isEmpty {
                let empty = UILabel()
                empty.text = "未找到可选分集，请修改剧名重试"
                empty.textColor = .secondaryLabel
                empty.textAlignment = .center
                empty.numberOfLines = 0
                self.tableView.backgroundView = empty
            }
        }
    }

    private func filtered(_ batch: [DanmuMatchCandidate]) -> [DanmuMatchCandidate] {
        term.isEmpty ? batch : batch.filter {
            ($0.animeTitle + " " + $0.episodeTitle).localizedCaseInsensitiveContains(term)
        }
    }

    func append(_ batch: [DanmuMatchCandidate]) {
        guard !stopped, !batch.isEmpty else { return }
        choices += batch
        let first = rows.count
        rows += filtered(batch)
        guard isViewLoaded, rows.count > first else { return }
        if first == 0 {
            tableView.reloadData()
            return
        }
        let paths = (first..<rows.count).map { IndexPath(row: $0, section: 0) }
        UIView.performWithoutAnimation {
            tableView.insertRows(at: paths, with: .none)
        }
    }

    private func stop() {
        stopped = true
        lookup?.cancel()
        lookup = nil
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        if navigationController?.presentingViewController == nil || navigationController?.isBeingDismissed == true {
            stop()
        }
    }

    @objc func close() {
        guard !stopped else { return }
        stop()
        search.isActive = false
        navigationController?.dismiss(animated:true)
    }

    func updateSearchResults(for searchController: UISearchController) {
        term = (searchController.searchBar.text ?? "").trimmingCharacters(in:.whitespaces)
        rows = filtered(choices)
        tableView.reloadData()
    }
    override func tableView(_ tableView:UITableView,numberOfRowsInSection section:Int) -> Int { rows.count }
    override func tableView(_ tableView:UITableView,cellForRowAt indexPath:IndexPath) -> UITableViewCell {
        let row = rows[indexPath.row]
        let cell = UITableViewCell(style:.subtitle,reuseIdentifier:nil)
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        cell.textLabel?.text = row.episodeTitle.isEmpty ? "未标集号" : row.episodeTitle
        cell.detailTextLabel?.text = row.animeTitle + " · " + row.sourceName
        return cell
    }
    override func tableView(_ tableView:UITableView,didSelectRowAt indexPath:IndexPath) {
        guard !stopped, rows.indices.contains(indexPath.row) else { return }
        stop()
        let row = rows[indexPath.row], callback = selection
        search.isActive = false
        navigationController?.dismiss(animated:true) { callback(row) }
    }
}
