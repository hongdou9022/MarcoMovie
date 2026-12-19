package com.pilipala.marcomovie;
import android.app.AlertDialog;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
/** Field decisions are tied to the displayed remote value and edit sequence. Back never resolves a conflict. */
final class MobileSettingsActions {
    private static final ExecutorService work=Executors.newSingleThreadExecutor();
    private static final String[][] labels={{"playbackSpeed","播放倍速"},{"resume","自动续播"},{"skipIntroSeconds","跳过片头（秒）"},{"skipOutroSeconds","跳过片尾（秒）"},{"subtitleScale","字幕大小"},{"danmuEnabled","显示弹幕"},{"danmuSize","弹幕字号"},{"danmuOpacity","弹幕不透明度"},{"danmuArea","弹幕区域"},{"danmuBlockedWords","弹幕屏蔽词"},{"videoEngine","播放器内核"},{"hardwareDecode","硬件解码"},{"theme","主题"}};
    private static String label(String k){for(String[] e:labels)if(e[0].equals(k))return e[1];return k;}
    private static boolean live(MainActivity a,long gen){return !a.isFinishing()&&!a.isDestroyed()&&!a.privateMode&&CloudTvSession.get(a).generation()==gen;}
    private static boolean online(MainActivity a){try{ConnectivityManager cm=(ConnectivityManager)a.getSystemService(Context.CONNECTIVITY_SERVICE);NetworkInfo n=cm.getActiveNetworkInfo();return n!=null&&n.isConnected();}catch(Exception ignored){return false;}}
    static void conflicts(MainActivity a){
        final long gen=CloudTvSession.get(a).generation();MobileAccountSettings prefs=new MobileAccountSettings(a);
        work.execute(()->{try{JSONObject fields=prefs.conflicts();List<String> keys=MobilePreferenceQueue.keys(fields);Collections.sort(keys);
            a.runOnUiThread(()->{if(!live(a,gen))return;if(keys.isEmpty()){a.toast("没有待处理冲突");return;}
                String[] rows=new String[keys.size()];for(int i=0;i<keys.size();i++){JSONObject pair=fields.optJSONObject(keys.get(i));rows[i]=label(keys.get(i))+"\n本机："+pair.optString("local")+"　网站："+pair.optString("remote");}
                AlertDialog list=new MobileWebsiteDialog(a).setTitle("逐项处理设置冲突").setItems(rows,(d,i)->{
                  String field=keys.get(i);JSONObject shown=fields.optJSONObject(field);AlertDialog choose=new MobileWebsiteDialog(a).setTitle(label(field)).setMessage("本机："+shown.optString("local")+"\n网站："+shown.optString("remote"))
                    .setNegativeButton("取消",(x,y)->conflicts(a)).setNeutralButton("采用网站",(x,y)->decide(a,prefs,field,shown,false,gen))
                    .setPositiveButton("保留本机",(x,y)->decide(a,prefs,field,shown,true,gen)).create();choose.show();choose.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
                }).setNegativeButton("稍后处理",(d,i)->CloudTvMobilePanel.show(a)).create();list.show();list.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
            });
        }catch(Exception error){a.runOnUiThread(()->{if(live(a,gen))a.toast("无法读取待处理设置");});}});
    }
    private static void decide(MainActivity a,MobileAccountSettings prefs,String key,JSONObject shown,boolean local,long gen){
        work.execute(()->{try{if(!live(a,gen))return;prefs.decide(key,shown,local,gen);try{prefs.sync();}catch(Exception retryLater){}
          a.runOnUiThread(()->{if(live(a,gen))conflicts(a);});}catch(Exception change){a.runOnUiThread(()->{if(live(a,gen))a.toast("设置已变化，请重新核对");});}});
    }
    static void logout(MainActivity a){
        final long gen=CloudTvSession.get(a).generation();MobileAccountSettings prefs=new MobileAccountSettings(a);
        work.execute(()->{try{int pending=prefs.pending();a.runOnUiThread(()->{if(!live(a,gen))return;
            AlertDialog dialog=new MobileWebsiteDialog(a).setTitle("退出当前账号").setMessage(pending==0?"退出后将停用本账号的订阅与设置，本地视频和历史记录保留。":"还有 "+pending+" 项设置尚未同步。")
              .setNegativeButton("取消",null).setNeutralButton(pending>0?"放弃未同步并退出":"退出",(d,i)->finish(a,prefs,gen,false))
              .setPositiveButton(pending>0?"同步后退出":null,(d,i)->finish(a,prefs,gen,true)).create();dialog.show();
              if(pending>0)dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(online(a));dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        });}catch(Exception e){a.runOnUiThread(()->a.toast("无法读取本地设置状态"));}});
    }
    private static void finish(MainActivity a,MobileAccountSettings prefs,long gen,boolean sync){
        work.execute(()->{try{if(!live(a,gen))return;if(sync){prefs.sync();if(prefs.pending()!=0)throw new java.io.IOException();}
            if(!live(a,gen))return;prefs.detach();CloudTvSession.get(a).logout();a.runOnUiThread(()->{if(!a.isFinishing()&&!a.isDestroyed())a.recreate();});
        }catch(Exception unresolved){a.runOnUiThread(()->{if(live(a,gen))a.toast("尚未同步完成，已保留当前账号和待处理设置");});}});
    }
}
