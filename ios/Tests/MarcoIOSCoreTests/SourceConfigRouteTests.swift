// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only

import Foundation
import XCTest
@testable import MarcoIOSCore

final class SourceConfigRouteTests: XCTestCase {
    func testSourceCommandsTakePriorityOverDriveWords() throws {
        let panel = try XCTUnwrap(URL(string: "https://panel.example/config?q=quark%2Fuc"))
        let form = #"{"type":"input","actionId":"quark_cookie","msg":"扫码登录"}"#
        for label in ["夸克网盘", "UC网盘", "我的阿狸", "百度配置", "线路优先级排序", "局域网推送"] {
            let cases: [(String, SourceConfigRoute)] = [
                ("opaque", .detail),
                ("netdisk_qr:bogus", .detail),
                ("action://quark", .action("quark")),
                ("config://" + panel.absoluteString, .web(panel)),
                (panel.absoluteString, .web(panel)),
                (form, .dialog(form)),
            ]
            for (id, expected) in cases {
                let item = CmsVideo(id: id, title: label, description: "夸克、UC、百度登录")
                XCTAssertEqual(SourceConfigRoute.resolve(item), expected)
            }
        }
        XCTAssertEqual(SourceConfigRoute.resolve(CmsVideo(id: "netdisk_qr:quark", title: "扫码")), .nativeLogin(.quark))
        XCTAssertEqual(SourceConfigRoute.resolve(CmsVideo(id: "uc", title: "UC", tag: "folder")), .category("uc"))
        let ready = CmsVideo(id: "uc", title: "UC", lines: [
            CmsLine(name: "设置", episodes: [CmsEpisode(name: "菜单", url: "action://open")])
        ])
        XCTAssertEqual(SourceConfigRoute.resolve(ready), .options)
        XCTAssertTrue(CspBridge.isConfigCenterItem(CmsVideo(id: "cfg", title: "⚙️配置┃中心")))
        XCTAssertFalse(CspBridge.isConfigCenterItem(CmsVideo(id: "movie", title: "配置中心", lines: ready.lines)))
    }

    func testConfigMenusKeepSubscriptionAndPrivacyBoundaries() {
        var a = CmsSite(key: "same", name: "网盘配置", type: 3, api: "https://source.example/config.js")
        a.subscriptionId = "one"
        var b = a
        b.subscriptionId = "two"
        var privateCopy = b
        privateCopy.isPrivate = true
        XCTAssertFalse(SourceConfigRoute.sameSite(a, b))
        XCTAssertFalse(SourceConfigRoute.sameSite(b, privateCopy))
        XCTAssertEqual(NetdiskCredentialSyncBridge.detectConfigCenterSites(in: [a, b, a, privateCopy]).count, 3)
        XCTAssertFalse(a.isCspBridgeBuiltin)
        XCTAssertTrue(a.hasQuickJsAdapter)
        b.ext = #"{"configUrl":"https://source.example/panel"}"#
        XCTAssertEqual(SourceConfigRoute.panel(in: b)?.path, "/panel")
        var credentialURL = URLComponents(string: "https://source.example/config")
        credentialURL?.user = "demo"
        XCTAssertNil(SourceConfigRoute.webURL(credentialURL?.string ?? ""))
        for raw in ["file:///tmp/a", "javascript:void(0)", "https://source.example/secret.json"] {
            b.ext = raw
            XCTAssertNil(SourceConfigRoute.panel(in: b))
        }
    }

    func testConfigurationSpiderReturnsItsOwnMenuAndInteractiveResult() async throws {
        let site = CmsSite(key: "center", name: "网盘配置", type: 3, api: "https://source.example/config.js")
        let host = try JsSourceHost(site: site, scriptSource: """
        module.exports = {
            init: function(ext) {},
            homeContent: function() {
                return JSON.stringify({list:[{vod_name:"夸克配置", vod_id:"action://quarkMenu", vod_tag:"action"}]});
            },
            action: function(id) {
                return JSON.stringify({type:"msg", msg:"menu-" + id});
            }
        };
        """)
        let home = try await host.homeContent()
        let first = try XCTUnwrap(home.listing.videos.first)
        XCTAssertEqual(SourceConfigRoute.resolve(first), .action("quarkMenu"))
        let response = try await host.sourceAction("quarkMenu")
        XCTAssertTrue(response.contains("menu-quarkMenu"))
        XCTAssertEqual(SourceConfigRoute.resolve(CmsVideo(id: response, title: "菜单")), .dialog(response))
    }
}
