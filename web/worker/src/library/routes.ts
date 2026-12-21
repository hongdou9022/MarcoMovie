import type {Hono} from "hono";import {AppEnv,json} from "../common";import {reject,int} from "./model";import {requireNative,state,apply,page} from "./service";
export function libraryRoutes(app:Hono<AppEnv>){
 app.get("/api/v2/me/library/state",async c=>{requireNative(c);if(new URL(c.req.url).search)reject(400,"invalid_request");return c.json(await state(c))});
 app.get("/api/v2/me/library/snapshot",async c=>{requireNative(c);const q=new URL(c.req.url).searchParams;
 if([...q.keys()].some(k=>!["page","limit"].includes(k)||q.getAll(k).length!==1))reject(400,"invalid_request");
 const raw=q.get("limit"),limit=raw===null?50:Number(raw);if((raw!==null&&!/^\d+$/.test(raw))||!int(limit,1,100)||q.get("page")==="")reject(400,"invalid_request");
 return c.json(await page(c,"snapshot",0,limit,q.get("page")??undefined,null))});
 app.post("/api/v2/me/library/sync",async c=>{requireNative(c);if(new URL(c.req.url).search)reject(400,"invalid_request");if(!/^application\/json(?:\s*;|$)/i.test(c.req.header("Content-Type")??""))reject(415,"unsupported_media_type");const b=await json(c),receipt=await apply(c,b);return c.json(await page(c,"delta",b.cursor,b.limit??50,b.page,receipt,b.schemaVersion))})
}
