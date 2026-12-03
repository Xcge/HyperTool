package com.sevtinge.hyperceiler.home.tips;

import android.content.Context;
import android.view.View;

/**
 * HyperTool: 首页不再展示 Tip 彩蛋。
 * 保留类与方法签名，令调用链（HeaderHelper / 定时刷新）无需改动也不会出错。
 */
public class HomePageTipHelper {

    /** 返回一个 GONE 的空视图，不占任何布局空间。 */
    public static View getTipView(Context context) {
        View empty = new View(context);
        empty.setVisibility(View.GONE);
        return empty;
    }

    /** 已移除 Tip，空实现。 */
    public static void refreshCurrentTip(Context context) {
    }

    /** 已移除 Tip，空实现。 */
    public static void updateTipTextWithView(Context context, android.widget.TextView targetView) {
    }
}
