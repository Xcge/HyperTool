package com.sevtinge.hyperceiler.home.widget;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.sevtinge.hyperceiler.R;

import java.util.ArrayList;
import java.util.List;

import fan.cardview.HyperCardView;
import fan.core.utils.HyperMaterialUtils;
import fan.core.utils.MaterialDayNightConfig;
import fan.core.utils.RomUtils;
import fan.internal.utils.AttributeResolver;
import fan.theme.token.BloomStrokeToken;
import fan.theme.token.ColorBlendToken;
import fan.theme.token.MaterialDayNightToken;
import fan.theme.token.MaterialToken;
import fan.theme.token.hypermaterial.Mask;

public class SwitchView extends HyperCardView {

    // --- 内部视图 ---
    private View mDividerLine;
    private LinearLayout mTabContainer;
    private View mIndicator; // 文件管理器风格 active indicator 滑块（带阴影+平移动效）
    private final List<View> mItemViews = new ArrayList<>();

    // --- 状态与数据 ---
    private final ViewState mCapsuleState = new ViewState();
    private final ViewState mBottomState = new ViewState();

    private NavigationStyle mCurrentStyle;
    private int mSelectedPosition = -1;
    private int mCurrentMenuRes = -1;

    // 系统底部导航栏高度缓存 (用于 Edge-to-Edge)
    private int mSystemBottomInset = 0;

    private OnSwitchChangeListener mInternalListener;

    public SwitchView(@NonNull Context context) {
        this(context, null);
    }

