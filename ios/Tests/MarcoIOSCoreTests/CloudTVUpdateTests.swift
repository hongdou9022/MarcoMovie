// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
#if canImport(Security)
import Security
#endif

#if CT145_PORTABLE
@main enum UpdateRunner {
    static func main() throws {
        try exerciseUpdates()
        for path in CommandLine.arguments.dropFirst() {
            try exerciseFixture(Data(contentsOf: URL(fileURLWithPath: path)))
        }
        print("Swift CT145 OK")
    }
}
#else
import XCTest
@testable import MarcoIOSCore

final class CloudTVUpdateTests: XCTestCase {
    func testDevicePolicyAndReminders() throws {
        try exerciseUpdates()
    }

    #if canImport(Security)
    func testSecurityVerifiesOriginalBytesOnlyAndNeverTrustsAnUnpinnedPublisher() throws {
        let options: [CFString: Any] = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits: 3072]
        let key = try XCTUnwrap(SecKeyCreateRandomKey(options as CFDictionary, nil))
        let publicKey = try XCTUnwrap(SecKeyCopyPublicKey(key))
        let pin = try XCTUnwrap(SecKeyCopyExternalRepresentation(publicKey, nil)) as Data
        var payload = try json(makeDocument())
        payload.append(10)
        let signature = try XCTUnwrap(SecKeyCreateSignature(key, .rsaSignatureMessagePKCS1v15SHA256,
                                                            payload as CFData, nil)) as Data
        XCTAssertTrue(CloudTVUpdatePolicy.validSignature(payload, signature: signature, pin: pin))
        XCTAssertFalse(CloudTVUpdatePolicy.validSignature(Data(payload.dropLast()), signature: signature, pin: pin))
        let envelope = try json(["schema": 1, "payload": payload.base64EncodedString(),
                                 "signature": signature.base64EncodedString()])
        XCTAssertEqual(CloudTVUpdatePolicy.response(status: 200, bytes: envelope, device: installed,
                                                    standalone: true, now: now), .invalid)
    }
    #endif
}
#endif

private typealias Fields = [String: Any]
private let now = 1_800_000_000_000
private let installed = CloudTVUpdateDevice(build: "126", os: 15, abi: "arm64", channel: "stable")!
private let repo = "hongdou9022/MarcoMovie"
private let page = "https://github.com/\(repo)/releases/tag/cloudtv-ios-v1.0.0"

private struct UpdateFailure: Error {
    let line: UInt
}

private func expect(_ condition: Bool, line: UInt = #line) throws {
    if !condition { throw UpdateFailure(line: line) }
}

private func json(_ fields: Fields) throws -> Data {
    try JSONSerialization.data(withJSONObject: fields, options: [.withoutEscapingSlashes, .sortedKeys])
}

private func release(_ changes: Fields = [:]) -> Fields {
    let row: Fields = ["platform": "ios", "channel": "stable", "build": 155, "minOS": 15,
                       "versionName": "1.0.0", "notes": "更新说明", "artifacts": ["arm64": ["url": page]]]
    return row.merging(changes) { _, value in value }
}

private func makeDocument(_ changes: Fields = [:]) -> Fields {
    let fields: Fields = ["schema": 1, "repository": repo, "serial": 30, "issuedAt": now - 1_000,
                          "expiresAt": now + 86_400_000, "releases": [release()]]
    return fields.merging(changes) { _, value in value }
}

private func parse(_ changes: Fields = [:], channel: String? = "stable",
                   device: CloudTVUpdateDevice = installed, station: String = repo) throws -> CloudTVUpdateResult {
    CloudTVUpdatePolicy.verifiedPayload(try json(makeDocument(changes)), expectedRepository: station,
                                       channel: channel, device: device, now: now)
}

