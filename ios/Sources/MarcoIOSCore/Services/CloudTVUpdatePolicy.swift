// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(Security)
import Security
#endif

public struct CloudTVUpdateDevice: Equatable, Sendable {
    public let build: Int
    public let os: Int
    public let channel: String

    init?(build: String, os: Int, abi: String, channel: String) {
        guard let number = Int(build), String(number) == build, (1...2147483646).contains(number),
              (1...999).contains(os), abi == "arm64", ["stable", "preview"].contains(channel) else { return nil }
        self.build = number
        self.os = os
        self.channel = channel
    }

    public static func installed(bundle: Bundle = .main) -> Self? {
        #if arch(arm64)
        guard let build = bundle.object(forInfoDictionaryKey: "CFBundleVersion") as? String,
              let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String else { return nil }
        return Self(build: build, os: ProcessInfo.processInfo.operatingSystemVersion.majorVersion,
                    abi: "arm64", channel: version.contains("-") ? "preview" : "stable")
        #else
        return nil
        #endif
    }

    var path: String { "updates?build=\(build)&abi=arm64&os=\(os)&channel=\(channel)" }
}

enum CloudTVUpdateRoute: Equatable {
    case station, publicIndex, denied

    static func select(signedIn: Bool, kind: String?, deviceID: String?, previouslyJoined: Bool,
                       manual: Bool) -> Self {
        if signedIn {
            guard let kind, ["ios_phone", "ios_pad"].contains(kind),
                  let deviceID, !deviceID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return .denied }
            return .station
        }
        return manual && !previouslyJoined ? .publicIndex : .denied
    }
}

public struct CloudTVUpdate: Equatable, Sendable {
    public let repository: String
    public let version: String
    public let build: Int
    public let notes: String
    public let channel: String
    public let url: URL
    public let serial: Int
    public let expiresAt: Int

    public func isCurrent(at date: Date = Date()) -> Bool {
        date.timeIntervalSince1970 * 1000 < Double(expiresAt)
    }

    public func sameRelease(as other: Self) -> Bool {
        repository.lowercased() == other.repository.lowercased() &&
            version == other.version && build == other.build && channel == other.channel && url == other.url
    }
}

public enum CloudTVUpdateResult: Equatable, Sendable {
    case idle, checking, disabled, unsupported, empty, unavailable, incompatible, current, invalid, signedOut
    case available(CloudTVUpdate)

    public var release: CloudTVUpdate? {
        if case .available(let release) = self { return release }
        return nil
    }
}

/// Verify the original signed bytes before interpreting any release fields.
/// A device never follows a website-provided signing key, mirror, proxy or IPA URL.
enum CloudTVUpdatePolicy {
    static let repository = "hongdou9022/MarcoMovie"
    static let indexURL = "https://raw.githubusercontent.com/\(repository)/cloudtv/updates/index.json"
    private static let limit = 65_536
    private static let maxSafe = 9_007_199_254_740_991
    private typealias Object = [String: Any]

    private static func object(_ data: Data) -> Object? {
        guard !data.isEmpty, !data.contains(0), String(data: data, encoding: .utf8) != nil else { return nil }
        return try? JSONSerialization.jsonObject(with: data) as? Object
    }

    private static func exact(_ object: Object, _ names: String...) -> Bool {
        object.count == names.count && names.allSatisfy { object[$0] != nil }
    }

    private static func positive(_ value: Any?, max: Int = maxSafe) -> Int? {
        guard let n = value as? NSNumber, !["c", "f", "d"].contains(String(cString: n.objCType)),
              let integer = Int(n.stringValue), integer > 0, integer <= max else { return nil }
        return integer
    }

    // The website already normalizes configuration input. Both fields on the wire
    // must be canonical ASCII owner/repo names, never Git URLs or paths.
    private static func canonicalRepository(_ value: Any?) -> String? {
        guard let name = value as? String, name.utf8.count <= 140, name.utf8.allSatisfy({ $0 < 128 }),
              name.range(of: #"^[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}\z"#,
                         options: .regularExpression) != nil else { return nil }
        let parts = name.split(separator: "/")
        guard !parts[0].hasSuffix("-"), !parts[0].contains("--"), parts[1] != ".", parts[1] != "..",
              !name.lowercased().hasSuffix(".git") else { return nil }
        return name
    }

