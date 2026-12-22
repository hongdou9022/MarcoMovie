package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native account workspace. All view and network completions belong to the opening session. */
final class TvAccountPage extends Dialog {
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final int HOME=0, SOURCES=1, HISTORY=2, DEVICES=3, PAIR=4, MEDIA=5, CONFLICT=6,
            REVOKE=7, CHOICE=8, CONFIRM=9;
    private static final String[] NAMES = {"账号概览", "网站线路", "观影同步", "登录设备", "配对手机",
            "影视元数据", "设置冲突", "撤销设备", "处理冲突", "确认配对"};
    private static final int BLUE=0xff3797ff, TEAL=0xff00c7b7, PURPLE=0xffac8cfa, AMBER=0xffffab42;
    private final MainActivity a;
    private final CloudTvTvStation session;
    private final long generation;
    private final String name;
    private final boolean signed;
    private final TvAccountSettings settings;
    private TvCloudDevices devices;
    private JSONObject conflicts;
    private JSONArray lives = new JSONArray();
    private Cms.Config loaded;
    private String domain = "", deviceError = "", selected = "", operationStatus = "";
    private String updated = "";
    private boolean working, refreshing;
    private int section, attempt;
    private LinearLayout body, group;
    private ScrollView scroll;
    private EditText secret;
    private TextView error, countText, conflictText, sourceText, syncText;
    private View submit, first;
    private int focusIndex, homeFocus;
    private final java.util.List<View> targets = new ArrayList<>();

    static void open(MainActivity a) {
        if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
        new TvAccountPage(a).begin();
    }

    private TvAccountPage(MainActivity a) {
        super(a, android.R.style.Theme_Material_NoActionBar);
        this.a = a;
        session = CloudTvTvStation.of(a);
        generation = session.generation();
        name = session.name();
        signed = !name.isEmpty();
        settings = new TvAccountSettings(a);
        if (signed) try { domain = java.net.URI.create(session.service()).getRawAuthority(); }
        catch (Exception ignored) {}
        initTheme();
    }

