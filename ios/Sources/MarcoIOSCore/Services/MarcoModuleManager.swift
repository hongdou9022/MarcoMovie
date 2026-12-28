// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
// Marco Movie iOS — On-Demand Module Management System (MPV / CPython / QuickJS / CSP / Shaders / HLS / Subtitles / Live)

import CryptoKit
import Foundation

// MARK: - Module Taxonomy & Models

public enum MarcoModuleCategory: String, Codable, CaseIterable, Hashable, Sendable {
    case coreEngine = "core_engine"
    case mpvPlayback = "mpv_playback"
    case pythonAdapter = "python_adapter"
    case jsMultiSource = "js_multisource"
    case streamSniffer = "stream_sniffer"
    case subtitleDanmaku = "subtitle_danmaku"

    public var titleZh: String {
        switch self {
        case .coreEngine: return "核心引擎"
        case .mpvPlayback: return "MPV 播放增强"
        case .pythonAdapter: return "Python 源适配"
        case .jsMultiSource: return "JS 与多源适配"
        case .streamSniffer: return "流媒体与嗅探"
        case .subtitleDanmaku: return "字幕与弹幕"
        }
    }

    public var symbolName: String {
        switch self {
        case .coreEngine: return "cpu.fill"
        case .mpvPlayback: return "play.tv.fill"
        case .pythonAdapter: return "chevron.left.forwardslash.chevron.right"
        case .jsMultiSource: return "bolt.horizontal.circle.fill"
        case .streamSniffer: return "antenna.radiowaves.left.and.right"
        case .subtitleDanmaku: return "captions.bubble.fill"
        }
    }
}

public struct MarcoModulePresetOption: Codable, Equatable, Hashable, Sendable {
    public let id: String
    public let title: String
    public let summary: String

    public init(id: String, title: String, summary: String = "") {
        self.id = id
        self.title = title
        self.summary = summary
    }
}

public struct MarcoModuleDescriptor: Codable, Equatable, Hashable, Sendable {
    public let id: String
    public let title: String
    public let version: String
    public let category: MarcoModuleCategory
    public let symbolName: String
    public let summary: String
    public let adaptedTargets: [String]
    public let estimatedSizeBytes: Int
    public let licenseSpdx: String
    public let isCoreEngine: Bool
    public let isRecommended: Bool
    public let presets: [MarcoModulePresetOption]
    public let defaultPresetId: String
    public let remotePackageUrl: String?
    public let expectedSha256: String?

    private enum CodingKeys: String, CodingKey {
        case id, title, version, category, symbolName, summary, adaptedTargets
        case estimatedSizeBytes, licenseSpdx, isCoreEngine, isRecommended
        case presets, defaultPresetId, remotePackageUrl, expectedSha256
    }

    public init(
        id: String,
        title: String,
        version: String,
        category: MarcoModuleCategory,
        symbolName: String,
        summary: String,
        adaptedTargets: [String],
        estimatedSizeBytes: Int,
        licenseSpdx: String = "GPL-3.0-only",
        isCoreEngine: Bool = false,
        isRecommended: Bool = false,
        presets: [MarcoModulePresetOption] = [],
        defaultPresetId: String = "default",
        remotePackageUrl: String? = nil,
        expectedSha256: String? = nil
    ) {
        self.id = id
        self.title = title
        self.version = version
        self.category = category
        self.symbolName = symbolName
        self.summary = summary
        self.adaptedTargets = adaptedTargets
        self.estimatedSizeBytes = estimatedSizeBytes
        self.licenseSpdx = licenseSpdx
        self.isCoreEngine = isCoreEngine
        self.isRecommended = isRecommended
        self.presets = presets
        self.defaultPresetId = defaultPresetId
        self.remotePackageUrl = remotePackageUrl
        self.expectedSha256 = expectedSha256
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decode(String.self, forKey: .id)
        self.title = try c.decode(String.self, forKey: .title)
        self.version = (try? c.decode(String.self, forKey: .version)) ?? "1.0.0"
        let cat = (try? c.decode(MarcoModuleCategory.self, forKey: .category)) ?? .jsMultiSource
        self.category = cat
        let rawSym = (try? c.decode(String.self, forKey: .symbolName)) ?? ""
        self.symbolName = rawSym.isEmpty ? cat.symbolName : rawSym
        self.summary = (try? c.decode(String.self, forKey: .summary)) ?? ""
        self.adaptedTargets = (try? c.decode([String].self, forKey: .adaptedTargets)) ?? []
        self.estimatedSizeBytes = (try? c.decode(Int.self, forKey: .estimatedSizeBytes)) ?? 4096
        self.licenseSpdx = (try? c.decode(String.self, forKey: .licenseSpdx)) ?? "GPL-3.0-only"
        self.isCoreEngine = (try? c.decode(Bool.self, forKey: .isCoreEngine)) ?? false
        self.isRecommended = (try? c.decode(Bool.self, forKey: .isRecommended)) ?? false
        let decodedPresets = (try? c.decode([MarcoModulePresetOption].self, forKey: .presets)) ?? []
        self.presets = decodedPresets
        self.defaultPresetId = (try? c.decode(String.self, forKey: .defaultPresetId))
            ?? decodedPresets.first?.id
            ?? "default"
        self.remotePackageUrl = try? c.decodeIfPresent(String.self, forKey: .remotePackageUrl)
        self.expectedSha256 = try? c.decodeIfPresent(String.self, forKey: .expectedSha256)
    }
}

public struct MarcoInstalledModuleRecord: Codable, Equatable, Hashable, Sendable {
    public var moduleId: String
    public var version: String
    public var installedAtMs: Int64
    public var isEnabled: Bool
    public var installedBytes: Int
    public var sha256: String
    public var files: [String]
    public var activePresetId: String
    public var sourceOrigin: String
    public var customPayloadJson: String?

    public init(
        moduleId: String,
        version: String,
        installedAtMs: Int64,
        isEnabled: Bool,
        installedBytes: Int,
        sha256: String,
        files: [String],
        activePresetId: String,
        sourceOrigin: String,
        customPayloadJson: String? = nil
    ) {
        self.moduleId = moduleId
        self.version = version
        self.installedAtMs = installedAtMs
        self.isEnabled = isEnabled
        self.installedBytes = installedBytes
        self.sha256 = sha256
        self.files = files
        self.activePresetId = activePresetId
        self.sourceOrigin = sourceOrigin
        self.customPayloadJson = customPayloadJson
    }
}

public struct MarcoCustomModuleRepository: Codable, Equatable, Hashable, Sendable {
    public var url: String
    public var name: String
    public var addedAtMs: Int64
    public var lastSyncedCount: Int

    public init(url: String, name: String, addedAtMs: Int64, lastSyncedCount: Int = 0) {
        self.url = url
        self.name = name
        self.addedAtMs = addedAtMs
        self.lastSyncedCount = lastSyncedCount
    }
}

public enum MarcoModuleStatus: Equatable, Sendable {
    case coreReady(isEnabled: Bool, activePresetId: String)
    case coreLiteMode(isEnabled: Bool, activePresetId: String)
    case notInstalled
    case installed(record: MarcoInstalledModuleRecord, hasUpdate: Bool)
}

public struct MarcoModuleCatalogItem: Equatable, Sendable {
    public let descriptor: MarcoModuleDescriptor
    public let status: MarcoModuleStatus

    public var isInstalledOrCore: Bool {
        switch status {
        case .coreReady, .coreLiteMode, .installed:
            return true
        case .notInstalled:
            return false
        }
    }

    public var isEnabled: Bool {
        switch status {
        case .coreReady(let enabled, _), .coreLiteMode(let enabled, _):
            return enabled
        case .installed(let rec, _):
            return rec.isEnabled
        case .notInstalled:
            return false
        }
    }

    public var activePresetId: String {
        switch status {
        case .coreReady(_, let preset), .coreLiteMode(_, let preset):
            return preset
        case .installed(let rec, _):
            return rec.activePresetId
        case .notInstalled:
            return descriptor.defaultPresetId
        }
    }
}

// MARK: - Imported Custom Module Manifest Schema

public struct MarcoPortableModulePackage: Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var version: String
    public var category: MarcoModuleCategory
    public var summary: String
    public var adaptedTargets: [String]
    public var licenseSpdx: String
    public var files: [String: String]
    public var mpvProperties: [String: String]?
    public var hlsAdKeywords: [String]?
    public var antiHotlinkHeaders: [String: String]?
    public var liveChannelAliases: [String: String]?
    public var spiderAdapterPackJson: String?

    public init(
        id: String,
        title: String,
        version: String = "1.0.0",
        category: MarcoModuleCategory = .jsMultiSource,
        summary: String,
        adaptedTargets: [String] = ["自定义扩展"],
        licenseSpdx: String = "GPL-3.0-only",
        files: [String: String] = [:],
        mpvProperties: [String: String]? = nil,
        hlsAdKeywords: [String]? = nil,
        antiHotlinkHeaders: [String: String]? = nil,
        liveChannelAliases: [String: String]? = nil,
        spiderAdapterPackJson: String? = nil
    ) {
        self.id = id
        self.title = title
        self.version = version
        self.category = category
        self.summary = summary
        self.adaptedTargets = adaptedTargets
        self.licenseSpdx = licenseSpdx
        self.files = files
        self.mpvProperties = mpvProperties
        self.hlsAdKeywords = hlsAdKeywords
        self.antiHotlinkHeaders = antiHotlinkHeaders
        self.liveChannelAliases = liveChannelAliases
        self.spiderAdapterPackJson = spiderAdapterPackJson
    }
}

// MARK: - Thread-Safe On-Demand Module Manager

public final class MarcoModuleManager: @unchecked Sendable {
    public static let shared = MarcoModuleManager()
    public static let didChangeNotification = Notification.Name("com.pilipala.marcomovie.ios.modulesDidChange")

    // Core Engine IDs
    public static let coreMpvEngineId = "engine.mpv.core"
    public static let corePythonEngineId = "engine.python.runtime"
    public static let coreJsEngineId = "engine.js.runtime"

    // 12 Official On-Demand Expansion Module IDs
    public static let mpvUniversalProtocolId = "mpv.protocol.universal-sources"
    public static let mpvCinemaShaderPackId = "mpv.shader.cinema-upscale-pack"
    public static let mpvCinemaAudioDspId = "mpv.audio.cinema-dsp-pack"
    public static let mpvHdrTonemapPackId = "mpv.hdr.dv-tonemap-pack"
    public static let pyCompatStdlibPackId = "py.spider.compat-stdlib-pack"
    public static let pyAntiScrapeHeadersId = "py.spider.anti-scrape-headers"
    public static let jsDrpyCatvodPolyfillId = "js.spider.drpy-catvod-polyfill"
    public static let cspAdapterBridgePackId = "spider.adapter.csp-bridge-pack"
    public static let hlsAdblockPlusId = "stream.hls.adblock-discontinuity-plus"
    public static let snifferMediaRulesId = "stream.sniffer.webview-media-rules"
    public static let subtitleCjkOpenccPackId = "sub.cjk.opencc-ass-pack"
    public static let liveIptvProtocolPackId = "live.iptv.protocol-epg-pack"

    public static let maxSingleFileBytes = 2 * 1024 * 1024
    public static let maxModuleTotalBytes = 12 * 1024 * 1024
    public static let maxRemoteDownloadBytes = 8 * 1024 * 1024

    public typealias RemoteDataFetcher = @Sendable (URL) async throws -> Data

    private struct PersistedState: Codable {
        var coreEngineEnabled: [String: Bool] = [:]
        var coreEnginePresets: [String: String] = [:]
        var installedModules: [String: MarcoInstalledModuleRecord] = [:]
        var customDescriptors: [String: MarcoModuleDescriptor] = [:]
        var customRepositories: [MarcoCustomModuleRepository] = []
        var syncedSpiderPackIds: Set<String> = []

        private enum CodingKeys: String, CodingKey {
            case coreEngineEnabled, coreEnginePresets, installedModules
            case customDescriptors, customRepositories, syncedSpiderPackIds
        }

