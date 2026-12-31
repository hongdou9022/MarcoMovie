import { cloneVNode, computed, h, onBeforeUnmount, onMounted, reactive, ref, shallowRef } from "vue";
import { icon } from "./icons.js";
import { ABIS, normalizeProxy, normalizeRepository, selectRelease, updateSettings } from "../../shared/update-policy.mjs";
import "./updates-page.css";

const titles = {
  "android-mobile": "手机 / 平板", "android-tv": "Android TV",
  windows: "Windows", ios: "iOS / iPadOS",
};
const names = {
  never: "尚未检查", checking: "正在检查", ready: "检查成功", empty: "暂无发布",
  rate_limited: "GitHub 请求限流", unavailable: "暂时无法连接", invalid_manifest: "清单校验失败", expired: "清单已过期",
};
const messages = {
  conflict: "其他窗口已经更改配置，请重新读取后再编辑。",
  check_running: "网站正在检查，请稍后刷新状态。",
  invalid_settings: "请核对仓库、检查间隔和下载线路。",
  https_required: "请使用 HTTPS 或本机地址管理更新。",
  forbidden: "仅网站管理员可以修改更新配置。",
  not_found: "当前网站版本还不支持更新配置，请先升级服务端。",
};
const presets = ["https://gh-proxy.org/", "https://ghfast.top/"];
const stamp = ms => ms ? new Date(ms).toLocaleString("zh-CN", {
  month:"numeric",day:"numeric",hour:"2-digit",minute:"2-digit",hour12:false,
}) : "暂无";
const short = u => u.replace(/^https:\/\//,"").replace(/\/$/,"");
const hint = s => h("small",s);
const chip = (text,tone="") => h("span",{class:["up-chip",tone]},text);
const field = (label,node) => h("label",{class:"up-field"},[h("b",label),cloneVNode(node,{"aria-label":label})]);

export const UpdatesPage = {
  props:{request:{type:Function,required:true}},
  setup({ request }) {
    const source = "admin/updates";
    const saved = shallowRef(null), form = ref(null), busy = ref(""), error = ref(""), note = ref("");
    const proxy = ref(""), proxyHint = ref(""), proxyInput = ref(null);
    const trial = reactive({ platform:"android-tv", abi:"armeabi-v7a", build:"", os:"", channel:"stable" });
    const testing = ref(false);
    let alive = true;
    const repository = computed(()=>{
      try {return normalizeRepository(form.value.repository)} catch {return ""}
    });
    const dirty = computed(()=>{
      if(!saved.value) return false;
      const draft = form.value, initial = saved.value.settings;
      return !repository.value || repository.value !== initial.repository ||
        ["enabled","allowPreview","intervalHours"].some(k => draft[k] !== initial[k]) ||
        JSON.stringify(initial.proxies) !== JSON.stringify(draft.proxies);
    });
    function apply(data) {
      saved.value = data;
      const s = data.settings;
      form.value = { ...s, repository:"https://github.com/"+s.repository, proxies:s.proxies.map(v=>({...v})) };
    }
    function edit() { error.value = note.value = ""; }
    async function execute(action) {
      if (busy.value) return;
      edit();
      busy.value = action;
      let wrote = false;
      try {
        if(action==="read") {
          const data=await request(source);
          if(alive) apply(data);
          return;
        }
        if(proxy.value.trim()) {
          proxyHint.value="请先添加这条代理，或清空输入框。";
          proxyInput.value?.focus();
          return;
        }
        if(dirty.value) {
          let body;
          try {body=updateSettings(form.value)} catch {
            error.value="请填写 GitHub 仓库地址，例如 hongdou9022/MarcoMovie。";
            return;
          }
          const data = await request(source,"PATCH",body);
          if(!alive)return;
          apply(data);
          wrote=true;
          note.value="配置已保存。";
        }
        if(action==="check") {
          const data = await request(source+"/check","POST",{revision:saved.value.settings.revision});
          if(alive) {
            apply(data);
            note.value=(wrote?"配置已保存，":"")+names[data.status.state]+"。";
          }
        }
      } catch(e) {
        const code=String(e.message).split(" · ")[0];
        if(alive) error.value=(wrote?"配置已保存。":"")+(messages[code]||"暂时无法完成操作，请检查连接后重试。");
      } finally {if(alive) busy.value=""}
    }
    onMounted(()=>execute("read"));
    onBeforeUnmount(()=>{alive=false});
    const button = (label,action,props={})=>h("button",{
      type:"button",onClick:action,...props,disabled:!!busy.value||props.disabled,
    },label);
    const toggle = (key,label)=>button(h("i"),()=>{
      edit();form.value[key]=!form.value[key];
    },{role:"switch",class:"switch","aria-label":label,"aria-checked":String(form.value[key])});
    function header(){
      const checkText=busy.value==="check"?"检查中…":dirty.value?"保存并检查":"立即检查";
      return h("header",{class:"page-head"},[
        h("div",[h("h1","更新配置"),h("p",{class:["lead",note.value?"up-note":""],role:"status"},note.value||"网站统一检查版本，客户端连接后只接收适合本机的更新。")]),
        saved.value?h("div",{class:"actions-inline page-actions"},[
          button([icon("refresh"),checkText],()=>execute("check"),{"data-action":"check-updates"}),
          button(busy.value==="save"?"保存中…":"保存配置",()=>execute("save"),
            {class:"primary",disabled:!dirty.value,"data-action":"save-updates"}),
        ]):null,
      ]);
    }
    const heading = (glyph,title,side)=>h("div",{class:"panel-head"},[
      h("h2",[icon(glyph),title]),side,
    ]);
    function versionPanel() {
      const s = form.value;
      return h("section",{class:"panel"},[
        heading("cloud","版本来源",h("div",{class:"up-inline"},[hint("启用更新提示"),toggle("enabled","启用更新提示")])),
        h("div",{class:"up-body"},[
          h("div",[
            field("GitHub 仓库地址",h("input",{value:s.repository,disabled:!!busy.value,
              spellcheck:false,autocomplete:"off",maxlength:512,
              placeholder:"hongdou9022/MarcoMovie","aria-invalid":!repository.value,
              onInput:e=>{edit();s.repository=e.target.value}})),
            h("small",{class:!repository.value?"up-error":""},
              repository.value?"已识别仓库　"+repository.value:"请填写 GitHub 仓库链接或 owner/repo。"),
          ]),
          h("div",{class:"up-pair"},[
            field("检测方式",h("select",{disabled:true},[h("option","GitHub Releases")])),
            field("自动检查间隔",h("select",{disabled:!!busy.value,onChange:e=>{
              edit();s.intervalHours=Number(e.target.value);
            }},Array.from({length:24},(_,i)=>h("option",{value:i+1,selected:s.intervalHours===i+1},(i+1)+" 小时")))),
          ]),
          h("div",{class:"up-row"},[
            h("div",[h("b","允许预览版"),hint(s.allowPreview?"仅选择预览渠道的设备会收到预览版。":"所有设备仅检查正式版。")]),
            toggle("allowPreview","允许预览版"),
          ]),
          h("div",{class:"up-row"},[
            hint(s.enabled?"每 "+s.intervalHours+" 小时自动检查":"已暂停自动检查和客户端提示"),
            hint("检查失败时保留有效版本"),
          ]),
        ]),
      ]);
    }
    function add(raw) {
      const list=form.value.proxies;
      edit();proxyHint.value="";
      if(list.length>=6){proxyHint.value="最多可以配置 6 条代理。";return}
      try {
        const url=normalizeProxy(raw);
        if(list.some(p=>p.url===url)) {proxyHint.value="这条代理已在列表中。";return}
        list.push({url,enabled:true});
        proxy.value="";
      }catch{proxyHint.value="请填写公开的 HTTPS 域名，可附带路径。请移除账号、端口和查询参数。"}
    }
    function routesPanel() {
      const list=form.value.proxies, top=list.findIndex(p=>p.enabled);
      const full = list.length>=6;
      return h("section",{class:"panel"},[
        heading("subscription_lines","下载线路",chip(top<0?"仅使用直连":"失败自动切换","blue")),
        h("div",{class:"up-body up-routes"},[
          ...list.map((p,i)=>h("div",{class:"up-row up-route",key:p.url},[
            h("label",[
              h("input",{type:"checkbox",checked:p.enabled,disabled:!!busy.value,onChange:e=>{edit();p.enabled=e.target.checked}}),
              h("span",{title:p.url},short(p.url)),
            ]),
            h("div",{class:"up-inline"},[
              top===i?chip("首选","blue"):button("设为首选",()=>{
                edit();p.enabled=true;list.splice(i,1);list.unshift(p);
              },{class:"quiet","aria-label":"设为首选 "+short(p.url)}),
              presets.includes(p.url)?null:button(icon("trash",17),()=>{
                edit();list.splice(i,1);proxyHint.value="";
              },{class:"icon-button danger","aria-label":"移除 "+short(p.url)}),
            ]),
          ])),
          ...presets.filter(url=>!list.some(p=>p.url===url)).map(url=>
            button("添加 "+short(url),()=>add(url),{class:"quiet",disabled:full})),
          h("div",{class:"up-row up-route"},[h("b","GitHub 直连"),hint(top<0?"唯一线路":"最后尝试")]),
          h("form",{class:"up-inline up-add",onSubmit:e=>{e.preventDefault();if(!busy.value)add(proxy.value)}},[
            h("input",{ref:proxyInput,value:proxy.value,disabled:!!busy.value||full,autocomplete:"off",spellcheck:false,
              maxlength:240,placeholder:full?"已配置 6 条代理":"自定义 HTTPS 代理地址","aria-label":"自定义 HTTPS 代理地址",
              onInput:e=>{edit();proxy.value=e.target.value;proxyHint.value=""}}),
            button([icon("plus",17),"添加"],()=>add(proxy.value),{disabled:full}),
          ]),
          proxyHint.value?h("small",{class:"up-error",role:"alert"},proxyHint.value):null,
          hint("按上方顺序下载，可将任一代理设为首选。关闭所有代理后仅使用 GitHub 直连。"),
        ]),
      ]);
    }

    function trialPanel(data) {
      const pair = (key,label,choices)=>field(label,h("select",{
        onChange:e=>{trial[key]=e.target.value;if(key==="platform") trial.abi=ABIS[trial.platform][0]},
      },choices.map(([id,name])=>h("option",{value:id,selected:id===trial[key]},name))));
      const input = (key,label,placeholder)=>field(label,h("input",{
        inputmode:"numeric",value:trial[key],placeholder,maxlength:key==="os"?3:10,
        onInput:e=>{trial[key]=e.target.value},
      }));
      const device = {...trial,build:Number(trial.build),os:Number(trial.os)};
      const inputOK = /^[1-9]\d{0,9}$/.test(trial.build) && device.build < 2147483647 && /^[1-9]\d{0,2}$/.test(trial.os);
      let answer="填入设备的整数构建号和系统版本，即可预览匹配结果。";
      if(inputOK) {
        const releases=data.releases.map(r=>({...r,artifacts:Object.fromEntries(r.abis.map(v=>[v,true]))}));
        const result=selectRelease(device,data.settings,releases);
        const r=result.release;
        answer=r?"发现新版 "+r.versionName+"（"+r.build+"） · "+(r.channel==="stable"?"正式版":"预览版"):
          {disabled:"网站已关闭更新提示",empty:"当前渠道暂无发布",incompatible:"新版本不支持该系统或架构",current:"已是最新版本"}[result.state];
      }
      const android=trial.platform.startsWith("android");
      return h("div",{class:"up-trial"},[
        h("div",{class:"up-values"},[
          pair("platform","客户端",Object.entries(titles)),
          input("build","已安装构建号","如 139"),
          pair("abi","架构",ABIS[trial.platform].map(a=>[a,a])),
          input("os",android?"Android API":"系统主版本",android?"如 23":trial.platform==="ios"?"如 15":"如 10"),
          pair("channel","客户端渠道",[["stable","正式版"],["preview","预览版"]]),
        ]),
        h("div",{class:"up-result",role:"status"},answer),
        hint("使用已保存的设置在此页面试算，无需访问会员设备。Android 6.0 对应 API 23，Android 7.0 对应 API 24。"),
      ]);
    }
    const statusText = {
      never:"保存仓库地址后可立即检查。首次发布需在 GitHub 生成签名清单。",
      checking:"网站正在读取 GitHub 发布清单，请稍后刷新状态。",
      empty:"仓库尚无可用的签名发布。请确认仓库地址和 cloudtv 分支的 updates/index.json。",
      unavailable:"暂时无法获取发布清单，请检查站点网络和仓库地址。",
      rate_limited:"GitHub 暂时限制了请求，网站将按检查间隔与限流时间重试。",
      invalid_manifest:"版本清单未通过签名、版本或文件校验，本次结果未采用。",
      expired:"清单已过期。重新发布有效的签名清单后再检查。",
    };
    function board(data) {
      const { status:s, releases, settings }=data;
      const good = ["ready","empty","never","checking"].includes(s.state);
      const timeText = s.nextCheck>0 ? (s.nextCheck<=Date.now()?"等待调度":stamp(s.nextCheck)):"已暂停";
      const rows = Object.entries(titles).flatMap(([platform,name])=>{
        const items=releases.filter(r=>r.platform===platform).sort((a,b)=>b.build-a.build);
        if(!items.length)return [h("div",{class:"up-release up-missing",key:platform},[
          h("b",name),hint("暂无发布"),
        ])];
        return items.map(r=>{
          const available=settings.enabled&&(r.channel==="stable"||settings.allowPreview);
          const minimum=platform.startsWith("android")?"API "+r.minOS:(platform==="ios"?"iOS ":"Windows ")+r.minOS;
          return h("div",{class:"up-release",key:platform+r.channel},[
            h("div",[h("b",name),hint(r.channel==="stable"?"正式版":"预览版")]),
            h("span",{class:"up-version"},r.versionName+"（"+r.build+"）"),
            h("div",{class:"up-platform"},[r.abis.join(" / "),hint(minimum+" 及以上")]),
            chip(available?"已启用":settings.enabled?"未开放":"已暂停",available?"success":""),
          ]);
        });
      });
      return h("section",{class:"panel up-board"},[
        heading("devices","设备更新预览",h("div",{class:"up-inline"},[
          chip(busy.value==="check"?"正在检查":names[s.state],good?s.state==="ready"?"success":"blue":"warning"),
          button(icon("refresh",17),()=>execute("read"),{class:"icon-button",title:"刷新状态","aria-label":"刷新状态",disabled:dirty.value}),
        ])),
        h("div",{class:"up-meta"},[
          h("span","上次检查　"+stamp(s.lastAttempt)),h("span","上次成功　"+stamp(s.lastSuccess)),
          h("span","下次检查　"+timeText),
          s.expiresAt?h("span","清单到期　"+stamp(s.expiresAt)):null,
        ]),
        dirty.value?h("p",{class:"up-explain"},"当前结果来自已保存的 "+settings.repository+"。保存修改后预览会更新。"):null,
        statusText[s.state]?h("p",{class:["up-explain",!good?"warning":""]},
          statusText[s.state]+(s.cached?" 仍使用上次验证通过的清单。":"")):null,
        releases.length ? [
          h("div",{class:"up-release up-columns","aria-hidden":"true"},[
            h("span","客户端"),h("span","发布版本（构建号）"),h("span","架构与最低系统"),h("span","更新提示"),
          ]),
          ...rows,
          h("div",{class:"up-footer"},[
            hint("按设备的渠道、系统和架构匹配，仅推送更高的构建号。"),
            button(testing.value?"收起试算":"试算设备版本",()=>{testing.value=!testing.value},{"aria-expanded":testing.value}),
          ]),
          testing.value?trialPanel(data):null,
        ]:null,
      ]);
    }
    return ()=>h("div",{class:"updates-page","aria-busy":!!busy.value},[
      header(),
      error.value?h("div",{class:"up-feedback warning",role:"alert"},[
        h("span",error.value),button("重新读取",()=>execute("read")),
      ]):null,
      form.value?[
        h("div",{class:"up-grid"},[versionPanel(),routesPanel()]),
        board(saved.value),
      ]:!error.value?h("p",{class:"lead",role:"status"},"正在读取更新配置…"):null,
    ]);
  },
};
