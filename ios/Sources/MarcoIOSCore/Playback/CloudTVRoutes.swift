import Foundation
import CryptoKit

public enum CloudTVRoutes {
    public enum Outcome: Int, Codable, Sendable { case failure, success, stall, search }
    struct Sample: Codable {
        var time: TimeInterval
        var kind: Outcome
        var delay: Int
        var pixels: Int
        var title: String
        var episode: String
        var observation: UUID?
        var delivery: Double?
    }
    public struct Summary: Sendable {
        public let score: Int
        public let successes: Int
        public let failures: Int
        public let stalls: Int
        public let frame: Int?
        public let pixels: Int?
        public let deliveryPercent: Int?
    }
    private static let queue = DispatchQueue(label: "com.cloud.movie.route.samples", qos: .utility)
    private static let defaults = UserDefaults(suiteName: "com.cloud.movie.route.stats") ?? .standard
    private final class Samples {
        let rows: [Sample]
        init(_ rows: [Sample]) { self.rows = rows }
    }
    private static let memory: NSCache<NSString, Samples> = {
        let cache = NSCache<NSString, Samples>()
        cache.countLimit = 512
        return cache
    }()

    public static func warm() {
        queue.async {
            _ = NetworkPathTransitionCoordinator.shared.currentSnapshot
            for key in defaults.dictionaryRepresentation().keys.filter({ $0.hasPrefix("ct51.") }).prefix(512) {
                _ = read(key)
            }
        }
    }

    private static func save(_ rows: [Sample], key: String) {
        guard let data = try? JSONEncoder().encode(rows) else { return }
        defaults.set(data, forKey: key)
        memory.setObject(Samples(rows), forKey: key as NSString)
    }

    private static func remove(_ key: String) {
        defaults.removeObject(forKey: key)
        memory.removeObject(forKey: key as NSString)
    }