private func exerciseUpdates() throws {
    try expect(installed.path == "updates?build=126&abi=arm64&os=15&channel=stable")
    for bad in ["", "0", "7.2", "+4", " 126", "0126", "2147483647"] {
        try expect(CloudTVUpdateDevice(build: bad, os: 15, abi: "arm64", channel: "stable") == nil)
    }
    try expect(CloudTVUpdateDevice(build: "126", os: 15, abi: "x64", channel: "stable") == nil)
    for kind in ["ios_phone", "ios_pad"] {
        try expect(CloudTVUpdateRoute.select(signedIn: true, kind: kind, deviceID: "device",
                                             previouslyJoined: true, manual: false) == .station)
    }
    try expect(CloudTVUpdateRoute.select(signedIn: true, kind: "ios_phone", deviceID: nil,
                                         previouslyJoined: false, manual: true) == .denied)
    try expect(CloudTVUpdateRoute.select(signedIn: false, kind: nil, deviceID: nil,
                                         previouslyJoined: true, manual: true) == .denied)
    try expect(CloudTVUpdateRoute.select(signedIn: false, kind: nil, deviceID: nil,
                                         previouslyJoined: false, manual: false) == .denied)
    try expect(CloudTVUpdateRoute.select(signedIn: false, kind: nil, deviceID: nil,
                                         previouslyJoined: false, manual: true) == .publicIndex)
    let states: [String: CloudTVUpdateResult] = ["disabled": .disabled, "current": .current, "empty": .empty,
                                                "incompatible": .incompatible, "unavailable": .unavailable, "unknown": .invalid]
    for (state, expected) in states {
        let result = CloudTVUpdatePolicy.response(status: 200, bytes: try json(["state": state]), device: installed)
        try expect(result == expected)
    }
    try expect(CloudTVUpdatePolicy.response(status: 404, bytes: Data(), device: installed) == .unsupported)
    try expect(CloudTVUpdatePolicy.response(status: 403, bytes: Data(), device: installed) == .signedOut)
    try expect(CloudTVUpdatePolicy.response(status: 503, bytes: Data(), device: installed) == .unavailable)
    try expect(CloudTVUpdatePolicy.response(status: 200, bytes: try json(makeDocument()), device: installed) == .invalid)
    let valid = try parse()
    try expect(valid.release?.build == 155 && valid.release?.url.absoluteString == page)
    try expect(try parse(["releases": []]) == .empty)
    for build in [125, 126] {
        try expect(try parse(["releases": [release(["build": build])]]) == .current)
    }
    try expect(try parse(["releases": [release(["minOS": 16])]]) == .incompatible)
    for bad: Fields in [["schema": 2], ["serial": 0], ["serial": 9_007_199_254_740_992], ["issuedAt": now + 300_001],
                        ["expiresAt": now], ["expiresAt": now + 366 * 86_400_000],
                        ["repository": "other/MarcoMovie"], ["extra": true],
                        ["releases": [release(), release()]], ["releases": Array(repeating: release(), count: 9)]] {
        try expect(try parse(bad) == .invalid)
    }
    for invalid: Fields in [["build": true], ["build": 2147483647], ["build": "155"], ["build": 126.5],
                            ["versionName": "1.0.0-beta"], ["versionName": "1..0"], ["minOS": 1000],
                            ["notes": String(repeating: "🎬", count: 1001)], ["platform": "apple"],
                            ["artifacts": ["x64": ["url": page]]], ["artifacts": ["arm64": ["url": page, "size": 42]]]] {
        try expect(try parse(["releases": [release(invalid)]]) == .invalid)
    }
    let preview = CloudTVUpdateDevice(build: "126", os: 15, abi: "arm64", channel: "preview")!
    let beta = release(["channel": "preview", "build": 160, "versionName": "1.0.1-beta.1",
                        "artifacts": ["arm64": ["url": "https://github.com/\(repo)/releases/tag/cloudtv-ios-v1.0.1-beta.1"]]])
    let both = ["releases": [release(), beta]]
    try expect(try parse(both).release?.build == 155)
    try expect(try parse(both, channel: "preview", device: preview).release?.build == 160)
    try expect(try parse(both, channel: "stable", device: preview).release?.build == 155)
    try expect(try parse(["releases": [beta]]) == .empty)
    let tie = ["releases": [release(["channel": "preview"]), release()]]
    try expect(try parse(tie, channel: nil, device: preview).release?.channel == "stable")
    try expect(try parse(["releases": [release(), release(["channel": "preview", "build": 170])]]) == .invalid)

    func select(_ url: String) throws -> CloudTVUpdateResult {
        try parse(["releases": [release(["artifacts": ["arm64": ["url": url]]])]])
    }
    let store = "apps.apple.com"
    let flight = "testflight.apple.com"
    for path in ["\(store)/cn/app/movie-ios/id12345", "\(store)/app/id123", "\(flight)/join/T123"] {
        let url = "https://" + path
        try expect(try select(url).release?.url.absoluteString == url)
        try exerciseRepositories(applePage: url)
    }
    for path in ["\(store)/XX/app/../id1", "\(store)/app/id1?redirect=1", "\(store):443/app/id1",
                 "\(flight)/join/foo/bar", "\(flight)/join/A%2f", "\(flight)/join/ok#frag",
                 "\(flight).invalid/join/A", "user@\(flight)/join/A", "\(store)/cn/app/id2\n"] {
        try expect(try select("https://" + path) == .invalid)
    }
    for url in [page + "?id=2", page + ".ipa", page + "/", page + "\n",
                page.replacingOccurrences(of: "https:", with: "http:"),
                page.replacingOccurrences(of: "1.0.0", with: "1.0.1"),
                page.replacingOccurrences(of: repo, with: "other/MarcoMovie")] {
        try expect(try select(url) == .invalid)
    }
    try exerciseGate(valid)
}

