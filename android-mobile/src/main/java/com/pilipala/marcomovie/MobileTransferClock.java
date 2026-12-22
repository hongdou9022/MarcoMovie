package com.pilipala.marcomovie;
/** Local decoder restart position only; never emit a seek or replace remote history with this offset. */
final class MobileTransferClock{
 static int start(int current,int previousPoint,boolean change,boolean first,int userPosition){int delay=first?5000:3000;if(userPosition>=0)return userPosition;if(!change)return Math.max(0,current);
  int anchor=current;
  if(previousPoint>=0&&current>=Math.max(0,previousPoint-delay)&&current<=previousPoint)anchor=previousPoint;
  return Math.max(0,anchor-delay);}
 static int resumeFloor(int position,int previous){
  if(previous<=0 || position<0 || position>=previous)return 0;
  return position==start(previous,-1,true,false,-1)?previous:0;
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
