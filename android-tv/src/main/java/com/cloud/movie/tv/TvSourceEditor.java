package com.cloud.movie.tv;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** TV remote workflow. Only the final confirmation creates a pending edit. */
final class TvSourceEditor {
    interface Save {
        void submit(JSONObject operation) throws Exception;
    }

    private interface Choice {
        void choose(int i) throws Exception;
    }

    private interface Input {
        void accept(String[] fields) throws Exception;
    }

    private final MainActivity a;
    private final JSONObject source, original, scope;
    private final long observed;
    private final List<JSONObject> options;
    private final Save save;
    private final String title;
    private final JSONArray parts = new JSONArray();
    private final List<String> partNames = new ArrayList<>();
    private String coordinate;
    private JSONObject draft;

    TvSourceEditor(
            MainActivity a,
            JSONObject source,
            JSONObject original,
            long observed,
            List<JSONObject> options,
            Save save)
            throws JSONException {
        this.a = a;
        this.source = source;
        this.original = original;
        this.observed = observed;
        this.options = options;
        this.save = save;
        scope = TvSourceEdit.scope(source);
        title = sourceName(source, original);
        JSONObject current = source.optJSONObject("mapping");
        draft = current == null ? empty() : new JSONObject(current.toString());
    }

    private static JSONObject empty() throws JSONException {
        return TvSourceEdit.mapping("identity", new JSONArray(), new JSONArray());
    }

    private static String name(JSONObject m) {
        String key = m.optString("mediaId");
        return m.optString("title")
                + (m.isNull("year") ? "" : " · " + m.optString("year"))
                + (m.optInt("season") > 0 ? " · 第" + m.optInt("season") + "季" : "")
                + " · "
                + key.substring(0, Math.min(8, key.length()));
    }

    static String sourceName(JSONObject source, JSONObject m) {
        String ed = source.optString("editionId", "main");
        return name(m)
                + " · "
                + ("main".equals(ed) ? "主版" : ed)
                + " · "
                + source.optString("lineId")
                + " / "
                + source.optString("vodId")
                + " · "
                + range(source.optJSONObject("scope"))
                + ("disputed".equals(source.optString("status")) ? "（待核实）" : "");
    }

    private static String range(JSONObject s) {
        if (s == null || "whole".equals(s.optString("kind"))) return "全部";
        if ("season".equals(s.optString("kind"))) return "原站第" + s.optInt("season") + "季";
        return ("absolute".equals(s.optString("kind")) ? "总集 " : "日期 ")
                + s.optString("from")
                + "～"
                + s.optString("to");
    }

    private static String segment(JSONObject s) {
        return "总集 "
                + s.optInt("from")
                + "～"
                + s.optInt("to")
                + " → 第"
                + s.optInt("season")
                + "季第"
                + s.optInt("first")
                + "集起";
    }

    private void error(Exception e) {
        a.toast(e instanceof IllegalArgumentException ? e.getMessage() : "账号或来源已变化，请重新选择");
    }

    private void choices(String heading, String[] labels, Choice listener, Runnable back) {
        new TvWebsiteDialog(a)
                .setTitle(heading)
                .setItems(
                        labels,
                        (d, i) -> {
                            try {
                                listener.choose(i);
                            } catch (Exception e) {
                                error(e);
                            }
                        })
                .setOnCancelListener(
                        d -> {
                            if (back != null) back.run();
                        })
                .show();
    }

