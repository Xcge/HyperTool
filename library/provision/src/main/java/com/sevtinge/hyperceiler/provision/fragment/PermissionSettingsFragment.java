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
package com.sevtinge.hyperceiler.provision.fragment;

import static com.sevtinge.hyperceiler.provision.utils.NetworkManager.isInternetAvailable;
import static com.sevtinge.hyperceiler.provision.utils.NetworkManager.isNetworkConnected;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.sevtinge.hyperceiler.common.utils.PermissionUtils;
import com.sevtinge.hyperceiler.provision.R;
import com.sevtinge.hyperceiler.provision.widget.PermissionItemView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import fan.provision.OobeUtils;

public class PermissionSettingsFragment extends BaseFragment {
    private static final int REQUEST_GET_INSTALLED_APPS = 1101;

    private View mNextView;

    PermissionItemView mRootPermissionItem;
    PermissionItemView mNetworkPermissionItem;
    PermissionItemView mLspPermissionItem;
    PermissionItemView mInstalledAppsPermissionItem;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private long lastNetworkCheck = 0;

    public static boolean isModuleActive = false;
    private boolean mRootOk = false;
    private boolean mNetworkOk = false;
    private boolean mInstalledAppsOk = false;

    @Override
    protected int getLayoutId() {
        return R.layout.provision_permission_layout;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        mRootPermissionItem = view.findViewById(R.id.root);
        mNetworkPermissionItem = view.findViewById(R.id.network);
        mLspPermissionItem = view.findViewById(R.id.lsp);
        mInstalledAppsPermissionItem = view.findViewById(R.id.installed_apps);

        mRootPermissionItem.setItemTitle(R.string.provision_permission_root);
        mNetworkPermissionItem.setItemTitle(R.string.provision_permission_internet);
        mLspPermissionItem.setItemTitle(R.string.provision_permission_lsp);
        mInstalledAppsPermissionItem.setItemTitle(R.string.provision_permission_installed_apps);

        mNetworkPermissionItem.setEnabled(false);
        mRootPermissionItem.setEnabled(false);
        mLspPermissionItem.setEnabled(false);
        mInstalledAppsPermissionItem.setOnClickListener(v -> requestInstalledAppsPermission());

        // HyperTool: 不检查网络
        checkRooted();
        checkLsp();
        checkInstalledAppsPermission();
    }

    private void checkRooted() {
        executor.execute(() -> {
            if (!isAdded()) return;

            requireActivity().runOnUiThread(() -> {
                mRootOk = isDeviceRooted();
                if (mRootPermissionItem != null) {
                    mRootPermissionItem.setChecked(mRootOk);
                }
                updateAllowNext();
            });
        });
    }

    private void checkLsp() {
        executor.execute(() -> {
            if (!isAdded()) return;

            requireActivity().runOnUiThread(() -> {
                if (mLspPermissionItem != null) {
                    mLspPermissionItem.setChecked(isModuleActive);
                }
            });
        });
    }

    private void checkNetwork() {
        executor.execute(() -> {
            boolean connected = isNetworkConnected(requireContext());
            boolean internet = connected && isInternetAvailable();

            if (!isAdded()) return;

            requireActivity().runOnUiThread(() -> {
                mNetworkOk = internet;
                mNetworkPermissionItem.setChecked(internet);
                updateAllowNext();
            });
        });
    }

    private void updateNetworkState(boolean state) {
        if (!isAdded()) return;

        requireActivity().runOnUiThread(() -> {
            mNetworkOk = state;
            mNetworkPermissionItem.setChecked(state);
            updateAllowNext();
        });
    }

    // HyperTool: 权限给全（Root + 网络 + 读取应用列表）才放行"继续"
    private void updateAllowNext() {
        setAllowNext(mRootOk && mInstalledAppsOk); // HyperTool: 无需联网
    }

    private void setAllowNext(boolean allowNext) {
        if (!isAdded()) return;

        requireActivity().runOnUiThread(() -> {
            mNextView = OobeUtils.getNextView(getActivity());
            mNextView.setEnabled(allowNext);
            mNextView.setAlpha(allowNext ? OobeUtils.NO_ALPHA : OobeUtils.HALF_ALPHA);
        });
    }


    @Override
    public void onResume() {
        super.onResume();
        // HyperTool: 不检查网络
        checkRooted();
        checkLsp();
        checkInstalledAppsPermission();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        unregisterNetworkCallback();
        executor.shutdownNow();
    }

    private void registerNetworkCallback() {
        connectivityManager = (ConnectivityManager)
            requireContext().getSystemService(Context.CONNECTIVITY_SERVICE);

        if (connectivityManager == null) return;

        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                checkNetworkDebounced();
            }

            @Override
            public void onLost(@NonNull Network network) {
                updateNetworkState(false);
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    updateNetworkState(false);
                } else {
                    checkNetworkDebounced();
                }
            }
        };

        NetworkRequest request = new NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build();

        connectivityManager.registerNetworkCallback(request, networkCallback);
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
        }
    }

    private void checkNetworkDebounced() {
        long now = System.currentTimeMillis();
        if (now - lastNetworkCheck < 1500) return;
        lastNetworkCheck = now;
        checkNetwork();
    }

    private boolean isDeviceRooted() {
        String[] paths = {
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/data/local/su"
        };

        for (String path : paths) {
            if (new File(path).exists()) {
                return true;
            }
        }

        try {
            Process process = Runtime.getRuntime().exec(new String[]{ "su", "-c", "id" });
            int exitCode = process.waitFor();
            return exitCode == 0;
        } catch (Exception ignored) {
        }

        return false;
    }

    private void checkInstalledAppsPermission() {
        if (!isAdded() || mInstalledAppsPermissionItem == null) {
            return;
        }
        mInstalledAppsOk = PermissionUtils.hasInstalledAppsPermission(requireContext());
        mInstalledAppsPermissionItem.setChecked(mInstalledAppsOk);
        updateAllowNext();
    }

    private void requestInstalledAppsPermission() {
        if (!isAdded()) {
            return;
        }
        if (PermissionUtils.hasInstalledAppsPermission(requireContext())) {
            checkInstalledAppsPermission();
            return;
        }
        requestPermissions(
            new String[]{PermissionUtils.PERMISSION_GET_INSTALLED_APPS},
            REQUEST_GET_INSTALLED_APPS
        );
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_GET_INSTALLED_APPS) {
            return;
        }

        if (PermissionUtils.isInstalledAppsPermissionGranted(permissions, grantResults)
            || PermissionUtils.hasInstalledAppsPermission(requireContext())) {
            checkInstalledAppsPermission();
            return;
        }
        checkInstalledAppsPermission();
    }

}