private let custom = "Movie-Club/Fork_2.0"

private func exerciseRepositories(applePage: String) throws {
    func customRelease(signed: String = custom, station: String = custom,
                       url: String? = nil) throws -> CloudTVUpdateResult {
        try parse(["repository": signed, "serial": 1,
                   "releases": [release(["artifacts": ["arm64": ["url": url ?? applePage]]])]], station: station)
    }
    let tag = page.replacingOccurrences(of: repo, with: custom)
    let first = try customRelease(station: custom.uppercased(), url: tag)
    try expect(first.release?.url.absoluteString == tag && first.release?.repository == custom)
    try expect(try customRelease(url: page) == .invalid)
    try expect(try customRelease(url: tag.replacingOccurrences(of: custom, with: custom.lowercased())) == .invalid)
    try expect(try customRelease(station: repo) == .invalid)
    try expect(try customRelease(signed: repo) == .invalid)
    let maxName = String(repeating: "a", count: 39) + "/" + String(repeating: "b", count: 100)
    try expect(try customRelease(signed: maxName, station: maxName).release != nil)
    for bad in ["", "owner", "owner/repo ", "a/.", "a/..", "-a/b", "a-/b", "a--b/c", "a/b/c",
                "a/b.Git", "a/b/", "a/b\n", "a/K", "https://github.com/a/b", "a/b?x", "a/b%2f",
                "a" + maxName, maxName + "c"] {
        try expect(try customRelease(signed: bad, station: bad) == .invalid)
    }
    // A shared App Store or TestFlight page must not let an old tap cross repositories.
    let other = try customRelease().release!
    let original = try customRelease(signed: repo, station: repo).release!
    try expect(!other.sameRelease(as: original))
    try expect(try customRelease(signed: custom.uppercased()).release!.sameRelease(as: other))
}

