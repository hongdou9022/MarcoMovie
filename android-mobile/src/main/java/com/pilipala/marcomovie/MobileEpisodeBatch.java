package com.pilipala.marcomovie;
import org.json.*;

/** Only combine three already-durable events; no timer, prefetch or speculative next episode. */
final class MobileEpisodeBatch {
 static boolean transition(JSONObject end,JSONObject history,JSONObject begin){
  if(!"progress.complete".equals(end.optString("type")) || !"history.update".equals(history.optString("type")) ||
   !"progress.update".equals(begin.optString("type")) || !"tick".equals(begin.optString("intent")) || begin.optLong("positionMs")<=0)return false;
  for(String key:new String[]{"mediaId","sourceId","editionId"}){String ref=end.optString(key);if(ref.isEmpty()||!ref.equals(history.optString(key))||!ref.equals(begin.optString(key)))return false;}
  long rev=end.optLong("sourceRevision",0);String a=end.optString("episodeId"),b=begin.optString("episodeId");
  return rev>0&&rev==history.optLong("sourceRevision")&&rev==begin.optLong("sourceRevision")&&!a.isEmpty()&&!b.isEmpty()&&!a.equals(b)&&b.equals(history.optString("episodeId"));
 }
}
