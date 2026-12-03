package com.sevtinge.hyperceiler.about.widget;

import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.getSystemVersionIncremental;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.isMoreAndroidVersion;
import static com.sevtinge.hyperceiler.libhook.utils.api.PropUtils.getProp;
import static com.sevtinge.hyperceiler.libhook.utils.api.PropUtils.getPropSu;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.sevtinge.hyperceiler.R;
import com.sevtinge.hyperceiler.utils.AboutPhoneUtils;

import java.util.Objects;

public class DeviceInfoCard extends FrameLayout {

    private TextView mDeviceNameTitle;
    private TextView mDeviceInfoDeviceTitle, mDeviceInfoDeviceSummary;
    private TextView mDeviceInfoAndroidTitle, mDeviceInfoAndroidSummary;
    private TextView mDeviceInfoOSTitle, mDeviceInfoOSSummary;
    private TextView mDeviceInfoSocTitle, mDeviceInfoMemoryTitle, mDeviceInfoResolutionTitle;

    public DeviceInfoCard(@NonNull Context context) {
        this(context, null);
    }

    public DeviceInfoCard(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        initView();
    }

    private void initView() {
        LayoutInflater.from(getContext()).inflate(R.layout.app_device_info_item2, this, true);
        mDeviceNameTitle = findViewById(R.id.device_name);
        mDeviceInfoDeviceTitle = findViewById(R.id.device_info_device_title);
        mDeviceInfoDeviceSummary = findViewById(R.id.device_info_device_summary);
        mDeviceInfoAndroidTitle = findViewById(R.id.device_info_android_title);
        mDeviceInfoAndroidSummary = findViewById(R.id.device_info_android_summary);
        mDeviceInfoOSTitle = findViewById(R.id.device_info_os_title);
        mDeviceInfoOSSummary = findViewById(R.id.device_info_os_summary);
        mDeviceInfoSocTitle = findViewById(R.id.device_info_soc_title);
        mDeviceInfoMemoryTitle = findViewById(R.id.device_info_memory_title);
        mDeviceInfoResolutionTitle = findViewById(R.id.device_info_resolution_title);

       refreshDeviceInfo();
    }


    public void refreshDeviceInfo() {
        String deviceName;
        if (isMoreAndroidVersion(36)) {
            // 我就说我设备名字怎么就对不上了，这玩意还要 Root 获取，破烂
            deviceName = getPropSu("persist.private.device_name");
        } else {
            deviceName = getProp("persist.sys.device_name");
        }
        String marketName = getProp("ro.product.marketname");
        String androidVersion = getProp("ro.build.version.release");
        String osVersion = AboutPhoneUtils.addVersionSuffix(getContext());

        if (Objects.equals(marketName, "")) marketName = android.os.Build.MODEL;
        if (Objects.equals(deviceName, "")) deviceName = marketName;
        if (Objects.equals(osVersion, "")) osVersion = getSystemVersionIncremental();
        if (Objects.equals(osVersion, "")) osVersion = androidVersion;

        mDeviceNameTitle.setText(deviceName);
        mDeviceInfoDeviceTitle.setText(marketName);
        mDeviceInfoDeviceSummary.setText(getContext().getString(com.sevtinge.hyperceiler.core.R.string.about_device_info_device));
        mDeviceInfoAndroidTitle.setText(androidVersion);
        mDeviceInfoAndroidSummary.setText(getContext().getString(com.sevtinge.hyperceiler.core.R.string.about_device_info_android));
        mDeviceInfoOSTitle.setText(osVersion);
        mDeviceInfoOSSummary.setText(getContext().getString(com.sevtinge.hyperceiler.core.R.string.about_device_info_os));

        // HyperTool: 扩充设备参数（处理器 / 运行内存 / 分辨率）
        String soc = getProp("ro.soc.model");
        if (soc == null || soc.isEmpty()) soc = android.os.Build.HARDWARE;
        mDeviceInfoSocTitle.setText(soc);

        ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
        String mem;
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            mem = String.format(java.util.Locale.getDefault(), "%.1f GB", mi.totalMem / (1024.0 * 1024.0 * 1024.0));
        } else {
            mem = getProp("ro.config.total_ram");
        }
        mDeviceInfoMemoryTitle.setText(mem == null || mem.isEmpty() ? "-" : mem);

        WindowManager wm = (WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
        String resolution = "-";
        if (wm != null) {
            DisplayMetrics dm = new DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            resolution = dm.widthPixels + " x " + dm.heightPixels;
        }
        mDeviceInfoResolutionTitle.setText(resolution);
    }
}