    private static func hash(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).prefix(16).map { String(format:"%02x",$0) }.joined()
    }

    public static var network: String {
        let coordinator = NetworkPathTransitionCoordinator.shared
        let snapshot = Thread.isMainThread ? coordinator.cachedSnapshot : coordinator.currentSnapshot
        guard let path = snapshot, path.isSatisfied else { return "" }
        return hash((path.primaryInterfaceNames + path.activeTunnelInterfaces + [path.proxyFingerprint]).joined(separator: "|"))
    }

    private static func prefix(_ site: CmsSite, network: String) -> String? {
        guard !network.isEmpty, !site.isEffectivelyPrivate, site.subscriptionId.hasPrefix(CloudTVScope.prefix),
              CloudTVScope.shared.accepts(site.subscriptionId) else { return nil }
        return "ct51." + hash(site.key) + "." + network + "."
    }

    static func active(_ rows: [Sample], now: TimeInterval) -> [Sample] {
        var kept = [Sample](), searches = 0
        for row in rows.reversed() where (0...1209600).contains(now - row.time) {
            if row.kind == .search { searches += 1; if searches > 6 { continue } }
            kept.append(row)
            if kept.count == 24 { break }
        }
        return Array(kept.reversed())
    }

    private static func read(_ key: String, populate: Bool = true) -> [Sample] {
        if let cached = memory.object(forKey: key as NSString) {
            return active(cached.rows, now: Date().timeIntervalSince1970)
        }
        if Thread.isMainThread {
            queue.async { _ = read(key) }
            return []
        }
        guard let data = defaults.data(forKey:key),
              let rows = try? JSONDecoder().decode([Sample].self, from:data) else { return [] }
        // Only the serial writer can populate the cache. A concurrent panel read
        // must not put back data that was reset or updated while decoding.
        if populate { memory.setObject(Samples(rows), forKey: key as NSString) }
        return active(rows, now: Date().timeIntervalSince1970)
    }

    static func score(_ samples: [Sample], title: String? = nil, episode: String? = nil, now: TimeInterval) -> Double {
        func unit(_ value: Double) -> Double { min(1, max(0, value)) }
        var wins = 0.0, losses = 0.0, stalls = 0.0, weight = 1.0, searchWeight = 1.0
        var frame = 1.0, frames = 2.0, resolution = 1.0, sizes = 2.0, search = 1.0, searches = 2.0
        var rate = 1.0, rates = 2.0
        var affinity = 0.5, recent = 0.0
        for item in active(samples, now: now).reversed() {
            if item.kind == .search {
                search += searchWeight * unit(1 - log(Double(max(100,item.delay)) / 100) / log(100.0))
                searches += searchWeight
                searchWeight *= 0.85
                continue
            }
            let same = title == item.title
            let relevance = title == nil ? 1.0 : (same ? (episode == item.episode ? 2.0 : 1.0) : 0.35)
            let w = weight * relevance
            switch item.kind {
            case .success:
                wins += w
                if same { affinity = max(affinity, 0.5 + weight / 2) }
                if item.delay >= 0 {
                    frame += w * unit(1 - log(Double(max(300,item.delay)) / 300) / log(8000.0 / 300))
                    frames += w
                }
                if let delivery = item.delivery, delivery.isFinite {
                    rate += w * unit(delivery)
                    rates += w
                }
                if item.pixels > 0 {
                    resolution += w * unit(log(Double(max(360,item.pixels)) / 360) / log(6.0))
                    sizes += w
                }
            case .failure:
                losses += w
                if wins == 0 && now - item.time < 900 {
                    recent += 1
                    if episode != nil && (recent >= 2 || (same && episode == item.episode && now - item.time < 600)) { return -1 }
                }
            case .stall: stalls += w
            case .search: break
            }
            weight *= 0.85
        }
        if wins + stalls + losses == 0 { return 0.45 + 0.1 * search / searches }
        let success = (wins + 1) / (wins + losses + 2)
        let fluid = (wins + 1) / (wins + stalls + 2)
        let delivery = 0.10 * (rate / rates)
        let base = 0.30 * success + 0.25 * fluid + 0.15 * frame / frames + delivery + 0.05 + 0.10 * affinity
        return unit(0.95 * (0.75 * base + 0.25 * resolution / sizes) + 0.05 * search / searches - 0.08 * min(3,recent))
    }

    public static func record(_ outcome: Outcome, site: CmsSite, line: String = "", title: String = "",
                              episode: String = "", delay: Int = -1, pixels: Int = 0, network started: String, observation: UUID? = nil) {
        let now = Date().timeIntervalSince1970
        let scope = CloudTVSearchContext()
        queue.async {
            guard scope.current, let key = prefix(site, network:started), started == network else { return }
            let row = Sample(time:now, kind:outcome, delay:delay, pixels:pixels, title:hash(title), episode:hash(episode), observation:observation)
            let keys = line.isEmpty ? [key] : [key,key + hash(line)]
            for k in keys {
                let rows = active(read(k) + [row], now:now)
                save(rows, key: k)
            }
            let all = defaults.dictionaryRepresentation().keys.filter { $0.hasPrefix("ct51.") }
            if all.count > 512 {
                let sorted = all.map { ($0,read($0).last?.time ?? 0) }.sorted { $0.1 < $1.1 }
                for key in sorted.prefix(all.count - 512) { remove(key.0) }
            }
        }
    }

    public static func delivery(bitsPerSecond: Double, mediaBitrate: Double, speed: Double) -> Double? {
        guard bitsPerSecond.isFinite, mediaBitrate.isFinite, speed.isFinite,
              bitsPerSecond > 0, mediaBitrate > 0, speed > 0 else { return nil }
        return min(1, bitsPerSecond / (max(0.25, speed) * mediaBitrate))
    }

    fileprivate static func attach(_ value: Double, to observation: UUID, site: CmsSite, line: String, started: String) {
        let scope = CloudTVSearchContext()
        queue.async {
            guard scope.current, started == network, let key = prefix(site, network:started) else { return }
            for k in Set([key,key + hash(line)]) {
                var rows = read(k)
                guard let index = rows.lastIndex(where: { $0.observation == observation && $0.kind == .success }) else { continue }
                rows[index].delivery = value
                save(rows, key: k)
            }
        }
    }

    public static func preferred(site: CmsSite, video: CmsVideo, fallback: Int, drives: Set<String>) -> Int {
        guard video.lines.indices.contains(fallback), let prefix = prefix(site, network:network),
              let first = video.lines[fallback].episodes.first, !first.nameIsGenerated,
              let episode = CloudTVEpisode.key(first.name) else { return fallback }
        let tier = CmsClient.netdiskLinePlayabilityTier(video.lines[fallback], loggedInDrives:drives)
        let film = hash(video.id), ep = hash(episode), now = Date().timeIntervalSince1970
        func value(_ line: CmsLine) -> Double {
            score(read(prefix + hash(line.name), populate: false), title:film, episode:ep, now:now)
        }
        var best = fallback, bestScore = value(video.lines[fallback])
        for (i,line) in video.lines.enumerated() where i != fallback {
            guard CmsClient.netdiskLinePlayabilityTier(line, loggedInDrives:drives) == tier,
                  CloudTVEpisode.index(first.name, in:line.episodes) == 0 else { continue }
            let rank = value(line)
            if rank > bestScore { bestScore = rank; best = i }
        }
        return best
    }

    public static func summary(_ site: CmsSite) -> Summary? {
        guard let key = prefix(site, network:network) else { return nil }
        let rows = read(key, populate: false)
        guard !rows.isEmpty else { return nil }
        let wins = rows.filter { $0.kind == .success }
        let result = score(rows, now: Date().timeIntervalSince1970)
        return Summary(score:Int((100 * result).rounded()), successes:wins.count,
            failures:rows.filter { $0.kind == .failure }.count, stalls:rows.filter { $0.kind == .stall }.count,
            frame:wins.last?.delay, pixels:wins.last?.pixels,
            deliveryPercent:wins.last?.delivery.map { Int((min(1, max(0,$0)) * 100).rounded()) })
    }

    public static func reset(_ site: CmsSite, completion: @escaping @Sendable () -> Void) {
        let context = CloudTVSearchContext()
        queue.async {
            defer { DispatchQueue.main.async(execute: completion) }
            guard context.current, let key = prefix(site, network:network) else { return }
            for k in defaults.dictionaryRepresentation().keys where k.hasPrefix(key) { remove(k) }
        }
    }
}

