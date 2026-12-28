package com.pilipala.marcomovie;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native Mobile Day/Night & TV renderer for TVBox / OK / FongMi / CatVod JSON Action Dialog
 * schemas returned by Config Center spiders (JAR, JS, Python, T4):
 *
 * <ul>
 *   <li>{@code edit} / {@code input}: single input field + optional QR/preview image + optional
 *       {@code selectData} quick-fill chips.
 *   <li>{@code multiInput} / {@code multiInputX}: multi-field labeled form collecting {@code
 *       {id: value}} JSON submitted back to {@link SourceEngine#action(String)}.
 *   <li>{@code menu}: interactive list of {@code option: [{name, action}]} items that chain into
 *       follow-up actions.
 *   <li>{@code msg} / {@code help}: rich message / QR info sheet with copyable text.
 *   <li>{@code webview}: safe HTTP(S) browser launch / URL copy dialog.
 * </ul>
 *
 * <p>All parsing and payload assembly helpers ({@link #parseSpec(String)}, {@link
 * #isInteractiveSpec(String)}, {@link #parseSelectOptions(String)}, {@link
 * #buildSubmitPayload(Spec, Map)}) are pure Java with zero Android runtime dependencies for JVM
 * unit testing.
 */
final class ConfigActionDialog {
    static final String TYPE_EDIT = "edit";
    static final String TYPE_MULTI_INPUT = "multiInput";
    static final String TYPE_MENU = "menu";
    static final String TYPE_MSG = "msg";
    static final String TYPE_WEBVIEW = "webview";

    static final int BUTTON_NONE = 0;
    static final int BUTTON_OK_CANCEL = 1;
    static final int BUTTON_OK_ONLY = 2;
    static final int BUTTON_CANCEL_ONLY = 3;

    private static final int MAX_CHAIN_DEPTH = 6;

    private ConfigActionDialog() {}

    static final class SelectOption {
        final String label;
        final String value;

        SelectOption(String label, String value) {
            this.label = label == null ? "" : label;
            this.value = value == null ? "" : value;
        }
    }

    static final class InputField {
        final String id;
        final String name;
        final String tip;
        final String value;
        final String selectData;
        final int inputType;
        final boolean onlyQuickSelect;

        InputField(
                String id,
                String name,
                String tip,
                String value,
                String selectData,
                int inputType,
                boolean onlyQuickSelect) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.tip = tip == null ? "" : tip;
            this.value = value == null ? "" : value;
            this.selectData = selectData == null ? "" : selectData;
            this.inputType = inputType;
            this.onlyQuickSelect = onlyQuickSelect;
        }
    }

    static final class MenuOption {
        final String name;
        final String action;

        MenuOption(String name, String action) {
            this.name = name == null ? "" : name;
            this.action = action == null ? "" : action;
        }
    }

    static final class Spec {
        final String actionId;
        final String type;
        final String title;
        final String msg;
        final String tip;
        final String value;
        final String imageUrl;
        final int imageHeightDp;
        final String selectData;
        final String url;
        final int buttonMode;
        final boolean keep;
        final boolean onlyQuickSelect;
        final List<InputField> inputs;
        final List<MenuOption> options;
        final String rawJson;

        Spec(
                String actionId,
                String type,
                String title,
                String msg,
                String tip,
                String value,
                String imageUrl,
                int imageHeightDp,
                String selectData,
                String url,
                int buttonMode,
                boolean keep,
                boolean onlyQuickSelect,
                List<InputField> inputs,
                List<MenuOption> options,
                String rawJson) {
            this.actionId = actionId;
            this.type = type;
            this.title = title;
            this.msg = msg;
            this.tip = tip;
            this.value = value;
            this.imageUrl = imageUrl;
            this.imageHeightDp = imageHeightDp;
            this.selectData = selectData;
            this.url = url;
            this.buttonMode = buttonMode;
            this.keep = keep;
            this.onlyQuickSelect = onlyQuickSelect;
            this.inputs = Collections.unmodifiableList(inputs);
            this.options = Collections.unmodifiableList(options);
            this.rawJson = rawJson;
        }
    }

    /** Returns true if {@code raw} is a JSON interactive action dialog payload. */
    static boolean isInteractiveSpec(String raw) {
        return parseSpec(raw) != null;
    }

    /**
     * Returns true when a card's own {@code action} / {@code vod_id} embeds a prompt specification
     * that must be shown by the host BEFORE calling {@link SourceEngine#action(String)} (as opposed
     * to a simple key/value payload that should be sent directly to the spider).
     */
    static boolean isCardPromptSpec(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return false;
        try {
            JSONObject j = new JSONObject(trimmed);
            boolean hasUiDescriptor =
                    !optStr(j, "type").isEmpty()
                            || !optStr(j, "tip").isEmpty()
                            || !optStr(j, "title").isEmpty()
                            || !optStr(j, "imageUrl").isEmpty()
                            || !optStr(j, "img").isEmpty()
                            || j.optJSONArray("input") != null
                            || j.optJSONArray("option") != null
                            || j.optJSONArray("options") != null;
            return hasUiDescriptor && parseSpec(trimmed) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Parses a TVBox / OK / FongMi JSON action payload into a normalized {@link Spec}, or returns
     * {@code null} when {@code raw} is not an interactive action dialog (e.g. plain toast JSON
     * {@code {"msg":"ok"}} without {@code actionId}, CMS {@code {"list":[...]}} response, or plain
     * text).
     */
    static Spec parseSpec(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null;
        try {
            JSONObject j = new JSONObject(trimmed);
            // Never hijack standard CMS listing / player responses.
            if (j.has("list") || j.has("class")) return null;

            String actionId = optStr(j, "actionId");
            String rawType = optStr(j, "type").toLowerCase(Locale.ROOT);
            String title = optStr(j, "title");
            String msg = optStr(j, "msg");
            if (msg.isEmpty()) msg = optStr(j, "message");
            String tip = optStr(j, "tip");
            String value = optStr(j, "value");
            String imageUrl = optStr(j, "imageUrl");
            if (imageUrl.isEmpty()) imageUrl = optStr(j, "img");
            int imageHeightDp = j.optInt("imageHeight", 180);
            String selectData = optStr(j, "selectData");
            String url = optStr(j, "url");
            int buttonMode = j.optInt("button", BUTTON_OK_CANCEL);
            boolean keep = j.optBoolean("keep", false);
            boolean onlyQuick = j.optBoolean("onlyQuickSelect", false);

            List<InputField> inputs = parseInputs(j.optJSONArray("input"));
            List<MenuOption> options = parseMenuOptions(j.optJSONArray("option"));
            if (options.isEmpty()) {
                options = parseMenuOptions(j.optJSONArray("options"));
            }

            String normalizedType =
                    resolveNormalizedType(
                            actionId,
                            rawType,
                            title,
                            msg,
                            tip,
                            value,
                            imageUrl,
                            selectData,
                            url,
                            inputs,
                            options);
            if (normalizedType == null) return null;

            if (TYPE_EDIT.equals(normalizedType) && inputs.isEmpty()) {
                inputs =
                        Collections.singletonList(
                                new InputField(
                                        "value",
                                        "",
                                        tip,
                                        value,
                                        selectData,
                                        j.optInt("inputType", 0),
                                        onlyQuick));
            }
            return new Spec(
                    actionId,
                    normalizedType,
                    title,
                    msg,
                    tip,
                    value,
                    imageUrl,
                    Math.max(80, Math.min(320, imageHeightDp)),
                    selectData,
                    url,
                    buttonMode,
                    keep,
                    onlyQuick,
                    inputs,
                    options,
                    trimmed);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveNormalizedType(
            String actionId,
            String rawType,
            String title,
            String msg,
            String tip,
            String value,
            String imageUrl,
            String selectData,
            String url,
            List<InputField> inputs,
            List<MenuOption> options) {
        if ("menu".equals(rawType) || "select".equals(rawType) || !options.isEmpty()) {
            return !options.isEmpty() ? TYPE_MENU : null;
        }
        if ("multiinput".equals(rawType)
                || "multiinputx".equals(rawType)
                || "multi_input".equals(rawType)
                || (!inputs.isEmpty() && (!actionId.isEmpty() || !title.isEmpty()))) {
            return !inputs.isEmpty() ? TYPE_MULTI_INPUT : TYPE_EDIT;
        }
        if ("edit".equals(rawType) || "input".equals(rawType)) {
            return TYPE_EDIT;
        }
        if ("webview".equals(rawType) || "web".equals(rawType)) {
            return !url.isEmpty() ? TYPE_WEBVIEW : null;
        }
        if ("help".equals(rawType) || "msg".equals(rawType) || "image".equals(rawType)) {
            if (!actionId.isEmpty() || !title.isEmpty() || !imageUrl.isEmpty() || !msg.isEmpty()) {
                return TYPE_MSG;
            }
            return null;
        }
        // Implicit type when actionId is explicitly provided (standard TVBox/OK behavior)
        if (!actionId.isEmpty()) {
            if (!url.isEmpty() && tip.isEmpty() && value.isEmpty() && selectData.isEmpty()) {
                return TYPE_WEBVIEW;
            }
            if (!tip.isEmpty() || !value.isEmpty() || !selectData.isEmpty()) {
                return TYPE_EDIT;
            }
            if (!imageUrl.isEmpty() || !title.isEmpty() || !msg.isEmpty()) {
                return TYPE_MSG;
            }
        }
        return null;
    }

    private static List<InputField> parseInputs(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<InputField> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String id = optStr(item, "id");
            if (id.isEmpty()) id = "field_" + i;
            String name = optStr(item, "name");
            if (name.isEmpty()) name = optStr(item, "title");
            String tip = optStr(item, "tip");
            String value = optStr(item, "value");
            String selectData = optStr(item, "selectData");
            int inputType = item.optInt("inputType", 0);
            boolean onlyQuick = item.optBoolean("onlyQuickSelect", false);
            out.add(new InputField(id, name, tip, value, selectData, inputType, onlyQuick));
        }
        return out;
    }

    private static List<MenuOption> parseMenuOptions(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<MenuOption> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            Object rawItem = arr.opt(i);
            if (rawItem instanceof JSONObject) {
                JSONObject obj = (JSONObject) rawItem;
                String name = optStr(obj, "name");
                if (name.isEmpty()) name = optStr(obj, "title");
                Object actObj = obj.opt("action");
                String act =
                        actObj == null || actObj == JSONObject.NULL
                                ? ""
                                : (actObj instanceof JSONObject
                                        ? actObj.toString()
                                        : String.valueOf(actObj).trim());
                if (act.isEmpty()) act = optStr(obj, "value");
                if (!name.isEmpty() || !act.isEmpty()) {
                    out.add(new MenuOption(name.isEmpty() ? act : name, act));
                }
            } else if (rawItem instanceof String) {
                String s = ((String) rawItem).trim();
                if (!s.isEmpty()) {
                    out.add(new MenuOption(s, s));
                }
            }
        }
        return out;
    }

    /**
     * Parses TVBox {@code selectData} format: {@code "Label1:=Val1,Label2:=Val2"} or {@code
     * "Val1,Val2"}.
     */
    static List<SelectOption> parseSelectOptions(String selectData) {
        if (selectData == null || selectData.trim().isEmpty()) return Collections.emptyList();
        String[] parts = selectData.split(",");
        List<SelectOption> out = new ArrayList<>(parts.length);
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            int sep = p.indexOf(":=");
            if (sep >= 0) {
                String lbl = p.substring(0, sep).trim();
                String val = p.substring(sep + 2).trim();
                out.add(new SelectOption(lbl.isEmpty() ? val : lbl, val));
            } else {
                out.add(new SelectOption(p, p));
            }
        }
        return out;
    }

    /** Builds the JSON string submitted back to {@link SourceEngine#action(String)}. */
    static String buildSubmitPayload(Spec spec, Map<String, String> values) {
        try {
            JSONObject out = new JSONObject();
            if (spec != null && !spec.actionId.isEmpty()) {
                out.put("actionId", spec.actionId);
            }
            if (values != null) {
                for (Map.Entry<String, String> e : values.entrySet()) {
                    if (e.getKey() == null) continue;
                    out.put(e.getKey(), e.getValue() == null ? "" : e.getValue());
                }
            }
            return out.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    static boolean tryShowFromPayload(
            MainActivity a, Cms.Site site, String rawPayload, int chainDepth) {
        if (a == null || a.isFinishing() || chainDepth > MAX_CHAIN_DEPTH) return false;
        Spec spec = parseSpec(rawPayload);
        if (spec == null) return false;
        show(a, site, spec, chainDepth);
        return true;
    }

    private static void show(
            final MainActivity a, final Cms.Site site, final Spec spec, final int chainDepth) {
        if (a == null || a.isFinishing() || spec == null) return;
        if (TYPE_MENU.equals(spec.type)) {
            showMenuSpec(a, site, spec, chainDepth);
            return;
        }
        if (TYPE_WEBVIEW.equals(spec.type)) {
            showWebViewSpec(a, site, spec);
            return;
        }
        if (TYPE_MSG.equals(spec.type)) {
            showMsgSpec(a, site, spec, chainDepth);
            return;
        }
        showInputSpec(a, site, spec, chainDepth);
    }

    private static void showMenuSpec(
            final MainActivity a, final Cms.Site site, final Spec spec, final int chainDepth) {
        String title = !spec.title.isEmpty() ? spec.title : (site != null ? site.name : "配置选项");
        String[] labels = new String[spec.options.size()];
        for (int i = 0; i < spec.options.size(); i++) {
            labels[i] = spec.options.get(i).name;
        }
        if (!a.isTvDevice()) {
            MobileBottomSheet.showPicker(
                    a,
                    title,
                    spec.msg.isEmpty() ? null : spec.msg,
                    labels,
                    -1,
                    idx -> {
                        if (idx < 0 || idx >= spec.options.size()) return;
                        String chosenAction = spec.options.get(idx).action;
                        dispatchChainedAction(a, site, chosenAction, chainDepth + 1);
                    });
        } else {
            new AppDialog.Builder(a)
                    .setTitle(title)
                    .setItems(
                            labels,
                            (d, idx) -> {
                                if (idx < 0 || idx >= spec.options.size()) return;
                                String chosenAction = spec.options.get(idx).action;
                                dispatchChainedAction(a, site, chosenAction, chainDepth + 1);
                            })
                    .setNegativeButton("关闭", null)
                    .show();
        }
    }

    static void showInfoText(final MainActivity a, final String title, final String message) {
        if (a == null || a.isFinishing() || message == null || message.trim().isEmpty()) return;
        Spec infoSpec =
                new Spec(
                        "",
                        TYPE_MSG,
                        title == null ? "" : title,
                        message.trim(),
                        "",
                        "",
                        "",
                        180,
                        "",
                        "",
                        BUTTON_OK_ONLY,
                        false,
                        false,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        "");
        showMsgSpec(a, null, infoSpec, 0);
    }

    private static void showMsgSpec(
            final MainActivity a, final Cms.Site site, final Spec spec, final int chainDepth) {
        String title = !spec.title.isEmpty() ? spec.title : (site != null ? site.name : "提示信息");
        if (!a.isTvDevice()) {
            final MobileTheme.Palette p = MobileTheme.of(a);
            final MobileBottomSheet.SheetHandle[] handleRef = {null};
            LinearLayout content = a.vertical();
            if (!spec.imageUrl.isEmpty()) {
                addPreviewImage(a, content, spec.imageUrl, spec.imageHeightDp);
            }
            if (!spec.msg.isEmpty()) {
                TextView body = a.text(spec.msg, 14f, p.textPrimary);
                body.setLineSpacing(a.dp(3), 1f);
                body.setTextIsSelectable(true);
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
                bLp.bottomMargin = a.dp(14);
                content.addView(body, bLp);
            }

            LinearLayout footer = a.row();
            if (!spec.msg.isEmpty()) {
                TextView copyBtn = makeSheetButton(a, "复制内容", false);
                copyBtn.setOnClickListener(
                        v -> {
                            copyText(a, spec.msg);
                            a.toast("已复制到剪贴板");
                        });
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, a.dp(44), 1f);
                cLp.rightMargin = a.dp(8);
                footer.addView(copyBtn, cLp);
            }
            TextView okBtn = makeSheetButton(a, "确定", true);
            okBtn.setOnClickListener(
                    v -> {
                        if (handleRef[0] != null) handleRef[0].dismiss();
                        if (!spec.actionId.isEmpty()
                                && (spec.buttonMode == BUTTON_OK_CANCEL
                                        || spec.buttonMode == BUTTON_OK_ONLY)) {
                            dispatchChainedAction(
                                    a,
                                    site,
                                    buildSubmitPayload(spec, Collections.emptyMap()),
                                    chainDepth + 1);
                        }
                    });
            footer.addView(okBtn, new LinearLayout.LayoutParams(0, a.dp(44), 1f));
            content.addView(footer, new LinearLayout.LayoutParams(-1, -2));
            handleRef[0] = MobileBottomSheet.showHandle(a, title, null, null, null, content, true);
        } else {
            AppDialog.Builder b = new AppDialog.Builder(a).setTitle(title);
            if (!spec.msg.isEmpty()) b.setMessage(spec.msg);
            b.setPositiveButton("确定", null).show();
        }
    }

    private static void showWebViewSpec(
            final MainActivity a, final Cms.Site site, final Spec spec) {
        String title = !spec.title.isEmpty() ? spec.title : "外部配置页面";
        final String targetUrl = spec.url;
        if (!a.isTvDevice()) {
            final MobileTheme.Palette p = MobileTheme.of(a);
            final MobileBottomSheet.SheetHandle[] handleRef = {null};
            LinearLayout content = a.vertical();
            if (!spec.msg.isEmpty()) {
                TextView msgView = a.text(spec.msg, 13.5f, p.textSecondary);
                msgView.setLineSpacing(a.dp(2), 1f);
                LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
                mLp.bottomMargin = a.dp(10);
                content.addView(msgView, mLp);
            }
            TextView urlBox = a.text(targetUrl, 12.5f, p.textPrimary);
            urlBox.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
            urlBox.setBackground(MobileTheme.subtleBg(a, 12));
            urlBox.setTextIsSelectable(true);
            LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(-1, -2);
            uLp.bottomMargin = a.dp(14);
            content.addView(urlBox, uLp);

            LinearLayout footer = a.row();
            TextView copyBtn = makeSheetButton(a, "复制链接", false);
            copyBtn.setOnClickListener(
                    v -> {
                        copyText(a, targetUrl);
                        a.toast("已复制链接");
                    });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, a.dp(44), 1f);
            cLp.rightMargin = a.dp(8);
            footer.addView(copyBtn, cLp);

            TextView openBtn = makeSheetButton(a, "浏览器打开", true);
            openBtn.setOnClickListener(
                    v -> {
                        if (handleRef[0] != null) handleRef[0].dismiss();
                        openExternalUrl(a, targetUrl);
                    });
            footer.addView(openBtn, new LinearLayout.LayoutParams(0, a.dp(44), 1f));
            content.addView(footer, new LinearLayout.LayoutParams(-1, -2));
            handleRef[0] = MobileBottomSheet.showHandle(a, title, null, null, null, content, true);
        } else {
            new AppDialog.Builder(a)
                    .setTitle(title)
                    .setMessage(targetUrl)
                    .setPositiveButton("打开链接", (d, w) -> openExternalUrl(a, targetUrl))
                    .setNegativeButton("关闭", null)
                    .show();
        }
    }

    private static void showInputSpec(
            final MainActivity a, final Cms.Site site, final Spec spec, final int chainDepth) {
        final String title =
                !spec.title.isEmpty() ? spec.title : (site != null ? site.name : "配置参数");
        final Map<String, EditText> fieldEditors = new LinkedHashMap<>();

        if (!a.isTvDevice()) {
            final MobileTheme.Palette p = MobileTheme.of(a);
            final MobileBottomSheet.SheetHandle[] handleRef = {null};
            LinearLayout content = a.vertical();

            if (!spec.imageUrl.isEmpty()) {
                addPreviewImage(a, content, spec.imageUrl, spec.imageHeightDp);
            }
            if (!spec.msg.isEmpty()) {
                TextView msgView = a.text(spec.msg, 13.5f, p.textSecondary);
                msgView.setLineSpacing(a.dp(2.5f), 1f);
                LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
                mLp.bottomMargin = a.dp(12);
                content.addView(msgView, mLp);
            }

            for (int i = 0; i < spec.inputs.size(); i++) {
                final InputField field = spec.inputs.get(i);
                if (!field.name.isEmpty()) {
                    TextView lbl = a.text(field.name, 13f, p.textPrimary);
                    lbl.setTypeface(null, Typeface.BOLD);
                    LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-1, -2);
                    lLp.topMargin = i == 0 ? 0 : a.dp(10);
                    lLp.bottomMargin = a.dp(6);
                    content.addView(lbl, lLp);
                }

                final EditText ed = new EditText(a);
                ed.setHint(field.tip.isEmpty() ? "请输入…" : field.tip);
                ed.setText(field.value);
                ed.setSelection(ed.getText().length());
                ed.setTextColor(p.textPrimary);
                ed.setHintTextColor(p.textTertiary);
                ed.setTextSize(14f);
                ed.setBackground(MobileTheme.subtleBg(a, 12));
                ed.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
                ed.setMinHeight(a.dp(44));
                applyInputType(ed, field.inputType);
                if (field.onlyQuickSelect) {
                    ed.setFocusable(false);
                    ed.setClickable(true);
                }
                LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(-1, -2);
                eLp.bottomMargin = a.dp(6);
                content.addView(ed, eLp);
                fieldEditors.put(field.id, ed);

                List<SelectOption> quickOpts = parseSelectOptions(field.selectData);
                if (!quickOpts.isEmpty()) {
                    HorizontalScrollView hsv = new HorizontalScrollView(a);
                    hsv.setHorizontalScrollBarEnabled(false);
                    LinearLayout chipRow = a.row();
                    chipRow.setPadding(0, a.dp(2), 0, a.dp(6));
                    for (final SelectOption opt : quickOpts) {
                        TextView chip = a.text(opt.label, 12.5f, p.accent);
                        chip.setTypeface(null, Typeface.BOLD);
                        chip.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
                        chip.setBackground(MobileTheme.pillBg(a, true, 999));
                        chip.setOnClickListener(
                                v -> {
                                    ed.setText(opt.value);
                                    ed.setSelection(ed.getText().length());
                                });
                        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(-2, -2);
                        cLp.rightMargin = a.dp(8);
                        chipRow.addView(chip, cLp);
                    }
                    hsv.addView(chipRow, new FrameLayout.LayoutParams(-2, -2));
                    content.addView(hsv, new LinearLayout.LayoutParams(-1, -2));
                }
            }

            if (spec.buttonMode != BUTTON_NONE) {
                LinearLayout footer = a.row();
                boolean showCancel =
                        spec.buttonMode == BUTTON_OK_CANCEL
                                || spec.buttonMode == BUTTON_CANCEL_ONLY;
                boolean showOk =
                        spec.buttonMode == BUTTON_OK_CANCEL || spec.buttonMode == BUTTON_OK_ONLY;
                if (showCancel) {
                    TextView cancelBtn = makeSheetButton(a, "取消", false);
                    cancelBtn.setOnClickListener(
                            v -> {
                                if (handleRef[0] != null) handleRef[0].dismiss();
                            });
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, a.dp(44), 1f);
                    if (showOk) cLp.rightMargin = a.dp(8);
                    footer.addView(cancelBtn, cLp);
                }
                if (showOk) {
                    TextView okBtn = makeSheetButton(a, "确定", true);
                    okBtn.setOnClickListener(
                            v -> {
                                Map<String, String> collected = new LinkedHashMap<>();
                                for (Map.Entry<String, EditText> e : fieldEditors.entrySet()) {
                                    collected.put(
                                            e.getKey(),
                                            e.getValue().getText() == null
                                                    ? ""
                                                    : e.getValue().getText().toString().trim());
                                }
                                if (!spec.keep && handleRef[0] != null) handleRef[0].dismiss();
                                String payload = buildSubmitPayload(spec, collected);
                                dispatchChainedAction(a, site, payload, chainDepth + 1);
                            });
                    footer.addView(okBtn, new LinearLayout.LayoutParams(0, a.dp(44), 1f));
                }
                LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(-1, -2);
                fLp.topMargin = a.dp(12);
                content.addView(footer, fLp);
            }

            handleRef[0] = MobileBottomSheet.showHandle(a, title, null, null, null, content, true);
        } else {
            LinearLayout content = a.vertical();
            if (!spec.msg.isEmpty()) {
                TextView msgView = a.text(spec.msg, 13.5f, MainActivity.MUTED);
                LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
                mLp.bottomMargin = a.dp(8);
                content.addView(msgView, mLp);
            }
            for (InputField field : spec.inputs) {
                if (!field.name.isEmpty()) {
                    TextView lbl = a.text(field.name, 13f, MainActivity.WHITE);
                    content.addView(lbl, new LinearLayout.LayoutParams(-1, -2));
                }
                EditText ed = new EditText(a);
                ed.setHint(field.tip);
                ed.setText(field.value);
                ed.setTextColor(MainActivity.WHITE);
                ed.setHintTextColor(MainActivity.MUTED);
                applyInputType(ed, field.inputType);
                content.addView(ed, new LinearLayout.LayoutParams(-1, -2));
                fieldEditors.put(field.id, ed);
            }
            AppDialog.Builder b = new AppDialog.Builder(a).setTitle(title).setView(content);
            if (spec.buttonMode != BUTTON_OK_ONLY && spec.buttonMode != BUTTON_NONE) {
                b.setNegativeButton("取消", null);
            }
            if (spec.buttonMode != BUTTON_CANCEL_ONLY && spec.buttonMode != BUTTON_NONE) {
                b.setPositiveButton(
                        "确定",
                        (d, w) -> {
                            Map<String, String> collected = new LinkedHashMap<>();
                            for (Map.Entry<String, EditText> e : fieldEditors.entrySet()) {
                                collected.put(
                                        e.getKey(),
                                        e.getValue().getText() == null
                                                ? ""
                                                : e.getValue().getText().toString().trim());
                            }
                            dispatchChainedAction(
                                    a, site, buildSubmitPayload(spec, collected), chainDepth + 1);
                        });
            }
            b.show();
        }
    }

    private static void dispatchChainedAction(
            MainActivity a, Cms.Site site, String actionPayload, int nextDepth) {
        if (a == null || site == null || actionPayload == null || actionPayload.trim().isEmpty()) {
            return;
        }
        SourceController.sourceAction(a, site, actionPayload, false, nextDepth);
    }

    private static void addPreviewImage(
            MainActivity a, LinearLayout parent, String imageUrl, int heightDp) {
        FrameLayout box = new FrameLayout(a);
        box.setBackground(a.bg(Color.WHITE, 14));
        int pad = a.dp(10);
        box.setPadding(pad, pad, pad, pad);
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int px = a.dp(Math.max(120, Math.min(240, heightDp)));
        box.addView(iv, new FrameLayout.LayoutParams(px, px, Gravity.CENTER));
        a.poster(imageUrl, iv);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
        bLp.gravity = Gravity.CENTER_HORIZONTAL;
        bLp.bottomMargin = a.dp(12);
        parent.addView(box, bLp);
    }

    private static TextView makeSheetButton(MainActivity a, String label, boolean primary) {
        MobileTheme.Palette p = MobileTheme.of(a);
        TextView btn = a.text(label, 14f, primary ? p.accentOnFill : p.textPrimary);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setBackground(
                primary ? MobileTheme.accentPillBg(a, 999) : MobileTheme.subtleBg(a, 999));
        MobileMotion.bindPress(btn, 0.96f);
        return btn;
    }

    private static void applyInputType(EditText ed, int typeCode) {
        switch (typeCode) {
            case 1:
                ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                break;
            case 2:
                ed.setInputType(InputType.TYPE_CLASS_NUMBER);
                break;
            case 3:
                ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
                break;
            default:
                ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                ed.setMaxLines(4);
                break;
        }
    }

    private static void copyText(Context ctx, String text) {
        try {
            ClipboardManager cm =
                    (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("config", text));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void openExternalUrl(MainActivity a, String url) {
        if (url == null || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            a.toast("链接格式不支持打开");
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(intent);
        } catch (Throwable t) {
            copyText(a, url);
            a.toast("无法调用浏览器，已复制链接");
        }
    }

    private static String optStr(JSONObject j, String key) {
        if (j == null || !j.has(key) || j.isNull(key)) return "";
        Object val = j.opt(key);
        return val == null || val == JSONObject.NULL ? "" : String.valueOf(val).trim();
    }
}
