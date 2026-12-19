
import {createApp,h,cloneVNode,ref,shallowRef,reactive,computed,onMounted,nextTick} from "vue";
import {browserSession} from "./browser-session.js";
import "./style.css";

const pages = {
 sites:{name:"影视站",icon:"▦",route:"sites",desc:"维护手工添加的影视站，集中管理启用状态、优先级与标签。"},
 feeds:{name:"采集来源",icon:"⇩",route:"feeds",desc:"管理从哪里抓取片源，查看采集结果。"},
 subscription_lines:{name:"托管线路",icon:"☷",desc:"采集生成的线路随账号同步。来源内容只读，可管理启用、优先级、标签与备注。"},
 custom_lines:{name:"自定义线路",icon:"⌁",route:"custom-lines",desc:"单独管理手工维护的线路，不影响采集结果。"},
 preview:{name:"订阅预览",icon:"◉",desc:"按客户端接收的顺序查看当前账号已发布的线路。"},
 devices:{name:"设备与设置",icon:"▣",desc:"管理登录设备、密码和客户端同步。"},
 users:{name:"用户管理",icon:"♙",desc:"添加大会员、重置大会员密码或删除账号。"},
 jobs:{name:"任务记录",icon:"≡",desc:"追踪采集与发布任务，查看结果及重试。"},
};
const categories=["sites","feeds","subscription_lines","custom_lines"];
const deviceNames={android_phone:"Android 手机",android_pad:"Android 平板",android_tv:"Android 电视",windows:"Windows",ios_phone:"iPhone",ios_pad:"iPad"};
const filterSummary=c=>c.raw==null?"":"读取 "+c.raw+" 条，保留 "+c.keep+" 条 · 未命中白名单 "+c.not_whitelisted+" · 命中黑名单 "+c.blacklist+" · 含敏感字段或不合规地址 "+c.sensitive;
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
const badge=(text,kind="")=>h("span",{class:["tag",kind]},text);
const grid=children=>h("div",{class:"form-grid"},children);
const section=(title,body,header)=>h("section",{class:"panel"},[title? h("div",{class:"panel-head"},[h("h2",title),header]):null,...body]);
const table=(head,rows,empty="暂无记录。")=>h("div",{class:"table-scroll",tabindex:0,"aria-label":"可横向滚动的数据表"},[
 h("table",[h("thead",h("tr",head.map((x,i)=>h("th",{key:i,scope:"col"},[x])))),h("tbody",rows.length?rows.map((r,i)=>
 h("tr",{key:r.key??i,...(r.attrs||{})},r.cells.map((v,j)=>h("td",{key:j},Array.isArray(v)?v:[v])))):
 h("tr",[h("td",{colspan:head.length,class:"empty"},empty)]))])
]);
const readTheme=()=>{try{return localStorage.getItem("cloudtv:web-theme")||"system"}catch{return "system"}};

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
  function setTheme(t){
   theme.value=["system","light","dark"].includes(t)?t:"system";
   document.documentElement.dataset.theme=theme.value==="system"?(isDark.value?"dark":"light"):theme.value;
   try{localStorage.setItem("cloudtv:web-theme",theme.value)}catch{}
  }
  system.addEventListener("change",e=>{isDark.value=e.matches;if(theme.value==="system")setTheme("system")});
  setTheme(theme.value);
  function globalTheme(){const dark=theme.value==="system"?isDark.value:theme.value==="dark";return h("div",{class:"theme-controls"},[
   button(dark?"☾ 深色":"☀ 浅色",()=>setTheme(dark?"light":"dark"),{
    "aria-label":"切换深浅色","aria-pressed":dark,class:"small-button","data-action":"theme"
   }),
   button("跟随系统",()=>setTheme("system"),{class:"quiet small-button","aria-pressed":theme.value==="system"})
  ])}
  function clearTable(){picked.value=[];query.value="";status.value="";source.value="";tag.value=""}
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
    const result=await Promise.all([req("catalog"),p==="users"?req("admin/users"):p==="jobs"?req("admin/runs"):p==="devices"?req("me/devices"):Promise.resolve([]),["devices","preview"].includes(p)?req("me/subscription"):Promise.resolve({}),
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
      .replace(/^bad_credentials\b/,"用户名或密码不正确")
      .replace(/^password_policy\b/,"密码应为 12–256 个字符")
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
      if((p==="users"||p==="jobs")&&!isAdmin.value)return;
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
       h("div",{class:"dialog-head"},[h("h2",{id:"dialog-title"},m.title),button("关闭",()=>closeModal(),{class:"quiet","aria-label":"关闭弹窗",disabled:modalBusy.value})]),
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
   }),h("small",type==="follow"?on?"沿用":"独立":on?"启用":"关闭")]);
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
   const title="删除"+pages[k].name;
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
  function itemTable(k){
   const admin=isAdmin.value,editable=admin&&Boolean(pages[k].route),all=catalog.value.items.filter(i=>i.category===k),q=query.value.trim().toLowerCase(),
    list=all.filter(i=>(!q||[i.name,i.remark,...(i.tags||[])].some(v=>String(v||"").toLowerCase().includes(q)))&&
        (!source.value||i.feedId===source.value)&&(!tag.value||(i.tags||[]).includes(tag.value))&&(status.value===""||Boolean(i.enabled)===(status.value==="on")));
   const chosen=selectedRows(k),visiblePicked=list.filter(i=>picked.value.includes(i.id)).length;
   const feedName=id=>catalog.value.items.find(x=>x.id===id&&x.category==="feeds")?.name;
   const knownTags=[...new Set(all.flatMap(x=>x.tags||[]))].sort((a,b)=>a.localeCompare(b,"zh-CN"));
   return section(null,[
    h("div",{class:"toolbar"},[
      input(query.value,v=>query.value=v,{type:"search",placeholder:"搜索名称、标签或备注","aria-label":"筛选名称"}),
      select(status.value,v=>status.value=v,[["","全部状态"],["on","已启用"],["off","已关闭"]],{"aria-label":"筛选状态"}),
      k==="subscription_lines"?select(source.value,v=>source.value=v,[["","全部采集来源"],...catalog.value.items.filter(i=>i.category==="feeds").map(i=>[i.id,i.name])],{"aria-label":"筛选采集来源"}):null,
      knownTags.length?select(tag.value,v=>tag.value=v,[["","全部标签"],...knownTags.map(t=>[t,t])],{"aria-label":"筛选标签"}):null,
      h("span",{class:"muted"},"显示 "+list.length+" 项，"+list.filter(x=>x.enabled).length+" 项启用"),
    ]),
    chosen.length?h("div",{class:"selection-bar","aria-label":"批量操作工具栏"},[
       h("b","已选 "+chosen.length+" 项"),h("span",{class:"muted"},"当前显示 "+visiblePicked+" 项已选 · 全选只勾选当前筛选"),
       button("批量操作",run(()=>batch(k)),{class:"primary",disabled:busy.value,"data-action":"batch"}),
       button("清空选择",()=>picked.value=[],{class:"quiet"})
    ]):null,
    table([
       check(Boolean(list.length&&visiblePicked===list.length),on=>selectAll(list,on),{"aria-label":"勾选全部所见条目",disabled:!list.length,indeterminate:visiblePicked>0&&visiblePicked<list.length}),
       titleText(k),...(admin?["优先级"]:[]),k==="feeds"?"标签 / 更新结果":k==="subscription_lines"?"来源 / 标签":"标签 / 备注","启用",
       ...(!admin?["沿用管理员设置"]:[]),...(editable?["操作"]:[])
    ],list.map(i=>{
       const update=feedRuns[i.id],origin=k==="subscription_lines"?(feedName(i.feedId)||"采集来源"):k==="feeds"?"采集配置":"手工维护";
       const tagsList=(i.tags||[]).map(x=>badge(x));
       return {key:i.id,attrs:{"data-item-id":i.id},cells:[
        check(picked.value.includes(i.id),on=>selectAll([i],on),{"aria-label":"选中 "+i.name}),
        h("div",{class:"item-name"},[h("span",{class:"item-icon","aria-hidden":"true"},pages[k].icon),h("div",[h("b",i.name),h("small",origin)])]),
        ...(admin?[i.priority??i.ordinal??"—"]:[]),
        h("div",{class:"item-notes"},[h("div",tagsList),i.remark?h("small",i.remark):null,
         k==="feeds"&&admin&&update?h("small",{role:"status"},update.message):null]),
        switchButton(i,"enable",i.enabled,toggle(i),!admin&&i.following),
        ...(!admin?[switchButton(i,"follow",i.following,updateScope("item",!i.following,k,i.id))]:[]),
        ...(editable?[h("div",{class:"row-ops"},[
          k==="feeds"?button(update?.pending?"更新中…":"立即更新",()=>void refreshFeed(i),{class:"quiet",disabled:update?.pending}):null,
          button("编辑",run(()=>editDialog(k,i)),{class:"quiet",disabled:busy.value}),
          button("删除",()=>void remove(k,[i]),{class:"danger",disabled:busy.value})
        ])]:[])
       ]};
    }),"当前没有符合条件的条目。"),
    h("div",{class:"panel-foot"},admin?"启用状态作为大会员沿用时的管理员设置。":"关闭沿用时保留当前值，再独立启停。")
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
       feedRuns[feedId].message=result.status==="stale"?"本次任务已被更新的配置取代":"更新失败，请查看任务记录";return;
      }
      if(result.status==="retry")feedRuns[feedId].message="更新暂未完成，系统将重试";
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
  async function editDialog(k,i=null){
   const route=pages[k].route;if(!isAdmin.value||!route)return;
   const feed=k==="feeds",base="admin/"+route,account=epoch;
   const src=!i?null:feed?await req(base+"/"+enc(i.id)):(await req(base)).find(r=>r.id===i.id);
   if(account!==epoch||!isAdmin.value||page.value!==k)return;
   if(i&&!src)throw Error("此条目已变更，请刷新列表后再试。");
   const original=safeJSON(src?.payload),metadata=safeJSON(src?.settings);
   const edit=reactive({name:(feed?src:i)?.name||"",url:feed?(src?.url??""):"",api:original.api||"",type:String(original.type??1),jar:original.jar||"",allow:src?.allowlist||"",deny:src?.denylist||"",priority:String(src?.ordinal??0),enabled:i?Boolean(feed?src.enabled:i.enabled):true,remark:metadata.remark||"",legacyKey:metadata.legacyKey||"",preview:null,previewBusy:false});
   const field=(x,t,p={},help)=>label(t,input(edit[x],v=>edit[x]=v,p),help);
   const title=(i?"编辑":"新增")+titleText(k);
   return openModal(title,()=>[
      grid([
        field("name","名称",{required:true,maxLength:200}),
        label("启用",select(edit.enabled?"on":"off",v=>edit.enabled=v==="on",[["on","启用"],["off","关闭"]])),
        feed?field("url","采集地址",{type:"url",required:true,autocomplete:"off",spellcheck:false,placeholder:"https://…"},"支持 HTTP 和 HTTPS，可填写域名或 IP，端口可自定义。"):
          field("api","公开可下发的 API 地址",{required:true,placeholder:"https://…"}),
        feed?field("allow","白名单",{placeholder:"逗号分隔，可留空"},"按线路名称匹配任一关键词，黑名单优先。"):
          label("TVBox 类型",select(edit.type,v=>edit.type=v,[["0","XML（0）"],["1","JSON（1）"],["3","扩展（3）"],["4","HTTP Type 4"]])),
        feed?field("deny","黑名单",{placeholder:"逗号分隔，可留空"}):
          field("priority","优先级",{type:"number",min:0,step:1,required:true,max:2147483647},"值越小越靠前。"),
        !feed&&(edit.type==="3"||original.jar)?field("jar","公开 JAR 地址",{placeholder:"https://…"}):null,
        k==="sites"?field("legacyKey","原站点 key",{maxLength:128},"留空时不保留旧站点 key。"):null,
        k==="sites"?field("remark","备注",{maxLength:400}):null,
      ]),
      edit.preview?h("div",[h("p",filterSummary(edit.preview.counts)),h("pre",{class:"preview"},JSON.stringify(edit.preview,null,2))]):null,
   ],async()=>{
    let b;
    if(feed){b={name:edit.name.trim(),enabled:edit.enabled,allowlist:edit.allow,denylist:edit.deny,...(!i||edit.url.trim()!==src.url?{url:edit.url.trim()}:{})}}
    else{
      // Retain all normalized TVBox capabilities of an existing entry, including hidden search settings.
      const site={...original,name:edit.name.trim(),type:Number(edit.type),api:edit.api.trim()};
      if(edit.jar.trim())site.jar=edit.jar.trim();else delete site.jar;
      b={site,enabled:edit.enabled,ordinal:Number(edit.priority),...(k==="sites"?{metadata:{legacyKey:edit.legacyKey,remark:edit.remark}}:{})};
    }
    const saved=await req(base+(i?"/"+enc(i.id):""),i?"PATCH":"POST",b);
    await load();notice.value=feed?"已保存采集来源，等待更新":"已保存";
    if(feed&&saved.runId)void pollFeed(saved.id,saved.runId);
   },{wide:true,extra:()=>feed&&i?button(edit.previewBusy?"试算中…":"筛选试算",async()=>{
      if(edit.previewBusy||modalBusy.value)return;edit.previewBusy=true;modalError.value="";
      try{edit.preview=await req(base+"/"+enc(i.id)+"/preview","POST",{allowlist:edit.allow,denylist:edit.deny,...(edit.url.trim()?{url:edit.url.trim()}:{})})}catch(e){modalError.value=friendly(e)}finally{edit.previewBusy=false}
   },{disabled:edit.previewBusy||modalBusy.value}):null});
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


  const passField=(name,v,set,autocomplete="new-password")=>label(name,input(v,set,{type:"password",required:true,autocomplete,maxLength:256,minLength:autocomplete==="new-password"?12:undefined}),autocomplete==="new-password"&&!name.startsWith("确认")?"至少 12 个字符。":undefined);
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
  function subscriptionPreview(){
    const config=snapshot.value;
    if(!config)return busy.value?section(null,[h("p",{class:"panel-pad",role:"status"},"正在读取订阅…")]):null;
    if(config.pending)return section(null,[h("div",{class:"panel-pad",role:"status"},[
      h("b","订阅尚未发布"),h("span",{class:"muted"},"发布完成后，点击「刷新预览」查看最新内容。")
    ])]);
    const items=new Map(catalog.value.items.map(i=>[i.id,i]));
    const sites=config.sites.map((site,index)=>{
      const item=items.get(site.key?.replace(/^ct_/,""));
      return {site,index,category:item?.category,origin:items.get(item?.feedId)?.name||"—"};
    });
    const keyword=query.value.trim().toLowerCase();
    const filtered=sites.filter(({site,origin,category})=>
      (!status.value||status.value===category)&&(!keyword||[site.name,origin,site.api].some(v=>String(v).toLowerCase().includes(keyword))));
    const updating=sub.value.revision>sub.value.publishedRevision;
    return [
      h("div",{class:"preview-summary"},[
        h("div",{class:"actions-inline"},[badge(updating?"等待更新":"已发布",updating?"warm":""),h("strong",sites.length+" 条线路"),
          h("span",{class:"muted"},updating?"最新配置 v"+sub.value.revision+" 尚未发布":"版本 v"+sub.value.publishedRevision)]),
        h("div",{class:"tabs","aria-label":"预览方式"},[["线路列表",false],["原始 JSON",true]].map(([name,raw])=>
          button(name,()=>{rawView.value=raw},{"aria-pressed":raw===rawView.value})))
      ]),
      rawView.value?section("完整订阅配置",[h("pre",{class:"preview snapshot-json",tabindex:0},JSON.stringify(config,null,2))]):
      section(null,[
        h("div",{class:"toolbar"},[
          input(query.value,v=>query.value=v,{type:"search",placeholder:"搜索线路、来源或 API","aria-label":"搜索订阅线路"}),
          select(status.value,v=>status.value=v,[["","全部分类"],...["sites","subscription_lines","custom_lines"].map(k=>[k,pages[k].name])],{"aria-label":"订阅分类"}),
          h("span",{class:"muted"},"显示 "+filtered.length+" / "+sites.length+" 条")
        ]),
        table(["顺序","线路名称","分类","采集来源","类型","API"],filtered.map(({site,index,category,origin})=>({
          key:site.key,cells:[index+1,h("b",site.name),pages[category]?.name||"—",origin,({0:"XML",1:"JSON",3:"扩展",4:"HTTP"})[site.type]??site.type,h("code",{class:"preview-api"},site.api)]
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
         r.error||h("div",{class:"item-notes"},[h("small",filterSummary(c)),((c.before??"—")+" → "+(c.after??"—")+" · 新增 "+(c.added??0)+" / 修改 "+(c.changed??0)+" / 移除 "+(c.removed??0))]),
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
      h("p",{class:"kicker"},"CLOUDTV / "+(setup?"INSTALLATION":"WORKSPACE")),
      h("h1",setup?"创建唯一管理员":"登录 CloudTV"),
      h("p",{class:"lead"},setup?"首次部署 · 仅安装时由部署者创建。正常登录页不会向访客开放注册。":"管理片源与账号设置。客户端使用同一账号即可同步。"),
      ...message(),
      h("form",{onSubmit:setup?bootstrapAdmin:login},[
        label(setup?"管理员账号":"用户名",input(auth.name,v=>auth.name=v,{required:true,maxLength:80,autocomplete:"username"})),
        setup?label("安装密钥",input(auth.install,v=>auth.install=v,{type:"password",required:true,autocomplete:"off"}),"填写部署时配置的安装密钥，不会存储在浏览器。"):null,
        setup?passField("新密码",auth.password,v=>auth.password=v):label("密码",input(auth.password,v=>auth.password=v,{required:true,type:"password",autocomplete:"current-password"})),
        setup?passField("确认新密码",auth.confirm,v=>auth.confirm=v):null,
        h("button",{class:"primary",type:"submit",disabled:busy.value,"data-action":setup?"bootstrap":"login"},busy.value?"处理中…":setup?"创建管理员":"登录")
      ])
     ])
    ])
   ]);
  }
  const brand=()=>h("div",{class:"brand"},[h("span",{class:"brand-mark","aria-hidden":"true"},"▶"),h("span","CloudTV")]);
  function navItem(id){
   const p=pages[id];return button([h("span",{"aria-hidden":"true",class:"nav-icon"},p.icon),p.name],choose(id),{
    class:"nav-item","data-page":id,"aria-current":page.value===id?"page":undefined,disabled:busy.value
   });
  }
  function workspace(){
   const id=page.value,p=pages[id],admin=isAdmin.value,cat=categories.includes(id);
   return h("div",{class:"shell"},[
    h("aside",{class:"sidebar"},[
      brand(),h("nav",{"aria-label":"工作台导航"},[
       h("p",{class:"nav-label"},"片源管理"),...categories.map(navItem),navItem("preview"),
       h("p",{class:"nav-label"},"系统"),navItem("devices"),...(admin?[navItem("users"),navItem("jobs")]:[])
      ]),
      h("div",{class:"sidebar-foot"},[h("b","● 客户端同步"),h("small","使用同一账号登录即可同步。")])
    ]),
    h("main",{class:"main"},[
     h("header",{class:"topbar"},[h("span",{class:"crumb"},"工作台 / "+p.name),
      h("div",{class:"top-controls"},[globalTheme(),h("span",{class:"who"},[h("span",{class:"avatar","aria-hidden":"true"},(user.value.username||"CT").slice(0,2).toUpperCase()),h("span",[h("b",user.value.username),h("small",admin?"管理员":"大会员")])]),
       button("退出",run(async()=>{await req("auth/logout","POST",{});resetSession()}),{class:"quiet small-button",disabled:busy.value})
      ]),
     ]),
     h("div",{class:"workspace"},[
       h("header",{class:"page-head"},[h("div",[h("p",{class:"kicker"},"CLOUDTV / "+(cat?"CONTENT":"WORKSPACE")),h("h1",p.name),h("p",{class:"lead"},p.desc)]),
        h("div",{class:"actions-inline page-actions"},[
          id==="preview"?button("刷新预览",run(load),{class:"primary",disabled:busy.value}):null,
          admin&&cat?button("管理标签",run(tagManager),{disabled:busy.value}):null,
          cat&&!admin?button("分类设置",()=>scopeDialog(id)):null,
          admin&&id==="sites"?button("批量导入影视站",showImport,{disabled:busy.value}):null,
          admin&&cat&&p.route?button("新增"+p.name,run(()=>editDialog(id)),{class:"primary",disabled:busy.value,"data-action":"new-item"}):null,
          admin&&id==="users"?button("添加大会员",addMember,{class:"primary","data-action":"new-member"}):null,
        ])
       ]),
       ...message(),cat?itemTable(id):id==="preview"?subscriptionPreview():id==="users"?people():id==="devices"?devices():jobs()
     ])
    ])
   ]);
  }
  return ()=>h("div",{class:"application"},[user.value?workspace():authView(),drawModal()]);
 }
}).mount("#app");