    public SwitchView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        initStructure();
        prepareStates();
        setupEdgeToEdge();
    }

    private void initStructure() {
        setClickable(true);
        setFocusable(true);
        setCardBackgroundColor(getContext().getColor(R.color.switch_view_background_color));

        // 分割线
        mDividerLine = new View(getContext());
        mDividerLine.setBackgroundColor(AttributeResolver.resolveColor(getContext(), fan.theme.R.attr.colorDividerLine));
        addView(mDividerLine, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // Tab 容器
        mTabContainer = new LinearLayout(getContext());
        mTabContainer.setOrientation(LinearLayout.HORIZONTAL);
        addView(mTabContainer);

        // 文件管理器风格滑块：浅灰柔和内嵌，选中时平移到对应 tab
        // （不用 elevation/translationZ：HyperOS 上会渲染出很重的黑色投影，像凸起黑块）
        mIndicator = new View(getContext());
        GradientDrawable indicatorBg = new GradientDrawable();
        indicatorBg.setCornerRadius(dpToPx(16));
        boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        // 文件管理器 active indicator：浅灰 (#E8E8E8 左右)，极柔和
        indicatorBg.setColor(night ? 0x2AFFFFFF : 0x14000000);
        mIndicator.setBackground(indicatorBg);
        mIndicator.setVisibility(View.GONE);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(0, 0);
        ip.gravity = Gravity.CENTER_VERTICAL;
        addView(mIndicator, 0, ip); // 插到最底层，位于文字图标之下
    }

    /**
     * Edge-to-Edge 核心逻辑
     */
    private void setupEdgeToEdge() {
        ViewCompat.setOnApplyWindowInsetsListener(this, (v, insets) -> {
            mSystemBottomInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            // 收到 Insets 更新后，主动刷新一次当前样式，以应用正确的 Padding/Margin
            if (mCurrentStyle != null) {
                applyStyleState(mCurrentStyle == NavigationStyle.CAPSULE_ICON ? mCapsuleState : mBottomState);
            }
            return insets;
        });
    }

    /**
     * 物理隔离的变量配置池
     */
    private void prepareStates() {
        Resources res = getResources();

        // --- 酷安式悬浮磨砂胶囊（带文字 + 选中高亮） ---
        mCapsuleState.selfWidth = ViewGroup.LayoutParams.MATCH_PARENT;
        mCapsuleState.selfHeight = dpToPx(58);
        mCapsuleState.selfGravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        mCapsuleState.selfBaseBottomMargin = dpToPx(12);
        mCapsuleState.selfMarginH = dpToPx(12);
        // 文件管理器药丸：圆角 = 高度一半，完全圆润
        mCapsuleState.radius = dpToPx(29);
        mCapsuleState.enableShadow = true;
        // HyperTool: 与小米文件管理器悬浮底栏同款——纯白/深灰 surface + 干净磨砂，
        // 不用 BloomStroke（它的描边/颜色混合会让白色发灰发怪）
        mCapsuleState.materialConfig = getDayNightConfig();

        mCapsuleState.dividerVisibility = View.GONE;
        mCapsuleState.containerWidth = ViewGroup.LayoutParams.MATCH_PARENT;
        mCapsuleState.containerHeight = ViewGroup.LayoutParams.MATCH_PARENT;
        mCapsuleState.containerGravity = Gravity.CENTER;

        mCapsuleState.itemWidth = 0;
        mCapsuleState.itemHeight = ViewGroup.LayoutParams.MATCH_PARENT;
        mCapsuleState.itemWeight = 1f;
        mCapsuleState.showText = true;
        mCapsuleState.itemPaddingH = 0;

        // --- 底部模式 ---
        mBottomState.selfWidth = ViewGroup.LayoutParams.MATCH_PARENT;
        mBottomState.selfHeight = ViewGroup.LayoutParams.WRAP_CONTENT;
        mBottomState.selfGravity = Gravity.BOTTOM;
        mBottomState.selfBaseBottomMargin = 0;
        mBottomState.radius = 0;
        mBottomState.enableShadow = false;
        mBottomState.materialConfig = getDayNightConfig();

        mBottomState.dividerVisibility = View.VISIBLE;
        mBottomState.containerWidth = ViewGroup.LayoutParams.MATCH_PARENT;
        mBottomState.containerHeight = ViewGroup.LayoutParams.WRAP_CONTENT;
        mBottomState.containerGravity = Gravity.TOP;

        mBottomState.itemWidth = 0;
        mBottomState.itemHeight = res.getDimensionPixelSize(fan.navigator.R.dimen.miuix_design_bottom_navigation_height);
        mBottomState.itemWeight = 1.0f;
        mBottomState.showText = true;
        mBottomState.itemPaddingH = 0;
    }

    /**
     * 唯一入口：更新样式
     */
    public void updateStyle(NavigationStyle style) {
        if (mCurrentStyle == style) return;
        mCurrentStyle = style;
        boolean isCapsule = (style == NavigationStyle.CAPSULE_ICON);
        // 开启内部元素的丝滑形变动画
        TransitionManager.beginDelayedTransition(this, new AutoTransition().setDuration(50));
        applyStyleState(isCapsule ? mCapsuleState : mBottomState);
    }

    /**
     * 将预设的状态变量应用到当前视图层级
     */
    private void applyStyleState(ViewState state) {
        if (getLayoutParams() == null) return;

        boolean isCapsule = (mCurrentStyle == NavigationStyle.CAPSULE_ICON);

        if (isCapsule) {
            setElevation(dpToPx(8));
            setTranslationZ(dpToPx(4)); // 额外增加 Z 轴偏移量
        } else {
            setElevation(0);
            setTranslationZ(0);
        }

        // HyperCardView 自身参数 (包含 Edge-to-Edge 适配)
        FrameLayout.LayoutParams selfLp = (FrameLayout.LayoutParams) getLayoutParams();
        selfLp.width = state.selfWidth;
        selfLp.height = state.selfHeight;
        selfLp.gravity = state.selfGravity;

        // 悬浮胶囊左右留白 + 系统横条高度加到底部 margin 避免遮挡；贴地底栏则不留
        selfLp.leftMargin = isCapsule ? state.selfMarginH : 0;
        selfLp.rightMargin = isCapsule ? state.selfMarginH : 0;
        selfLp.bottomMargin = isCapsule ? (state.selfBaseBottomMargin + mSystemBottomInset) : 0;
        setLayoutParams(selfLp);

        setRadius(state.radius);
        applyShadow(state.enableShadow);
        applyHyperMaterial(state.materialConfig);

        // 滑块只在胶囊模式显示
        if (mIndicator != null) {
            mIndicator.setVisibility(isCapsule && mSelectedPosition >= 0 ? View.VISIBLE : View.GONE);
        }

        // 配置 Tab 容器 (包含 Edge-to-Edge 适配)
        mDividerLine.setVisibility(state.dividerVisibility);

        FrameLayout.LayoutParams containerLp = (FrameLayout.LayoutParams) mTabContainer.getLayoutParams();
        containerLp.width = state.containerWidth;
        containerLp.height = state.containerHeight;
        containerLp.gravity = state.containerGravity;
        mTabContainer.setLayoutParams(containerLp);

        // 贴地底栏要把系统横条高度加到 padding 里把内容顶上去；药丸模式则不需要
        mTabContainer.setPadding(0, 0, 0, isCapsule ? 0 : mSystemBottomInset);

        // 配置子项
        for (View itemView : mItemViews) {
            LinearLayout.LayoutParams itemLp = (LinearLayout.LayoutParams) itemView.getLayoutParams();
            itemLp.width = state.itemWidth;
            itemLp.height = state.itemHeight;
            itemLp.weight = state.itemWeight;
            itemView.setLayoutParams(itemLp);
            itemView.setPadding(state.itemPaddingH, 0, state.itemPaddingH, 0);

            View tv = itemView.findViewById(android.R.id.text1);
            if (tv != null) tv.setVisibility(state.showText ? View.VISIBLE : View.GONE);
        }
    }

    // --- 菜单与 Item 渲染逻辑 ---
    public void inflateMenu(int menuRes) {
        if (mCurrentMenuRes == menuRes) return;
        mCurrentMenuRes = menuRes;

        mTabContainer.removeAllViews();
        mItemViews.clear();

        PopupMenu pm = new PopupMenu(getContext(), null);
        pm.inflate(menuRes);
        Menu menu = pm.getMenu();

        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            View tabView = createUnifiedTabView(item, i);
            mItemViews.add(tabView);
            mTabContainer.addView(tabView);
        }

        // 刷新一下状态
        if (mCurrentStyle != null) {
            applyStyleState(mCurrentStyle == NavigationStyle.CAPSULE_ICON ? mCapsuleState : mBottomState);
        }

        post(() -> {
            int pos = Math.max(0, mSelectedPosition);
            setSelectedTab(pos, false);
            if (mCurrentStyle == NavigationStyle.CAPSULE_ICON) moveIndicator(pos, false);
        });
    }

    private View createUnifiedTabView(MenuItem item, int index) {
        LinearLayout itemView = new LinearLayout(getContext());
        itemView.setOrientation(LinearLayout.VERTICAL);
        itemView.setGravity(Gravity.CENTER);
        itemView.setTag(item.getItemId());
        // 胶囊模式下让内层内容有上下间距，外层负责圆角高亮背景
        itemView.setClipToOutline(false);

        // HyperTool: 图标与文字统一为黑色（深色模式白色），选中/默认同色
        boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int itemColor = night ? Color.parseColor("#FFFFFF") : Color.parseColor("#1A1A1A");
        android.content.res.ColorStateList itemTint = android.content.res.ColorStateList.valueOf(itemColor);

        ImageView iv = new ImageView(getContext());
        iv.setImageDrawable(item.getIcon());
        iv.setImageTintList(itemTint); // 覆盖 selector 原色，强制黑/白
        int iconSize = getResources().getDimensionPixelSize(fan.navigator.R.dimen.miuix_design_bottom_navigation_icon_size);
        itemView.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));

        TextView tv = new TextView(getContext());
        tv.setId(android.R.id.text1);
        tv.setText(item.getTitle());
        tv.setTextSize(12f);
        tv.setTextColor(itemTint);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dpToPx(2), 0, 0);
        itemView.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        itemView.setOnClickListener(v -> setSelectedTab(mItemViews.indexOf(itemView), true));
        return itemView;
    }

    public void setSelectedTab(int position, boolean notify) {
        setSelectedTab(position, notify, true);
    }

    public void setSelectedTabFromPager(int position) {
        setSelectedTab(position, false, false);
    }

    private void setSelectedTab(int position, boolean notify, boolean updateIndicator) {
        if (position < 0 || position >= mItemViews.size()) return;
        mSelectedPosition = position;

        boolean isCapsule = mCurrentStyle == NavigationStyle.CAPSULE_ICON;
        for (int i = 0; i < mItemViews.size(); i++) {
            View item = mItemViews.get(i);
            if (!isCapsule) {
                // 贴地模式仍用透明度区分选中
                item.setAlpha(i == position ? 1.0f : 0.5f);
                item.setBackground(null);
                item.setPadding(0, 0, 0, 0);
            } else {
                // 胶囊模式：文字图标全黑，靠滑块区分，不改透明度
                item.setAlpha(1.0f);
            }
        }

        if (isCapsule && updateIndicator) {
            moveIndicator(position, notify);
        }

        if (notify && mInternalListener != null) {
            mInternalListener.onSwitchChange(position, (int) mItemViews.get(position).getTag());
        }
    }

    /** 跟随 ViewPager 滑动进度实时更新滑块位置（与点击切换无缝衔接） */
    public void updateIndicatorByScroll(int position, float positionOffset) {
        if (mCurrentStyle != NavigationStyle.CAPSULE_ICON || mIndicator == null) return;
        int tabCount = mItemViews.size();
        if (tabCount <= 0) return;
        int parentW = getWidth();
        int parentH = getHeight();
        if (parentW <= 0 || parentH <= 0) return;

        int tabW = parentW / tabCount;
        ensureIndicatorGeometry(tabW, parentH);

        float clamped = Math.max(0f, Math.min(tabCount - 1f, position + positionOffset));
        float targetX = clamped * tabW + dpToPx(4);
        mIndicator.animate().cancel();
        if (mIndicator.getVisibility() != View.VISIBLE) {
            mIndicator.setVisibility(View.VISIBLE);
        }
        mIndicator.setTranslationX(targetX);
    }

    /** 滑动结束静止时确保滑块精准对齐当前页 */
    public void settleIndicator(int position) {
        if (mCurrentStyle != NavigationStyle.CAPSULE_ICON) return;
        moveIndicator(position, false);
    }

    private void ensureIndicatorGeometry(int tabW, int parentH) {
        int indicatorW = tabW - dpToPx(8);
        int indicatorH = parentH - dpToPx(10);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mIndicator.getLayoutParams();
        if (lp.width != indicatorW || lp.height != indicatorH) {
            lp.width = indicatorW;
            lp.height = indicatorH;
            mIndicator.setLayoutParams(lp);
            if (mIndicator.getBackground() instanceof GradientDrawable gd) {
                gd.setCornerRadius(indicatorH / 2f);
            }
        }
    }

    /** 把滑块平滑移动到第 position 个 tab（文件管理器 active indicator 效果） */
    private void moveIndicator(int position, boolean animate) {
        if (mIndicator == null || position < 0 || position >= mItemViews.size()) return;
        int tabCount = mItemViews.size();
        int parentW = getWidth();
        int parentH = getHeight();
        if (parentW <= 0 || parentH <= 0) {
            post(() -> moveIndicator(position, animate));
            return;
        }
        // 每个 tab 等宽，滑块比 tab 略窄、上下留白
        int tabW = parentW / tabCount;
        ensureIndicatorGeometry(tabW, parentH);
        float targetX = position * tabW + dpToPx(4);
        mIndicator.animate().cancel();
        mIndicator.setVisibility(View.VISIBLE);
        if (animate) {
            mIndicator.animate().translationX(targetX).setDuration(220).start();
        } else {
            mIndicator.setTranslationX(targetX);
        }
    }

    // --- 辅助方法 ---
    private void applyShadow(boolean enable) {
        if (enable) {
            setShadowColor(getContext().getColor(R.color.switch_card_shadow_color));
            setShadowDx(getResources().getDimensionPixelOffset(R.dimen.switch_view_card_shadow_dx));
            setShadowDy(getResources().getDimensionPixelOffset(R.dimen.switch_view_card_shadow_dy));
            setShadowRadius(getResources().getDimensionPixelOffset(R.dimen.switch_view_shadow_radius));
        } else {
            setShadowColor(Color.TRANSPARENT);
            setShadowRadius(0);
        }
    }

    private void applyHyperMaterial(MaterialDayNightConfig config) {
        if (HyperMaterialUtils.isFeatureEnable(getContext()) && RomUtils.getHyperOsVersion() >= 2) {
            setMaterial(config);
        }
    }

    public MaterialDayNightConfig getBloomStrokeDayNightConfig() {
        MaterialToken lightToken = new MaterialToken.Builder(30, "frosted-pured-regular", "light")
            .setBlur(1, 1, 0, 40)
            .setColorBlend(ColorBlendToken.Pured_Regular_Light)
            .setBloomStroke(BloomStrokeToken.Glass_Stroke_Small_Light)
            .build();

        MaterialToken darkToken = new MaterialToken.Builder(30, "frosted-pured-extra-thick", "dark")
            .setBlur(1, 1, 0, 40)
            .setColorBlend(ColorBlendToken.Pured_Extra_Thick_Dark)
            .setBloomStroke(BloomStrokeToken.Glass_Stroke_Small_Dark)
            .build();

        return MaterialDayNightConfig.create(new MaterialDayNightToken(lightToken, darkToken));
    }

    public MaterialDayNightConfig getDayNightConfig() {
        return MaterialDayNightConfig.create(Mask.Pured_Regular);
    }

    public int getPositionById(int itemId) {
        for (int i = 0; i < mItemViews.size(); i++) {
            if ((int) mItemViews.get(i).getTag() == itemId) return i;
        }
        return -1;
    }

    public int getSelectedPosition() {
        return mSelectedPosition;
    }

    public void setOnSwitchChangeListener(OnSwitchChangeListener l) {
        mInternalListener = l;
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    private int resolveThemeColor(int attr, int fallback) {
        android.util.TypedValue tv = new android.util.TypedValue();
        return getContext().getTheme().resolveAttribute(attr, tv, true) ? tv.data : fallback;
    }

    // --- 状态结构体 ---
    private static class ViewState {
        int selfWidth, selfHeight, selfGravity, selfBaseBottomMargin, selfMarginH;
        float radius;
        boolean enableShadow;
        MaterialDayNightConfig materialConfig;

        int dividerVisibility;
        int containerWidth, containerHeight, containerGravity;

        int itemWidth, itemHeight, itemPaddingH;
        float itemWeight;
        boolean showText;
    }
}