@MainActor public final class CloudTVRouteObservation {
    private var start: TimeInterval = 0
    private var network = ""
    private var route: (CmsSite, String, String, String)?
    private var rendered = false
    private var lastStall: TimeInterval = 0
    private var observation = UUID()
    private var attempts = 0
    private var nextSample: TimeInterval = 0
    private var origin = CloudTVSearchContext()

    public init() {}

    public func begin(site: CmsSite?, video: CmsVideo, line: CmsLine?, episode: CmsEpisode?, live: Bool) {
        route = nil
        guard !live, let site, !site.isEffectivelyPrivate, site.subscriptionId.hasPrefix(CloudTVScope.prefix),
              let line, let episode else { return }
        start = ProcessInfo.processInfo.systemUptime
        origin = CloudTVSearchContext()
        network = CloudTVRoutes.network
        rendered = false
        attempts = 0
        observation = UUID()
        lastStall = 0
        route = (site,line.name,video.id,CloudTVEpisode.key(episode.name) ?? "")
    }

    public func measure(_ read: @autoclosure () -> Double?) {
        guard origin.current, rendered, attempts < 4, let (site,line,_,_) = route else { return }
        let now = ProcessInfo.processInfo.systemUptime
        guard now >= nextSample else { return }
        nextSample = now + 3
        attempts += 1
        if let delivery = read() {
            attempts = 4
            CloudTVRoutes.attach(delivery, to:observation, site:site, line:line, started:network)
        }
    }

    public func event(_ result: CloudTVRoutes.Outcome, size: CGSize = .zero) {
        guard origin.current, let (site,line,title,episode) = route else { return }
        let now = ProcessInfo.processInfo.systemUptime
        switch result {
        case .success:
            guard !rendered else { return }
            rendered = true
            nextSample = now + 2
        case .failure: route = nil
        case .stall:
            guard rendered, now - lastStall >= 10 else { return }
            lastStall = now
        case .search: return
        }
        let shortEdge = min(size.width, size.height)
        CloudTVRoutes.record(result, site:site, line:line, title:title, episode:episode, delay:Int((now-start)*1000),
                             pixels:shortEdge.isFinite ? Int(max(0,min(16384,shortEdge))) : 0, network:network, observation:observation)
    }
}