    private static func binary(_ value: Any?) -> Data? {
        guard let s = value as? String, !s.isEmpty, s.utf8.count <= limit,
              let data = Data(base64Encoded: s), data.base64EncodedString() == s else { return nil }
        return data
    }

    static func response(status: Int, bytes: Data, device: CloudTVUpdateDevice, standalone: Bool = false,
                         now: Int = Int(Date().timeIntervalSince1970 * 1000)) -> CloudTVUpdateResult {
        if status == 404 { return standalone ? .empty : .unsupported }
        if status == 401 || status == 403 { return .signedOut }
        guard status == 200 else { return .unavailable }
        guard bytes.count <= (standalone ? limit : limit + 4096), let body = object(bytes) else { return .invalid }
        if standalone {
            return verify(body, expectedRepository: repository, channel: nil, device: device, now: now)
        }
        switch body["state"] as? String {
        case "disabled": return .disabled
        case "empty": return .empty
        case "unavailable": return .unavailable
        case "incompatible": return .incompatible
        case "current": return .current
        case "available":
            guard exact(body, "state", "repository", "channel", "manifest", "proxies"),
                  let repo = canonicalRepository(body["repository"]),
                  let channel = body["channel"] as? String, channel == "stable" || channel == device.channel,
                  let proxies = body["proxies"] as? [String], proxies.count <= 6,
                  let envelope = body["manifest"] as? Object else { return .invalid }
            return verify(envelope, expectedRepository: repo, channel: channel, device: device, now: now)
        default: return .invalid
        }
    }

    private static func verify(_ envelope: Object, expectedRepository: String, channel: String?,
                               device: CloudTVUpdateDevice, now: Int) -> CloudTVUpdateResult {
        guard exact(envelope, "schema", "payload", "signature"), positive(envelope["schema"]) == 1,
              let encoded = try? JSONSerialization.data(withJSONObject: envelope, options: [.withoutEscapingSlashes]),
              encoded.count <= limit, let payload = binary(envelope["payload"]),
              let signature = binary(envelope["signature"]), signature.count == 384,
              let pin = Data(base64Encoded: CloudTVUpdateKey.pkcs1),
              validSignature(payload, signature: signature, pin: pin) else { return .invalid }
        return verifiedPayload(payload, expectedRepository: expectedRepository, channel: channel, device: device, now: now)
    }

    static func validSignature(_ payload: Data, signature: Data, pin: Data) -> Bool {
        #if canImport(Security)
        let attributes: [CFString: Any] = [
            kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPublic,
            kSecAttrKeySizeInBits: 3072
        ]
        guard signature.count == 384,
              let key = SecKeyCreateWithData(pin as CFData, attributes as CFDictionary, nil),
              SecKeyGetBlockSize(key) == 384 else { return false }
        return SecKeyVerifySignature(key, .rsaSignatureMessagePKCS1v15SHA256,
                                     payload as CFData, signature as CFData, nil)
        #else
        return false
        #endif
    }

