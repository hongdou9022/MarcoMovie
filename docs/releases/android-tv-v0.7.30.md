# Marco Movie Android TV 0.7.30

发布日期：2026-12-21 · 版本代码 `142` · 适用于 Android 6.0 及以上的 32 位 ARM 安卓电视与盒子（`armeabi-v7a`）。沿用正式签名，可从现有正式版无缝覆盖升级并保留本地配置、账号与收藏；安卓手机和平板不使用此安装包。应用不内置任何影视资源。

## 核心更新

- **全面修复 `.js.md5` / CatPaw 脚本订阅读取、认证跳转与运行兼容问题**：
  - **支持混淆 CatPaw 包、HTTP Basic 认证与外部 CDN 重定向**：增强 `CheckedScript.isBundle()` 以兼容混淆导出的大型 CatPaw 服务包；支持显式带账号密码的 HTTP/HTTPS 脚本订阅与经过 MD5 强校验的跨源 CDN/OSS 跳转下载（跨源跳转强制剥离 `Authorization` 头且绝不持久化凭据），并提升大包下载超时与 `HTTP 403` UA 回退兼容。
  - **补齐 CatPaw 宿主 `/config` 自动回退与中文线路支持**：当 `GET /t4` 返回 `200 {}` 等空线路结果时自动回退 `/config` 与 `/full-config` 并保留解析/弹幕等附加配置；对中文路径 `/spider/<key>/<ver>` 线路自动百分号编码并打通请求与代理转发，同时严守路径穿越与后台路由拦截。
  - **对齐 TV 端脚本订阅导入与脱敏能力**：为 TV 端 `SourceController` 补齐 `importOrigin()` 凭据脱敏、`index.config.js` 同目录入口解析与直接 CatPaw 包导入，放宽多源并行导入单源等待上限至 55 秒，并在 `TvRemoteConfigDialog` 子仓库切换时同步过滤敏感来源地址。
