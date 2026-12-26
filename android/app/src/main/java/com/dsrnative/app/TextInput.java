package com.dsrnative.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.text.InputFilter;
import android.util.TypedValue;
import android.widget.FrameLayout;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

/**
 * Text entry for the game's software keyboard (nn::swkbd): shows a dialog with the system keyboard and
 * hands the result back to native code. Called from a native thread; the dialog runs on the UI thread.
 */
public final class TextInput {
    private TextInput() {}

    private static final int GOLD = 0xFFC9A55C;

    /** Delivered once per show(): ok = false when the player cancels. */
    static native void onResult(String text, boolean ok);

    public static void show(final Activity activity, final String title, final String initial, final int maxLength) {
        activity.runOnUiThread(() -> {
            // Material (DeviceDefault) dialog: the app's own theme is the old Theme.Black, whose dialogs drew a white
            // boxed field and grey buttons. Gold accent: the field's underline and the buttons.
            final float dp = activity.getResources().getDisplayMetrics().density;
            final EditText edit = new EditText(activity);
            edit.setSingleLine(true);
            edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            edit.setTextColor(Color.WHITE);
            edit.setBackgroundTintList(ColorStateList.valueOf(GOLD));
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.graphics.drawable.GradientDrawable cursor = new android.graphics.drawable.GradientDrawable();
                cursor.setColor(GOLD);
                cursor.setSize(Math.max(2, Math.round(2 * dp)), Math.round(20 * dp));
                edit.setTextCursorDrawable(cursor);
                edit.setHighlightColor(0x66C9A55C);
            }
            edit.setImeOptions(EditorInfo.IME_ACTION_DONE);
            if (maxLength > 0) edit.setFilters(new InputFilter[] {new InputFilter.LengthFilter(maxLength)});
            edit.setText(initial);
            edit.setSelection(edit.getText().length());
            FrameLayout box = new FrameLayout(activity);
            int side = Math.round(24 * dp);
            box.setPadding(side, Math.round(8 * dp), side, 0);
            box.addView(edit, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT));
            final AlertDialog dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(title)
                    .setView(box)
                    .setCancelable(false)
                    .setPositiveButton(android.R.string.ok, (d, w) -> onResult(edit.getText().toString(), true))
                    .setNegativeButton(android.R.string.cancel, (d, w) -> onResult("", false))
                    .create();
            edit.setOnEditorActionListener((v, action, event) -> {
                if (action == EditorInfo.IME_ACTION_DONE) {
                    dialog.dismiss();
                    onResult(edit.getText().toString(), true);
                    return true;
                }
                return false;
            });
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            GameActivity.showImmersive(dialog);
            for (int which : new int[] {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE})
                if (dialog.getButton(which) != null) dialog.getButton(which).setTextColor(GOLD);
            edit.requestFocus();
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
        });
    }
}
