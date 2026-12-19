import assert from "node:assert/strict";
export async function checkCatalogControls({call, db, check, admin, vip}) {
  const at = admin.accessToken, vt = vip.accessToken;
  const batch = (body,token=at)=>call("/api/v2/admin/catalog/batch","PATCH",body,token);
  const catalog = async token => (await call("/api/v2/catalog","GET",undefined,token)).b;
  const site = async suffix => (await call("/api/v2/admin/sites","POST",{site:{
    type:1,name:"Catalog Controls "+suffix,api:"https://media.example.invalid/catalog-"+suffix}},at)).b.id;
  const first = await site("one"), second = await site("two");
  assert(first && second);
  const t1 = (await call("/api/v2/admin/tags","POST",{name:"Batch controls test"},at)).b.id;
  const t2 = (await call("/api/v2/admin/tags","POST",{name:"Batch replacement test"},at)).b.id;
  const edits = {category:"sites",ids:[first],enabled:false,priority:71,remark:"test metadata",tags:{operation:"add",tagIds:[t1]}};
  check((await batch(edits,vt)).status===403,"VIP cannot use administrator batch fields");
  check((await batch({...edits,ids:[first,"stale-batch-choice"]})).status===409 &&
      (await catalog(at)).items.find(i=>i.id===first).enabled,"stale admin selection prevents whole mutation");
  check((await batch(edits)).status===200,"admin applies all four catalog fields atomically");
  const profiles = await catalog(at);
  const updated=profiles.items.find(i=>i.id===first), control=profiles.items.find(i=>i.id===second);
  check(updated.priority===71 && updated.remark==="test metadata" && !updated.enabled && updated.tags.includes("Batch controls test") &&
      control.enabled && !control.tags.length,"only selected site changes priority remark labels and state");
  await batch({category:"sites",ids:[first],tags:{operation:"replace",tagIds:[t2]}});
  check((await catalog(at)).items.find(i=>i.id===first).tags.join()==="Batch replacement test","bulk replacement replaces tags only on selected sites");
  await batch({category:"sites",ids:[first],tags:{operation:"clear",tagIds:[]}});
  check(!(await catalog(at)).items.find(i=>i.id===first).tags.length,"bulk clear removes assigned tags");
  const feed = (await catalog(at)).items.find(i=>i.category==="feeds");
  if (feed) {
    const tagged=await batch({category:"feeds",ids:[feed.id],remark:"source note",tags:{operation:"add",tagIds:[t1]}});
    const after=(await catalog(at)).items.find(i=>i.id===feed.id);
    check(tagged.status===200 && after.remark==="source note" &&
      after.tags.includes("Batch controls test"),"source tags and remarks work without altering acquisition configuration");
    const managed="catalog-controls-fixture-managed";
    const oldPayload=JSON.stringify({name:"Managed fixture",type:1,api:"https://media.example.invalid/catalog-managed"});
    try {
      await db.prepare("INSERT INTO lines(id,kind,feed_id,identity,name,payload,enabled,ordinal) VALUES(?,'subscription_lines',?,?,?,?,1,17)")
        .bind(managed,feed.id,"catalog-controls-fixture","Managed fixture",oldPayload).run();
      check((await batch({category:"subscription_lines",ids:[managed],enabled:false,priority:72,remark:"test managed"})).status===200,
        "managed lines support enabled, overrides, and internal remarks");
      const row=await db.prepare("SELECT ordinal,priority_override,name,payload,feed_id FROM lines WHERE id=?").bind(managed).first();
      check(row.ordinal===17 && row.priority_override===72 && row.payload===oldPayload && row.feed_id===feed.id &&
        (await batch({category:"subscription_lines",ids:[managed],name:"Do not write"})).status===400,
        "managed priority override leaves upstream order and identity intact, protected fields rejected");
    } finally {
      await db.prepare("DELETE FROM lines WHERE id=?").bind(managed).run();
      await batch({category:"feeds",ids:[feed.id],remark:feed.remark || "",tags:{operation:"remove",tagIds:[t1]}});
    }
  }
  let v = await catalog(vt);
  const follow = (body)=>call("/api/v2/me/follow/batch","PATCH",body,vt);
  const selection = [{category:"sites",itemId:first}];
  const find=(result,id)=>result.items.find(i=>i.id===id);
  const prior = find(v,second);
  check(!Object.hasOwn(find(v,first),"remark"),"admin remarks are not exposed to members");
  const bad = await follow({follow:false,modeRevision:v.modeRevision,items:[...selection,{category:"custom_lines",itemId:second}]});
  check(bad.status===409 && (await catalog(vt)).modeRevision===v.modeRevision,"mixed category follow selection rolls back entirely");
  const good = await follow({follow:false,enabled:true,modeRevision:v.modeRevision,items:selection});
  const newer=await catalog(vt);
  check(good.status===200 && find(newer,first).enabled && !find(newer,first).following &&
      find(newer,second).following===prior.following && find(newer,second).enabled===prior.enabled &&
      newer.categories.sites.newItemsFollow===v.categories.sites.newItemsFollow,"combined stop-follow and enable only touches the exact selection");
  check((await follow({follow:true,modeRevision:v.modeRevision,items:selection})).status===409,"stale batch follow version rejected");
  await follow({follow:true,modeRevision:newer.modeRevision,items:selection});
  const again=await catalog(vt);
  check(find(again,first).following && !find(again,first).enabled,"resuming follow adopts current admin value");
  for(const id of [first,second]) await call("/api/v2/admin/sites/"+id,"DELETE",undefined,at);
  for(const id of [t1,t2]) await call("/api/v2/admin/tags/"+id,"DELETE",undefined,at);
}