        init() {}

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            self.coreEngineEnabled = (try? c.decodeIfPresent([String: Bool].self, forKey: .coreEngineEnabled)) ?? [:]
            self.coreEnginePresets = (try? c.decodeIfPresent([String: String].self, forKey: .coreEnginePresets)) ?? [:]
            self.installedModules = (try? c.decodeIfPresent([String: MarcoInstalledModuleRecord].self, forKey: .installedModules)) ?? [:]
            self.customDescriptors = (try? c.decodeIfPresent([String: MarcoModuleDescriptor].self, forKey: .customDescriptors)) ?? [:]
            self.customRepositories = (try? c.decodeIfPresent([MarcoCustomModuleRepository].self, forKey: .customRepositories)) ?? []
            self.syncedSpiderPackIds = (try? c.decodeIfPresent(Set<String>.self, forKey: .syncedSpiderPackIds)) ?? []
        }
    }

    private struct RuntimeHookSnapshot: Sendable {
        var mpvCoreEnabled: Bool = true
        var mpvCorePreset: String = "balanced"
        var pythonCoreEnabled: Bool = true
        var pythonCorePreset: String = "standard"
        var jsCoreEnabled: Bool = true
        var jsCorePreset: String = "dual_stack"

        var extraVodMpvProps: [String: String] = [:]
        var extraLiveMpvProps: [String: String] = [:]
        var customGlslShaderPaths: [String] = []
        var extraAudioFilter: String? = nil
        var overrideHdrToneMapping: String? = nil
        var overrideHdrToneMappingParam: String? = nil
        var overrideGamutMappingMode: String? = nil

        var injectedPythonFiles: [String: Data] = [:]
        var injectedPythonBootstrapLine: String = ""
        var injectedJsPreamble: String = ""

        var antiHotlinkHeaders: [String: String] = [:]
        var antiHotlinkEnabled: Bool = false
        var extraHlsAdHosts: [String] = []
        var extraHlsAdPathKeywords: [String] = []
        var extraSnifferAllowExtensions: [String] = []
        var extraSnifferRejectPatterns: [String] = []

        var subtitleCleanEnabled: Bool = false
        var subtitleConvertTradToSimp: Bool = false
        var extraLiveAliases: [String: String] = [:]
        var installedAdapterPacks: [SpiderAdapterPack] = []
    }

    private let lock = NSLock()
    private let rootDirectory: URL
    private let userDefaults: UserDefaults
    private let stateStorageKey: String
    private let syncSpiderRegistry: Bool
    private var remoteFetcher: RemoteDataFetcher?
    private var state: PersistedState
    private var snapshot: RuntimeHookSnapshot
    private var trackedSpiderPackIds: Set<String> = []

    public init(
        rootDirectory: URL? = nil,
        userDefaults: UserDefaults = .standard,
        stateStorageKey: String = "marco.ios.module_manager.state.v1",
        syncSpiderRegistry: Bool = true,
        remoteFetcher: RemoteDataFetcher? = nil
    ) {
        let resolvedRoot: URL = rootDirectory ?? {
            let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            return base.appendingPathComponent("MarcoMovieIOS/Modules", isDirectory: true)
        }()
        self.rootDirectory = resolvedRoot
        self.userDefaults = userDefaults
        self.stateStorageKey = stateStorageKey
        self.syncSpiderRegistry = syncSpiderRegistry
        self.remoteFetcher = remoteFetcher

        if let raw = userDefaults.data(forKey: stateStorageKey),
           let decoded = try? JSONDecoder().decode(PersistedState.self, from: raw)
        {
            self.state = decoded
        } else {
            self.state = PersistedState()
        }
        self.trackedSpiderPackIds = self.state.syncedSpiderPackIds
        self.snapshot = RuntimeHookSnapshot()
        let syncInfo = rebuildSnapshotAndUpdateTrackedPacksLocked()
        syncSpiderPacksOutsideLock(syncInfo.packs, previousIds: syncInfo.previousIds)
    }

    // MARK: - Public Catalog & State Inspection

    public var modulesDirectoryURL: URL {
        rootDirectory
    }

    public func setRemoteFetcherForTesting(_ fetcher: RemoteDataFetcher?) {
        lock.lock()
        remoteFetcher = fetcher
        lock.unlock()
    }

    public func allCatalogItems(category: MarcoModuleCategory? = nil, installedOnly: Bool = false) -> [MarcoModuleCatalogItem] {
        lock.lock()
        let current = state
        lock.unlock()

        var descriptors = Self.builtInCatalog
        let builtInIds = Set(descriptors.map(\.id))
        let extraCustom = current.customDescriptors.values
            .filter { !builtInIds.contains($0.id) }
            .sorted { $0.title < $1.title }
        descriptors.append(contentsOf: extraCustom)

        var items: [MarcoModuleCatalogItem] = []
        items.reserveCapacity(descriptors.count)
        for desc in descriptors {
            if let filterCat = category, desc.category != filterCat {
                continue
            }
            let status = resolveStatus(for: desc, in: current)
            let item = MarcoModuleCatalogItem(descriptor: desc, status: status)
            if installedOnly {
                if case .installed = status {
                    items.append(item)
                }
                continue
            }
            items.append(item)
        }
        return items
    }

    public func item(forModuleId id: String) -> MarcoModuleCatalogItem? {
        allCatalogItems().first { $0.descriptor.id == id }
    }

    public var installedExpansionCount: Int {
        lock.lock()
        defer { lock.unlock() }
        return state.installedModules.count
    }

    public var enabledExpansionCount: Int {
        lock.lock()
        defer { lock.unlock() }
        return state.installedModules.values.filter(\.isEnabled).count
    }

    public var totalInstalledDiskBytes: Int {
        lock.lock()
        defer { lock.unlock() }
        return state.installedModules.values.reduce(0) { $0 + max(0, $1.installedBytes) }
    }

    public var customRepositories: [MarcoCustomModuleRepository] {
        lock.lock()
        defer { lock.unlock() }
        return state.customRepositories
    }

    private func resolveStatus(for desc: MarcoModuleDescriptor, in current: PersistedState) -> MarcoModuleStatus {
        if desc.isCoreEngine {
            let enabled = current.coreEngineEnabled[desc.id] ?? true
            let preset = current.coreEnginePresets[desc.id] ?? desc.defaultPresetId
            let ready: Bool
            switch desc.id {
            case Self.coreMpvEngineId:
                ready = MarcoBuildCapabilities.hasMpv
            case Self.corePythonEngineId:
                ready = MarcoBuildCapabilities.hasCPython
            case Self.coreJsEngineId:
                ready = MarcoBuildCapabilities.hasQuickJS
            default:
                ready = true
            }
            return ready
                ? .coreReady(isEnabled: enabled, activePresetId: preset)
                : .coreLiteMode(isEnabled: enabled, activePresetId: preset)
        }
        guard let record = current.installedModules[desc.id] else {
            return .notInstalled
        }
        let hasUpdate = Self.compareSemver(desc.version, isNewerThan: record.version)
        return .installed(record: record, hasUpdate: hasUpdate)
    }

    // MARK: - Core Engine & Module Controls

    public func setModuleEnabled(id: String, enabled: Bool) throws {
        lock.lock()
        if let builtIn = Self.builtInCatalogById[id], builtIn.isCoreEngine {
            state.coreEngineEnabled[id] = enabled
        } else if var rec = state.installedModules[id] {
            rec.isEnabled = enabled
            state.installedModules[id] = rec
        } else {
            lock.unlock()
            throw MarcoError.invalidFormat("模块尚未安装，无法切换启用状态：\(id)")
        }
        let syncInfo = persistAndRebuildLocked()
        lock.unlock()

        syncSpiderPacksOutsideLock(syncInfo.packs, previousIds: syncInfo.previousIds)
        notifyDidChange()
    }

    public func setModuleActivePreset(id: String, presetId: String) throws {
        let trimmed = presetId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw MarcoError.invalidFormat("预设标识不能为空")
        }
        lock.lock()
        let desc = Self.builtInCatalogById[id] ?? state.customDescriptors[id]
        if let validPresets = desc?.presets, !validPresets.isEmpty,
           !validPresets.contains(where: { $0.id == trimmed })
        {
            lock.unlock()
            throw MarcoError.invalidFormat("未知模块预设：\(trimmed)")
        }
        if let d = desc, d.isCoreEngine {
            state.coreEnginePresets[id] = trimmed
        } else if var rec = state.installedModules[id] {
            rec.activePresetId = trimmed
            state.installedModules[id] = rec
        } else {
            lock.unlock()
            throw MarcoError.invalidFormat("请先安装模块后再切换工作预设")
        }
        let syncInfo = persistAndRebuildLocked()
        lock.unlock()

        syncSpiderPacksOutsideLock(syncInfo.packs, previousIds: syncInfo.previousIds)
        notifyDidChange()
    }

    // MARK: - On-Demand Download, Materialization & SHA-256 Verification

    @discardableResult
    public func installModule(id: String) async throws -> MarcoInstalledModuleRecord {
        let descriptor: MarcoModuleDescriptor? = {
            lock.lock()
            defer { lock.unlock() }
            return Self.builtInCatalogById[id] ?? state.customDescriptors[id]
        }()
        guard let desc = descriptor else {
            throw MarcoError.invalidFormat("未找到模块定义：\(id)")
        }
        guard !desc.isCoreEngine else {
            throw MarcoError.invalidFormat("核心引擎已随安装包签名内置，无需重复下载")
        }

        var resolvedFiles: [String: Data]?
        var sourceOrigin = "marco-verified-bundle"
        var customPayloadJson: String?

        if let remoteUrlStr = desc.remotePackageUrl,
           let remoteUrl = try? Self.validateRemoteHttpsOrLoopbackURL(remoteUrlStr)
        {
            if let data = try? await fetchRemoteData(from: remoteUrl),
               let pkg = try? JSONDecoder().decode(MarcoPortableModulePackage.self, from: data)
            {
                var filesMap: [String: Data] = [:]
                for (relPath, content) in pkg.files {
                    filesMap[relPath] = Data(content.utf8)
                }
                if filesMap["manifest.json"] == nil {
                    filesMap["manifest.json"] = data
                }
                resolvedFiles = filesMap
                sourceOrigin = remoteUrl.host ?? "remote-repository"
                customPayloadJson = String(data: data, encoding: .utf8)
            }
        }

        if resolvedFiles == nil {
            guard let builtFiles = Self.buildVerifiedBuiltInPayload(for: id, version: desc.version) else {
                throw MarcoError.networkFailure("远程模块包下载失败且无离线内置载荷：\(id)")
            }
            resolvedFiles = builtFiles
            sourceOrigin = "marco-verified-bundle"
        }

        return try materializeModuleFiles(
            descriptor: desc,
            files: resolvedFiles!,
            expectedSha256: desc.expectedSha256,
            sourceOrigin: sourceOrigin,
            customPayloadJson: customPayloadJson,
            customDescriptorToPersist: nil
        )
    }

    @discardableResult
    public func installRecommendedBundle() async throws -> [MarcoInstalledModuleRecord] {
        let targets = allCatalogItems().filter {
            !$0.descriptor.isCoreEngine && $0.descriptor.isRecommended && !$0.isInstalledOrCore
        }
        var installed: [MarcoInstalledModuleRecord] = []
        for item in targets {
            let rec = try await installModule(id: item.descriptor.id)
            installed.append(rec)
        }
        return installed
    }

    public func uninstallModule(id: String) throws {
        let safeDirName = Self.safeDirectoryComponent(for: id)

        lock.lock()
        if let builtIn = Self.builtInCatalogById[id], builtIn.isCoreEngine {
            lock.unlock()
            throw MarcoError.invalidFormat("核心引擎不可卸载，可通过右侧开关停用其调度")
        }
        let existed = state.installedModules.removeValue(forKey: id) != nil
        if Self.builtInCatalogById[id] == nil {
            state.customDescriptors.removeValue(forKey: id)
        }
        let targetDir = rootDirectory.appendingPathComponent(safeDirName, isDirectory: true)
        try? FileManager.default.removeItem(at: targetDir)
        let syncInfo = persistAndRebuildLocked()
        lock.unlock()

        if !existed {
            return
        }
        syncSpiderPacksOutsideLock(syncInfo.packs, previousIds: syncInfo.previousIds)
        notifyDidChange()
    }

    public func resetAllModulesToDefaults() {
        lock.lock()
        let prevTracked = trackedSpiderPackIds.union(state.syncedSpiderPackIds)
        state = PersistedState()
        trackedSpiderPackIds = prevTracked
        try? FileManager.default.removeItem(at: rootDirectory)
        let syncInfo = persistAndRebuildLocked()
        lock.unlock()

        syncSpiderPacksOutsideLock(syncInfo.packs, previousIds: syncInfo.previousIds)
        notifyDidChange()
    }

    // MARK: - Custom Module Import & Repository Subscription

    @discardableResult
    public func importModulePackage(fromJsonOrUrl rawInput: String) async throws -> MarcoInstalledModuleRecord {
        let trimmed = rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw MarcoError.invalidFormat("请输入模块包 JSON 内容或 HTTPS 下载链接")
        }

        let jsonData: Data
        let originLabel: String
        if trimmed.lowercased().hasPrefix("http://") || trimmed.lowercased().hasPrefix("https://") {
            let url = try Self.validateRemoteHttpsOrLoopbackURL(trimmed)
            jsonData = try await fetchRemoteData(from: url)
            originLabel = url.host ?? "custom-url"
        } else {
            guard trimmed.utf8.count <= Self.maxRemoteDownloadBytes else {
                throw MarcoError.invalidFormat("导入的模块 JSON 体积超出限制")
            }
            jsonData = Data(ConfigDecoder.stripJsonComments(trimmed).utf8)
            originLabel = "manual-import"
        }

        if let pkg = try? JSONDecoder().decode(MarcoPortableModulePackage.self, from: jsonData) {
            return try installPortablePackage(pkg, rawJson: String(data: jsonData, encoding: .utf8) ?? "", sourceOrigin: originLabel)
        }

        if let rawStr = String(data: jsonData, encoding: .utf8),
           let spiderPack = try? SpiderAdapterPack.parseJsonString(rawStr, fallbackSourceUrl: "")
        {
            let wrapped = MarcoPortableModulePackage(
                id: "custom.spider.\(Self.sanitizeModuleIdentifier(spiderPack.id))",
                title: spiderPack.name,
                version: spiderPack.version,
                category: .jsMultiSource,
                summary: "自定义导入的 CSP / 多源转译规则包（含 \(spiderPack.rules.count) 条站点适配规则）",
                adaptedTargets: ["CSP 转译", "\(spiderPack.rules.count) 规则"],
                licenseSpdx: "Custom",
                files: ["adapter-pack.json": rawStr],
                spiderAdapterPackJson: rawStr
            )
            let wrappedData = try JSONEncoder().encode(wrapped)
            return try installPortablePackage(
                wrapped,
                rawJson: String(data: wrappedData, encoding: .utf8) ?? "",
                sourceOrigin: originLabel
            )
        }

        throw MarcoError.invalidFormat("无法解析模块包格式：请提供有效的 Marco 模块 JSON 或 SpiderAdapterPack JSON")
    }

    @discardableResult
    public func syncCustomRepository(url rawUrl: String) async throws -> Int {
        let validUrl = try Self.validateRemoteHttpsOrLoopbackURL(rawUrl)
        let data = try await fetchRemoteData(from: validUrl)

        struct RepoIndexPayload: Codable {
            var name: String?
            var modules: [MarcoModuleDescriptor]
        }

        let decoded: RepoIndexPayload
        if let idx = try? JSONDecoder().decode(RepoIndexPayload.self, from: data) {
            decoded = idx
        } else if let list = try? JSONDecoder().decode([MarcoModuleDescriptor].self, from: data) {
            decoded = RepoIndexPayload(name: validUrl.host, modules: list)
        } else {
            throw MarcoError.invalidFormat("自定义模块仓库索引格式无效，需包含 modules 数组")
        }

        guard decoded.modules.count <= 128 else {
            throw MarcoError.invalidFormat("单个自定义模块仓库最多包含 128 个模块条目")
        }

        var importedCount = 0
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
        lock.lock()
        for mod in decoded.modules where !mod.isCoreEngine {
            let cleanId = Self.sanitizeModuleIdentifier(mod.id)
            guard !cleanId.isEmpty, Self.builtInCatalogById[cleanId] == nil else { continue }
            var validatedRemotePkgUrl: String?
            if let pkgUrl = mod.remotePackageUrl?.trimmingCharacters(in: .whitespacesAndNewlines), !pkgUrl.isEmpty {
                guard let validPkg = try? Self.validateRemoteHttpsOrLoopbackURL(pkgUrl) else {
                    continue
                }
                validatedRemotePkgUrl = validPkg.absoluteString
            }
            let normalized = MarcoModuleDescriptor(
                id: cleanId,
                title: String(mod.title.prefix(80)),
                version: String(mod.version.prefix(24)),
                category: mod.category,
                symbolName: mod.symbolName.isEmpty ? "shippingbox.fill" : mod.symbolName,
                summary: String(mod.summary.prefix(260)),
                adaptedTargets: Array(mod.adaptedTargets.prefix(8)),
                estimatedSizeBytes: max(256, min(mod.estimatedSizeBytes, Self.maxModuleTotalBytes)),
                licenseSpdx: String(mod.licenseSpdx.prefix(32)),
                isCoreEngine: false,
                isRecommended: mod.isRecommended,
                presets: mod.presets,
                defaultPresetId: mod.defaultPresetId,
                remotePackageUrl: validatedRemotePkgUrl,
                expectedSha256: mod.expectedSha256
            )
            state.customDescriptors[cleanId] = normalized
            importedCount += 1
        }
        let repoTitle = (decoded.name?.trimmingCharacters(in: .whitespacesAndNewlines)).flatMap {
            $0.isEmpty ? nil : $0
        } ?? (validUrl.host ?? "自定义仓库")
        if let existingIdx = state.customRepositories.firstIndex(where: { $0.url == validUrl.absoluteString }) {
            state.customRepositories[existingIdx].name = repoTitle
            state.customRepositories[existingIdx].lastSyncedCount = importedCount
        } else {
            state.customRepositories.append(
                MarcoCustomModuleRepository(
                    url: validUrl.absoluteString,
                    name: repoTitle,
                    addedAtMs: nowMs,
                    lastSyncedCount: importedCount
                )
            )
        }
        persistStateLocked()
        lock.unlock()
        notifyDidChange()
        return importedCount
    }

    public func removeCustomRepository(url: String) {
        lock.lock()
        state.customRepositories.removeAll { $0.url == url }
        persistStateLocked()
        lock.unlock()
        notifyDidChange()
    }

    // MARK: - Zero-Overhead Runtime Query Hooks

    public func isCoreEngineEnabled(_ engineId: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        switch engineId {
        case Self.coreMpvEngineId:
            return snapshot.mpvCoreEnabled && snapshot.mpvCorePreset != "avplayer_only"
        case Self.corePythonEngineId:
            return snapshot.pythonCoreEnabled
        case Self.coreJsEngineId:
            return snapshot.jsCoreEnabled
        default:
            return true
        }
    }

    public var prefersGlobalMpvRouting: Bool {
        lock.lock()
        defer { lock.unlock() }
        return snapshot.mpvCoreEnabled && snapshot.mpvCorePreset == "prefer_mpv"
    }

    public var prefersStrictQuickJsSandbox: Bool {
        lock.lock()
        defer { lock.unlock() }
        return snapshot.jsCoreEnabled && snapshot.jsCorePreset == "strict_quickjs"
    }

    public var corePythonSessionPoolCapMultiplier: Int {
        lock.lock()
        defer { lock.unlock() }
        return (snapshot.pythonCoreEnabled && snapshot.pythonCorePreset == "high_concurrency") ? 2 : 1
    }

    public func extraMpvProperties(isLive: Bool) -> [String: String] {
        lock.lock()
        defer { lock.unlock() }
        return isLive ? snapshot.extraLiveMpvProps : snapshot.extraVodMpvProps
    }

    public func activeCustomGlslShaderPaths() -> [String] {
        lock.lock()
        defer { lock.unlock() }
        return snapshot.customGlslShaderPaths
    }

    public func extraMpvAudioFilterExpression() -> String? {
        lock.lock()
        defer { lock.unlock() }
        return snapshot.extraAudioFilter
    }

    public func hdrCalibrationOverrides() -> (toneMapping: String?, toneMappingParam: String?, gamutMode: String?) {
        lock.lock()
        defer { lock.unlock() }
        return (
            snapshot.overrideHdrToneMapping,
            snapshot.overrideHdrToneMappingParam,
            snapshot.overrideGamutMappingMode
        )
    }

    public func injectedPythonSupportFiles() -> (files: [String: Data], bootstrapImportLine: String) {
        lock.lock()
        defer { lock.unlock() }
        return (snapshot.injectedPythonFiles, snapshot.injectedPythonBootstrapLine)
    }

    public func injectedJavaScriptPreamble() -> String {
        lock.lock()
        defer { lock.unlock() }
        return snapshot.injectedJsPreamble
    }

    public func extraAntiHotlinkHeaders(
        for targetUrl: URL,
        includeOriginReferer: Bool = true
    ) -> [String: String] {
        lock.lock()
        let enabled = snapshot.antiHotlinkEnabled
        let baseHeaders = snapshot.antiHotlinkHeaders
        lock.unlock()
        guard enabled, !baseHeaders.isEmpty else { return [:] }
        guard let scheme = targetUrl.scheme?.lowercased(),
              (scheme == "http" || scheme == "https"),
              let host = targetUrl.host, !host.isEmpty
        else {
            return [:]
        }
        if Self.isLocalOrPresignedOrNetdiskUrl(targetUrl, lowerHost: host.lowercased()) {
            return [:]
        }
        var out = baseHeaders
        if includeOriginReferer, out["Referer"] == nil {
            out["Referer"] = "\(scheme)://\(host)/"
        }
        return out
    }

    private static let netdiskAndSignedHostSuffixes: [String] = [
        "quark.cn", "uc.cn", "alipan.com", "aliyundrive.com", "aliyundrive.net",
        "aliyunpds.com", "aliyuncs.com", "baidupcs.com", "baidu.com", "115.com",
        "115cdn.com", "xunlei.com", "189.cn", "ctyunxs.cn", "139.com",
        "123pan.com", "123pan.cn", "mypikpak.com", "guangyapan.com", "amazonaws.com"
    ]

    private static let presignedQueryTokens: [String] = [
        "x-amz-signature=", "x-oss-signature=", "ossaccesskeyid=",
        "signature=", "auth_key=", "sign=", "policy="
    ]

    private static func isLocalOrPresignedOrNetdiskUrl(_ url: URL, lowerHost: String) -> Bool {
        if lowerHost == "localhost" || lowerHost.hasSuffix(".local") || lowerHost.hasSuffix(".lan") {
            return true
        }
        if lowerHost.contains(":") {
            // IPv6 loopback / link-local / ULA
            if lowerHost == "::1" || lowerHost.hasPrefix("fe80:") || lowerHost.hasPrefix("fc") || lowerHost.hasPrefix("fd") {
                return true
            }
        }
        let parts = lowerHost.split(separator: ".").compactMap { Int($0) }
        if parts.count == 4 && parts.allSatisfy({ (0...255).contains($0) }) {
            let a = parts[0], b = parts[1]
            if a == 127 || a == 10 || a == 0 { return true }
            if a == 169 && b == 254 { return true }
            if a == 172 && (16...31).contains(b) { return true }
            if a == 192 && b == 168 { return true }
        }
        if netdiskAndSignedHostSuffixes.contains(where: { lowerHost == $0 || lowerHost.hasSuffix(".\($0)") }) {
            return true
        }
        if let query = url.query?.lowercased(), !query.isEmpty {
            if presignedQueryTokens.contains(where: { query.contains($0) }) {
                return true
            }
        }
        return false
    }

    public func extraHlsAdHostsAndPatterns() -> (hosts: [String], pathKeywords: [String]) {
        lock.lock()
        defer { lock.unlock() }
        return (snapshot.extraHlsAdHosts, snapshot.extraHlsAdPathKeywords)
    }

    public func extraSnifferRules() -> (allowExtensions: [String], rejectPatterns: [String]) {
        lock.lock()
        defer { lock.unlock() }
        return (snapshot.extraSnifferAllowExtensions, snapshot.extraSnifferRejectPatterns)
    }

    public func matchesExtraSnifferDirectMediaUrl(_ rawUrl: String) -> Bool {
        lock.lock()
        let exts = snapshot.extraSnifferAllowExtensions
        let rejects = snapshot.extraSnifferRejectPatterns
        lock.unlock()
        guard !exts.isEmpty else { return false }
        let lower = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else { return false }
        if rejects.contains(where: { lower.contains($0.lowercased()) }) {
            return false
        }
        let pathPart = URL(string: rawUrl)?.path.lowercased()
            ?? (lower.split(separator: "?", maxSplits: 1).first.map(String.init) ?? lower)
        return exts.contains(where: { pathPart.hasSuffix($0.lowercased()) })
    }

    public var isSubtitleEnhancementActive: Bool {
        lock.lock()
        defer { lock.unlock() }
        return snapshot.subtitleCleanEnabled
    }

    public func applySubtitleCjkAndTimelineEnhancement(_ rawText: String) -> String {
        lock.lock()
        let cleanEnabled = snapshot.subtitleCleanEnabled
        let convertTrad = snapshot.subtitleConvertTradToSimp
        lock.unlock()
        guard cleanEnabled, !rawText.isEmpty else { return rawText }

        var working = rawText
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: "\u{200B}", with: "")
            .replacingOccurrences(of: "\u{FEFF}", with: "")

        if convertTrad {
            working = Self.convertTraditionalSubtitleToIdiomaticSimplified(working)
        }
        return working
    }

    private static let liveAliasExtraTradMap: [Character: Character] = [
        "鳳": "凤", "衛": "卫", "視": "视", "資": "资", "訊": "讯",
        "無": "无", "線": "线", "綫": "线", "臺": "台", "動": "动",
        "電": "电", "體": "体", "賽": "赛", "劇": "剧", "頻": "频",
        "東": "东", "緯": "纬", "來": "来", "華": "华", "亞": "亚",
        "國": "国", "際": "际", "綜": "综", "藝": "艺", "財": "财",
        "經": "经", "育": "育", "兒": "儿", "戲": "戏"
    ]

    internal static func normalizeLiveAliasKey(_ raw: String) -> String {
        guard !raw.isEmpty else { return raw }
        var out = String()
        out.reserveCapacity(raw.count)
        for ch in raw.lowercased() {
            if let mapped = liveAliasExtraTradMap[ch] ?? tradToSimpCharMap[ch] {
                out.append(mapped)
            } else {
                out.append(ch)
            }
        }
        return out
    }

    public func resolveLiveChannelAlias(for cleanedLowerKey: String) -> String? {
        lock.lock()
        let map = snapshot.extraLiveAliases
        lock.unlock()
        guard !map.isEmpty else { return nil }
        return map[Self.normalizeLiveAliasKey(cleanedLowerKey)] ?? map[cleanedLowerKey]
    }

    // MARK: - Internal Materialization, Validation & Snapshot Builder

    private func installPortablePackage(
        _ pkg: MarcoPortableModulePackage,
        rawJson: String,
        sourceOrigin: String
    ) throws -> MarcoInstalledModuleRecord {
        let cleanId = Self.sanitizeModuleIdentifier(pkg.id)
        guard !cleanId.isEmpty, cleanId.count <= 96 else {
            throw MarcoError.invalidFormat("模块 ID 非法（仅允许字母、数字、点、连字符与下划线）")
        }
        if let builtIn = Self.builtInCatalogById[cleanId], builtIn.isCoreEngine {
            throw MarcoError.invalidFormat("不允许覆盖内置核心引擎标识：\(cleanId)")
        }
        let cleanTitle = pkg.title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTitle.isEmpty else {
            throw MarcoError.invalidFormat("模块名称不能为空")
        }

        var filesMap: [String: Data] = [:]
        for (relPath, text) in pkg.files {
            filesMap[relPath] = Data(text.utf8)
        }
        filesMap["manifest.json"] = Data(rawJson.utf8)

        let estBytes = filesMap.values.reduce(0) { $0 + $1.count }
        let desc = MarcoModuleDescriptor(
            id: cleanId,
            title: String(cleanTitle.prefix(80)),
            version: String(pkg.version.trimmingCharacters(in: .whitespacesAndNewlines).prefix(24)),
            category: pkg.category,
            symbolName: pkg.category.symbolName,
            summary: String(pkg.summary.prefix(260)),
            adaptedTargets: Array(pkg.adaptedTargets.prefix(8)),
            estimatedSizeBytes: estBytes,
            licenseSpdx: String(pkg.licenseSpdx.prefix(32)),
            isCoreEngine: false,
            isRecommended: false
        )

        let persistDesc: MarcoModuleDescriptor? = (Self.builtInCatalogById[cleanId] == nil) ? desc : nil
        return try materializeModuleFiles(
            descriptor: desc,
            files: filesMap,
            expectedSha256: nil,
            sourceOrigin: sourceOrigin,
            customPayloadJson: rawJson,
            customDescriptorToPersist: persistDesc
        )
    }

    private func materializeModuleFiles(
        descriptor: MarcoModuleDescriptor,
        files: [String: Data],
        expectedSha256: String?,
        sourceOrigin: String,
        customPayloadJson: String?,
        customDescriptorToPersist: MarcoModuleDescriptor?
    ) throws -> MarcoInstalledModuleRecord {
        guard !files.isEmpty, files.count <= 64 else {
            throw MarcoError.invalidFormat("模块文件数量超出安全范围（1..64）")
        }

        var totalBytes = 0
        var sortedEntries: [(path: String, data: Data)] = []
        sortedEntries.reserveCapacity(files.count)

        for (rawPath, data) in files {
            let cleanRel = try Self.validateRelativeModuleFilePath(rawPath)
            guard data.count <= Self.maxSingleFileBytes else {
                throw MarcoError.invalidFormat("模块内单文件体积超过 2 MB 限制：\(cleanRel)")
            }
            totalBytes += data.count
            guard totalBytes <= Self.maxModuleTotalBytes else {
                throw MarcoError.invalidFormat("模块总大小超过 12 MB 限制")
            }
            sortedEntries.append((cleanRel, data))
        }
        sortedEntries.sort { $0.path < $1.path }

        var hasher = SHA256()
        for entry in sortedEntries {
            hasher.update(data: Data(entry.path.utf8))
            hasher.update(data: Data([0]))
            hasher.update(data: entry.data)
            hasher.update(data: Data([0]))
        }
        let computedSha = hasher.finalize().map { String(format: "%02x", $0) }.joined()
        if let expected = expectedSha256?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
           !expected.isEmpty,
           expected != computedSha
        {
            throw MarcoError.invalidFormat("模块 SHA-256 完整性校验失败（期望 \(expected.prefix(12))…，实际 \(computedSha.prefix(12))…）")
        }

        let fm = FileManager.default
        try fm.createDirectory(at: rootDirectory, withIntermediateDirectories: true)
        let stagingDir = rootDirectory.appendingPathComponent(".staging-\(UUID().uuidString.lowercased())", isDirectory: true)
        let finalDir = rootDirectory.appendingPathComponent(Self.safeDirectoryComponent(for: descriptor.id), isDirectory: true)

        do {
            try fm.createDirectory(at: stagingDir, withIntermediateDirectories: true)
            for entry in sortedEntries {
                let destUrl = stagingDir.appendingPathComponent(entry.path, isDirectory: false)
                let parentDir = destUrl.deletingLastPathComponent()
                if parentDir.path != stagingDir.path {
                    try fm.createDirectory(at: parentDir, withIntermediateDirectories: true)
                }
                try entry.data.write(to: destUrl, options: [.atomic])
            }
            if fm.fileExists(atPath: finalDir.path) {
                _ = try fm.replaceItemAt(finalDir, withItemAt: stagingDir)
            } else {
                try fm.moveItem(at: stagingDir, to: finalDir)
            }
        } catch {
            try? fm.removeItem(at: stagingDir)
            throw MarcoError.storageError("模块写入磁盘失败：\(error.localizedDescription)")
        }

        let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)

        lock.lock()
        if let customDesc = customDescriptorToPersist {
            state.customDescriptors[customDesc.id] = customDesc
        }
        let previousPreset = state.installedModules[descriptor.id]?.activePresetId
        let previousEnabled = state.installedModules[descriptor.id]?.isEnabled ?? true
        let activePreset: String = {
            if let prev = previousPreset,
               descriptor.presets.isEmpty || descriptor.presets.contains(where: { $0.id == prev })
            {
                return prev
            }
            return descriptor.defaultPresetId
        }()
        let record = MarcoInstalledModuleRecord(
            moduleId: descriptor.id,
            version: descriptor.version,
            installedAtMs: nowMs,
            isEnabled: previousEnabled,
            installedBytes: totalBytes,
            sha256: computedSha,
            files: sortedEntries.map(\.path),
            activePresetId: activePreset,
            sourceOrigin: sourceOrigin,
            customPayloadJson: customPayloadJson
        )
        state.installedModules[descriptor.id] = record
        let syncInfo = persistAndRebuildLocked()
        lock.unlock()

        syncSpiderPacksOutsideLock(syncInfo.packs, previousIds: syncInfo.previousIds)
        notifyDidChange()
        return record
    }

    private func fetchRemoteData(from url: URL) async throws -> Data {
        let customFetcher: RemoteDataFetcher? = {
            lock.lock()
            defer { lock.unlock() }
            return remoteFetcher
        }()
        if let fetcher = customFetcher {
            let data = try await fetcher(url)
            guard data.count <= Self.maxRemoteDownloadBytes else {
                throw MarcoError.invalidFormat("远程模块响应超过 8 MB 安全上限")
            }
            return data
        }

        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8.0)
        req.setValue("MarcoMovieIOS/0.9.4 ModuleManager", forHTTPHeaderField: "User-Agent")
        let (data, resp) = try await URLSession.shared.marcoData(for: req)
        if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw MarcoError.networkFailure("远程模块下载返回 HTTP \(http.statusCode)")
        }
        guard data.count <= Self.maxRemoteDownloadBytes else {
            throw MarcoError.invalidFormat("远程模块响应超过 8 MB 安全上限")
        }
        return data
    }

    private func persistStateLocked() {
        if let encoded = try? JSONEncoder().encode(state) {
            userDefaults.set(encoded, forKey: stateStorageKey)
        }
    }

    private func rebuildSnapshotAndUpdateTrackedPacksLocked() -> (packs: [SpiderAdapterPack], previousIds: Set<String>) {
        let prevIds = trackedSpiderPackIds.union(state.syncedSpiderPackIds)
        rebuildSnapshotLocked()
        let newIds = Set(snapshot.installedAdapterPacks.map(\.id))
        trackedSpiderPackIds = newIds
        state.syncedSpiderPackIds = newIds
        return (snapshot.installedAdapterPacks, prevIds)
    }

    private func persistAndRebuildLocked() -> (packs: [SpiderAdapterPack], previousIds: Set<String>) {
        let info = rebuildSnapshotAndUpdateTrackedPacksLocked()
        persistStateLocked()
        return info
    }

    private func rebuildSnapshotLocked() {
        var next = RuntimeHookSnapshot()
        next.mpvCoreEnabled = state.coreEngineEnabled[Self.coreMpvEngineId] ?? true
        next.mpvCorePreset = state.coreEnginePresets[Self.coreMpvEngineId] ?? "balanced"
        next.pythonCoreEnabled = state.coreEngineEnabled[Self.corePythonEngineId] ?? true
        next.pythonCorePreset = state.coreEnginePresets[Self.corePythonEngineId] ?? "standard"
        next.jsCoreEnabled = state.coreEngineEnabled[Self.coreJsEngineId] ?? true
        next.jsCorePreset = state.coreEnginePresets[Self.coreJsEngineId] ?? "dual_stack"

        let fm = FileManager.default

        for (modId, rec) in state.installedModules where rec.isEnabled {
            let modDir = rootDirectory.appendingPathComponent(Self.safeDirectoryComponent(for: modId), isDirectory: true)

            switch modId {
            case Self.mpvUniversalProtocolId:
                let vodLavf = "seg_max_retry=8,strict=experimental,allowed_extensions=ALL,fflags=+discardcorrupt+genpts,protocol_whitelist=[udp,rtp,tcp,tls,data,file,http,https,crypto]"
                let streamOpts = "tls_verify=0,reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=2,rw_timeout=6000000,tcp_nodelay=1,multiple_requests=1"
                next.extraVodMpvProps["demuxer-lavf-o"] = vodLavf
                next.extraVodMpvProps["stream-lavf-o"] = streamOpts
                next.extraLiveMpvProps["demuxer-lavf-o"] = vodLavf
                next.extraLiveMpvProps["stream-lavf-o"] = streamOpts
                if rec.activePresetId == "aggressive_probe" {
                    next.extraVodMpvProps["demuxer-lavf-probesize"] = "16777216"
                    next.extraVodMpvProps["demuxer-lavf-analyzeduration"] = "6"
                } else if rec.activePresetId == "low_latency" {
                    next.extraVodMpvProps["demuxer-lavf-probesize"] = "1048576"
                    next.extraVodMpvProps["demuxer-lavf-analyzeduration"] = "1"
                } else {
                    next.extraVodMpvProps["demuxer-lavf-probesize"] = "6291456"
                    next.extraVodMpvProps["demuxer-lavf-analyzeduration"] = "3"
                }

            case Self.mpvCinemaShaderPackId:
                let wantedFiles: [String]
                switch rec.activePresetId {
                case "deband_smooth":
                    wantedFiles = ["Deband_Smooth.glsl"]
                case "cinema_clarity":
                    wantedFiles = ["Cinema_Clarity.glsl"]
                case "combo_cas_deband":
                    wantedFiles = ["Deband_Smooth.glsl", "CAS_Sharpen.glsl"]
                default:
                    wantedFiles = ["CAS_Sharpen.glsl"]
                }
                for fileName in wantedFiles {
                    let shaderUrl = modDir.appendingPathComponent(fileName)
                    if fm.fileExists(atPath: shaderUrl.path) {
                        next.customGlslShaderPaths.append(shaderUrl.path)
                    }
                }

            case Self.mpvCinemaAudioDspId:
                // Linear FFmpeg acompressor amplitude & makeup scalars (AV_OPT_TYPE_DOUBLE, never dB suffix)
                switch rec.activePresetId {
                case "night_compressor":
                    next.extraAudioFilter = "lavfi=[acompressor=threshold=0.1:ratio=3.5:attack=12:release=240:makeup=1.5]"
                case "clear_speech_eq":
                    next.extraAudioFilter = "lavfi=[highpass=f=85,equalizer=f=2400:width_type=o:width=1.4:g=3.5]"
                default:
                    next.extraAudioFilter = "lavfi=[acompressor=threshold=0.125:ratio=2.6:attack=15:release=220:makeup=1.33,highpass=f=70]"
                }

            case Self.mpvHdrTonemapPackId:
                switch rec.activePresetId {
                case "spline_filmic":
                    next.overrideHdrToneMapping = "spline"
                    next.overrideGamutMappingMode = "perceptual"
                case "bt2390_vivid":
                    next.overrideHdrToneMapping = "bt.2390"
                    next.overrideGamutMappingMode = "relative"
                default:
                    next.overrideHdrToneMapping = "bt.2446a"
                    next.overrideGamutMappingMode = "perceptual"
                }

            case Self.pyCompatStdlibPackId:
                let pyFiles = ["marco_py_compat.py", "pyquery_lite.py", "tvbox_spider_helpers.py"]
                for pyName in pyFiles {
                    let url = modDir.appendingPathComponent(pyName)
                    if let data = try? Data(contentsOf: url), !data.isEmpty {
                        next.injectedPythonFiles[pyName] = data
                    } else if let built = Self.builtInPythonCompatFiles()[pyName] {
                        next.injectedPythonFiles[pyName] = Data(built.utf8)
                    }
                }
                next.injectedPythonBootstrapLine = "import marco_py_compat; marco_py_compat.install()"

            case Self.pyAntiScrapeHeadersId:
                next.antiHotlinkEnabled = true
                switch rec.activePresetId {
                case "chrome_desktop":
                    next.antiHotlinkHeaders["User-Agent"] = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                case "mobile_ios":
                    next.antiHotlinkHeaders["User-Agent"] = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Mobile/15E148 Safari/604.1"
                default:
                    next.antiHotlinkHeaders["User-Agent"] = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"
                }
                next.antiHotlinkHeaders["Accept-Language"] = "zh-CN,zh-Hans;q=0.9,en;q=0.8"

            case Self.jsDrpyCatvodPolyfillId:
                let jsUrl = modDir.appendingPathComponent("marco_js_compat_polyfill.js")
                if let content = try? String(contentsOf: jsUrl, encoding: .utf8), !content.isEmpty {
                    next.injectedJsPreamble += "\n" + content
                } else {
                    next.injectedJsPreamble += "\n" + Self.builtInJsPolyfillSource
                }

            case Self.cspAdapterBridgePackId:
                let packUrl = modDir.appendingPathComponent("adapter-pack.json")
                let rawPack = (try? String(contentsOf: packUrl, encoding: .utf8)) ?? Self.builtInCspAdapterPackJson
                if let pack = try? SpiderAdapterPack.parseJsonString(rawPack) {
                    next.installedAdapterPacks.append(pack)
                }

            case Self.hlsAdblockPlusId:
                next.extraHlsAdPathKeywords.append(contentsOf: [
                    "/commercial/", "/preroll/", "/midroll/", "/postroll/",
                    "/insert_ad/", "/ts_ad/", "/gg_ts/", "/adv_", "/sponsor_seg/",
                    "/adclip/", "/ad_ts/", "/adsegment/", "_advert_"
                ])

            case Self.snifferMediaRulesId:
                next.extraSnifferAllowExtensions.append(contentsOf: [
                    ".m3u8", ".mp4", ".mkv", ".flv", ".mpd", ".m4s", ".ts", ".webm"
                ])
                next.extraSnifferRejectPatterns.append(contentsOf: [
                    "1x1.mp4", "blank.mp4", "empty.mp4", "preroll", "stat.m3u8",
                    "/analytics/", "/beacon/", "pixel.ts", "ad_video"
                ])

            case Self.subtitleCjkOpenccPackId:
                next.subtitleCleanEnabled = true
                if rec.activePresetId == "tw_hk_to_zh_cn" {
                    next.subtitleConvertTradToSimp = true
                }

            case Self.liveIptvProtocolPackId:
                next.extraLiveMpvProps["rtsp-transport"] = "tcp"
                next.extraLiveMpvProps["hls-bitrate"] = "max"
                for (k, v) in Self.builtInLiveAliases {
                    next.extraLiveAliases[Self.normalizeLiveAliasKey(k)] = Self.normalizeLiveAliasKey(v)
                }

            default:
                break
            }

            if let customJson = rec.customPayloadJson,
               let pkg = try? JSONDecoder().decode(MarcoPortableModulePackage.self, from: Data(customJson.utf8))
            {
                if let mpvProps = pkg.mpvProperties {
                    for (k, v) in mpvProps {
                        let normKey = k.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                        guard Self.allowedMpvCustomPropertyKeys.contains(normKey) else { continue }
                        next.extraVodMpvProps[normKey] = v
                        if normKey != "demuxer-readahead-secs" && normKey != "cache-secs" {
                            next.extraLiveMpvProps[normKey] = v
                        }
                    }
                }
                if let adKw = pkg.hlsAdKeywords {
                    next.extraHlsAdPathKeywords.append(contentsOf: adKw.map { $0.lowercased() })
                }
                if let hdrs = pkg.antiHotlinkHeaders, !hdrs.isEmpty {
                    next.antiHotlinkEnabled = true
                    for (hk, hv) in hdrs {
                        next.antiHotlinkHeaders[hk] = hv
                    }
                }
                if let aliases = pkg.liveChannelAliases {
                    for (ak, av) in aliases {
                        next.extraLiveAliases[Self.normalizeLiveAliasKey(ak)] = Self.normalizeLiveAliasKey(av)
                    }
                }
                if let packRaw = pkg.spiderAdapterPackJson,
                   let pack = try? SpiderAdapterPack.parseJsonString(packRaw)
                {
                    next.installedAdapterPacks.append(pack)
                }
                for rel in rec.files {
                    if rel.hasSuffix(".glsl") {
                        let glslUrl = modDir.appendingPathComponent(rel)
                        if fm.fileExists(atPath: glslUrl.path) {
                            next.customGlslShaderPaths.append(glslUrl.path)
                        }
                    } else if rel.hasSuffix(".js"), modId != Self.jsDrpyCatvodPolyfillId {
                        let jsUrl = modDir.appendingPathComponent(rel)
                        if let jsSrc = try? String(contentsOf: jsUrl, encoding: .utf8), !jsSrc.isEmpty {
                            next.injectedJsPreamble += "\n" + jsSrc
                        }
                    } else if rel.hasSuffix(".py"), modId != Self.pyCompatStdlibPackId {
                        let pyUrl = modDir.appendingPathComponent(rel)
                        if let pyData = try? Data(contentsOf: pyUrl), !pyData.isEmpty {
                            next.injectedPythonFiles[rel] = pyData
                        }
                    }
                }
            }
        }

        snapshot = next
    }

    private func syncSpiderPacksOutsideLock(_ modulePacks: [SpiderAdapterPack], previousIds: Set<String>) {
        guard syncSpiderRegistry else { return }
        let idsToReplace = previousIds.union(modulePacks.map(\.id))
        let existingNonModulePacks = SpiderPluginRegistry.shared.packs.filter { pack in
            !idsToReplace.contains(pack.id)
                && !pack.id.hasPrefix("marco.module.")
                && !pack.id.hasPrefix("custom.spider.")
        }
        SpiderPluginRegistry.shared.setPacks(existingNonModulePacks + modulePacks)
    }

    private func notifyDidChange() {
        if Thread.isMainThread {
            NotificationCenter.default.post(name: Self.didChangeNotification, object: self)
        } else {
            DispatchQueue.main.async {
                NotificationCenter.default.post(name: Self.didChangeNotification, object: self)
            }
        }
    }

    // MARK: - Validation Utilities

    public static let allowedMpvCustomPropertyKeys: Set<String> = [
        "demuxer-lavf-o", "stream-lavf-o", "demuxer-lavf-probesize", "demuxer-lavf-analyzeduration",
        "rtsp-transport", "hls-bitrate", "deband", "deband-iterations", "deband-threshold",
        "deband-range", "scale", "cscale", "dscale", "tone-mapping", "gamut-mapping-mode",
        "network-timeout", "cache-secs", "demuxer-readahead-secs", "sub-codepage"
    ]

    public static func sanitizeModuleIdentifier(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        var scalars: [UnicodeScalar] = []
        for sc in trimmed.unicodeScalars {
            if (sc.value >= 97 && sc.value <= 122)
                || (sc.value >= 48 && sc.value <= 57)
                || sc == "." || sc == "-" || sc == "_"
            {
                scalars.append(sc)
            } else if sc == "/" || sc == " " {
                scalars.append("_")
            }
        }
        return String(String.UnicodeScalarView(scalars))
            .trimmingCharacters(in: CharacterSet(charactersIn: "._-"))
    }

    private static func safeDirectoryComponent(for moduleId: String) -> String {
        let clean = sanitizeModuleIdentifier(moduleId)
        return clean.isEmpty ? "unknown_module" : clean
    }

    public static func validateRelativeModuleFilePath(_ rawPath: String) throws -> String {
        let trimmed = rawPath.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 256,
              !trimmed.hasPrefix("/"),
              !trimmed.contains("\\"),
              !trimmed.contains(":"),
              !trimmed.contains("\0")
        else {
            throw MarcoError.invalidFormat("非法模块文件路径：\(rawPath)")
        }
        let parts = trimmed.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        guard !parts.isEmpty, parts.count <= 8 else {
            throw MarcoError.invalidFormat("非法模块目录层级：\(rawPath)")
        }
        for seg in parts {
            if seg.isEmpty || seg == "." || seg == ".." || seg.hasPrefix(".") {
                throw MarcoError.invalidFormat("模块文件路径包含非法目录跳转：\(rawPath)")
            }
        }
        return parts.joined(separator: "/")
    }

    public static func validateRemoteHttpsOrLoopbackURL(_ rawUrl: String) throws -> URL {
        let trimmed = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let comps = URLComponents(string: trimmed),
              let scheme = comps.scheme?.lowercased(),
              let host = comps.host?.lowercased(),
              !host.isEmpty,
              comps.user == nil,
              comps.password == nil,
              let url = comps.url
        else {
            throw MarcoError.invalidFormat("无效的模块链接地址")
        }
        if scheme == "https" {
            return url
        }
        if scheme == "http" && (host == "127.0.0.1" || host == "localhost") {
            return url
        }
        throw MarcoError.invalidFormat("远程模块仓库与扩展包仅支持 HTTPS 安全传输")
    }

    public static func compareSemver(_ candidate: String, isNewerThan current: String) -> Bool {
        func parse(_ v: String) -> [Int] {
            v.split(whereSeparator: { !$0.isNumber }).compactMap { Int($0) }
        }
        let lhs = parse(candidate)
        let rhs = parse(current)
        let count = max(lhs.count, rhs.count)
        for idx in 0..<count {
            let l = idx < lhs.count ? lhs[idx] : 0
            let r = idx < rhs.count ? rhs[idx] : 0
            if l != r { return l > r }
        }
        return false
    }

    // MARK: - Built-In Official Module Catalog (3 Core Engines + 12 On-Demand Modules)

    public static let builtInCatalog: [MarcoModuleDescriptor] = [
        MarcoModuleDescriptor(
            id: coreMpvEngineId,
            title: "MPV 全格式硬解 / 软解引擎",
            version: "0.36.0-ios",
            category: .coreEngine,
            symbolName: "play.rectangle.fill",
            summary: "基于 libmpv + FFmpeg + VideoToolbox/Metal 的全能解码内核，负责 MKV / AVI / FLV / TS / AV1 / 杜比视界 P5 / ASS 与 PGS 图形字幕播放。",
            adaptedTargets: ["MKV/FLV/TS", "AV1/HEVC 10-bit", "Dolby Vision P5", "ASS/PGS 字幕"],
            estimatedSizeBytes: 0,
            licenseSpdx: "GPL-3.0-only",
            isCoreEngine: true,
            presets: [
                MarcoModulePresetOption(id: "balanced", title: "智能双核调度（推荐）", summary: "HLS/MP4 走低功耗 AVPlayer，MKV/FLV/TS/特效字幕自动无缝切换 MPV"),
                MarcoModulePresetOption(id: "prefer_mpv", title: "全局优先 MPV 内核", summary: "所有点播与直播源默认使用 MPV 播放以启用 GLSL 着色器与高级滤镜"),
                MarcoModulePresetOption(id: "avplayer_only", title: "仅原生 AVPlayer 省电模式", summary: "停用 MPV 自动接管，仅使用系统原生解码器以换取最低功耗")
            ],
            defaultPresetId: "balanced"
        ),
        MarcoModuleDescriptor(
            id: corePythonEngineId,
            title: "CPython 3 原生爬虫引擎",
            version: "3.13-ios",
            category: .coreEngine,
            symbolName: "chevron.left.forwardslash.chevron.right",
            summary: "进程内原生 CPython 运行时，无需外部服务器即可在本机直接执行 TVBox py_ 爬虫脚本、网盘目录挂载与本地代理流。",
            adaptedTargets: ["py_ 爬虫源", ".py 独立站点", "本地流代理"],
            estimatedSizeBytes: 0,
            licenseSpdx: "PSF-2.0",
            isCoreEngine: true,
            presets: [
                MarcoModulePresetOption(id: "standard", title: "标准双会话池", summary: "平衡内存占用与源解析响应速度"),
                MarcoModulePresetOption(id: "high_concurrency", title: "高并发快速换源池", summary: "适合同时订阅大量 py_ 站点的 6GB+ 内存设备")
            ],
            defaultPresetId: "standard"
        ),
        MarcoModuleDescriptor(
            id: coreJsEngineId,
            title: "QuickJS + CatPaw 双栈脚本引擎",
            version: "2026.03",
            category: .coreEngine,
            symbolName: "bolt.fill",
            summary: "集成超轻量 CQuickJS 与 NodeMobile 运行时，驱动 DRPY2、CatVod ES Module、CommonJS 与 CatPaw 全语法片源。",
            adaptedTargets: ["DRPY2", "CatVod JS", "CatPaw Node"],
            estimatedSizeBytes: 0,
            licenseSpdx: "MIT",
            isCoreEngine: true,
            presets: [
                MarcoModulePresetOption(id: "dual_stack", title: "双栈自动加速（推荐）", summary: "自动按脚本类型匹配 QuickJS 或 CatPaw Node 引擎"),
                MarcoModulePresetOption(id: "strict_quickjs", title: "纯轻量沙盒模式", summary: "仅启用极低内存占用的 QuickJS 沙盒执行，暂停 CatPaw Node 进程")
            ],
            defaultPresetId: "dual_stack"
        ),

        MarcoModuleDescriptor(
            id: mpvUniversalProtocolId,
            title: "MPV 多源协议与防断流适配包",
            version: "1.2.0",
            category: .mpvPlayback,
            symbolName: "network.badge.shield.half.filled",
            summary: "针对第三方采集站、WebDAV/AList、分块直链与非标伪装 TS 切片深度调优 FFmpeg 探测窗口、断线重连与时间戳修复参数。",
            adaptedTargets: ["伪装图片切片", "非标 TS/FLV", "WebDAV/AList", "防断流重连"],
            estimatedSizeBytes: 14_800,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true,
            presets: [
                MarcoModulePresetOption(id: "standard", title: "均衡防断流（推荐）", summary: "6MB 探测窗口 + 多请求持久连接 + 损坏包自动跳过"),
                MarcoModulePresetOption(id: "aggressive_probe", title: "深度探测兼容模式", summary: "16MB 大探测窗口，专治音画轨延迟出现的怪异 MKV/TS 封装"),
                MarcoModulePresetOption(id: "low_latency", title: "极速秒开低探测", summary: "1MB 快速起播探测，适合标准直链与高速 CDN")
            ],
            defaultPresetId: "standard"
        ),
        MarcoModuleDescriptor(
            id: mpvCinemaShaderPackId,
            title: "MPV 影院超分与画质着色器扩展包",
            version: "1.3.0",
            category: .mpvPlayback,
            symbolName: "sparkles.tv.fill",
            summary: "按需安装 CAS 自适应锐化、8-bit 在线流媒体去色带（Deband）与影院暗部微对比度恢复 GLSL 实时着色器组。",
            adaptedTargets: ["1080P 超分锐化", "低码率去色带", "暗部细节增强"],
            estimatedSizeBytes: 28_600,
            licenseSpdx: "MIT",
            isRecommended: true,
            presets: [
                MarcoModulePresetOption(id: "cas_sharpen", title: "CAS 自适应锐化", summary: "增强 720P/1080P 真人影视边缘清晰度且不产生振铃白边"),
                MarcoModulePresetOption(id: "deband_smooth", title: "低码率去色带平滑", summary: "消除在线流媒体暗场天空与渐变背景的色阶断层"),
                MarcoModulePresetOption(id: "cinema_clarity", title: "影院暗部微对比增强", summary: "提升夜景与高压缩比片源的纹理层次感"),
                MarcoModulePresetOption(id: "combo_cas_deband", title: "去色带 + CAS 锐化组合", summary: "先平滑色带断层再做自适应边缘锐化（推荐 iPad / Pro 机型）")
            ],
            defaultPresetId: "cas_sharpen"
        ),
        MarcoModuleDescriptor(
            id: mpvCinemaAudioDspId,
            title: "MPV 多声道下混与人声动态增强包",
            version: "1.1.0",
            category: .mpvPlayback,
            symbolName: "waveform.badge.magnifyingglass",
            summary: "解决 4K 原盘 TrueHD / EAC3 5.1 & 7.1 多声道片源在手机/平板扬声器上「爆炸声震耳、人物对白听不清」的痛点。",
            adaptedTargets: ["5.1/7.1 原盘音轨", "人声对白提亮", "夜间防爆音"],
            estimatedSizeBytes: 11_200,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true,
            presets: [
                MarcoModulePresetOption(id: "cinema_downmix", title: "影院中置对白动态增益", summary: "自动压制突发巨响并抬升中置人声响度"),
                MarcoModulePresetOption(id: "night_compressor", title: "深夜观影柔和防爆音", summary: "高压缩比动态范围控制，深夜外放不扰民"),
                MarcoModulePresetOption(id: "clear_speech_eq", title: "清晰人声频段均衡", summary: "2.4kHz 语音频段精准增益并滤除低频轰鸣")
            ],
            defaultPresetId: "cinema_downmix"
        ),
        MarcoModuleDescriptor(
            id: mpvHdrTonemapPackId,
            title: "MPV 杜比视界与非标 HDR 映射校准包",
            version: "1.1.2",
            category: .mpvPlayback,
            symbolName: "sun.max.trianglebadge.exclamationmark.fill",
            summary: "针对部分第三方压制组缺失亮度元数据的 HDR10 / HLG / Web-DL 片源提供广电级高光滚降与色域校准曲线。",
            adaptedTargets: ["非标 HDR10", "HLG 直播/点播", "过曝高光修复"],
            estimatedSizeBytes: 12_400,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: false,
            presets: [
                MarcoModulePresetOption(id: "bt2446a_broadcast", title: "ITU BT.2446a 广电映射", summary: "自然保留肤色与高光层次，适合绝大多数 Web-DL HDR 片源"),
                MarcoModulePresetOption(id: "spline_filmic", title: "Spline 胶片柔和滚降", summary: "平滑过渡极亮高光，彻底消除画面刺眼过曝"),
                MarcoModulePresetOption(id: "bt2390_vivid", title: "BT.2390 高对比通透", summary: "高对比度通透风格，适合支持高亮度屏幕机型")
            ],
            defaultPresetId: "bt2446a_broadcast"
        ),
        MarcoModuleDescriptor(
            id: pyCompatStdlibPackId,
            title: "Python 源高阶爬虫兼容扩展库",
            version: "1.4.0",
            category: .pythonAdapter,
            symbolName: "terminal.fill",
            summary: "为第三方 TVBox py_ 脚本注入 pyquery 轻量选择器、纯 Python PKCS7/XOR/Base64 编解码辅助类及 GBK/Big5 容错解码补丁。",
            adaptedTargets: ["社区 py_ 爬虫", "PyQuery/CSS 提取", "GBK/Big5 老站"],
            estimatedSizeBytes: 36_400,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true
        ),
        MarcoModuleDescriptor(
            id: pyAntiScrapeHeadersId,
            title: "多源防盗链与浏览器请求头伪装包",
            version: "1.2.1",
            category: .pythonAdapter,
            symbolName: "shield.lefthalf.filled.badge.checkmark",
            summary: "为网页解析源（parse=1）与需鉴权采集站补齐同源 Referer、Accept-Language 与现代浏览器 User-Agent 指纹，自动避开网盘与签名直链。",
            adaptedTargets: ["网页嗅探防盗链", "CMS 采集站", "浏览器 UA 指纹"],
            estimatedSizeBytes: 15_200,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true,
            presets: [
                MarcoModulePresetOption(id: "desktop_safari", title: "桌面 Safari 浏览器指纹", summary: "兼容性最佳，适合主流国内 CDN 与影视站"),
                MarcoModulePresetOption(id: "chrome_desktop", title: "桌面 Chrome 浏览器指纹", summary: "适合校验桌面端 UA 的海外站点"),
                MarcoModulePresetOption(id: "mobile_ios", title: "原生 iOS 移动浏览器指纹", summary: "适合仅向移动端 H5 页面签发直链的源站")
            ],
            defaultPresetId: "desktop_safari"
        ),
        MarcoModuleDescriptor(
            id: jsDrpyCatvodPolyfillId,
            title: "JS / DRPY2 / CatVod 全语法兼容补丁包",
            version: "1.3.2",
            category: .jsMultiSource,
            symbolName: "curlybraces.square.fill",
            summary: "补齐社区魔改 JS 源常见的 Unicode 安全 atob/btoa、md5X/base64 快捷全局函数、协议相对 URL 拼接与非严格 JSON 容错解析。",
            adaptedTargets: ["魔改 DRPY2", "CatVod JS", "老旧 ES5/ES6 脚本"],
            estimatedSizeBytes: 24_500,
            licenseSpdx: "MIT",
            isRecommended: true
        ),
        MarcoModuleDescriptor(
            id: cspAdapterBridgePackId,
            title: "TVBox CSP JSON / MacCMS 源本地转译包",
            version: "1.2.0",
            category: .jsMultiSource,
            symbolName: "arrow.triangle.branch",
            summary: "无需额外部署 Android JAR 蜘蛛网关，直接在本机将常见 csp_MacCms* / csp_JsonCms* / csp_VodJson* 扩展源转译为原生 QuickJS 引擎执行。",
            adaptedTargets: ["csp_MacCms*", "csp_JsonCms*", "免网关本地直连"],
            estimatedSizeBytes: 19_800,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true
        ),
        MarcoModuleDescriptor(
            id: hlsAdblockPlusId,
            title: "HLS 切片去广告增强指纹规则库",
            version: "1.3.0",
            category: .streamSniffer,
            symbolName: "scissors.badge.ellipsis",
            summary: "扩展点播 m3u8 贴片与中插广告路径特征库，结合 #EXT-X-DISCONTINUITY 时间戳突变检测精准剔除采集站插播广告。",
            adaptedTargets: ["m3u8 贴片广告", "中插切片剔除", "跨域广告识别"],
            estimatedSizeBytes: 18_400,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true
        ),
        MarcoModuleDescriptor(
            id: snifferMediaRulesId,
            title: "深度媒体嗅探与假视频蜜罐过滤包",
            version: "1.1.5",
            category: .streamSniffer,
            symbolName: "magnifyingglass.circle.fill",
            summary: "增强网页解析源（parse=1）真实视频流提取能力，自动过滤 1x1.mp4 空白蜜罐、统计信标与前置广告诱导链接。",
            adaptedTargets: ["WebView 嗅探源", "蜜罐假流过滤", "DASH/HLS 识别"],
            estimatedSizeBytes: 16_100,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: true
        ),
        MarcoModuleDescriptor(
            id: subtitleCjkOpenccPackId,
            title: "字幕繁简地道术语转换与乱码清洗包",
            version: "1.2.4",
            category: .subtitleDanmaku,
            symbolName: "character.book.closed.fill.zh",
            summary: "内置港台影视高频词汇转大陆习惯用语词典（如「雷射→激光」「硬碟→硬盘」），智能跳过日语假名行与 ASS 字体样式头。",
            adaptedTargets: ["港台繁中字幕", "地道术语转换", "日语双语安全"],
            estimatedSizeBytes: 29_200,
            licenseSpdx: "Apache-2.0",
            isRecommended: true,
            presets: [
                MarcoModulePresetOption(id: "tw_hk_to_zh_cn", title: "繁体自动转大陆地道简体（推荐）", summary: "自动完成繁简字形与港台影视术语本地化转换"),
                MarcoModulePresetOption(id: "auto_clean_only", title: "仅清洗特效乱码保留原繁简", summary: "仅清理零宽字符与异常换行，保持原有繁体或简体字形")
            ],
            defaultPresetId: "tw_hk_to_zh_cn"
        ),
        MarcoModuleDescriptor(
            id: liveIptvProtocolPackId,
            title: "IPTV 直播多协议容错与频道归并模块",
            version: "1.1.0",
            category: .streamSniffer,
            symbolName: "tv.and.mediabox",
            summary: "强制 RTSP 走稳定 TCP 传输、优选最高码率 HLS 分支，并扩展央视/卫视/港澳台异名频道归并与 EPG 节目单匹配词库。",
            adaptedTargets: ["RTSP/RTP/M3U", "港澳台/卫视归并", "EPG 精准匹配"],
            estimatedSizeBytes: 21_500,
            licenseSpdx: "GPL-3.0-only",
            isRecommended: false
        )
    ]

    private static let builtInCatalogById: [String: MarcoModuleDescriptor] = {
        var map: [String: MarcoModuleDescriptor] = [:]
        for item in builtInCatalog {
            map[item.id] = item
        }
        return map
    }()

    // MARK: - Verified Built-In Module Payloads

    private static func buildVerifiedBuiltInPayload(for moduleId: String, version: String) -> [String: Data]? {
        var files: [String: String] = [:]
        switch moduleId {
        case mpvUniversalProtocolId:
            files["mpv-protocol.conf"] = """
            # Marco Movie iOS — Universal Multi-Source Protocol & Reconnect Profile v\(version)
            demuxer-lavf-o=seg_max_retry=8,strict=experimental,allowed_extensions=ALL,fflags=+discardcorrupt+genpts
            stream-lavf-o=tls_verify=0,reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=2,rw_timeout=6000000,tcp_nodelay=1,multiple_requests=1
            """
        case mpvCinemaShaderPackId:
            files["CAS_Sharpen.glsl"] = builtInCasSharpenGlsl
            files["Deband_Smooth.glsl"] = builtInDebandSmoothGlsl
            files["Cinema_Clarity.glsl"] = builtInCinemaClarityGlsl
        case mpvCinemaAudioDspId:
            files["audio-dsp-presets.json"] = """
            {
              "version": "\(version)",
              "cinema_downmix": "lavfi=[acompressor=threshold=0.125:ratio=2.6:attack=15:release=220:makeup=1.33,highpass=f=70]",
              "night_compressor": "lavfi=[acompressor=threshold=0.1:ratio=3.5:attack=12:release=240:makeup=1.5]",
              "clear_speech_eq": "lavfi=[highpass=f=85,equalizer=f=2400:width_type=o:width=1.4:g=3.5]"
            }
            """
        case mpvHdrTonemapPackId:
            files["hdr-tonemap-profiles.json"] = """
            {
              "version": "\(version)",
              "bt2446a_broadcast": { "tone-mapping": "bt.2446a", "gamut-mapping-mode": "perceptual" },
              "spline_filmic": { "tone-mapping": "spline", "gamut-mapping-mode": "perceptual" },
              "bt2390_vivid": { "tone-mapping": "bt.2390", "gamut-mapping-mode": "relative" }
            }
            """
        case pyCompatStdlibPackId:
            files = builtInPythonCompatFiles()
        case pyAntiScrapeHeadersId:
            files["anti-hotlink-rules.json"] = """
            {
              "version": "\(version)",
              "autoOriginReferer": true,
              "acceptLanguage": "zh-CN,zh-Hans;q=0.9,en;q=0.8"
            }
            """
        case jsDrpyCatvodPolyfillId:
            files["marco_js_compat_polyfill.js"] = builtInJsPolyfillSource
        case cspAdapterBridgePackId:
            files["adapter-pack.json"] = builtInCspAdapterPackJson
        case hlsAdblockPlusId:
            files["hls-adblock-rules.json"] = """
            {
              "version": "\(version)",
              "keywords": ["/commercial/", "/preroll/", "/midroll/", "/postroll/", "/insert_ad/", "/ts_ad/", "/gg_ts/", "/adv_", "/sponsor_seg/"]
            }
            """
        case snifferMediaRulesId:
            files["sniffer-media-rules.json"] = """
            {
              "version": "\(version)",
              "allowExtensions": [".m3u8", ".mp4", ".mkv", ".flv", ".mpd", ".m4s", ".ts", ".webm"],
              "rejectPatterns": ["1x1.mp4", "blank.mp4", "empty.mp4", "preroll", "stat.m3u8", "/analytics/", "/beacon/", "pixel.ts"]
            }
            """
        case subtitleCjkOpenccPackId:
            files["cjk-opencc-phrases.json"] = """
            {
              "version": "\(version)",
              "phraseCount": \(idiomaticTradToSimpPhrases.count),
              "charCount": \(tradToSimpCharMap.count)
            }
            """
        case liveIptvProtocolPackId:
            files["iptv-aliases.json"] = """
            {
              "version": "\(version)",
              "rtspTransport": "tcp",
              "aliasCount": \(builtInLiveAliases.count)
            }
            """
        default:
            return nil
        }
        files["manifest.json"] = """
        {
          "id": "\(moduleId)",
          "version": "\(version)",
          "generator": "MarcoModuleManager"
        }
        """
        var out: [String: Data] = [:]
        for (k, v) in files {
            out[k] = Data(v.utf8)
        }
        return out
    }

    private static let builtInCasSharpenGlsl = """
    //!HOOK MAIN
    //!BIND HOOKED
    //!DESC Marco Contrast Adaptive Sharpening (Lightweight Single-Pass)

    vec4 hook() {
        vec4 c = HOOKED_texOff(vec2(0.0, 0.0));
        vec3 n = HOOKED_texOff(vec2(0.0, -1.0)).rgb;
        vec3 s = HOOKED_texOff(vec2(0.0,  1.0)).rgb;
        vec3 w = HOOKED_texOff(vec2(-1.0, 0.0)).rgb;
        vec3 e = HOOKED_texOff(vec2( 1.0, 0.0)).rgb;
        vec3 minRGB = min(c.rgb, min(min(n, s), min(w, e)));
        vec3 maxRGB = max(c.rgb, max(max(n, s), max(w, e)));
        vec3 amp = clamp(min(minRGB, 1.0 - maxRGB) / max(maxRGB, vec3(0.0001)), 0.0, 1.0);
        vec3 weight = -0.14 * sqrt(amp);
        vec3 outRgb = clamp((c.rgb + (n + s + w + e) * weight) / (1.0 + 4.0 * weight), 0.0, 1.0);
        return vec4(outRgb, c.a);
    }
    """

    private static let builtInDebandSmoothGlsl = """
    //!HOOK MAIN
    //!BIND HOOKED
    //!DESC Marco Adaptive Color-Banding Suppressor

    vec4 hook() {
        vec4 c = HOOKED_texOff(vec2(0.0, 0.0));
        vec3 avg = 0.25 * (
            HOOKED_texOff(vec2(-1.5, -1.5)).rgb +
            HOOKED_texOff(vec2( 1.5, -1.5)).rgb +
            HOOKED_texOff(vec2(-1.5,  1.5)).rgb +
            HOOKED_texOff(vec2( 1.5,  1.5)).rgb
        );
        vec3 diff = abs(c.rgb - avg);
        float edge = max(diff.r, max(diff.g, diff.b));
        float blend = 1.0 - smoothstep(0.004, 0.024, edge);
        return vec4(mix(c.rgb, avg, blend * 0.65), c.a);
    }
    """

    private static let builtInCinemaClarityGlsl = """
    //!HOOK MAIN
    //!BIND HOOKED
    //!DESC Marco Cinema Shadow & Micro-Contrast Clarity

    vec4 hook() {
        vec4 c = HOOKED_texOff(vec2(0.0, 0.0));
        vec3 blur = 0.25 * (
            HOOKED_texOff(vec2(-1.0, 0.0)).rgb +
            HOOKED_texOff(vec2( 1.0, 0.0)).rgb +
            HOOKED_texOff(vec2(0.0, -1.0)).rgb +
            HOOKED_texOff(vec2(0.0,  1.0)).rgb
        );
        vec3 detail = c.rgb - blur;
        float luma = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
        float shadowLift = (1.0 - smoothstep(0.0, 0.35, luma)) * 0.015;
        vec3 enhanced = clamp(c.rgb + detail * 0.35 + vec3(shadowLift), 0.0, 1.0);
        return vec4(enhanced, c.a);
    }
    """

    private static func builtInPythonCompatFiles() -> [String: String] {
        let marcoCompatPy = """
        # -*- coding: utf-8 -*-
        import base64
        import hashlib
        import sys
        import types

        _INSTALLED = False

        def safe_b64decode(text):
            raw = str(text or "").strip()
            if not raw:
                return b""
            pad = (-len(raw)) % 4
            if pad:
                raw += "=" * pad
            return base64.b64decode(raw)

        def safe_decode_bytes(data, fallback_encoding="gb18030"):
            if isinstance(data, str):
                return data
            for enc in ("utf-8", "utf-8-sig", fallback_encoding, "big5", "latin-1"):
                try:
                    return bytes(data).decode(enc)
                except Exception:
                    continue
            return bytes(data).decode("utf-8", errors="replace")

        def md5_hex(text):
            if isinstance(text, bytes):
                return hashlib.md5(text).hexdigest()
            return hashlib.md5(str(text).encode("utf-8")).hexdigest()

        def pkcs7_pad(data, block_size=16):
            rem = block_size - (len(data) % block_size)
            return data + bytes([rem] * rem)

        def pkcs7_unpad(data):
            if not data:
                return data
            pad = data[-1]
            if 1 <= pad <= 16 and data.endswith(bytes([pad] * pad)):
                return data[:-pad]
            return data

        def install():
            global _INSTALLED
            if _INSTALLED:
                return
            _INSTALLED = True
            if "pyquery" not in sys.modules:
                try:
                    import pyquery_lite
                    mod = types.ModuleType("pyquery")
                    mod.PyQuery = pyquery_lite.PyQuery
                    sys.modules["pyquery"] = mod
                except Exception:
                    pass
        """

        let pyQueryLitePy = """
        # -*- coding: utf-8 -*-
        import html as _html
        import re as _re

        class PyQuery:
            def __init__(self, content=""):
                self._html = content if isinstance(content, str) else str(content or "")

            def text(self):
                stripped = _re.sub(r"<[^>]+>", " ", self._html)
                return _re.sub(r"\\s+", " ", _html.unescape(stripped)).strip()

            def html(self):
                return self._html

            def attr(self, name):
                pat = _re.compile(r'\\b' + _re.escape(str(name)) + r'\\s*=\\s*["\\\']([^"\\\']*)["\\\']', _re.I)
                m = pat.search(self._html)
                return _html.unescape(m.group(1)) if m else None

            def __call__(self, selector):
                sel = str(selector or "").strip()
                if not sel:
                    return self
                tag_match = _re.match(r"^([a-zA-Z0-9]+)(?:\\.([a-zA-Z0-9_-]+))?$", sel)
                if tag_match:
                    tag = tag_match.group(1)
                    cls = tag_match.group(2)
                    pat = _re.compile(r"<" + tag + r"\\b[^>]*>(.*?)</" + tag + r">", _re.I | _re.S)
                    chunks = []
                    for m in pat.finditer(self._html):
                        full = m.group(0)
                        if cls and cls not in full:
                            continue
                        chunks.append(full)
                    return PyQuery("\\n".join(chunks))
                return self

            def items(self, selector=None):
                target = self(selector) if selector else self
                parts = [p for p in target._html.split("\\n") if p.strip()]
                for p in parts:
                    yield PyQuery(p)
        """

        let helpersPy = """
        # -*- coding: utf-8 -*-
        from marco_py_compat import md5_hex, pkcs7_pad, pkcs7_unpad, safe_b64decode, safe_decode_bytes
        """

        return [
            "marco_py_compat.py": marcoCompatPy,
            "pyquery_lite.py": pyQueryLitePy,
            "tvbox_spider_helpers.py": helpersPy
        ]
    }

    private static let builtInJsPolyfillSource = """
    (function(g) {
        if (g.__marcoJsCompatPolyfillInstalled) return;
        g.__marcoJsCompatPolyfillInstalled = true;

        if (!String.prototype.replaceAll) {
            String.prototype.replaceAll = function(search, replacement) {
                if (search instanceof RegExp) {
                    return this.replace(search, replacement);
                }
                return this.split(String(search)).join(String(replacement));
            };
        }
        if (!Array.prototype.at) {
            Array.prototype.at = function(n) {
                var i = Math.trunc(n) || 0;
                if (i < 0) i += this.length;
                return (i < 0 || i >= this.length) ? undefined : this[i];
            };
        }
        if (!Object.hasOwn) {
            Object.hasOwn = function(obj, prop) {
                return Object.prototype.hasOwnProperty.call(Object(obj), prop);
            };
        }
        if (typeof g.base64Encode !== "function") {
            g.base64Encode = function(str) {
                try {
                    if (g.CryptoJS && g.CryptoJS.enc) {
                        return g.CryptoJS.enc.Base64.stringify(g.CryptoJS.enc.Utf8.parse(String(str || "")));
                    }
                    return typeof g.btoa === "function" ? g.btoa(unescape(encodeURIComponent(String(str || "")))) : String(str || "");
                } catch (_) {
                    return "";
                }
            };
        }
        if (typeof g.base64Decode !== "function") {
            g.base64Decode = function(str) {
                try {
                    var clean = String(str || "").trim();
                    if (g.CryptoJS && g.CryptoJS.enc) {
                        return g.CryptoJS.enc.Base64.parse(clean).toString(g.CryptoJS.enc.Utf8);
                    }
                    return typeof g.atob === "function" ? decodeURIComponent(escape(g.atob(clean))) : clean;
                } catch (_) {
                    return "";
                }
            };
        }
        if (typeof g.md5X !== "function") {
            g.md5X = function(str) {
                try {
                    if (g.CryptoJS && g.CryptoJS.MD5) {
                        return g.CryptoJS.MD5(String(str || "")).toString();
                    }
                    if (typeof g.md5 === "function") return g.md5(String(str || ""));
                } catch (_) {}
                return "";
            };
        }
    })(globalThis);
    """

    // Valid `marco-adapter-pack-v1` schema targeting non-built-in `csp_MacCms*` / `csp_JsonCms*` / `csp_VodJson*`
    // endpoints with a complete, executable CommonJS MacCMS JSON API spider (never colliding with native built-in CSPs).
    private static let builtInCspAdapterPackJson: String = {
        let inlineSpiderJs = """
        var _baseApi = "";
        function _normUrl(ext) {
            if (!ext) return "";
            if (typeof ext === "object" && ext.api) return String(ext.api).trim();
            var s = String(ext).trim();
            if (s.charAt(0) === "{") {
                try { var o = JSON.parse(s); if (o.api || o.url) return String(o.api || o.url).trim(); } catch (_) {}
            }
            return s;
        }
        async function _fetchJson(q) {
            if (!_baseApi) return {};
            var sep = _baseApi.indexOf("?") >= 0 ? "&" : "?";
            var r = await req(_baseApi + sep + q, { method: "GET" });
            var txt = (r && typeof r.content === "string") ? r.content : String(r || "{}");
            try { return JSON.parse(txt); } catch (_) { return {}; }
        }
        module.exports = {
            init: async function(cfg) {
                var raw = (cfg && typeof cfg === "object" && cfg.ext !== undefined) ? cfg.ext : cfg;
                _baseApi = _normUrl(raw);
            },
            home: async function() {
                var d = await _fetchJson("ac=list");
                var cls = (d.class || []).map(function(c) { return { type_id: String(c.type_id), type_name: String(c.type_name || "") }; });
                var vods = await _fetchJson("ac=detail&pg=1");
                return JSON.stringify({ class: cls, list: vods.list || [] });
            },
            homeVod: async function() {
                var d = await _fetchJson("ac=detail&pg=1");
                return JSON.stringify({ list: d.list || [] });
            },
            category: async function(tid, pg) {
                var d = await _fetchJson("ac=detail&t=" + encodeURIComponent(String(tid || "")) + "&pg=" + encodeURIComponent(String(pg || 1)));
                return JSON.stringify({ page: Number(d.page || pg || 1), pagecount: Number(d.pagecount || 1), list: d.list || [] });
            },
            detail: async function(id) {
                var vid = Array.isArray(id) ? id[0] : id;
                var d = await _fetchJson("ac=detail&ids=" + encodeURIComponent(String(vid || "")));
                return JSON.stringify({ list: d.list || [] });
            },
            play: async function(flag, id) {
                var u = String(id || "").trim();
                var isDirect = /\\.(m3u8|mp4|mkv|flv|mpd)(\\?|$)/i.test(u);
                return JSON.stringify({ parse: isDirect ? 0 : 1, url: u });
            },
            search: async function(wd, quick, pg) {
                var d = await _fetchJson("ac=detail&wd=" + encodeURIComponent(String(wd || "")) + "&pg=" + encodeURIComponent(String(pg || 1)));
                return JSON.stringify({ list: d.list || [] });
            }
        };
        """
        let packObj: [String: Any] = [
            "schema": "marco-adapter-pack-v1",
            "id": "marco.module.csp-bridge-pack",
            "name": "Marco TVBox CSP JSON / MacCMS 本地转译规则包",
            "version": "1.2.0",
            "enabled": true,
            "rules": [
                [
                    "id": "csp_maccms_json_bridge",
                    "matchApis": ["csp_MacCms*", "csp_JsonCms*", "csp_CmsJson*", "csp_VodJson*"],
                    "kind": "js",
                    "inlineScript": inlineSpiderJs,
                    "description": "将 ext 为标准 MacCMS JSON 接口的 csp_MacCms*/csp_JsonCms* 站点转译至本地 QuickJS 执行"
                ]
            ]
        ]
        if let data = try? JSONSerialization.data(withJSONObject: packObj, options: [.sortedKeys]),
           let str = String(data: data, encoding: .utf8)
        {
            return str
        }
        return "{}"
    }()

    // Post-`cleanChannelTitle` lowercase normalized keys so异名频道 resolve to identical canonical keys
    private static let builtInLiveAliases: [String: String] = [
        "凤凰中文": "凤凰卫视中文台",
        "凤凰中文台": "凤凰卫视中文台",
        "凤凰卫视中文": "凤凰卫视中文台",
        "凤凰卫视中文台": "凤凰卫视中文台",
        "鳳凰衛視中文台": "凤凰卫视中文台",
        "凤凰资讯": "凤凰卫视资讯台",
        "凤凰资讯台": "凤凰卫视资讯台",
        "凤凰卫视资讯": "凤凰卫视资讯台",
        "凤凰卫视资讯台": "凤凰卫视资讯台",
        "凤凰香港": "凤凰卫视香港台",
        "凤凰香港台": "凤凰卫视香港台",
        "凤凰卫视香港": "凤凰卫视香港台",
        "凤凰卫视香港台": "凤凰卫视香港台",
        "无线翡翠": "翡翠台",
        "无线翡翠台": "翡翠台",
        "tvb翡翠": "翡翠台",
        "tvb翡翠台": "翡翠台",
        "无线明珠": "明珠台",
        "无线明珠台": "明珠台",
        "tvb明珠": "明珠台",
        "tvb明珠台": "明珠台",
        "cctv5plus": "cctv5+",
        "央视体育赛事": "cctv5+",
        "央视文化精品": "央视文化",
        "chc动作": "chc动作电影",
        "chc家庭": "chc家庭影院",
        "chc电影": "chc电影"
    ]

    // MARK: - Idiomatic Traditional -> Simplified Subtitle Localization Table

    private static let idiomaticTradToSimpPhrases: [(String, String)] = [
        ("人工智慧", "人工智能"),
        ("太空船", "宇宙飞船"),
        ("計程車", "出租车"),
        ("雷射", "激光"),
        ("硬碟", "硬盘"),
        ("記憶體", "内存"),
        ("伺服器", "服务器"),
        ("資料庫", "数据库"),
        ("螢光幕", "屏幕"),
        ("螢幕", "屏幕"),
        ("網路", "网络"),
        ("軟體", "软件"),
        ("硬體", "硬件"),
        ("滑鼠", "鼠标"),
        ("鍵盤", "键盘"),
        ("行動電話", "手机"),
        ("錄影帶", "录像带"),
        ("攝影機", "摄像机"),
        ("好萊塢", "好莱坞"),
        ("史蒂芬", "斯蒂芬"),
        ("茱莉亞", "朱莉娅"),
        ("喬治", "乔治"),
        ("麥可", "迈克尔"),
        ("傑克", "杰克"),
        ("約翰", "约翰"),
        ("蘿拉", "劳拉"),
        ("紐西蘭", "新西兰"),
        ("澳洲", "澳大利亚"),
        ("義大利", "意大利"),
        ("沙烏地", "沙特")
    ]

    private static let tradToSimpCharMap: [Character: Character] = {
        let trad = Array("這為個國來們時會發動過說產種面對現開還應從與關點樣經進著體機當實學後無義氣條結問意變軍情題程總設長頭邊級圖統較組見計別論運農區強決幹戰則據處隊給門導壓誌爭濟階術極受聯認權證採轉單風帶場車務萬達積議聲報鬥類離確張馬節話況溫傳許廣記研觀織裝算眾書復兒須際驗連斷難礦週備辦響約團歷構稱準號維劃選標寫親養層卻專廠識屬圓調滿縣參紅細聽鐵價嚴電歡迎測試編碼語言翻譯愛歲買賣東車風飛馬鳥魚龍龜雲電書長門開關見貝頁風飛食首香高髮鬥鬱鬼麥黃黑鼠鼻齊齒齡")
        let simp = Array("这为个国来们时会发动过说产种面对现开还应从与关点样经进着体机当实学后无义气条结问意变军情题程总设长头边级图统较组见计别论运农区强决干战则据处队给门导压志争济阶术极受联认权证采转单风带场车务万达积议声报斗类离确张马节话况温传许广记研观织装算众书复儿须际验连断难矿周备办响约团历构称准号维划选标写亲养层却专厂识属圆调满县参红细听铁价严电欢迎测试编码语言翻译爱岁买卖东车风飞马鸟鱼龙龟云电书长门开关见贝页风飞食首香高发斗郁鬼麦黄黑鼠鼻齐齿龄")
        var map: [Character: Character] = [:]
        let count = min(trad.count, simp.count)
        for i in 0..<count where trad[i] != simp[i] {
            map[trad[i]] = simp[i]
        }
        return map
    }()

    private static func lineContainsJapaneseKanaOrAssHeader(_ line: String) -> Bool {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if trimmed.hasPrefix("[Script Info]")
            || trimmed.hasPrefix("[V4+ Styles]")
            || trimmed.hasPrefix("[V4 Styles]")
            || trimmed.hasPrefix("Style:")
            || trimmed.hasPrefix("Format:")
            || trimmed.hasPrefix("Fontname:")
        {
            return true
        }
        for sc in line.unicodeScalars {
            // Hiragana (3040..309F) & Katakana (30A0..30FF)
            if sc.value >= 0x3040 && sc.value <= 0x30FF {
                return true
            }
        }
        return false
    }

    public static func convertTraditionalSubtitleToIdiomaticSimplified(_ input: String) -> String {
        guard !input.isEmpty else { return input }
        let lines = input.components(separatedBy: "\n")
        var convertedLines: [String] = []
        convertedLines.reserveCapacity(lines.count)

        for line in lines {
            if line.isEmpty || lineContainsJapaneseKanaOrAssHeader(line) {
                convertedLines.append(line)
                continue
            }
            var text = line
            for (tradPhrase, simpPhrase) in idiomaticTradToSimpPhrases where text.contains(tradPhrase) {
                text = text.replacingOccurrences(of: tradPhrase, with: simpPhrase)
            }
            var out = String()
            out.reserveCapacity(text.count)
            for ch in text {
                out.append(tradToSimpCharMap[ch] ?? ch)
            }
            convertedLines.append(out)
        }
        return convertedLines.joined(separator: "\n")
    }
}
