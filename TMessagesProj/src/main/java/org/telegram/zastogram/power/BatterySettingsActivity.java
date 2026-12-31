package org.telegram.zastogram.power;

import static org.telegram.messenger.LocaleController.formatShortDuration;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;

/** What costs battery and traffic and can be switched. */
public class BatterySettingsActivity extends UniversalFragment {

    private static final int DOWNLOAD_AHEAD = 1;
    private static final int LOGS = 2;
    private static final int USAGE = 3;
    private static final int POWER_SAVE = 4;
    private static final int REST = 5;

    private long[] today;

    @Override
    public boolean onFragmentCreate() {
        if (UsageLog.isOn()) {
            Utilities.globalQueue.postRunnable(() -> {
                final long[] sums = UsageLog.today();
                AndroidUtilities.runOnUIThread(() -> {
                    today = sums;
                    if (listView != null) {
                        listView.adapter.update(true);
                    }
                });
            });
        }
        return super.onFragmentCreate();
    }

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.ZaBattery);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asCheck(POWER_SAVE, getString(R.string.ZaFollowPowerSave)).setChecked(SystemPowerSave.isFollowed()));
        items.add(UItem.asShadow(getString(R.string.ZaFollowPowerSaveInfo)));
        items.add(UItem.asCheck(REST, getString(R.string.ZaRestUntouched)).setChecked(UntouchedScreen.isOn()));
        items.add(UItem.asShadow(getString(R.string.ZaRestUntouchedInfo)));
        items.add(UItem.asCheck(DOWNLOAD_AHEAD, getString(R.string.ZaDownloadAhead)).setChecked(AheadDownloads.isOn()));
        items.add(UItem.asShadow(getString(R.string.ZaDownloadAheadInfo)));
        items.add(UItem.asCheck(USAGE, getString(R.string.ZaUsageLog)).setChecked(UsageLog.isOn()));
        items.add(UItem.asShadow(usageInfo()));
        items.add(UItem.asCheck(LOGS, getString(R.string.ZaDetailedLog)).setChecked(BuildVars.LOGS_ENABLED));
        items.add(UItem.asShadow(getString(R.string.ZaDetailedLogInfo)));
    }

    private CharSequence usageInfo() {
        final String info = getString(R.string.ZaUsageLogInfo);
        if (today == null || !UsageLog.isOn()) {
            return info;
        }
        return info + "\n\n" + formatString(R.string.ZaUsageToday, period(0), period(3));
    }

    private String period(int at) {
        return formatString(R.string.ZaUsagePeriod, formatShortDuration((int) today[at]),
                formatShortDuration((int) (today[at + 1] / 1000)), AndroidUtilities.formatFileSize(today[at + 2]));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == DOWNLOAD_AHEAD) {
            AheadDownloads.setOn(!AheadDownloads.isOn());
        } else if (item.id == POWER_SAVE) {
            SystemPowerSave.setFollowed(!SystemPowerSave.isFollowed());
        } else if (item.id == REST) {
            UntouchedScreen.setOn(!UntouchedScreen.isOn());
        } else if (item.id == USAGE) {
            UsageLog.setOn(!UsageLog.isOn());
        } else if (item.id == LOGS) {
            BuildVars.LOGS_ENABLED = !BuildVars.LOGS_ENABLED;
            ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE)
                    .edit().putBoolean("logsEnabled", BuildVars.LOGS_ENABLED).apply();
        } else {
            return;
        }
        listView.adapter.update(true);
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
