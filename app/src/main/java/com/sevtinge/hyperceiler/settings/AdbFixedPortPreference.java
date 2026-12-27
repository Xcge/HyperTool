package com.sevtinge.hyperceiler.settings;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.sevtinge.hyperceiler.R;

/**
 * 固定无线调试端口双态单行 Preference：
 * - 未开启无线调试：外层隐藏端口号，右侧显示「设置 ›」，整行点击编辑端口；
 * - 已开启无线调试：右侧展示蓝底等宽「IP:端口」胶囊（单击直接复制）+ 独立编辑按钮。
 */
public class AdbFixedPortPreference extends Preference {

    private boolean mActive = false;
    private String mEndpointText = "";
    @Nullable private Runnable mOnEditClickListener;

    public AdbFixedPortPreference(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        init();
    }

    public AdbFixedPortPreference(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    public AdbFixedPortPreference(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public AdbFixedPortPreference(@NonNull Context context) {
        super(context);
        init();
    }

    private void init() {
        setWidgetLayoutResource(R.layout.pref_adb_fixed_port);
        setPersistent(false);
    }

    public void setOnEditClickListener(@Nullable Runnable listener) {
        mOnEditClickListener = listener;
    }

    public void updateWirelessState(boolean active, @Nullable String endpointText) {
        String normalized = endpointText == null ? "" : endpointText;
        if (mActive == active && TextUtils.equals(mEndpointText, normalized)) {
            return;
        }
        mActive = active;
        mEndpointText = normalized;
        notifyChanged();
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        // 隐藏 MIUIX 默认附加的右箭头（由 widgetLayout 内双态自主控制）
        View defaultArrow = holder.findViewById(R.id.arrow_right);
        if (defaultArrow != null) {
            defaultArrow.setVisibility(View.GONE);
        }

        View offState = holder.findViewById(R.id.adb_state_off);
        View onState = holder.findViewById(R.id.adb_state_on);
        View copyCapsule = holder.findViewById(R.id.adb_copy_capsule);
        TextView addressText = (TextView) holder.findViewById(R.id.adb_address_text);
        View editBtn = holder.findViewById(R.id.adb_edit_btn);

        if (offState != null) {
            offState.setVisibility(mActive ? View.GONE : View.VISIBLE);
        }
        if (onState != null) {
            onState.setVisibility(mActive ? View.VISIBLE : View.GONE);
        }
        if (addressText != null && mActive) {
            addressText.setText(mEndpointText);
        }
        if (copyCapsule != null) {
            copyCapsule.setOnClickListener(v -> copyEndpoint(v));
        }
        if (editBtn != null) {
            editBtn.setOnClickListener(v -> {
                if (mOnEditClickListener != null) {
                    mOnEditClickListener.run();
                }
            });
        }
    }

    private void copyEndpoint(@NonNull View view) {
        if (TextUtils.isEmpty(mEndpointText)) return;
        Context ctx = getContext();
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Wireless ADB", mEndpointText));
        }
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        Toast.makeText(ctx, "已复制 " + mEndpointText, Toast.LENGTH_SHORT).show();
    }
}
