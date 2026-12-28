package com.pilipala.marcomovie;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.InputFilter;
import android.text.TextUtils;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Random;

/**
 * Apple-style airy editorial welcome area & built-in Punk Little Monster avatar studio for the
 * Android Mobile {@code 我的} page.
 *
 * <p>Renders directly on the page canvas without any boxed card chrome: bold display greeting +
 * nickname + calm whisper caption on the left, balanced against a floating circular Punk Monster
 * avatar on the right, with generous whitespace and a unified bottom-sheet profile editor.
 */
final class MobileProfile {
    static final int PICK_AVATAR = 7630, PICK_PRIVATE_AVATAR = 7631;
    private static final String AVATAR = "profile_thumbnail";
    private static final String NAME = "profile_nickname";
    private static final String PRESET_AVATAR = "profile_preset_avatar";

    static final int[] PUNK_AVATAR_RES = {
        R.drawable.avatar_punk_1,
        R.drawable.avatar_punk_2,
        R.drawable.avatar_punk_3,
        R.drawable.avatar_punk_4,
        R.drawable.avatar_punk_5,
        R.drawable.avatar_punk_6,
        R.drawable.avatar_punk_7,
        R.drawable.avatar_punk_8
    };

    static final String[] PUNK_AVATAR_NAMES = {
        "莫西干", "赛博目镜", "铆钉耳麦", "闪电红毛", "星芒墨镜", "棋盘幽灵", "独眼伏特", "暗夜小蝠"
    };

    private static final String[] GREETINGS = {
        "今天想看点什么？", "上次的故事，还等着你。", "给自己留一点观影时间。", "挑部好片，慢慢看。"
    };
    private static final Random RANDOM = new Random();

    private MobileProfile() {}

    static int clampPresetIndex(int raw) {
        if (raw < 0 || raw >= PUNK_AVATAR_RES.length) return 0;
        return raw;
    }

    static int presetCount() {
        return PUNK_AVATAR_RES.length;
    }

    static String presetName(int idx) {
        return PUNK_AVATAR_NAMES[clampPresetIndex(idx)];
    }

    static void addHeader(MainActivity a, LinearLayout page) {
        addHeader(a, page, false);
    }

