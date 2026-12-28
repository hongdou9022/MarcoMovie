package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Native TV D-pad friendly Group Management dialog allowing users to create custom search groups,
 * pick site lines from all configured subscriptions into each group, reorder/rename/delete groups,
 * set the active search group, or jump straight to the phone QR remote console.
 */
final class TvSearchGroupDialog {
    private static final String[] QUICK_PRESET_NAMES = {"主力4K", "高速秒播", "剧集精选", "国漫专线"};

    private TvSearchGroupDialog() {}

    private static List<Cms.Site> collectSelectableSites(MainActivity a) {
        List<Cms.Site> out = new ArrayList<>();
        if (a == null || a.config == null || a.config.sites == null) return out;
        for (Cms.Site site : SourcePreferences.prioritized(a, a.config.sites)) {
            if (site == null) continue;
            if (TvSourceCheck.eligible(a, site)) {
                out.add(site);
            }
        }
        return out;
    }

    private static void notifyChanged(MainActivity a, Runnable onChanged) {
        TvDetailHost.onSearchGroupsChanged(a);
        GlobalSearchScreen.onSearchGroupsChanged(a);
        SourcePicker.invalidatePickerCache();
        if (onChanged != null) onChanged.run();
    }

    static void show(final MainActivity a, final Runnable onChanged) {
        if (a == null || a.isFinishing()) return;
        final TvSearchGroupStore.State state = TvSearchGroupStore.load(a);
        final List<Cms.Site> allSites = collectSelectableSites(a);
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        labels.add("＋ 新建搜索分组（自选站点线路）");
        actions.add(() -> promptCreateGroup(a, onChanged));

        boolean isAllActive =
                state.activeScope == null
                        || state.activeScope.isEmpty()
                        || (!TvSearchGroupStore.isCustomGroupScope(state.activeScope)
                                && !GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(
                                        state.activeScope));
        labels.add((isAllActive ? "● " : "○ ") + "默认搜索全部站点（当前共 " + allSites.size() + " 条可搜索线路）");
        actions.add(
                () -> {
                    TvSearchGroupStore.setActiveScope(a, "");
                    a.toast("已切换为默认搜索全部站点");
                    notifyChanged(a, onChanged);
                    show(a, onChanged);
                });

        for (int i = 0; i < state.groups.size(); i++) {
            final TvSearchGroupStore.SearchGroup g = state.groups.get(i);
            final boolean active = g.scopeToken().equals(state.activeScope);
            int activeMembers = TvSearchGroupStore.countActiveMembers(allSites, g);
            int totalMembers = g.siteKeys.size();
            String prefix = active ? "● ★ " : "○ ★ ";
            String countInfo =
                    activeMembers == totalMembers
                            ? (activeMembers + " 条线路")
                            : ("可用 " + activeMembers + " / 共 " + totalMembers + " 条");
            labels.add(prefix + g.name + "（" + countInfo + "）");
            actions.add(() -> showGroupActions(a, g.id, onChanged));
        }

        if (!a.privateMode) {
            labels.add("📱 手机扫码配置分组与线路…");
            actions.add(
                    () ->
                            TvRemoteConfigDialog.show(
                                    a,
                                    "sites",
                                    () -> {
                                        notifyChanged(a, onChanged);
                                    }));
        }

        new AppDialog.Builder(a)
                .setTitle("搜索分组管理（已建 " + state.groups.size() + " 个）")
                .setItems(
                        labels.toArray(new String[0]),
                        (d, which) -> {
                            if (which >= 0 && which < actions.size()) {
                                actions.get(which).run();
                            }
                        })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void showGroupActions(
            final MainActivity a, final String groupId, final Runnable onChanged) {
        final TvSearchGroupStore.State state = TvSearchGroupStore.load(a);
        final TvSearchGroupStore.SearchGroup group = state.findById(groupId);
        if (group == null) {
            show(a, onChanged);
            return;
        }
        final List<Cms.Site> allSites = collectSelectableSites(a);
        int activeCount = TvSearchGroupStore.countActiveMembers(allSites, group);
        final boolean isActive = group.scopeToken().equals(state.activeScope);
        int idx = -1;
        for (int i = 0; i < state.groups.size(); i++) {
            if (group.id.equals(state.groups.get(i).id)) {
                idx = i;
                break;
            }
        }

        List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();

        labels.add(isActive ? "✓ 当前已作为搜索分组" : "🔍 设为当前搜索分组");
        actions.add(
                () -> {
                    TvSearchGroupStore.setActiveScope(a, group.scopeToken());
                    a.toast("搜索时将仅在分组「" + group.name + "」拉取资源");
                    notifyChanged(a, onChanged);
                    show(a, onChanged);
                });

        labels.add("☑ 勾选站点线路（当前可用 " + activeCount + " / 共 " + group.siteKeys.size() + " 条）");
        actions.add(() -> showMemberPicker(a, group.id, onChanged));

        labels.add("✎ 重命名分组");
        actions.add(() -> promptRenameGroup(a, group.id, group.name, onChanged));

        if (idx > 0) {
            labels.add("↑ 上移分组");
            actions.add(
                    () -> {
                        TvSearchGroupStore.moveGroup(a, group.id, -1);
                        notifyChanged(a, onChanged);
                        show(a, onChanged);
                    });
        }
        if (idx >= 0 && idx + 1 < state.groups.size()) {
            labels.add("↓ 下移分组");
            actions.add(
                    () -> {
                        TvSearchGroupStore.moveGroup(a, group.id, 1);
                        notifyChanged(a, onChanged);
                        show(a, onChanged);
                    });
        }

        labels.add("✕ 删除分组");
        actions.add(
                () ->
                        new AppDialog.Builder(a)
                                .setTitle("删除搜索分组")
                                .setMessage("确定删除分组「" + group.name + "」？（仅删除分组配置，不会删除已添加的片源）")
                                .setPositiveButton(
                                        "删除",
                                        (d2, w2) -> {
                                            TvSearchGroupStore.deleteGroup(a, group.id);
                                            a.toast("已删除分组「" + group.name + "」");
                                            notifyChanged(a, onChanged);
                                            show(a, onChanged);
                                        })
                                .setNegativeButton(
                                        "取消", (d2, w2) -> showGroupActions(a, group.id, onChanged))
                                .show());

        new AppDialog.Builder(a)
                .setTitle("分组：" + group.name)
                .setItems(
                        labels.toArray(new String[0]),
                        (d, which) -> {
                            if (which >= 0 && which < actions.size()) {
                                actions.get(which).run();
                            }
                        })
                .setNegativeButton("返回", (d, w) -> show(a, onChanged))
                .show();
    }

    private static void promptCreateGroup(final MainActivity a, final Runnable onChanged) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(a.dp(6), a.dp(4), a.dp(6), a.dp(4));

        TextView tip = new TextView(a);
        tip.setText("输入分组名称后，下一步即可勾选要加入该分组的站点线路：");
        tip.setTextColor(0xccffffff);
        tip.setTextSize(13f);
        wrap.addView(tip);

        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setHint("例如：主力4K、高速秒播、国漫专线");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0x88ffffff);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2);
        ip.topMargin = a.dp(10);
        wrap.addView(input, ip);

        LinearLayout presetRow = new LinearLayout(a);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prp = new LinearLayout.LayoutParams(-1, -2);
        prp.topMargin = a.dp(10);
        for (final String preset : QUICK_PRESET_NAMES) {
            Button btn =
                    a.button(
                            preset,
                            "group-preset-" + preset,
                            () -> {
                                input.setText(preset);
                                input.setSelection(preset.length());
                            });
            btn.setTextSize(12f);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, -2, 1f);
            bp.rightMargin = a.dp(6);
            presetRow.addView(btn, bp);
        }
        wrap.addView(presetRow, prp);

        new AppDialog.Builder(a)
                .setTitle("新建搜索分组")
                .setView(wrap)
                .setPositiveButton(
                        "下一步：勾选线路",
                        (d, w) -> {
                            String name =
                                    TvSearchGroupStore.sanitizeName(
                                            input.getText() == null
                                                    ? ""
                                                    : input.getText().toString());
                            if (name.isEmpty()) {
                                a.toast("分组名称不能为空");
                                promptCreateGroup(a, onChanged);
                                return;
                            }
                            TvSearchGroupStore.SearchGroup created =
                                    TvSearchGroupStore.createGroup(
                                            a, name, Collections.<String>emptyList());
                            if (created == null) {
                                a.toast("分组名称重复或已达上限（最多 32 个）");
                                promptCreateGroup(a, onChanged);
                                return;
                            }
                            notifyChanged(a, onChanged);
                            showMemberPicker(a, created.id, onChanged);
                        })
                .setNegativeButton("取消", (d, w) -> show(a, onChanged))
                .show();
    }

    private static void promptRenameGroup(
            final MainActivity a,
            final String groupId,
            final String currentName,
            final Runnable onChanged) {
        final EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setText(currentName == null ? "" : currentName);
        input.setSelection(input.getText().length());
        input.setTextColor(Color.WHITE);
        input.setHint("输入新的分组名称");
        input.setHintTextColor(0x88ffffff);

        new AppDialog.Builder(a)
                .setTitle("重命名分组")
                .setView(input)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            String next =
                                    TvSearchGroupStore.sanitizeName(
                                            input.getText() == null
                                                    ? ""
                                                    : input.getText().toString());
                            if (next.isEmpty()) {
                                a.toast("分组名称不能为空");
                                return;
                            }
                            if (!TvSearchGroupStore.renameGroup(a, groupId, next)) {
                                a.toast("重命名失败，可能存在同名分组");
                                return;
                            }
                            a.toast("已重命名为「" + next + "」");
                            notifyChanged(a, onChanged);
                            show(a, onChanged);
                        })
                .setNegativeButton("取消", (d, w) -> showGroupActions(a, groupId, onChanged))
                .show();
    }

    static void showMemberPicker(
            final MainActivity a, final String groupId, final Runnable onChanged) {
        final TvSearchGroupStore.State state = TvSearchGroupStore.load(a);
        final TvSearchGroupStore.SearchGroup group = state.findById(groupId);
        if (group == null) {
            show(a, onChanged);
            return;
        }
        final List<Cms.Site> allSites = collectSelectableSites(a);
        if (allSites.isEmpty()) {
            a.toast("暂无可勾选的可搜索站点线路，请先添加并启用片源");
            show(a, onChanged);
            return;
        }

        // Preserve any stored keys belonging to currently disabled subscriptions while letting
        // the user toggle every currently available searchable site cleanly.
        final Set<String> availableKeys = new LinkedHashSet<>();
        for (Cms.Site s : allSites) {
            if (s != null && s.key != null) availableKeys.add(s.key.trim());
        }
        final Set<String> selectedKeys = new LinkedHashSet<>(group.siteKeys);
        // Normalize any raw-prefix fallback matches to current stable keys so checkboxes reflect
        // actual active group members accurately.
        for (Cms.Site matched : TvSearchGroupStore.filterSitesForCustomGroup(allSites, group)) {
            if (matched != null && matched.key != null && !matched.key.trim().isEmpty()) {
                selectedKeys.add(matched.key.trim());
            }
        }

        final List<String> subGroups = new ArrayList<>();
        subGroups.add("");
        for (Cms.Site s : allSites) {
            String sg = SourcePicker.siteGroup(s);
            if (!subGroups.contains(sg)) subGroups.add(sg);
        }
        final String[] activeSubFilter = {""};

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);

        final TextView summary = new TextView(a);
        summary.setTextColor(0xff93c5fd);
        summary.setTextSize(13f);
        summary.setTypeface(null, Typeface.BOLD);
        root.addView(summary);

        LinearLayout actionRow = new LinearLayout(a);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arp = new LinearLayout.LayoutParams(-1, -2);
        arp.topMargin = a.dp(8);
        arp.bottomMargin = a.dp(8);

        final ScrollView scroll = new ScrollView(a);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, a.dp(340));
        final LinearLayout listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox, new LinearLayout.LayoutParams(-1, -2));

        final Runnable[] renderListRef = new Runnable[1];
        final Button filterBtn =
                a.button(
                        "来源筛选：全部",
                        "group-member-filter",
                        () -> {
                            String[] filterLabels = new String[subGroups.size()];
                            for (int i = 0; i < subGroups.size(); i++) {
                                String sg = subGroups.get(i);
                                filterLabels[i] =
                                        (sg.equals(activeSubFilter[0]) ? "● " : "")
                                                + (sg.isEmpty() ? "全部来源" : sg);
                            }
                            new AppDialog.Builder(a)
                                    .setTitle("按订阅/来源分组筛选线路")
                                    .setItems(
                                            filterLabels,
                                            (d, which) -> {
                                                if (which >= 0 && which < subGroups.size()) {
                                                    activeSubFilter[0] = subGroups.get(which);
                                                    if (renderListRef[0] != null) {
                                                        renderListRef[0].run();
                                                    }
                                                }
                                            })
                                    .setNegativeButton("取消", null)
                                    .show();
                        });
        Button selectVisibleBtn =
                a.button(
                        "全选当前",
                        "group-member-select-all",
                        () -> {
                            for (Cms.Site s : allSites) {
                                if (activeSubFilter[0].isEmpty()
                                        || activeSubFilter[0].equals(SourcePicker.siteGroup(s))) {
                                    selectedKeys.add(s.key.trim());
                                }
                            }
                            if (renderListRef[0] != null) renderListRef[0].run();
                        });
        Button clearVisibleBtn =
                a.button(
                        "清空当前",
                        "group-member-clear",
                        () -> {
                            for (Cms.Site s : allSites) {
                                if (activeSubFilter[0].isEmpty()
                                        || activeSubFilter[0].equals(SourcePicker.siteGroup(s))) {
                                    selectedKeys.remove(s.key.trim());
                                    if (s.siteId() != null) selectedKeys.remove(s.siteId().trim());
                                }
                            }
                            if (renderListRef[0] != null) renderListRef[0].run();
                        });

        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, -2, 1.4f);
        fp.rightMargin = a.dp(6);
        actionRow.addView(filterBtn, fp);
        LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        bp1.rightMargin = a.dp(6);
        actionRow.addView(selectVisibleBtn, bp1);
        actionRow.addView(clearVisibleBtn, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(actionRow, arp);
        root.addView(scroll, sp);

        renderListRef[0] =
                () -> {
                    listBox.removeAllViews();
                    filterBtn.setText(
                            activeSubFilter[0].isEmpty()
                                    ? "来源筛选：全部"
                                    : ("来源：" + activeSubFilter[0]));
                    int activeSelected = 0;
                    for (Cms.Site s : allSites) {
                        if (selectedKeys.contains(s.key.trim())) activeSelected++;
                    }
                    summary.setText(
                            "已勾选 "
                                    + activeSelected
                                    + " / "
                                    + allSites.size()
                                    + " 条可搜索线路（上下方向键移动，确定键勾选）");
                    for (final Cms.Site s : allSites) {
                        String sg = SourcePicker.siteGroup(s);
                        if (!activeSubFilter[0].isEmpty() && !activeSubFilter[0].equals(sg)) {
                            continue;
                        }
                        final String key = s.key == null ? "" : s.key.trim();
                        final CheckBox cb = new CheckBox(a);
                        String title =
                                (s.name != null && !s.name.trim().isEmpty() ? s.name.trim() : key)
                                        + "  ["
                                        + sg
                                        + "]";
                        cb.setText(title);
                        cb.setTextColor(Color.WHITE);
                        cb.setTextSize(14f);
                        cb.setMaxLines(1);
                        cb.setEllipsize(TextUtils.TruncateAt.END);
                        cb.setChecked(selectedKeys.contains(key));
                        cb.setFocusable(true);
                        cb.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(8));
                        cb.setOnCheckedChangeListener(
                                (buttonView, isChecked) -> {
                                    if (isChecked) {
                                        selectedKeys.add(key);
                                    } else {
                                        selectedKeys.remove(key);
                                        if (s.siteId() != null) {
                                            selectedKeys.remove(s.siteId().trim());
                                        }
                                    }
                                    int cnt = 0;
                                    for (Cms.Site item : allSites) {
                                        if (selectedKeys.contains(item.key.trim())) cnt++;
                                    }
                                    summary.setText(
                                            "已勾选 "
                                                    + cnt
                                                    + " / "
                                                    + allSites.size()
                                                    + " 条可搜索线路（上下方向键移动，确定键勾选）");
                                });
                        listBox.addView(cb, new LinearLayout.LayoutParams(-1, -2));
                    }
                };
        renderListRef[0].run();

        new AppDialog.Builder(a)
                .setTitle("勾选分组线路 · " + group.name)
                .setView(root)
                .setPositiveButton(
                        "保存并启用搜索",
                        (d, w) -> {
                            TvSearchGroupStore.setGroupMembers(a, group.id, selectedKeys);
                            TvSearchGroupStore.setActiveScope(a, group.scopeToken());
                            int cnt = 0;
                            for (Cms.Site s : allSites) {
                                if (selectedKeys.contains(s.key.trim())) cnt++;
                            }
                            a.toast("已保存分组「" + group.name + "」（" + cnt + " 条线路），搜索将优先使用本分组");
                            notifyChanged(a, onChanged);
                        })
                .setNeutralButton(
                        "仅保存成员",
                        (d, w) -> {
                            TvSearchGroupStore.setGroupMembers(a, group.id, selectedKeys);
                            a.toast("已保存分组「" + group.name + "」成员");
                            notifyChanged(a, onChanged);
                            show(a, onChanged);
                        })
                .setNegativeButton("取消", (d, w) -> show(a, onChanged))
                .show();
    }
}
