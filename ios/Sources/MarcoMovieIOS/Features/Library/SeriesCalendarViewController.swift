// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import CryptoKit
import MarcoIOSCore
import UIKit
import UserNotifications

/// The calendar stores only public favorites' hashed keys, episode numbers and dates.
@MainActor
final class SeriesCalendar {
    static let shared = SeriesCalendar()
    static let changed = Notification.Name("marco.seriesCalendar.changed")
    private let key = "marco.ios.seriesCalendar.v1"
    private let optInKey = "marco.ios.seriesCalendar.notifications"
    private let prefix = "marco.series.day."
    private var cache: [String: SeriesSchedule] = [:]
    private var pending: DispatchWorkItem?
    private var revision = UUID()

    private init() {
        if let data = UserDefaults.standard.data(forKey: key), data.count <= 4_194_304,
           let value = try? JSONDecoder().decode([String: SeriesSchedule].self, from: data) {
            cache = value
        }
    }

    var enabled: Bool { UserDefaults.standard.bool(forKey: optInKey) }

    func favorites(_ store: AppStateStore) -> [FavoriteItem] {
        guard !store.isSimulatorDemoMode, !store.isPrivacySpaceUnlocked else { return [] }
        return store.storage.favorites().filter { !store.config.isPrivateSiteKey($0.site) }
    }

    private func id(_ favorite: FavoriteItem) -> String {
        Data(SHA256.hash(data: Data(favorite.key.utf8))).base64EncodedString()
    }

    func schedule(_ favorite: FavoriteItem) -> SeriesSchedule? { cache[id(favorite)] }

    private func persist() {
        if let data = try? JSONEncoder().encode(cache) { UserDefaults.standard.set(data, forKey: key) }
    }

    func record(store: AppStateStore, site: CmsSite, video: CmsVideo, season: Int,
                episodes: [Int: EpisodeRichMetadata], series: Bool) {
        guard series, !site.isEffectivelyPrivate,
              let favorite = favorites(store).first(where: { $0.id == video.id && store.storage.matchesSiteKey($0.site, site: site) })
        else { return }
        update(favorite, year: video.year, season: season, episodes: Array(episodes.values), store: store)
    }

    func update(_ favorite: FavoriteItem, year: String, season: Int, episodes: [EpisodeRichMetadata], store: AppStateStore) {
        guard !store.isPrivacySpaceUnlocked, !store.isSimulatorDemoMode,
              !store.config.isPrivateSiteKey(favorite.site), (1...99).contains(season) else { return }
        var dates: [Int: String] = [:]
        for entry in episodes.prefix(1500) where entry.seasonNumber == season && !entry.airDate.isEmpty {
            dates[entry.episodeNumber] = entry.airDate
        }
        let value = SeriesSchedule(season: season, year: year, dates: dates)
        let old = schedule(favorite)
        if value.dates.isEmpty && old?.dates.isEmpty == false { return }
        cache[id(favorite)] = value
        persist()
        reconcile(store)
        NotificationCenter.default.post(name: Self.changed, object: nil)
    }

    func setEnabled(_ value: Bool, store: AppStateStore) {
        UserDefaults.standard.set(value, forKey: optInKey)
        reconcile(store)
    }

    /// Coalesce sync, unfavorite, metadata and config changes. Never clear other notifications.
    func reconcile(_ store: AppStateStore) {
        guard !store.isSimulatorDemoMode else { return }
        pending?.cancel()
        revision = UUID()
        let token = revision
        let work = DispatchWorkItem { [weak self, weak store] in
            guard let self, let store, self.revision == token else { return }
            let allowed = Set(store.storage.favorites().filter { !store.config.isPrivateSiteKey($0.site) }.map(self.id))
            let count = self.cache.count
            self.cache = self.cache.filter { allowed.contains($0.key) }
            if count != self.cache.count { self.persist() }
            let days = self.enabled ? SeriesSchedule.pendingDays(self.cache.values.flatMap { $0.dates.values }, now: Date()) : []
            let center = UNUserNotificationCenter.current()
            center.getPendingNotificationRequests { requests in
                let ids = requests.map(\.identifier)
                DispatchQueue.main.async {
                    guard self.revision == token else { return }
                    let valid = Set(days.map { self.prefix + $0 })
                    let stale = ids.filter { $0.hasPrefix(self.prefix) && !valid.contains($0) }
                    if !stale.isEmpty { center.removePendingNotificationRequests(withIdentifiers: stale) }
                    for day in days where !ids.contains(self.prefix + day) {
                        guard let date = SeriesSchedule.reminder(on: day) else { continue }
                        let parts = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day, .hour], from: date)
                        let content = UNMutableNotificationContent()
                        content.title = "追剧日历"
                        content.body = "今天有收藏剧集计划播出，打开收藏查看。"
                        content.sound = .default
                        let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
                        center.add(UNNotificationRequest(identifier: self.prefix + day, content: content, trigger: trigger),
                                   withCompletionHandler: nil)
                    }
                }
            }
        }
        pending = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4, execute: work)
    }
}