    static void addHeader(MainActivity a, LinearLayout page, boolean compactWide) {
        final MobileTheme.Palette p = MobileTheme.of(a);
        final SharedPreferences prefs = a.mobilePrefs();

        // Card-free Apple editorial welcome zone directly on bgCanvas with generous breathing room
        LinearLayout zone = a.row();
        zone.setTag("my-profile-welcome-zone");
        zone.setGravity(Gravity.CENTER_VERTICAL);
        zone.setPadding(a.dp(4), a.dp(compactWide ? 10 : 18), a.dp(4), a.dp(compactWide ? 12 : 22));

        // Left: airy Apple stacked display typography (欢迎回来 / 昵称 / 轻声问候)
        LinearLayout textCol = a.vertical();
        textCol.setPadding(0, 0, a.dp(18), 0);

        TextView welcomeTv =
                a.text(a.privateMode ? "隐私空间" : "欢迎回来", compactWide ? 26f : 30f, p.textPrimary);
        welcomeTv.setTag("my-profile-welcome-title");
        welcomeTv.setTypeface(null, Typeface.BOLD);
        welcomeTv.setSingleLine(true);
        welcomeTv.setIncludeFontPadding(false);
        if (Build.VERSION.SDK_INT >= 21) {
            welcomeTv.setLetterSpacing(-0.028f);
        }
        textCol.addView(welcomeTv);

        final String currentName = resolveDisplayNickname(prefs);
        final TextView nameTv =
                a.text(
                        currentName,
                        compactWide ? 18f : 20.5f,
                        MobileTheme.withAlpha(p.textPrimary, p.isDark ? 0xD6 : 0xC8));
        nameTv.setTag("my-profile-nickname");
        nameTv.setTypeface(null, Typeface.BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        nameTv.setIncludeFontPadding(false);
        if (Build.VERSION.SDK_INT >= 21) {
            nameTv.setLetterSpacing(-0.014f);
        }
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
        nameLp.topMargin = a.dp(4);
        textCol.addView(nameTv, nameLp);

        TextView whisperTv =
                a.text(GREETINGS[RANDOM.nextInt(GREETINGS.length)], 13f, p.textTertiary);
        whisperTv.setSingleLine(true);
        whisperTv.setEllipsize(TextUtils.TruncateAt.END);
        whisperTv.setIncludeFontPadding(false);
        LinearLayout.LayoutParams whLp = new LinearLayout.LayoutParams(-1, -2);
        whLp.topMargin = a.dp(8);
        textCol.addView(whisperTv, whLp);

        zone.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

        // Right: floating circular Punk Monster avatar with subtle Apple hairline halo
        int avatarSize = a.dp(compactWide ? 60 : 68);
        int ringPad = a.dp(2.5f);
        FrameLayout avatarFrame = new FrameLayout(a);
        avatarFrame.setContentDescription("编辑个人资料与头像");
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setColor(p.bgCard);
        ringBg.setStroke(Math.max(1, a.dp(1.2f)), p.isDark ? 0x38FFFFFF : 0x1E0F172A);
        avatarFrame.setBackground(ringBg);
        avatarFrame.setPadding(ringPad, ringPad, ringPad, ringPad);
        UiCompat.setElevation(avatarFrame, a.dp(p.isDark ? 6f : 4f));

        final ImageView avatarView = createCircularAvatarView(a);
        avatarView.setTag("my-profile-avatar");
        avatarView.setContentDescription("更换头像");
        bindAvatarImage(prefs, avatarView);
        avatarFrame.addView(avatarView, new FrameLayout.LayoutParams(-1, -1));

        MobileMotion.bindPress(avatarFrame, 0.92f);
        View.OnClickListener openEditor = v -> showProfileEditorSheet(a, prefs, nameTv, avatarView);
        avatarFrame.setOnClickListener(openEditor);
        textCol.setOnClickListener(openEditor);

        zone.addView(
                avatarFrame,
                new LinearLayout.LayoutParams(avatarSize + ringPad * 2, avatarSize + ringPad * 2));

        page.addView(zone, new LinearLayout.LayoutParams(-1, -2));
    }

    private static String resolveDisplayNickname(SharedPreferences prefs) {
        String raw = prefs != null ? prefs.getString(NAME, "") : "";
        String trimmed = raw == null ? "" : raw.trim();
        return trimmed.isEmpty() ? "影友" : trimmed;
    }

    private static ImageView createCircularAvatarView(MainActivity a) {
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (Build.VERSION.SDK_INT >= 21) {
            iv.setOutlineProvider(
                    new ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, Outline outline) {
                            outline.setOval(0, 0, view.getWidth(), view.getHeight());
                        }
                    });
            UiCompat.setClipToOutline(iv, true);
        }
        return iv;
    }

    private static volatile String sCachedAvatarEncoded = "";
    private static volatile Bitmap sCachedAvatarBitmap = null;

    private static Bitmap decodeCustomAvatar(SharedPreferences prefs) {
        if (prefs == null) return null;
        String encoded = prefs.getString(AVATAR, "");
        if (encoded == null || encoded.isEmpty()) {
            sCachedAvatarEncoded = "";
            sCachedAvatarBitmap = null;
            return null;
        }
        Bitmap cached = sCachedAvatarBitmap;
        if (cached != null && !cached.isRecycled() && encoded.equals(sCachedAvatarEncoded)) {
            return cached;
        }
        try {
            byte[] bytes = Base64.decode(encoded, Base64.DEFAULT);
            Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (decoded != null) {
                sCachedAvatarEncoded = encoded;
                sCachedAvatarBitmap = decoded;
            }
            return decoded;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void bindAvatarImage(SharedPreferences prefs, ImageView target) {
        if (target == null) return;
        Bitmap custom = decodeCustomAvatar(prefs);
        if (custom != null) {
            target.setImageBitmap(custom);
            return;
        }
        int idx = clampPresetIndex(prefs != null ? prefs.getInt(PRESET_AVATAR, 0) : 0);
        target.setImageResource(PUNK_AVATAR_RES[idx]);
    }

    private static void showProfileEditorSheet(
            final MainActivity a,
            final SharedPreferences prefs,
            final TextView headerNameTv,
            final ImageView headerAvatarView) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final Bitmap existingCustom = decodeCustomAvatar(prefs);
        final int[] selectedPreset = {
            existingCustom != null ? -1 : clampPresetIndex(prefs.getInt(PRESET_AVATAR, 0))
        };

        LinearLayout content = a.vertical();
        content.setTag("my-profile-editor-sheet");
        content.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(8));

        // 1. Live circular preview + Nickname input row (clean Apple profile header)
        LinearLayout topPreview = a.row();
        topPreview.setGravity(Gravity.CENTER_VERTICAL);
        topPreview.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(14));

        int prevSize = a.dp(64);
        FrameLayout prevRing = new FrameLayout(a);
        GradientDrawable prevRingBg = new GradientDrawable();
        prevRingBg.setShape(GradientDrawable.OVAL);
        prevRingBg.setColor(p.bgCard);
        prevRingBg.setStroke(a.dp(2f), p.accent);
        prevRing.setBackground(prevRingBg);
        prevRing.setPadding(a.dp(2.5f), a.dp(2.5f), a.dp(2.5f), a.dp(2.5f));
        final ImageView previewAvatar = createCircularAvatarView(a);
        if (selectedPreset[0] >= 0) {
            previewAvatar.setImageResource(PUNK_AVATAR_RES[selectedPreset[0]]);
        } else if (existingCustom != null) {
            previewAvatar.setImageBitmap(existingCustom);
        } else {
            previewAvatar.setImageResource(PUNK_AVATAR_RES[0]);
        }
        prevRing.addView(previewAvatar, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams prLp =
                new LinearLayout.LayoutParams(prevSize + a.dp(5), prevSize + a.dp(5));
        prLp.rightMargin = a.dp(14);
        topPreview.addView(prevRing, prLp);

        LinearLayout nameCol = a.vertical();
        TextView nameLbl = a.text("你的昵称", 12f, p.textSecondary);
        nameLbl.setTypeface(null, Typeface.BOLD);
        nameCol.addView(nameLbl);
        a.gap(nameCol, 5);

        final EditText nameInput = new EditText(a);
        nameInput.setSingleLine(true);
        nameInput.setText(resolveDisplayNickname(prefs));
        nameInput.setHint("输入昵称");
        nameInput.setHintTextColor(p.textTertiary);
        nameInput.setTextColor(p.textPrimary);
        nameInput.setTextSize(15f);
        nameInput.setTypeface(null, Typeface.BOLD);
        nameInput.setFilters(new InputFilter[] {new InputFilter.LengthFilter(24)});
        nameInput.setPadding(a.dp(13), a.dp(9), a.dp(13), a.dp(9));
        nameInput.setBackground(MobileTheme.subtleBg(a, 12));
        nameCol.addView(nameInput, new LinearLayout.LayoutParams(-1, -2));
        topPreview.addView(nameCol, new LinearLayout.LayoutParams(0, -2, 1f));
        content.addView(topPreview, new LinearLayout.LayoutParams(-1, -2));

        // 2. Built-in 8 Punk Little Monsters Avatar Gallery (4x2 clean Apple grid)
        TextView galleryTitle = a.text("内置朋克小怪物头像", 12.5f, p.textSecondary);
        galleryTitle.setTypeface(null, Typeface.BOLD);
        galleryTitle.setPadding(a.dp(2), a.dp(2), a.dp(2), a.dp(10));
        content.addView(galleryTitle);

        final FrameLayout[] avatarRings = new FrameLayout[PUNK_AVATAR_RES.length];
        final TextView[] avatarLabels = new TextView[PUNK_AVATAR_RES.length];
        final Runnable refreshSelection =
                () -> {
                    for (int i = 0; i < PUNK_AVATAR_RES.length; i++) {
                        boolean sel = (selectedPreset[0] == i);
                        GradientDrawable bg = new GradientDrawable();
                        bg.setShape(GradientDrawable.OVAL);
                        bg.setColor(p.bgCard);
                        bg.setStroke(
                                a.dp(sel ? 2.5f : 1f),
                                sel ? p.accent : (p.isDark ? 0x2AFFFFFF : 0x1A0F172A));
                        avatarRings[i].setBackground(bg);
                        avatarLabels[i].setTextColor(sel ? p.accent : p.textSecondary);
                        avatarLabels[i].setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                    }
                };

        int cols = 4;
        int cellAvatarPx = a.dp(56);
        int cellRingPad = a.dp(2.5f);
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout gridRow = a.row();
            gridRow.setGravity(Gravity.CENTER_HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                final int idx = rowIdx * cols + c;
                if (idx >= PUNK_AVATAR_RES.length) break;

                LinearLayout cell = a.vertical();
                cell.setTag("profile-punk-avatar-" + idx);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(8));

                FrameLayout ring = new FrameLayout(a);
                ring.setPadding(cellRingPad, cellRingPad, cellRingPad, cellRingPad);
                ImageView thumb = createCircularAvatarView(a);
                thumb.setImageResource(PUNK_AVATAR_RES[idx]);
                ring.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
                avatarRings[idx] = ring;
                cell.addView(
                        ring,
                        new LinearLayout.LayoutParams(
                                cellAvatarPx + cellRingPad * 2, cellAvatarPx + cellRingPad * 2));

                TextView lbl = a.text(PUNK_AVATAR_NAMES[idx], 11f, p.textSecondary);
                lbl.setSingleLine(true);
                lbl.setGravity(Gravity.CENTER);
                lbl.setPadding(0, a.dp(5), 0, 0);
                avatarLabels[idx] = lbl;
                cell.addView(lbl);

                MobileMotion.bindPress(cell, 0.92f);
                cell.setOnClickListener(
                        v -> {
                            selectedPreset[0] = idx;
                            previewAvatar.setImageResource(PUNK_AVATAR_RES[idx]);
                            refreshSelection.run();
                        });
                gridRow.addView(cell, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            LinearLayout.LayoutParams grLp = new LinearLayout.LayoutParams(-1, -2);
            grLp.bottomMargin = a.dp(4);
            content.addView(gridRow, grLp);
        }
        refreshSelection.run();
        a.gap(content, 10);

        // 3. Action footer: Custom Album Photo + Save
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        LinearLayout actions = a.row();
        actions.setGravity(Gravity.CENTER_VERTICAL);

        TextView albumBtn = a.text("从相册自选", 13.5f, p.textPrimary);
        albumBtn.setTypeface(null, Typeface.BOLD);
        albumBtn.setGravity(Gravity.CENTER);
        albumBtn.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
        albumBtn.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(albumBtn, 0.95f);
        albumBtn.setOnClickListener(
                v -> {
                    String editedName = nameInput.getText().toString().trim();
                    if (!editedName.isEmpty()) {
                        prefs.edit().putString(NAME, editedName).apply();
                        if (headerNameTv != null) headerNameTv.setText(editedName);
                    }
                    if (handleRef[0] != null) handleRef[0].dismiss();
                    Intent pick =
                            new Intent(Intent.ACTION_GET_CONTENT)
                                    .setType("image/*")
                                    .addCategory(Intent.CATEGORY_OPENABLE);
                    try {
                        a.startActivityForResult(
                                pick, a.privateMode ? PICK_PRIVATE_AVATAR : PICK_AVATAR);
                    } catch (android.content.ActivityNotFoundException e) {
                        a.toast("未找到可选择图片的应用");
                    }
                });
        LinearLayout.LayoutParams alLp = new LinearLayout.LayoutParams(0, -2, 1f);
        alLp.rightMargin = a.dp(10);
        actions.addView(albumBtn, alLp);

        TextView saveBtn = a.text("保存资料", 13.5f, p.accentOnFill);
        saveBtn.setTypeface(null, Typeface.BOLD);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11));
        saveBtn.setBackground(a.bg(p.accent, 999));
        MobileMotion.bindPress(saveBtn, 0.95f);
        saveBtn.setOnClickListener(
                v -> {
                    String value = nameInput.getText().toString().trim();
                    if (value.isEmpty()) value = "影友";
                    SharedPreferences.Editor ed = prefs.edit().putString(NAME, value);
                    if (selectedPreset[0] >= 0) {
                        ed.putInt(PRESET_AVATAR, selectedPreset[0]).remove(AVATAR);
                    }
                    ed.apply();
                    if (headerNameTv != null) headerNameTv.setText(value);
                    bindAvatarImage(prefs, headerAvatarView);
                    if (handleRef[0] != null) handleRef[0].dismiss();
                    a.toast("个人资料已更新");
                });
        actions.addView(saveBtn, new LinearLayout.LayoutParams(0, -2, 1.25f));
        content.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        handleRef[0] = MobileBottomSheet.showCustom(a, "个人资料", content, null);
    }

    static void importAvatar(MainActivity a, Uri uri) {
        SharedPreferences prefs = a.mobilePrefs();
        a.worker.execute(
                () -> {
                    try {
                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inJustDecodeBounds = true;
                        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                            BitmapFactory.decodeStream(in, null, opts);
                        }
                        if (opts.outWidth <= 0 || opts.outHeight <= 0)
                            throw new java.io.IOException();
                        opts.inSampleSize = 1;
                        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 512)
                            opts.inSampleSize *= 2;
                        opts.inJustDecodeBounds = false;
                        Bitmap source;
                        try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                            source = BitmapFactory.decodeStream(in, null, opts);
                        }
                        if (source == null) throw new java.io.IOException();
                        Bitmap image =
                                android.media.ThumbnailUtils.extractThumbnail(source, 160, 160);
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        if (!image.compress(Bitmap.CompressFormat.PNG, 100, out))
                            throw new java.io.IOException();
                        prefs.edit()
                                .putString(
                                        AVATAR,
                                        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                                .putInt(PRESET_AVATAR, -1)
                                .apply();
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || a.mobilePrefs() != prefs
                                            || a.root == null) return;
                                    ImageView visible = a.root.findViewWithTag("my-profile-avatar");
                                    if (visible != null) visible.setImageBitmap(image);
                                });
                    } catch (Exception e) {
                        a.ui.post(() -> a.toast("无法读取头像，请选择其他图片"));
                    }
                });
    }
}
