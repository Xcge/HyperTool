/*
 * This file is part of HyperCeiler.
 *
 * HyperCeiler is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Copyright (C) 2023-2026 HyperCeiler Contributions
 */
package com.sevtinge.hyperceiler.hooker;

import static com.sevtinge.hyperceiler.libhook.utils.api.DeviceHelper.Miui.isPad;
import static com.sevtinge.hyperceiler.sub.SubPickerActivity.APP_OPEN_MODE;
import static com.sevtinge.hyperceiler.sub.SubPickerActivity.PROCESS_TEXT_MODE;

import android.content.Intent;

import androidx.preference.Preference;
import androidx.preference.SwitchPreference;

import com.sevtinge.hyperceiler.core.R;
import com.sevtinge.hyperceiler.dashboard.DashboardFragment;
import com.sevtinge.hyperceiler.sub.SubPickerActivity;

public class SystemFrameworkFragment extends DashboardFragment {

    private Preference mMipad;

    @Override
    public int getPreferenceScreenResId() {
        return R.xml.framework;
    }

    @Override
    public void initPrefs() {
        mMipad = findPreference("prefs_key_system_framework_mipad");
        if (mMipad != null) mMipad.setVisible(isPad());

        bindCleanMenuPair(
            "prefs_key_system_framework_clean_share_menu",
            "prefs_key_system_framework_clean_share_apps",
            APP_OPEN_MODE
        );
        bindCleanMenuPair(
            "prefs_key_system_framework_clean_open_menu",
            "prefs_key_system_framework_clean_open_apps",
            APP_OPEN_MODE
        );
        bindCleanMenuPair(
            "prefs_key_system_framework_clean_process_text_menu",
            "prefs_key_system_framework_clean_process_text_apps",
            PROCESS_TEXT_MODE
        );
    }

    private void bindCleanMenuPair(String switchKey, String pickerKey, int pickerMode) {
        SwitchPreference sw = findPreference(switchKey);
        Preference picker = findPreference(pickerKey);
        if (picker != null) {
            picker.setOnPreferenceClickListener(preference -> {
                Intent intent = new Intent(getActivity(), SubPickerActivity.class);
                intent.putExtra("mode", pickerMode);
                intent.putExtra("key", preference.getKey());
                startActivity(intent);
                return true;
            });
            if (sw != null) {
                picker.setVisible(sw.isChecked());
                sw.setOnPreferenceChangeListener((preference, newValue) -> {
                    picker.setVisible(Boolean.TRUE.equals(newValue));
                    return true;
                });
            }
        }
    }
}
