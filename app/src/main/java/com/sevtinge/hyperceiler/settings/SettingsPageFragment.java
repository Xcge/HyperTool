package com.sevtinge.hyperceiler.settings;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.sevtinge.hyperceiler.R;
import com.sevtinge.hyperceiler.help.FeatureHelpCatalog;

import fan.appcompat.app.Fragment;

public class SettingsPageFragment extends Fragment {

    private static final int MENU_SETTINGS_HELP = 3001;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setThemeRes(R.style.NavigatorContentTheme);
        setHasOptionsMenu(true);
    }

    @Override
    public View onInflateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewInflated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewInflated(view, savedInstanceState);
        getActionBar().setTitle(R.string.navigation_settings_title);
        getChildFragmentManager()
            .beginTransaction()
            .replace(R.id.prefs_container, new SettingsFragment())
            .commit();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_SETTINGS_HELP, Menu.NONE, "功能帮助")
            .setIcon(com.sevtinge.hyperceiler.core.R.drawable.ic_help_outline)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_SETTINGS_HELP) {
            if (getContext() != null) {
                FeatureHelpCatalog.INSTANCE.openHelpCenter(getContext(), "设置");
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
