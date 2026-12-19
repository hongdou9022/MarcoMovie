package com.pilipala.marcomovie;
import android.app.AlertDialog;
import android.content.Context;
/** Application-owned account UI. Mark only this specific native window, before it can be scanned. */
final class MobileWebsiteDialog extends AlertDialog.Builder {
    MobileWebsiteDialog(Context context){super(context);}
    @Override public AlertDialog create(){AlertDialog d=super.create();if(d.getWindow()!=null){d.getWindow().getDecorView().setTag("app-dialog");}return d;}
}
