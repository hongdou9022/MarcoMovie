package com.pilipala.marcomovie;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ScrollView;

/** Opaque first-party sheet. Other native and third-party dialogs retain their own theme. */
final class MobileWebsiteDialog extends AlertDialog.Builder {
    private final MainActivity activity;
    MobileWebsiteDialog(MainActivity a) {
        super(a, MobileTheme.isDark(a) ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert);
        activity = a;
    }
    private void styleForm(View view) {
        MobileTheme.Palette p = MobileTheme.of(activity);
        if (view instanceof EditText) {
            EditText t = (EditText)view;
            t.setTextColor(p.textPrimary);
            t.setHintTextColor(p.textSecondary);
            t.setBackgroundTintList(android.content.res.ColorStateList.valueOf(p.accent));
        }
        if (view instanceof ViewGroup) {
            ViewGroup children=(ViewGroup)view;
            for(int i=0;i<children.getChildCount();i++) styleForm(children.getChildAt(i));
        }
    }
    @Override public AlertDialog.Builder setView(View v) {
        styleForm(v);
        ScrollView form=new ScrollView(getContext());
        form.setPadding(activity.dp(22),activity.dp(4),activity.dp(22),activity.dp(4));
        form.setFillViewport(false);
        form.addView(v);
        return super.setView(form);
    }
    @Override public AlertDialog create(){
        AlertDialog dialog=super.create();
        Window w=dialog.getWindow();
        if(w!=null){
            w.getDecorView().setTag("app-dialog");
            GradientDrawable panel=new GradientDrawable();
            panel.setColor(MobileTheme.of(activity).bgCard | 0xff000000);
            panel.setCornerRadius(activity.dp(18));
            w.setBackgroundDrawable(new InsetDrawable(panel,activity.dp(6)));
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        return dialog;
    }
}
