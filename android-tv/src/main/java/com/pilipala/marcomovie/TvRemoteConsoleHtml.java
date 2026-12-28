// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

/**
 * Self-contained, zero-external-asset HTML/CSS/JS builder for the Android TV WeChat/Mobile
 * Persistent Web Configuration Center ({@link TvRemoteConfigServer}).
 *
 * <p>Pure Java (zero Android dependencies) so pure-JVM tests can inspect and exercise the entire
 * console without a device. All dynamic list actions use HTML-escaped {@code data-*} attributes
 * dispatched through one delegated click listener (zero inline JS string interpolation).
 */
final class TvRemoteConsoleHtml {
    private TvRemoteConsoleHtml() {}

    static String buildHtml(String basePath) {
        StringBuilder h = new StringBuilder(68 * 1024);
        h.append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>")
                .append(
                        "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover'/>")
                .append("<title>Marco Movie 电视控制台</title><style>")
                .append("*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}")
                .append(
                        "body{margin:0;padding:0 0 calc(92px + env(safe-area-inset-bottom,0px));font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;background:#0b0f17;color:#f3f6fc;min-height:100vh;-webkit-font-smoothing:antialiased}")
                .append(
                        ".top{position:sticky;top:0;z-index:30;background:rgba(11,15,23,.93);backdrop-filter:blur(22px);-webkit-backdrop-filter:blur(22px);border-bottom:1px solid rgba(255,255,255,.09);padding:12px 14px 10px}")
                .append(
                        ".top-head{display:flex;align-items:center;justify-content:space-between;gap:8px}")
                .append("h1{margin:0;font-size:17px;font-weight:700;letter-spacing:-.2px}")
                .append(".sub{font-size:11.5px;color:#8fa3bf;margin-top:3px}")
                .append(
                        ".conn-pill{display:inline-flex;align-items:center;gap:5px;padding:4px 9px;border-radius:99px;font-size:11px;font-weight:600;background:rgba(48,209,88,.14);color:#6ee7b7;border:1px solid rgba(48,209,88,.3);white-space:nowrap}")
                .append(
                        ".conn-pill.off{background:rgba(255,159,10,.16);color:#fdba74;border-color:rgba(255,159,10,.35)}")
                .append(
                        ".dot{width:7px;height:7px;border-radius:50%;background:#30d158;display:inline-block}")
                .append(".conn-pill.off .dot{background:#ff9f0a}")
                .append(
                        ".tabs{display:flex;gap:6px;overflow-x:auto;padding:10px 0 2px;scrollbar-width:none;-webkit-overflow-scrolling:touch}")
                .append(".tabs::-webkit-scrollbar{display:none}")
                .append(
                        ".tab{flex:0 0 auto;border:1px solid rgba(255,255,255,.12);background:rgba(255,255,255,.06);color:#cbd5e1;padding:7px 12px;border-radius:99px;font-size:12.5px;font-weight:600;cursor:pointer}")
                .append(".tab.on{background:#f5f7fb;color:#0b0f17;border-color:#f5f7fb}")
                .append(".wrap{padding:12px 14px;max-width:780px;margin:0 auto}")
                .append(".pane{display:none}.pane.on{display:block}")
                .append(
                        ".wx-tip{display:none;background:rgba(10,132,255,.12);border:1px solid rgba(10,132,255,.28);color:#bfdbfe;border-radius:14px;padding:10px 12px;font-size:12px;line-height:1.5;margin-bottom:12px}")
                .append(
                        ".offline-bar{display:none;background:rgba(255,69,58,.16);border:1px solid rgba(255,69,58,.38);color:#fecaca;border-radius:14px;padding:10px 12px;font-size:12px;line-height:1.5;margin-bottom:12px;align-items:center;justify-content:space-between;gap:8px}")
                .append(
                        ".card{background:rgba(255,255,255,.055);border:1px solid rgba(255,255,255,.095);border-radius:16px;padding:13px;margin-bottom:12px}")
                .append(
                        ".ct{font-size:14px;font-weight:700;margin:0 0 8px;color:#f8fafc;display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap}")
                .append(".muted{font-size:12px;color:#94a3b8;line-height:1.5}")
                .append(".row{display:flex;align-items:center;gap:8px;flex-wrap:wrap}")
                .append(".row.nowrap{flex-wrap:nowrap}")
                .append(
                        ".item{background:rgba(255,255,255,.045);border:1px solid rgba(255,255,255,.08);border-radius:12px;padding:10px;margin-top:8px}")
                .append(".item.dragging{border-color:#0a84ff;background:rgba(10,132,255,.18)}")
                .append(
                        ".item-top{display:flex;align-items:center;gap:8px;justify-content:space-between}")
                .append(
                        ".drag-h{touch-action:none;cursor:grab;color:#8fa3bf;font-size:16px;padding:6px 8px;user-select:none;-webkit-user-select:none;flex:0 0 auto}")
                .append(
                        ".idx-b{min-width:22px;height:22px;border-radius:7px;background:rgba(255,255,255,.09);color:#cbd5e1;font-size:11px;font-weight:700;display:inline-flex;align-items:center;justify-content:center;flex:0 0 auto}")
                .append(
                        ".nm{font-size:13.5px;font-weight:600;word-break:break-all;flex:1;min-width:0}")
                .append(
                        ".badge{display:inline-block;padding:2px 7px;border-radius:99px;font-size:11px;font-weight:600;background:rgba(255,255,255,.1);color:#cbd5e1;white-space:nowrap}")
                .append(".badge.ok{background:rgba(48,209,88,.18);color:#4ade80}")
                .append(".badge.warn{background:rgba(255,159,10,.2);color:#fbbf24}")
                .append(".badge.err{background:rgba(255,69,58,.2);color:#f87171}")
                .append(".badge.blue{background:rgba(10,132,255,.22);color:#7dd3fc}")
                .append(
                        "input[type=text],input[type=password],input[type=number],textarea,select{width:100%;background:rgba(0,0,0,.35);border:1px solid rgba(255,255,255,.14);border-radius:10px;color:#f8fafc;padding:9px 11px;font-size:13.5px;outline:none;font-family:inherit}")
                .append("input:focus,textarea:focus,select:focus{border-color:#0a84ff}")
                .append("textarea{min-height:82px;resize:vertical;line-height:1.45}")
                .append("label.lbl{display:block;font-size:12px;color:#94a3b8;margin:8px 0 4px}")
                .append(
                        ".btn{display:inline-flex;align-items:center;justify-content:center;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.09);color:#f8fafc;padding:8px 12px;border-radius:10px;font-size:12.5px;font-weight:600;cursor:pointer;min-height:36px;text-decoration:none;user-select:none;-webkit-user-select:none}")
                .append(".btn:active{transform:scale(.97)}")
                .append(".btn.pri{background:#0a84ff;border-color:#0a84ff;color:#fff}")
                .append(".btn.ok{background:#22c55e;border-color:#22c55e;color:#052e16}")
                .append(
                        ".btn.dan{background:rgba(239,68,68,.2);border-color:rgba(239,68,68,.45);color:#fca5a5}")
                .append(
                        ".btn.sm{padding:5px 9px;font-size:11.5px;border-radius:8px;min-height:31px}")
                .append(".acts{display:flex;gap:6px;flex-wrap:wrap;margin-top:8px}")
                .append(
                        ".sw{position:relative;width:44px;height:26px;border-radius:99px;background:rgba(255,255,255,.18);cursor:pointer;flex:0 0 auto;transition:background .15s}")
                .append(".sw.on{background:#30d158}")
                .append(
                        ".sw:after{content:'';position:absolute;top:3px;left:3px;width:20px;height:20px;border-radius:50%;background:#fff;transition:transform .15s}")
                .append(".sw.on:after{transform:translateX(18px)}")
                .append(".sw.lock{opacity:.5;pointer-events:none}")
                .append(
                        ".prev{display:flex;gap:6px;overflow-x:auto;padding:8px;background:rgba(0,0,0,.3);border-radius:12px;margin-bottom:10px}")
                .append(
                        ".chip{flex:0 0 auto;padding:5px 10px;border-radius:99px;font-size:12px;font-weight:600;background:rgba(255,255,255,.12);color:#fff}")
                .append(".chip:first-child{background:#f5f7fb;color:#0b0f17}")
                .append(".grid2{display:grid;grid-template-columns:1fr 1fr;gap:8px}")
                .append("@media(max-width:460px){.grid2{grid-template-columns:1fr}}")
                .append(
                        ".kv{display:flex;justify-content:space-between;align-items:center;padding:8px 0;border-bottom:1px solid rgba(255,255,255,.06);gap:10px}")
                .append(".kv:last-child{border-bottom:none}")
                .append(
                        ".bar{height:8px;background:rgba(255,255,255,.1);border-radius:99px;overflow:hidden;margin:8px 0}")
                .append(
                        ".bar>i{display:block;height:100%;background:linear-gradient(90deg,#0a84ff,#34d399);width:0%}")
                .append(
                        ".wp-prev{width:100%;max-height:170px;object-fit:cover;border-radius:12px;border:1px solid rgba(255,255,255,.14);background:#0f172a;display:none;margin:8px 0}")
                .append(
                        ".probe-box{margin-top:8px;padding:9px 11px;border-radius:10px;background:rgba(0,0,0,.32);border:1px solid rgba(255,255,255,.09);font-size:12px;line-height:1.5;white-space:pre-wrap;display:none}")
                .append(".seg{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-top:6px}")
                .append(
                        ".seg-btn{border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.05);color:#cbd5e1;border-radius:12px;padding:10px 11px;text-align:left;cursor:pointer}")
                .append(
                        ".seg-btn.on{border-color:#0a84ff;background:rgba(10,132,255,.22);color:#fff}")
                .append(".seg-t{font-size:13px;font-weight:700;display:block}")
                .append(
                        ".seg-d{font-size:11.5px;color:#94a3b8;display:block;margin-top:3px;line-height:1.35}")
                .append(".seg-btn.on .seg-d{color:#dbeafe}")
                .append(
                        ".chips{display:flex;gap:6px;overflow-x:auto;padding:4px 0 2px;scrollbar-width:none;-webkit-overflow-scrolling:touch}")
                .append(".chips::-webkit-scrollbar{display:none}")
                .append(
                        ".fchip{flex:0 0 auto;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.06);color:#cbd5e1;padding:5px 11px;border-radius:99px;font-size:12px;font-weight:600;cursor:pointer}")
                .append(".fchip.on{background:#0a84ff;border-color:#0a84ff;color:#fff}")
                .append(
                        ".modal-mask{position:fixed;inset:0;background:rgba(2,6,14,.74);backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);z-index:80;display:none;align-items:flex-end;justify-content:center;padding:12px}")
                .append(".modal-mask.show{display:flex}")
                .append(
                        ".modal-sheet{width:100%;max-width:640px;max-height:86vh;overflow-y:auto;background:#111827;border:1px solid rgba(255,255,255,.15);border-radius:18px;padding:15px 14px calc(16px + env(safe-area-inset-bottom,0px));box-shadow:0 20px 50px rgba(0,0,0,.6)}")
                .append(
                        ".modal-head{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px}")
                .append(".modal-title{font-size:15px;font-weight:700;color:#f8fafc}")
                .append(
                        ".toast{position:fixed;left:50%;bottom:24px;transform:translateX(-50%);background:#1e293b;color:#f8fafc;border:1px solid rgba(255,255,255,.18);padding:10px 16px;border-radius:12px;font-size:13px;font-weight:600;box-shadow:0 12px 30px rgba(0,0,0,.45);opacity:0;pointer-events:none;transition:opacity .2s;z-index:99;max-width:90vw;text-align:center}")
                .append(".toast.show{opacity:1}")
                .append("</style></head><body>");

        // Header + persistent badge + scrollable 10 tabs
        h.append("<div class='top'><div class='top-head'><div>")
                .append("<h1>Marco Movie 电视控制台</h1>")
                .append("<div class='sub' id='hdrSub'>正在连接电视状态…</div></div>")
                .append(
                        "<div class='conn-pill' id='connPill'><i class='dot'></i><span id='connTxt'>持久在线</span></div>")
                .append("</div><div class='tabs' id='tabBar'>")
                .append("<button class='tab on' data-t='nav'>导航与首页</button>")
                .append("<button class='tab' data-t='netdisk'>网盘与盘搜</button>")
                .append("<button class='tab' data-t='danmu'>弹幕与屏蔽</button>")
                .append("<button class='tab' data-t='live'>直播管理</button>")
                .append("<button class='tab' data-t='backup'>壁纸与备份</button>")
                .append("<button class='tab' data-t='sync'>同步与 Emby</button>")
                .append("<button class='tab' data-t='subs'>多仓管理</button>")
                .append("<button class='tab' data-t='sites'>源管理</button>")
                .append("<button class='tab' data-t='health'>一键核验与清理</button>")
                .append("<button class='tab' data-t='settings'>全部设置</button>")
                .append("</div></div><div class='wrap'>")
                .append(
                        "<div class='wx-tip' id='wxTip'>微信持久连接模式已开启：关闭电视二维码弹窗后手机依然保持在线（不限时），随时调整并实时同步到电视。</div>")
                .append(
                        "<div class='offline-bar' id='offBar'><span>与电视的连接已中断（电视可能已手动停止服务或退出应用）</span><button class='btn sm pri' onclick='pingNow(true)'>重试连接</button></div>");

        // Tab 1: 导航与首页
        h.append("<section class='pane on' id='p-nav'>")
                .append(
                        "<div class='card'><div class='ct'><span>导航栏位置与样式</span><span class='badge blue' id='navVisBadge'></span></div>")
                .append(
                        "<div class='row'><select id='navMode'><option value='0'>顶部极简无框顶栏（推荐）</option><option value='1'>左侧悬浮图标轨</option></select></div>")
                .append(
                        "<div class='muted' style='margin-top:8px'>首页与设置始终保留；可按住 ☰ 拖动或点按钮调整导航栏顺序、显隐与名称。</div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>顶部导航栏预览与编辑</span><button class='btn sm' onclick='resetNav()'>恢复默认</button></div>")
                .append("<div class='prev' id='navPrev'></div><div id='navList'></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveNav()'>保存导航栏到电视</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>首页海报来源</span><span class='badge blue' id='posterSrcBadge'></span></div>")
                .append("<div class='muted'>决定电视首页顶部大海报轮播的数据来源，切换后立即同步到电视。</div>")
                .append("<div class='seg'>")
                .append(
                        "<div class='seg-btn' id='psBtn0' data-act='posterSrcPick' data-v='0'><span class='seg-t'>自动拉取（默认）</span><span class='seg-d'>自动拉取近期热门影视高清海报与简介</span></div>")
                .append(
                        "<div class='seg-btn' id='psBtn1' data-act='posterSrcPick' data-v='1'><span class='seg-t'>从订阅源中拉取</span><span class='seg-d'>直接使用当前订阅源首页片单作为大海报</span></div>")
                .append("</div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>首页板块显示与排序</span><span class='badge' id='homeVisBadge'></span></div>")
                .append(
                        "<div class='muted'>顶部海报推荐固定在最上方，片源片库固定在底部；中间推荐榜单支持自由排序与显隐（隐藏「近期热剧」时「未完待续」自动铺满整行，至少保留 1 个可见板块）。</div>")
                .append("<div id='homeSecList'></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveHomeSections()'>保存首页板块到电视</button><button class='btn' onclick='resetHomeSections()'>恢复默认</button></div></div>")
                .append("</section>");

        // Tab 2: 网盘与盘搜
        h.append("<section class='pane' id='p-netdisk'>")
                .append(
                        "<div class='card'><div class='ct'><span>网盘优先排序</span><button class='btn sm' onclick='resetDriveOrder()'>恢复默认</button></div>")
                .append("<div class='muted'>决定详情页网盘线路与盘搜结果的优先排列顺序（排在越前越优先）。</div>")
                .append("<div id='driveOrderList'></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveDriveOrder()'>保存网盘优先顺序</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>网盘搜索排序与自动提取</span><button class='btn sm' onclick='resetPanOrder()'>恢复默认顺序</button></div>")
                .append(
                        "<div class='kv'><div><div>自动从订阅源提取盘搜站点</div><div class='muted'>将订阅中专职盘搜源自动归入盘搜标签页</div></div><div class='sw' id='swAutoExt' onclick='togglePanFlag(\"autoExtract\")'></div></div>")
                .append(
                        "<div class='kv'><div><div>归入 4K 网盘影视站（如玩偶/木偶）</div><div class='muted'>开启后此类网盘影视站同时参与盘搜</div></div><div class='sw' id='swIncVod' onclick='togglePanFlag(\"includeNetdiskVod\")'></div></div>")
                .append(
                        "<div class='muted' style='margin-top:6px'>调整下方盘搜源顺序并控制启停，电视端「盘搜」将严格按此顺序并发检索：</div>")
                .append("<div id='panOrderList'></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='savePanOrder()'>保存网盘搜索顺序</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>PanSou 服务地址配置</span><span class='badge' id='pansouCnt'></span></div>")
                .append("<div id='pansouList'></div>")
                .append("<label class='lbl'>新增 PanSou 服务地址（支持自建 / 公开 PanSou）</label>")
                .append(
                        "<input type='text' id='psUrl' placeholder='例如：pansou.example:8888 或你的 PanSou 域名'/>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>显示名称（可选）</label><input type='text' id='psName' placeholder='家庭 NAS PanSou'/></div>")
                .append(
                        "<div><label class='lbl'>限定网盘（可选，逗号分隔）</label><input type='text' id='psTypes' placeholder='quark,uc,baidu,aliyun'/></div></div>")
                .append("<label class='lbl'>认证信息（可选：Bearer Token 或 用户名:密码）</label>")
                .append("<input type='text' id='psAuth' placeholder='无认证留空'/>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='addPanSou()'>添加并启用</button><button class='btn' onclick='testPanSou()'>测试连接</button></div>")
                .append("<div class='probe-box' id='psProbe'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>自定义盘搜接口（GET / POST / JSON）</span><span class='badge' id='panApiCnt'></span></div>")
                .append("<div id='panApiList'></div>")
                .append(
                        "<label class='lbl'>接口名称</label><input type='text' id='paName' placeholder='例如：自建聚合盘搜'/>")
                .append("<label class='lbl'>接口地址模板（支持 {wd} {page}）或直接粘贴 JSON 批量导入</label>")
                .append(
                        "<textarea id='paUrl' placeholder='填写接口完整地址模板（含 {wd}），或粘贴接口 JSON 数组批量导入'></textarea>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>请求方式</label><select id='paMethod'><option value='GET'>GET</option><option value='POST'>POST</option></select></div>")
                .append(
                        "<div><label class='lbl'>自定义请求头（可选）</label><input type='text' id='paHeaders' placeholder='Authorization: Bearer xxx'/></div></div>")
                .append(
                        "<label class='lbl'>POST 请求体模板（可选）</label><input type='text' id='paBody' placeholder='{\"kw\":\"{wd}\",\"page\":{page}}'/>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='addCustomPanApi()'>添加 / JSON 导入</button><button class='btn' onclick='testCustomPanApi()'>测试接口</button></div>")
                .append("<div class='probe-box' id='paProbe'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>AList v3 媒体库挂载</span><span class='badge' id='alistCnt'></span></div>")
                .append("<div id='alistList'></div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>AList 服务地址（必填）</label><input type='text' id='alUrl' placeholder='alist.example:5244'/></div>")
                .append(
                        "<div><label class='lbl'>显示名称（可选）</label><input type='text' id='alName' placeholder='家庭影音 AList'/></div></div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>根目录（默认 /）</label><input type='text' id='alRoot' value='/'/></div>")
                .append(
                        "<div><label class='lbl'>用户名（游客可留空）</label><input type='text' id='alUser'/></div></div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>登录密码（可选）</label><input type='password' id='alPass'/></div>")
                .append(
                        "<div><label class='lbl'>永久 Token（可选，优先于密码）</label><input type='password' id='alToken'/></div></div>")
                .append(
                        "<label class='lbl'>目录访问密码（可选）</label><input type='password' id='alDirPass'/>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='addAlist()'>测试并挂载 AList</button></div>")
                .append("<div class='probe-box' id='alProbe'></div></div>")
                .append("</section>");

        // Tab 3: 弹幕与在线字幕
        h.append("<section class='pane' id='p-danmu'>")
                .append(
                        "<div class='card'><div class='ct'><span>在线字幕 API（射手网 / OpenSubtitles / 自定义）</span><span class='badge blue' id='subApiBadge'></span></div>")
                .append(
                        "<div class='muted'>配置后可在电视播放器「字幕」菜单中一键在线搜索并挂载中英字幕（支持自动解压 ZIP 与 GB18030/UTF-16 转码）。已保存的密钥留空保持不变。</div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>射手网 (ASSRT) Token</label><input type='password' id='subAssrt' placeholder='留空保持不变'/></div>")
                .append(
                        "<div><label class='lbl'>OpenSubtitles API Key</label><input type='password' id='subOsKey' placeholder='留空保持不变'/></div></div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>自定义字幕 API 地址（可选，支持 {query}）</label><input type='text' id='subCustUrl' placeholder='留空则不启用自定义接口'/></div>")
                .append(
                        "<div><label class='lbl'>自定义 API Key（可选，留空保持不变）</label><input type='password' id='subCustKey' placeholder='通过 Bearer / X-API-Key 发送'/></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='saveSubApi()'>保存字幕 API</button><button class='btn ok' onclick='testSubApi()'>测试字幕连接</button><button class='btn dan' onclick='clearSubApi()'>清空配置</button></div>")
                .append("<div class='probe-box' id='subProbe'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>弹幕服务（兼容 huangxd-/danmu_api）</span><span class='badge blue' id='dmSrvBadge'></span></div>")
                .append(
                        "<div class='muted'>支持自建弹弹play Open API v2 及 huangxd-/danmu_api（格式为 域名/你的TOKEN，每行一个，最多 8 个）。填写完整地址后可一键测试连接。</div>")
                .append("<label class='lbl'>自定义弹幕服务地址（每行一个）</label>")
                .append(
                        "<textarea id='dmUrls' placeholder='每行一个弹幕服务地址（如使用 danmu_api 请包含 /{TOKEN}）'></textarea>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>AppId（可选，官方/鉴权服务用）</label><input type='text' id='dmAppId' placeholder='留空表示免签/Token 路径鉴权'/></div>")
                .append(
                        "<div><label class='lbl'>AppSecret（可选，留空不修改）</label><input type='password' id='dmAppSecret' placeholder='已配置时留空保持不变'/></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='saveDanmuConfig()'>保存弹幕配置</button><button class='btn ok' onclick='testDanmuServers()'>一键测试连接</button></div>")
                .append("<div class='probe-box' id='dmProbe'></div></div>")
                .append("<div class='card'><div class='ct'><span>弹幕外观与显示参数</span></div>")
                .append(
                        "<div class='kv'><span>启用在线弹幕</span><div class='sw' id='swDmEnabled' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>播放时默认开启弹幕</span><div class='sw' id='swDmDefault' onclick='toggleSw(this)'></div></div>")
                .append("<div class='grid2'>")
                .append(
                        "<div><label class='lbl'>显示区域</label><select id='dmArea'><option value='0.25'>1/4 屏</option><option value='0.5'>半屏（推荐）</option><option value='0.75'>3/4 屏</option><option value='1'>全屏</option></select></div>")
                .append(
                        "<div><label class='lbl'>最大行数</label><select id='dmRows'><option value='3'>3 行（清爽）</option><option value='5'>5 行</option><option value='6'>6 行（标准）</option><option value='8'>8 行（密集）</option></select></div>")
                .append(
                        "<div><label class='lbl'>弹幕字号</label><select id='dmFont'><option value='20'>小 (20sp)</option><option value='24'>标准 (24sp)</option><option value='28'>大 (28sp)</option><option value='32'>特大 (32sp)</option></select></div>")
                .append(
                        "<div><label class='lbl'>弹幕速度</label><select id='dmSpeed'><option value='0.75'>慢 (0.75x)</option><option value='1'>标准 (1.0x)</option><option value='1.25'>较快 (1.25x)</option><option value='1.5'>快 (1.5x)</option></select></div>")
                .append(
                        "<div><label class='lbl'>透明度</label><select id='dmOpacity'><option value='0.4'>40%</option><option value='0.65'>65%</option><option value='0.85'>85%（推荐）</option><option value='1'>100%</option></select></div>")
                .append(
                        "<div><label class='lbl'>时间偏移（秒，如 -1.5 或 +2）</label><input type='number' step='0.5' id='dmOffset' value='0'/></div>")
                .append("</div>")
                .append(
                        "<div class='kv'><span>显示滚动弹幕</span><div class='sw' id='swDmScroll' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>显示顶部弹幕</span><div class='sw' id='swDmTop' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>显示底部弹幕</span><div class='sw' id='swDmBottom' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveDanmuConfig()'>保存弹幕参数到电视</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>弹幕屏蔽词与正则规则</span><span class='badge' id='dmBlkCnt'></span></div>")
                .append("<div class='muted'>每行一条规则；普通关键词直接输入，正则表达式用 re: 开头（如 re:剧透|广告）。</div>")
                .append(
                        "<textarea id='dmNewRules' placeholder='输入要屏蔽的关键词或 re:正则，支持一次粘贴多行'></textarea>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='addDanmuBlockRules()'>添加屏蔽规则</button><button class='btn dan' onclick='clearDanmuBlockRules()'>清空全部</button></div>")
                .append("<div id='dmBlkList'></div></div>")
                .append("</section>");

        // Tab 4: 直播管理
        h.append("<section class='pane' id='p-live'>")
                .append(
                        "<div class='card'><div class='ct'><span>自定义直播源（M3U / TXT / JSON）</span><span class='badge' id='liveCustomCnt'></span></div>")
                .append("<div id='liveCustomList'></div>")
                .append("<label class='lbl'>新增直播源网址或直接粘贴 M3U / TXT 频道列表</label>")
                .append(
                        "<input type='text' id='liveAddName' placeholder='直播源名称（可选）' style='margin-bottom:6px'/>")
                .append(
                        "<textarea id='liveAddContent' placeholder='粘贴直播源网址，或直接粘贴 #EXTM3U / #genre# 频道内容'></textarea>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='addLiveSource()'>验证并添加直播源</button>")
                .append(
                        "<label class='btn'>选择本地 M3U/TXT 文件<input type='file' id='liveFileIn' accept='.m3u,.m3u8,.txt,.json,text/*' style='display:none' onchange='uploadLiveFile(this)'/></label></div>")
                .append("<div class='probe-box' id='liveProbe'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>订阅自带直播源开关</span><span class='badge' id='liveSubCnt'></span></div>")
                .append(
                        "<div class='muted'>停用仅隐藏直播频道，不会删除点播订阅源。</div><div id='liveSubList'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>直播频道分组排序（触控排台）</span><button class='btn sm' onclick='loadLiveGroups()'>加载分组</button></div>")
                .append("<div class='muted'>选择分组后，可按住 ☰ 拖动或点按钮排台，立即同步到电视直播列表。</div>")
                .append(
                        "<div class='row' style='margin-top:8px'><select id='liveGrpSelect' onchange='loadLiveGroupChannels()' style='flex:1'><option value=''>点「加载分组」读取当前直播频道分组…</option></select></div>")
                .append("<div id='liveChList'></div>")
                .append(
                        "<div class='acts' id='liveChActs' style='display:none'><button class='btn pri' style='flex:1' onclick='saveLiveChannelOrder()'>保存本组排台到电视</button><button class='btn' onclick='resetLiveChannelOrder()'>恢复本组默认</button></div></div>")
                .append("<div class='card'><div class='ct'><span>直播进阶参数</span></div>")
                .append(
                        "<label class='lbl'>EPG 节目单地址（.xml / .xml.gz）</label><input type='text' id='lvEpg'/>")
                .append(
                        "<label class='lbl'>udpxy / rtp2httpd 组播转单播网关</label><input type='text' id='lvUdpxy'/>")
                .append(
                        "<div class='kv'><span>直播优先最高画质与 IPv6</span><div class='sw' id='swLvHq' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>同名频道合并多线路</span><div class='sw' id='swLvMergeSame' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>跨源同名频道智能聚合</span><div class='sw' id='swLvMergeAll' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>进入直播自动续播上次频道</span><div class='sw' id='swLvAutoPlay' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveLivePrefs()'>保存直播参数</button></div></div>")
                .append("</section>");

        // Tab 5: 壁纸与备份
        h.append("<section class='pane' id='p-backup'>")
                .append(
                        "<div class='card'><div class='ct'><span>电视首页壁纸与背景氛围</span><span class='badge blue' id='wpModeBadge'></span></div>")
                .append("<img id='wpPreview' class='wp-prev' alt='当前电视壁纸'/>")
                .append("<div class='acts'>")
                .append(
                        "<label class='btn pri' style='flex:1'>从手机相册选图上传<input type='file' id='wpFileIn' accept='image/*' style='display:none' onchange='uploadWallpaperFile(this)'/></label>")
                .append("<button class='btn' onclick='resetWallpaper()'>恢复默认背景</button></div>")
                .append("<label class='lbl'>或粘贴网络图片地址导入壁纸</label>")
                .append(
                        "<div class='row nowrap'><input type='text' id='wpUrlIn' placeholder='输入高清 JPG / PNG / WebP 图片地址' style='flex:1'/><button class='btn pri' onclick='importWallpaperUrl()'>拉取应用</button></div>")
                .append("<div class='grid2' style='margin-top:8px'>")
                .append(
                        "<div><label class='lbl'>背景模式</label><select id='wpBgMode'><option value='0'>柔光主题（默认）</option><option value='1'>自定义壁纸</option><option value='2'>纯黑极简</option></select></div>")
                .append(
                        "<div><label class='lbl'>氛围 / 柔光强度（0-100%）</label><input type='number' id='wpAmbient' min='0' max='100' value='80'/></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveWallpaperPrefs()'>保存背景外观设置</button></div></div>")
                .append("<div class='card'><div class='ct'><span>配置与偏好备份导出</span></div>")
                .append(
                        "<div class='muted'>导出电视全部订阅源、设置偏好、导航与板块配置（不含插件单独保存的网盘登录状态）。微信内若无法直接保存文件，推荐点「微信一键复制备份文本」发送给文件传输助手保存，或点右上角「…」在系统浏览器中下载。</div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='downloadBackupFile()'>下载备份文件 (.json)</button><button class='btn ok' style='flex:1' onclick='copyBackupJson()'>微信一键复制备份文本</button></div>")
                .append(
                        "<textarea id='bakCopyBox' readonly style='display:none;margin-top:8px;min-height:96px'></textarea></div>")
                .append("<div class='card'><div class='ct'><span>配置与偏好导入还原</span></div>")
                .append("<div class='muted'>支持从手机选择备份 .json 文件上传，或直接粘贴之前复制的备份文本还原（网盘账号保持不变）。</div>")
                .append(
                        "<div class='acts'><label class='btn pri' style='flex:1'>选择手机本地备份文件 (.json)<input type='file' id='bakFileIn' accept='.json,application/json,text/plain' style='display:none' onchange='uploadBackupFile(this)'/></label></div>")
                .append("<label class='lbl'>或直接粘贴备份 JSON 文本</label>")
                .append(
                        "<textarea id='bakPasteIn' placeholder='粘贴 Marco Movie 备份 JSON 文本'></textarea>")
                .append(
                        "<div class='acts'><button class='btn ok' style='flex:1' onclick='restoreBackupText()'>验证并还原到电视</button></div></div>")
                .append("</section>");

        // Tab 6: 同步与 Emby
        h.append("<section class='pane' id='p-sync'>")
                .append(
                        "<div class='card'><div class='ct'><span>WebDAV 多端云同步</span><span class='badge blue' id='wdStatusBadge'></span></div>")
                .append(
                        "<div class='muted' id='wdSummaryTxt'>支持坚果云 / Nextcloud / Alist / 群晖 WebDAV，同步观看历史、收藏与公共订阅源（密码单向安全加密写入电视，绝不回传明文）。</div>")
                .append(
                        "<label class='lbl'>WebDAV 服务器地址</label><input type='text' id='wdUrl' placeholder='例如：dav.jianguoyun.com/dav/'/>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>账号 / 用户名</label><input type='text' id='wdUser'/></div>")
                .append(
                        "<div><label class='lbl'>应用密码（留空保持已存密码）</label><input type='password' id='wdPass' placeholder='输入新密码或留空不变'/></div></div>")
                .append(
                        "<div class='kv'><span>开启自动云同步</span><div class='sw' id='swWdAuto' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>同步订阅源</span><div class='sw' id='swWdSubs' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='kv'><span>同步观看历史与收藏</span><div class='sw' id='swWdHist' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='saveWebdav(false)'>保存 WebDAV 配置</button><button class='btn ok' style='flex:1' onclick='saveWebdav(true)'>保存并立即同步</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>Emby 媒体库管理</span><span class='badge' id='embyCnt'></span></div>")
                .append("<div id='embyList'></div>")
                .append(
                        "<div class='muted' style='margin-top:10px'>新增或重新连接 Emby 服务器（直接由电视验证登录并加密保存会话，密码不落盘）：</div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>协议</label><select id='emProto'><option value='http'>HTTP (默认 8096)</option><option value='https'>HTTPS (默认 443)</option></select></div>")
                .append(
                        "<div><label class='lbl'>显示名称（可选）</label><input type='text' id='emName' placeholder='家庭 Emby'/></div></div>")
                .append(
                        "<label class='lbl'>服务器地址 / 域名 / IP（支持粘贴完整地址）</label><input type='text' id='emHost' placeholder='emby.example 或局域网主机 IP'/>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>端口（可选）</label><input type='text' id='emPort' placeholder='8096'/></div>")
                .append(
                        "<div><label class='lbl'>子路径（可选）</label><input type='text' id='emPath' placeholder='/emby'/></div></div>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>用户名（必填）</label><input type='text' id='emUser'/></div>")
                .append(
                        "<div><label class='lbl'>密码（无密码留空）</label><input type='password' id='emPass'/></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' onclick='connectEmby()'>验证并连接 Emby</button></div>")
                .append("<div class='probe-box' id='emProbe'></div></div>")
                .append("</section>");

        // Tab 7: 多仓管理
        h.append("<section class='pane' id='p-subs'>")
                .append("<div class='card'><div class='ct'><span>多仓订阅导入（每行一个地址）</span></div>")
                .append("<textarea id='subUrls' placeholder='每行输入一个订阅地址，或「名称,地址」'></textarea>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='importSubs(true)'>追加导入</button><button class='btn' onclick='importSubs(false)'>覆盖导入</button><button class='btn' onclick='refreshAllSubs()'>全部更新</button></div></div>")
                .append(
                        "<div class='card' id='depotsCard' style='display:none'><div class='ct'><span>当前多仓子仓库</span></div><div id='depotsList'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>已添加的多仓订阅（支持拖拽排序与源编辑）</span><span class='badge' id='subsCnt'></span></div>")
                .append(
                        "<div class='muted'>按住 ☰ 拖动或点置顶/上下移调整订阅源优先级；点「编辑源」可修改名称与订阅地址，点「单站启停」可独立管理订阅内线路。</div>")
                .append("<div id='subsList'></div>")
                .append(
                        "<div class='acts' id='subsOrdActs' style='display:none'><button class='btn pri' style='flex:1' id='btnSaveSubOrd' onclick='saveSubOrder()'>保存订阅源排序到电视</button></div></div>")
                .append("</section>");

        // Tab 8: 源管理
        h.append("<section class='pane' id='p-sites'>")
                .append(
                        "<div class='card'><div class='ct'><span>搜索分组管理（自选站点线路 · 搜索按分组拉取）</span><span class='badge blue' id='sgActiveBadge'>全部分组</span></div>")
                .append(
                        "<div class='muted'>将已添加源中自己常用的站点线路自由组合成多个分组；设为默认搜索分组后，电视搜索时将只在该分组内拉取资源。</div>")
                .append(
                        "<div class='row' style='margin-top:8px'><input type='text' id='sgNewName' placeholder='新分组名称（如：主力4K、高速秒播）' style='flex:1'/><button class='btn pri' onclick='createSearchGroup()'>新建分组</button></div>")
                .append("<div id='sgList' style='margin-top:8px'></div>")
                .append(
                        "<div class='acts'><button class='btn' onclick='setActiveSearchGroup(\"\")'>恢复搜索全部站点</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>线路搜索、分组筛选与排序</span><span class='badge' id='sitesCnt'></span></div>")
                .append(
                        "<div class='row'><input type='text' id='siteQ' placeholder='搜索片源名称 / 分组 / API…' oninput='SITE_LIMIT=150;renderSites()'/></div>")
                .append("<div class='chips' id='siteGrpBar' style='margin-top:8px'></div>")
                .append(
                        "<div class='muted' style='margin-top:6px'>按住 ☰ 拖动或点置顶/上下移调整线路排序（支持在当前分组内局部排位），点「编辑线路」可可视化修改名称、分组、API、解析地址、扩展参数与搜索开关。</div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='flex:1' id='btnSaveSiteOrd' onclick='saveSiteOrder()'>保存线路排序到电视</button><button class='btn' onclick='resetSiteOrder()'>恢复默认排序</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>全部片源线路</span><span class='badge blue' id='siteDirtyBadge' style='display:none'>顺序已改·待保存</span></div>")
                .append("<div id='sitesList'></div>")
                .append(
                        "<div class='acts' id='siteMoreWrap' style='display:none'><button class='btn' style='flex:1' onclick='loadMoreSites()'>展开更多线路</button></div></div>")
                .append(
                        "<div class='card' id='remCard' style='display:none'><div class='ct'><span>已停用片源</span><button class='btn sm' data-act='siteRestoreAll'>全部恢复</button></div><div id='remList'></div></div>")
                .append("</section>");

        // Tab 9: 一键核验与清理
        h.append("<section class='pane' id='p-health'>")
                .append(
                        "<div class='card'><div class='ct'><span>一键核验全部站点</span><span class='badge' id='vState'>空闲</span></div>")
                .append("<div class='muted' id='vMsg'>逐一探测源可达性，自动识别空源、超时源与异常源。</div>")
                .append("<div class='bar'><i id='vBar'></i></div>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='verifyAct(\"start\")'>开始一键核验</button><button class='btn' onclick='verifyAct(\"stop\")'>停止</button><button class='btn dan' onclick='cleanAct(\"failedSites\")'>一键清理失效源</button></div>")
                .append("<div id='vList'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>内置缓存管理与清理</span><span class='badge' id='cTotal'></span></div>")
                .append("<div id='cStats'></div>")
                .append("<div class='grid2' style='margin-top:8px'>")
                .append(
                        "<div><label class='lbl'>自动清理策略</label><select id='cAutoMode'><option value='0'>仅手动</option><option value='1'>超上限自动清理（推荐）</option><option value='2'>每次启动清理</option><option value='3'>每 3 天自动清理</option><option value='4'>每 7 天自动清理</option></select></div>")
                .append(
                        "<div><label class='lbl'>缓存空间上限</label><select id='cLimitMb'><option value='0'>不限制</option><option value='128'>128 MB</option><option value='256'>256 MB（推荐）</option><option value='512'>512 MB</option><option value='1024'>1024 MB</option></select></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' onclick='saveCachePolicy()'>保存缓存策略</button><button class='btn' onclick='cleanAct(\"posters\")'>清理封面</button><button class='btn' onclick='cleanAct(\"artwork\")'>清理剧照/艺术字</button><button class='btn' onclick='cleanAct(\"snapshots\")'>清理片单快照</button><button class='btn' onclick='cleanAct(\"media\")'>清理播放缓存</button><button class='btn dan' onclick='cleanAct(\"caches\")'>一键清理全部缓存</button></div></div>")
                .append("</section>");

        // Tab 10: 全部设置
        h.append("<section class='pane' id='p-settings'>")
                .append("<div class='card'><div class='ct'><span>TMDB 高清剧照与官方艺术字</span></div>")
                .append(
                        "<label class='lbl'>TMDB API Key / Read Access Token</label><input type='text' id='s_tmdb_api_key' placeholder='支持 v3 API Key 或 v4 Bearer Token'/>")
                .append(
                        "<div class='grid2'><div><label class='lbl'>API 反代地址（可选）</label><input type='text' id='s_tmdb_api_proxy'/></div><div><label class='lbl'>图片反代地址（可选）</label><input type='text' id='s_tmdb_image_proxy'/></div></div>")
                .append(
                        "<div class='acts'><button class='btn' onclick='testTmdb()'>测试 TMDB 连接</button></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>数据源与搜索</span></div><div id='setSrc'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>播放与解码</span></div><div id='setPlay'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>字幕与音轨</span></div><div id='setSub'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>外观与遥控</span></div><div id='setUi'></div></div>")
                .append(
                        "<div class='card'><div class='ct'><span>更新通道</span></div><div id='setSync'></div></div>")
                .append(
                        "<div class='acts'><button class='btn pri' style='width:100%;padding:12px' onclick='saveSettings()'>保存全部设置到电视</button></div>")
                .append("</section>");

        h.append("</div>")
                // Modal 1: Subscription Source Editor
                .append(
                        "<div class='modal-mask' id='subEditModal' onclick='if(event.target===this)closeModal(\"subEditModal\")'><div class='modal-sheet'>")
                .append(
                        "<div class='modal-head'><div class='modal-title'>编辑订阅源</div><button class='btn sm' onclick='closeModal(\"subEditModal\")'>关闭</button></div>")
                .append("<input type='hidden' id='subEdId'/>")
                .append(
                        "<label class='lbl'>订阅源名称</label><input type='text' id='subEdName' placeholder='输入订阅源显示名称'/>")
                .append("<label class='lbl'>订阅源地址（修改在线地址后将自动重新拉取校验，保留原订阅 ID 与历史记录）</label>")
                .append("<input type='text' id='subEdOrigin' placeholder='订阅网络地址（本地导入源留空仅改名）'/>")
                .append(
                        "<div class='acts' style='margin-top:14px'><button class='btn pri' style='flex:1' onclick='submitSubEdit()'>保存订阅源修改</button><button class='btn' onclick='closeModal(\"subEditModal\")'>取消</button></div>")
                .append("</div></div>")
                // Modal 2: Per-subscription Sites Toggle
                .append(
                        "<div class='modal-mask' id='subSitesModal' onclick='if(event.target===this)closeModal(\"subSitesModal\")'><div class='modal-sheet'>")
                .append(
                        "<div class='modal-head'><div class='modal-title' id='subSitesTitle'>单站线路启停</div><button class='btn sm' onclick='closeModal(\"subSitesModal\")'>关闭</button></div>")
                .append(
                        "<input type='text' id='subSitesQ' placeholder='搜索该订阅内线路…' oninput='renderSubSitesModal()'/>")
                .append("<div id='subSitesBody' style='margin-top:8px'></div>")
                .append("</div></div>")
                // Modal 3: Full Line/Site Editor
                .append(
                        "<div class='modal-mask' id='siteEditModal' onclick='if(event.target===this)closeModal(\"siteEditModal\")'><div class='modal-sheet'>")
                .append(
                        "<div class='modal-head'><div class='modal-title' id='siteEdTitle'>编辑线路</div><button class='btn sm' onclick='closeModal(\"siteEditModal\")'>关闭</button></div>")
                .append("<input type='hidden' id='siteEdKey'/>")
                .append(
                        "<label class='lbl'>线路名称（必填）</label><input type='text' id='siteEdName' placeholder='输入线路显示名称'/>")
                .append(
                        "<label class='lbl'>所属分组</label><input type='text' id='siteEdGroup' placeholder='默认分组'/>")
                .append("<div class='chips' id='siteEdGrpChips' style='margin-top:4px'></div>")
                .append(
                        "<label class='lbl'>接口地址 / Spider API（必填）</label><input type='text' id='siteEdApi' placeholder='输入 API 地址或 csp_ 标识'/>")
                .append(
                        "<label class='lbl'>解析地址 PlayUrl（可选）</label><input type='text' id='siteEdPlayUrl' placeholder='留空使用直连或全局解析'/>")
                .append(
                        "<label class='lbl'>扩展参数 Ext（可选，支持 JSON 或规则地址）</label><textarea id='siteEdExt' placeholder='自定义扩展参数或 JSON 配置'></textarea>")
                .append(
                        "<div class='kv' style='margin-top:6px'><div><div>允许参与全站聚合搜索</div><div class='muted'>关闭后仅手动浏览该线路，不参与全站搜片</div></div><div class='sw' id='swSiteSearch' onclick='toggleSw(this)'></div></div>")
                .append(
                        "<div class='acts' style='margin-top:14px'><button class='btn pri' style='flex:1' onclick='submitSiteEdit()'>保存线路修改</button><button class='btn dan' id='btnSiteResetOv' style='display:none' onclick='resetSiteOverrideFromModal()'>恢复原始配置</button><button class='btn' onclick='closeModal(\"siteEditModal\")'>取消</button></div>")
                .append("</div></div>")
                // Modal 4: Search Group Members Multi-Select
                .append(
                        "<div class='modal-mask' id='sgMembersModal' onclick='if(event.target===this)closeModal(\"sgMembersModal\")'><div class='modal-sheet'>")
                .append(
                        "<div class='modal-head'><div class='modal-title' id='sgMemTitle'>选择分组站点线路</div><button class='btn sm' onclick='closeModal(\"sgMembersModal\")'>关闭</button></div>")
                .append(
                        "<input type='text' id='sgMemQ' placeholder='搜索站点名称或来源分组…' oninput='renderSgMembersModal()'/>")
                .append(
                        "<div class='acts' style='margin-top:6px'><button class='btn sm' onclick='sgToggleAllVisible(true)'>全选当前列表</button><button class='btn sm' onclick='sgToggleAllVisible(false)'>取消当前列表</button><span class='badge blue' id='sgMemCnt'>已选 0 条</span></div>")
                .append(
                        "<div id='sgMemList' style='margin-top:8px;max-height:50vh;overflow:auto'></div>")
                .append(
                        "<div class='acts' style='margin-top:12px'><button class='btn pri' style='flex:1' onclick='saveSgMembers(true)'>保存并设为当前搜索分组</button><button class='btn' onclick='saveSgMembers(false)'>仅保存</button></div>")
                .append("</div></div>")
                .append("<div class='toast' id='toast'></div><script>");
        h.append("const BASE=").append(jsQuote(basePath)).append(";\n");
        appendScript(h);
        h.append("</script></body></html>");
        return h.toString();
    }