    private void begin() {
        Window window = getWindow();
        window.getDecorView().setTag(R.id.marco_owned_tv_window,Boolean.TRUE);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bg));
        window.setStatusBarColor(bg);
        window.setNavigationBarColor(bg);
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setOwnerActivity(a);
        setCanceledOnTouchOutside(false);
        show();
        window.setLayout(-1, -1);
        View host = a.getWindow().getDecorView();
        View.OnAttachStateChangeListener lifecycle = new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { dismiss(); }
        };
        host.addOnAttachStateChangeListener(lifecycle);
        setOnDismissListener(d -> {
            host.removeOnAttachStateChangeListener(lifecycle);
            if (secret != null) secret.setText("");
        });
        render();
        if (signed) { snapshot(); loadDevices(); }
    }

    private boolean valid() {
        if (!isShowing() || a.isFinishing() || a.isDestroyed()) return false;
        if (!a.privateMode && session.generation() == generation) return true;
        dismiss();
        return false;
    }

    private void snapshot() {
        Cms.Config catalog = a.config;
        final int ticket = ++attempt;
        IO.execute(() -> {
            JSONArray list = null;
            JSONObject fields = null;
            String time = "";
            try {
                session.assertGeneration(generation);
                if (catalog != null && catalog.raw != null)
                    list = new JSONObject(catalog.raw).optJSONArray("lives");
                long when = session.catalogTime();
                if (when > 0) time = new java.text.SimpleDateFormat("HH:mm",Locale.CHINA).format(new Date(when));
            } catch (Exception unavailable) {}
            try { session.assertGeneration(generation); fields = settings.conflicts(); }
            catch (Exception unavailable) {}
            JSONArray liveList = list == null ? new JSONArray() : list;
            JSONObject data = fields;
            String stamp = time;
            a.runOnUiThread(() -> {
                if (!valid() || ticket != attempt) return;
                loaded = catalog;
                lives = liveList;
                updated = stamp;
                if (section != CHOICE) conflicts = data;
                if (section == SOURCES || section == CONFLICT) render();
                else updateLabels();
            });
        });
    }

    private void loadDevices() {
        deviceError = "";
        IO.execute(() -> {
            TvCloudDevices result;
            try { result = new TvCloudDevices(a, generation); }
            catch (Exception unavailable) { result = null; }
            TvCloudDevices data = result;
            a.runOnUiThread(() -> {
                if (!valid()) return;
                devices = data;
                deviceError = data == null ? "无法读取，点击重试" : "";
                if (section == DEVICES) render();
                else updateLabels();
            });
        });
    }

    private void refresh() {
        if (!valid() || refreshing) return;
        refreshing = true;
        updateLabels();
        CloudTvTvReceiver.refreshAccount(a, () -> {
            if (!valid()) return;
            refreshing = false;
            snapshot();
            if (section == MEDIA) render();
            else updateLabels();
        });
    }

    private void updateLabels() {
        if (countText != null) countText.setText(devices != null ? devices.active+" 台" : deviceError.isEmpty()?"读取中":"查看");
        if (conflictText != null) conflictText.setText(conflicts == null ? "查看" :
                conflicts.length() == 0 ? "无冲突" : conflicts.length()+" 项待处理");
        if (sourceText != null) sourceText.setText(a.config == null ? "暂无订阅" :
                "点播 "+a.config.sites.size()+"  ·  直播 "+lives.length());
        if (syncText != null) syncText.setText(refreshing ? "正在更新…" :
                (a.cloudCatalogLabel.contains("缓存") ? "使用缓存" : updated.isEmpty()?"立即刷新":updated+" 更新"));
    }

    private void go(int next) {
        if (!valid() || working) return;
        if (section == HOME) homeFocus = Math.max(0, targets.indexOf(getCurrentFocus()));
        focusIndex = next == HOME ? homeFocus : 0;
        section = next;
        operationStatus = "";
        render();
        if (next == SOURCES && loaded != a.config) snapshot();
    }

    @Override public void onBackPressed() {
        if (working && signed) { a.toast("操作中，请稍候"); return; }
        if (!signed || section == HOME) { dismiss(); return; }
        go(section == REVOKE ? DEVICES : section == CHOICE ? CONFLICT : section == CONFIRM ? PAIR : HOME);
    }

    private void content() {
        if (section == HOME) {

            group("网站服务");
            sourceText = row(SOURCES, "网站线路", "", "", BLUE, () -> go(SOURCES));
            row(MEDIA, "影视元数据", "", "TMDB", PURPLE, () -> go(MEDIA));
            syncText = row(9, "刷新订阅和设置", "", "", TEAL, this::refresh);
            group("同步与设备");
            row(HISTORY, "观影同步", "", ViewingLibrary.accountStatus(a), TEAL, () -> go(HISTORY));
            countText = row(DEVICES, "登录设备", "", "", BLUE, () -> go(DEVICES));
            row(PAIR, NAMES[PAIR], "", "", BLUE, () -> go(PAIR));
            conflictText = row(CONFLICT, "设置冲突", "", "", AMBER, () -> go(CONFLICT));
            updateLabels();
            if (!session.persisted()) hint("仅本次登录，重启后需重新登录。");
            button("退出登录", true, () -> TvSettingsActions.logout(a));
        } else if (section == SOURCES) {
            Cms.Config cfg = a.config;
            if (!a.cloudCatalogLabel.isEmpty()) hint(a.cloudCatalogLabel);
            if (lives.length() > 0 && cfg == loaded) {
                group("直播源");
                for (int i=0; i<lives.length(); i++) {
                    JSONObject live = lives.optJSONObject(i);
                    if (live != null) row(PAIR,live.optString("name"),"", "打开直播", BLUE, () -> {
                        if (cfg != a.config) { snapshot();return; }
                        dismiss();
                        a.openWebsiteLive(live.optString("url"));
                    });
                }
            }
            if (cfg != null && !cfg.sites.isEmpty()) {
                group("点播线路");
                String key = TvWebsiteSources.selected(a);
                for (Cms.Site site : cfg.sites) {
                    boolean usable = TvWebsiteSources.allowed(site);
                    row(SOURCES,site.name,"",!usable?"暂不支持":site.key.equals(key)?"当前":"", BLUE, !usable?null:() -> {
                        dismiss();
                        TvWebsiteSources.activate(a,cfg,site,generation);
                    });
                }
            }
            group("订阅");
            syncText = row(9,"刷新订阅和设置","","",TEAL,this::refresh);
            updateLabels();
        } else if (section == MEDIA) {
            TvWebsiteMetadata value = session.metadata();
            group("网站服务");
            row(MEDIA,"TMDB","",!value.managed?"跟随本机设置":value.credential.isEmpty()?"网站已停用":"网站已配置",PURPLE,null);
            if (value.managed && !value.credential.isEmpty()) row(MEDIA,"资料语言","",value.language,PURPLE,null);
            hint("在网站的「影视元数据」中配置。仅对当前账号生效，恢复本机设置后继续使用设备原有配置。");
            group("同步");
            syncText = row(9,"刷新订阅和设置","","",TEAL,this::refresh);
            updateLabels();
        } else if (section == HISTORY) {
            group(ViewingLibrary.accountStatus(a));
            try {
                String[] actions = ViewingLibrary.accountItems(a);
                for (int i=0;i<actions.length;i++) {
                    final int index = i;
                    row(i==1?9:HISTORY,actions[i],"","",i==3?AMBER:TEAL,() ->
                        ViewingLibrary.accountAction(a,index,() -> a.runOnUiThread(() -> {
                            if (valid() && section == HISTORY) render();
                        })));
                }
            } catch (Exception changed) { hint("登录状态已变化，请重新登录。"); }
        } else if (section == DEVICES || section == REVOKE) devices();
        else if (section == CONFLICT || section == CHOICE) conflicts();
        else pair();
    }

    private void devices() {
        if (devices == null) {
            if (deviceError.isEmpty()) hint("正在读取设备…");
            else button(deviceError,false,() -> { loadDevices(); render(); });
            return;
        }
        if (section == REVOKE) {
            String id = selected;
            boolean mine = id.equals(devices.self);
            group(mine?"当前设备":"其他设备");
            for (int i=0;i<devices.rows.length();i++) {
                JSONObject item = devices.rows.optJSONObject(i);
                if (item!=null && id.equals(item.optString("id")))
                    row(DEVICES,TvCloudDevices.label(item),"最近登记 "+TvCloudDevices.seen(item),"",BLUE,null);
            }
            hint("撤销后，该设备将退出账号并解除配对。当前网站不能直接恢复该设备授权。");
            button("取消",false,() -> go(DEVICES));
            button(mine?"撤销本机登录":"撤销设备",true,() -> {
                if (working) return;
                working = true;
                IO.execute(() -> {
                    boolean ok;
                    try { session.revoke(id,generation);ok=true; }
                    catch(Exception uncertain) { ok=false; }
                    boolean success = ok;
                    a.runOnUiThread(() -> {
                        working=false;
                        if (a.isFinishing() || a.isDestroyed() || a.privateMode) return;
                        if (mine && success) { dismiss(); a.recreate();return; }
                        if (!valid()) return;
                        a.toast(success?"设备已撤销":"撤销结果待确认，正在重新读取设备状态");
                        devices=null;
                        loadDevices();
                        go(DEVICES);
                    });
                });
            });
            return;
        }
        for (int k=0;k<3;k++) {
            boolean heading=false;
            for (int i=0;i<devices.rows.length();i++) {
                JSONObject item = devices.rows.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id");
                boolean self = devices.self.equals(id), revoked = TvCloudDevices.revoked(item);
                if ((revoked?2:self?0:1)!=k) continue;
                if (!heading) {group(k==0?"当前设备":k==1?"其他设备":"已撤销");heading=true;}
                row(DEVICES,TvCloudDevices.label(item),self?"当前登录":TvCloudDevices.seen(item),
                        revoked?"已撤销":self?"本机":"管理",self?TEAL:BLUE,revoked?null:() -> {
                            selected = id;
                            go(REVOKE);
                        });
            }
        }
        hint("撤销登录将同时解除与这台设备的配对。");
        button("刷新设备列表",false,() -> { devices=null;loadDevices();render(); });
    }

    private void conflicts() {
        if (conflicts == null || conflicts.length() == 0) {
            hint(conflicts==null?"暂未读取设置冲突":"没有待处理的设置冲突");
            button("刷新订阅和设置",false,this::refresh);
            return;
        }
        ArrayList<String> keys = new ArrayList<>();
        for (java.util.Iterator<String> it=conflicts.keys();it.hasNext();) keys.add(it.next());
        Collections.sort(keys);
        group("冲突详情");
        for (String key : keys) {
            JSONObject values = conflicts.optJSONObject(key);
            if (values == null || (section == CHOICE && !key.equals(selected))) continue;
            String local = display(key,values.optString("local")), remote = display(key,values.optString("remote"));
            row(CONFLICT,TvSettingsActions.label(key),"网站 "+remote,"本机 "+local,AMBER,
                    section==CHOICE?null:() -> { selected=key;go(CHOICE); });
            if (section == CHOICE || keys.size() == 1) {
                hint("请选择要保留的设置。返回可稍后处理。");
                group("");
                row(DEVICES,"保留本机设置","",local,BLUE,() -> decide(key,values,true));
                row(11,"使用网站设置","",remote,TEAL,() -> decide(key,values,false));
            }
        }
    }

    private String display(String key,String value) {
        if ("playbackSpeed".equals(key)) return value+"×";
        if ("true".equals(value)) return "开启";
        if ("false".equals(value)) return "关闭";
        return value;
    }

    private void decide(String key,JSONObject shown,boolean local) {
        if (working) return;
        working = true;
        IO.execute(() -> {
            String message = "已保存选择";
            try {
                session.assertGeneration(generation);
                settings.decide(key,shown,local,generation);
                try { settings.sync(); } catch(Exception retry) { message="已保留选择，联网后重试同步"; }
            } catch(Exception stale) { message = "设置已变化，请重新核对"; }
            String notice = message;
            a.runOnUiThread(() -> {
                working=false;
                if (!valid()) return;
                a.toast(notice);
                conflicts=null;
                go(CONFLICT);
                snapshot();
            });
        });
    }

    private interface PairAction { String run() throws Exception; }
    private void executePair(PairAction work) {
        if (working || !valid()) return;
        working=true;
        a.toast("正在连接网站…");
        IO.execute(() -> {
            String result;
            try { session.assertGeneration(generation); result=work.run(); }
            catch(Exception unavailable) { result="操作未完成，请检查网络、配对码及设备登录状态"; }
            final String notice=result;
            a.runOnUiThread(() -> {
                working=false;
                if (!valid()) return;
                section=PAIR;
                operationStatus=notice;
                render();
            });
        });
    }

    private JSONArray pairs = new JSONArray();
    private long expires;
    private String ticket = "";
    private boolean pending;
    private void pair() {
        if (section == CONFIRM) {
            String id=selected;
            hint(pending?"允许该移动设备向电视接播？":"取消绑定后，该设备将无法向电视接播。");
            button("返回",false,() -> go(PAIR));
            if (pending) {
                button("允许配对",false,() -> confirm(id,true));
                button("拒绝",true,() -> confirm(id,false));
            } else {
                button("取消绑定",true,() -> executePair(() -> {
                    session.api(generation,"pairs/"+id,"DELETE",null,null).ok();
                    pairs = new JSONArray();
                    return "已取消绑定";
                }));
            }
            return;
        }
        group("同一账号的手机或平板");
        row(PAIR,"显示配对码","","两分钟有效",BLUE,() -> executePair(() -> {
            JSONObject result=session.api(generation,"pair-tickets","POST",new JSONObject(),null).object();
            ticket=result.getString("code");
            expires=result.getLong("expiresAt");
            pairs = new JSONArray();
            return "在手机的「账号与设备」中输入下方配对码，再检查配对请求。";
        }));
        row(9,"检查配对请求和已绑定设备","","",TEAL,() -> executePair(() -> {
            pairs=session.api(generation,"pairs","GET",null,null).array();
            return pairs.length()==0?"暂无配对请求或已绑定设备":"选择下方设备以确认、拒绝或解除配对。";
        }));
        if (!operationStatus.isEmpty()) hint(operationStatus);
        if (!ticket.isEmpty() && expires>System.currentTimeMillis()) {
            TextView code=label(ticket.substring(0,4)+"   "+ticket.substring(4,8)+"   "+ticket.substring(8),32,ink,true);
            code.setGravity(Gravity.CENTER);
            body.addView(code,lp(-1,u(66)));
            code.postDelayed(() -> { if(valid() && section==PAIR) code.setText("配对码已过期"); },
                    Math.max(0,expires-System.currentTimeMillis()));
        }
        if (pairs.length()>0) group("移动设备");
        for(int i=0;i<pairs.length();i++) {
            JSONObject item=pairs.optJSONObject(i);
            if (item==null) continue;
            String id=item.optString("id"), mobile=item.optString("mobile_id");
            boolean waiting="pending".equals(item.optString("status"));
            if (!waiting && !"active".equals(item.optString("status"))) continue;
            row(DEVICES,"设备 · "+mobile.substring(Math.max(0,mobile.length()-6)),"",
                    waiting?"等待确认":"已绑定",waiting?AMBER:TEAL,() -> {
                        pending=waiting;
                        selected=id;
                        go(CONFIRM);
                    });
        }
    }
    private void confirm(String id,boolean accept) {
        executePair(() -> {
            session.api(generation,"pairs/"+id+"/confirm","POST",new JSONObject().put("accept",accept),null).ok();
            pairs=new JSONArray();
            ticket="";
            if (accept) CloudTvTvReceiver.paired(a);
            return accept?"配对成功":"已拒绝配对";
        });
    }
    private EditText field(String title,String example,int type) {
        LinearLayout line=horizontal();
        line.setPadding(u(16),0,u(12),0);
        TextView key=label(title,fieldSize,ink,true);
        line.addView(key,lp(u(fieldSize*6),-2));
        EditText edit=new EditText(a);
        edit.setId(View.generateViewId());
        key.setLabelFor(edit.getId());
        edit.setContentDescription(title);
        edit.setTextColor(ink);
        edit.setHintTextColor(muted);
        edit.setHint(example);
        edit.setBackground(null);
        edit.setPadding(u(4),u(10),u(4),u(10));
        edit.setTextSize(TypedValue.COMPLEX_UNIT_PX,font(fieldSize+1));
        edit.setSingleLine(true);
        edit.setInputType(type|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setSaveEnabled(false);
        edit.setImeOptions(EditorInfo.IME_ACTION_NEXT|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        edit.setMinimumHeight(u(rowHeight+3));
        edit.setOnFocusChangeListener((v,on)->line.setBackgroundColor(on?0x183799ff:0));
        line.addView(edit,weight());
        add(line);
        if (first==null) first=edit;
        return edit;
    }

    private void login() {
        final int text=InputType.TYPE_CLASS_TEXT;
        LinearLayout panel=column();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        ScrollView host=new ScrollView(a);
        host.setFillViewport(true);
        host.setBackgroundColor(bg);
        FrameLayout center=new FrameLayout(a);
        host.addView(center,new ScrollView.LayoutParams(-1,-2));
        center.setPadding(u(16),u(32),u(16),u(28));
        center.addView(panel,new FrameLayout.LayoutParams(Math.min(u(560),width-u(32)),-2,Gravity.CENTER));
        body=panel;
        FrameLayout emblem=new FrameLayout(a);
        emblem.setBackground(gradient(0xff359cff,0xff0060d7,20));
        emblem.addView(icon(11,0xffffffff,38),new FrameLayout.LayoutParams(u(39),u(39),Gravity.CENTER));
        panel.addView(emblem,lp(u(64),u(64)));
        TextView title=label("登录 CloudTV",30,ink,true);
        title.setPadding(0,u(12),0,u(8));
        panel.addView(title);
        panel.addView(label("在其他设备继续观看",fieldSize,muted,false));
        gap(body,22);
        group("");
        EditText url=field("网站地址","https://",text|InputType.TYPE_TEXT_VARIATION_URI);
        EditText user=field("用户名","输入用户名",text);
        secret=field("密码","输入密码",text|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        error=label("请使用你的 CloudTV 网站地址。",fieldSize-1,muted,false);
        error.setSingleLine(false);
        error.setPadding(u(4),u(12),u(4),0);
        body.addView(error,lp(-1,-2));
        submit=button("登录",false,() -> {
            String address=url.getText().toString().trim(), username=user.getText().toString().trim();
            String password=secret.getText().toString();
            if (address.isEmpty() || username.isEmpty() || password.isEmpty()) {
                error.setTextColor(danger); error.setText("请填写网站地址、用户名和密码");return;
            }
            working=true;
            submit.setEnabled(false);
            submit.setAlpha(.6f);
            error.setTextColor(muted);
            error.setText("正在登录…");
            secret.setText("");
            IO.execute(() -> {
                try {
                    session.login(address,username,password);
                    a.runOnUiThread(() -> {
                        dismiss();
                        if (!a.isFinishing() && !a.isDestroyed() && !a.privateMode) a.recreate();
                    });
                } catch (Exception failed) {
                    String msg=failed.getMessage();
                    String safe="账号或密码错误，或账号不可用".equals(msg)||"此设备已被撤销或类型不匹配".equals(msg)
                            ||"请输入有效的 HTTPS 网站根地址".equals(msg)?msg:"未能登录，请检查网站地址和网络";
                    a.runOnUiThread(() -> {
                        if (!valid()) return;
                        working=false;
                        error.setTextColor(danger);
                        error.setText(safe);
                        submit.setEnabled(true);
                        submit.setAlpha(1);
                    });
                }
            });
        });
        secret.setOnEditorActionListener((v,id,event) -> {
            if (id!=EditorInfo.IME_ACTION_DONE) return false;
            if (!working) submit.performClick();
            return true;
        });
        FrameLayout root=new FrameLayout(a);
        root.addView(host);

        setContentView(root);
        url.requestFocus();
    }

    private int ink, muted, bg, card, lineColor, accent, positive, danger, width;
    private final int rowHeight=58, fieldSize=17;
    private float scale;
    private int u(float value) {return Math.round(value*scale);}
    private float font(float size) {return size*scale;}
    private void initTheme() {
        android.util.DisplayMetrics metrics=a.getResources().getDisplayMetrics();
        width=metrics.widthPixels;
        scale=Math.min(width/1280f,metrics.heightPixels/720f);
        bg=0xff0d1015;card=0xff1c222e;lineColor=0xff303641;
        ink=0xfff8fafc;muted=0xffaab6c9;accent=BLUE;positive=TEAL;danger=0xffff6a61;
    }

    private LinearLayout.LayoutParams lp(int w,int h) { return new LinearLayout.LayoutParams(w,h); }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0,-2,1); }
    private LinearLayout column() {
        LinearLayout box=new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBaselineAligned(false);
        return box;
    }
    private LinearLayout horizontal() {
        LinearLayout box=new LinearLayout(a);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBaselineAligned(false);
        return box;
    }
    private void gap(LinearLayout parent,int height) {parent.addView(new Space(a),lp(-1,u(height)));}
    private GradientDrawable round(int color,float radius) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(u(radius));
        return d;
    }
    private GradientDrawable gradient(int from,int to,int radius) {
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{from,to});
        d.setCornerRadius(u(radius));
        return d;
    }
    private TextView label(String value,float size,int color,boolean bold) {
        TextView text=new TextView(a);
        text.setText(value);
        text.setTextColor(color);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX,font(size));
        if (bold) text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setIncludeFontPadding(false);
        return text;
    }
    private void hint(String text) {
        TextView note=label(text,fieldSize-1,muted,false);
        note.setSingleLine(false);
        note.setPadding(u(5),u(10),u(4),u(3));
        note.setLineSpacing(u(3),1);
        body.addView(note,lp(-1,-2));
    }
    private void group(String title) {
        if (!title.isEmpty()) {
            TextView caption=label(title,fieldSize-1,muted,false);
            caption.setPadding(u(7),u(14),0,u(8));
            body.addView(caption,lp(-1,-2));
        } else gap(body,6);
        group=column();
        group.setBackground(round(card,16));
        group.setClipToOutline(true);
        body.addView(group,lp(-1,-2));
    }
    private void add(View row) {
        if (group.getChildCount()>0) {
            View line=new View(a);
            line.setBackgroundColor(lineColor);
            LinearLayout.LayoutParams params=lp(-1,Math.max(1,u(.65f)));
            params.leftMargin=u(signed?68:16);
            group.addView(line,params);
        }
        group.addView(row,lp(-1,-2));
    }
    private void profile(LinearLayout parent) {
        LinearLayout box=horizontal();
        box.setBackground(round(card,17));
        box.setPadding(u(16),u(23),u(16),u(23));
        TextView avatar=label(name.substring(0,name.offsetByCodePoints(0,1)).toUpperCase(Locale.ROOT),26,0xffffffff,true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(gradient(0xff4ecaf4,0xff1352c5,30));
        box.addView(avatar,lp(u(54),u(54)));
        LinearLayout words=column();
        words.setPadding(u(14),0,u(8),0);
        words.addView(label(name,25,ink,true));
        gap(words,5);
        words.addView(label(domain,fieldSize-1,muted,false));
        box.addView(words,weight());
        box.addView(label(session.persisted()?"已登录":"临时登录",fieldSize-1,positive,false));
        parent.addView(box,lp(-1,-2));
    }

    private void action(View view,Runnable work) {
        view.setFocusable(true);
        view.setOnClickListener(v -> { if (valid() && !working) work.run(); });
        if (view.getId()==View.NO_ID) view.setId(View.generateViewId());
        targets.add(view);
        if (first==null) first=view;
    }

    private TextView row(int kind,String title,String subtitle,String detail,int tint,Runnable work) {
        LinearLayout outer=horizontal();
        outer.setPadding(u(18),u(6),u(14),u(6));
        outer.setMinimumHeight(u(rowHeight));
        int size=36;
        FrameLayout stamp=new FrameLayout(a);
        stamp.setBackground(round((tint & 0xffffff)|0x24000000,9));
        View glyph=icon(kind,tint,21);
        stamp.addView(glyph,new FrameLayout.LayoutParams(u(21),u(21),Gravity.CENTER));
        outer.addView(stamp,lp(u(size),u(size)));
        LinearLayout words=column();
        words.setPadding(u(12),0,u(5),0);
        TextView headline=label(title,19,ink,false);
        words.addView(headline,lp(-1,-2));
        TextView sub=label(subtitle,fieldSize-2,muted,false);
        if (!subtitle.isEmpty()) {gap(words,3);words.addView(sub,lp(-1,-2));}
        outer.addView(words,weight());
        int tone=tint==TEAL?positive:tint==AMBER?AMBER:muted;
        TextView value=label(detail,fieldSize-1,tone,false);
        value.setMaxWidth(Math.max(u(100),Math.min(u(275),width/2-u(25))));
        outer.addView(value,lp(-2,-2));
        if (work!=null) {
            TextView arrow=label("›",fieldSize+5,muted,false);
            arrow.setGravity(Gravity.CENTER);
            outer.addView(arrow,lp(u(20),-2));
            action(outer,work);
            outer.setOnFocusChangeListener((v,on) -> {
                int fg=on?0xff101521:ink, second=on?0xff2b3546:muted;
                v.setBackground(on?round(0xfff6f7fa,12):null);
                headline.setTextColor(fg);
                value.setTextColor(on?second:tone);
                sub.setTextColor(second);
                arrow.setTextColor(second);
                ((Glyph)glyph).tint=on?0xff121925:tint;
                glyph.invalidate();
            });
        }
        add(outer);
        return value;
    }

    private TextView button(String title,boolean destructive,Runnable task) {
        int color=destructive?danger:0xffffffff, fill=destructive?0:accent;
        TextView button=label(title,19,color,!destructive);
        button.setGravity(Gravity.CENTER);
        button.setBackground(round(fill,14));
        button.setMinimumHeight(u(52));
        button.setPadding(u(8),u(8),u(8),u(8));
        button.setOnFocusChangeListener((v,on) -> {
            v.setBackground(round(on?0xfff5f6fa:fill,14));
            button.setTextColor(on?(destructive?0xffac2019:0xff111923):color);
        });
        action(button,task);
        gap(body,8);
        body.addView(button,lp(-1,-2));
        return button;
    }

    private View activeNav;
    private void render() {
        initTheme();
        targets.clear();
        first=null;
        countText=conflictText=sourceText=syncText=null;
        if (!signed) {login();return;}
        LinearLayout shell=horizontal();
        shell.setGravity(Gravity.TOP);
        shell.setPadding(u(64),u(43),u(64),u(19));
        shell.setBackground(gradient(0xff192639,0xff0d1015,0));
        LinearLayout rail=column();
        rail.addView(label("账号与设备",30,ink,true));
        gap(rail,18);
        profile(rail);
        gap(rail,17);
        int parent=section==REVOKE?DEVICES:section==CHOICE?CONFLICT:section==CONFIRM?PAIR:section;
        for (int k:new int[]{HOME,SOURCES,DEVICES,PAIR,HISTORY,CONFLICT}) {
            LinearLayout nav=horizontal();
            nav.setId(View.generateViewId());
            boolean selected=parent==k;
            if (selected || k==HOME && parent==MEDIA) activeNav=nav;
            nav.setPadding(u(18),0,u(14),0);
            Glyph symbol=(Glyph)icon(k,selected?BLUE:muted,21);
            nav.addView(symbol,lp(u(23),u(23)));
            TextView text=label(NAMES[k],19,ink,selected);
            text.setPadding(u(19),0,0,0);
            nav.addView(text,weight());
            nav.setBackground(round(selected?0xff252e3c:0,12));
            nav.setFocusable(true);
            nav.setOnFocusChangeListener((v,on) -> {
                v.setBackground(round(on?0xfff6f7fb:selected?0xff252e3c:0,12));
                text.setTextColor(on?0xff0a0e17:ink);
                symbol.tint=on?0xff111722:selected?BLUE:muted;
                symbol.invalidate();
            });
            nav.setOnClickListener(v -> go(k));
            rail.addView(nav,lp(-1,u(59)));
            gap(rail,6);
        }
        rail.addView(new Space(a),new LinearLayout.LayoutParams(-1,0,1));
        rail.addView(label("方向键移动    确定选择    返回上一级",15,muted,false));
        shell.addView(rail,lp(u(395),-1));
        LinearLayout pane=column();
        pane.setPadding(u(40),0,0,0);
        LinearLayout header=horizontal();
        header.addView(label(NAMES[section],27,ink,true),weight());
        TextClock clock=new TextClock(a);
        clock.setTextColor(muted);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_PX,font(20));
        clock.setFormat12Hour("HH:mm");
        clock.setFormat24Hour("HH:mm");
        header.addView(clock);
        pane.addView(header,lp(-1,u(40)));
        gap(pane,8);
        body=column();
        scroll=new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(body);
        pane.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        shell.addView(pane,new LinearLayout.LayoutParams(0,-1,1));
        content();
        for (int i=0;i<targets.size();i++) {
            View row=targets.get(i);
            row.setNextFocusLeftId(activeNav.getId());
            if (i>0) row.setNextFocusUpId(targets.get(i-1).getId());
            if (i+1<targets.size()) row.setNextFocusDownId(targets.get(i+1).getId());
        }
        if(first!=null) for(int i=0;i<rail.getChildCount();i++)
            if(rail.getChildAt(i).isFocusable()) rail.getChildAt(i).setNextFocusRightId(first.getId());
        setContentView(shell);
        View start = targets.isEmpty()?activeNav:targets.get(Math.min(focusIndex,targets.size()-1));
        start.post(() -> {
            if (!isShowing() || !start.isAttachedToWindow()) return;
            if (start.isInTouchMode()) start.requestFocusFromTouch();
            else start.requestFocus();
        });
    }

    private View icon(int type,int color,int size) {return new Glyph(type,color);}
    private final class Glyph extends View {
        final int type;
        int tint;
        private final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(int type,int color) {super(a);this.type=type;tint=color;}
        protected void onDraw(Canvas c) {
            c.save();
            c.scale(getWidth()/24f,getHeight()/24f);
            brush.setColor(tint);
            brush.setStrokeWidth(1.6f);
            brush.setStyle(Paint.Style.STROKE);
            brush.setStrokeCap(Paint.Cap.ROUND);
            brush.setStrokeJoin(Paint.Join.ROUND);
            switch(type) {
                case HOME:
                    c.drawCircle(12,7,4,brush);c.drawArc(4,13,20,26,-180,180,false,brush);break;
                case SOURCES:
                    c.drawLines(new float[]{2,8,12,3, 12,3,22,8, 22,8,12,13, 12,13,2,8,
                          2,12,12,17, 12,17,22,12, 2,16,12,21, 12,21,22,16},brush);break;
                case MEDIA:
                    c.drawRoundRect(5,3,19,21,2,2,brush);c.drawLines(new float[]{8,8,15,8,8,12,16,12,8,16,12,16},brush);break;
                case DEVICES:
                    c.drawRoundRect(2,4,19,16,2,2,brush);c.drawLine(6,20,12,20,brush);c.drawLine(9,16,9,20,brush);
                    c.drawRoundRect(14,10,22,22,1,1,brush);break;
                case PAIR:
                    c.drawRoundRect(4,3,22,17,2,2,brush);
                    c.drawArc(-6,12,10,28,-90,90,false,brush);c.drawCircle(2,20,1,brush);break;
                case CONFLICT:
                    c.drawLines(new float[]{2,20,12,3, 12,3,22,20, 22,20,2,20, 12,9,12,14, 12,17,12,17.1f},brush);break;
                case 11:
                    c.drawArc(6,4,18,16,180,180,false,brush);c.drawArc(2,9,10,17,90,185,false,brush);
                    c.drawArc(14,9,22,17,-95,185,false,brush);c.drawLines(new float[]{12,21,12,11, 9,14,12,11,12,11,15,14},brush);break;
                default:
                    c.drawArc(3,3,21,21,-140,305,false,brush);
                    c.drawLines(new float[]{4,3,4,8,4,8,9,8},brush);
                    if(type==HISTORY)c.drawLines(new float[]{12,7,12,12,12,12,16,14},brush);
                    else c.drawLines(new float[]{20,21,20,16,20,16,15,16},brush);
            }
            c.restore();
        }
    }
}
