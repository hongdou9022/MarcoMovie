package com.cloud.movie.tv;

import org.json.JSONObject;

/** Exercises the metadata actually used by UpdateManager, without networking. */
public final class UpdateEditionChecks {
    static int count;

    static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        count++;
    }

    interface Work {
        void run() throws Exception;
    }

    static void rejects(String name, Work work) throws Exception {
        try {
            work.run();
        } catch (Exception expected) {
            count++;
            return;
        }
        throw new AssertionError(name);
    }

    public static void main(String[] args) throws Exception {
        for (boolean mobile : new boolean[] {true, false}) {
            String platform = UpdatePolicy.platform(mobile);
            for (String channel : new String[] {"stable", "preview"}) {
                String[] feeds = UpdatePolicy.feeds(channel, mobile);
                check(
                        feeds.length == 1
                                && feeds[0].endsWith(
                                        "/cloudtv/updates/" + platform + "-" + channel + ".json")
                                && UpdatePolicy.transferUrl(feeds[0]),
                        "dedicated CloudTV channel");
                JSONObject artifacts = new JSONObject();
                JSONObject data =
                        new JSONObject()
                                .put("schema", 2)
                                .put("channel", channel)
                                .put("platform", platform)
                                .put("minSdk", 23)
                                .put("versionName", "1.2.3")
                                .put("versionCode", 200)
                                .put("artifacts", artifacts);
                String[] abis = {"arm64-v8a", "armeabi-v7a"};
                for (String abi : abis)
                    artifacts.put(
                            abi,
                            new JSONObject()
                                    .put("size", 12345)
                                    .put("url", UpdatePolicy.artifact("1.2.3", mobile, abi))
                                    .put(
                                            "sha256",
                                            new String(new char[64]).replace((char) 0, 'a')));
                for (String abi : abis) {
                    UpdateRelease r = new UpdateRelease(data, channel, mobile, abi);
                    check(
                            r.url.endsWith("-" + abi + ".apk")
                                    && r.downloads.length == 1
                                    && r.preview == channel.equals("preview"),
                            "matching APK");
                    rejects("other edition", () -> new UpdateRelease(data, channel, !mobile, abi));
                    rejects(
                            "other channel",
                            () ->
                                    new UpdateRelease(
                                            data,
                                            channel.equals("stable") ? "preview" : "stable",
                                            mobile,
                                            abi));
                    artifacts
                            .getJSONObject(abi)
                            .put(
                                    "url",
                                    UpdatePolicy.artifact(
                                            "1.2.3",
                                            mobile,
                                            abi.equals(abis[0]) ? abis[1] : abis[0]));
                    rejects("swapped ABI", () -> new UpdateRelease(data, channel, mobile, abi));
                    artifacts.getJSONObject(abi).put("url", r.url);
                }
                for (Object bad : new Object[] {"200", 200.5, 4294967496L, 0, -1}) {
                    JSONObject invalid = new JSONObject(data.toString()).put("versionCode", bad);
                    rejects(
                            "invalid versionCode",
                            () -> new UpdateRelease(invalid, channel, mobile, abis[0]));
                }
                JSONObject invalidSize = new JSONObject(data.toString());
                invalidSize.getJSONObject("artifacts").getJSONObject(abis[0]).put("size", 12345.75);
                rejects(
                        "fractional size",
                        () -> new UpdateRelease(invalidSize, channel, mobile, abis[0]));
                rejects("no ABI match", () -> new UpdateRelease(data, channel, mobile, "x86_64"));
                rejects(
                        "no legacy redirects",
                        () -> new UpdateRelease(data.put("schema", 1), channel, mobile, abis[0]));
            }
        }

        String noisyNotes =
                "# Marco Movie Android 电视 / 盒子 0.5.22\n\n"
                        + "发布日期：2026-11-12。版本代码：`81`。本次更新带来独立片头片尾记忆与首页自动加载体验。\n\n"
                        + "## 核心修复与优化\n\n"
                        + "- **独立片头片尾跳过记录**：每部影片单独保存片头片尾时间（`VideoSkipStore`），不再全局覆盖其他剧集。\n"
                        + "- **首页海报自动翻页与防闪烁**：滑动至底部自动加载下一页海报，移除多余按钮并消除刷新闪烁。\n"
                        + "- **返回首页即时刷新观看历史**：看完影片返回首页立即展示最新观影记录。\n"
                        + "- **独立片头片尾跳过记录**：每部影片单独保存片头片尾时间，不再全局覆盖其他剧集。\n\n"
                        + "## 包信息与构建记录\n\n"
                        + "- **SHA-256**：`aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa`\n"
                        + "- **构建提交**：`0123456789abcdef`\n\n"
                        + "## 验证范围与已知限制\n\n"
                        + "- 通过公共内容守卫检查与离线回归测试。\n"
                        + "- 已知限制：部分外部源仍受限于上游网络环境。\n";
        ReleaseNotesFormatter.Summary summary = ReleaseNotesFormatter.summarize(noisyNotes);
        check(
                summary.overview.contains("本次更新带来独立片头片尾记忆") && !summary.overview.contains("发布日期"),
                "overview strips metadata prefix");
        check(summary.totalItems == 4, "deduplicates bullets and strips checksums/CI logs");
        String plain = ReleaseNotesFormatter.formatPlainText(noisyNotes);
        check(
                plain.contains("【片源与播放】")
                        && plain.contains("【界面与交互】")
                        && plain.contains("【问题修复与优化】")
                        && plain.contains("【注意事项】")
                        && !plain.contains("SHA-256")
                        && !plain.contains("公共内容守卫"),
                "grouped plain text omits build clutter");
        System.out.println("OK " + count + " update edition checks");
    }
}
