package org.telegram.zastogram.power;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.TrafficStats;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.StatsController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the app costs: one line of JSON for every time on the screen and every time in the background, in battery.txt beside
 * the logs. Time, processor by thread, traffic by network and kind of file, the charge, and why Android ended the process.
 * No names, no texts, no chats.
 * <p>
 * It must not cost anything itself: nothing is counted while the app runs. The system and Telegram keep these counters
 * anyway; they are read when the app goes to the background or comes back, and once 30 s after it has gone.
 */
public final class UsageLog implements Application.ActivityLifecycleCallbacks {

    private static final String KEY = "zsg_usage_log";
    private static final String KEY_LAST_EXIT = "zsg_usage_last_exit";
    private static final String FILE = "battery.txt";
    private static final String OLD_FILE = "battery_old.txt";
    private static final long MAX_BYTES = 512 * 1024;
    private static final int TOP_THREADS = 6;
    private static final String[] KINDS = {"calls", "messages", "videos", "audio", "photos", "files", null, "music"};

    private static final UsageLog instance = new UsageLog();

    private final Runnable checkpoint = () -> finish(false);
    private int started;       // main thread
    private boolean onScreen;  // main thread
    private Snapshot base;     // globalQueue, as everything below

    private UsageLog() {
    }

    public static boolean isOn() {
        return preferences().getBoolean(KEY, BuildVars.DEBUG_VERSION);
    }

    public static void setOn(boolean on) {
        preferences().edit().putBoolean(KEY, on).apply();
        Utilities.globalQueue.postRunnable(() -> instance.base = on ? new Snapshot() : null);
    }

