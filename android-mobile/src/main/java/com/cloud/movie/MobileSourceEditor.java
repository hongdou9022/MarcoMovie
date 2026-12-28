package com.cloud.movie;

import android.content.Context;
import android.content.DialogInterface;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A draft has no effects until the user confirms the full replacement. */
final class MobileSourceEditor {
    interface Save {
        void submit(JSONObject op, Runnable saved, Runnable failed);
    }

    private final MainActivity activity;
    private final JSONObject source, origin;
    private final List<JSONObject> candidates;
    private final Save save;
    private final String title;

    MobileSourceEditor(
            MainActivity a,
            JSONObject source,
            JSONObject origin,
            List<JSONObject> candidates,
            Save save) {
        this.activity = a;
        this.source = source;
        this.origin = origin;
        this.candidates = candidates;
        this.save = save;
        this.title =
                label(origin)
                        + "\n"
                        + source.optString("lineId")
                        + " / "
                        + source.optString("vodId")
                        + " · "
                        + source.optString("editionId", "main")
                        + " · "
                        + MobileSourceRules.scopeLabel(source);
    }

    private static String label(JSONObject m) {
        String id = m.optString("mediaId");
        return m.optString("title")
                + (m.isNull("year") ? "" : " (" + m.optInt("year") + ")")
                + (m.isNull("season") ? " · 季号未知" : " · 第 " + m.optInt("season") + " 季")
                + " · "
                + id.substring(0, Math.min(8, id.length()));
    }

    private static String rows(JSONObject mapping, boolean segment) {
        JSONArray values =
                mapping == null ? null : mapping.optJSONArray(segment ? "segments" : "exceptions");
        StringBuilder text = new StringBuilder();
        for (int i = 0; values != null && i < values.length(); i++) {
            JSONObject entry = values.optJSONObject(i);
            if (i > 0) text.append('\n');
            text.append(entry.optString("from"))
                    .append(segment ? "-" : " ")
                    .append(entry.optString("to"));
            if (segment)
                text.append(' ')
                        .append(entry.optInt("season"))
                        .append(' ')
                        .append(entry.optInt("first"));
        }
        return text.toString();
    }

    private static String summary(JSONObject mapping) {
        String segments = rows(mapping, true), pairs = rows(mapping, false);
        String result = segments.isEmpty() ? "" : "\n总集区间 → 季、起始集\n" + segments;
        if (!pairs.isEmpty()) result += "\n原站集键 → 目标集键\n" + pairs;
        if (result.isEmpty()) return "\n按原集键匹配";
        String mode = mapping.optString("mode");
        return result
                + ("explicit".equals(mode) || "linear".equals(mode) ? "\n仅匹配列出的分集" : "\n其余按原集键匹配");
    }

    private LinearLayout column(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void note(LinearLayout root, String message) {
        TextView view = new TextView(root.getContext());
        view.setTextColor(MobileTheme.of(activity).textPrimary);
        view.setTextSize(15);
        view.setPadding(0, activity.dp(9), 0, activity.dp(4));
        view.setText(message);
        root.addView(view);
    }

    private EditText field(LinearLayout root, String hint, String initial, boolean multi) {
        EditText input = new EditText(root.getContext());
        input.setHint(hint);
        input.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | (multi ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(multi ? 4096 : 80)});
        input.setText(initial);
        root.addView(input);
        return input;
    }

    private Button button(LinearLayout root, String label) {
        Button button = new Button(root.getContext());
        button.setAllCaps(false);
        button.setText(label);
        root.addView(button);
        return button;
    }

    private interface Preview {
        void open(MobileWebsiteDialog dialog) throws JSONException;
    }

    private void edit(
            MobileWebsiteDialog dialog, LinearLayout form, String name, Preview onPreview) {
        dialog.setTitle(name)
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("核对", null)
                .show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(
                        v -> {
                            if (!dialog.isShowing()) return;
                            try {
                                onPreview.open(dialog);
                            } catch (IllegalArgumentException invalid) {
                                activity.toast(invalid.getMessage());
                            } catch (JSONException stale) {
                                activity.toast("来源资料不完整，请重新同步");
                            }
                        });
    }

    private void confirm(MobileWebsiteDialog draft, JSONObject operation, String changes) {
        new MobileWebsiteDialog(activity)
                .setTitle("核对来源变更")
                .setMessage(
                        title
                                + "\n\n现有规则"
                                + summary(source.optJSONObject("mapping"))
                                + "\n\n"
                                + changes
                                + "\n\n将替换所选范围的原规则。请确认版本、季号和分集一致。同步后各端生效，收藏与已存进度保留。")
                .setNegativeButton("返回修改", null)
                .setPositiveButton(
                        "确认保存",
                        (d, i) -> {
                            Button submit = draft.getButton(DialogInterface.BUTTON_POSITIVE);
                            if (!draft.isShowing() || !submit.isEnabled()) return;
                            submit.setEnabled(false);
                            save.submit(
                                    operation,
                                    draft::dismiss,
                                    () -> {
                                        if (draft.isShowing()) submit.setEnabled(true);
                                    });
                        })
                .show();
    }

