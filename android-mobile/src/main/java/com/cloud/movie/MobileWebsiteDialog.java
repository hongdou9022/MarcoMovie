package com.cloud.movie;

import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

/** Adapts website menus, confirmations and forms to the app's own bottom sheet. */
final class MobileWebsiteDialog {
    private final MainActivity a;
    private final MobileTheme.Palette palette;
    private final long generation;
    private final boolean privateMode;
    private final Context context;
    private String title, message;
    private View form;
    private String[] items;
    private int selected = -1;
    private boolean singleChoice;
    private DialogInterface.OnClickListener onItem;
    private DialogInterface.OnCancelListener onCancel;
    private DialogInterface.OnDismissListener onDismiss;
    private Button positive, neutral, negative;
    private MobileBottomSheet.SheetHandle handle;

    MobileWebsiteDialog(MainActivity activity) {
        a = activity;
        palette = MobileTheme.of(a);
        generation = CloudTvSession.get(a).generation();
        privateMode = a.privateMode;
        context =
                new ContextThemeWrapper(
                        a,
                        palette.isDark
                                ? android.R.style.Theme_Material
                                : android.R.style.Theme_Material_Light);
    }

    Context getContext() {
        return context;
    }

    MobileWebsiteDialog setTitle(String text) {
        title = text;
        return this;
    }

    MobileWebsiteDialog setMessage(String text) {
        message = text;
        return this;
    }

    MobileWebsiteDialog setView(View view) {
        form = view;
        return this;
    }

    MobileWebsiteDialog setItems(String[] labels, DialogInterface.OnClickListener listener) {
        items = labels;
        onItem = listener;
        return this;
    }

    MobileWebsiteDialog setSingleChoiceItems(
            String[] labels, int current, DialogInterface.OnClickListener listener) {
        singleChoice = true;
        selected = current;
        return setItems(labels, listener);
    }

    MobileWebsiteDialog setOnCancelListener(DialogInterface.OnCancelListener listener) {
        onCancel = listener;
        return this;
    }

    MobileWebsiteDialog setOnDismissListener(DialogInterface.OnDismissListener listener) {
        onDismiss = listener;
        return this;
    }

    MobileWebsiteDialog setPositiveButton(String label, DialogInterface.OnClickListener listener) {
        positive = action(label, DialogInterface.BUTTON_POSITIVE, listener);
        return this;
    }

    MobileWebsiteDialog setNeutralButton(String label, DialogInterface.OnClickListener listener) {
        neutral = action(label, DialogInterface.BUTTON_NEUTRAL, listener);
        return this;
    }

    MobileWebsiteDialog setNegativeButton(String label, DialogInterface.OnClickListener listener) {
        negative = action(label, DialogInterface.BUTTON_NEGATIVE, listener);
        return this;
    }

    Button getButton(int which) {
        if (which == DialogInterface.BUTTON_POSITIVE) return positive;
        if (which == DialogInterface.BUTTON_NEUTRAL) return neutral;
        return which == DialogInterface.BUTTON_NEGATIVE ? negative : null;
    }

    private boolean current() {
        return !a.isFinishing()
                && !a.isDestroyed()
                && !a.switchingPrivacy
                && a.privateMode == privateMode
                && CloudTvSession.get(a).generation() == generation;
    }

    boolean isShowing() {
        return handle != null && handle.isActive() && current();
    }

    void dismiss() {
        if (handle != null) handle.dismiss();
    }

    private void choose(int which, DialogInterface.OnClickListener listener, boolean close) {
        if (!isShowing()) {
            dismiss();
            return;
        }
        // Ordinary actions consume the sheet immediately. A single-choice picker stays
        // open until its owner accepts a valid source and calls dialog.dismiss().
        if (close) dismiss();
        if (listener != null) listener.onClick(handle.dialog(), which);
    }

