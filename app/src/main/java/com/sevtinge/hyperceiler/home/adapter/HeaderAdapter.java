package com.sevtinge.hyperceiler.home.adapter;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.LruCache;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.sevtinge.hyperceiler.R;
import com.sevtinge.hyperceiler.common.utils.PrefsBridge;
import com.sevtinge.hyperceiler.home.Header;
import com.sevtinge.hyperceiler.home.IconTitleLoader;
import com.sevtinge.hyperceiler.home.SubSettingLauncher;
import com.sevtinge.hyperceiler.home.base.BasePreferenceFragment;
import com.sevtinge.hyperceiler.netmanager.ui.NetworkManagerHomeFragment;
import com.sevtinge.hyperceiler.stepmodifier.ui.StepModifierHomeFragment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class HeaderAdapter extends RecyclerView.Adapter<HeaderAdapter.HeaderViewHolder> {

    private static final int VIEW_TYPE_CATEGORY = 0;
    private static final int VIEW_TYPE_HOOK_ITEM = 1;
    private static final int VIEW_TYPE_BENTO_TOOLS = 2;

    private record SwitchKeySpec(String key, boolean defaultValue) {}

    /**
     * 静态常量键表：O(1) 统计 6 个 Hook 模块已开启的 Boolean 开关数，避免任何 XML 解析开销。
     */
    private static final Map<Integer, SwitchKeySpec[]> HOOK_SWITCH_SPECS = new HashMap<>();

    static {
        HOOK_SWITCH_SPECS.put(R.id.system_framework, new SwitchKeySpec[]{
            new SwitchKeySpec("prefs_key_system_framework_freeform_count", false),
            new SwitchKeySpec("prefs_key_system_framework_disable_freeform_blacklist", false),
            new SwitchKeySpec("prefs_key_system_framework_freeform_foreground_pin", false),
            new SwitchKeySpec("prefs_key_system_framework_quick_screenshot", false),
            new SwitchKeySpec("prefs_key_system_framework_disable_72h_verify", false),
            new SwitchKeySpec("prefs_key_system_framework_other_disable_gesture_monitor", false),
            new SwitchKeySpec("prefs_key_system_framework_disable_verify_can_ve_disabled", false),
            new SwitchKeySpec("prefs_key_system_framework_posted_clipboard", false),
            new SwitchKeySpec("prefs_key_system_framework_bypass_unknown_sources_restrictions", false),
            new SwitchKeySpec("prefs_key_system_framework_clean_share_menu", false),
            new SwitchKeySpec("prefs_key_system_framework_clean_open_menu", false),
            new SwitchKeySpec("prefs_key_system_framework_clean_process_text_menu", false)
        });
        HOOK_SWITCH_SPECS.put(R.id.package_installer, new SwitchKeySpec[]{
            new SwitchKeySpec("prefs_key_miui_package_installer_disable_ad", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_install_risk", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_safe_model_tip", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_disable_icp", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_ui_noise", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_net_risk", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_high_risk_dialog", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_disable_cloud_check", true),
            new SwitchKeySpec("prefs_key_miui_package_installer_count_checking", false),
            new SwitchKeySpec("prefs_key_miui_package_installer_update_system_app", false),
            new SwitchKeySpec("prefs_key_miui_package_installer_upload_appinfo", false)
        });
        HOOK_SWITCH_SPECS.put(R.id.security_center, new SwitchKeySpec[]{
            new SwitchKeySpec("prefs_key_security_center_disable_ban", false),
            new SwitchKeySpec("prefs_key_security_center_app_disable", false),
            new SwitchKeySpec("prefs_key_security_center_disable_root_check_environment", false),
            new SwitchKeySpec("prefs_key_security_center_disable_safepay_auto_check", false),
            new SwitchKeySpec("prefs_key_security_center_score", false),
            new SwitchKeySpec("prefs_key_security_center_skip_count_down_limit", false),
            new SwitchKeySpec("prefs_key_security_center_disable_root_check", false),
            new SwitchKeySpec("prefs_key_security_center_install_intercept", false),
            new SwitchKeySpec("prefs_key_security_center_adb_install_verify", false)
        });
        HOOK_SWITCH_SPECS.put(R.id.powerkeeper, new SwitchKeySpec[]{
            new SwitchKeySpec("prefs_key_various_custom_refresh_rate", false),
            new SwitchKeySpec("prefs_key_powerkeeper_lock_max_fps", false),
            new SwitchKeySpec("prefs_key_powerkeeper_disable_get_display_ctrl_code", false)
        });
        HOOK_SWITCH_SPECS.put(R.id.updater, new SwitchKeySpec[]{
            new SwitchKeySpec("prefs_key_updater_fuck_vab", false),
            new SwitchKeySpec("prefs_key_updater_diable_dialog", false)
        });
        HOOK_SWITCH_SPECS.put(R.id.joyose, new SwitchKeySpec[]{
            new SwitchKeySpec("prefs_key_various_disable_cloud_control", false)
        });
    }

    private final Context mContext;
    private final BasePreferenceFragment mFragment;
    private final List<Header> mHeaders;
    private final LayoutInflater mInflater;

    // 滚动状态：快速滚动时跳过异步图标加载
    private boolean mIsScrolling = false;

    // Bento 双列卡实时摘要状态
    private String mNetMetaText = "热点未开启";
    private boolean mNetActive = false;
    private String mStepMetaText = "— 步";
    private boolean mStepActive = false;

    // Bitmap 缓存，避免每次 bind 都 createBitmap
    private static final LruCache<Integer, Bitmap> sBitmapCache = new LruCache<Integer, Bitmap>(
        (int) (Runtime.getRuntime().maxMemory() / 1024 / 16)
    ) {
        @Override
        protected int sizeOf(Integer key, Bitmap value) {
            return value.getByteCount() / 1024;
        }
    };

    public HeaderAdapter(BasePreferenceFragment fragment, List<Header> headers) {
        mHeaders = headers;
        mFragment = fragment;
        mContext = fragment.getContext();
        mInflater = LayoutInflater.from(fragment.getContext());
    }

    public boolean updateNetworkBento(@NonNull String metaText, boolean active) {
        if (TextUtils.equals(mNetMetaText, metaText) && mNetActive == active) return false;
        mNetMetaText = metaText;
        mNetActive = active;
        int idx = findBentoPosition();
        if (idx >= 0) {
            notifyItemChanged(idx);
        }
        return true;
    }

    public boolean updateStepBento(@NonNull String metaText, boolean active) {
        if (TextUtils.equals(mStepMetaText, metaText) && mStepActive == active) return false;
        mStepMetaText = metaText;
        mStepActive = active;
        int idx = findBentoPosition();
        if (idx >= 0) {
            notifyItemChanged(idx);
        }
        return true;
    }

    public int findBentoPosition() {
        if (mHeaders == null) return -1;
        for (int i = 0; i < mHeaders.size(); i++) {
            if (mHeaders.get(i).id == R.id.header_bento_tools) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 仅局部刷新 Hook 条目（用于从子页返回时更新右侧开启项数胶囊，避免全量重建）。
     */
    public void refreshHookCounters() {
        if (mHeaders == null) return;
        for (int i = 0; i < mHeaders.size(); i++) {
            if (getHeaderType(mHeaders.get(i)) == VIEW_TYPE_HOOK_ITEM) {
                notifyItemChanged(i);
            }
        }
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                boolean wasScrolling = mIsScrolling;
                mIsScrolling = (newState == RecyclerView.SCROLL_STATE_SETTLING);
                if (wasScrolling && !mIsScrolling) {
                    RecyclerView.LayoutManager lm = rv.getLayoutManager();
                    if (lm instanceof LinearLayoutManager) {
                        int first = ((LinearLayoutManager) lm).findFirstVisibleItemPosition();
                        int last = ((LinearLayoutManager) lm).findLastVisibleItemPosition();
                        if (first >= 0 && last >= first) {
                            notifyItemRangeChanged(first, last - first + 1);
                        }
                    }
                }
            }
        });
    }

    public List<Header> getHeaders() {
        return mHeaders;
    }

    @NonNull
    @Override
    public HeaderViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view;
        switch (viewType) {
            case VIEW_TYPE_CATEGORY ->
                view = mInflater.inflate(fan.preference.R.layout.miuix_preference_category_layout, parent, false);
            case VIEW_TYPE_BENTO_TOOLS ->
                view = mInflater.inflate(R.layout.item_home_bento_tools, parent, false);
            default -> {
                view = mInflater.inflate(R.layout.item_home_hook_single_line, parent, false);
                setExtraParams(view);
            }
        }
        view.setTag(Integer.valueOf(viewType));
        return new HeaderViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull HeaderViewHolder holder, int position) {
        if (position < 0 || position >= mHeaders.size()) return;

        Header header = getItem(position);
        View itemView = holder.itemView;
        Resources res = mContext.getResources();
        int headerType = getHeaderType(header);
        switch (headerType) {
            case VIEW_TYPE_CATEGORY -> {
                holder.title.setText(header.getTitle(res));
                if (TextUtils.isEmpty(holder.title.getText())) {
                    holder.title.setVisibility(View.GONE);
                    itemView.setImportantForAccessibility(4);
                    itemView.setBackgroundResource(R.drawable.settings_preference_category_bg_no_title);
                } else {
                    holder.title.setVisibility(View.VISIBLE);
                    itemView.setBackgroundResource(
                        position == 0 ? R.drawable.settings_preference_category_bg_first :
                            R.drawable.settings_preference_category_bg
                    );
                }
            }
            case VIEW_TYPE_BENTO_TOOLS -> bindBentoTools(holder);
            case VIEW_TYPE_HOOK_ITEM -> {
                holder.title.setText(header.getTitle(res));
                // Hook 行纯单行化：强制隐藏 summary（保留 header.summary 包名供图标加载与作用域同步）
                if (holder.summary != null) {
                    holder.summary.setVisibility(View.GONE);
                }
                bindHookEnabledPill(holder, header);
                setIcon(holder, header);
                setEnable(holder);
                setClick(holder, header, position);
            }
        }
    }

    private void bindBentoTools(@NonNull HeaderViewHolder holder) {
        if (holder.bentoNetMeta != null) {
            holder.bentoNetMeta.setText(mNetMetaText);
        }
        if (holder.bentoNetDot != null) {
            holder.bentoNetDot.setBackgroundResource(
                mNetActive ? R.drawable.bg_ht_dot_green : R.drawable.bg_ht_dot_gray
            );
        }
        if (holder.bentoStepMeta != null) {
            holder.bentoStepMeta.setText(mStepMetaText);
        }
        if (holder.bentoStepDot != null) {
            holder.bentoStepDot.setBackgroundResource(
                mStepActive ? R.drawable.bg_ht_dot_green : R.drawable.bg_ht_dot_gray
            );
        }
        if (holder.bentoNetCard != null) {
            holder.bentoNetCard.setOnClickListener(v ->
                new SubSettingLauncher(mContext)
                    .setDestination(NetworkManagerHomeFragment.class.getName())
                    .setTitleRes(R.string.network_manager_title)
                    .setIsSecondLayerPage(true)
                    .launch()
            );
        }
        if (holder.bentoStepCard != null) {
            holder.bentoStepCard.setOnClickListener(v ->
                new SubSettingLauncher(mContext)
                    .setDestination(StepModifierHomeFragment.class.getName())
                    .setTitleRes(R.string.step_modifier_title)
                    .setIsSecondLayerPage(true)
                    .launch()
            );
        }
    }

    private void bindHookEnabledPill(@NonNull HeaderViewHolder holder, @NonNull Header header) {
        if (holder.value == null) return;
        int count = countEnabledSwitches((int) header.id);
        if (count > 0) {
            holder.value.setVisibility(View.VISIBLE);
            holder.value.setText(count + " 项");
        } else {
            holder.value.setVisibility(View.GONE);
        }
    }

    private static int countEnabledSwitches(int headerId) {
        SwitchKeySpec[] specs = HOOK_SWITCH_SPECS.get(headerId);
        if (specs == null) return 0;
        int count = 0;
        for (SwitchKeySpec spec : specs) {
            if (PrefsBridge.getBoolean(spec.key(), spec.defaultValue())) {
                count++;
            }
        }
        return count;
    }

    private void setExtraParams(View view) {
        View arrowRight = view.findViewById(R.id.arrow_right);
        if (arrowRight != null) {
            arrowRight.setVisibility(View.VISIBLE);
        }
        var ta = view.getContext().getTheme().obtainStyledAttributes(
            new int[]{fan.appcompat.R.attr.cardGroupItemForegroundEffect}
        );
        try {
            view.setForeground(ta.getDrawable(0));
        } finally {
            ta.recycle();
        }
    }

    public void setIcon(HeaderViewHolder holder, Header header) {
        if (holder == null) return;
        ImageView iconView = holder.icon;
        if (iconView == null || iconView.getVisibility() == View.GONE) return;

        if (header.iconRes != 0) {
            iconView.setVisibility(View.VISIBLE);
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);

            int headerIconSize = iconView.getResources().getDimensionPixelSize(R.dimen.header_icon_size);
            Bitmap cached = sBitmapCache.get(header.iconRes);
            if (cached != null) {
                iconView.setImageBitmap(cached);
            } else {
                iconView.setImageResource(header.iconRes);
                if (iconView.getDrawable() instanceof BitmapDrawable) {
                    Bitmap bitmap = createBitmap(iconView.getDrawable(), headerIconSize, headerIconSize);
                    sBitmapCache.put(header.iconRes, bitmap);
                    iconView.setImageBitmap(bitmap);
                }
            }
            setIconAndTitle(holder, header);
        } else {
            iconView.setVisibility(View.INVISIBLE);
        }
    }

    private void setEnable(HeaderViewHolder holder) {
        if (holder != null && holder.title != null) {
            holder.title.setEnabled(true);
        }
    }

    public void setClick(HeaderViewHolder holder, Header header, int position) {
        holder.itemView.setOnClickListener(v -> mFragment.onHeaderClick(header, position));
    }

    public static Bitmap createBitmap(Drawable drawable, int width, int height) {
        Bitmap createBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(createBitmap);
        drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
        drawable.draw(canvas);
        return createBitmap;
    }

    @Override
    public long getItemId(int position) {
        Header h = mHeaders.get(position);
        return h.id != 0 ? h.id : h.hashCode();
    }

    @Override
    public int getItemCount() {
        return mHeaders != null ? mHeaders.size() : 0;
    }

    @Override
    public int getItemViewType(int position) {
        return getHeaderType(getItem(position));
    }

    public Header getItem(int position) {
        return mHeaders.get(position);
    }

    private int getHeaderType(Header header) {
        if (header.id == R.id.header_bento_tools) {
            return VIEW_TYPE_BENTO_TOOLS;
        }
        if (header.fragment == null && header.intent == null) {
            return VIEW_TYPE_CATEGORY;
        }
        return VIEW_TYPE_HOOK_ITEM;
    }

    public void updateHeaderViewInfo() {}

    public void start() {}

    public void resume() {}

    public void pause() {}

    public void stop() {}

    public static class HeaderViewHolder extends RecyclerView.ViewHolder {

        @Nullable public ImageView icon;
        @Nullable public TextView title;
        @Nullable public TextView summary;
        @Nullable public TextView value;
        @Nullable public ImageView arrowRight;

        @Nullable public View bentoRoot;
        @Nullable public View bentoNetCard;
        @Nullable public View bentoStepCard;
        @Nullable public View bentoNetDot;
        @Nullable public TextView bentoNetMeta;
        @Nullable public View bentoStepDot;
        @Nullable public TextView bentoStepMeta;

        public HeaderViewHolder(@NonNull View itemView) {
            super(itemView);
            int viewType = (Integer) itemView.getTag();
            switch (viewType) {
                case VIEW_TYPE_CATEGORY -> title = itemView.findViewById(android.R.id.title);
                case VIEW_TYPE_BENTO_TOOLS -> {
                    bentoRoot = itemView.findViewById(R.id.bento_root_container);
                    bentoNetCard = itemView.findViewById(R.id.bento_card_network);
                    bentoStepCard = itemView.findViewById(R.id.bento_card_step);
                    bentoNetDot = itemView.findViewById(R.id.bento_net_dot);
                    bentoNetMeta = itemView.findViewById(R.id.bento_net_meta);
                    bentoStepDot = itemView.findViewById(R.id.bento_step_dot);
                    bentoStepMeta = itemView.findViewById(R.id.bento_step_meta);
                }
                case VIEW_TYPE_HOOK_ITEM -> {
                    arrowRight = itemView.findViewById(R.id.arrow_right);
                    icon = itemView.findViewById(android.R.id.icon);
                    title = itemView.findViewById(android.R.id.title);
                    summary = itemView.findViewById(android.R.id.summary);
                    value = itemView.findViewById(R.id.hook_enabled_pill);
                }
            }
        }
    }

    private void setIconAndTitle(HeaderViewHolder holder, Header header) {
        long id = header.id;
        if (holder == null || id == R.id.various || id == R.id.step_modifier || id == R.id.network_manager
            || id == R.id.header_bento_tools || TextUtils.isEmpty(header.summary)) return;
        if (mIsScrolling) return;
        String packageName = header.summary.toString();
        int headerIconSize = mContext.getResources().getDimensionPixelSize(R.dimen.header_icon_size);
        IconTitleLoader.load(mContext, packageName, headerIconSize, (info) -> {
            if (holder.getBindingAdapterPosition() != RecyclerView.NO_POSITION && holder.icon != null) {
                holder.icon.setImageDrawable(info.icon());
                if (id != R.id.system_framework && holder.title != null) {
                    holder.title.setText(info.label());
                }
            }
        });
    }
}
