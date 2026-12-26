
import {createApp,h,cloneVNode,ref,shallowRef,reactive,computed,onMounted,nextTick,useId} from "vue";
import {brand,icon,itemIcon} from "./icons.js";
import {browserSession} from "./browser-session.js";
import {BackupPage} from "./backup-page.js";
import {pinNames,pinText} from "../../shared/feed-names.mjs";
import "./style.css";

const pages = {
 sites:{name:"影视站",route:"sites",desc:"维护手工添加的影视站，集中管理启用状态、优先级与标签。"},
 feeds:{name:"采集来源",route:"feeds",desc:"管理从哪里抓取片源，查看采集结果。"},
 subscription_lines:{name:"托管线路",desc:"采集生成的线路随账号同步。来源内容只读，可管理启用、优先级、标签与备注。"},
 custom_lines:{name:"自定义线路",route:"custom-lines",desc:"单独管理手工维护的线路，不影响采集结果。"},
 live:{name:"直播源",route:"custom-lines",desc:"管理公开播放列表。手工源归在自定义线路，采集源跟随所属订阅更新。"},
 preview:{name:"订阅预览",desc:"按客户端接收的顺序查看当前账号已发布的线路。"},
 metadata:{name:"影视元数据",desc:"设置当前账号的剧照、简介与评分。客户端登录或刷新网站订阅后使用。"},
 devices:{name:"设备与设置",desc:"管理登录设备、密码和客户端同步。"},
 users:{name:"用户管理",desc:"添加大会员、重置大会员密码或删除账号。"},
 backup:{name:"数据导入导出",desc:"将片源配置备份到本地，或从 CloudTV 备份文件恢复。"},
 jobs:{name:"任务记录",desc:"追踪采集与发布任务，查看结果及重试。"},
};
const newPasswordMinLength=7;
const categories=["sites","feeds","subscription_lines","custom_lines"];
const deviceNames={android_phone:"Android 手机",android_pad:"Android 平板",android_tv:"Android 电视",windows:"Windows",ios_phone:"iPhone",ios_pad:"iPad"};
const feedGroups=[
 {key:"vod",title:"点播线路",kind:"线路",prefix:"",allow:"allowlist",deny:"denylist",include:"includeList"},
 {key:"live",title:"直播源",kind:"直播源",prefix:"直播",allow:"liveAllowlist",deny:"liveDenylist",include:"liveIncludeList"}
];
const exclusionReasons={not_whitelisted:"未命中白名单",blacklist:"命中黑名单",sensitive:"含敏感字段或不合规地址"};
const filterSummary=c=>{
 if(c.raw==null)return "";
 const kept=c.vod&&c.live?feedGroups.map(g=>g.title+"保留 "+c[g.key].keep+" / "+c[g.key].raw).join(" · "):"读取 "+c.raw+" 条，保留 "+c.keep+" 条";
 return [kept,c.pinned?"其中指定 "+c.pinned+" 条":null,...Object.entries(exclusionReasons).map(([key,reason])=>c[key]?reason+" "+c[key]:null)].filter(Boolean).join(" · ");
};
const safeJSON=(s,fallback={})=>{try{return typeof s==="string"?JSON.parse(s)||fallback:s||fallback}catch{return fallback}};
const enc=encodeURIComponent;
const formatDate=v=>v?new Intl.DateTimeFormat("zh-CN",{month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit",second:"2-digit"}).format(new Date(v)):"—";
const button=(label,onClick,props={})=>h("button",{type:"button",onClick,...props},label);
const input=(val,change,props={})=>h("input",{value:val,onInput:e=>change(e.target.value),...props});
const check=(val,change,props={})=>h("input",{type:"checkbox",checked:val,onChange:e=>change(e.target.checked),...props});
const select=(val,change,items,props={})=>h("select",{value:val,onChange:e=>change(e.target.value),...props},items.map(([value,label])=>h("option",{key:value,value},label)));
const label=(name,control,help)=>{
 const id="field-help-"+name.replace(/\s+/g,"-");
 const field=h("label",{class:"field"},[h("span",name),help?cloneVNode(control,{"aria-describedby":id}):control]);
 return help?h("div",{class:"field"},[field,h("small",{id},help)]):field;
};
const tagColors=new Map([["剧集","purple"],["综合","purple"],["高清","green"],["纪录片","warm"],["动漫","pink"]]);
const badge=(text,kind="")=>h("span",{class:["tag",kind||tagColors.get(text)]},text);
const iconButton=(name,label,fn,props={})=>button(icon(name),fn,{class:"icon-button","aria-label":label,title:label,...props});
const action=(name,label,fn,props={})=>button([icon(name,18),label],fn,props);
const search=(value,change,placeholder,name)=>h("label",{class:"search-box"},[
 icon("search"),input(value,change,{type:"search",placeholder,"aria-label":name})
]);

// Use the browser's top layer so table scrolling cannot clip a row menu.
const ActionMenu={
 props:["label","trigger","disabled"],
 setup(props,{slots}){
  const id=useId(),anchor=ref(),popup=ref();
  function place(){
   const menu=popup.value;
   if(!menu?.matches(":popover-open"))return;
   const box=anchor.value.getBoundingClientRect();
   menu.style.left=Math.max(8,box.right-menu.offsetWidth)+"px";
   menu.style.top=(box.bottom+menu.offsetHeight+12>innerHeight?Math.max(8,box.top-menu.offsetHeight-6):box.bottom+6)+"px";
  }
  return ()=>h("div",{class:"menu-anchor"},[
   button(props.trigger||icon("more"),undefined,{ref:anchor,popovertarget:id,class:props.trigger?"who":"icon-button",
     "aria-label":props.label,title:props.label,disabled:props.disabled,onClick:()=>requestAnimationFrame(place)}),
   h("div",{popover:"auto",ref:popup,id,class:"action-menu",onToggle:place,
    onClick:e=>{if(e.target.closest("button"))popup.value.hidePopover()}},slots.default())
  ]);
 }
};
const grid=children=>h("div",{class:"form-grid"},children);
const section=(title,body,header)=>h("section",{class:"panel"},[title? h("div",{class:"panel-head"},[h("h2",title),header]):null,...body]);
const table=(head,rows,empty="暂无记录。")=>h("div",{class:"table-scroll",tabindex:0,"aria-label":"可横向滚动的数据表"},[
 h("table",[h("thead",h("tr",head.map((x,i)=>h("th",{key:i,scope:"col"},[x])))),h("tbody",rows.length?rows.map((r,i)=>
 h("tr",{key:r.key??i,...(r.attrs||{})},r.cells.map((v,j)=>h("td",{key:j},Array.isArray(v)?v:[v])))):
 h("tr",[h("td",{colspan:head.length,class:"empty"},empty)]))])
]);
const themeKey="cloudtv:web-theme";
const readTheme=()=>{try{return localStorage.getItem(themeKey)||"system"}catch{return "system"}};

createApp({
 setup(){
  const user=ref(null), page=ref("sites"), catalog=ref({items:[],categories:{},global:{}}),
   other=ref([]), sub=ref({}), profile=ref(null), tags=ref([]), loading=ref(true), initialized=ref(null);
  const busy=ref(false), error=ref(""), notice=ref(""), modal=shallowRef(null), modalError=ref(""), modalBusy=ref(false), dialog=ref(null);
  const query=ref(""), status=ref(""), source=ref(""), tag=ref(""), picked=ref([]), settingsTab=ref("devices");
  const auth=reactive({name:"",password:"",confirm:"",install:""});
  const snapshot=shallowRef(null),rawView=ref(false);
  const feedRuns=reactive({}), theme=ref(readTheme()), system=matchMedia("(prefers-color-scheme: dark)"), isDark=ref(system.matches);
  const isAdmin=computed(()=>user.value?.role==="admin");
  const authenticator=browserSession({onSignedOut:()=>{
    resetSession();error.value="登录状态已更改，请重新登录。";
  }}),req=authenticator.request;
  let epoch=0,loadTicket=0,dialogOpener=null;
  const initHeaders={"Content-Type":"application/json"};
  const compact=matchMedia("(max-width: 860px)"),mobile=ref(compact.matches),drawer=ref(),descending=ref(false);
  compact.addEventListener("change",e=>{drawer.value?.close();mobile.value=e.matches});
  function dismissMenus(){
   document.querySelector(".action-menu:popover-open")?.hidePopover();
  }
  window.addEventListener("resize",dismissMenus);
  document.addEventListener("scroll",dismissMenus,true);
  function setTheme(t,persist=true){
   theme.value=["system","light","dark"].includes(t)?t:"system";
   document.documentElement.dataset.theme=theme.value==="system"?(isDark.value?"dark":"light"):theme.value;
   if(persist)try{localStorage.setItem(themeKey,theme.value)}catch{}
  }
  system.addEventListener("change",e=>{isDark.value=e.matches;if(theme.value==="system")setTheme("system",false)});
  window.addEventListener("storage",e=>{if(e.key===themeKey||e.key===null)setTheme(readTheme(),false)});
  setTheme(theme.value,false);
  const systemTheme=()=>action("system","跟随系统",()=>setTheme("system"),{"aria-pressed":theme.value==="system",class:"system-theme"});
  function globalTheme(){
   const dark=theme.value==="system"?isDark.value:theme.value==="dark";
   return h("div",{class:"theme-controls"},[
    iconButton(dark?"moon":"sun","切换深浅色",()=>setTheme(dark?"light":"dark"),{
     title:dark?"切换到浅色模式":"切换到深色模式","aria-pressed":dark,"data-action":"theme","data-theme-toggle":""
    }),user.value?null:systemTheme()
   ]);
  }
  function clearTable(){picked.value=[];query.value="";status.value="";source.value="";tag.value="";descending.value=false}
  function resetSession(){
   epoch++;loadTicket++;user.value=null;closeModal(true);catalog.value={items:[],categories:{},global:{}}; other.value=[];sub.value={};tags.value=[];profile.value=null;auth.password=auth.confirm=auth.install="";clearTable();
   notice.value="";for(const k of Object.keys(feedRuns))delete feedRuns[k];
   snapshot.value=null;rawView.value=false;
  }
  async function publicApi(path,options={}){
   let r=await fetch("/api/v2/"+path,{credentials:"same-origin",...options}),data=await r.json();
   if(!r.ok)throw Error((data.error||r.status)+" · "+(data.requestId||""));
   return data;
  }
  async function load(){
    if(!user.value)return;
    const ticket=++loadTicket,a=epoch,p=page.value;
    const result=await Promise.all([req("catalog"),p==="users"?req("admin/users"):p==="jobs"?req("admin/runs"):p==="devices"?req("me/devices"):p==="metadata"?req("me/media-settings"):Promise.resolve([]),["devices","preview"].includes(p)?req("me/subscription"):Promise.resolve({}),
      p==="preview"?req("me/subscription/config").catch(e=>{
        if(/^pending\b/.test(e.message))return {pending:true};
        throw e;
      }):null]);
    if(a!==epoch||ticket!==loadTicket||p!==page.value)return;
    catalog.value=result[0];other.value=result[1];sub.value=result[2];snapshot.value=result[3];
    const available=new Set(catalog.value.items.filter(i=>i.category===p).map(i=>i.id));picked.value=picked.value.filter(id=>available.has(id));
  }
  function friendly(err){
    const msg=err?.message||String(err);
    return msg.replace(/^conflict\b/,"配置已在其他设备更新，请核对最新状态后重试")
      .replace(/^unapproved_feed\b/,"请填写有效的 HTTP 或 HTTPS 地址（域名或 IP，可带端口），不能包含账号、密码或锚点")
      .replace(/^feed_html\b/,"来源返回了网页，请检查是否复制了完整的 TVBox 接口地址（含端口和路径）")
      .replace(/^feed_unreachable\b/,"采集服务器未能从该地址获取配置，请检查端口、路径和网络")
      .replace(/^feed_timeout\b/,"获取配置超时，请稍后重试")
      .replace(/^feed_limits\b/,"配置过大、层级过深或存在循环引用")
      .replace(/^invalid_config\b/,"无法识别订阅配置，请检查是否为有效的 TVBox 或 JSON 配置")
      .replace(/^duplicate_key\b/,"来源包含内容不同但标识相同的线路")
      .replace(/^feed_refresh_failed\b/,"采集失败，请检查来源后重试")
      .replace(/^metadata_(not_ready|key_missing|key_invalid|unavailable)\b/,"网站尚未就绪，请检查元数据存储和加密密钥")
      .replace(/^confirm_metadata_proxy\b/,"切换 TMDB 接口代理会改变密钥接收方，请重新输入 API Key 确认")
      .replace(/^invalid_metadata_proxy\b/,"代理需使用 HTTPS 地址，不支持账号、查询参数或片段")
      .replace(/^invalid_metadata_key\b/,"请检查 API Key 或 Token，启用网站配置需要有效密钥")
      .replace(/^invalid_metadata\b/,"请核对元数据选项")
      .replace(/^invalid_live\b/,"请检查直播源名称与网址。使用公开 HTTP(S) 地址，去掉账号、查询参数和片段")
      .replace(/^bad_credentials\b/,"用户名或密码不正确")
      .replace(/^password_policy\b/,"密码应为 "+newPasswordMinLength+"–256 个字符")
      .replace(/^forbidden\b/,"没有权限执行此操作")
      .replace(/^already_initialized\b/,"管理员已创建，请直接登录");
  }
  const run=fn=>async()=>{
    if(busy.value||modalBusy.value)return;
    const t=epoch;busy.value=true;error.value="";notice.value="";
    try{await fn()}catch(e){if(t===epoch)error.value=friendly(e)}finally{busy.value=false}
  };
  const change= (path,method,body,message="已保存")=>run(async()=>{await req(path,method,body);await load();notice.value=message});
  async function startup(){
    try{
      let result=await publicApi("bootstrap/status");
      initialized.value=result.initialized??true;
    }catch{initialized.value=true}
    if(initialized.value)try{user.value=await authenticator.startup();await load()}catch{if(user.value)error.value="暂时无法读取目录，请刷新重试。"}
    loading.value=false;
  }
  onMounted(startup);
  function choose(p){
    return run(async()=>{
      if(["users","jobs","backup"].includes(p)&&!isAdmin.value)return;
      drawer.value?.close();window.scrollTo(0,0);
      page.value=p;snapshot.value=null;rawView.value=false;other.value=[];clearTable();profile.value=null;settingsTab.value="devices";await load();
    });
  }
  async function openModal(title,fields,submit,opts={}){
    if(modal.value)closeModal(true);
    dialogOpener=document.activeElement;modalError.value="";
    const m={title,fields,submit,...opts};modal.value=m;
    await nextTick();
    if(modal.value===m&&!dialog.value?.open)dialog.value?.showModal();
  }
  function closeModal(force=false){
    if(modalBusy.value&&!force)return;
    modal.value?.cleanup?.();if(dialog.value?.open)dialog.value.close();
    modal.value=null;modalError.value="";
    if(dialogOpener?.isConnected)dialogOpener.focus();dialogOpener=null;
  }
  async function submitModal(e){
    e?.preventDefault();
    const m=modal.value;if(!m?.submit||modalBusy.value)return;
    modalBusy.value=true;modalError.value="";const t=epoch;
    try{const result=await m.submit();if(t===epoch&&modal.value===m&&result!==false)closeModal(true)}
    catch(e){if(t===epoch&&modal.value===m){modalError.value=friendly(e);m.onError?.(e);if(/^conflict|^catalog_changed/.test(e.message))await load().catch(()=>{})}}
    finally{modalBusy.value=false}
  }
  function drawModal(){
    const m=modal.value;
    return m?h("dialog",{ref:dialog,class:["app-dialog",m.wide?"wide":""],"aria-labelledby":"dialog-title",onCancel:e=>{e.preventDefault();closeModal()}},[
      h("form",{onSubmit:submitModal},[
       h("div",{class:"dialog-head"},[h("h2",{id:"dialog-title"},m.title),iconButton("close","关闭弹窗",()=>closeModal(),{disabled:modalBusy.value})]),
       h("div",{class:"dialog-body"},m.fields()),
       modalError.value?h("p",{class:"alert error",role:"alert"},modalError.value):null,
       m.submit?h("div",{class:"dialog-footer"},[
        h("div",m.extra?m.extra():null),
        h("div",{class:"actions-inline"},[button("取消",()=>closeModal(),{disabled:modalBusy.value}),h("button",{class:m.danger?"danger-filled":"primary",type:"submit",disabled:modalBusy.value||Boolean(m.disabled?.())},modalBusy.value?"处理中…":m.confirm||"保存")])
       ]):null,
      ])
    ]):null;
  }
  const unwrap=(scope,k)=>((k?catalog.value.categories?.[k]:catalog.value.global)||{});
  const updateScope=(scope,on,k,id)=>change("me/follow","PUT",{
      scope,follow:on,modeRevision:catalog.value.modeRevision,...(k?{category:k}:{}),...(id?{itemId:id}:{})
  },on?"已沿用管理员设置":"已保留当前启用状态");
  const patchEnabled=(rows,enabled)=>req(isAdmin.value?"admin/defaults":"me/selections","PATCH",{
    items:rows.map(i=>({category:i.category,itemId:i.id,enabled})),...(!isAdmin.value?{modeRevision:catalog.value.modeRevision}:{})
  });
  const toggle=i=>run(async()=>{await patchEnabled([i],!i.enabled);await load();notice.value="已更新启用状态"});
  const scopeDialog=(k)=>openModal(k?"分类设置 · "+pages[k].name:"客户端同步设置",()=>{
   const s=unwrap(k?"category":"global",k);
   return [h("p",{class:"lead"},"这些操作会更新整个"+(k?"分类":"账号")+"，不受当前筛选或勾选限制。只想改所选项目时请用「批量操作」。"),
    h("p","正在沿用 "+(s.following||0)+" / "+(s.total||0)+" 项。"+
     (k?"新增项目："+(s.newItemsFollow?"沿用管理员设置":"独立设置"):"")),
    h("div",{class:"actions-inline"},[true,false].map(on=>button(on?"全部沿用管理员设置":"全部改为独立设置",()=>{
     closeModal();void updateScope(k?"category":"global",on,k)()
    },{class:on?"primary":""})))];
  });


  function switchButton(i,type,on,fn,disabled=false){
   const label=type==="follow"?"沿用管理员设置":"启用";
   return h("div",{class:"row-switch"},[button(h("i",{"aria-hidden":"true"}),fn,{
    class:"switch",role:"switch","aria-label":i.name+" "+label,"aria-checked":!!on,disabled:disabled||busy.value,
    title:type==="follow"?"沿用管理员为此项设定的启用状态；关闭时保留当前值，可独立启停。":
     disabled?"正在沿用管理员设置。关闭沿用后可独立启停。":"切换启用状态"
   }),type==="follow"?h("small",on?"沿用":"独立"):null]);
  }
  const selectedRows=k=>catalog.value.items.filter(i=>i.category===k&&picked.value.includes(i.id));
  async function refreshTags(){tags.value=await req("admin/tags")}
  async function batch(k){
   const selected=selectedRows(k);if(!selected.length)return;
   const admin=isAdmin.value,b=reactive({en:false,enabled:"on",fp:false,follow:"off",pri:false,priority:"",rm:false,rmMode:"set",remark:"",ta:false,taMode:"add",ids:[]});
   if(admin)await refreshTags();
   const summary=selected.length>12?selected.slice(0,12).map(x=>x.name).join("、")+" 等 "+selected.length+" 项":selected.map(x=>x.name).join("、");
   const part=(name,flag,control,hint)=>h("div",{class:"batch-field"},[
    h("label",{class:"batch-label"},[check(b[flag],v=>b[flag]=v,{"aria-label":"修改"+name}),name]),h("small",hint),control
   ]);
   const changing=()=>b.en||b.fp||b.pri||b.rm||b.ta;
   return openModal("批量操作 · "+pages[k].name,()=>[
     h("div",{class:"selection-summary"},[h("b","已选 "+selected.length+" 项"),h("span","未勾选的字段保持原样")]),
     h("p",{class:"lead"},admin?(k==="subscription_lines"?"托管内容只读，仅可修改启用和元数据。":"一次提交多个字段，不影响其它条目。"):
       "如果所选仍包含沿用项，整批启停不会执行。可同时勾选「沿用管理员设置」，选「独立设置」，再提交启停。"),
     grid([
      part("启用","en",select(b.enabled,v=>b.enabled=v,[["on","启用"],["off","关闭"]],{disabled:!b.en,"aria-label":"批量启用状态"}),"设定所选项目的启用状态。"),
      !admin?part("沿用管理员设置","fp",select(b.follow,v=>b.follow=v,[["off","独立设置"],["on","沿用管理员设置"]],{disabled:!b.fp,"aria-label":"批量沿用管理员设置"}),"解除沿用会保留当前值。"):null,
      admin?part("优先级","pri",input(b.priority,v=>b.priority=v,{type:"number",min:0,max:2147483647,step:1,disabled:!b.pri,required:b.pri,placeholder:"输入优先级","aria-label":"批量优先级"}),"值越小越靠前。"):null,
      admin?part("标签","ta",[
       select(b.taMode,v=>b.taMode=v,[["add","追加标签"],["remove","移除指定标签"],["replace","替换标签"],["clear","清空标签"]],{disabled:!b.ta,"aria-label":"批量标签操作"}),
       b.ta&&b.taMode!=="clear"?h("div",{class:"check-grid"},tags.value.length?tags.value.map(t=>h("label",{key:t.id},[check(b.ids.includes(t.id),on=>b.ids=on?[...b.ids,t.id]:b.ids.filter(id=>id!==t.id)),t.name])):h("small","没有标签。请先通过「管理标签」创建。")):null
      ],"应用到这次选中的条目。"):null,
      admin?part("备注","rm",[
       select(b.rmMode,v=>b.rmMode=v,[["set","设置备注"],["clear","清空备注"]],{disabled:!b.rm,"aria-label":"批量备注操作"}),
       input(b.remark,v=>b.remark=v,{maxLength:400,disabled:!b.rm||b.rmMode==="clear",placeholder:"填写备注","aria-label":"批量备注"})
      ],"统一填写或清空所选项目的备注。"):null,
     ]),
     h("p",{class:"muted"},"操作范围："+summary)
   ],async()=>{
    if(!changing())throw Error("请先勾选需要修改的字段。");
    if(selected.length>1000)throw Error("每批最多修改 1,000 项，请缩小选择范围。");
    const selectedIds=selected.map(i=>i.id),current=new Map(catalog.value.items.filter(i=>i.category===k).map(i=>[i.id,i]));
    if(selectedIds.some(id=>!current.has(id)))throw Error("catalog_changed · 所选条目已变更，请重新选择。");
    const items=selected.map(i=>({category:k,itemId:i.id}));
    if(admin){
      const body={category:k,ids:selectedIds};
      if(b.en)body.enabled=b.enabled==="on";
      if(b.pri){const n=Number(b.priority);if(!b.priority||!Number.isInteger(n)||n<0)throw Error("优先级必须是非负整数。");body.priority=n}
      if(b.rm){if(b.rmMode==="set"&&!b.remark.trim())throw Error("请填写备注，或选「清空备注」。");body.remark=b.rmMode==="clear"?"":b.remark.trim()}
      if(b.ta){if(b.taMode!=="clear"&&(!b.ids.length||b.ids.length>50))throw Error("请选择 1–50 个标签。");body.tags={operation:b.taMode,tagIds:b.taMode==="clear"?[]:b.ids}}
      await req("admin/catalog/batch","PATCH",body);
    }else{
      if(b.en&&(b.fp?b.follow==="on":selectedIds.some(id=>current.get(id).following)))
       throw Error("所选仍有沿用项，整批未修改。请先选择「独立设置」再启停。");
      if(b.fp)await req("me/follow/batch","PATCH",{
        modeRevision:catalog.value.modeRevision,items,follow:b.follow==="on",...(b.en?{enabled:b.enabled==="on"}:{})
      });
      else await patchEnabled(selected,b.enabled==="on");
    }
    picked.value=[];await load();notice.value="已应用至 "+selected.length+" 项";
   },{wide:true,confirm:"应用修改",disabled:()=>!changing(),extra:()=>admin&&k!=="subscription_lines"?button("删除所选…",()=>{closeModal();remove(k,selected)},{class:"danger"}):null});
  }
  async function remove(k,items){
   const route=pages[k].route;if(!isAdmin.value||!route||!items.length)return;
   const title="删除"+(items.every(x=>x.live)?"直播源":pages[k].name);
   const labels=items.length>12?items.slice(0,12).map(i=>i.name).join("、")+" 等 "+items.length+" 项":items.map(i=>i.name).join("、");
   let done=0;
   return openModal(title,()=>[
    h("p",{class:"lead"},"确定移除 "+items.length+" 项？此操作不能撤销。"),
    h("p",{class:"muted"},labels)
   ],async()=>{
    try{
     if(k==="sites"&&items.length>1){if(items.length>500)throw Error("每批最多删除 500 个影视站。");await req("admin/sites/delete-batch","POST",{ids:items.map(i=>i.id)});done=items.length}
     else for(;done<items.length;done++){await req("admin/"+route+"/"+enc(items[done].id),"DELETE",{})}
    }catch(e){if(done){await load();throw Error("已删除 "+done+" 项，其余未完成。"+friendly(e))}throw e}
    picked.value=[];await load();notice.value="已删除 "+done+" 项";
   },{danger:true,confirm:"确认删除"});
  }
  function selectAll(rows,on){const ids=new Set(rows.map(x=>x.id));picked.value=on?[...new Set([...picked.value,...ids])]:picked.value.filter(x=>!ids.has(x))}
  const titleText=k=>pages[k].name;
  function rowActions(k,i,edit,extra=null){
   return h("div",{class:"row-ops"},[
    extra,iconButton("edit","编辑",edit,{disabled:busy.value}),
    h(ActionMenu,{label:i.name+" 更多操作",disabled:busy.value},()=>[
     action("trash","删除",()=>remove(k,[i]),{class:"danger"})
    ])
   ]);
  }
  function itemTable(k){
   const admin=isAdmin.value,editable=admin&&Boolean(pages[k].route),all=catalog.value.items.filter(i=>i.category===k),q=query.value.trim().toLowerCase(),
    list=all.filter(i=>(!q||[i.name,i.remark,...(i.tags||[])].some(v=>String(v||"").toLowerCase().includes(q)))&&
        (!source.value||i.feedId===source.value)&&(!tag.value||(i.tags||[]).includes(tag.value))&&(status.value===""||Boolean(i.enabled)===(status.value==="on")));
   const rank=i=>i.priority??i.ordinal??0;
   if(admin)list.sort((a,b)=>(rank(a)-rank(b))*(descending.value?-1:1));
   const marks=new Map(all.map((i,index)=>[i.id,index]));
   const chosen=selectedRows(k),visiblePicked=list.filter(i=>picked.value.includes(i.id)).length;
   const feedName=id=>catalog.value.items.find(x=>x.id===id&&x.category==="feeds")?.name;
   const knownTags=[...new Set(all.flatMap(x=>x.tags||[]))].sort((a,b)=>a.localeCompare(b,"zh-CN"));
   return h("section",{class:["catalog",admin?"admin-catalog":"member-catalog",editable?"editable":""]},[
    h("div",{class:"toolbar"},[
      search(query.value,v=>query.value=v,"搜索名称、标签或备注","筛选名称"),
      select(status.value,v=>status.value=v,[["","全部状态"],["on","已启用"],["off","已关闭"]],{"aria-label":"筛选状态"}),
      k==="subscription_lines"?select(source.value,v=>source.value=v,[["","全部采集来源"],...catalog.value.items.filter(i=>i.category==="feeds").map(i=>[i.id,i.name])],{"aria-label":"筛选采集来源"}):null,
      select(tag.value,v=>tag.value=v,[["","全部标签"],...knownTags.map(t=>[t,t])],{"aria-label":"筛选标签",disabled:!knownTags.length}),
      h("span",{class:"muted",role:"status"},(list.length===all.length?"共 ":"筛选出 ")+list.length+" 项 · "+list.filter(x=>x.enabled).length+" 项启用"),
    ]),
    chosen.length?h("div",{class:"selection-bar","aria-label":"批量操作工具栏"},[
       h("b","已选 "+chosen.length+" 项"),h("span",{class:"muted"},"当前显示 "+visiblePicked+" 项已选 · 全选只勾选当前筛选"),
       button("批量操作",run(()=>batch(k)),{class:"primary",disabled:busy.value,"data-action":"batch"}),
       button("清空选择",()=>picked.value=[],{class:"quiet"})
    ]):null,
    table([
       check(Boolean(list.length&&visiblePicked===list.length),on=>selectAll(list,on),{"aria-label":"勾选全部所见条目",disabled:!list.length,indeterminate:visiblePicked>0&&visiblePicked<list.length}),
       titleText(k),...(admin?[button(["优先级",icon("arrow",16)],()=>descending.value=!descending.value,
        {class:["sort",descending.value?"desc":""],title:descending.value?"切换为升序":"切换为降序"})]:[]),k==="feeds"?"标签 / 更新结果":k==="subscription_lines"?"来源 / 标签":"标签 / 备注","启用",
       ...(!admin?["沿用管理员设置"]:[]),...(editable?["操作"]:[])
    ],list.map(i=>{
       const update=feedRuns[i.id],origin=k==="subscription_lines"?(feedName(i.feedId)||"采集来源"):"";
       const tagsList=(i.tags||[]).map(x=>badge(x));
       return {key:i.id,attrs:{"data-item-id":i.id},cells:[
        check(picked.value.includes(i.id),on=>selectAll([i],on),{"aria-label":"选中 "+i.name}),
        h("div",{class:"item-name"},[itemIcon(marks.get(i.id)),h("div",[h("b",i.name),i.live?h("small","直播"):null])]),
        ...(admin?[i.priority??i.ordinal??"—"]:[]),
        h("div",{class:"item-notes"},[origin?h("small",origin):null,tagsList.length?h("div",{class:"tag-wall"},tagsList):null,i.remark?h("small",i.remark):null,
         k==="feeds"&&admin&&update?h("small",{role:"status"},update.message):null]),
        switchButton(i,"enable",i.enabled,toggle(i),!admin&&i.following),
        ...(!admin?[switchButton(i,"follow",i.following,updateScope("item",!i.following,k,i.id))]:[]),
        ...(editable?[rowActions(k,i,run(()=>editDialog(k,i)),
          k==="feeds"?button(update?.pending?"更新中…":"立即更新",()=>void refreshFeed(i),{class:"quiet",disabled:update?.pending}):null)]:[])
       ]};
    }),all.length?"没有匹配的条目，请调整搜索或筛选条件。":h("div",{class:"empty-state"},[
      icon(k,32),h("b","暂无"+titleText(k)),h("span",admin?(k==="subscription_lines"?"采集来源更新后，托管线路会出现在这里。":"点击「新增"+titleText(k)+"」添加第一项。"):"管理员添加后，可以在这里管理启用状态。")
    ])),
    !admin?h("div",{class:"panel-foot"},"关闭沿用时保留当前值，再独立启停。"):null
   ]);
  }


  async function pollFeed(feedId,runId){
   const account=epoch;
   feedRuns[feedId]={pending:true,message:"已提交，等待队列处理"};
   const active=()=>account===epoch&&!!user.value;
   try{
    for(let n=0;n<45&&active();n++){
      const result=await req("admin/runs/"+enc(runId));if(!active())return;
      if(result.status==="success"){
       const v=safeJSON(result.counts);
       feedRuns[feedId].message="更新完成：新增 "+(v.added??0)+"，修改 "+(v.changed??0)+"，移除 "+(v.removed??0)+"（共 "+(v.after??0)+" 条） · "+filterSummary(v);
       if(["feeds","subscription_lines","jobs"].includes(page.value))await load();
       return;
      }
      if(["stale","failed","dead"].includes(result.status)){
       feedRuns[feedId].message=result.status==="stale"?"本次任务已被更新的配置取代":result.error?friendly(result.error):"更新失败，请查看任务记录";return;
      }
      if(result.status==="retry")feedRuns[feedId].message=(result.error?friendly(result.error)+"，":"更新暂未完成，")+"系统将重试";
      else if(result.started_at)feedRuns[feedId].message="正在获取并筛选线路…";
      await new Promise(resolve=>setTimeout(resolve,1000));
    }
    if(active())feedRuns[feedId].message="尚未取得最终结果，请查看任务记录";
   }catch(e){if(active())feedRuns[feedId].message="无法读取任务进度："+friendly(e)}
   finally{if(active())feedRuns[feedId].pending=false}
  }
  async function refreshFeed(i){
    if(feedRuns[i.id]?.pending)return;const account=epoch;
    feedRuns[i.id]={pending:true,message:"正在提交…"};
    try{let {runId}=await req("admin/feeds/"+enc(i.id)+"/refresh","POST",{});if(account===epoch)await pollFeed(i.id,runId)}
    catch(e){if(account===epoch)feedRuns[i.id]={pending:false,message:friendly(e)}}
  }
  function livePage(){
   const admin=isAdmin.value,all=catalog.value.items.filter(i=>i.live),q=query.value.trim().toLowerCase();
   const feeds=new Map(catalog.value.items.filter(i=>i.category==="feeds").map(i=>[i.id,i.name]));
   const rows=all.filter(i=>!q||[i.name,feeds.get(i.feedId)].some(v=>String(v||"").toLowerCase().includes(q)))
     .sort((a,b)=>(a.priority??0)-(b.priority??0)||a.name.localeCompare(b.name,"zh-CN"));
   return section(null,[
    h("div",{class:"toolbar"},[search(query.value,v=>query.value=v,"按名称或采集来源搜索","筛选直播源"),
     h("span",{class:"muted"},all.filter(i=>i.effective).length+" / "+all.length+" 个源生效")]),
    table(["直播源","来源",...(admin?["优先级"]:[]),"启用",...(admin?["操作"]:["沿用管理员设置"])],rows.map(i=>({
      key:i.id,attrs:{"data-item-id":i.id},cells:[
       h("div",{class:"item-name"},[h("b",i.name),i.enabled&&!i.effective?badge("采集来源已关","warm"):null]),
       i.feedId?feeds.get(i.feedId)||"采集来源":"手工添加",...(admin?[i.priority]:[]),
       switchButton(i,"enable",i.enabled,toggle(i),!admin&&i.following),
       admin?(i.feedId?button("管理采集来源",choose("feeds"),{class:"quiet"}):rowActions("live",i,run(()=>editLive(i))))
        :switchButton(i,"follow",i.following,updateScope("item",!i.following,i.category,i.id))
      ]
    })),q?"没有匹配的直播源。":"暂无直播源。可添加公开播放列表，或从含 lives 的订阅采集。"),
    h("div",{class:"panel-foot"},"发布后在客户端刷新网站订阅，打开「直播」即可选台。")
   ]);
  }
  async function editLive(i=null){
   const base="admin/custom-lines",account=epoch,from=page.value;
   const src=i?(await req(base)).find(x=>x.id===i.id):null;
   if(account!==epoch||!isAdmin.value||page.value!==from)return;
   const original=safeJSON(src?.payload);
   if(i&&!original.url)throw Error("直播源已变更，请刷新后重试。");
   const edit=reactive({name:original.name||"",url:original.url||"",epg:original.epg||"",logo:original.logo||"",ua:original.ua||"",
     priority:String(src?.ordinal??0),enabled:i?i.enabled:true});
   const field=(k,n,opts={},hint)=>label(n,input(edit[k],v=>edit[k]=v,opts),hint);
   const url={type:"url",maxLength:2048,placeholder:"https://…"};
   return openModal(i?"编辑直播源":"新增直播源",()=>[
     h("p",{class:"lead"},"地址会出现在订阅链接里。请仅填写可公开分享的播放列表，不要填写登录信息或带密钥的链接。"),
     grid([field("name","名称",{required:true,maxLength:128}),field("priority","优先级",{type:"number",min:0,max:2147483647,required:true}),
       field("url","直播列表地址",{...url,required:true},"支持 M3U、TXT 和客户端可解析的直播目录。"),
       field("epg","节目单地址（可选）",url),field("logo","台标地址（可选）",url),
       field("ua","User-Agent（可选）",{maxLength:512,placeholder:"默认使用客户端标识"}),
       label("启用直播源",check(edit.enabled,v=>edit.enabled=v))])
    ],async()=>{
      const live={...original,name:edit.name.trim(),url:edit.url.trim()};
      for(const k of ["epg","logo","ua"]){if(edit[k].trim())live[k]=edit[k].trim();else delete live[k]}
      await req(base+(i?"/"+enc(i.id):""),i?"PATCH":"POST",{live,enabled:edit.enabled,ordinal:Number(edit.priority)});
      await load();notice.value="直播源已保存，等待发布。";
    },{wide:true});
  }
  function editFeed(title,src){
   const endpoint="admin/feeds"+(src?"/"+enc(src.id):""),account=epoch;
   const edit=reactive({name:src?.name||"",url:src?.url||"",enabled:src?Boolean(src.enabled):true});
   const rules=reactive(Object.fromEntries(feedGroups.flatMap(g=>
     [g.allow,g.deny,g.include].map(key=>[key,src?.[key]||""]))));
   const preview=shallowRef(null),previewBusy=ref(false);
   let revision=0;
   function invalidate(){
     revision++;preview.value=null;modalError.value="";
   }
   async function calculate(){
     if(previewBusy.value||modalBusy.value||!edit.url.trim())return;
     const m=modal.value,version=revision;
     const current=()=>account===epoch&&modal.value===m&&version===revision;
     previewBusy.value=true;preview.value=null;modalError.value="";
     try{
       const result=await req(endpoint+"/preview","POST",{url:edit.url.trim(),...rules});
       if(!current())return;
       preview.value=result;
       await nextTick();
       if(current())dialog.value?.querySelector(".feed-results")?.scrollIntoView({block:"nearest"});
     }catch(e){if(current())modalError.value=friendly(e)}
     finally{previewBusy.value=false}
   }
   function include(g,name){
     rules[g.include]=pinText([...pinNames(rules[g.include]),name]);
     invalidate();
     return calculate();
   }
   const rule=(key,name,placeholder)=>label(name,input(rules[key],value=>{
     rules[key]=value;invalidate();
   },{name:key,placeholder,autocomplete:"off",disabled:modalBusy.value}));
   const ruleGroup=g=>h("section",{class:"batch-field",key:g.key,"aria-label":g.title+"规则"},[
     h("h3",g.title),
     rule(g.allow,g.prefix+"白名单","关键词，留空不限"),
     rule(g.deny,g.prefix+"黑名单","关键词，留空不排除"),
     rule(g.include,g.prefix+"指定采集","填写完整名称，多个用逗号分隔"),
   ]);
   function excludedRow(g,{name,reason}){
     const canInclude=reason==="blacklist"||reason==="not_whitelisted";
     return h("li",[
       h("div",[h("span",name),h("small",exclusionReasons[reason]||"不符合采集条件")]),
       !canInclude?null:button("指定采集",()=>include(g,name),{class:"small-button","aria-label":"指定采集 "+name,disabled:modalBusy.value||previewBusy.value})
     ]);
   }
   function resultGroup(g){
     const {counts,kept,excluded}=preview.value[g.key];
     return h("section",{key:g.key,"aria-label":g.title+"试算"},[
       h("h3",[g.title,badge("保留 "+counts.keep+" / "+counts.raw)]),
       counts.raw?h("small",{role:"status"},filterSummary(counts)):h("small","来源中没有"+g.kind),
       kept.length?h("p",{tabindex:0},"保留"+g.kind+" · "+kept.join("、")):null,
       excluded.length?h("details",[
         h("summary","查看排除的"+g.kind+"（"+excluded.length+"）"),
         h("ul",excluded.map(item=>excludedRow(g,item)))
       ]):null
     ]);
   }
   return openModal(title,()=>[
     grid([
       label("名称",input(edit.name,v=>edit.name=v,{required:true,maxLength:128,disabled:modalBusy.value})),
       label("启用",select(edit.enabled?"on":"off",v=>edit.enabled=v==="on",[["on","启用"],["off","关闭"]],{disabled:modalBusy.value})),
     ]),
     label("采集地址",input(edit.url,v=>{edit.url=v;invalidate()},{
       inputmode:"url",required:true,autocomplete:"off",spellcheck:false,placeholder:"https://…",disabled:modalBusy.value
     }),"支持 JSON 和 TVBox 接口，可填中文域名或 IP。请保留协议、端口和路径。"),
     h("div",{class:"feed-rules"},[
       h("p","点播和直播独立筛选，多项用逗号分隔。白名单和黑名单按名称包含的关键词匹配，黑名单优先。"),
       h("p",[h("b","指定采集"),"按完整名称匹配，跳过黑白名单。可在试算结果中直接指定，仍会检查地址和敏感字段。"]),
       grid(feedGroups.map(ruleGroup))
     ]),
     preview.value?h("div",{class:"form-grid feed-results"},feedGroups.map(resultGroup)):null
   ],async()=>{
     if(previewBusy.value)return false;
     const url=edit.url.trim();
     const saved=await req(endpoint,src?"PATCH":"POST",{
       name:edit.name.trim(),enabled:edit.enabled,...rules,...(url!==src?.url?{url}:{})
     });
     await load();notice.value="已保存采集来源，等待更新";
     if(saved.runId)void pollFeed(saved.id,saved.runId);
   },{wide:true,disabled:()=>previewBusy.value,extra:()=>button(previewBusy.value?"试算中…":"筛选试算",calculate,{
     disabled:previewBusy.value||modalBusy.value||!edit.url.trim()
   })});
  }
  async function editDialog(k,i=null){
   if(i?.live)return editLive(i);
   const route=pages[k].route;if(!isAdmin.value||!route)return;
   const feed=k==="feeds",base="admin/"+route,account=epoch;
   const src=!i?null:feed?await req(base+"/"+enc(i.id)):(await req(base)).find(r=>r.id===i.id);
   if(account!==epoch||!isAdmin.value||page.value!==k)return;
   if(i&&!src)throw Error("此条目已变更，请刷新列表后再试。");
   const title=(i?"编辑":"新增")+titleText(k);
   if(feed)return editFeed(title,src);
   const original=safeJSON(src?.payload),metadata=safeJSON(src?.settings);
   const edit=reactive({name:i?.name||"",api:original.api||"",type:String(original.type??1),jar:original.jar||"",priority:String(src?.ordinal??0),enabled:i?Boolean(i.enabled):true,remark:metadata.remark||"",legacyKey:metadata.legacyKey||""});
   const field=(x,t,p={},help)=>label(t,input(edit[x],v=>edit[x]=v,p),help);
   return openModal(title,()=>[
      grid([
        field("name","名称",{required:true,maxLength:200}),
        label("启用",select(edit.enabled?"on":"off",v=>edit.enabled=v==="on",[["on","启用"],["off","关闭"]])),
        field("api","公开可下发的 API 地址",{required:true,placeholder:"https://…"}),
        label("TVBox 类型",select(edit.type,v=>edit.type=v,[["0","XML（0）"],["1","JSON（1）"],["3","扩展（3）"],["4","HTTP Type 4"]])),
        field("priority","优先级",{type:"number",min:0,step:1,required:true,max:2147483647},"值越小越靠前。"),
        edit.type==="3"||original.jar?field("jar","公开 JAR 地址",{placeholder:"https://…"}):null,
        k==="sites"?field("legacyKey","原站点 key",{maxLength:128},"留空时不保留旧站点 key。"):null,
        k==="sites"?field("remark","备注",{maxLength:400}):null,
      ])
   ],async()=>{
     // Retain all normalized TVBox capabilities of an existing entry, including hidden search settings.
     const site={...original,name:edit.name.trim(),type:Number(edit.type),api:edit.api.trim()};
     if(edit.jar.trim())site.jar=edit.jar.trim();else delete site.jar;
     const b={site,enabled:edit.enabled,ordinal:Number(edit.priority),...(k==="sites"?{metadata:{legacyKey:edit.legacyKey,remark:edit.remark}}:{})};
     await req(base+(i?"/"+enc(i.id):""),i?"PATCH":"POST",b);
     await load();notice.value="已保存";
   },{wide:true});
  }
  function showImport(){
   const data=reactive({input:"",preview:null,wait:false});
   const parse=()=>{
    let doc;try{doc=JSON.parse(data.input)}catch{throw Error("内容不是有效 JSON")}
    const sites=Array.isArray(doc)?doc:doc?.sites;
    if(!Array.isArray(sites)||!sites.length||sites.length>25)throw Error("每批请提供 1–25 个站点，格式为站点数组或包含 sites 数组的对象。");
    return sites;
   };
   return openModal("批量导入影视站",()=>[
     h("p",{class:"lead"},"粘贴 TVBox JSON。预览不会写入数据；重复和不合规条目会跳过。"),
     label("影视站 JSON",h("textarea",{value:data.input,rows:7,maxLength:100000,placeholder:'{"sites":[{"name":"示例","type":1,"api":"https://example.test/cms"}]}',"aria-label":"影视站 JSON",
      onInput:e=>{data.input=e.target.value;data.preview=null}})),
     data.preview?[
       h("p",{class:"selection-summary"},"可导入 "+data.preview.results.filter(v=>v.status==="ready").length+" 项"),
       table(["行号","站点","状态"],data.preview.results.map(r=>({cells:[r.row,r.name||"—",({ready:"可导入",duplicate:"重复，已跳过",invalid:"无效或不可下发",created:"已导入"})[r.status]||r.status]})))
     ]:null
   ],async()=>{
     const r=await req("admin/sites/import","POST",{sites:parse(),dryRun:false});
     await load();notice.value="已导入 "+(r.created??0)+" 个影视站";
   },{wide:true,confirm:"确认导入",disabled:()=>data.wait||!data.preview?.results.some(x=>x.status==="ready"),
      extra:()=>button(data.wait?"预览中…":"预览导入",async()=>{
        if(data.wait||modalBusy.value)return;data.wait=true;modalError.value="";
        const version=data.input;
        try{let r=await req("admin/sites/import","POST",{sites:parse(),dryRun:true});if(version===data.input)data.preview=r}
        catch(e){modalError.value=friendly(e)}finally{data.wait=false}
      },{disabled:data.wait||modalBusy.value})});
  }
  async function tagManager(){
    await refreshTags();
    const model=reactive({selected:"",name:"",action:"new"});
    const cleanup=()=>{model.selected="";model.name=""};
    return openModal("管理标签",()=>[
      h("div",{class:"tag-wall"},tags.value.length?tags.value.map(t=>badge(t.name)):h("small","目前没有标签。")),
      label("操作",select(model.action,v=>{model.action=v;cleanup()},[["new","新建标签"],["rename","重命名标签"],["delete","删除标签定义"]])),
      model.action!=="new"?label("选择标签",select(model.selected,v=>model.selected=v,[["","请选择"],...tags.value.map(t=>[t.id,t.name])],{required:true})):null,
      model.action==="delete"?h("p",{class:"lead"},"删除后，该标签将从所有条目移除，但不会删除条目。"):
      label(model.action==="rename"?"新名称":"标签名称",input(model.name,v=>model.name=v,{required:true,maxLength:50})),
    ],async()=>{
      const path="admin/tags"+(model.action==="new"?"":"/"+enc(model.selected));
      await req(path,({new:"POST",rename:"PATCH",delete:"DELETE"})[model.action],model.action==="delete"?{}:{name:model.name.trim()});
      await load();notice.value="标签已更新";
    },{confirm:"确认操作",cleanup});
  }


  const passField=(name,v,set,autocomplete="new-password")=>label(name,input(v,set,{type:"password",required:true,autocomplete,maxLength:256,minLength:autocomplete==="new-password"?newPasswordMinLength:undefined}),autocomplete==="new-password"&&!name.startsWith("确认")?"至少 "+newPasswordMinLength+" 个字符。":undefined);
  function ownPassword(){
   const p=reactive({old:"",next:"",repeat:""});const wipe=()=>{p.old=p.next=p.repeat=""};
   return openModal("修改我的密码",()=>[
    h("p",{class:"lead"},["当前账号：",h("b",user.value?.username||"—"),"。保存后需要重新登录，不会更改其他用户的密码。"]),
    passField("当前密码",p.old,v=>p.old=v,"current-password"),
    passField("新密码",p.next,v=>p.next=v),passField("确认新密码",p.repeat,v=>p.repeat=v)
   ],async()=>{
    if(p.next!==p.repeat||p.next===p.old)throw Error("两次新密码需一致，且不能与当前密码相同。");
    await req("me/password","POST",{currentPassword:p.old,newPassword:p.next});
    resetSession();notice.value="密码已修改，请重新登录。";
   },{confirm:"确认修改",cleanup:wipe,onError:wipe});
  }
  function addMember(){
   const x=reactive({name:"",password:"",repeat:""});const wipe=()=>{x.password=x.repeat=""};
   return openModal("添加大会员",()=>[
     h("p",{class:"lead"},"新建账号统一为大会员，无需选角色。"),
     label("用户名",input(x.name,v=>x.name=v,{required:true,maxLength:80,autocomplete:"off"})),
     passField("初始密码",x.password,v=>x.password=v),passField("确认初始密码",x.repeat,v=>x.repeat=v)
   ],async()=>{
     if(x.password!==x.repeat)throw Error("两次输入的初始密码不一致。");
     await req("admin/users","POST",{username:x.name.trim(),password:x.password,role:"vip"});await load();notice.value="已添加大会员";
   },{confirm:"添加大会员",cleanup:wipe,onError:wipe});
  }
  function resetMember(u){
   const x=reactive({password:"",repeat:""});const wipe=()=>{x.password=x.repeat=""};
   return openModal("重置大会员密码",()=>[
      h("p",{class:"lead"},["目标用户：",h("b",u.username),"。重置后，该大会员的现有登录会话失效。"]),
      passField("新密码",x.password,v=>x.password=v),passField("确认新密码",x.repeat,v=>x.repeat=v)
   ],async()=>{
      if(x.password!==x.repeat)throw Error("两次新密码不一致。");
      await req("admin/users/"+enc(u.id)+"/password","POST",{newPassword:x.password});notice.value="已重置大会员密码";
   },{confirm:"确认重置密码",cleanup:wipe,onError:wipe});
  }
  function deleteMember(u){
   const typed=ref("");
   return openModal("删除大会员",()=>[
    h("p",{class:"lead"},["将删除 ",h("b",u.username)," 并撤销其设备会话。此操作不可撤销。"]),
    label("输入用户名以确认",input(typed.value,v=>typed.value=v,{required:true,placeholder:u.username,autocomplete:"off"}))
   ],async()=>{
    if(typed.value.trim()!==u.username)throw Error("确认用户名不匹配。");
    await req("admin/users/"+enc(u.id),"DELETE",{});await load();notice.value="已删除大会员";
   },{confirm:"确认删除",danger:true,disabled:()=>typed.value.trim()!==u.username});
  }
  function people(){
   const members=other.value.filter(x=>x.role==="vip");
   return [
     h("section",{class:"account-strip", "aria-label":"当前管理员"},[
       h("div",{class:"item-name"},[h("span",{class:"avatar","aria-hidden":"true"},(user.value.username||"AD").slice(0,2).toUpperCase()),
        h("div",[h("b",user.value.username),h("small","当前管理员 · 唯一管理账号")])]),
     ]),
     section("大会员",[
       table(["用户名","角色","状态","操作"],members.map(u=>({key:u.id,attrs:{"data-user-id":u.id},cells:[
        h("b",u.username),badge("大会员"),badge(u.enabled?"有效":"停用",u.enabled?"":"warm"),h("div",{class:"row-ops"},[
         button("重置密码",()=>resetMember(u),{class:"quiet"}),
         button("删除",()=>deleteMember(u),{class:"danger"})
        ])
       ]})),"还没有大会员。可通过「添加大会员」建立账号。"),
     ],h("small",{class:"muted"},members.length+" 个大会员"))
   ];
  }
  const settingsOptions=[["devices","设备列表"],["profiles","设备档案"],["sync","客户端同步"],["password","密码"]];
  function devices(){
   const opts=settingsOptions;
   const mode=settingsTab.value,d=unwrap("global");
   return [
    h("nav",{class:"tabs","aria-label":"设置页面"}, opts.map(([id,title])=>button(title,()=>{settingsTab.value=id},{"aria-current":id===mode?"page":undefined}))),
    mode==="devices"?section("设备列表",[
      table(["设备类型","最近在线","状态","操作"],other.value.map(d=>({key:d.id,cells:[
       deviceNames[d.kind]||d.kind,formatDate(d.last_seen),badge(d.revoked?"已撤销":"有效",d.revoked?"warm":""),
       button("撤销",()=>openModal("撤销设备",()=>[h("p",{class:"lead"},"此设备将退出当前账号，需重新登录。")],async()=>{
        await req("me/devices/"+enc(d.id),"DELETE",{});await load();notice.value="设备已撤销";
       },{danger:true,confirm:"确认撤销"}),{class:"danger",disabled:!!d.revoked})
      ]})),"还没有绑定设备。"),
    ]):mode==="profiles"?section("设备档案",[
      h("div",{class:"panel-pad"},[h("p",{class:"lead"},"只读查看各类终端的偏好设置。"),
       h("div",{class:"actions-inline"},Object.entries(deviceNames).map(([id,n])=>button(n,run(async()=>{profile.value=await req("me/settings/"+enc(id))})))),
       profile.value?h("pre",{class:"preview"},JSON.stringify(profile.value,null,2)):null
      ])
    ]):mode==="sync"?section("客户端同步",[
       h("div",{class:"panel-pad"},[
        h("p",{class:"lead"},"在客户端登录同一账号即可同步可用的线路，无需复制或发放链接。"),
        h("p",["已发布版本：",h("b",sub.value.publishedRevision??0)," · 最新配置版本：",h("b",sub.value.revision??0)]),
        !isAdmin.value?h("p","沿用管理员设置："+(d.following||0)+" / "+(d.total||0)+" 项"):null,
        !isAdmin.value?button("调整全局沿用",()=>scopeDialog()):null
       ])
    ]):section("密码",[h("div",{class:"panel-pad"},[
       h("p",{class:"lead"},"只有当前登录账号会受影响。"),
       button("修改我的密码",ownPassword,{class:"primary","data-action":"own-password"})
    ])])
   ];
  }
  const providerNames={tmdb:"TMDB",mdblist:"MDBList"};
  const languages=[["zh-CN","简体中文"],["zh-TW","繁體中文"],["en-US","English"]];
  const ratings=[["douban","豆瓣"],["tmdb","TMDB"],["mdblist","MDBList"],["rotten","烂番茄"]];
  const modes={local:"跟随本机设置",enabled:"使用网站配置",disabled:"在此账号停用"};
  function metadataPage(){
    const p=other.value;
    if(!p.tmdb)return section(null,[h("p",{class:"panel-pad"},busy.value?"正在读取…":"未读取到元数据设置。")]);
    return [
      section("数据服务",[
        ...Object.entries(providerNames).map(([k,name])=>{
          const provider=p[k],on=provider.mode==="enabled";
          const scope=k==="tmdb"?"手机、平板和 TV · 海报、剧照及资料":"手机与平板 · 多平台评分";
          return h("div",{class:"media-option"},[
            h("div",[h("h3",name),h("p",{class:"muted"},scope)]),
            h("div",[badge(modes[provider.mode],on?"":"warm"),
              h("small",provider.configured?"已保存密钥":"未保存密钥")]),
            button("配置",()=>editProvider(k,p),{"aria-label":"配置 "+name})
          ]);
        }),
        h("div",{class:"media-option"},[
          h("div",[h("h3","详情页评分"),h("p",{class:"muted"},"手机与平板 · 控制评分标签的显示")]),
          h("div",[badge(p.ratings.managed?"使用网站配置":"跟随本机设置"),
            h("small",p.ratings.managed?(ratings.filter(([k])=>p.ratings[k]).map(([,n])=>n).join("、")||"隐藏全部评分"):"由每台设备自行选择")]),
          button("配置",()=>editRatings(p),{"aria-label":"配置详情页评分"})]),
        h("div",{class:"panel-foot"},"仅同步到当前账号，不写入订阅链接。网站不回显已保存的密钥。"+(p.updatedAt?" 上次更新 "+formatDate(p.updatedAt):""))
      ])
    ];
  }
  async function saveMetadata(data){
    const account=epoch;
    const saved=await req("me/media-settings","PATCH",data);
    if(account!==epoch||page.value!=="metadata")return;
    other.value=saved;notice.value="已保存。客户端可立即刷新网站订阅获取新设置。";
  }
  function editProvider(k,p){
    const prior=p[k],name=providerNames[k],tmdb=k==="tmdb";
    const edit=reactive({...prior,apiKey:"",forget:false});
    const address=(key,title,help)=>label(title,input(edit[key],v=>edit[key]=v,{type:"url",placeholder:"留空使用官方服务",maxLength:1024}),help);
    return openModal("配置 "+name,()=>[
      label("使用方式",select(edit.mode,v=>edit.mode=v,Object.entries(modes))),
      edit.mode==="local"?h("p",{class:"lead"},prior.configured?"保存后移除网站保存的密钥，仍可使用各设备原来的本机配置。":"当前使用各设备原来的设置。改为「使用网站配置」即可一次配置多端。"):null,
      edit.mode==="disabled"?h("p",{class:"lead"},"同步后停止该账号的服务请求。本机原有配置不会被改写。"):null,
      edit.mode==="disabled"&&prior.configured?label("同时移除网站密钥",check(edit.forget,v=>edit.forget=v)):null,
      edit.mode==="enabled"?label(tmdb?"TMDB API Key 或 v4 Token":"MDBList API Key",
        input(edit.apiKey,v=>edit.apiKey=v,{type:"password",autocomplete:"new-password",placeholder:prior.configured?"留空沿用已保存的密钥":"输入密钥",maxLength:2048,required:!prior.configured}),
        "仅供当前账号的受支持设备使用。请勿输入 Cookie 或账户密码。"):null,
      tmdb&&edit.mode==="enabled"?label("资料语言",select(edit.language,v=>edit.language=v,languages)):null,
      tmdb&&edit.mode==="enabled"?grid([
        address("apiProxy","接口代理（可选）","代理会收到密钥。仅填写可信的 HTTPS 地址，切换代理需重新输入密钥。"),
        address("imageProxy","图片代理（可选）","使用 HTTPS 地址，不带查询参数。")]):null
    ],async()=>{
      const part={mode:edit.mode};
      if(edit.mode==="enabled"){
        if(edit.apiKey.trim())part.apiKey=edit.apiKey.trim();
        if(tmdb)Object.assign(part,{language:edit.language,apiProxy:edit.apiProxy.trim(),imageProxy:edit.imageProxy.trim()});
      }else if(edit.mode==="disabled"&&edit.forget)part.apiKey=null;
      await saveMetadata({revision:p.revision,[k]:part});
    },{cleanup:()=>{edit.apiKey=""},wide:tmdb});
  }
  function editRatings(p){
    const edit=reactive({...p.ratings});
    return openModal("详情页评分",()=>[
      label("使用网站配置",check(edit.managed,v=>edit.managed=v)),
      edit.managed?grid(ratings.map(([k,title])=>label(title,check(edit[k],v=>edit[k]=v)))):null,
      h("p",{class:"lead"},"已勾选的评分在有可用数据时显示，数据服务开关单独设置。")
    ],()=>saveMetadata({revision:p.revision,ratings:edit}));
  }
  function subscriptionPreview(){
    const config=snapshot.value;
    if(!config)return busy.value?section(null,[h("p",{class:"panel-pad",role:"status"},"正在读取订阅…")]):null;
    if(config.pending)return section(null,[h("div",{class:"panel-pad",role:"status"},[
      h("b","订阅尚未发布"),h("span",{class:"muted"},"发布完成后，点击「刷新预览」查看最新内容。")
    ])]);
    const items=new Map(catalog.value.items.map(i=>[i.id,i]));
    const sites=[...config.sites,...(config.lives||[])].map((site,index)=>{
      const item=items.get(site.key?.replace(/^ct_/,""));
      return {site,index,category:site.url?"live":item?.category,origin:items.get(item?.feedId)?.name||"—"};
    });
    const keyword=query.value.trim().toLowerCase();
    const filtered=sites.filter(({site,origin,category})=>
      (!status.value||status.value===category)&&(!keyword||[site.name,origin,site.api||site.url].some(v=>String(v).toLowerCase().includes(keyword))));
    const updating=sub.value.revision>sub.value.publishedRevision;
    return [
      h("div",{class:"preview-summary"},[
        h("div",{class:"actions-inline"},[badge(updating?"等待更新":"已发布",updating?"warm":""),h("strong",config.sites.length+" 条线路"),config.lives?.length?badge(config.lives.length+" 个直播源"):null,
          h("span",{class:"muted"},updating?"最新配置 v"+sub.value.revision+" 尚未发布":"版本 v"+sub.value.publishedRevision)]),
        h("div",{class:"tabs","aria-label":"预览方式"},[["线路列表",false],["原始 JSON",true]].map(([name,raw])=>
          button(name,()=>{rawView.value=raw},{"aria-pressed":raw===rawView.value})))
      ]),
      rawView.value?section("完整订阅配置",[h("pre",{class:"preview snapshot-json",tabindex:0},JSON.stringify(config,null,2))]):
      section(null,[
        h("div",{class:"toolbar"},[
          search(query.value,v=>query.value=v,"搜索线路、来源或 API","搜索订阅线路"),
          select(status.value,v=>status.value=v,[["","全部分类"],...["sites","subscription_lines","custom_lines","live"].map(k=>[k,pages[k].name])],{"aria-label":"订阅分类"}),
          h("span",{class:"muted"},"显示 "+filtered.length+" / "+sites.length+" 条")
        ]),
        table(["顺序","线路名称","分类","采集来源","类型","API / 直播地址"],filtered.map(({site,index,category,origin})=>({
          key:site.key,cells:[index+1,h("b",site.name),pages[category]?.name||"—",origin,site.url?"直播":({0:"XML",1:"JSON",3:"扩展",4:"HTTP"})[site.type]??site.type,h("code",{class:"preview-api"},site.api||site.url)]
        })),sites.length?"没有符合筛选条件的线路。":"当前发布版本没有可用线路。")
      ])
    ];
  }
  function jobs(){
   const state={success:"成功",failed:"失败",retry:"等待重试",queued:"排队中",running:"处理中",stale:"已被取代",dead:"已停止重试"};
   const sourceName=id=>catalog.value.items.find(i=>i.category==="feeds"&&i.id===id)?.name;
   return section(null,[
    table(["任务","开始／结束","状态","数量变化","操作"],other.value.map(r=>{
       const c=safeJSON(r.counts),source=sourceName(r.feed_id);
       return {key:r.id,cells:[
         h("div",{class:"item-notes"},[h("b",source||r.kind),h("small",[r.day||"",r.id?.slice(0,8)].filter(Boolean).join(" · "))]),
         h("div",{class:"item-notes"},[formatDate(r.started_at||r.queued_at),h("small",formatDate(r.finished_at))]),
         badge((state[r.status]||r.status)+" · "+(r.attempts||0)+" 次",["failed","dead","retry"].includes(r.status)?"warm":""),
         r.error?friendly(r.error):h("div",{class:"item-notes"},[h("small",filterSummary(c)),((c.before??"—")+" → "+(c.after??"—")+" · 新增 "+(c.added??0)+" / 修改 "+(c.changed??0)+" / 移除 "+(c.removed??0))]),
         r.feed_id&&source?button(feedRuns[r.feed_id]?.pending?"进行中…":"手动重试",()=>void refreshFeed({id:r.feed_id}),{class:"quiet",disabled:feedRuns[r.feed_id]?.pending}):"—"
       ]}
    }),"暂无采集或发布任务。")
   ]);
  }
  async function login(e){
   e.preventDefault();return run(async()=>{
    try{
      const r=await req("auth/login","POST",{username:auth.name.trim(),password:auth.password});
      user.value=r.user;page.value="sites";clearTable();await load();
    }finally{auth.password=""}
   })();
  }
  async function bootstrapAdmin(e){
   e.preventDefault();return run(async()=>{
    if(auth.password!==auth.confirm)throw Error("两次输入的密码不一致。");
    try{
      await publicApi("bootstrap",{method:"POST",headers:{...initHeaders,Authorization:"Bearer "+auth.install.trim()},body:JSON.stringify({username:auth.name.trim(),password:auth.password})});
      initialized.value=true;notice.value="已创建唯一管理员，请登录。";
    }catch(e){if(/^already_initialized/.test(e.message))initialized.value=true;throw e}
    finally{auth.password=auth.confirm=auth.install=""}
   })();
  }
  const message=()=>[
     error.value?h("p",{class:"alert error",role:"alert"},error.value):null,
     notice.value?h("p",{class:"alert notice",role:"status"},notice.value):null,
  ];
  function authView(){
   const setup=initialized.value===false;
   return h("div",{class:"entry-shell"},[
    h("header",{class:"entry-top"},[brand(),globalTheme()]),
    h("main",{class:"entry-main"},[
     loading.value?h("p",{role:"status",class:"muted"},"正在连接 CloudTV…"):h("section",{class:"entry-card"},[
      h("span",{class:"entry-mark"},icon(setup?"devices":"users",26)),
      h("h1",setup?"创建唯一管理员":"登录 CloudTV"),
      h("p",{class:"lead"},setup?"首次部署时，请使用安装密钥创建管理账号。":"登录后管理片源、订阅和设备。"),
      ...message(),
      h("form",{onSubmit:setup?bootstrapAdmin:login},[
        label(setup?"管理员账号":"用户名",input(auth.name,v=>auth.name=v,{required:true,maxLength:80,autocomplete:"username",placeholder:"请输入用户名"})),
        setup?label("安装密钥",input(auth.install,v=>auth.install=v,{type:"password",required:true,autocomplete:"off"}),"填写部署时配置的安装密钥，不会存储在浏览器。"):null,
        setup?passField("新密码",auth.password,v=>auth.password=v):label("密码",input(auth.password,v=>auth.password=v,{required:true,type:"password",autocomplete:"current-password",placeholder:"请输入密码"})),
        setup?passField("确认新密码",auth.confirm,v=>auth.confirm=v):null,
        h("button",{class:"primary",type:"submit",disabled:busy.value,"data-action":setup?"bootstrap":"login"},busy.value?"处理中…":setup?"创建管理员":"登录")
      ])
     ])
    ])
   ]);
  }
  function navItem(id){
   const p=pages[id];return button([icon(id,21),p.name],choose(id),{
    class:"nav-item","data-page":id,"aria-current":page.value===id?"page":undefined,disabled:busy.value
   });
  }
  function sidebar(admin){
   const content=h("aside",{class:"sidebar"},[
      h("div",{class:"brand-row"},[brand(),mobile.value?iconButton("close","关闭导航",()=>drawer.value.close()):null]),
      h("nav",{"aria-label":"工作台导航"},[
       h("p",{class:"nav-label"},"片源管理"),...categories.map(navItem),navItem("live"),navItem("preview"),
       h("p",{class:"nav-label"},"系统"),navItem("metadata"),navItem("devices"),...(admin?[navItem("users"),navItem("backup"),navItem("jobs")]:[])
      ]),
      button([h("i",{"aria-hidden":"true"}),"客户端同步"],async()=>{
        await choose("devices")();if(page.value==="devices")settingsTab.value="sync";
      },{class:"sidebar-foot",disabled:busy.value})
   ]);
   return mobile.value?h("dialog",{ref:drawer,class:"drawer","aria-label":"导航",
     onClick:e=>{if(e.target===drawer.value)drawer.value.close()}},[content]):content;
  }
  function account(admin){
    const name=user.value.username||"CloudTV",role=admin?"管理员":"大会员";
    return h(ActionMenu,{label:"账户菜单",trigger:[
      h("span",{class:"avatar","aria-hidden":"true"},Array.from(name)[0].toUpperCase()),h("b",role),icon("down",16)
    ]},()=>[
      h("strong",name),systemTheme(),
      action("logout","退出登录",run(async()=>{await req("auth/logout","POST",{});resetSession()}),{disabled:busy.value})
    ]);
  }
  function workspace(){
   const id=page.value,p=pages[id],admin=isAdmin.value,cat=categories.includes(id);
   const count=cat||id==="live"?catalog.value.items.filter(i=>id==="live"?i.live:i.category===id).length:null;
   return h("div",{class:"shell"},[
    sidebar(admin),
    h("main",{class:"main"},[
     h("header",{class:"topbar"},[
      mobile.value?h("div",{class:"mobile-brand"},[iconButton("menu","打开导航",()=>drawer.value.showModal(),{"data-menu-toggle":""}),brand()]):
       h("span",{class:"crumb"},["工作台",h("span","/"),h("b",p.name)]),
      h("div",{class:"top-controls"},[globalTheme(),account(admin)]),
     ]),
     h("div",{class:"workspace"},[
       h("header",{class:"page-head"},[h("div",[
        h("div",{class:"page-title"},[h("h1",{title:p.desc},p.name),count!==null?h("span",{class:"count"},count):null]),
        cat?null:h("p",{class:"lead"},p.desc)
       ]),
        h("div",{class:"actions-inline page-actions"},[
          id==="preview"?action("refresh","刷新预览",run(load),{class:"primary",disabled:busy.value}):null,
          admin&&cat?action("tag","管理标签",run(tagManager),{disabled:busy.value}):null,
          cat&&!admin?button("分类设置",()=>scopeDialog(id)):null,
          admin&&id==="live"?action("plus","新增直播源",run(()=>editLive()),{class:"primary",disabled:busy.value}):null,
          admin&&id==="sites"?action("import","批量导入",showImport,{disabled:busy.value,"aria-label":"批量导入影视站"}):null,
          admin&&cat&&p.route?action("plus","新增"+p.name,run(()=>editDialog(id)),{class:"primary",disabled:busy.value,"data-action":"new-item"}):null,
          admin&&id==="users"?action("plus","添加大会员",addMember,{class:"primary","data-action":"new-member"}):null,
        ])
       ]),
       ...message(),admin&&id==="backup"?h(BackupPage,{request:req,reload:load}):cat?itemTable(id):id==="live"?livePage():id==="metadata"?metadataPage():id==="preview"?subscriptionPreview():id==="users"?people():id==="devices"?devices():jobs()
     ])
    ])
   ]);
  }
  return ()=>h("div",{class:"application"},[user.value?workspace():authView(),drawModal()]);
 }
}).mount("#app");