private func exerciseGate(_ valid: CloudTVUpdateResult) throws {
    let suite = "ct145.tests." + UUID().uuidString
    let defaults = UserDefaults(suiteName: suite)!
    defer { defaults.removePersistentDomain(forName: suite) }
    var gate = CloudTVUpdateGate(defaults: defaults)
    let start = Date(timeIntervalSince1970: Double(now) / 1000)
    let a = CloudTVUpdateIdentity(owner: "first", generation: 1)
    let b = CloudTVUpdateIdentity(owner: "second", generation: 2)
    let sameOwner = CloudTVUpdateIdentity(owner: "first", generation: 3)
    let visitor = CloudTVUpdateIdentity(owner: nil, generation: 5)
    try expect(gate.begin(visitor, manual: false, now: start) == nil)
    let old = gate.begin(a, manual: false, now: start)!
    let check = gate.begin(b, manual: false, now: start)!
    try expect(!gate.finish(old, scope: b, value: valid, now: start))
    try expect(gate.finish(check, scope: b, value: valid, now: start))
    try expect(gate.takePrompt(in: b, playing: true, now: start) == nil)
    try expect(gate.takePrompt(in: a, playing: false, now: start) == nil)
    let offer = gate.takePrompt(in: b, playing: false, now: start)!
    try expect(gate.takePrompt(in: b, playing: false, now: start) == nil)
    gate.dismiss(offer, in: b, skip: true, now: start)
    try expect(gate.release(in: b, now: start) == nil)
    gate = CloudTVUpdateGate(defaults: defaults)
    let skipped = gate.begin(b, manual: false, now: start)!
    try expect(gate.finish(skipped, scope: b, value: valid, now: start))
    try expect(gate.takePrompt(in: b, playing: false, now: start) == nil)
    // Same device, account and build, but a new repository with a lower serial.
    let swapped = gate.begin(b, manual: false, reconnect: true, now: start)!
    let tag = page.replacingOccurrences(of: repo, with: custom)
    let fork = try parse(["repository": custom, "serial": 1,
                          "releases": [release(["artifacts": ["arm64": ["url": tag]]])]], station: custom)
    try expect(fork.release != nil)
    try expect(gate.finish(swapped, scope: b, value: fork, now: start))
    try expect(gate.takePrompt(in: b, playing: false, now: start) == fork.release)
    gate.dismiss(fork.release!, in: b, skip: true, now: start)
    let recased = gate.begin(b, manual: false, reconnect: true, now: start)!
    let name = custom.uppercased()
    let recasedTag = page.replacingOccurrences(of: repo, with: name)
    let recasedFork = try parse(["repository": name, "serial": 2,
                                 "releases": [release(["artifacts": ["arm64": ["url": recasedTag]]])]], station: name)
    try expect(recasedFork.release != nil)
    try expect(gate.finish(recased, scope: b, value: recasedFork, now: start))
    try expect(gate.takePrompt(in: b, playing: false, now: start) == nil)
    let manual = gate.begin(b, manual: true, now: start)!
    try expect(gate.finish(manual, scope: b, value: valid, now: start))
    try expect(gate.release(in: b, now: start) == offer)
    try expect(gate.release(in: b, now: start.addingTimeInterval(86_400)) == nil)
    let next = gate.begin(a, manual: false, now: start)!
    try expect(gate.finish(next, scope: a, value: valid, now: start))
    try expect(gate.takePrompt(in: a, playing: false, now: start) == offer)
    gate.dismiss(offer, in: a, skip: false, now: start)
    let other = gate.begin(a, manual: false, reconnect: true, now: start)!
    try expect(gate.finish(other, scope: a, value: fork, now: start))
    try expect(gate.takePrompt(in: a, playing: false, now: start) == fork.release)
    let recheck = gate.begin(a, manual: false, reconnect: true, now: start)!
    try expect(gate.finish(recheck, scope: a, value: valid, now: start))
    try expect(gate.takePrompt(in: a, playing: false, now: start) == nil)
    try expect(gate.takePrompt(in: a, playing: false, now: start.addingTimeInterval(6 * 3600)) == offer)
    let rollback = gate.begin(a, manual: true, now: start)!
    try expect(try gate.finish(rollback, scope: a, value: parse(["serial": 29]), now: start))
    try expect(gate.result == .invalid)
    let stale = gate.begin(a, manual: true, now: start)!
    try expect(!gate.finish(stale, scope: sameOwner, value: valid, now: start))
    let revoke = gate.begin(sameOwner, manual: true, now: start)!
    try expect(gate.finish(revoke, scope: sameOwner, value: .disabled, now: start))
    try expect(gate.release(in: sameOwner, now: start) == nil)
}

#if CT145_PORTABLE
private func exerciseFixture(_ data: Data) throws {
    let fixture = try JSONSerialization.jsonObject(with: data) as! Fields
    let reply = fixture["response"] as! Fields
    let manifest = reply["manifest"] as! Fields
    let bytes = Data(base64Encoded: manifest["payload"] as! String)!
    let signature = Data(base64Encoded: manifest["signature"] as! String)!
    let key = Data(base64Encoded: fixture["pkcs1"] as! String)!
    let time = fixture["now"] as! Int
    // CI verifies this ephemeral fixture independently with WebCrypto. Production must reject
    // even an otherwise valid signature from a publisher other than the built-in pin.
    try expect(try CloudTVUpdatePolicy.response(status: 200, bytes: json(reply), device: installed, now: time) == .invalid)
    let injected = reply.merging(["publicKey": fixture["pkcs1"]!]) { _, rhs in rhs }
    try expect(try CloudTVUpdatePolicy.response(status: 200, bytes: json(injected), device: installed, now: time) == .invalid)
    #if canImport(Security)
    try expect(CloudTVUpdatePolicy.validSignature(bytes, signature: signature, pin: key))
    #else
    try expect(!CloudTVUpdatePolicy.validSignature(bytes, signature: signature, pin: key))
    #endif
    let expected = reply["repository"] as! String
    let match = CloudTVUpdatePolicy.verifiedPayload(bytes, expectedRepository: expected, channel: reply["channel"] as? String,
                                                   device: installed, now: time)
    try expect(match.release?.repository == expected)
    if expected != repo {
        try expect(CloudTVUpdatePolicy.verifiedPayload(bytes, expectedRepository: CloudTVUpdatePolicy.repository,
                                                      channel: nil, device: installed, now: time) == .invalid)
    }
    try expect(match.release?.build == 155 && match.release?.version == "1.0.155")
    print("Shared update fixture OK")
}
#endif
