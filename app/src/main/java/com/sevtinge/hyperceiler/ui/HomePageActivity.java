package com.sevtinge.hyperceiler.ui;

import static android.os.Process.killProcess;
import static android.os.Process.myPid;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.SUPPORT_FULL;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.SUPPORT_PARTIAL;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.getAndroidVersion;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.getHyperOSVersion;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.getSmallVersion;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.getVersionListText;
import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.System.isVersionListed;

import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.sevtinge.hyperceiler.R;
import com.sevtinge.hyperceiler.about.AboutPageFragment;
import com.sevtinge.hyperceiler.about.AboutSettingsFragment;
import com.sevtinge.hyperceiler.common.log.AndroidLog;
import com.sevtinge.hyperceiler.common.utils.AppSettingsStore;
import com.sevtinge.hyperceiler.common.utils.PermissionUtils;
import com.sevtinge.hyperceiler.common.utils.PrefsBridge;
import com.sevtinge.hyperceiler.common.utils.shell.IResult;
import com.sevtinge.hyperceiler.dashboard.base.ActivityCallback;
import com.sevtinge.hyperceiler.home.HomePageFragment;
import com.sevtinge.hyperceiler.home.IconTitleLoader;
import com.sevtinge.hyperceiler.home.adapter.HomeContentAdapter;
import com.sevtinge.hyperceiler.home.manager.PageDecorator;
import com.sevtinge.hyperceiler.home.task.AppInitializer;
import com.sevtinge.hyperceiler.log.LogManager;
import com.sevtinge.hyperceiler.log.XposedLogLoader;
import com.sevtinge.hyperceiler.home.widget.NavigationStyle;
import com.sevtinge.hyperceiler.home.widget.SwitchManager;
import com.sevtinge.hyperceiler.home.widget.SwitchMediator;
import com.sevtinge.hyperceiler.provision.utils.NoticeProvider;
import com.sevtinge.hyperceiler.provision.utils.ProvisionManager;
import com.sevtinge.hyperceiler.settings.SettingsFragment;
import com.sevtinge.hyperceiler.settings.SettingsPageFragment;
import com.sevtinge.hyperceiler.utils.NoticeProcessor;
import com.sevtinge.hyperceiler.utils.PersistConfig;
import com.sevtinge.hyperceiler.utils.XposedActivateHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import fan.appcompat.app.AlertDialog;
import fan.appcompat.app.AppCompatActivity;
import fan.preference.PreferenceFragment;
import fan.provider.Settings;
import fan.provision.OobeUtils;
import fan.viewpager.widget.ViewPager;
import fan.viewpager2.widget.ViewPager2;