    void map() {
        MobileWebsiteDialog builder = new MobileWebsiteDialog(activity);
        LinearLayout form = column(builder.getContext());
        JSONObject old = source.optJSONObject("mapping");
        JSONObject sc = source.optJSONObject("scope");
        String kind = sc == null ? "whole" : sc.optString("kind");
        note(form, title);
        boolean allowSegments =
                "whole".equals(kind) || "absolute".equals(kind) || "season".equals(kind);
        if (allowSegments) note(form, "连续区间（最多 8 行）\n每行填写总集起止、目标季、起始集。例中总集 13 对应第 2 季第 1 集。");
        EditText segments = allowSegments ? field(form, "13-24 2 1", rows(old, true), true) : null;
        note(form, "单集例外（最多 16 行）\n每行填写原站集键、目标集键，空格分隔。");
        String hint =
                "date".equals(kind)
                        ? "20261218-a s02-e008"
                        : "season".equals(kind) ? "s02-e005 s02-e006" : "25 s02-e013";
        EditText pairs = field(form, hint, rows(old, false), true);
        note(form, "填写规则后，仅列出的分集可续播。清空全部规则可恢复原集键匹配。");
        edit(
                builder,
                form,
                "编辑分集映射",
                dialog -> {
                    JSONObject op =
                            MobileSourceRules.map(
                                    source,
                                    origin,
                                    segments == null ? "" : segments.getText().toString(),
                                    pairs.getText().toString());
                    confirm(dialog, op, "新规则" + summary(op.getJSONObject("mapping")));
                });
    }

    void split() {
        if (candidates.isEmpty()) {
            activity.toast("没有可选的同版影片，请先同步其他季的收藏或历史");
            return;
        }
        JSONObject sc = source.optJSONObject("scope");
        String kind = sc == null ? "whole" : sc.optString("kind");
        if ("whole".equals(kind)) {
            String[] kinds = {"absolute", "season", "date"};
            new MobileWebsiteDialog(activity)
                    .setTitle("按原站标注拆分")
                    .setItems(
                            new String[] {"按总集号", "按明确季号", "按日期"},
                            (dialog, i) -> splitForm(kinds[i]))
                    .show();
        } else if ("season".equals(kind)) activity.toast("单季来源不能再按其他坐标拆分");
        else splitForm(kind);
    }

    private final class Part {
        JSONObject media;
        final LinearLayout row;
        final EditText range;

        Part(LinearLayout container, String hint, boolean first) {
            row = column(container.getContext());
            if (first) {
                media = origin;
                note(row, "保留原影片 · " + label(origin));
            } else {
                Button select = button(row, "选择已同步影片");
                select.setOnClickListener(
                        v -> {
                            String[] labels = new String[candidates.size()];
                            for (int i = 0; i < labels.length; i++)
                                labels[i] = label(candidates.get(i));
                            new MobileWebsiteDialog(activity)
                                    .setTitle("选择归属影片 · " + source.optString("editionId", "main"))
                                    .setItems(
                                            labels,
                                            (d, i) -> {
                                                media = candidates.get(i);
                                                select.setText(labels[i]);
                                            })
                                    .show();
                        });
            }
            range = field(row, hint, "", false);
            container.addView(row);
        }
    }

    private void splitForm(String kind) {
        MobileWebsiteDialog builder = new MobileWebsiteDialog(activity);
        LinearLayout form = column(builder.getContext());
        note(form, title);
        boolean absolute = "absolute".equals(kind), season = "season".equals(kind);
        note(
                form,
                absolute
                        ? "每段填写总集起止、目标季和起始集，例如 1-12 1 1 和 13-24 2 1。"
                        : season ? "每段填写原站明确标注的季号，如 1、2。仅匹配带季号的分集。" : "每段填写起止日期，包含首尾日期。");
        String hint = absolute ? "13-24 2 1" : season ? "2" : "20260101-20261231";
        LinearLayout container = column(form.getContext());
        form.addView(container);
        List<Part> parts = new ArrayList<>();
        parts.add(new Part(container, hint, true));
        parts.add(new Part(container, hint, false));
        Button add = button(form, "添加一段");
        Button remove = button(form, "移除末段");
        remove.setEnabled(false);
        add.setOnClickListener(
                v -> {
                    parts.add(new Part(container, hint, false));
                    add.setEnabled(parts.size() < 5);
                    remove.setEnabled(true);
                });
        remove.setOnClickListener(
                v -> {
                    container.removeView(parts.remove(parts.size() - 1).row);
                    remove.setEnabled(parts.size() > 2);
                    add.setEnabled(true);
                });
        note(form, "只填写已核实的 2–5 段。未覆盖的分集不自动关联。");
        edit(
                builder,
                form,
                "拆分来源范围",
                dialog -> {
                    JSONObject[] media = new JSONObject[parts.size()];
                    String[] ranges = new String[parts.size()];
                    for (int i = 0; i < parts.size(); i++) {
                        media[i] = parts.get(i).media;
                        ranges[i] = parts.get(i).range.getText().toString();
                    }
                    JSONObject op = MobileSourceRules.split(source, media, kind, ranges);
                    JSONArray changes = op.getJSONArray("parts");
                    StringBuilder text = new StringBuilder("拆分结果");
                    for (int i = 0; i < parts.size(); i++) {
                        JSONObject part = changes.getJSONObject(i);
                        text.append("\n\n")
                                .append(label(media[i]))
                                .append("\n")
                                .append(MobileSourceRules.scopeLabel(part))
                                .append(summary(part.getJSONObject("mapping")));
                    }
                    confirm(dialog, op, text.append("\n\n未列出的范围不会沿用进度。").toString());
                });
    }
}