    private static void appendScript(StringBuilder h) {
        h.append(
                        "let ST={},NAV=[],HOME_SEC=[],DRIVES=[],PAN_ORD=[],DM_BLK=[],LIVE_CHS=[],LIVE_GRP='',LIVE_MERGED=false,SUBS=[],SUBS_DIRTY=false,SITES=[],SITES_VIEW=[],SITE_GRP='',SITE_DIRTY=false,SITE_LIMIT=150,SUB_SITES_CUR={subId:'',sites:[]},SEARCH_GROUPS=[],ACTIVE_SEARCH_SCOPE='',SG_EDIT={id:'',name:'',keys:new Set()},VTMR=null,PING_FAIL=0;\n")
                .append("const $=id=>document.getElementById(id);\n")
                .append(
                        "const esc=s=>String(s==null?'':s).replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]));\n")
                .append(
                        "const toast=m=>{const t=$('toast');t.textContent=m;t.classList.add('show');clearTimeout(t._tm);t._tm=setTimeout(()=>t.classList.remove('show'),2600)};\n")
                .append("const toggleSw=el=>el.classList.toggle('on');\n")
                .append(
                        "const setSw=(id,v)=>{const el=$(id);if(el)el.classList.toggle('on',!!v)};\n")
                .append(
                        "const getSw=id=>{const el=$(id);return !!(el&&el.classList.contains('on'))};\n")
                .append(
                        "if(/MicroMessenger/i.test(navigator.userAgent||'')){$('wxTip').style.display='block';}\n")
                .append(
                        "function setOnline(ok){const p=$('connPill'),t=$('connTxt'),o=$('offBar');if(ok){PING_FAIL=0;p.classList.remove('off');t.textContent='持久在线';o.style.display='none';}else{p.classList.add('off');t.textContent='连接断开';o.style.display='flex';}}\n")
                .append(
                        "async function api(p,b,raw){const opt=b!==undefined?{method:'POST',headers:{'Content-Type':raw?'application/json; charset=utf-8':'application/json'},body:raw?b:JSON.stringify(b)}:{};let r;try{r=await fetch(BASE+'/api/'+p,opt);}catch(err){setOnline(false);throw new Error('与电视连接失败，请确认同处局域网');}if(!r.ok){if(r.status===410)setOnline(false);let msg='HTTP '+r.status;try{const j=await r.json();if(j&&j.error)msg+=' ('+j.error+')';}catch(e){}throw new Error(msg);}setOnline(true);return await r.json();}\n")
                .append(
                        "async function safeRun(fn,probeId){try{return await fn();}catch(e){const m=e&&e.message?e.message:'操作失败';toast(m);if(probeId){const b=$(probeId);if(b){b.style.display='block';b.textContent='✕ '+m;}}return null;}}\n")
                .append(
                        "async function pingNow(reload){try{const r=await fetch(BASE+'/api/ping',{cache:'no-store'});if(!r.ok)throw new Error();const j=await r.json();if(j&&j.ok){setOnline(true);if(reload)load();return;}}catch(e){PING_FAIL++;if(PING_FAIL>=2||reload)setOnline(false);}}\n")
                .append("setInterval(()=>{if(!document.hidden)pingNow(false);},25000);\n")
                .append(
                        "document.addEventListener('visibilitychange',()=>{if(!document.hidden)pingNow(false);});\n")
                .append(
                        "function switchTab(id,updateHash){const btn=document.querySelector('.tab[data-t=\"'+id+'\"]');if(!btn)return;document.querySelectorAll('.tab').forEach(x=>x.classList.toggle('on',x===btn));document.querySelectorAll('.pane').forEach(x=>x.classList.toggle('on',x.id==='p-'+id));try{btn.scrollIntoView({behavior:'smooth',inline:'center',block:'nearest'});}catch(e){}if(updateHash){try{history.replaceState(null,'','#tab='+id);}catch(e){}}if(id==='live'&&!LIVE_GRP&&$('liveGrpSelect').options.length<=1){loadLiveGroups();}}\n")
                .append(
                        "document.querySelectorAll('.tab').forEach(b=>b.onclick=()=>switchTab(b.dataset.t,true));\n")
                .append(
                        "function applyHashTab(){const m=(location.hash||'').match(/tab=([a-z0-9_-]+)/i);if(m&&m[1])switchTab(m[1],false);}\n")
                .append("window.addEventListener('hashchange',applyHashTab);\n")

                // WeChat-safe live DOM drag reorder (never destroys active dragged node
                // mid-gesture!)
                .append(
                        "function wireTouchDrag(containerId,arr,onDone,canDragFn){const box=$(containerId);if(!box)return;box.querySelectorAll('.drag-h').forEach(h=>{const startDrag=(clientY,useTouch)=>{const row=h.closest('.item');if(!row)return;const rowsNow=()=>[...box.querySelectorAll(':scope > .item')];let cur=rowsNow().indexOf(row);if(cur<0)return;if(canDragFn&&!canDragFn(cur))return;row.classList.add('dragging');const onMove=y=>{const rows=rowsNow();for(let k=0;k<rows.length;k++){if(canDragFn&&!canDragFn(k))continue;const rc=rows[k].getBoundingClientRect();if(y>=rc.top&&y<=rc.bottom&&k!==cur){const it=arr.splice(cur,1)[0];arr.splice(k,0,it);if(k<cur)box.insertBefore(row,rows[k]);else box.insertBefore(row,rows[k].nextSibling);cur=k;break;}}};const pMove=ev=>onMove(ev.clientY);const tMove=ev=>{if(ev.touches&&ev.touches[0]){ev.preventDefault();onMove(ev.touches[0].clientY);}};const end=()=>{row.classList.remove('dragging');if(useTouch){window.removeEventListener('touchmove',tMove);window.removeEventListener('touchend',end);window.removeEventListener('touchcancel',end);}else{window.removeEventListener('pointermove',pMove);window.removeEventListener('pointerup',end);window.removeEventListener('pointercancel',end);}onDone();};if(useTouch){window.addEventListener('touchmove',tMove,{passive:false});window.addEventListener('touchend',end);window.addEventListener('touchcancel',end);}else{window.addEventListener('pointermove',pMove);window.addEventListener('pointerup',end);window.addEventListener('pointercancel',end);}};if(window.PointerEvent){h.onpointerdown=e=>{e.preventDefault();startDrag(e.clientY,false);};}else{h.ontouchstart=e=>{if(e.touches&&e.touches[0]){e.preventDefault();startDrag(e.touches[0].clientY,true);}};}});}\n")

                // Single delegated click handler for ALL dynamic list buttons (zero XSS/injection!)
                .append(
                        "document.addEventListener('click',ev=>{const el=ev.target.closest('[data-act]');if(!el)return;const a=el.dataset.act,d=el.dataset;")
                .append(
                        "if(a==='navTog'){togNav(+d.i);}else if(a==='navMv'){mvArr(NAV,+d.i,+d.to,renderNav);}")
                .append("else if(a==='posterSrcPick'){saveHomePosterSource(+d.v);}")
                .append(
                        "else if(a==='homeTog'){togHomeSec(+d.i);}else if(a==='homeMv'){mvHomeSec(+d.i,+d.to);}")
                .append("else if(a==='drvMv'){mvArr(DRIVES,+d.i,+d.to,renderDriveOrder);}")
                .append("else if(a==='panMv'){mvArr(PAN_ORD,+d.i,+d.to,renderPanOrder);}")
                .append(
                        "else if(a==='extTog'){ndAct({action:'toggleExtracted',key:d.key,enabled:d.en==='1'});}")
                .append(
                        "else if(a==='psTog'){ndAct({action:'togglePanSou',id:d.id,enabled:d.en==='1'});}")
                .append(
                        "else if(a==='psDel'){if(confirm('确定删除该 PanSou 配置？'))ndAct({action:'deletePanSou',id:d.id});}")
                .append(
                        "else if(a==='paTog'){ndAct({action:'toggleCustomApi',id:d.id,enabled:d.en==='1'});}")
                .append(
                        "else if(a==='paDel'){if(confirm('确定删除该自定义盘搜接口？'))ndAct({action:'deleteCustomApi',id:d.id});}")
                .append(
                        "else if(a==='alDel'){if(confirm('确定移除该 AList 挂载？'))ndAct({action:'deleteAlist',id:d.id});}")
                .append("else if(a==='dmBlkDel'){delDanmuRule(+d.i);}")
                .append("else if(a==='lvRen'){renLive(+d.i);}")
                .append("else if(a==='lvDel'){delLive(+d.i);}")
                .append("else if(a==='lvSubTog'){togLiveSub(d.id,d.en==='1');}")
                .append("else if(a==='lvChMv'){mvArr(LIVE_CHS,+d.i,+d.to,renderLiveChannels);}")
                .append("else if(a==='emDel'){delEmby(d.api);}")
                .append("else if(a==='subTog'){subAct('toggle',d.id,d.en==='1');}")
                .append("else if(a==='subCur'){subAct('setCurrent',d.id);}")
                .append("else if(a==='subMv'){mvSub(+d.i,+d.to);}")
                .append("else if(a==='subEdit'){openSubEditor(d.id);}")
                .append("else if(a==='subSites'){openSubSitesModal(d.id);}")
                .append("else if(a==='subSiteTog'){toggleSubSite(d.sub,d.key,d.en==='1');}")
                .append("else if(a==='subUpd'){subAct('refresh',d.id);}")
                .append("else if(a==='subDel'){delSub(d.id);}")
                .append("else if(a==='depSw'){switchDepot(+d.i);}")
                .append(
                        "else if(a==='siteGrpPick'){SITE_GRP=d.g||'';SITE_LIMIT=150;renderSites();}")
                .append("else if(a==='siteEdGrpChip'){$('siteEdGroup').value=d.g||'';}")
                .append("else if(a==='siteSel'){siteAct('select',d.key);}")
                .append("else if(a==='sitePref'){siteAct('prefer',d.key);}")
                .append("else if(a==='siteMvLocal'){mvSiteLocal(+d.i,+d.to);}")
                .append("else if(a==='siteEdit'){openSiteEditor(d.key);}")
                .append("else if(a==='siteRem'){siteAct('remove',d.key);}")
                .append("else if(a==='siteRes'){siteAct('restore',d.id);}")
                .append("else if(a==='siteRestoreAll'){siteAct('restoreAll');}")
                .append("else if(a==='sgUse'){setActiveSearchGroup(d.scope||'');}")
                .append("else if(a==='sgMem'){openSgMembersModal(d.id);}")
                .append("else if(a==='sgRen'){renameSearchGroup(d.id);}")
                .append("else if(a==='sgDel'){deleteSearchGroup(d.id);}")
                .append("else if(a==='sgMemTog'){toggleSgMemKey(d.key);}")
                .append("});\n")
                .append("function openModal(id){const m=$(id);if(m)m.classList.add('show');}\n")
                .append("function closeModal(id){const m=$(id);if(m)m.classList.remove('show');}\n")

                // Master load()
                .append(
                        "async function load(){await safeRun(async()=>{const r=await api('state');if(!r.ok)throw new Error(r.error||'读取失败');ST=r.data||{};")
                .append(
                        "$('hdrSub').textContent='版本 '+(ST.version||'')+' · 当前源：'+(ST.currentSiteName||'未选择')+(ST.privateMode?' · 隐私空间':'');")
                .append("NAV=(ST.nav&&ST.nav.items)?ST.nav.items.map(x=>({...x})):[];")
                .append("$('navMode').value=String((ST.nav&&ST.nav.mode)||0);renderNav();")
                .append(
                        "HOME_SEC=(ST.homeSections||[]).map(x=>({...x}));renderHomePosterSource();renderHomeSections();")
                .append(
                        "renderNetdisk();renderDanmu();renderLiveStatic();renderWallpaper();renderSync();")
                .append("SUBS=(ST.subs||[]).map(x=>({...x}));SUBS_DIRTY=false;renderSubs();")
                .append("SITES=(ST.sites||[]).map(x=>({...x}));SITE_DIRTY=false;renderSites();")
                .append(
                        "const sgData=ST.searchGroups||{};SEARCH_GROUPS=(sgData.groups||[]).map(x=>({...x}));ACTIVE_SEARCH_SCOPE=sgData.activeScope||'';renderSearchGroups();")
                .append(
                        "renderVerify(ST.verify||{});renderCache(ST.cache||{},ST.cachePolicy||{});renderSettings(ST.settings||{});});}\n")

                // 1. Nav & Home sections
                .append(
                        "function renderNav(){const vis=NAV.filter(x=>x.visible);$('navVisBadge').textContent='显示 '+vis.length+'/'+NAV.length;")
                .append(
                        "$('navPrev').innerHTML=vis.map(x=>'<span class=\"chip\">'+esc(x.label)+'</span>').join('');")
                .append(
                        "$('navList').innerHTML=NAV.map((m,i)=>{const lock=m.key==='nav-home'||m.key==='nav-settings';return '<div class=\"item\"><div class=\"item-top\">'")
                .append("+'<span class=\"drag-h\">☰</span>'")
                .append(
                        "+'<input type=\"text\" value=\"'+esc(m.label)+'\" maxlength=\"8\" style=\"flex:1\" oninput=\"NAV['+i+'].label=this.value;syncNavPrev()\"/>'")
                .append(
                        "+'<div class=\"sw '+(m.visible?'on':'')+(lock?' lock':'')+'\" data-act=\"navTog\" data-i=\"'+i+'\"></div></div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm\" data-act=\"navMv\" data-i=\"'+i+'\" data-to=\"0\">置顶</button><button class=\"btn sm\" data-act=\"navMv\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑ 上移</button><button class=\"btn sm\" data-act=\"navMv\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓ 下移</button>'+(lock?'<span class=\"badge\">必留</span>':'')+'</div></div>';}).join('');")
                .append("wireTouchDrag('navList',NAV,renderNav);}\n")
                .append(
                        "function syncNavPrev(){$('navPrev').innerHTML=NAV.filter(x=>x.visible).map(x=>'<span class=\"chip\">'+esc(x.label)+'</span>').join('');}\n")
                .append(
                        "function mvArr(arr,i,to,fn){if(to<0||to>=arr.length||i===to)return;const it=arr.splice(i,1)[0];arr.splice(to,0,it);fn();}\n")
                .append(
                        "function togNav(i){const m=NAV[i];if(!m||m.key==='nav-home'||m.key==='nav-settings')return;m.visible=!m.visible;renderNav();}\n")
                .append(
                        "function saveNav(){safeRun(async()=>{const r=await api('nav',{mode:+$('navMode').value,items:NAV});toast(r.ok?(r.message||'导航栏已保存'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function resetNav(){safeRun(async()=>{const r=await api('nav',{reset:true});toast(r.ok?(r.message||'已恢复默认'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function renderHomePosterSource(){const ps=(ST.homePosterSource===1)?1:0;$('posterSrcBadge').textContent=ps===1?'从订阅源拉取':'自动拉取';$('psBtn0').classList.toggle('on',ps===0);$('psBtn1').classList.toggle('on',ps===1);}\n")
                .append(
                        "function saveHomePosterSource(v){const next=v===1?1:0;safeRun(async()=>{const r=await api('home',{action:'setPosterSource',posterSource:next});toast(r.ok?(r.message||'已切换首页海报来源'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append("const isHomePinned=id=>id==='hero'||id==='source_library';\n")
                .append(
                        "function renderHomeSections(){const vis=HOME_SEC.filter(x=>x.visible).length;$('homeVisBadge').textContent='显示 '+vis+'/'+HOME_SEC.length;")
                .append(
                        "$('homeSecList').innerHTML=HOME_SEC.map((s,i)=>{const pin=isHomePinned(s.id);const pinTxt=s.id==='hero'?'固定顶部':(s.id==='source_library'?'固定底部':'');")
                .append(
                        "return '<div class=\"item\"><div class=\"item-top\">'+(pin?'<span class=\"badge\">'+pinTxt+'</span>':'<span class=\"drag-h\">☰</span><span class=\"idx-b\">'+(i+1)+'</span>')")
                .append(
                        "+'<div style=\"flex:1;min-width:0\"><div class=\"nm\">'+esc(s.title)+'</div><div class=\"muted\">'+esc(s.description||'')+'</div></div><div class=\"sw '+(s.visible?'on':'')+'\" data-act=\"homeTog\" data-i=\"'+i+'\"></div></div>'")
                .append(
                        "+(pin?'':'<div class=\"acts\"><button class=\"btn sm\" data-act=\"homeMv\" data-i=\"'+i+'\" data-to=\"-2\">置顶</button><button class=\"btn sm\" data-act=\"homeMv\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑ 上移</button><button class=\"btn sm\" data-act=\"homeMv\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓ 下移</button></div>')+'</div>';}).join('');")
                .append(
                        "wireTouchDrag('homeSecList',HOME_SEC,renderHomeSections,idx=>HOME_SEC[idx]&&!isHomePinned(HOME_SEC[idx].id));}\n")
                .append(
                        "function mvHomeSec(i,to){if(!HOME_SEC[i]||isHomePinned(HOME_SEC[i].id))return;if(to===-2){let firstMov=HOME_SEC.findIndex(x=>!isHomePinned(x.id));if(firstMov>=0&&firstMov!==i)mvArr(HOME_SEC,i,firstMov,renderHomeSections);return;}if(to<0||to>=HOME_SEC.length||isHomePinned(HOME_SEC[to].id))return;mvArr(HOME_SEC,i,to,renderHomeSections);}\n")
                .append(
                        "function togHomeSec(i){if(!HOME_SEC[i])return;if(HOME_SEC[i].visible&&HOME_SEC.filter(x=>x.visible).length<=1){toast('至少保留 1 个首页板块');return;}HOME_SEC[i].visible=!HOME_SEC[i].visible;renderHomeSections();}\n")
                .append(
                        "function saveHomeSections(){safeRun(async()=>{const r=await api('home',{action:'save',order:HOME_SEC.map(x=>x.id),hidden:HOME_SEC.filter(x=>!x.visible).map(x=>x.id)});toast(r.ok?(r.message||'已保存'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function resetHomeSections(){safeRun(async()=>{const r=await api('home',{action:'reset'});toast(r.ok?(r.message||'已恢复默认'):(r.error||'失败'));if(r.ok)load();});}\n")

                // 2. Netdisk & PanSou & AList
                .append("function renderNetdisk(){const nd=ST.netdisk||{};")
                .append("DRIVES=(nd.driveOrder||[]).map(x=>({...x}));renderDriveOrder();")
                .append(
                        "setSw('swAutoExt',nd.autoExtract!==false);setSw('swIncVod',!!nd.includeNetdiskVod);")
                .append("PAN_ORD=(nd.panSearchSources||[]).map(x=>({...x}));renderPanOrder();")
                .append("const pss=nd.pansou||[];$('pansouCnt').textContent=pss.length+' 个';")
                .append(
                        "$('pansouList').innerHTML=pss.length?pss.map(p=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">'+esc(p.name)+'</div><span class=\"badge '+(p.enabled?'ok':'')+'\">'+(p.enabled?'已启用':'已停用')+'</span></div><div class=\"muted\">'+esc(p.baseUrl)+(p.cloudTypes?' · 限定: '+esc(p.cloudTypes):'')+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm\" data-act=\"psTog\" data-id=\"'+esc(p.id)+'\" data-en=\"'+(p.enabled?'0':'1')+'\">'+(p.enabled?'停用':'启用')+'</button><button class=\"btn sm dan\" data-act=\"psDel\" data-id=\"'+esc(p.id)+'\">删除</button></div></div>').join(''):'<div class=\"muted\">暂未配置 PanSou 地址</div>';")
                .append("const apis=nd.customApis||[];$('panApiCnt').textContent=apis.length+' 个';")
                .append(
                        "$('panApiList').innerHTML=apis.length?apis.map(a=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">'+esc(a.name)+' <span class=\"badge blue\">'+esc(a.method)+'</span></div><span class=\"badge '+(a.enabled?'ok':'')+'\">'+(a.enabled?'已启用':'已停用')+'</span></div><div class=\"muted\">'+esc(a.url)+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm\" data-act=\"paTog\" data-id=\"'+esc(a.id)+'\" data-en=\"'+(a.enabled?'0':'1')+'\">'+(a.enabled?'停用':'启用')+'</button><button class=\"btn sm dan\" data-act=\"paDel\" data-id=\"'+esc(a.id)+'\">删除</button></div></div>').join(''):'<div class=\"muted\">暂未配置自定义盘搜接口</div>';")
                .append("const als=nd.alist||[];$('alistCnt').textContent=als.length+' 个';")
                .append(
                        "$('alistList').innerHTML=als.length?als.map(m=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">'+esc(m.name)+'</div><span class=\"badge ok\">'+esc(m.rootPath||'/')+'</span></div><div class=\"muted\">'+esc(m.baseUrl)+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm dan\" data-act=\"alDel\" data-id=\"'+esc(m.id)+'\">移除挂载</button></div></div>').join(''):'<div class=\"muted\">暂未挂载 AList 媒体库</div>';}\n")
                .append(
                        "function renderDriveOrder(){$('driveOrderList').innerHTML=DRIVES.map((d,i)=>'<div class=\"item\"><div class=\"item-top\"><span class=\"drag-h\">☰</span><span class=\"idx-b\">'+(i+1)+'</span><div class=\"nm\">'+esc(d.label)+'</div>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"drvMv\" data-i=\"'+i+'\" data-to=\"0\">顶</button><button class=\"btn sm\" data-act=\"drvMv\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑</button><button class=\"btn sm\" data-act=\"drvMv\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓</button></div></div>').join('');wireTouchDrag('driveOrderList',DRIVES,renderDriveOrder);}\n")
                .append(
                        "function renderPanOrder(){$('panOrderList').innerHTML=PAN_ORD.length?PAN_ORD.map((s,i)=>'<div class=\"item\"><div class=\"item-top\"><span class=\"drag-h\">☰</span><span class=\"idx-b\">'+(i+1)+'</span><div style=\"flex:1;min-width:0\"><div class=\"nm\">'+esc(s.name)+'</div><div class=\"muted\">'+esc(s.group||'')+'</div></div>'")
                .append(
                        "+(s.kind==='extracted'?'<div class=\"sw '+(s.enabled?'on':'')+'\" data-act=\"extTog\" data-key=\"'+esc(s.key)+'\" data-en=\"'+(s.enabled?'0':'1')+'\"></div>':'<span class=\"badge '+(s.enabled?'ok':'')+'\">'+(s.enabled?'启用':'停用')+'</span>')")
                .append(
                        "+'</div><div class=\"acts\"><button class=\"btn sm\" data-act=\"panMv\" data-i=\"'+i+'\" data-to=\"0\">置顶</button><button class=\"btn sm\" data-act=\"panMv\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑ 上移</button><button class=\"btn sm\" data-act=\"panMv\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓ 下移</button></div></div>').join(''):'<div class=\"muted\" style=\"margin-top:6px\">当前暂无可排序的盘搜源，可先添加 PanSou 或导入订阅源</div>';wireTouchDrag('panOrderList',PAN_ORD,renderPanOrder);}\n")
                .append(
                        "function ndAct(body){return safeRun(async()=>{const r=await api('netdisk',body);toast(r.ok?(r.message||'已更新'):(r.error||'操作失败'));if(r.ok)load();return r;});}\n")
                .append(
                        "function saveDriveOrder(){ndAct({action:'saveDriveOrder',order:DRIVES.map(x=>x.key)});}\n")
                .append("function resetDriveOrder(){ndAct({action:'resetDriveOrder'});}\n")
                .append(
                        "function savePanOrder(){ndAct({action:'savePanSearchOrder',order:PAN_ORD.map(x=>x.key)});}\n")
                .append("function resetPanOrder(){ndAct({action:'resetPanSearchOrder'});}\n")
                .append(
                        "function togglePanFlag(field){const cur=field==='autoExtract'?getSw('swAutoExt'):getSw('swIncVod');ndAct({action:'setPanFlags',field:field,enabled:!cur});}\n")
                .append(
                        "async function addPanSou(){const url=$('psUrl').value.trim();if(!url)return toast('请填写 PanSou 地址');const r=await ndAct({action:'addPanSou',baseUrl:url,name:$('psName').value.trim(),auth:$('psAuth').value.trim(),cloudTypes:$('psTypes').value.trim()});if(r&&r.ok){$('psUrl').value='';$('psName').value='';$('psAuth').value='';$('psTypes').value='';}}\n")
                .append(
                        "function testPanSou(){const url=$('psUrl').value.trim();if(!url)return toast('请先输入 PanSou 地址');const b=$('psProbe');b.style.display='block';b.textContent='正在让电视探测 PanSou 连接…';safeRun(async()=>{const r=await api('netdisk',{action:'testPanSou',baseUrl:url,auth:$('psAuth').value.trim(),cloudTypes:$('psTypes').value.trim()});b.textContent=r.ok?('✓ '+(r.message||'连接成功')):('✕ '+(r.error||'连接失败'));},'psProbe');}\n")
                .append(
                        "async function addCustomPanApi(){const url=$('paUrl').value.trim();if(!url)return toast('请填写接口地址或粘贴 JSON');const r=await ndAct({action:'addCustomApi',name:$('paName').value.trim(),url:url,method:$('paMethod').value,headers:$('paHeaders').value.trim(),bodyTemplate:$('paBody').value.trim()});if(r&&r.ok){$('paName').value='';$('paUrl').value='';$('paHeaders').value='';$('paBody').value='';}}\n")
                .append(
                        "function testCustomPanApi(){const url=$('paUrl').value.trim();if(!url)return toast('请先输入接口地址');const b=$('paProbe');b.style.display='block';b.textContent='正在让电视测试自定义盘搜接口…';safeRun(async()=>{const r=await api('netdisk',{action:'testCustomApi',url:url,method:$('paMethod').value,headers:$('paHeaders').value.trim(),bodyTemplate:$('paBody').value.trim()});b.textContent=r.ok?('✓ '+(r.message||'测试通过')):('✕ '+(r.error||'测试失败'));},'paProbe');}\n")
                .append(
                        "function addAlist(){const url=$('alUrl').value.trim();if(!url)return toast('请先填写 AList 服务地址');const b=$('alProbe');b.style.display='block';b.textContent='正在让电视校验并挂载 AList…';safeRun(async()=>{const r=await api('netdisk',{action:'addAlist',baseUrl:url,name:$('alName').value.trim(),rootPath:$('alRoot').value.trim()||'/',username:$('alUser').value.trim(),password:$('alPass').value,token:$('alToken').value.trim(),folderPassword:$('alDirPass').value});b.textContent=r.ok?('✓ '+(r.message||'挂载成功')):('✕ '+(r.error||'挂载失败'));if(r.ok){$('alUrl').value='';$('alName').value='';$('alPass').value='';$('alToken').value='';$('alDirPass').value='';load();}},'alProbe');}\n")

                // 3. Danmu & Blocklist + Online Subtitle APIs
                .append("function renderSubtitleApi(){const s=ST.subtitle||{};")
                .append("$('subApiBadge').textContent=(s.configuredCount||0)+' 个已配置';")
                .append(
                        "$('subAssrt').value='';$('subAssrt').placeholder=s.hasAssrtToken?'已配置（留空保持不变）':'输入射手网 ASSRT Token';")
                .append(
                        "$('subOsKey').value='';$('subOsKey').placeholder=s.hasOpenSubtitlesKey?'已配置（留空保持不变）':'输入 OpenSubtitles API Key';")
                .append("$('subCustUrl').value=s.customApiUrl||'';")
                .append(
                        "$('subCustKey').value='';$('subCustKey').placeholder=s.hasCustomApiKey?'已配置（留空保持不变）':'可选 API Key';}\n")
                .append(
                        "function saveSubApi(){safeRun(async()=>{const r=await api('subtitle',{action:'save',assrtToken:$('subAssrt').value.trim(),openSubtitlesKey:$('subOsKey').value.trim(),customApiUrl:$('subCustUrl').value.trim(),customApiKey:$('subCustKey').value.trim()});toast(r.ok?(r.message||'在线字幕配置已保存'):(r.error||'保存失败'));if(r.ok)load();});}\n")
                .append(
                        "function testSubApi(){const b=$('subProbe');b.style.display='block';b.textContent='正在测试在线字幕 API 连通性…';safeRun(async()=>{const r=await api('subtitle',{action:'test',assrtToken:$('subAssrt').value.trim(),openSubtitlesKey:$('subOsKey').value.trim(),customApiUrl:$('subCustUrl').value.trim(),customApiKey:$('subCustKey').value.trim()});if(!r.ok){b.textContent='✕ '+(r.error||'测试失败');return;}b.textContent=(r.results||[]).map(x=>(x.ok?'✓ ':'✕ ')+x.provider+'：'+x.message+(x.latencyMs?' ('+x.latencyMs+'ms)':'')).join('\\n')||'未返回测试结果';},'subProbe');}\n")
                .append(
                        "function clearSubApi(){if(!confirm('确定清空已保存的全部在线字幕 API 配置？'))return;safeRun(async()=>{const r=await api('subtitle',{action:'clear'});toast(r.ok?(r.message||'已清空'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append("function renderDanmu(){renderSubtitleApi();const d=ST.danmu||{};")
                .append(
                        "$('dmUrls').value=d.serverUrls||'';$('dmAppId').value=d.appId||'';$('dmAppSecret').value='';")
                .append("$('dmSrvBadge').textContent=(d.serverCount||0)+' 个有效源';")
                .append(
                        "setSw('swDmEnabled',!!d.enabled);setSw('swDmDefault',d.defaultOn!==false);")
                .append(
                        "$('dmArea').value=String(d.displayArea||0.5);$('dmRows').value=String(d.maxRows||6);")
                .append(
                        "$('dmFont').value=String(d.fontSizeSp||24);$('dmSpeed').value=String(d.speedMultiplier||1);")
                .append(
                        "$('dmOpacity').value=String(d.opacity||0.85);$('dmOffset').value=String((d.timeOffsetMs||0)/1000);")
                .append(
                        "setSw('swDmScroll',d.showScroll!==false);setSw('swDmTop',d.showTop!==false);setSw('swDmBottom',d.showBottom!==false);")
                .append(
                        "DM_BLK=(d.blockRules||[]).slice();$('dmBlkCnt').textContent=DM_BLK.length+' 条规则';")
                .append(
                        "$('dmBlkList').innerHTML=DM_BLK.length?DM_BLK.map((r,i)=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">'+esc(r)+'</div><button class=\"btn sm dan\" data-act=\"dmBlkDel\" data-i=\"'+i+'\">删除</button></div></div>').join(''):'<div class=\"muted\" style=\"margin-top:8px\">暂无屏蔽规则</div>';}\n")
                .append(
                        "function saveDanmuConfig(){safeRun(async()=>{const r=await api('danmu',{action:'save',enabled:getSw('swDmEnabled'),defaultOn:getSw('swDmDefault'),serverUrls:$('dmUrls').value,appId:$('dmAppId').value.trim(),appSecret:$('dmAppSecret').value.trim(),displayArea:parseFloat($('dmArea').value)||0.5,maxRows:parseInt($('dmRows').value,10)||6,fontSizeSp:parseFloat($('dmFont').value)||24,speedMultiplier:parseFloat($('dmSpeed').value)||1,opacity:parseFloat($('dmOpacity').value)||0.85,timeOffsetMs:Math.round((parseFloat($('dmOffset').value)||0)*1000),showScroll:getSw('swDmScroll'),showTop:getSw('swDmTop'),showBottom:getSw('swDmBottom')});toast(r.ok?(r.message||'弹幕配置已保存'):(r.error||'保存失败'));if(r.ok)load();});}\n")
                .append(
                        "function testDanmuServers(){const urls=$('dmUrls').value.trim();if(!urls)return toast('请先填写弹幕服务地址');const b=$('dmProbe');b.style.display='block';b.textContent='正在由电视逐个探测弹幕服务（兼容 danmu_api）…';safeRun(async()=>{const r=await api('danmu',{action:'test',serverUrls:urls,appId:$('dmAppId').value.trim(),appSecret:$('dmAppSecret').value.trim()});if(r.ok&&r.results){b.textContent=r.results.map(x=>(x.ok?'✓ ':'✕ ')+x.origin+' · '+(x.ok?('HTTP '+x.httpStatus+' · '+x.latencyMs+'ms · '+x.detail):x.detail)).join('\\n');}else{b.textContent='✕ '+(r.error||'测试失败');}},'dmProbe');}\n")
                .append(
                        "function addDanmuBlockRules(){const raw=$('dmNewRules').value.trim();if(!raw)return toast('请先输入屏蔽词');safeRun(async()=>{const r=await api('danmu',{action:'addBlocks',rules:raw});toast(r.ok?(r.message||'已添加'):(r.error||'规则校验未通过'));if(r.ok){$('dmNewRules').value='';load();}});}\n")
                .append(
                        "function delDanmuRule(idx){safeRun(async()=>{const r=await api('danmu',{action:'removeBlock',index:idx});toast(r.ok?(r.message||'已删除'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function clearDanmuBlockRules(){if(!confirm('确定清空全部弹幕屏蔽规则？'))return;safeRun(async()=>{const r=await api('danmu',{action:'clearBlocks'});toast(r.ok?(r.message||'已清空'):(r.error||'失败'));if(r.ok)load();});}\n")

                // 4. Live sources & channel ordering
                .append(
                        "function renderLiveStatic(){const lv=ST.live||{};const cs=lv.customSources||[];$('liveCustomCnt').textContent=cs.length+' 个';")
                .append(
                        "$('liveCustomList').innerHTML=cs.length?cs.map((c,i)=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">'+esc(c.name)+'</div></div><div class=\"muted\">'+esc(c.url)+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm\" data-act=\"lvRen\" data-i=\"'+i+'\">改名</button><button class=\"btn sm dan\" data-act=\"lvDel\" data-i=\"'+i+'\">移除</button></div></div>').join(''):'<div class=\"muted\">暂未添加自定义直播源</div>';")
                .append("const sf=lv.subFeeds||[];$('liveSubCnt').textContent=sf.length+' 个';")
                .append(
                        "$('liveSubList').innerHTML=sf.length?sf.map(f=>'<div class=\"kv\"><div><div class=\"nm\">'+esc(f.name)+'</div><div class=\"muted\">'+esc(f.owner||'')+'</div></div><div class=\"sw '+(f.enabled?'on':'')+'\" data-act=\"lvSubTog\" data-id=\"'+esc(f.id)+'\" data-en=\"'+(f.enabled?'0':'1')+'\"></div></div>').join(''):'<div class=\"muted\">当前订阅不含自带直播源</div>';")
                .append("$('lvEpg').value=lv.epgUrl||'';$('lvUdpxy').value=lv.udpxyUrl||'';")
                .append(
                        "setSw('swLvHq',lv.highQuality!==false);setSw('swLvMergeSame',lv.mergeSameName!==false);setSw('swLvMergeAll',lv.mergeSources!==false);setSw('swLvAutoPlay',!!lv.autoPlayLast);}\n")
                .append(
                        "function addLiveSource(){const content=$('liveAddContent').value.trim();if(!content)return toast('请先输入直播源网址或频道内容');const b=$('liveProbe');b.style.display='block';b.textContent='正在验证并导入直播源…';safeRun(async()=>{const r=await api('live',{action:'addSource',name:$('liveAddName').value.trim(),content:content});b.textContent=r.ok?('✓ '+(r.message||'已导入')):('✕ '+(r.error||'导入失败'));if(r.ok){$('liveAddName').value='';$('liveAddContent').value='';load();}},'liveProbe');}\n")
                .append(
                        "function uploadLiveFile(inp){const f=inp.files&&inp.files[0];if(!f)return;const rd=new FileReader();rd.onload=()=>{const b=$('liveProbe');b.style.display='block';b.textContent='正在上传解析 '+f.name+'…';safeRun(async()=>{const r=await api('live',{action:'addSource',name:f.name,content:String(rd.result||'')});b.textContent=r.ok?('✓ '+(r.message||'已导入')):('✕ '+(r.error||'导入失败'));if(r.ok)load();},'liveProbe');inp.value='';};rd.readAsText(f);}\n")
                .append(
                        "function renLive(idx){const cs=(ST.live&&ST.live.customSources)||[];const old=cs[idx]?cs[idx].name:'';const nm=prompt('修改直播源名称',old);if(!nm||!nm.trim())return;safeRun(async()=>{const r=await api('live',{action:'renameSource',index:idx,name:nm.trim()});toast(r.ok?(r.message||'已更新'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function delLive(idx){if(!confirm('确定移除该自定义直播源？'))return;safeRun(async()=>{const r=await api('live',{action:'removeSource',index:idx});toast(r.ok?(r.message||'已移除'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function togLiveSub(id,en){safeRun(async()=>{const r=await api('live',{action:'toggleSubFeed',id:id,enabled:en});toast(r.ok?(r.message||'已更新'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function saveLivePrefs(){safeRun(async()=>{const r=await api('live',{action:'savePrefs',epgUrl:$('lvEpg').value.trim(),udpxyUrl:$('lvUdpxy').value.trim(),highQuality:getSw('swLvHq'),mergeSameName:getSw('swLvMergeSame'),mergeSources:getSw('swLvMergeAll'),autoPlayLast:getSw('swLvAutoPlay')});toast(r.ok?(r.message||'已保存'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function loadLiveGroups(){const sel=$('liveGrpSelect');sel.innerHTML='<option value=\"\">正在读取电视直播分组…</option>';safeRun(async()=>{const r=await api('live',{action:'listGroups'});if(!r.ok){sel.innerHTML='<option value=\"\">'+esc(r.error||'读取失败')+'</option>';return toast(r.error||'读取直播分组失败');}LIVE_MERGED=!!r.merged;const gs=r.groups||[];if(!gs.length){sel.innerHTML='<option value=\"\">暂无直播频道分组</option>';return;}sel.innerHTML=gs.map(g=>'<option value=\"'+esc(g.name)+'\">'+esc(g.name)+' ('+g.count+'台)</option>').join('');loadLiveGroupChannels();});}\n")
                .append(
                        "function loadLiveGroupChannels(){const g=$('liveGrpSelect').value;if(!g)return;LIVE_GRP=g;$('liveChList').innerHTML='<div class=\"muted\" style=\"margin-top:8px\">正在读取频道列表…</div>';safeRun(async()=>{const r=await api('live',{action:'listChannels',group:g});if(!r.ok){$('liveChList').innerHTML='<div class=\"muted\">'+esc(r.error||'失败')+'</div>';return;}LIVE_MERGED=!!r.merged;LIVE_CHS=(r.channels||[]).map(x=>({...x}));$('liveChActs').style.display=LIVE_CHS.length?'flex':'none';renderLiveChannels();});}\n")
                .append(
                        "function renderLiveChannels(){$('liveChList').innerHTML=LIVE_CHS.map((c,i)=>'<div class=\"item\"><div class=\"item-top\"><span class=\"drag-h\">☰</span><span class=\"idx-b\">'+(i+1)+'</span><div class=\"nm\">'+esc(c.name)+'</div><button class=\"btn sm\" data-act=\"lvChMv\" data-i=\"'+i+'\" data-to=\"0\">顶</button><button class=\"btn sm\" data-act=\"lvChMv\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑</button><button class=\"btn sm\" data-act=\"lvChMv\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓</button></div></div>').join('');wireTouchDrag('liveChList',LIVE_CHS,renderLiveChannels);}\n")
                .append(
                        "function saveLiveChannelOrder(){if(!LIVE_GRP||!LIVE_CHS.length)return;safeRun(async()=>{const r=await api('live',{action:'saveOrder',group:LIVE_GRP,merged:LIVE_MERGED,keys:LIVE_CHS.map(x=>x.key)});toast(r.ok?(r.message||'排台已同步到电视'):(r.error||'保存失败'));});}\n")
                .append(
                        "function resetLiveChannelOrder(){if(!LIVE_GRP)return;safeRun(async()=>{const r=await api('live',{action:'resetOrder',group:LIVE_GRP,merged:LIVE_MERGED});toast(r.ok?(r.message||'已恢复默认'):(r.error||'失败'));if(r.ok)loadLiveGroupChannels();});}\n")

                // 5. Wallpaper & Backup
                .append(
                        "function renderWallpaper(){const wp=ST.wallpaper||{};const m=['柔光主题','自定义壁纸','纯黑极简'];$('wpModeBadge').textContent=m[wp.bgMode||0]||'柔光主题';$('wpBgMode').value=String(wp.bgMode||0);$('wpAmbient').value=String(wp.ambientPercent!=null?wp.ambientPercent:80);const img=$('wpPreview');if(wp.hasCustomFile){img.src=BASE+'/api/wallpaper/preview?t='+Date.now();img.style.display='block';}else{img.style.display='none';}}\n")
                .append(
                        "function uploadWallpaperFile(inp){const f=inp.files&&inp.files[0];if(!f)return;toast('正在压缩并上传壁纸…');const urlObj=URL.createObjectURL(f);const im=new Image();im.onload=()=>{safeRun(async()=>{try{let w=im.naturalWidth||1920,ht=im.naturalHeight||1080;const sc=Math.min(1,1920/w,1080/ht);w=Math.max(1,Math.round(w*sc));ht=Math.max(1,Math.round(ht*sc));const cv=document.createElement('canvas');cv.width=w;cv.height=ht;cv.getContext('2d').drawImage(im,0,0,w,ht);const dataUrl=cv.toDataURL('image/jpeg',0.88);const r=await api('wallpaper',{action:'upload',imageData:dataUrl});toast(r.ok?(r.message||'壁纸已实时生效'):(r.error||'上传失败'));if(r.ok)load();}finally{URL.revokeObjectURL(urlObj);inp.value='';}});};im.onerror=()=>{URL.revokeObjectURL(urlObj);inp.value='';toast('图片无法读取');};im.src=urlObj;}\n")
                .append(
                        "function importWallpaperUrl(){const u=$('wpUrlIn').value.trim();if(!u)return toast('请先粘贴图片地址');toast('电视正在下载壁纸…');safeRun(async()=>{const r=await api('wallpaper',{action:'url',url:u});toast(r.ok?(r.message||'壁纸已更新'):(r.error||'拉取失败'));if(r.ok){$('wpUrlIn').value='';load();}});}\n")
                .append(
                        "function resetWallpaper(){safeRun(async()=>{const r=await api('wallpaper',{action:'reset'});toast(r.ok?(r.message||'已恢复默认背景'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function saveWallpaperPrefs(){safeRun(async()=>{const r=await api('wallpaper',{action:'prefs',bgMode:+$('wpBgMode').value,ambientPercent:+$('wpAmbient').value});toast(r.ok?(r.message||'背景外观已保存'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function downloadBackupFile(){window.location.href=BASE+'/api/backup/export?t='+Date.now();toast('正在生成备份文件…');}\n")
                .append(
                        "function copyBackupJson(){toast('正在生成备份文本…');safeRun(async()=>{const r=await fetch(BASE+'/api/backup/export?inline=1&t='+Date.now(),{cache:'no-store'});if(!r.ok)throw new Error('HTTP '+r.status);const txt=await r.text();const box=$('bakCopyBox');box.value=txt;box.style.display='block';if(navigator.clipboard&&navigator.clipboard.writeText){try{await navigator.clipboard.writeText(txt);toast('已复制备份文本，可发给文件传输助手');return;}catch(e){}}box.focus();box.select();try{box.setSelectionRange(0,txt.length);}catch(e){}let ok=false;try{ok=!!document.execCommand('copy');}catch(e){}toast(ok?'已复制备份文本，可发给文件传输助手':'已展开备份文本，请长按下方文本框全选复制');});}\n")
                .append(
                        "function uploadBackupFile(inp){const f=inp.files&&inp.files[0];if(!f)return;if(!confirm('确定将备份文件「'+f.name+'」还原到电视？（网盘账号保持不变）')){inp.value='';return;}const rd=new FileReader();rd.onload=()=>{toast('正在校验并还原备份…');safeRun(async()=>{const r=await api('backup/import',String(rd.result||''),true);toast(r.ok?(r.message||'电视正在还原备份…'):(r.error||'还原失败'));if(r.ok)setTimeout(load,1800);});inp.value='';};rd.readAsText(f);}\n")
                .append(
                        "function restoreBackupText(){const txt=$('bakPasteIn').value.trim();if(!txt)return toast('请先粘贴备份 JSON 文本');if(!confirm('确定还原粘贴的备份配置到电视？'))return;toast('正在校验并还原…');safeRun(async()=>{const r=await api('backup/import',txt,true);toast(r.ok?(r.message||'电视正在还原…'):(r.error||'还原失败'));if(r.ok){$('bakPasteIn').value='';setTimeout(load,1800);}});}\n")

                // 6. Sync (WebDAV + Emby)
                .append("function renderSync(){const sy=ST.sync||{};const wd=sy.webdav||{};")
                .append(
                        "$('wdStatusBadge').textContent=wd.configured?(wd.hasPassword?'已配置':'待填密码'):'未配置';")
                .append(
                        "$('wdSummaryTxt').textContent=wd.summary||'支持坚果云 / Nextcloud / Alist / 群晖 WebDAV';")
                .append(
                        "$('wdUrl').value=wd.url||'';$('wdUser').value=wd.user||'';$('wdPass').value='';")
                .append(
                        "setSw('swWdAuto',!!wd.auto);setSw('swWdSubs',wd.syncSubs!==false);setSw('swWdHist',wd.syncHistory!==false);")
                .append("const ems=sy.emby||[];$('embyCnt').textContent=ems.length+' 个';")
                .append(
                        "$('embyList').innerHTML=ems.length?ems.map(e=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">'+esc(e.name)+'</div><span class=\"badge '+(e.connected?'ok':'warn')+'\">'+(e.connected?'已连接':'需重连')+'</span></div><div class=\"muted\">'+esc(e.server||e.api)+(e.username?' · '+esc(e.username):'')+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm dan\" data-act=\"emDel\" data-api=\"'+esc(e.api)+'\">移除</button></div></div>').join(''):'<div class=\"muted\">暂未连接 Emby 媒体库</div>';}\n")
                .append(
                        "function saveWebdav(syncNow){safeRun(async()=>{const r=await api('sync',{action:syncNow?'saveAndSyncWebdav':'saveWebdav',url:$('wdUrl').value.trim(),user:$('wdUser').value.trim(),pass:$('wdPass').value,auto:getSw('swWdAuto'),syncSubs:getSw('swWdSubs'),syncHistory:getSw('swWdHist')});toast(r.ok?(r.message||'已保存'):(r.error||'失败'));if(r.ok){$('wdPass').value='';setTimeout(load,syncNow?1200:300);}});}\n")
                .append(
                        "function connectEmby(){const host=$('emHost').value.trim(),user=$('emUser').value.trim();if(!host||!user)return toast('请填写 Emby 地址与用户名');const b=$('emProbe');b.style.display='block';b.textContent='正在由电视连接验证 Emby…';safeRun(async()=>{const r=await api('sync',{action:'connectEmby',useHttps:$('emProto').value==='https',host:host,port:$('emPort').value.trim(),path:$('emPath').value.trim(),username:user,password:$('emPass').value,displayName:$('emName').value.trim()});b.textContent=r.ok?('✓ '+(r.message||'已连接 Emby')):('✕ '+(r.error||'连接失败'));if(r.ok){$('emPass').value='';load();}},'emProbe');}\n")
                .append(
                        "function delEmby(apiKey){if(!confirm('确定移除该 Emby 服务器？'))return;safeRun(async()=>{const r=await api('sync',{action:'removeEmby',api:apiKey});toast(r.ok?(r.message||'已移除'):(r.error||'失败'));if(r.ok)load();});}\n")

                // 7. Subs (touch drag reorder + full source editor + per-sub sites toggle), 8.
                // Sites (group filter + touch drag reorder + full visual line editor), 9. Verify &
                // Cache, 10. All Settings
                .append(
                        "function renderSubs(){$('subsCnt').textContent=SUBS.length+' 个';$('subsOrdActs').style.display=SUBS.length>1?'flex':'none';$('btnSaveSubOrd').textContent=SUBS_DIRTY?'保存订阅源排序到电视（已修改）':'保存订阅源排序到电视';")
                .append(
                        "$('subsList').innerHTML=SUBS.length?SUBS.map((s,i)=>'<div class=\"item\"><div class=\"item-top\"><span class=\"drag-h\">☰</span><span class=\"idx-b\">'+(i+1)+'</span><div class=\"nm\">'+esc(s.name)+'</div>'")
                .append(
                        "+(s.current?'<span class=\"badge ok\">当前</span>':(s.enabled?'<span class=\"badge\">已启用</span>':'<span class=\"badge warn\">已停用</span>'))+'</div>'")
                .append(
                        "+'<div class=\"muted\">'+(s.loadedSiteCount||0)+'/'+(s.totalSiteCount||0)+' 条线路'+(s.origin?' · '+esc(s.origin):'')+(s.lastError?' · <span style=\"color:#f87171\">'+esc(s.lastError)+'</span>':'')+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm\" data-act=\"subMv\" data-i=\"'+i+'\" data-to=\"0\">置顶</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"subMv\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"subMv\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓</button>'")
                .append(
                        "+'<button class=\"btn sm pri\" data-act=\"subEdit\" data-id=\"'+esc(s.id)+'\">编辑源</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"subSites\" data-id=\"'+esc(s.id)+'\">单站启停</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"subTog\" data-id=\"'+esc(s.id)+'\" data-en=\"'+(s.enabled?'0':'1')+'\">'+(s.enabled?'停用':'启用')+'</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"subCur\" data-id=\"'+esc(s.id)+'\">设为当前</button>'")
                .append(
                        "+(s.http?'<button class=\"btn sm\" data-act=\"subUpd\" data-id=\"'+esc(s.id)+'\">更新</button>':'')")
                .append(
                        "+'<button class=\"btn sm dan\" data-act=\"subDel\" data-id=\"'+esc(s.id)+'\">删除</button></div></div>').join(''):'<div class=\"muted\">暂无订阅，请在上方导入</div>';")
                .append("wireTouchDrag('subsList',SUBS,()=>{SUBS_DIRTY=true;renderSubs();});")
                .append(
                        "const deps=ST.depots||[];$('depotsCard').style.display=deps.length>1?'block':'none';")
                .append(
                        "$('depotsList').innerHTML=deps.map((d,i)=>'<div class=\"kv\"><span>'+esc(d.name)+(d.active?' <span class=\"badge ok\">当前</span>':'')+'</span><button class=\"btn sm\" data-act=\"depSw\" data-i=\"'+i+'\">切换</button></div>').join('');}\n")
                .append(
                        "function mvSub(i,to){if(to<0||to>=SUBS.length||i===to)return;const it=SUBS.splice(i,1)[0];SUBS.splice(to,0,it);SUBS_DIRTY=true;renderSubs();}\n")
                .append(
                        "function saveSubOrder(){if(!SUBS.length)return;safeRun(async()=>{const r=await api('subs',{action:'reorder',ids:SUBS.map(x=>x.id)});toast(r.ok?(r.message||'订阅源排序已保存'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function openSubEditor(id){const s=SUBS.find(x=>x.id===id);if(!s)return;$('subEdId').value=s.id;$('subEdName').value=s.name||'';$('subEdOrigin').value=s.origin||'';openModal('subEditModal');}\n")
                .append(
                        "function submitSubEdit(){const id=$('subEdId').value.trim(),name=$('subEdName').value.trim(),origin=$('subEdOrigin').value.trim();if(!id)return;if(!name&&!origin)return toast('请填写名称或订阅地址');toast('正在保存订阅源修改…');safeRun(async()=>{const r=await api('subs',{action:'edit',id,name,origin});toast(r.ok?(r.message||'已保存订阅源修改'):(r.error||'保存失败'));if(r.ok){closeModal('subEditModal');load();}});}\n")
                .append(
                        "function openSubSitesModal(id){const s=SUBS.find(x=>x.id===id);$('subSitesTitle').textContent=(s?s.name:'订阅')+' · 单站线路启停';$('subSitesQ').value='';$('subSitesBody').innerHTML='<div class=\"muted\">正在读取该订阅内的线路列表…</div>';openModal('subSitesModal');safeRun(async()=>{const r=await api('subs',{action:'listSites',id});if(!r.ok){$('subSitesBody').innerHTML='<div class=\"muted\">'+esc(r.error||'读取失败')+'</div>';return;}SUB_SITES_CUR={subId:r.subId||id,sites:r.sites||[]};renderSubSitesModal();});}\n")
                .append(
                        "function renderSubSitesModal(){const q=($('subSitesQ').value||'').trim().toLowerCase();const arr=(SUB_SITES_CUR.sites||[]).filter(x=>!q||(x.name+x.group+x.api+x.key).toLowerCase().includes(q));$('subSitesBody').innerHTML=arr.length?arr.map(x=>'<div class=\"kv\"><div style=\"flex:1;min-width:0\"><div class=\"nm\">'+esc(x.name)+'</div><div class=\"muted\">'+esc(x.group||'')+(x.api?' · '+esc(x.api):'')+'</div></div><div class=\"sw '+(x.enabled?'on':'')+'\" data-act=\"subSiteTog\" data-sub=\"'+esc(SUB_SITES_CUR.subId)+'\" data-key=\"'+esc(x.key)+'\" data-en=\"'+(x.enabled?'0':'1')+'\"></div></div>').join(''):'<div class=\"muted\">未匹配到线路</div>';}\n")
                .append(
                        "function toggleSubSite(subId,siteKey,enabled){safeRun(async()=>{const r=await api('subs',{action:'toggleSite',id:subId,siteKey,enabled});toast(r.ok?(r.message||'已更新'):(r.error||'失败'));if(r.ok){const hit=(SUB_SITES_CUR.sites||[]).find(x=>x.key===siteKey);if(hit)hit.enabled=enabled;renderSubSitesModal();load();}});}\n")
                .append(
                        "function importSubs(append){const urls=$('subUrls').value.trim();if(!urls)return toast('请先输入订阅地址');toast('正在拉取导入…');safeRun(async()=>{const r=await api('subs',{action:'import',urls,append});toast(r.ok?(r.message||'导入成功'):(r.error||'导入失败'));if(r.ok){$('subUrls').value='';load();}});}\n")
                .append(
                        "function refreshAllSubs(){toast('正在刷新全部订阅…');safeRun(async()=>{const r=await api('subs',{action:'refreshAll'});toast(r.ok?(r.message||'已触发刷新'):(r.error||'失败'));setTimeout(load,1500);});}\n")
                .append(
                        "function subAct(action,id,enabled){safeRun(async()=>{const r=await api('subs',{action,id,enabled});toast(r.ok?(r.message||'已更新'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function delSub(id){const s=SUBS.find(x=>x.id===id);if(confirm('确定删除订阅「'+(s?s.name:id)+'」？'))subAct('delete',id);}\n")
                .append(
                        "function switchDepot(idx){safeRun(async()=>{const r=await api('subs',{action:'switchDepot',index:idx});toast(r.ok?(r.message||'已切换子仓库'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function syncSitesViewIntoMaster(){const pos=[];for(let i=0;i<SITES.length;i++){if(SITES_VIEW.includes(SITES[i]))pos.push(i);}for(let k=0;k<pos.length&&k<SITES_VIEW.length;k++){SITES[pos[k]]=SITES_VIEW[k];}}\n")
                .append(
                        "function renderSites(){const gs=[];SITES.forEach(s=>{const g=s.group||'默认分组';if(!gs.includes(g))gs.push(g);});if(SITE_GRP&&!gs.includes(SITE_GRP))SITE_GRP='';")
                .append(
                        "$('siteGrpBar').innerHTML='<button class=\"fchip '+(SITE_GRP===''?'on':'')+'\" data-act=\"siteGrpPick\" data-g=\"\">全部 ('+SITES.length+')</button>'+gs.map(g=>'<button class=\"fchip '+(SITE_GRP===g?'on':'')+'\" data-act=\"siteGrpPick\" data-g=\"'+esc(g)+'\">'+esc(g)+'</button>').join('');")
                .append(
                        "const q=($('siteQ').value||'').trim().toLowerCase();SITES_VIEW=SITES.filter(s=>(!SITE_GRP||(s.group||'默认分组')===SITE_GRP)&&(!q||(s.name+s.group+s.api+s.key).toLowerCase().includes(q)));")
                .append(
                        "$('sitesCnt').textContent=SITES_VIEW.length+'/'+SITES.length;$('siteDirtyBadge').style.display=SITE_DIRTY?'inline-block':'none';$('btnSaveSiteOrd').textContent=SITE_DIRTY?'保存线路排序到电视（已修改）':'保存线路排序到电视';")
                .append(
                        "const shown=SITES_VIEW.slice(0,SITE_LIMIT);$('siteMoreWrap').style.display=SITES_VIEW.length>SITE_LIMIT?'flex':'none';")
                .append(
                        "$('sitesList').innerHTML=shown.length?shown.map((s,i)=>'<div class=\"item\"><div class=\"item-top\"><span class=\"drag-h\">☰</span><span class=\"idx-b\">'+(i+1)+'</span><div class=\"nm\">'+esc(s.name)+'</div>'")
                .append(
                        "+(s.current?'<span class=\"badge ok\">当前</span>':'')+(s.preferred?'<span class=\"badge warn\">优先</span>':'')+(s.overridden?'<span class=\"badge blue\">已改</span>':'')+(s.searchable===false?'<span class=\"badge\">不搜</span>':'')+'</div>'")
                .append(
                        "+'<div class=\"muted\">'+esc(s.group||'默认分组')+' · '+esc(s.api||'')+(s.playUrl?' · 已配解析':'')+'</div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm pri\" data-act=\"siteSel\" data-key=\"'+esc(s.key)+'\">设为当前</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"sitePref\" data-key=\"'+esc(s.key)+'\">优先</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"siteMvLocal\" data-i=\"'+i+'\" data-to=\"0\">置顶</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"siteMvLocal\" data-i=\"'+i+'\" data-to=\"'+(i-1)+'\">↑</button>'")
                .append(
                        "+'<button class=\"btn sm\" data-act=\"siteMvLocal\" data-i=\"'+i+'\" data-to=\"'+(i+1)+'\">↓</button>'")
                .append(
                        "+'<button class=\"btn sm ok\" data-act=\"siteEdit\" data-key=\"'+esc(s.key)+'\">编辑线路</button>'")
                .append(
                        "+'<button class=\"btn sm dan\" data-act=\"siteRem\" data-key=\"'+esc(s.key)+'\">停用</button></div></div>').join(''):'<div class=\"muted\">未找到匹配的片源线路</div>';")
                .append(
                        "wireTouchDrag('sitesList',SITES_VIEW,()=>{syncSitesViewIntoMaster();SITE_DIRTY=true;renderSites();});")
                .append(
                        "const rem=ST.removedSites||[];$('remCard').style.display=rem.length?'block':'none';")
                .append(
                        "$('remList').innerHTML=rem.map(x=>'<div class=\"kv\"><span>'+esc(x.name)+'</span><button class=\"btn sm\" data-act=\"siteRes\" data-id=\"'+esc(x.id)+'\">恢复</button></div>').join('');}\n")
                .append("function loadMoreSites(){SITE_LIMIT+=150;renderSites();}\n")
                .append(
                        "function mvSiteLocal(i,to){if(to<0||to>=SITES_VIEW.length||i===to)return;const it=SITES_VIEW.splice(i,1)[0];SITES_VIEW.splice(to,0,it);syncSitesViewIntoMaster();SITE_DIRTY=true;renderSites();}\n")
                .append(
                        "function saveSiteOrder(){if(!SITES.length)return;safeRun(async()=>{const r=await api('sites',{action:'reorder',keys:SITES.map(x=>x.key)});toast(r.ok?(r.message||'线路排序已同步到电视'):(r.error||'保存失败'));if(r.ok)load();});}\n")
                .append(
                        "function resetSiteOrder(){if(!confirm('确定恢复默认线路顺序？'))return;safeRun(async()=>{const r=await api('sites',{action:'resetOrder'});toast(r.ok?(r.message||'已恢复默认排序'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function siteAct(action,key,direction){safeRun(async()=>{const r=await api('sites',{action,key,direction});toast(r.ok?(r.message||'已更新'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function openSiteEditor(key){const s=SITES.find(x=>x.key===key);if(!s)return;$('siteEdTitle').textContent='编辑线路 · '+(s.name||s.key);$('siteEdKey').value=s.key;$('siteEdName').value=s.name||'';$('siteEdGroup').value=s.group||'默认分组';$('siteEdApi').value=s.api||'';$('siteEdPlayUrl').value=s.playUrl||'';$('siteEdExt').value=s.ext||'';setSw('swSiteSearch',s.searchable!==false);$('btnSiteResetOv').style.display=s.overridden?'inline-flex':'none';")
                .append(
                        "const preset=(ST.siteGroups||['默认分组','常用秒播','4K网盘','备用线路']);$('siteEdGrpChips').innerHTML=preset.map(g=>'<button class=\"fchip\" data-act=\"siteEdGrpChip\" data-g=\"'+esc(g)+'\">'+esc(g)+'</button>').join('');openModal('siteEditModal');}\n")
                .append(
                        "function submitSiteEdit(){const key=$('siteEdKey').value.trim(),name=$('siteEdName').value.trim(),group=$('siteEdGroup').value.trim()||'默认分组',apiVal=$('siteEdApi').value.trim(),playUrl=$('siteEdPlayUrl').value.trim(),ext=$('siteEdExt').value,searchable=getSw('swSiteSearch');if(!name||!apiVal)return toast('线路名称与接口地址不能为空');safeRun(async()=>{const r=await api('sites',{action:'edit',key,name,group,api:apiVal,playUrl,ext,searchable});toast(r.ok?(r.message||'已保存线路修改'):(r.error||'保存失败'));if(r.ok){closeModal('siteEditModal');load();}});}\n")
                .append(
                        "function resetSiteOverrideFromModal(){const key=$('siteEdKey').value.trim();if(!key||!confirm('确定恢复该线路的原始配置？'))return;safeRun(async()=>{const r=await api('sites',{action:'resetOverride',key});toast(r.ok?(r.message||'已恢复原始配置'):(r.error||'失败'));if(r.ok){closeModal('siteEditModal');load();}});}\n")
                .append(
                        "function renderSearchGroups(){const act=SEARCH_GROUPS.find(g=>g.scopeToken===ACTIVE_SEARCH_SCOPE);$('sgActiveBadge').textContent=act?('当前：'+act.name):(ACTIVE_SEARCH_SCOPE?'当前：自定义范围':'全部分组');")
                .append(
                        "$('sgList').innerHTML=SEARCH_GROUPS.length?SEARCH_GROUPS.map(g=>'<div class=\"item\"><div class=\"item-top\"><div class=\"nm\">★ '+esc(g.name)+'</div>'+(g.scopeToken===ACTIVE_SEARCH_SCOPE?'<span class=\"badge ok\">当前搜索分组</span>':'')+'<span class=\"badge\">可用 '+(g.activeCount||0)+'/'+(g.totalCount||0)+'</span></div>'")
                .append(
                        "+'<div class=\"acts\"><button class=\"btn sm pri\" data-act=\"sgUse\" data-scope=\"'+esc(g.scopeToken)+'\">设为搜索分组</button><button class=\"btn sm ok\" data-act=\"sgMem\" data-id=\"'+esc(g.id)+'\">勾选站点线路</button><button class=\"btn sm\" data-act=\"sgRen\" data-id=\"'+esc(g.id)+'\">改名</button><button class=\"btn sm dan\" data-act=\"sgDel\" data-id=\"'+esc(g.id)+'\">删除</button></div></div>').join(''):'<div class=\"muted\">暂无自定义搜索分组，上方输入名称即可创建。</div>';}\n")
                .append(
                        "function createSearchGroup(){const name=($('sgNewName').value||'').trim();if(!name)return toast('请输入分组名称');safeRun(async()=>{const r=await api('groups',{action:'create',name});toast(r.ok?(r.message||'已创建'):(r.error||'创建失败'));if(r.ok){$('sgNewName').value='';await load();if(r.id)openSgMembersModal(r.id);}});}\n")
                .append(
                        "function renameSearchGroup(id){const g=SEARCH_GROUPS.find(x=>x.id===id);const nm=prompt('修改分组名称',g?g.name:'');if(!nm||!nm.trim())return;safeRun(async()=>{const r=await api('groups',{action:'rename',id,name:nm.trim()});toast(r.ok?(r.message||'已更新'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function deleteSearchGroup(id){const g=SEARCH_GROUPS.find(x=>x.id===id);if(!confirm('确定删除搜索分组「'+(g?g.name:id)+'」？'))return;safeRun(async()=>{const r=await api('groups',{action:'delete',id});toast(r.ok?(r.message||'已删除'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function setActiveSearchGroup(scope){safeRun(async()=>{const r=await api('groups',{action:'setActive',scope});toast(r.ok?(r.message||'已切换'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function openSgMembersModal(id){const g=SEARCH_GROUPS.find(x=>x.id===id);if(!g)return;SG_EDIT={id:g.id,name:g.name,keys:new Set(g.siteKeys||[])};$('sgMemTitle').textContent='勾选站点线路 · '+g.name;$('sgMemQ').value='';renderSgMembersModal();openModal('sgMembersModal');}\n")
                .append(
                        "function sgVisibleSites(){const q=($('sgMemQ').value||'').trim().toLowerCase();return SITES.filter(s=>s.searchable!==false&&s.available!==false&&(!q||(s.name+s.group+s.api+s.key).toLowerCase().includes(q)));}\n")
                .append(
                        "function renderSgMembersModal(){const list=sgVisibleSites();$('sgMemCnt').textContent='已选 '+SG_EDIT.keys.size+' 条';")
                .append(
                        "$('sgMemList').innerHTML=list.length?list.map(s=>{const on=SG_EDIT.keys.has(s.key);return '<div class=\"kv\"><div><div class=\"nm\">'+esc(s.name)+'</div><div class=\"muted\">'+esc(s.group||'默认分组')+' · '+esc(s.api||'')+'</div></div><div class=\"sw '+(on?'on':'')+'\" data-act=\"sgMemTog\" data-key=\"'+esc(s.key)+'\"></div></div>';}).join(''):'<div class=\"muted\">没有匹配的可搜索站点线路</div>';}\n")
                .append(
                        "function toggleSgMemKey(k){if(!k)return;if(SG_EDIT.keys.has(k))SG_EDIT.keys.delete(k);else SG_EDIT.keys.add(k);renderSgMembersModal();}\n")
                .append(
                        "function sgToggleAllVisible(on){sgVisibleSites().forEach(s=>{if(on)SG_EDIT.keys.add(s.key);else SG_EDIT.keys.delete(s.key);});renderSgMembersModal();}\n")
                .append(
                        "function saveSgMembers(setActive){safeRun(async()=>{const r=await api('groups',{action:'setMembers',id:SG_EDIT.id,siteKeys:Array.from(SG_EDIT.keys),setActive});toast(r.ok?(r.message||'已保存'):(r.error||'保存失败'));if(r.ok){closeModal('sgMembersModal');load();}});}\n")
                .append(
                        "function renderVerify(v){const run=!!v.running;const tot=v.total||0,chk=v.checked||0;$('vState').textContent=run?'核验中 '+chk+'/'+tot:(tot?'已完成 '+chk+'/'+tot:'空闲');$('vState').className='badge '+(run?'warn':(tot?'ok':''));")
                .append(
                        "$('vBar').style.width=(tot?Math.round(chk*100/tot):0)+'%';$('vMsg').textContent=tot?('可用 '+(v.okCount||0)+' · 异常/空源 '+(v.failCount||0)+' · 跳过 '+(v.skipCount||0)):'点击开始一键核验全部站点';")
                .append(
                        "const items=v.items||[];$('vList').innerHTML=items.slice(0,120).map(x=>'<div class=\"kv\"><span>'+esc(x.name)+' <span class=\"muted\">'+esc(x.detail||'')+'</span></span><span class=\"badge '+(x.status==='ok'?'ok':(x.status==='fail'?'err':''))+'\">'+esc(x.statusLabel||x.status)+'</span></div>').join('');")
                .append(
                        "if(run&&!VTMR){VTMR=setInterval(()=>{safeRun(async()=>{const r=await api('verify/status');if(r.ok&&r.data){renderVerify(r.data);if(!r.data.running){clearInterval(VTMR);VTMR=null;load();}}});},1200);}}\n")
                .append(
                        "function verifyAct(action){safeRun(async()=>{const r=await api('verify',{action});toast(r.ok?(r.message||'已执行'):(r.error||'失败'));if(r.ok&&r.data)renderVerify(r.data);});}\n")
                .append(
                        "function cleanAct(action){safeRun(async()=>{const r=await api('clean',{action});toast(r.ok?(r.message||'清理完成'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "function renderCache(c,p){$('cTotal').textContent=c.totalLabel||'0 B';$('cStats').innerHTML=[['封面海报',c.posterLabel],['高清剧照与艺术字',c.artworkLabel],['片单快照',c.snapshotLabel],['播放临时缓存',c.mediaLabel]].map(x=>'<div class=\"kv\"><span>'+x[0]+'</span><span>'+esc(x[1]||'0 B')+'</span></div>').join('');")
                .append(
                        "if(p&&p.autoMode!==undefined)$('cAutoMode').value=String(p.autoMode);if(p&&p.limitMb!==undefined)$('cLimitMb').value=String(p.limitMb);}\n")
                .append(
                        "function saveCachePolicy(){safeRun(async()=>{const r=await api('clean',{action:'policy',autoMode:+$('cAutoMode').value,limitMb:+$('cLimitMb').value});toast(r.ok?(r.message||'缓存策略已保存'):(r.error||'失败'));if(r.ok)load();});}\n")
                .append(
                        "const GROUPS={setSrc:[['subscription_auto_update','订阅源每天自动更新','bool'],['search_threads','同时搜索来源数','sel',[[2,'2 个'],[4,'4 个'],[6,'6 个']]],['search_timeout','单源超时秒数','sel',[[10,'10 秒'],[20,'20 秒'],[30,'30 秒']]],['native_python_enabled','内置 CPython 爬虫引擎','bool'],['webview_js_fallback','异步 JS WebView 兜底','bool'],['experimental_csp','启用来源扩展','bool'],['only_allow_https_plugins','仅允许 HTTPS 插件','bool']],")
                .append(
                        "setPlay:[['auto_next','自动连播下一集','bool'],['aspect','画面比例','sel',[[0,'自适应'],[1,'铺满'],[2,'16:9'],[3,'4:3']]],['player_skip_countdown','片尾自动下一集倒计时','bool'],['repeat_mode','循环模式','sel',[[0,'顺序播放'],[1,'单集循环']]],['audio_effect','音效增强','sel',[[0,'关闭'],[1,'影院环绕'],[2,'人声清晰'],[3,'夜间轻声']]],['loudness_boost','音量增益','sel',[[0,'标准'],[4,'+4dB'],[8,'+8dB'],[12,'+12dB']]],['picture_effect','画质滤镜','sel',[[0,'原色'],[1,'鲜明'],[2,'影院暖色'],[3,'暗部增强']]],['player_engine','播放器内核','sel',[[0,'Exo (Media3)'],[3,'MPV'],[2,'IJK 兼容'],[1,'系统播放器']]],['decoder_mode','解码方式','sel',[[0,'自动'],[1,'硬解'],[2,'软解']]],['video_output','视频渲染','sel',[[0,'SurfaceView (默认)'],[1,'TextureView']]],['tunneled_playback','隧道播放（4K 帧同步）','bool'],['hdr_tone_mapping','MPV HDR 色调映射','bool'],['anime4k_enabled','Anime4K 超分','bool'],['hls_proxy_enabled','HLS 本地加速代理','bool'],['hls_ad_strip','切片去插播广告','bool'],['media_cache_mb','缓存空间 (MB)','sel',[[64,'64 MB'],[128,'128 MB'],[256,'256 MB'],[512,'512 MB']]],['buffer_seconds','预缓冲秒数','sel',[[15,'15 秒'],[30,'30 秒'],[45,'45 秒'],[50,'50 秒']]],['software_audio','软件音频解码','bool'],['tv_mpv_passthrough','HDMI 音频源码直通（Exo / MPV）','bool'],['prefer_aac','优先 AAC 音轨','bool']],")
                .append(
                        "setSub:[['subtitle_size','字幕大小 (20-80)','num'],['subtitle_bottom','字幕底部边距 (8-120)','num'],['subtitle_style','字幕样式','sel',[[0,'白色描边'],[1,'黄色描边'],[2,'半透明黑底']]],['audio_track_preference','音轨偏好','sel',[[0,'默认'],[1,'中文优先'],[2,'原声优先']]]],")
                .append(
                        "setUi:[['tv_home_poster_source','首页顶部海报来源','sel',[[0,'自动拉取（默认）'],[1,'从订阅源中拉取']]],['tv_glow_preset','柔光配色预设','sel',[[0,'深海靛蓝'],[1,'暮光紫晶'],[2,'极光翡翠'],[3,'琥珀暖金']]],['tv_player_style','播放界面样式','sel',[[0,'极简无框影院'],[1,'专业双层仪表']]],['ui_scale_percent','界面缩放 (%)','sel',[[100,'100% 标准'],[110,'110% 放大'],[120,'120% 更大']]],['nav_scale_percent','导航栏缩放 (%)','sel',[[85,'85%'],[100,'100%'],[115,'115%'],[130,'130%'],[140,'140%']]],['home_columns','首页每行海报','sel',[[5,'5 张'],[6,'6 张'],[7,'7 张'],[8,'8 张']]],['tv_glass_tier','界面毛玻璃质感','sel',[[0,'自动推荐'],[1,'影院通透玻璃'],[2,'平衡柔光玻璃'],[3,'极简高对比']]],['tv_focus_sound','遥控焦点音效','bool'],['reduced_transparency','减少透明效果','bool'],['startup_animation','开屏动画','bool'],['reduced','减少动态效果','bool'],['tv_player_top_right_hud','播放右上角进度时间','bool'],['player_slim_progress','播放底部细进度条','bool'],['player_start_spec_hud','起播画质规格提示','bool']],")
                .append(
                        "setSync:[['update_mode','更新检查通道','sel',[['notify','自动提醒（推荐）'],['download','后台自动下载'],['off','仅手动检查']]]]};\n")
                .append(
                        "function renderSettings(s){$('s_tmdb_api_key').value=s.tmdb_api_key||'';$('s_tmdb_api_proxy').value=s.tmdb_api_proxy||'';$('s_tmdb_image_proxy').value=s.tmdb_image_proxy||'';")
                .append(
                        "Object.keys(GROUPS).forEach(gid=>{$(gid).innerHTML=GROUPS[gid].map(f=>{const k=f[0],lb=f[1],tp=f[2],v=s[k];if(tp==='bool')return '<div class=\"kv\"><span>'+lb+'</span><div class=\"sw '+(v?'on':'')+'\" data-sk=\"'+k+'\" onclick=\"this.classList.toggle(\\'on\\')\"></div></div>';")
                .append(
                        "if(tp==='sel')return '<label class=\"lbl\">'+lb+'</label><select data-sk=\"'+k+'\">'+f[3].map(o=>'<option value=\"'+esc(o[0])+'\" '+(String(v)===String(o[0])?'selected':'')+'>'+esc(o[1])+'</option>').join('')+'</select>';")
                .append(
                        "return '<label class=\"lbl\">'+lb+'</label><input type=\"'+(tp==='num'?'number':'text')+'\" data-sk=\"'+k+'\" value=\"'+esc(v==null?'':v)+'\"/>';}).join('');});}\n")
                .append(
                        "function saveSettings(){const payload={tmdb_api_key:$('s_tmdb_api_key').value.trim(),tmdb_api_proxy:$('s_tmdb_api_proxy').value.trim(),tmdb_image_proxy:$('s_tmdb_image_proxy').value.trim()};")
                .append(
                        "document.querySelectorAll('[data-sk]').forEach(el=>{const k=el.dataset.sk;if(el.classList.contains('sw'))payload[k]=el.classList.contains('on');else if(el.type==='number'||(el.tagName==='SELECT'&&/^-?\\d+$/.test(el.value)))payload[k]=Number(el.value);else payload[k]=el.value;});")
                .append(
                        "safeRun(async()=>{const r=await api('settings',payload);toast(r.ok?(r.message||'设置已保存到电视'):(r.error||'保存失败'));if(r.ok)load();});}\n")
                .append(
                        "function testTmdb(){toast('正在测试 TMDB 连接…');safeRun(async()=>{const r=await api('tmdb/test',{apiKey:$('s_tmdb_api_key').value.trim(),apiProxy:$('s_tmdb_api_proxy').value.trim()});toast(r.ok?(r.connected?'TMDB 连接正常 ✓':(r.detail||r.message||'连接失败')):(r.error||'测试失败'));});}\n")
                .append("applyHashTab();load();\n");
    }

    private static String jsQuote(String s) {
        if (s == null) return "\"\"";
        return "\""
                + s.replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("<", "\\u003c")
                        .replace(">", "\\u003e")
                + "\"";
    }
}
