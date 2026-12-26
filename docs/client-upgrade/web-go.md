# CT-24 · Go 自托管数据站

2026-12-26。目标是保留 Web 管理功能及原生客户端 HTTP 协议，用一个 Docker 容器独立运行。安装、升级和恢复见 [web-go/README.md](../../web-go/README.md)。

## 设计与边界

原 Vue 管理台和 0001～0013 迁移从仓库直接构建。HTTP 处理、访问控制、观影规划、采集、备份和快照均为 Go 实现。SQLite 事务串行处理写入，采集网络请求在事务外运行。发布合并窗口 10 秒，批量变更、删除失效、个人订阅身份及快照校验沿用现有规则。原始密钥随数据卷独立保存，日志不记录订阅地址。仅自动初始化新库或更新受 Go 迁移记录管理的库。

自托管模式默认开启观影 v1，身份 v2 仍需明确开关和账号白名单。定时任务和队列在同一容器内运行。只支持单实例本地 SQLite，未接入 R2、D1 或 Cloudflare 队列。原站持久目录、8787、管理员和客户端工程未改动。

## 验收结果

| 用例 | 验证与结果 |
| --- | --- |
| CT24-01 构建与持久化 | 在 `web-go/` 执行 `go test -count=1 ./...`，19 项通过。另有 1 个只由集成运行器启动的夹具。验了多段 Unicode、缺段、重建、清理、队列退避、旧库缺 0008 时的协议行为。 `go vet ./...` 与 `go mod verify` 通过。 |
| CT24-02 管理台与订阅 | 先在 `web/` 执行 `npm run build:admin`。在 `web-go/` 执行 `node integration.mjs --browser`，全 9 组退出码 0。主流程含 Edge 共 157 项，含首次初始化、双标签页刷新、桌面与 390×820 视口、目录批量编辑、直播、加密备份和跨密钥还原。 |
| CT24-03 账号与客户端 | 同次二维码登录 54 次 HTTP 请求、局域网和节目推送 79 次，直播与元数据浏览器组通过。使用合成账号及模拟上游，未接入实体设备。 |
| CT24-04 观影同步 | v1、v2 身份、边界、开关重启和并发组通过。含 8 MiB 扩展上限回滚和重复回执。复测发现优化后未查其他收藏的置顶排名，已补齐占用查询并复验 `rank_taken`。与 Worker 的并发注入时机差异见部署说明。 |
| CT24-05 容器与离线包 | 仓库根目录 `docker compose -f web-go/compose.yaml build`，Linux amd64 构建、非 root 运行与健康检查通过。导出镜像，再执行 `docker image load` 和隔离 `node docker-smoke.mjs`，验证静态资源、账号、密钥、会话、未完成发布重启恢复、分享链接与 304。测试卷已清理。 |

`python -X utf8 scripts/sync_readme_versions.py --check` 通过。`python -X utf8 scripts/check_public_content.py` 被已有 `android-tv/tests/TvPushPageChecks.java` 第 34 行的示例域名拦截，本轮未改 Android 或放宽守卫。

未验 Linux ARM64、生产负载、真实第三方采集、外部 HTTPS 代理和客户端真机。没有部署到现有站点或迁移真实账号。
