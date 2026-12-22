/** Run from New after installing web dependencies. Only opens the local, offline prototype. */
import {createRequire} from "node:module";
import {resolve} from "node:path";
import {mkdir} from "node:fs/promises";
import assert from "node:assert/strict";
const {chromium}=createRequire(new URL("../../../web/package.json",import.meta.url))("playwright-core");
const browser=await chromium.launch({channel:process.env.CLOUDTV_BROWSER_CHANNEL||"msedge",headless:true});
const out=resolve("build/ct12/review");
await mkdir(out,{recursive:true});
const errors=[],problems=[];
try{
 const page=await browser.newPage({viewport:{width:1440,height:1045},deviceScaleFactor:1});
 page.on("pageerror",e=>errors.push(e.message));
 page.on("request",r=>{if(/^https?:/.test(r.url()))errors.push("external request")});
 page.setDefaultTimeout(2500);
 const button=id=>page.locator('[data-act="'+id+'"]').first();
 const tap=async id=>{
  const layer=page.locator('[role="dialog"] [data-act="'+id+'"]');
  await ((await layer.count())?layer.first():button(id)).click();
 };
 const product=page.locator("#cloudtv-product");
 const shot=async id=>{
  const problemsHere=await product.evaluate(p=>{
   let r=p.getBoundingClientRect();
   return [...p.querySelectorAll('button, .row, .group, .ep-note, .sheet, .detail, .side, .top')].filter(el=>{
    const q=el.getBoundingClientRect();
    return q.width>0&&(q.top<r.top-1||q.bottom>r.bottom+1||q.left<r.left-1||q.right>r.right+1||el.scrollWidth>el.clientWidth+3||el.scrollHeight>el.clientHeight+3);
   }).map(e=>[e.dataset.act||e.className,Math.ceil(e.getBoundingClientRect().bottom-r.bottom),e.scrollHeight-e.clientHeight,e.scrollWidth-e.clientWidth]);
  });
  if(problemsHere.length)problems.push([id,problemsHere]);
  await product.screenshot({path:resolve(out,id+".png")});
 };
 const open=async (p,ed)=>{
  await page.goto(new URL("cloudtv-review.html",import.meta.url).href);
  await page.locator('[data-page="'+p+'"]').click();
  await page.locator('[data-ed="'+ed+'"]').click();
 };
 for(const ed of ["phone","pad","tv"]){
  await open("account",ed);
  await shot("account-"+ed);
  await tap("go-devices");await shot("devices-"+ed);
  await tap("revoke");await tap("cancel");
  await tap("back");await tap("go-conflict");await shot("conflict-"+ed);await tap("resolve-web");await tap("confirm");
  await tap("logout");await tap("confirm");await shot("login-"+ed);
  await tap("login");
  if(ed!=="tv"){await page.locator('[data-theme="light"]').click();await shot("day-"+ed);await page.locator('[data-theme="dark"]').click()}
  await open("player",ed);
  await shot("player-"+ed);
  await tap("episodes");await shot("episodes-"+ed);await tap("episode-17");
  await tap("source");await tap("line-2");await tap("speed");await tap("set-3");
  await tap("next");assert.ok((await product.innerText()).includes("18"));
  if(ed==="phone"){await tap("full");await shot("player-wide");await tap("back");await tap("favorite");await tap("more");await shot("options-phone");await tap("cancel");}
  if(ed==="tv"){await page.keyboard.press("ArrowRight");await page.keyboard.press("Enter")}
 }
 await page.setViewportSize({width:360,height:810});
 await open("account","phone");
 for(const p of ["account","player"]){
  await page.locator('[data-page="'+p+'"]').click();
  for(const ed of ["phone","pad","tv"]){
   await page.locator('[data-ed="'+ed+'"]').click();
   assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  }
 }
 console.log(JSON.stringify({errors,problems}));
 assert.equal(errors.length+problems.length,0);
 console.log("PASS phone, tablet and TV previews, interaction, theme, screen bounds and offline use");
}finally{console.log(errors,JSON.stringify(problems));await browser.close()}
