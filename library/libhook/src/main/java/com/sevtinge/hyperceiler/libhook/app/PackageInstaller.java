/*
 * This file is part of HyperCeiler.

 * HyperCeiler is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.

 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.

 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.

 * Copyright (C) 2023-2026 HyperCeiler Contributions
 */
package com.sevtinge.hyperceiler.libhook.app;

import android.text.TextUtils;

import com.hchen.database.HookBase;
import com.sevtinge.hyperceiler.common.utils.PrefsBridge;
import com.sevtinge.hyperceiler.libhook.base.BaseLoad;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.AllAsSystemApp;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableAd;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableAppInfoUpload;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableCloudCheck;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableCloudFetch;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableCountChecking;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableHighRiskDialog;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableIcpRegistrationTip;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableInstallerFullSafeVersion;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableInstallerUiNoise;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableNetworkRiskTip;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisableSafeModelTip;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.DisplayMoreApkInfoNew;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.InstallRiskDisable;
import com.sevtinge.hyperceiler.libhook.rules.packageinstaller.InstallSource;

@HookBase(targetPackage = "com.miui.packageinstaller")
public class PackageInstaller extends BaseLoad {


    public void onPackageLoaded() {

        //
        /*initHook(new MiuiPackageInstallModify(), PrefsBridge.getBoolean("miui_package_installer_modify"));*/

        // HyperTool: 以下安装器提示全部走设置页开关（老板要求：每个新增 Hook 都要有可控开关）
        // 禁用广告（含"查找类似应用"按钮 app_store_recommend）
        initHook(new DisableAd(), PrefsBridge.getBoolean("miui_package_installer_disable_ad"));

        // 禁用风险检测（安全审核/风险提示）
        initHook(InstallRiskDisable.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_install_risk"));

        // 禁用 ICP 备案弹窗（"未查询到此应用的 ICP 备案信息"）
        // 新 key 首次安装时 prefs 可能还没值，默认给 true；老板在设置页关掉写入 false 即禁用
        initHook(DisableIcpRegistrationTip.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_disable_icp", true));

        // 去掉右上角举报/设置图标 + 取消安装后的商店推广卡
        initHook(DisableInstallerUiNoise.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_ui_noise", true));

        // 去掉「风险提示：当前网络环境不佳，无法进行联网检测」弹窗（FullSafe 提示卡）
        initHook(DisableNetworkRiskTip.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_net_risk", true));

        // 跳过高风险拦截确认对话框（禁网副作用的另一张弹窗，直接显示单次安装授权菜单）
        initHook(DisableHighRiskDialog.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_high_risk_dialog", true));

        // 阻断云端配置下发（完全不发网络请求，用本地默认配置兜底）
        initHook(DisableCloudFetch.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_disable_cloud_check", true));
        // 老版云控 Hook（DexKit 扫描，已由 DisableCloudFetch 取代，保留供回退）
        // initHook(DisableCloudCheck.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_disable_cloud_check"));

        // 禁用安全守护提示（"该应用未经小米安全审核"横幅）
        initHook(DisableSafeModelTip.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_safe_model_tip"));

        // 允许更新系统应用
        initHook(AllAsSystemApp.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_update_system_app"));

        // 自定义安装来源
        initHook(new InstallSource(), !TextUtils.isEmpty(PrefsBridge.getString("miui_package_installer_install_source", "com.android.fileexplorer")));

        // 显示更多安装包信息
        // initHook(new DisplayMoreApkInfo(), PrefsBridge.getBoolean("miui_package_installer_apk_info"));
        // initHook(DisplayMoreApkInfoNew.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_apk_info"));
        // initHook(new DisableInstallerFullSafeVersion(), PrefsBridge.getBoolean("miui_package_installer_apk_info"));

        // 禁用频繁安装应用检查
        initHook(DisableCountChecking.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_count_checking"));

        // 禁用安装前后上传应用信息, 开启后会无法扫描病毒
        initHook(DisableAppInfoUpload.INSTANCE, PrefsBridge.getBoolean("miui_package_installer_upload_appinfo"));

    }
}