public class HomePageActivity extends AppCompatActivity
    implements ActivityCallback, IResult,
    PreferenceFragment.OnPreferenceStartFragmentCallback {

    private static final String STATE_CURRENT_PAGE = "home_current_page";
    private static final int REQUEST_STARTUP_APPS_PERM = 9005;

    public ViewPager mViewPager;
    public HomeContentAdapter mContentAdapter;

    public SwitchManager mSwitchManager;
    private boolean mIsUnsupportedVersionExiting;

    private final AtomicBoolean mCheckingStartupPerms = new AtomicBoolean(false);
    private boolean mStartupPermsVerified = false;
    private boolean mRequestedAppsPermOnce = false;
    private AlertDialog mPermissionGateDialog;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(com.sevtinge.hyperceiler.utils.LanguageHelper.wrapContext(newBase));
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (PersistConfig.isAprilFoolsThemeView) setTheme(R.style.HomePageAprilFoolsTheme);
        initHome(savedInstanceState);
        // HyperTool: 启动时检测必要权限（Root 与读取应用列表），未获取齐前弹窗引导且阻止进入
        checkStartupPermissionsAsync(false);
    }

    private void initHome(@Nullable Bundle savedInstanceState) {
        // HyperTool: 移除系统版本未适配拦截
        LogManager.init(this, null, () -> XposedLogLoader.syncLogsToDatabaseSync(this));
        AppInitializer.initOnActivityCreate(this, this);
        setContentView(R.layout.activity_home);
        setupNavigation();
        restoreCurrentPage(savedInstanceState);
        handleTilePreferencesIntent(getIntent());

        ProvisionManager.setProvider(context -> {
            NoticeProcessor.NoticeResult result = NoticeProcessor.process(context);
            List<Integer> list = new ArrayList<>();
            if (result != null) {
                list.add(result.protocolVersion());
                list.add(result.privacyVersion());
            }
            return list;
        });
    }

    // HyperTool: Root 检测供设置页权限入口复用（丢弃输出流 + 3秒超时，避免阻塞挂起）
    public static boolean checkRootPermission() {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", "id");
            java.io.File devNull = new java.io.File("/dev/null");
            pb.redirectOutput(devNull);
            pb.redirectError(devNull);
            p = pb.start();
            if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }


    private void setupNavigation() {
        mSwitchManager = new SwitchManager(findViewById(R.id.container));

        // HyperTool: 默认使用酷安式悬浮磨砂胶囊导航
        boolean isFloating = AppSettingsStore.isFloatNavEnabled(this);

        NavigationStyle initialStyle = isFloating ? NavigationStyle.CAPSULE_ICON : NavigationStyle.BOTTOM_LABEL;
        mSwitchManager.addSwitchView(R.menu.bottom_nav_menu, initialStyle);

        // 后续变化通过 LiveData 监听
        LiveData<Boolean> isFloatNavEnabled = Settings.Global.getBooleanLiveData(
            this,
            AppSettingsStore.KEY_FLOAT_NAV,
            true
        );
        isFloatNavEnabled.observe(this, isEnabled -> {
            // Hook/备份链路仍依赖 prefs，保持镜像同步。
            PrefsBridge.putByApp(AppSettingsStore.PREF_FLOAT_NAV, isEnabled);
            mSwitchManager.setFloatingStyle(isEnabled);
        });

        mViewPager = findViewById(R.id.vp_fragments);
        rebuildContentPages();
        new SwitchMediator(mSwitchManager, mViewPager, true).attach();
    }

    private void rebuildContentPages() {
        mContentAdapter = new HomeContentAdapter(this);
        mContentAdapter.addFragment(new HomePageFragment());
        mContentAdapter.addFragment(new SettingsPageFragment());
        mContentAdapter.addFragment(new AboutPageFragment());

        mViewPager.setAdapter(mContentAdapter);
        mViewPager.setOffscreenPageLimit(3);
    }

    public void reloadPagesForLanguageChange() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        // 首页应用名和页面上下文都依赖当前 locale，直接重建能避免旧 Context 残留。
        IconTitleLoader.clearLabelCache();
        recreate();
    }

    private void restoreCurrentPage(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState == null || mViewPager == null) {
            return;
        }
        int currentItem = savedInstanceState.getInt(STATE_CURRENT_PAGE, 0);
        mViewPager.setCurrentItem(currentItem, false);
        if (mSwitchManager != null) {
            mSwitchManager.setSelectedPosition(currentItem, false);
        }
    }

    private void handleTilePreferencesIntent(@Nullable Intent intent) {
        if (intent == null || mViewPager == null) {
            return;
        }
        if (android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES.equals(intent.getAction())) {
            mViewPager.setCurrentItem(1, false);
            if (mSwitchManager != null) {
                mSwitchManager.setSelectedPosition(1, false);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTilePreferencesIntent(intent);
    }

    public SwitchManager getSwitchManager() {
        return mSwitchManager;
    }

    @Override
    public boolean onPreferenceStartFragment(@NonNull PreferenceFragmentCompat caller, @NonNull Preference pref) {
        if (caller instanceof SettingsFragment || caller instanceof AboutSettingsFragment) {
            onStartSubSettingsForArguments(this, pref, false);
            return true;
        }
        return false;
    }

    public class ViewPagerChangeListener extends ViewPager2.OnPageChangeCallback {
        @Override
        public void onPageSelected(int position) {
            super.onPageSelected(position);
            mSwitchManager.setSelectedPosition(position, true);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            com.sevtinge.hyperceiler.tile.AdbDebugHelper.notifyStateChanged();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        PageDecorator.onResume();
        if (mContentAdapter != null) XposedActivateHelper.init(this);
        if (!mStartupPermsVerified || !PermissionUtils.canReadInstalledApps(this)) {
            checkStartupPermissionsAsync(false);
        }
    }

    @Override
    protected void onPause() {
        XposedActivateHelper.clear(this);
        super.onPause();
        PageDecorator.onPause();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        if (mViewPager != null) {
            outState.putInt(STATE_CURRENT_PAGE, mViewPager.getCurrentItem());
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    public void onDestroy() {
        dismissPermissionGateDialog();
        XposedActivateHelper.clear(this);
        super.onDestroy();
    }

    // HyperTool: 启动权限门禁检测（Root + 读取应用列表）
    private void checkStartupPermissionsAsync(boolean showFailureToast) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (!mCheckingStartupPerms.compareAndSet(false, true)) {
            return;
        }
        new Thread(() -> {
            final boolean rootOk;
            final boolean appsOk;
            try {
                rootOk = checkRootPermission();
                appsOk = PermissionUtils.canReadInstalledApps(HomePageActivity.this);
            } finally {
                mCheckingStartupPerms.set(false);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (rootOk && appsOk) {
                    mStartupPermsVerified = true;
                    dismissPermissionGateDialog();
                } else {
                    mStartupPermsVerified = false;
                    showPermissionGateDialog(rootOk, appsOk);
                    if (showFailureToast) {
                        if (!rootOk && !appsOk) {
                            Toast.makeText(this, "仍缺少 Root 与读取应用列表权限，请完成授权", Toast.LENGTH_SHORT).show();
                        } else if (!rootOk) {
                            Toast.makeText(this, "尚未检测到 Root 权限，请先在 KernelSU / SukiSU 中授权", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "尚未获取读取应用列表权限，请允许授权", Toast.LENGTH_SHORT).show();
                        }
                    }
                }
            });
        }, "HyperTool-StartupPermCheck").start();
    }

    private void showPermissionGateDialog(boolean rootOk, boolean appsOk) {
        dismissPermissionGateDialog();
        StringBuilder msg = new StringBuilder();
        msg.append("HyperTool 需要以下必要权限才能正常使用：\n\n");
        msg.append(rootOk ? "✓ Root 权限：已获取\n" : "○ Root 权限：未获取（请在 KernelSU / SukiSU 中授权）\n");
        msg.append(appsOk ? "✓ 读取应用列表：已获取" : "○ 读取应用列表：未获取（用于作用域与模块管理）");

        String positiveText = !appsOk ? "去授权应用列表" : "重新检测";

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle("需要授予必要权限")
            .setMessage(msg.toString())
            .setCancelable(false)
            .setNegativeButton("退出应用", (d, w) -> {
                dismissPermissionGateDialog();
                finishAffinity();
            })
            .setPositiveButton(positiveText, null);

        if (!appsOk && !rootOk) {
            builder.setNeutralButton("重新检测", null);
        }

        mPermissionGateDialog = builder.create();
        mPermissionGateDialog.setCancelable(false);
        mPermissionGateDialog.setCanceledOnTouchOutside(false);
        mPermissionGateDialog.show();

        // 自定义按钮点击，防止未授权时点击按钮自动关闭门禁弹窗
        if (mPermissionGateDialog.getButton(DialogInterface.BUTTON_POSITIVE) != null) {
            mPermissionGateDialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (!appsOk) {
                    requestInstalledAppsPermissionOrOpenSettings();
                } else {
                    checkStartupPermissionsAsync(true);
                }
            });
        }
        if (mPermissionGateDialog.getButton(DialogInterface.BUTTON_NEUTRAL) != null) {
            mPermissionGateDialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v ->
                checkStartupPermissionsAsync(true)
            );
        }
    }

    private void requestInstalledAppsPermissionOrOpenSettings() {
        if (mRequestedAppsPermOnce
            && !shouldShowRequestPermissionRationale(PermissionUtils.PERMISSION_GET_INSTALLED_APPS)) {
            try {
                Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", getPackageName(), null));
                startActivity(intent);
                Toast.makeText(this, "请在权限管理中开启「读取应用列表」后返回", Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                requestPermissions(new String[]{PermissionUtils.PERMISSION_GET_INSTALLED_APPS}, REQUEST_STARTUP_APPS_PERM);
            }
        } else {
            mRequestedAppsPermOnce = true;
            requestPermissions(new String[]{PermissionUtils.PERMISSION_GET_INSTALLED_APPS}, REQUEST_STARTUP_APPS_PERM);
        }
    }

    private void dismissPermissionGateDialog() {
        if (mPermissionGateDialog != null) {
            try {
                if (mPermissionGateDialog.isShowing()) {
                    mPermissionGateDialog.dismiss();
                }
            } catch (Exception ignored) {
            }
            mPermissionGateDialog = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STARTUP_APPS_PERM) {
            checkStartupPermissionsAsync(false);
        }
    }


    private String formatHyperOsVersion() {
        float smallVersion = getSmallVersion();
        if (smallVersion > 0f) {
            return String.valueOf(smallVersion);
        }
        return String.valueOf(getHyperOSVersion());
    }

    private void exitForUnsupportedVersion() {
        if (mIsUnsupportedVersionExiting) {
            return;
        }
        mIsUnsupportedVersionExiting = true;
        finishAffinity();
        killProcess(myPid());
    }
}
