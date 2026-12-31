// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.io.IOException;
import java.net.HttpURLConnection;
import org.json.JSONObject;

/** Snapshot the origin/account generation, never the access token. */
final class TvUpdateStation implements UpdateManager.Website {
    private final CloudTvTvStation station;
    private final long generation;
    private final String owner;

    private TvUpdateStation(CloudTvTvStation station) {
        this.station = station;
        generation = station.generation();
        String scope;
        try {
            scope = station.accountScope();
        } catch (Exception absent) {
            scope = "";
        }
        owner = scope;
    }

    static void watch(CloudTvTvStation station, UpdateManager manager) {
        // Called on the startup worker. The observer retains only application-scoped services.
        Runnable bind = () -> manager.bind(new TvUpdateStation(station));
        station.updateIdentityListener = bind;
        bind.run();
    }

    public String scope() {
        return owner;
    }

    public boolean current() {
        return generation == station.generation() && owner.isEmpty() == station.name().isEmpty();
    }

    public HttpURLConnection open(String address, long offset) throws Exception {
        return TvUpdateTransport.open(address, offset);
    }

    public UpdateManager.Answer query(String channel, int installed, int sdk, String abi)
            throws Exception {
        station.assertGeneration(generation);
        if (!"preview".equals(channel) && !"stable".equals(channel)) throw new IOException();
        CloudTvTvStation.R reply =
                station.api(
                        generation,
                        "me/updates?build="
                                + installed
                                + "&abi="
                                + abi
                                + "&os="
                                + sdk
                                + "&channel="
                                + channel,
                        "GET",
                        null,
                        null);
        station.assertGeneration(generation);
        if (reply.code == 404) return null; // Only explicit non-support may use the old feed.
        if (reply.code != 200 || reply.raw.length() > 73728) throw new IOException("更新服务暂不可用");
        JSONObject data = reply.object();
        String state = data.optString("state");
        if ("available".equals(state)) {
            UpdateManager.Release r =
                    TvUpdateManifest.verify(
                            data, channel, installed, sdk, abi, System.currentTimeMillis());
            station.assertGeneration(generation);
            return new UpdateManager.Answer(r, "发现新版 " + r.version);
        }
        String status;
        switch (state) {
            case "disabled":
                status = "网站已关闭客户端更新";
                break;
            case "empty":
                status = "网站暂未发布此渠道的电视版本";
                break;
            case "incompatible":
                status = "网站暂无适用于当前系统和架构的新版";
                break;
            case "current":
                status = "当前已是适用的最新版本";
                break;
            case "unavailable":
                status = "网站更新服务暂不可用，请稍后重试";
                break;
            default:
                throw new IOException("更新状态无效");
        }
        return new UpdateManager.Answer(null, status);
    }
}