    private Button action(String label, int which, DialogInterface.OnClickListener listener) {
        if (label == null || label.isEmpty()) return null;
        boolean primary = which == DialogInterface.BUTTON_POSITIVE;
        Button button =
                new Button(context) {
                    @Override
                    public void setEnabled(boolean enabled) {
                        super.setEnabled(enabled);
                        setAlpha(enabled ? 1f : 0.45f);
                    }
                };
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(15f);
        button.setTextColor(primary ? palette.accentOnFill : palette.textPrimary);
        button.setBackgroundTintList(null);
        button.setStateListAnimator(null);
        MobileBottomSheet.styleAction(a, button, primary ? palette.accent : 0);
        button.setOnClickListener(v -> choose(which, listener, true));
        return button;
    }

    private void styleForm(View view) {
        if (view instanceof EditText) {
            EditText input = (EditText) view;
            input.setTextColor(palette.textPrimary);
            input.setHintTextColor(palette.textSecondary);
            input.setBackgroundTintList(ColorStateList.valueOf(palette.accent));
        } else if (view instanceof Button) {
            Button button = (Button) view;
            button.setTextColor(palette.textPrimary);
            button.setBackgroundTintList(ColorStateList.valueOf(palette.bgSubtle));
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) styleForm(group.getChildAt(i));
        }
    }

    private void append(LinearLayout body, View view) {
        if (view == null) return;
        if (body.getChildCount() > 0) a.gap(body, 10);
        body.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    /** Website history and conflict lists can contain thousands of multiline entries.
     * ListView owns vertical scrolling here, including the optional action footer. */
    private ListView choices(LinearLayout footer) {
        ListView list = new ListView(context);
        list.setPadding(0, a.dp(2), 0, a.dp(4));
        list.setVerticalScrollBarEnabled(false);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setDivider(
                new InsetDrawable(new ColorDrawable(palette.hairline), a.dp(14), 0, a.dp(14), 0));
        list.setDividerHeight(MobileTheme.hairlinePx(a));
        list.setItemsCanFocus(true);
        if (footer.getChildCount() > 0) {
            footer.setPadding(0, a.dp(12), 0, 0);
            list.addFooterView(footer, null, false);
        }
        list.setAdapter(
                new BaseAdapter() {
                    @Override
                    public int getCount() {
                        return items.length;
                    }

                    @Override
                    public String getItem(int index) {
                        return items[index];
                    }

                    @Override
                    public long getItemId(int index) {
                        return index;
                    }

                    @Override
                    public int getViewTypeCount() {
                        return 2;
                    }

                    @Override
                    public int getItemViewType(int index) {
                        return index == selected ? 1 : 0;
                    }

                    @Override
                    public View getView(int index, View recycled, ViewGroup parent) {
                        LinearLayout row = (LinearLayout) recycled;
                        if (row == null) {
                            row =
                                    MobileBottomSheet.pickerRow(
                                            a, palette, getItem(index), index == selected, true);
                            row.setFocusable(true);
                        } else {
                            ((TextView) row.getChildAt(0)).setText(getItem(index));
                        }
                        row.setOnClickListener(v -> choose(index, onItem, !singleChoice));
                        return row;
                    }
                });
        if (selected >= 0 && selected < items.length) list.setSelection(selected);
        return list;
    }

    MobileWebsiteDialog show() {
        if (handle != null || !current()) return this;
        LinearLayout body = a.vertical();
        if (message != null && !message.isEmpty()) {
            TextView note = a.text(message, 14.5f, palette.textPrimary);
            note.setLineSpacing(a.dp(3), 1f);
            note.setPadding(a.dp(4), 0, a.dp(4), a.dp(6));
            append(body, note);
        }
        if (form != null) {
            styleForm(form);
            append(body, form);
        }
        append(body, positive);
        append(body, neutral);
        append(body, negative);
        View content = items == null ? body : choices(body);
        handle = MobileBottomSheet.showHandle(a, title, null, null, null, content, items == null);
        if (handle.dialog() == null) return this;
        // Back, drag, close and scrim cancel synchronously, before a pending result
        // can win the exit animation. Programmatic exits only notify onDismiss.
        if (onCancel != null)
            handle.setOnUserDismissInitiated(() -> onCancel.onCancel(handle.dialog()));
        if (onDismiss != null) handle.dialog().setOnDismissListener(onDismiss);
        return this;
    }
}
