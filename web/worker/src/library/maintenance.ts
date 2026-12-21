import {Environ,one,sql} from "../common";import {enabled} from "./service";
/** Bounded GC. Detection and deletion share a D1 transaction; run only while the capability is on. */
export async function maintainLibrary(e:Environ,now:number){
 if(!enabled(e))return;
 const cutoff=now-90*86400000;
 await sql(e,"DELETE FROM library_operations WHERE (user_id,device_id,batch_id) IN(SELECT user_id,device_id,batch_id FROM library_operations WHERE expires<=? ORDER BY expires LIMIT 100)",now).run();
 const oldest=await one(e,"SELECT user_id FROM library_entities WHERE deleted=1 AND at<=? ORDER BY at LIMIT 1",cutoff);
 if(oldest){
  const u=oldest.user_id,sel="SELECT kind,key,rev FROM library_entities WHERE user_id=? AND deleted=1 AND at<=? ORDER BY at,kind,key LIMIT 100";
  await e.DB.batch([sql(e,"UPDATE library_state SET min_revision=max(min_revision,COALESCE((SELECT max(rev) FROM ("+sel+")),min_revision)) WHERE user_id=?",u,cutoff,u),
   sql(e,"DELETE FROM library_entities WHERE user_id=? AND (kind,key) IN(SELECT kind,key FROM ("+sel+"))",u,u,cutoff)]);
 }
 const candidate=await one(e,"SELECT user_id,media FROM library_orphans LIMIT 1");if(!candidate)return;
 const {user_id:u,media:m}=candidate;
 const orphan="NOT EXISTS(SELECT 1 FROM library_entities INDEXED BY library_by_media WHERE user_id=? AND media=? AND kind IN ('favorite','history','progress') AND deleted=0)";
 const targets="SELECT kind,key FROM library_entities INDEXED BY library_by_media WHERE user_id=? AND media=? AND deleted=0 AND kind IN ('media','source','alias') ORDER BY kind,key LIMIT 100";
 await e.DB.batch([
  sql(e,"UPDATE library_state SET revision=revision+1 WHERE user_id=? AND "+orphan+" AND EXISTS("+targets+")",u,u,m,u,m),
  sql(e,"UPDATE library_entities SET rev=(SELECT revision FROM library_state WHERE user_id=?),at=?,deleted=1,body=NULL,writer=NULL WHERE user_id=? AND (kind,key) IN ("+targets+") AND "+orphan,u,now,u,u,m,u,m),
  sql(e,"DELETE FROM library_orphans WHERE user_id=? AND media=? AND (NOT ("+orphan+") OR NOT EXISTS("+targets+"))",u,m,u,m,u,m)
 ]);
}
