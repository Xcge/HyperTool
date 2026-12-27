package com.sevtinge.hyperceiler.help;

import android.content.Context;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.sevtinge.hyperceiler.core.R;

/**
 * 跨模块功能帮助桥接层（library/core -> app）。
 * 解耦纯 Java 的 library/core 与 app 中的 FeatureHelpCatalog / FeatureHelpFragment，
 * 同时提供零开销的长按 0.5 秒弹说明绑定工具。
 */
public final class FeatureHelpBridge {

    public interface Provider {
        boolean hasHelp(@NonNull String key);

        void showHelpDialog(@NonNull Context context, @NonNull String key);

        void openHelpCenter(@NonNull Context context, @Nullable String moduleName);
    }

    private static volatile Provider sProvider;

    private FeatureHelpBridge() {}

    public static void setProvider(@Nullable Provider provider) {
        sProvider = provider;
    }

    public static boolean hasHelp(@Nullable String key) {
        Provider p = sProvider;
        return p != null && !TextUtils.isEmpty(key) && p.hasHelp(key);
    }

    public static void showHelpDialog(@Nullable Context context, @Nullable String key) {
        Provider p = sProvider;
        if (p != null && context != null && !TextUtils.isEmpty(key)) {
            p.showHelpDialog(context, key);
        }
    }

    public static void openHelpCenter(@Nullable Context context, @Nullable String moduleName) {
        Provider p = sProvider;
        if (p != null && context != null) {
            p.openHelpCenter(context, moduleName);
        }
    }

    /**
     * 为任意非 Preference 列表行/开关行绑定长按 0.5s 弹说明，带轻震动反馈。
     */
    public static void attachViewLongPressHelp(@Nullable View view, @NonNull String key) {
        if (view == null || TextUtils.isEmpty(key)) return;
        view.setLongClickable(true);
        view.setOnLongClickListener(v -> {
            if (!hasHelp(key)) return false;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            showHelpDialog(v.getContext(), key);
            return true;
        });
    }

    /**
     * 为 PreferenceFragment 的 RecyclerView 高效挂载长按说明监听：
     * 仅通过 OnChildAttachStateChangeListener 按需绑定，不遍历 View 树、不干扰点击与 Switch 切换。
     */
    public static void attachPreferenceLongPress(@Nullable RecyclerView recyclerView) {
        if (recyclerView == null) return;
        if (Boolean.TRUE.equals(recyclerView.getTag(R.id.tag_ht_long_press_attached))) return;
        recyclerView.setTag(R.id.tag_ht_long_press_attached, Boolean.TRUE);

        recyclerView.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View child) {
                child.setOnLongClickListener(v -> {
                    RecyclerView.ViewHolder vh = recyclerView.getChildViewHolder(v);
                    if (vh == null) return false;
                    int pos = vh.getBindingAdapterPosition();
                    if (pos == RecyclerView.NO_POSITION) return false;
                    RecyclerView.Adapter<?> adapter = recyclerView.getAdapter();
                    if (!(adapter instanceof PreferenceGroupAdapter prefAdapter)) return false;
                    Preference pref = prefAdapter.getItem(pos);
                    if (pref == null) return false;
                    String key = pref.getKey();
                    if (!hasHelp(key)) return false;
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    showHelpDialog(v.getContext(), key);
                    return true;
                });
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View child) {
                child.setOnLongClickListener(null);
            }
        });
    }
}
