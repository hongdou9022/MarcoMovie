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
final class MobileAccountPage extends Dialog {
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final int HOME=0, SOURCES=1, HISTORY=2, DEVICES=3, PAIR=4, MEDIA=5, CONFLICT=6,
            REVOKE=7, CHOICE=8, CONFIRM=9;
    private static final String[] NAMES = {"账号与设备", "网站线路", "观影同步", "登录设备", "配对电视",
            "影视元数据", "设置冲突", "撤销设备", "处理冲突", "确认配对"};
    private static final int BLUE=0xff3797ff, TEAL=0xff00c7b7, PURPLE=0xffac8cfa, AMBER=0xffffab42;
    private final MainActivity a;
    private final CloudTvSession session;
    private final long generation;
    private final String name;
    private final boolean signed;
    private final MobileAccountSettings settings;
    private MobileCloudDevices devices;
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
        new MobileAccountPage(a).begin();
    }

    private MobileAccountPage(MainActivity a) {
        super(a, android.R.style.Theme_Material_NoActionBar);
        this.a = a;
        session = CloudTvSession.get(a);
        generation = session.generation();
        name = session.username();
        signed = !name.isEmpty();
        settings = new MobileAccountSettings(a);
        if (signed) try { domain = java.net.URI.create(session.service()).getRawAuthority(); }
        catch (Exception ignored) {}
        initTheme();
    }

    private void begin() {
        Window window = getWindow();
        window.getDecorView().setTag("app-dialog");
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bg));
        window.setStatusBarColor(bg);
        window.setNavigationBarColor(bg);
        if (!palette.isDark) window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | (android.os.Build.VERSION.SDK_INT >= 26 ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0));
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
                CloudTvManagedCatalog.Snapshot cache = new CloudTvManagedCatalog(a).current();
                long when = cache == null ? 0 : cache.data.savedAt;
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
            MobileCloudDevices result;
            try { result = new MobileCloudDevices(a, generation); }
            catch (Exception unavailable) { result = null; }
            MobileCloudDevices data = result;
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
        CloudTvMobilePanel.refreshAccount(a, () -> {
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
            profile(body);
            group("网站服务");
            sourceText = row(SOURCES, "网站线路", "", "", BLUE, () -> go(SOURCES));
            row(MEDIA, "影视元数据", "", "TMDB  ·  MDBList", PURPLE, () -> go(MEDIA));
            syncText = row(9, "刷新订阅和设置", "", "", TEAL, this::refresh);
            group("同步与设备");
            row(HISTORY, "观影同步", "", ViewingLibrary.accountStatus(a), TEAL, () -> go(HISTORY));
            countText = row(DEVICES, "登录设备", "", "", BLUE, () -> go(DEVICES));
            row(PAIR, NAMES[PAIR], "", "", BLUE, () -> go(PAIR));
            conflictText = row(CONFLICT, "设置冲突", "", "", AMBER, () -> go(CONFLICT));
            updateLabels();
            if (!session.persisted()) hint("仅本次登录，重启后需重新登录。");
            button("退出登录", true, () -> MobileSettingsActions.logout(a));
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
                String key = MobileWebsiteSources.selected(a);
                for (Cms.Site site : cfg.sites) {
                    boolean usable = MobileWebsiteSources.allowed(site);
                    row(SOURCES,site.name,"",!usable?"暂不支持":site.key.equals(key)?"当前":"", BLUE, !usable?null:() -> {
                        dismiss();
                        MobileWebsiteSources.activate(a,cfg,site,generation);
                    });
                }
            }
            group("订阅");
            syncText = row(9,"刷新订阅和设置","","",TEAL,this::refresh);
            updateLabels();
        } else if (section == MEDIA) {
            MobileWebsiteMetadata value = session.metadata();
            group("网站服务");
            row(MEDIA,"TMDB","",mode(value.tmdbMode),PURPLE,null);
            if ("enabled".equals(value.tmdbMode)) row(MEDIA,"资料语言","",value.language,PURPLE,null);
            row(MEDIA,"MDBList","",mode(value.listMode),PURPLE,null);
            row(10,"详情页评分","",value.ratings?"使用网站配置":"跟随本机设置",BLUE,null);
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

    private String mode(String mode) {
        return "enabled".equals(mode) ? "网站已配置" : "disabled".equals(mode) ? "网站已停用" : "跟随本机设置";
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
                    row(DEVICES,MobileCloudDevices.label(item),"最近登记 "+MobileCloudDevices.seen(item),"",BLUE,null);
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
                boolean self = devices.self.equals(id), revoked = MobileCloudDevices.revoked(item);
                if ((revoked?2:self?0:1)!=k) continue;
                if (!heading) {group(k==0?"当前设备":k==1?"其他设备":"已撤销");heading=true;}
                row(DEVICES,MobileCloudDevices.label(item),self?"当前登录":MobileCloudDevices.seen(item),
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
            row(CONFLICT,MobileSettingsActions.label(key),"网站 "+remote,"本机 "+local,AMBER,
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

    private void pair() {
        hint("在电视的「账号与设备」中选择配对手机，输入电视显示的 12 位配对码。");
        group("");
        EditText code = field("配对码","12 位配对码",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        button("请求配对",false,() -> {
            String value=code.getText().toString().trim().replace(" ","");
            if (value.length()!=12) {code.setError("请输入 12 位配对码");return;}
            executePair(() -> {
                session.call(generation,"POST","/api/v2/pairs",new JSONObject().put("code",value),null,null).ok();
                return "请求已发送，请在电视上检查并确认配对。";
            });
        });
        if (!operationStatus.isEmpty()) hint(operationStatus);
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
        center.setPadding(u(16),u(54),u(16),u(28));
        center.addView(panel,new FrameLayout.LayoutParams(Math.min(u(410),width-u(32)),-2,Gravity.CENTER));
        body=panel;
        FrameLayout emblem=new FrameLayout(a);
        emblem.setBackground(gradient(0xff359cff,0xff0060d7,20));
        emblem.addView(icon(11,0xffffffff,38),new FrameLayout.LayoutParams(u(39),u(39),Gravity.CENTER));
        panel.addView(emblem,lp(u(64),u(64)));
        TextView title=label("登录 CloudTV",26,ink,true);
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
        root.addView(back(),backParams());
        setContentView(root);

    }

    private int ink, muted, bg, card, lineColor, accent, positive, danger, width;
    private final int fieldSize=14;
    private boolean shortTablet;
    private int rowHeight=53;
    private MobileTheme.Palette palette;
    private int u(float value) {return a.dp(value);}
    private float font(float size) {return size*a.getResources().getDisplayMetrics().scaledDensity;}
    private void initTheme() {
        palette=MobileTheme.of(a);
        width=a.windowWidth()>0?a.windowWidth():a.getResources().getDisplayMetrics().widthPixels;
        bg=palette.bgCanvas;card=palette.bgCard;lineColor=palette.hairline;
        ink=palette.textPrimary;muted=palette.textSecondary;accent=palette.accent;
        positive=palette.isDark?0xff20d8c9:0xff00776d;danger=palette.danger;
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
            caption.setPadding(u(7),u(shortTablet?11:19),0,u(shortTablet?5:8));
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
            params.leftMargin=u(signed?54:16);
            group.addView(line,params);
        }
        group.addView(row,lp(-1,-2));
    }
    private void profile(LinearLayout parent) {
        LinearLayout box=horizontal();
        box.setBackground(round(card,17));
        box.setPadding(u(16),u(shortTablet?10:17),u(16),u(shortTablet?10:17));
        TextView avatar=label(name.substring(0,name.offsetByCodePoints(0,1)).toUpperCase(Locale.ROOT),26,0xffffffff,true);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(gradient(0xff4ecaf4,0xff1352c5,30));
        box.addView(avatar,lp(u(54),u(54)));
        LinearLayout words=column();
        words.setPadding(u(14),0,u(8),0);
        words.addView(label(name,22,ink,true));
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
        outer.setPadding(u(14),u(6),u(14),u(6));
        outer.setMinimumHeight(u(rowHeight));
        int size=29;
        FrameLayout stamp=new FrameLayout(a);
        stamp.setBackground(round((tint & 0xffffff)|0x24000000,9));
        View glyph=icon(kind,tint,18);
        stamp.addView(glyph,new FrameLayout.LayoutParams(u(18),u(18),Gravity.CENTER));
        outer.addView(stamp,lp(u(size),u(size)));
        LinearLayout words=column();
        words.setPadding(u(12),0,u(5),0);
        TextView headline=label(title,15,ink,false);
        words.addView(headline,lp(-1,-2));
        TextView sub=label(subtitle,fieldSize-2,muted,false);
        if (!subtitle.isEmpty()) {gap(words,3);words.addView(sub,lp(-1,-2));}
        outer.addView(words,weight());
        int tone=tint==TEAL?positive:tint==AMBER?(palette.isDark?AMBER:0xff935000):muted;
        TextView value=label(detail,fieldSize-1,tone,false);
        value.setMaxWidth(Math.max(u(100),Math.min(u(215),width/2-u(25))));
        outer.addView(value,lp(-2,-2));
        if (work!=null) {
            TextView arrow=label("›",fieldSize+5,muted,false);
            arrow.setGravity(Gravity.CENTER);
            outer.addView(arrow,lp(u(20),-2));
            action(outer,work);
            outer.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x253788ff),null,round(0xffffffff,10)));
        }
        add(outer);
        return value;
    }

    private TextView button(String title,boolean destructive,Runnable task) {
        int color=destructive?danger:0xffffffff, fill=destructive?card:accent;
        TextView button=label(title,16,color,!destructive);
        button.setGravity(Gravity.CENTER);
        button.setBackground(round(fill,14));
        button.setMinimumHeight(u(48));
        button.setPadding(u(8),u(8),u(8),u(8));
        button.setOnFocusChangeListener((v,on) -> {
            v.setBackground(round(on?0xfff5f6fa:fill,14));
            button.setTextColor(on?(destructive?0xffac2019:0xff111923):color);
        });
        action(button,task);
        gap(body,16);
        body.addView(button,lp(-1,-2));
        return button;
    }

    private View icon(int kind,int color,int size) {
        int id;
        switch (kind) {
            case HOME: id=MobileIcons.IC_LIBRARY;break;
            case SOURCES: id=MobileIcons.IC_SWITCH_SOURCE;break;
            case PAIR: id=MobileIcons.IC_CAST;break;
            case HISTORY: id=MobileIcons.IC_HISTORY;break;
            case DEVICES: id=MobileIcons.IC_TV_LINK;break;
            case MEDIA: id=MobileIcons.IC_CLIPBOARD;break;
            case CONFLICT: id=MobileIcons.IC_WARNING;break;
            case 9: id=MobileIcons.IC_REFRESH;break;
            case 10: id=MobileIcons.IC_STAR;break;
            default: id=MobileIcons.IC_CLOUD_SYNC;
        }
        return MobileIcons.view(a,id,size,color);
    }

    private View back() {
        FrameLayout touch=new FrameLayout(a);
        touch.setContentDescription("返回");
        FrameLayout plate=new FrameLayout(a);
        plate.setBackground(round(palette.bgSubtle,20));
        plate.addView(MobileIcons.view(a,MobileIcons.IC_BACK,19,ink),
                new FrameLayout.LayoutParams(u(19),u(19),Gravity.CENTER));
        touch.addView(plate,new FrameLayout.LayoutParams(u(36),u(36),Gravity.CENTER));
        touch.setOnClickListener(v -> onBackPressed());
        return touch;
    }

    private FrameLayout.LayoutParams backParams() {
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(u(48),u(48),Gravity.TOP|Gravity.LEFT);
        params.leftMargin=u(10);params.topMargin=u(4);return params;
    }

    private void render() {
        initTheme();
        targets.clear();
        first=null;
        countText=conflictText=sourceText=syncText=null;
        if (!signed) { login();return; }
        boolean tablet=width>=u(730) && a.windowHeight()>=u(410);
        shortTablet=tablet && a.windowHeight()<u(713);
        rowHeight=shortTablet?48:53;
        LinearLayout shell=horizontal();
        shell.setGravity(Gravity.TOP);
        shell.setBackgroundColor(bg);
        if (tablet) {
            LinearLayout rail=column();
            rail.setPadding(u(20),u(8),u(20),u(16));
            LinearLayout labelRow=horizontal();
            labelRow.addView(back(),lp(u(44),u(48)));
            labelRow.addView(label("网站设置",22,ink,true),weight());
            rail.addView(labelRow,lp(-1,u(52)));
            gap(rail,10);
            for (int k:new int[]{HOME,SOURCES,HISTORY,DEVICES,PAIR,MEDIA,CONFLICT}) {
                boolean sel=k==section || (section==CHOICE && k==CONFLICT) || (section==REVOKE && k==DEVICES);
                LinearLayout nav=horizontal();
                nav.setPadding(u(15),0,u(14),0);
                nav.setBackground(round(sel?palette.accentSoft:0,14));
                nav.addView(icon(k,sel?accent:muted,20),lp(u(23),u(23)));
                TextView caption=label(NAMES[k],15,sel?accent:ink,sel);
                caption.setPadding(u(13),0,0,0);
                nav.addView(caption,weight());
                nav.setOnClickListener(v -> go(k));
                rail.addView(nav,lp(-1,u(54)));
                gap(rail,5);
            }
            ScrollView left=new ScrollView(a);
            left.addView(rail);
            shell.addView(left,lp(Math.min(width*31/100,u(340)),-1));
            View rule=new View(a);
            rule.setBackgroundColor(lineColor);
            shell.addView(rule,lp(Math.max(1,u(.7f)),-1));
        }
        LinearLayout pane=column();
        int edge=u(tablet?32:16);
        pane.setPadding(edge,u(4),edge,0);
        LinearLayout header=horizontal();
        if (!tablet) {
            LinearLayout.LayoutParams params=lp(u(48),u(48));
            params.leftMargin=-u(6); params.rightMargin=u(6);
            header.addView(back(),params);
        }
        header.addView(label(NAMES[section],tablet?24:21,ink,true),weight());
        pane.addView(header,lp(-1,u(tablet?60:53)));
        scroll=new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        body=column();
        body.setPadding(0,u(section==HOME && !shortTablet?7:0),0,u(shortTablet?10:32));
        scroll.addView(body);
        pane.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        shell.addView(pane,new LinearLayout.LayoutParams(0,-1,1));
        content();
        setContentView(shell);
    }
}