@MainActor
final class SeriesCalendarViewController: UITableViewController {
    private struct Row {
        let favorite: FavoriteItem
        let detail: String
    }
    private let store: AppStateStore
    private let open: (FavoriteItem) -> Void
    private let calendar = SeriesCalendar.shared
    private let toggle = UISwitch()
    private var sections: [(String, [Row])] = []
    private var refreshTask: Task<Void, Never>?

    init(store: AppStateStore, open: @escaping (FavoriteItem) -> Void) {
        self.store = store
        self.open = open
        super.init(style: .insetGrouped)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError() }

    deinit { refreshTask?.cancel() }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "追剧日历"
        toggle.addTarget(self, action: #selector(toggleNotifications), for: .valueChanged)
        refreshControl = UIRefreshControl()
        refreshControl?.addTarget(self, action: #selector(refreshDates), for: .valueChanged)
        for name in [SeriesCalendar.changed, .marcoPrivacyDidChange, .marcoStateDidChange, UIApplication.didBecomeActiveNotification] {
            NotificationCenter.default.addObserver(self, selector: #selector(reload), name: name, object: nil)
        }
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reload()
        calendar.reconcile(store)
        if calendar.enabled {
            UNUserNotificationCenter.current().getNotificationSettings { [weak self] settings in
                guard settings.authorizationStatus == .denied else { return }
                DispatchQueue.main.async {
                    guard let self else { return }
                    self.calendar.setEnabled(false, store: self.store)
                    self.toggle.isOn = false
                }
            }
        }
    }

    @objc private func toggleNotifications() {
        guard toggle.isOn else { calendar.setEnabled(false, store: store); return }
        toggle.isEnabled = false
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { [weak self] allowed, _ in
            DispatchQueue.main.async {
                guard let self else { return }
                self.toggle.isEnabled = true
                self.toggle.isOn = allowed && !self.store.isPrivacySpaceUnlocked
                self.calendar.setEnabled(self.toggle.isOn, store: self.store)
                if !allowed {
                    let alert = UIAlertController(title: "未开启提醒", message: "可在系统设置的通知中允许提醒。", preferredStyle: .alert)
                    alert.addAction(UIAlertAction(title: "知道了", style: .cancel))
                    self.present(alert, animated: true)
                }
            }
        }
    }

    @objc private func refreshDates() {
        refreshTask?.cancel()
        let items = calendar.favorites(store).filter {
            calendar.schedule($0) != nil || SeriesSchedule.latestPublished(in: $0.remarks) != nil
        }
        let key = store.storage.tmdbApiKey()
        refreshTask = Task { [weak self] in
            // Sequential requests keep a large collection from saturating the metadata service.
            for item in items {
                guard !Task.isCancelled, let self, self.calendar.favorites(self.store).contains(item) else { break }
                let existing = self.calendar.schedule(item)
                let season = existing?.season ?? SeriesScraperService.extractSeasonNumber(item.title) ?? 1
                let year = existing?.year ?? ""
                let episodes = await EpisodeScraperService.fetchEpisodeMetadata(
                    title: item.title, season: season, year: year, tmdbApiKey: key
                )
                guard !Task.isCancelled, self.calendar.favorites(self.store).contains(item),
                      self.calendar.schedule(item)?.refreshed == existing?.refreshed, !episodes.isEmpty else { continue }
                self.calendar.update(item, year: year, season: season, episodes: episodes, store: self.store)
            }
            if !Task.isCancelled { self?.refreshControl?.endRefreshing() }
        }
    }

    @objc private func reload() {
        guard !store.isPrivacySpaceUnlocked else {
            refreshTask?.cancel()
            sections = []
            tableView.reloadData()
            if navigationController?.topViewController === self { navigationController?.popViewController(animated: false) }
            return
        }
        toggle.isOn = calendar.enabled
        let today = SeriesSchedule.day(Date())
        let history = Dictionary(store.storage.visiblePublicWatchHistory(for: store.config).map { ($0.key, $0) },
                                 uniquingKeysWith: { $0.updated >= $1.updated ? $0 : $1 })
        var backlog: [Row] = []
        var unknown: [Row] = []
        var upcoming: [String: [Row]] = [:]
        for item in calendar.favorites(store) {
            let known = calendar.schedule(item)
            guard known != nil || SeriesSchedule.latestPublished(in: item.remarks) != nil else { continue }
            let plan = known ?? SeriesSchedule(season: SeriesScraperService.extractSeasonNumber(item.title) ?? 1, year: "", dates: [:])
            let season = "第 \(plan.season) 季"
            let last = history[item.key]
            var current: Int?
            if let last {
                let episode = SeriesScraperService.scrapeEpisode(CmsEpisode(name: last.episode, url: ""), seriesTitle: item.title)
                if !episode.isSpecial, episode.seasonNumber == nil || episode.seasonNumber == plan.season {
                    current = episode.effectiveEpisodeNumber ?? ((0..<9999).contains(last.index) ? last.index + 1 : nil)
                }
            }
            let grouped = Dictionary(grouping: plan.dates.filter { $0.value >= today }, by: \.value)
            for (date, episodes) in grouped {
                let numbers = episodes.map(\.key).sorted().map(String.init).joined(separator: "、")
                upcoming[date, default: []].append(Row(favorite: item, detail: "\(season) · 第 \(numbers) 集"))
            }
            if let total = plan.released(through: today, remarks: item.remarks), total > 0 {
                let left = SeriesSchedule.remaining(released: total, current: current, complete: last?.complete == true)
                let summary = left == 0 ? "已追平" : "待看 \(left) 集"
                backlog.append(Row(favorite: item, detail: "\(season) · 已播 \(total) 集 · \(summary)"))
            } else if grouped.isEmpty {
                unknown.append(Row(favorite: item, detail: "\(season) · 播出日期待定"))
            }
        }
        sections = []
        if !backlog.isEmpty { sections.append(("追剧进度", backlog)) }
        for day in upcoming.keys.sorted() { sections.append((day == today ? "今天 · \(day)" : day, upcoming[day] ?? [])) }
        if !unknown.isEmpty { sections.append(("待定", unknown)) }
        tableView.reloadData()
    }

    override func numberOfSections(in tableView: UITableView) -> Int { sections.count + 1 }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        section == 0 ? 1 : sections[section - 1].1.count
    }
    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        section == 0 ? nil : sections[section - 1].0
    }
    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        guard section == 0 else { return nil }
        let tip = sections.isEmpty ? "打开已收藏剧集的详情页，载入分集资料后即可查看排期。\n" : ""
        return tip + "下拉刷新公开收藏的剧集排期。待看数按最近播放进度估算。开启后，按已知排期在播出日 20:00 提醒，每天一次，最多预排 32 天。"
    }
    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: "series") ?? UITableViewCell(style: .subtitle, reuseIdentifier: "series")
        if indexPath.section == 0 {
            cell.textLabel?.text = "新集提醒"
            cell.detailTextLabel?.text = nil
            cell.accessoryType = .none
            cell.accessoryView = toggle
            cell.selectionStyle = .none
        } else {
            let row = sections[indexPath.section - 1].1[indexPath.row]
            cell.accessoryView = nil
            cell.accessoryType = .disclosureIndicator
            cell.selectionStyle = .default
            cell.textLabel?.text = row.favorite.title
            cell.detailTextLabel?.text = row.detail
            cell.detailTextLabel?.textColor = .secondaryLabel
            cell.detailTextLabel?.numberOfLines = 0
        }
        return cell
    }
    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        guard indexPath.section > 0, !store.isPrivacySpaceUnlocked else { return }
        open(sections[indexPath.section - 1].1[indexPath.row].favorite)
    }
}
