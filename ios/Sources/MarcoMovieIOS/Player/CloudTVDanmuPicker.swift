import UIKit
import MarcoIOSCore

@MainActor
final class CloudTVDanmuPicker: UITableViewController, UISearchResultsUpdating {
    private let choices: [DanmuMatchCandidate]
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
    @objc private func close() { navigationController?.dismiss(animated:true) }

    func updateSearchResults(for searchController: UISearchController) {
        let term = (searchController.searchBar.text ?? "").trimmingCharacters(in:.whitespaces)
        rows = term.isEmpty ? choices : choices.filter {
            ($0.animeTitle + " " + $0.episodeTitle).localizedCaseInsensitiveContains(term)
        }
        tableView.reloadData()
    }
    override func tableView(_ tableView:UITableView,numberOfRowsInSection section:Int) -> Int { rows.count }
    override func tableView(_ tableView:UITableView,cellForRowAt indexPath:IndexPath) -> UITableViewCell {
        let row = rows[indexPath.row]
        let cell = UITableViewCell(style:.subtitle,reuseIdentifier:nil)
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        cell.textLabel?.text = row.episodeTitle.isEmpty ? row.episodeId : row.episodeTitle
        cell.detailTextLabel?.text = row.animeTitle + " · " + (URL(string:row.sourceOrigin)?.host ?? "弹幕库")
        return cell
    }
    override func tableView(_ tableView:UITableView,didSelectRowAt indexPath:IndexPath) {
        let row = rows[indexPath.row], callback = selection
        search.isActive = false
        navigationController?.dismiss(animated:true) { callback(row) }
    }
}
