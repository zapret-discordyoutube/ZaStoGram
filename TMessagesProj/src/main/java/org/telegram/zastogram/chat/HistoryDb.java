package org.telegram.zastogram.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import org.json.JSONArray;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;

import java.io.File;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What ZaStoGram remembers about messages of others: which were deleted, and what stood there before an edit.
 * <p>
 * It was one preferences file per account. Such a file is read whole into memory and written whole for every change, and in
 * a busy account there is a change every second for as long as a channel edits its posts. Here a change writes one row.
 * The old files are moved in once, in the background, and removed after that.
 */
public final class HistoryDb extends SQLiteOpenHelper {

    private static final String DELETED_PREFS = "zasto_deleted_";
    private static final String EDITS_PREFS = "zasto_edits_";

    private static HistoryDb instance;

    private HistoryDb(Context context) {
        super(context, "zasto_history.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    private static synchronized HistoryDb get() {
        if (instance == null) {
            instance = new HistoryDb(ApplicationLoader.applicationContext);
        }
        return instance;
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        db.execSQL("PRAGMA synchronous=NORMAL");
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE deleted(account INTEGER, did INTEGER, mid INTEGER, PRIMARY KEY(account, did, mid)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE edits(account INTEGER, did INTEGER, mid INTEGER, versions TEXT, PRIMARY KEY(account, did, mid))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int from, int to) {
    }

    public static void addDeleted(int account, long dialogId, Collection<Integer> mids) {
        try {
            final SQLiteDatabase db = get().getWritableDatabase();
            db.beginTransactionNonExclusive();
            try {
                insertDeleted(db, account, dialogId, mids);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static void insertDeleted(SQLiteDatabase db, int account, long dialogId, Collection<Integer> mids) {
        try (SQLiteStatement insert = db.compileStatement("INSERT OR IGNORE INTO deleted VALUES(?, ?, ?)")) {
            for (Integer mid : mids) {
                if (mid != null) {
                    insert.bindLong(1, account);
                    insert.bindLong(2, dialogId);
                    insert.bindLong(3, mid);
                    insert.executeInsert();
                }
            }
        }
    }

    /** The deleted ones among the messages with the numbers from |first| to |last|. */
    public static Set<Integer> getDeleted(int account, long dialogId, int first, int last) {
        final HashSet<Integer> result = new HashSet<>();
        try (Cursor cursor = get().getReadableDatabase().rawQuery(
                "SELECT mid FROM deleted WHERE account = ? AND did = ? AND mid BETWEEN ? AND ?",
                new String[]{String.valueOf(account), String.valueOf(dialogId), String.valueOf(first), String.valueOf(last)})) {
            while (cursor.moveToNext()) {
                result.add(cursor.getInt(0));
            }
        } catch (Throwable e) {
            FileLog.e(e);
        }
        return result;
    }

    /** The JSON array of the versions of a message, or null. */
    public static String getEdits(int account, long dialogId, int mid) {
        try {
            return getEdits(get().getReadableDatabase(), account, dialogId, mid);
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        }
    }

    private static String getEdits(SQLiteDatabase db, int account, long dialogId, int mid) {
        try (Cursor cursor = db.rawQuery("SELECT versions FROM edits WHERE account = ? AND did = ? AND mid = ?",
                new String[]{String.valueOf(account), String.valueOf(dialogId), String.valueOf(mid)})) {
            return cursor.moveToNext() ? cursor.getString(0) : null;
        }
    }

    public static boolean hasEdits(int account, long dialogId, int mid) {
        try (Cursor cursor = get().getReadableDatabase().rawQuery("SELECT 1 FROM edits WHERE account = ? AND did = ? AND mid = ?",
                new String[]{String.valueOf(account), String.valueOf(dialogId), String.valueOf(mid)})) {
            return cursor.moveToNext();
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
    }

    public static void putEdits(int account, long dialogId, int mid, String versions) {
        try {
            putEdits(get().getWritableDatabase(), account, dialogId, mid, versions);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private static void putEdits(SQLiteDatabase db, int account, long dialogId, int mid, String versions) {
        db.execSQL("INSERT OR REPLACE INTO edits VALUES(?, ?, ?, ?)", new Object[]{account, dialogId, mid, versions});
    }

    /** Moves the old files in, some seconds after the start of the process. */
    public static void moveOldFiles() {
        final File directory = new File(ApplicationLoader.applicationContext.getApplicationInfo().dataDir, "shared_prefs");
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            final int account = a;
            if (new File(directory, DELETED_PREFS + a + ".xml").exists()) {
                Utilities.globalQueue.postRunnable(() -> move(DELETED_PREFS + account, account, HistoryDb::moveDeleted), 6000);
            }
            if (new File(directory, EDITS_PREFS + a + ".xml").exists()) {
                Utilities.globalQueue.postRunnable(() -> move(EDITS_PREFS + account, account, HistoryDb::moveEdits), 6000);
            }
        }
    }

    private interface Mover {
        void move(SQLiteDatabase db, int account, Map<String, ?> values) throws Exception;
    }

    private static void move(String name, int account, Mover mover) {
        final Context context = ApplicationLoader.applicationContext;
        try {
            final Map<String, ?> values = context.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
            // recordEdit() reads a row, changes and writes it under the same lock
            synchronized (org.telegram.messenger.ZaStoEditHistoryStore.class) {
                final SQLiteDatabase db = get().getWritableDatabase();
                db.beginTransactionNonExclusive();
                try {
                    mover.move(db, account, values);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
            // The rows must be in the file itself before the only other copy goes.
            try (Cursor cursor = get().getWritableDatabase().rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                cursor.moveToNext();
            }
            FileLog.d("zsg_history moved " + name + ": " + values.size() + " keys");
            context.deleteSharedPreferences(name);
        } catch (Throwable e) {
            FileLog.e(e);  // the file stays, the next start tries again
        }
    }

    private static void moveDeleted(SQLiteDatabase db, int account, Map<String, ?> values) {
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            if (!entry.getKey().startsWith("d") || !(entry.getValue() instanceof Set)) {
                continue;
            }
            final HashSet<Integer> mids = new HashSet<>();
            for (Object mid : (Set<?>) entry.getValue()) {
                mids.add(Utilities.parseInt(String.valueOf(mid)));
            }
            insertDeleted(db, account, Utilities.parseLong(entry.getKey().substring(1)), mids);
        }
    }

    private static void moveEdits(SQLiteDatabase db, int account, Map<String, ?> values) throws Exception {
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            final String key = entry.getKey();
            final int end = key.lastIndexOf('_');
            if (!key.startsWith("h") || end < 0 || !(entry.getValue() instanceof String)) {
                continue;
            }
            final long dialogId = Utilities.parseLong(key.substring(1, end));
            final int mid = Utilities.parseInt(key.substring(end + 1));
            String versions = (String) entry.getValue();
            final String newer = getEdits(db, account, dialogId, mid);
            if (newer != null) {  // edited again since the start
                final JSONArray all = new JSONArray(versions);
                final JSONArray more = new JSONArray(newer);
                for (int i = 0; i < more.length(); i++) {
                    all.put(more.get(i));
                }
                versions = all.toString();
            }
            putEdits(db, account, dialogId, mid, versions);
        }
    }
}
