package org.telegram.zastogram.app;

import static org.telegram.messenger.LocaleController.getString;

import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.ZaStoAccountArchive;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.FreeProxySettingsActivity;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LogsActivity;
import org.telegram.ui.Plugins.PluginsActivity;
import org.telegram.ui.SettingsActivity.SettingCell;
import org.telegram.ui.ZaStoAccountArchiveActivity;
import org.telegram.ui.ZaStoPrivacySettingsActivity;
import org.telegram.zastogram.power.BatterySettingsActivity;

import java.util.ArrayList;

/** Everything ZaStoGram adds to the main settings screen. */
public final class SettingsSection {

    private static final int PRIVACY = 1001;
    private static final int PLUGINS = 1003;
    private static final int FREE_PROXY = 1004;
    private static final int LOGS = 1005;
    private static final int CHANNEL = 1006;
    private static final int VPN = 1007;
    private static final int ACCOUNT_ARCHIVE = 1010;
    private static final int CHECK_UPDATE = 1011;
    private static final int BATTERY = 1012;

    private SettingsSection() {
    }

    public static void addItems(ArrayList<UItem> items, String version) {
        items.add(UItem.asHeader("ZaStoGram"));
        add(items, PRIVACY, IconBackgroundColors.GREEN, R.drawable.settings_privacy, "Приватность", "Удалённые, самоуничтожение, view-once, скриншоты, реклама");
        add(items, BATTERY, IconBackgroundColors.GREEN, R.drawable.msg2_battery, getString(R.string.ZaBattery), getString(R.string.ZaBatterySubtitle));
        add(items, PLUGINS, IconBackgroundColors.PURPLE, R.drawable.settings_folders, "Плагины", "Python-плагины (совместимы с exteraGram)");
        add(items, FREE_PROXY, IconBackgroundColors.BLUE, R.drawable.settings_data, getString(R.string.FreeProxyChannels), "Каталог каналов и настройки прокси");
        add(items, LOGS, IconBackgroundColors.CYAN, R.drawable.settings_logs, getString(R.string.ZaLogsTitle), "Просмотр и отправка логов");
        add(items, CHECK_UPDATE, IconBackgroundColors.GREEN, R.drawable.settings_data, "Проверить обновления", version);
        add(items, ACCOUNT_ARCHIVE, IconBackgroundColors.RED, R.drawable.settings_data, "Архив аккаунтов", ZaStoAccountArchive.hasUnseen() ? "Есть сохранённый аккаунт" : "Копии удалённых и замороженных аккаунтов");
        items.add(UItem.asShadow(null));
    }

    /** The links at the end of the list. */
    public static void addLinks(ArrayList<UItem> items) {
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.DurovLalka)));
        items.add(SettingCell.Factory.of(CHANNEL, IconBackgroundColors.BLUE.top, IconBackgroundColors.BLUE.bottom, R.drawable.settings_channel, getString(R.string.OurChannel)));
        items.add(SettingCell.Factory.of(VPN, IconBackgroundColors.GREEN.top, IconBackgroundColors.GREEN.bottom, R.drawable.settings_privacy, getString(R.string.OurVpn)));
        items.add(UItem.asShadow(null));
    }

    private static void add(ArrayList<UItem> items, int id, IconBackgroundColors color, int icon, CharSequence title, CharSequence subtitle) {
        items.add(SettingCell.Factory.of(id, color.top, color.bottom, icon, title, subtitle));
    }

    /** @return false when the row is not ours */
    public static boolean onClick(int id, BaseFragment settings, Utilities.Callback<BaseFragment> open) {
        switch (id) {
            case PRIVACY:
                open.run(new ZaStoPrivacySettingsActivity());
                return true;
            case PLUGINS:
                if (!Edition.explainNoPlugins(settings.getParentActivity())) {
                    open.run(new PluginsActivity());
                }
                return true;
            case BATTERY:
                open.run(new BatterySettingsActivity());
                return true;
            case FREE_PROXY:
                open.run(new FreeProxySettingsActivity());
                return true;
            case LOGS:
                open.run(new LogsActivity());
                return true;
            case ACCOUNT_ARCHIVE:
                open.run(new ZaStoAccountArchiveActivity());
                return true;
            case CHECK_UPDATE:
                if (settings.getParentActivity() instanceof LaunchActivity) {
                    final Bulletin checking = BulletinFactory.of(settings).createSimpleBulletin(R.raw.chats_infotip, "Проверяю обновления…");
                    checking.show();
                    ((LaunchActivity) settings.getParentActivity()).checkAppUpdate(true, new Browser.Progress(null, checking::hide));
                }
                return true;
            case CHANNEL:
                Browser.openUrl(settings.getParentActivity(), "https://t.me/bypassblock");
                return true;
            case VPN:
                Browser.openUrl(settings.getParentActivity(), "https://t.me/vpndiscordyooutube");
                return true;
            default:
                return false;
        }
    }
}