    // Internal parsing boundary for portable policy tests. Production reaches it only through verify.
    static func verifiedPayload(_ payload: Data, expectedRepository: String, channel: String?,
                                device: CloudTVUpdateDevice, now: Int) -> CloudTVUpdateResult {
        guard payload.count <= limit, let doc = object(payload),
              exact(doc, "schema", "repository", "serial", "issuedAt", "expiresAt", "releases"),
              positive(doc["schema"]) == 1, let serial = positive(doc["serial"]),
              let expected = canonicalRepository(expectedRepository), let repo = canonicalRepository(doc["repository"]),
              repo.lowercased() == expected.lowercased(),
              let issued = positive(doc["issuedAt"]), let expires = positive(doc["expiresAt"]),
              issued <= now + 300_000, expires > now, expires > issued, expires - issued <= 366 * 86_400_000,
              let releases = doc["releases"] as? [Object], releases.count <= 8 else { return .invalid }

        var seen = Set<String>()
        var history = [Entry]()
        var eligible = [Entry]()
        for row in releases {
            guard let entry = parse(row, repository: repo),
                  seen.insert(entry.platform + ":" + entry.channel).inserted else { return .invalid }
            for other in history where other.platform == entry.platform &&
                (other.version == entry.version || other.build == entry.build) {
                guard other.version == entry.version, other.build == entry.build, other.minOS == entry.minOS,
                      NSDictionary(dictionary: other.artifacts).isEqual(to: entry.artifacts) else { return .invalid }
            }
            history.append(entry)
            guard entry.platform == "ios", entry.channel == "stable" ||
                (device.channel == "preview" && channel != "stable") else { continue }
            eligible.append(entry)
        }
        let newer = eligible.filter { $0.build > device.build }
        let best = newer.filter { $0.minOS <= device.os }.sorted {
            $0.build == $1.build ? $0.channel == "stable" : $0.build > $1.build
        }.first
        guard let best else {
            if eligible.isEmpty { return .empty }
            return newer.isEmpty ? .current : .incompatible
        }
        guard channel == nil || best.channel == channel, let raw = best.artifacts["arm64"]?["url"] as? String,
              let url = URL(string: raw), url.absoluteString == raw else { return .invalid }
        return .available(CloudTVUpdate(repository: repo, version: best.version, build: best.build,
                                        notes: best.notes, channel: best.channel, url: url, serial: serial,
                                        expiresAt: expires))
    }

    private struct Entry {
        let platform: String
        let channel: String
        let version: String
        let build: Int
        let minOS: Int
        let notes: String
        let artifacts: [String: Object]
    }

    private static func parse(_ row: Object, repository: String) -> Entry? {
        guard exact(row, "platform", "channel", "versionName", "build", "minOS", "notes", "artifacts"),
              let platform = row["platform"] as? String, let channel = row["channel"] as? String,
              ["stable", "preview"].contains(channel), let version = row["versionName"] as? String,
              version.utf8.count <= 48, channel != "stable" || !version.contains("-"),
              version.range(of: #"^[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9]+(?:\.[A-Za-z0-9]+)*)?\z"#,
                            options: .regularExpression) != nil,
              let build = positive(row["build"], max: 2_147_483_646), let minOS = positive(row["minOS"], max: 999),
              let notes = row["notes"] as? String, notes.utf16.count <= 2000,
              let artifacts = row["artifacts"] as? [String: Object], !artifacts.isEmpty else { return nil }
        let tag = "cloudtv-\(platform)-v\(version)"
        let root = "https://github.com/\(repository)/releases/"
        for (abi, file) in artifacts {
            guard let url = file["url"] as? String, url.utf8.count <= 512,
                  url.utf8.allSatisfy({ (33...126).contains($0) }) else { return nil }
            if platform == "ios" {
                guard abi == "arm64", exact(file, "url"), url.hasPrefix("https://") else { return nil }
                let page = String(url.dropFirst(8))
                guard url == root + "tag/" + tag ||
                    page.range(of: #"^testflight\.apple\.com/join/[A-Za-z0-9]+\z"#, options: .regularExpression) != nil ||
                    page.range(of: #"^apps\.apple\.com/(?:[A-Za-z]{2}/)?app/(?:[A-Za-z0-9_-]+/)?id[0-9]+\z"#,
                               options: .regularExpression) != nil else { return nil }
            } else {
                let windows = platform == "windows"
                guard windows ? abi == "x64" : (["android-mobile", "android-tv"].contains(platform)
                    && ["arm64-v8a", "armeabi-v7a"].contains(abi)),
                      exact(file, "url", "size", "sha256"),
                      positive(file["size"], max: windows ? 2_147_483_647 : 134_217_728) != nil,
                      let sha = file["sha256"] as? String, sha.utf8.count == 64,
                      sha.range(of: #"^[0-9a-f]{64}\z"#, options: .regularExpression) != nil,
                      url == root + "download/\(tag)/MarcoMovie-\(version)-\(platform)-\(abi)." + (windows ? "zip" : "apk")
                else { return nil }
            }
        }
        return Entry(platform: platform, channel: channel, version: version, build: build, minOS: minOS,
                     notes: notes, artifacts: artifacts)
    }
}