    public static void init(Application application) {
        application.registerActivityLifecycleCallbacks(instance);
        final long rx = TrafficStats.getUidRxBytes(Process.myUid());
        final long tx = TrafficStats.getUidTxBytes(Process.myUid());
        // After the start is over; the start itself belongs to the first period.
        Utilities.globalQueue.postRunnable(() -> {
            if (isOn()) {
                final Snapshot first = new Snapshot();
                first.realtime = Process.getStartElapsedRealtime();
                first.uptime = Process.getStartUptimeMillis();
                first.cpuMs = 0;
                first.threads.clear();
                first.rx = rx;
                first.tx = tx;
                instance.base = first;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    writeExits();
                }
            }
        }, 5000);
    }

    private static SharedPreferences preferences() {
        return ApplicationLoader.applicationContext.getSharedPreferences("systemConfig", Context.MODE_PRIVATE);
    }

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
        if (started++ == 0 && !onScreen) {
            onScreen = true;
            Utilities.globalQueue.cancelRunnable(checkpoint);
            Utilities.globalQueue.postRunnable(() -> finish(false));
        }
    }

    @Override
    public void onActivityStopped(@NonNull Activity activity) {
        if (--started == 0 && !activity.isChangingConfigurations()) {
            onScreen = false;
            Utilities.globalQueue.postRunnable(() -> finish(true));
            // The process may be frozen or ended by now without another chance to write.
            Utilities.globalQueue.postRunnable(checkpoint, 30000);
        }
    }

    /** The end of a period: writes what it cost and begins the next one. */
    private void finish(boolean screen) {
        final Snapshot from = base;
        if (from == null) {
            return;
        }
        try {
            final Snapshot to = new Snapshot();
            base = to;
            final long cpu = to.cpuMs - from.cpuMs;
            final long ms = to.realtime - from.realtime;
            if (ms < 1000 && cpu < 200) {
                return;
            }
            final JSONObject line = new JSONObject();
            line.put("t", time(System.currentTimeMillis()));
            line.put("v", SharedConfig.buildVersion());
            line.put("period", screen ? "screen" : "background");
            line.put("sec", ms / 1000);
            line.put("awakeSec", (to.uptime - from.uptime) / 1000);
            line.put("cpuMs", cpu);
            putThreads(line, from, to);
            line.put("rx", to.rx - from.rx);
            line.put("tx", to.tx - from.tx);
            putTraffic(line, "mobile", from, to, StatsController.TYPE_MOBILE);
            putTraffic(line, "wifi", from, to, StatsController.TYPE_WIFI);
            putTraffic(line, "roaming", from, to, StatsController.TYPE_ROAMING);
            line.put("battery", from.level + ">" + to.level);
            if (to.charging) line.put("charging", true);
            if (to.saving) line.put("powerSave", true);
            line.put("effects", LiteMode.getValue());
            if (Motion.isOff()) line.put("noAnimations", true);
            line.put("costMs", to.costMs);
            append(line);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static void putThreads(JSONObject line, Snapshot from, Snapshot to) throws Exception {
        long runs = 0;
        final HashMap<String, long[]> byName = new HashMap<>();
        for (Map.Entry<String, long[]> entry : to.threads.entrySet()) {
            final long[] now = entry.getValue();
            final long[] before = from.threads.get(entry.getKey());
            final long cpu = now[0] - (before != null ? before[0] : 0);
            final long times = now[1] - (before != null ? before[1] : 0);
            runs += times;
            final String name = threadName(entry.getKey());
            final long[] sum = byName.get(name);
            if (sum == null) {
                byName.put(name, new long[]{cpu, times});
            } else {
                sum[0] += cpu;
                sum[1] += times;
            }
        }
        line.put("wakeups", runs);
        final ArrayList<Map.Entry<String, long[]>> list = new ArrayList<>(byName.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        final JSONObject top = new JSONObject();
        for (int i = 0; i < list.size() && i < TOP_THREADS; i++) {
            final long ms = list.get(i).getValue()[0] / 1000000;
            if (ms > 0) {
                top.put(list.get(i).getKey(), ms + "ms/" + list.get(i).getValue()[1]);
            }
        }
        line.put("top", top);
    }

    /** "1234 Thread-12" -> "Thread": threads of one kind are one line. */
    private static String threadName(String key) {
        final String name = key.substring(key.indexOf(' ') + 1);
        int end = name.length();
        while (end > 0 && (Character.isDigit(name.charAt(end - 1)) || "-_#".indexOf(name.charAt(end - 1)) >= 0)) {
            end--;
        }
        return end > 0 ? name.substring(0, end) : name;
    }

    private static void putTraffic(JSONObject line, String network, Snapshot from, Snapshot to, int type) throws Exception {
        final JSONObject kinds = new JSONObject();
        for (int kind = 0; kind < KINDS.length; kind++) {
            final long bytes = to.received[type][kind] - from.received[type][kind];
            if (KINDS[kind] != null && bytes > 0) {
                kinds.put(KINDS[kind], bytes);
            }
        }
        if (kinds.length() > 0) {
            line.put(network, kinds);
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private static void writeExits() {
        try {
            final Context context = ApplicationLoader.applicationContext;
            final SharedPreferences preferences = preferences();
            final long seen = preferences.getLong(KEY_LAST_EXIT, 0);
            final List<ApplicationExitInfo> exits = ((ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE))
                    .getHistoricalProcessExitReasons(null, 0, 8);
            long newest = seen;
            for (int i = exits.size() - 1; i >= 0; i--) {
                final ApplicationExitInfo exit = exits.get(i);
                if (exit.getTimestamp() <= seen || !context.getPackageName().equals(exit.getProcessName())) {
                    continue;
                }
                newest = Math.max(newest, exit.getTimestamp());
                final JSONObject line = new JSONObject();
                line.put("t", time(exit.getTimestamp()));
                line.put("exit", exit.getReason());
                line.put("why", exit.getDescription());
                line.put("importance", exit.getImportance());
                line.put("rssMb", exit.getRss() / 1024);
                append(line);
            }
            if (newest != seen) {
                preferences.edit().putLong(KEY_LAST_EXIT, newest).apply();
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static String time(long at) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(at));
    }

    private static void append(JSONObject line) throws Exception {
        final File dir = AndroidUtilities.getLogsDir();
        if (dir == null) {
            return;
        }
        final File file = new File(dir, FILE);
        if (file.length() > MAX_BYTES) {
            final File old = new File(dir, OLD_FILE);
            old.delete();
            file.renameTo(old);
        }
        try (FileWriter writer = new FileWriter(file, true)) {
            writer.write(line.toString() + "\n");
        }
    }

    public static boolean isUsageFile(File file) {
        return FILE.equals(file.getName()) || OLD_FILE.equals(file.getName());
    }

    /** {seconds, processor ms, bytes received} of today on the screen, then the same in the background. */
    public static long[] today() {
        final long[] sum = new long[6];
        final File dir = AndroidUtilities.getLogsDir();
        if (dir == null) {
            return sum;
        }
        final String day = time(System.currentTimeMillis()).substring(0, 10);
        for (String name : new String[]{OLD_FILE, FILE}) {
            final File file = new File(dir, name);
            if (!file.exists()) {
                continue;
            }
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                String text;
                while ((text = reader.readLine()) != null) {
                    if (!text.contains(day)) {
                        continue;
                    }
                    final JSONObject line = new JSONObject(text);
                    if (!line.has("period")) {
                        continue;
                    }
                    final int at = "screen".equals(line.getString("period")) ? 0 : 3;
                    sum[at] += line.optLong("sec");
                    sum[at + 1] += line.optLong("cpuMs");
                    sum[at + 2] += line.optLong("rx");
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        return sum;
    }

    /** The counters at one moment. */
    private static final class Snapshot {
        long realtime = SystemClock.elapsedRealtime();
        long uptime = SystemClock.uptimeMillis();
        long cpuMs = Process.getElapsedCpuTime();
        long rx = TrafficStats.getUidRxBytes(Process.myUid());
        long tx = TrafficStats.getUidTxBytes(Process.myUid());
        final long[][] received = new long[3][KINDS.length];
        final HashMap<String, long[]> threads = new HashMap<>();  // "tid name" -> {processor ns, times it was run}
        final int level;
        final boolean charging;
        final boolean saving;
        final long costMs;

        Snapshot() {
            final Context context = ApplicationLoader.applicationContext;
            for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                if (!UserConfig.getInstance(account).isClientActivated()) {
                    continue;
                }
                final StatsController stats = StatsController.getInstance(account);
                for (int network = 0; network < received.length; network++) {
                    for (int kind = 0; kind < KINDS.length; kind++) {
                        if (KINDS[kind] != null) {
                            received[network][kind] += stats.getReceivedBytesCount(network, kind);
                        }
                    }
                }
            }
            final BatteryManager battery = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            charging = battery.isCharging();
            saving = ((PowerManager) context.getSystemService(Context.POWER_SERVICE)).isPowerSaveMode();
            readThreads();
            costMs = SystemClock.elapsedRealtime() - realtime;
        }

        private void readThreads() {
            final String[] ids = new File("/proc/self/task").list();
            if (ids == null) {
                return;
            }
            final byte[] buffer = new byte[96];
            for (String id : ids) {
                final String counters = read("/proc/self/task/" + id + "/schedstat", buffer);
                final String name = read("/proc/self/task/" + id + "/comm", buffer);
                if (counters == null || name == null) {
                    continue;
                }
                final String[] parts = counters.split(" ");
                if (parts.length >= 3) {
                    threads.put(id + " " + name, new long[]{Utilities.parseLong(parts[0]), Utilities.parseLong(parts[2])});
                }
            }
        }

        private static String read(String path, byte[] buffer) {
            try (FileInputStream stream = new FileInputStream(path)) {
                final int length = stream.read(buffer);
                return length > 0 ? new String(buffer, 0, length).trim() : null;
            } catch (Throwable ignore) {
                return null;  // the thread has ended
            }
        }
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle state) {
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle state) {
    }

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
    }
}
