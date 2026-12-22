package com.pilipala.marcomovie;
/** Local decoder restart position only; never emit a seek or replace remote history with this offset. */
final class TvHandoffClock{
 static int start(int current,int previousPoint,boolean change,boolean first,int userPosition){if(userPosition>=0)return userPosition;int p=Math.max(0,current);
  if(!change)return p;int back=first?5000:3000;
  int source=previousPoint>=p&&previousPoint-p<=back?previousPoint:p;
  return Math.max(0,source-back);}
 // Only a local automatic rewind gets the original continuation point as a floor.
 static int prerollEnd(int initial,int anchor){
  return initial>=0&&anchor>initial&&initial==Math.max(0,anchor-3000)?anchor:0;
 }
 static boolean comparable(long original,long replacement,boolean knownCut){
  if(original<=0||replacement<=0)return knownCut;
  long delta=Math.abs(original-replacement);double ratio=(double)delta/original;
  if(ratio>.10)return false;
  return (delta<=10000&&ratio<=.01)||knownCut;
 }
 static int confirmed(Cms.Episode from,Cms.Episode to,int current,int duration){
  int base=from==null||from.media==null?-1:from.media.optInt("_al14TransferAnchorMs",-1);
  int result=start(current,base,true,false,-1);
  try{if(to!=null&&to.media!=null){to.media.put("_al14TransferAnchorMs",Math.max(current,base>=current&&base-current<=3000?base:current));to.media.put("_al14OriginDurationMs",duration);}}catch(Exception ignored){}
  return result;
 }
}
