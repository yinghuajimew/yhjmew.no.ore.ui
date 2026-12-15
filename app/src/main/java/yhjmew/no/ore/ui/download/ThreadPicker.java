package yhjmew.no.ore.ui.download;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import yhjmew.no.ore.ui.R;

/**
 * 一个「档位按钮 + 自定义输入」的选择器。
 *
 * <p>设置页现在有三个同类选项（通用分片数、网盘分片数、同时下载数），
 * 长得一样、行为一样，只有取值范围和预设档位不同。原来那套按钮是内联在
 * {@code showSettingsDialog} 里的，复制三份必然会走样（改一处忘两处）。
 *
 * <p>用法：
 * <pre>
 * ThreadPicker p = new ThreadPicker(this, container, presets, min, max, current, onPick);
 * </pre>
 */
public final class ThreadPicker {

    /** 选中某个值时回调（预设点击和自定义输入都走这里） */
    public interface OnPick {
        void onPick(int value);
    }

    private final List<TextView> presetViews = new ArrayList<TextView>();
    private final TextView btnCustom;
    private final EditText etCustom;
    private final int[] presets;
    private final int min;
    private final int max;

    /** 没有上限时用这个值传给 max */
    public static final int UNLIMITED = -1;
    private final OnPick onPick;
    /** 用来取主题色 —— ContextCompat.getColor 需要 Context */
    private final Context ctxRef;
    private int current;

    public ThreadPicker(Context ctx, LinearLayout container,
                        int[] presets, int min, int max, int current, OnPick onPick) {
        this.ctxRef = ctx;
        this.presets = presets;
        this.min = min;
        this.max = max;
        this.current = clamp(current);
        this.onPick = onPick;

        float density = ctx.getResources().getDisplayMetrics().density;

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        container.addView(row);

        for (final int preset : presets) {
            TextView btn = styledButton(ctx, String.valueOf(preset), density);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = (int) (6 * density);
            btn.setLayoutParams(lp);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    apply(preset);
                }
            });
            presetViews.add(btn);
            row.addView(btn);
        }

        btnCustom = styledButton(ctx, ctx.getString(R.string.btn_threads_custom), density);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f);
        btnCustom.setLayoutParams(clp);

        etCustom = new EditText(ctx);
        etCustom.setTextSize(13f);
        etCustom.setSingleLine(true);
        etCustom.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etCustom.setHint(max == UNLIMITED
                ? ctx.getString(R.string.hint_threads_custom_no_max, min)
                : ctx.getString(R.string.hint_download_threads_custom, min, max));
        etCustom.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        elp.leftMargin = (int) (6 * density);
        etCustom.setLayoutParams(elp);

        btnCustom.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etCustom.setVisibility(View.VISIBLE);
                etCustom.requestFocus();
                refresh(-1);
            }
        });

        LinearLayout customRow = new LinearLayout(ctx);
        customRow.setOrientation(LinearLayout.HORIZONTAL);
        customRow.setPadding(0, (int) (8 * density), 0, 0);
        customRow.addView(btnCustom);
        customRow.addView(etCustom);
        container.addView(customRow);

        if (isPreset(this.current)) {
            refresh(this.current);
        } else {
            // 自定义值：把输入框摆出来，按钮上显示当前数字
            etCustom.setText(String.valueOf(this.current));
            etCustom.setVisibility(View.VISIBLE);
            refresh(-1);
        }
    }

    /** 读输入框里的值；非法输入返回 -1 */
    public int readCustom() {
        try {
            String s = etCustom.getText().toString().trim();
            return s.isEmpty() ? -1 : Integer.parseInt(s);
        } catch (Exception e) {
            return -1;
        }
    }

    public int current() {
        return current;
    }

    private void apply(int v) {
        this.current = clamp(v);
        etCustom.setVisibility(View.GONE);
        refresh(this.current);
        if (onPick != null) {
            onPick.onPick(this.current);
        }
    }

    private boolean isPreset(int v) {
        for (int p : presets) {
            if (p == v) {
                return true;
            }
        }
        return false;
    }

    private int clamp(int v) {
        if (v < min) {
            return min;
        }
        // max 为 UNLIMITED 时不设上限 —— 用户点「自定义」输多少就是多少，
        // 悄悄改成别的数字会让人以为设置没生效
        if (max == UNLIMITED) {
            return v;
        }
        return v > max ? max : v;
    }

    private void refresh(int selected) {
        Context ctx = ctxRef;
        // 颜色全部走资源：浅色下是黑底白字，深色下自动反过来
        // （values-night 里 selected_bg 是浅色、selected_text 是深色）。
        int selBg = androidx.core.content.ContextCompat.getColor(ctx, R.color.selected_bg);
        int selText = androidx.core.content.ContextCompat.getColor(ctx, R.color.selected_text);
        int text = androidx.core.content.ContextCompat.getColor(ctx, R.color.on_surface);

        for (int i = 0; i < presetViews.size() && i < presets.length; i++) {
            TextView v = presetViews.get(i);
            boolean on = presets[i] == selected;
            if (on) {
                // 选中态：一眼看出当前用哪档
                v.setBackgroundColor(selBg);
                v.setTextColor(selText);
            } else {
                v.setBackgroundResource(R.drawable.bg_black_border);
                v.setTextColor(text);
            }
        }
        boolean onCustom = selected < 0;
        if (onCustom) {
            btnCustom.setBackgroundColor(selBg);
            btnCustom.setTextColor(selText);
        } else {
            btnCustom.setBackgroundResource(R.drawable.bg_black_border);
            btnCustom.setTextColor(text);
        }
    }

    private static TextView styledButton(Context ctx, String text, float density) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(13f);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(0, (int) (7 * density), 0, (int) (7 * density));
        btn.setBackgroundResource(R.drawable.bg_black_border);
        btn.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.on_surface));
        return btn;
    }
}