    private void fields(
            String heading, String[] labels, boolean numeric, Runnable back, Input listener) {
        ScrollView scroll = new ScrollView(a);
        LinearLayout form = a.vertical();
        int pad = a.dp(16);
        form.setPadding(pad, 0, pad, 0);
        scroll.addView(form);
        EditText[] fields = new EditText[labels.length];
        for (int i = 0; i < labels.length; i++) {
            TextView label = new TextView(a);
            label.setText(labels[i]);
            form.addView(label);
            EditText input = new EditText(a);
            input.setSingleLine(true);
            input.setInputType(
                    numeric
                            ? InputType.TYPE_CLASS_NUMBER
                            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(numeric ? 9 : 65)});
            fields[i] = input;
            form.addView(input);
        }
        AlertDialog dialog =
                new TvWebsiteDialog(a)
                        .setTitle(heading)
                        .setView(scroll)
                        .setPositiveButton("加入草稿", null)
                        .setNegativeButton("返回", (d, w) -> back.run())
                        .setOnCancelListener(d -> back.run())
                        .show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(
                        v -> {
                            try {
                                String[] values = new String[fields.length];
                                for (int i = 0; i < values.length; i++)
                                    values[i] = fields[i].getText().toString().trim();
                                listener.accept(values);
                                dialog.dismiss();
                            } catch (Exception e) {
                                error(e);
                            }
                        });
        fields[0].requestFocus();
    }

    private void confirm(JSONObject operation, String preview, Runnable back) {
        new TvWebsiteDialog(a)
                .setTitle("核实同一版本与分集")
                .setMessage(
                        title
                                + "\n\n"
                                + preview
                                + "\n\n保存后将替换原规则，保留已有收藏、历史和进度。同步成功后生效。"
                                + ("source.split".equals(operation.optString("type"))
                                        ? "未列出的范围不再关联，历史来源指针将清空。"
                                        : ""))
                .setNegativeButton("返回修改", (d, w) -> back.run())
                .setOnCancelListener(d -> back.run())
                .setPositiveButton(
                        "确认保存",
                        (d, w) -> {
                            try {
                                save.submit(operation);
                            } catch (Exception e) {
                                error(e);
                            }
                        })
                .show();
    }

    private String[] segmentFields() {
        String type = "season".equals(scope.optString("kind")) ? "原站季内集号" : "原站总集号";
        return new String[] {type + " · 首集", type + " · 末集", "对应第几季", "该季起始集号"};
    }

    private static JSONObject linear(String[] values) throws JSONException {
        return TvSourceEdit.linear(
                TvSourceEdit.number(values[0]),
                TvSourceEdit.number(values[1]),
                TvSourceEdit.number(values[2]),
                TvSourceEdit.number(values[3]));
    }

    private void add(JSONObject entry, boolean segment) throws JSONException {
        JSONObject next = new JSONObject(draft.toString());
        next.getJSONArray(segment ? "segments" : "exceptions").put(entry);
        next.put("mode", next.getJSONArray("segments").length() == 0 ? "explicit" : "linear");
        TvSourceEdit.map(source, original, observed, next);
        draft = next;
        editMapping();
    }

    void editMapping() {
        try {
            boolean numbers = scope.optString("kind").matches("absolute|whole|season");
            JSONArray segments = draft.getJSONArray("segments"),
                    exceptions = draft.getJSONArray("exceptions");
            List<String> entries = new ArrayList<>();
            for (int i = 0; i < segments.length(); i++)
                entries.add(segment(segments.getJSONObject(i)));
            for (int i = 0; i < exceptions.length(); i++) {
                JSONObject e = exceptions.getJSONObject(i);
                entries.add(e.getString("from") + " → " + e.getString("to"));
            }
            List<String> labels = new ArrayList<>();
            if (numbers) labels.add("添加连续区间");
            labels.add("指定单集例外");
            labels.add("预览并保存");
            labels.add("清空草稿，按原集键匹配");
            for (String entry : entries) labels.add("移除此条 · " + entry);
            choices(
                    "分集映射 · " + range(scope),
                    labels.toArray(new String[0]),
                    i -> {
                        if (numbers && i == 0) {
                            fields(
                                    "连续区间 · 仅填写已核实的集号",
                                    segmentFields(),
                                    true,
                                    this::editMapping,
                                    v ->
                                            add(
                                                    linear(v)
                                                            .getJSONArray("segments")
                                                            .getJSONObject(0),
                                                    true));
                            return;
                        }
                        int action = i - (numbers ? 1 : 0);
                        if (action == 0) {
                            String kind = scope.optString("kind");
                            String hint =
                                    "date".equals(kind)
                                            ? "20261218-a"
                                            : "season".equals(kind) ? "s02-e005" : "17";
                            fields(
                                    "指定单集 · 原站集键不可重复",
                                    new String[] {
                                        "原站集键，例如 " + hint, "目标集键，例如 s02-e005 或 d20261218-a"
                                    },
                                    false,
                                    this::editMapping,
                                    v ->
                                            add(
                                                    new JSONObject()
                                                            .put("from", v[0])
                                                            .put("to", v[1]),
                                                    false));
                        } else if (action == 1) {
                            String mode = draft.optString("mode");
                            StringBuilder preview =
                                    new StringBuilder(
                                            mode.matches("explicit|linear")
                                                    ? "仅匹配下列分集，未列出部分不继承进度"
                                                    : "除下列规则外，按原集键匹配");
                            for (String entry : entries) preview.append('\n').append(entry);
                            confirm(
                                    TvSourceEdit.map(source, original, observed, draft),
                                    preview.toString(),
                                    this::editMapping);
                        } else {
                            if (action == 2) draft = empty();
                            else {
                                int index = action - 3;
                                if (index < segments.length()) segments.remove(index);
                                else exceptions.remove(index - segments.length());
                                draft.put(
                                        "mode",
                                        segments.length() > 0
                                                ? "linear"
                                                : exceptions.length() > 0
                                                        ? "explicit"
                                                        : "identity");
                            }
                            editMapping();
                        }
                    },
                    null);
        } catch (Exception e) {
            error(e);
        }
    }

    void split() {
        if (options.isEmpty()) {
            a.toast("没有可用的同版目标。请先同步另一部已收藏或观看的影片");
            return;
        }
        coordinate = scope.optString("kind");
        if ("season".equals(coordinate)) {
            a.toast("单季范围无法再拆分，请编辑分集映射");
            return;
        }
        if ("whole".equals(coordinate)) {
            choices(
                    "选择原站标注方式",
                    new String[] {"总集号", "明确季号", "播出日期"},
                    i -> {
                        coordinate = new String[] {"absolute", "season", "date"}[i];
                        splitMenu();
                    },
                    null);
        } else splitMenu();
    }

    private void splitMenu() {
        List<String> labels = new ArrayList<>();
        boolean more = parts.length() < 5;
        if (more) labels.add(parts.length() == 0 ? "填写原影片保留的范围" : "选择同版影片并添加范围");
        if (parts.length() >= 2) labels.add("预览并保存");
        for (String part : partNames) labels.add("移除此段 · " + part);
        choices(
                "拆分来源 · 已选 " + parts.length() + " 段，需 2～5 段",
                labels.toArray(new String[0]),
                i -> {
                    if (more && i == 0) {
                        if (parts.length() == 0) addPart(original);
                        else pickTarget(0);
                    } else if (parts.length() >= 2 && i == (more ? 1 : 0)) {
                        StringBuilder preview = new StringBuilder();
                        for (String part : partNames) preview.append(part).append('\n');
                        confirm(
                                TvSourceEdit.split(source, observed, parts),
                                preview.toString(),
                                this::splitMenu);
                    } else {
                        int index = i - (more ? 1 : 0) - (parts.length() >= 2 ? 1 : 0);
                        if (index == 0 && parts.length() > 1) a.toast("必须保留原影片，请先移除其他范围");
                        else {
                            parts.remove(index);
                            partNames.remove(index);
                        }
                        splitMenu();
                    }
                },
                null);
    }

    private void pickTarget(int start) {
        int end = Math.min(options.size(), start + 25);
        List<String> labels = new ArrayList<>();
        for (int i = start; i < end; i++) labels.add(name(options.get(i)));
        if (end < options.size()) labels.add("下一页");
        if (start > 0) labels.add("上一页");
        choices(
                "选取同一版本的已有影片",
                labels.toArray(new String[0]),
                i -> {
                    if (i < end - start) addPart(options.get(start + i));
                    else if (end < options.size() && i == end - start) pickTarget(end);
                    else pickTarget(start - 25);
                },
                this::splitMenu);
    }

    private void addPart(JSONObject media) {
        String[] labels =
                "absolute".equals(coordinate)
                        ? segmentFields()
                        : "season".equals(coordinate)
                                ? new String[] {"原站明确标注的季号"}
                                : new String[] {"开始日期 · 年月日 8 位", "结束日期 · 年月日 8 位"};
        fields(
                name(media),
                labels,
                true,
                this::splitMenu,
                values -> {
                    JSONObject s = new JSONObject().put("kind", coordinate), mapping = empty();
                    if ("absolute".equals(coordinate)) {
                        s =
                                TvSourceEdit.absolute(
                                        TvSourceEdit.number(values[0]),
                                        TvSourceEdit.number(values[1]));
                        mapping = linear(values);
                    } else if ("season".equals(coordinate))
                        s.put("season", TvSourceEdit.number(values[0]));
                    else {
                        s.put("from", values[0]).put("to", values[1]);
                        mapping.put("mode", "date");
                    }
                    JSONObject part = TvSourceEdit.part(media, s, mapping);
                    if (parts.length() > 0)
                        TvSourceEdit.split(
                                source, observed, new JSONArray(parts.toString()).put(part));
                    String description =
                            "absolute".equals(coordinate)
                                    ? segment(mapping.getJSONArray("segments").getJSONObject(0))
                                    : range(s);
                    parts.put(part);
                    partNames.add(name(media) + " · " + description);
                    splitMenu();
                });
    }
}
