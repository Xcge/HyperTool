package com.sevtinge.hyperceiler.home.widget;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.ViewPagerCompat;

import fan.viewpager.widget.ViewPager;

public class SwitchMediator {

    private final SwitchManager mManager;
    private final ViewPager mViewPager;
    private final boolean mSmoothScroll;
    private boolean mIsInternalClick = false; // 防止循环触发

    public SwitchMediator(@NonNull SwitchManager manager, @NonNull ViewPager viewPager) {
        this(manager, viewPager, true);
    }

    public SwitchMediator(@NonNull SwitchManager manager, @NonNull ViewPager viewPager, boolean smoothScroll) {
        mManager = manager;
        mViewPager = viewPager;
        mSmoothScroll = smoothScroll;
    }

    public void attach() {
        mManager.setOnSwitchChangeListener((position, itemId) -> {
            mIsInternalClick = true;
            mViewPager.setCurrentItem(position, mSmoothScroll);
            mIsInternalClick = false;
        });
        mViewPager.addOnPageChangeListener(new ViewPagerCompat.OnPageChangeListener() {
            @Override
            public void onPageScrolled(int position, float positionOffset, int positionOffsetPixels) {
                mManager.onPageScrolled(position, positionOffset);
            }

            @Override
            public void onPageSelected(int position) {
                if (!mIsInternalClick) {
                    // 仅同步选中索引与贴地态，胶囊滑块由 onPageScrolled 连续跟手驱动
                    mManager.setSelectedPositionFromPager(position);
                }
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                if (state == ViewPagerCompat.SCROLL_STATE_IDLE) {
                    mManager.settleIndicator(mViewPager.getCurrentItem());
                }
            }
        });
    }
}
