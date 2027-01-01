/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.gson.ExclusionStrategy;
import com.google.gson.FieldAttributes;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;

import org.telegram.messenger.time.FastDateFormat;
import org.telegram.messenger.video.MediaCodecVideoConvertor;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLEnum;
import org.telegram.tgnet.TLMethod;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.Components.AnimatedFileDrawable;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class FileLog {
    private OutputStreamWriter streamWriter = null;
    private FastDateFormat dateFormat = null;
    private FastDateFormat fileDateFormat = null;
    private DispatchQueue2 logQueue = null;

    private File currentFile = null;
    private File networkFile = null;
    private File tonlibFile = null;
    private boolean initied;
    private long lastLogRotation;
    private boolean initiing;
    public static boolean databaseIsMalformed = false;

    private OutputStreamWriter tlStreamWriter = null;
    private File tlRequestsFile = null;

    private final static String tag = "tmessages";
    private final static String mtproto_tag = "MTProto";

    private static volatile FileLog Instance = null;
    public static FileLog getInstance() {
        FileLog localInstance = Instance;
        if (localInstance == null) {
            synchronized (FileLog.class) {
                localInstance = Instance;
                if (localInstance == null) {
                    Instance = localInstance = new FileLog();
                    if (BuildVars.LOGS_ENABLED) {
                        localInstance.init();
                    }
                }
            }
        }
        return localInstance;
    }

    private FileLog() {

    }


    private static Gson gson;
    private static ExclusionStrategy exclusionStrategy;
    // Dumps are best-effort diagnostics: never backpressure the network thread.
    private static final int MAX_PENDING_PROTOCOL_DUMPS = 8;
    private static final AtomicInteger pendingProtocolDumps = new AtomicInteger();

    private static void postProtocolDump(Runnable dump) {
        if (pendingProtocolDumps.incrementAndGet() > MAX_PENDING_PROTOCOL_DUMPS) {
            pendingProtocolDumps.decrementAndGet();
            return;
        }
        try {
            FileLog logger = getInstance();
            if (logger.logQueue == null) {
                pendingProtocolDumps.decrementAndGet();
                return;
            }
            logger.logQueue.postRunnable(() -> {
                try {
                    dump.run();
                } catch (Throwable e) {
                    // Application callbacks may have changed Java fields/collections
                    // by now. A failed debug dump must not affect request processing.
                    Log.e(tag, "Unable to serialize asynchronous protocol dump", e);
                } finally {
                    pendingProtocolDumps.decrementAndGet();
                }
            });
        } catch (Throwable e) {
            pendingProtocolDumps.decrementAndGet();
            Log.e(tag, "Unable to queue protocol dump", e);
        }
    }

    public static void dumpResponseAndRequest(int account, TLMethod<?> request, TLObject response, TLRPC.TL_error error, long requestMsgId, long startRequestTimeInMillis, int requestToken) {
        if (!BuildVars.DEBUG_PRIVATE_VERSION || !BuildVars.LOGS_ENABLED || request == null) {
            return;
        }
        if (error == null && (request instanceof TLMethod_upload_getFile || request instanceof TLMethod_upload_getWebFile)) {
            return;
        }
        long time = System.currentTimeMillis();
        long requestingTime = time - startRequestTimeInMillis;
        boolean hasError = error != null;
        postProtocolDump(() -> {
            checkGson();
            String req = "req -> " + request.getName() + " : " + gson.toJson(request);
            String res = "null";
            if (response != null) {
                res = "res -> " + response.getName() + " : " + gson.toJson(response);
            } else if (error != null) {
                res = "err -> " + error.getClass().getSimpleName() + " : " + gson.toJson(error);
            }
            try {
                String metadata = "requestMsgId=" + requestMsgId + " requestingTime=" + requestingTime + " request_token=" + requestToken + " account=" + account;
                FileLog logger = getInstance();
                logger.tlStreamWriter.write(logger.dateFormat.format(time) + " " + metadata);
                logger.tlStreamWriter.write("\n");
                logger.tlStreamWriter.write(req);
                logger.tlStreamWriter.write("\n");
                logger.tlStreamWriter.write(res);
                logger.tlStreamWriter.write("\n\n");
                logger.tlStreamWriter.flush();

                int priority = hasError ? Log.ERROR : Log.DEBUG;
                Log.println(priority, mtproto_tag, metadata);
                Log.println(priority, mtproto_tag, req);
                Log.println(priority, mtproto_tag, res);
                Log.println(priority, mtproto_tag, " ");
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }

    public static void dumpUnparsedMessage(TLObject message, long messageId, int account) {
        if (!BuildVars.DEBUG_PRIVATE_VERSION || !BuildVars.LOGS_ENABLED || message == null) {
            return;
        }
        long time = System.currentTimeMillis();
        boolean skipGson = gsonDisabled;
        postProtocolDump(() -> {
            checkGson();
            String messageStr = "receive message -> " + message.getName() + " : " + (skipGson ? message : gson.toJson(message));
            try {
                FileLog logger = getInstance();
                String metadata = logger.dateFormat.format(time) + " msgId=" + messageId + " account=" + account;
                logger.tlStreamWriter.write(metadata);
                logger.tlStreamWriter.write("\n");
                logger.tlStreamWriter.write(messageStr);
                logger.tlStreamWriter.write("\n\n");
                logger.tlStreamWriter.flush();

                Log.d(mtproto_tag, "msgId=" + messageId + " account=" + account);
                Log.d(mtproto_tag, messageStr);
                Log.d(mtproto_tag, " ");
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }

    private static volatile boolean gsonDisabled;
    public static void disableGson(boolean disable) {
        gsonDisabled = disable;
    }

    private static HashSet<String> privateFields;
    private static void checkGson() {
        if (gson == null) {
            privateFields = new HashSet<>();
            privateFields.add("message");
            privateFields.add("phone");
            privateFields.add("about");
            privateFields.add("status_text");
            privateFields.add("bytes");
            privateFields.add("secret");
            privateFields.add("stripped_thumb");
            privateFields.add("strippedBitmap");

            privateFields.add("networkType");
            privateFields.add("disableFree");
            privateFields.add("mContext");
            privateFields.add("priority");
            privateFields.add("constructor");
            privateFields.add("constructorName");
            privateFields.add("parentRichText");
            privateFields.add("parentBlock");
            for (int i = 0; i < 32; i++) {
                privateFields.add("FLAG_" + i);
            }

            exclusionStrategy = new ExclusionStrategy() {

                @Override
                public boolean shouldSkipField(FieldAttributes f) {
                    if (privateFields.contains(f.getName()) || "message".equalsIgnoreCase(f.getName()) && String.class.equals(f.getDeclaredType())) {
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean shouldSkipClass(Class<?> clazz) {
                    return NativeByteBuffer.class.isAssignableFrom(clazz) || clazz.isInstance(DispatchQueue.class) || clazz.isInstance(AnimatedFileDrawable.class) || clazz.isInstance(ColorStateList.class) || clazz.isInstance(Context.class);
                }
            };
            gson = new GsonBuilder()
                .addSerializationExclusionStrategy(exclusionStrategy)
                .registerTypeAdapter(byte[].class, new ByteArrayHexAdapter())
                .registerTypeAdapterFactory(RuntimeClassNameTypeAdapterFactory.of(TLObject.class, "type_", exclusionStrategy))
                .registerTypeHierarchyAdapter(TLObject.class, new TLObjectDeserializer())
                // the name of the scheme, as getName() of the generated objects
                .registerTypeHierarchyAdapter(TLEnum.class, (JsonSerializer<TLEnum>) (src, type, context) -> new JsonPrimitive(src.name()))
                .create();
        }
    }

    public static class ByteArrayHexAdapter extends TypeAdapter<byte[]> {

        @Override
        public void write(JsonWriter out, byte[] value) throws IOException {
            if (value == null) {
                out.nullValue();
                return;
            }

            StringBuilder hex = new StringBuilder(2 + value.length * 2);
            hex.append("0x");
            for (byte b : value) {
                hex.append(String.format("%02x", b & 0xFF));
            }
            out.value(hex.toString());
        }

        @Override
        public byte[] read(JsonReader in) throws IOException {
            String hex = in.nextString();
            int len = hex.length();
            byte[] result = new byte[len / 2];
            for (int i = 0; i < len; i += 2) {
                result[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i+1), 16));
            }
            return result;
        }
    }

    private static class TLObjectDeserializer implements JsonSerializer<TLObject> {
        @Override
        public JsonElement serialize(TLObject src, Type typeOfSrc, JsonSerializationContext context) {
            JsonObject jsonObj = new JsonObject();
            final String usualPrefix = "org.telegram.tgnet.";
            final String className = src.getClass().getName();
            final String name;
            if (src instanceof TLMethod || !className.startsWith(usualPrefix)) {
                name = src.getName();
            } else {
                name = className.substring(usualPrefix.length());
            }
            jsonObj.addProperty("_", name);
            try {
                final ArrayList<Field> fields = new ArrayList<>();
                // getFields() returns only the public ones, and the flags of the generated classes are usually private
                for (Class<?> c = src.getClass(); c != null && c != TLObject.class; c = c.getSuperclass()) {
                    for (Field field : c.getDeclaredFields()) {
                        if (Modifier.isPrivate(field.getModifiers()) && field.getName().startsWith("flags")) {
                            fields.add(field);
                        }
                    }
                }
                Collections.addAll(fields, src.getClass().getFields());
                for (Field field : fields) {
                    if (privateFields != null && privateFields.contains(field.getName())) continue;
                    field.setAccessible(true);
                    try {
                        Object value = field.get(src);
                        // Native buffers can already have been returned to their pool.
                        if (value instanceof NativeByteBuffer) {
                            continue;
                        }
                        if (value != null) {
                            Class clazz = value.getClass();
                            if (clazz.isInstance(DispatchQueue.class) || clazz.isInstance(AnimatedFileDrawable.class) || clazz.isInstance(ColorStateList.class) || clazz.isInstance(Context.class)) {
                                continue;
                            }
                        }
                        JsonElement jsonElement = context.serialize(value);
                        jsonObj.add(field.getName(), jsonElement);
                    } catch (IllegalAccessException e) {
                        e.printStackTrace();
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
            return jsonObj;
        }
    }


    private void init() {
        if (initied) {
            return;
        }
        if (initiing) {
            if (BuildConfig.DEBUG_PRIVATE_VERSION) {
                throw new IllegalStateException("double init call");
            }
        }
        initiing = true;

        dateFormat = FastDateFormat.getInstance("dd_MM_yyyy_HH_mm_ss.SSS", Locale.US);
        fileDateFormat = FastDateFormat.getInstance("dd_MM_yyyy_HH_mm_ss", Locale.US);
        String date = fileDateFormat.format(System.currentTimeMillis());
        try {
            File dir = AndroidUtilities.getLogsDir();
            if (dir == null) {
                return;
            }
            currentFile = new File(dir, date + ".txt");
            tlRequestsFile = new File(dir, date + "_mtproto.txt");
        } catch (Exception e) {
            e.printStackTrace();
        }
        try {
            logQueue = new DispatchQueue2("logQueue");
            currentFile.createNewFile();
            FileOutputStream stream = new FileOutputStream(currentFile);
            streamWriter = new OutputStreamWriter(stream);
            streamWriter.write("-----start log " + date + "-----\n");
            streamWriter.flush();

            FileOutputStream tlStream = new FileOutputStream(tlRequestsFile);
            tlStreamWriter = new OutputStreamWriter(tlStream);
            tlStreamWriter.write("-----start log " + date + "-----\n");
            tlStreamWriter.flush();
        } catch (Exception e) {
            e.printStackTrace();
        }
        initied = true;
        lastLogRotation = System.currentTimeMillis();
        if (logQueue != null) {
            logQueue.postRunnable(() -> pruneOldLogs(getMaxLogFiles()));
        }
    }

    public static void ensureInitied() {
        getInstance().init();
    }

    // ZaStoGram — минимальный интервал между ротациями лога, чтобы быстрые
    // переключения фон/передний план (диалоги разрешений, поворот экрана и т.п.)
    // не плодили пустые файлы.
    private final static long MIN_LOG_ROTATION_INTERVAL = 10_000;

    /**
     * ZaStoGram: начинает новый файл лога (и mtproto-лога), закрывая текущий.
     * Вызывается при каждом выходе приложения на передний план, чтобы логи
     * разных запусков не смешивались в одном файле. Защищено от дребезга.
     */
    public static void rotateLog() {
        rotateLog(false);
    }

    public static void rotateLog(boolean force) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        final FileLog instance = getInstance();
        instance.init();
        if (!instance.initied || instance.logQueue == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        synchronized (FileLog.class) {
            if (!force && now - instance.lastLogRotation < MIN_LOG_ROTATION_INTERVAL) {
                return;
            }
            instance.lastLogRotation = now;
        }
        instance.logQueue.postRunnable(() -> instance.rotateLogInternal(force));
    }

    public static File getCurrentLogFile() {
        FileLog instance = Instance;
        return instance != null ? instance.currentFile : null;
    }

    // ZaStoGram — сколько последних файлов логов хранить (0 = без ограничения).
    public static final int DEFAULT_MAX_LOG_FILES = 50;

    public static int getMaxLogFiles() {
        try {
            return ApplicationLoader.applicationContext
                    .getSharedPreferences("systemConfig", Context.MODE_PRIVATE)
                    .getInt("logsMaxFiles", DEFAULT_MAX_LOG_FILES);
        } catch (Exception e) {
            return DEFAULT_MAX_LOG_FILES;
        }
    }

    /**
     * ZaStoGram: удаляет старые файлы логов, оставляя только maxFiles самых свежих.
     * Файлы текущей живой сессии никогда не удаляются. maxFiles &lt;= 0 — без ограничения.
     * Делает только файловые операции — можно вызывать с любого фонового потока.
     */
    public static void pruneOldLogs(int maxFiles) {
        if (maxFiles <= 0) {
            return;
        }
        try {
            File dir = AndroidUtilities.getLogsDir();
            if (dir == null) {
                return;
            }
            File current = getCurrentLogFile();
            String prefix = null;
            if (current != null) {
                String name = current.getName();
                int dot = name.indexOf('.');
                prefix = dot > 0 ? name.substring(0, dot) : name;
            }
            File[] arr = dir.listFiles();
            if (arr == null) {
                return;
            }
            ArrayList<File> all = new ArrayList<>();
            for (File f : arr) {
                if (f != null && f.isFile() && !"logs.zip".equals(f.getName())
                        && !ProcessExitDiagnostics.isCrashReportFile(f)
                        && !org.telegram.zastogram.power.UsageLog.isUsageFile(f)) {
                    all.add(f);
                }
            }
            Collections.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            int kept = 0;
            for (File f : all) {
                if (kept < maxFiles) {
                    kept++;
                    continue;
                }
                if (prefix != null && f.getName().startsWith(prefix)) {
                    continue;
                }
                try {
                    f.delete();
                } catch (Exception ignore) {
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    // Выполняется строго на logQueue, поэтому не конфликтует с записью строк лога.
    private void rotateLogInternal(boolean diagnosticSession) {
        try {
            File dir = AndroidUtilities.getLogsDir();
            if (dir == null) {
                return;
            }
            if (streamWriter != null) {
                try {
                    streamWriter.write("-----end log-----\n");
                    streamWriter.flush();
                    streamWriter.close();
                } catch (Exception ignore) {}
            }
            if (tlStreamWriter != null) {
                try {
                    tlStreamWriter.flush();
                    tlStreamWriter.close();
                } catch (Exception ignore) {}
            }
            String date = fileDateFormat.format(System.currentTimeMillis());
            currentFile = new File(dir, date + ".txt");
            tlRequestsFile = new File(dir, date + "_mtproto.txt");
            currentFile.createNewFile();
            streamWriter = new OutputStreamWriter(new FileOutputStream(currentFile));
            streamWriter.write("-----start log " + date + "-----\n");
            if (diagnosticSession) {
                streamWriter.write(dateFormat.format(System.currentTimeMillis()) + " D proxy_diagnostic_session event=start reason=forced_log_rotation file=" + currentFile.getName() + "\n");
            }
            streamWriter.flush();
            tlStreamWriter = new OutputStreamWriter(new FileOutputStream(tlRequestsFile));
            tlStreamWriter.write("-----start log " + date + "-----\n");
            tlStreamWriter.flush();
            pruneOldLogs(getMaxLogFiles());
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static String getNetworkLogPath() {
        if (!BuildVars.LOGS_ENABLED) {
            return "";
        }
        try {
            File dir = AndroidUtilities.getLogsDir();
            if (dir == null) {
                return "";
            }
            getInstance().networkFile = new File(dir, getInstance().fileDateFormat.format(System.currentTimeMillis()) + "_net.txt");
            return getInstance().networkFile.getAbsolutePath();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return "";
    }

    public static String getTonlibLogPath() {
        if (!BuildVars.LOGS_ENABLED) {
            return "";
        }
        try {
            File dir = AndroidUtilities.getLogsDir();
            if (dir == null) {
                return "";
            }
            getInstance().tonlibFile = new File(dir, getInstance().dateFormat.format(System.currentTimeMillis()) + "_tonlib.txt");
            return getInstance().tonlibFile.getAbsolutePath();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return "";
    }

    private static String sanitizeLogMessage(String message) {
        if (message == null) {
            return "null";
        }
        return message.replace("\n", "\\n").replace("\r", "\\r");
    }

    private static void writeLogLine(final String level, final String message) {
        if (getInstance().streamWriter == null) {
            return;
        }
        getInstance().logQueue.postRunnable(() -> {
            try {
                writeLogLineLocked(level, message);
            } catch (Exception e) {
                e.printStackTrace();
                if (AndroidUtilities.isENOSPC(e)) {
                    LaunchActivity.checkFreeDiscSpaceStatic(1);
                }
            }
        });
    }

    private static void writeExceptionLogLine(final String level, final String message, final Throwable throwable) {
        if (getInstance().streamWriter == null) {
            return;
        }
        getInstance().logQueue.postRunnable(() -> {
            try {
                String stack = throwable == null ? "" : Log.getStackTraceString(throwable);
                writeLogLineLocked(level, message + " " + stack);
            } catch (Exception e) {
                e.printStackTrace();
                if (AndroidUtilities.isENOSPC(e)) {
                    LaunchActivity.checkFreeDiscSpaceStatic(1);
                }
            }
        });
    }

    private static void writeExceptionLogLineSync(final String level, final String message, final Throwable throwable) {
        if (getInstance().streamWriter == null) {
            return;
        }
        try {
            String stack = throwable == null ? "" : Log.getStackTraceString(throwable);
            writeLogLineLocked(level, message + " " + stack);
        } catch (Throwable writeError) {
            Log.e(tag, "failed to persist fatal exception", writeError);
        }
    }

    /** Writes evidence which must survive another early process death before logQueue drains. */
    public static void persistDiagnostic(final String message) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        ensureInitied();
        Log.d(tag, message);
        synchronized (FileLog.class) {
            try {
                writeLogLineLocked("D", message);
                if (getInstance().streamWriter != null) {
                    getInstance().streamWriter.flush();
                    lastStreamFlushMs = System.currentTimeMillis();
                }
            } catch (Throwable writeError) {
                Log.e(tag, "failed to persist diagnostic", writeError);
            }
        }
    }

    private static long lastStreamFlushMs;

    private static synchronized void writeLogLineLocked(String level, String message) throws IOException {
        String line = getInstance().dateFormat.format(System.currentTimeMillis()) + " " + level + "/tmessages: " + sanitizeLogMessage(message);
        getInstance().streamWriter.write(line);
        getInstance().streamWriter.write('\n');
        // Per-line flush turns a log burst into one syscall per line and dominated the 30.06
        // firehose. Errors still hit disk immediately (crash evidence); debug/warning lines ride
        // the writer buffer and flush at most once per second, so a hard kill loses <=1s of tail.
        long now = System.currentTimeMillis();
        if ("E".equals(level) || "FATAL".equals(level) || now - lastStreamFlushMs >= 1000) {
            getInstance().streamWriter.flush();
            lastStreamFlushMs = now;
        }
    }

    public static void e(final String message, final Throwable exception) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        ensureInitied();
        Log.e(tag, message, exception);
        writeExceptionLogLine("E", message, exception);
    }

    public static void e(final String message) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        if (message != null && message.startsWith("FileStreamLoadOperation ")) { // ZaStoGram: the life of a video stream is not an error
            d(message);
            return;
        }
        ensureInitied();
        Log.e(tag, message);
        writeLogLine("E", message);
    }

    public static void e(final Throwable e) {
        e(e, true);
    }

    public static void e(final Throwable e, boolean logToAppCenter) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        if (BuildVars.DEBUG_VERSION && needSent(e) && logToAppCenter) {
            AndroidUtilities.appCenterLog(e);
        }
        if (BuildVars.DEBUG_VERSION && e.getMessage() != null && e.getMessage().contains("disk image is malformed") && !databaseIsMalformed) {
            FileLog.d("copy malformed files");
            databaseIsMalformed = true;
            File filesDir = ApplicationLoader.getFilesDirFixed();
            filesDir = new File(filesDir, "malformed_database/");
            filesDir.mkdirs();
            ArrayList<File> malformedFiles = MessagesStorage.getInstance(UserConfig.selectedAccount).getDatabaseFiles();
            for (int i = 0; i < malformedFiles.size(); i++) {
                try {
                    AndroidUtilities.copyFile(malformedFiles.get(i), new File(filesDir, malformedFiles.get(i).getName()));
                } catch (IOException ex) {
                    FileLog.e(ex);
                }
            }
        }
        ensureInitied();
        e.printStackTrace();
        if (getInstance().streamWriter != null) {
            writeExceptionLogLine("E", String.valueOf(e), e);
        } else {
            e.printStackTrace();
        }
    }

    public static void fatal(final Throwable e) {
        fatal(e, true);
    }

    private static long dumpedHeap;
    public void dumpMemory(boolean force) {
        if (!force && System.currentTimeMillis() - dumpedHeap < 30_000) return;
        dumpedHeap = System.currentTimeMillis();
        try {
            Debug.dumpHprofData(new File(AndroidUtilities.getLogsDir(), getInstance().dateFormat.format(System.currentTimeMillis()) + "_heap.hprof").getAbsolutePath());
        } catch (Exception e2) {
            FileLog.e(e2);
        }
    }

    public static void dumpANR() {
        StringBuilder sb = new StringBuilder();
        Map<Thread, StackTraceElement[]> allThreads = Thread.getAllStackTraces();

        for (Map.Entry<Thread, StackTraceElement[]> entry : allThreads.entrySet()) {
            Thread thread = entry.getKey();
            StackTraceElement[] stackTrace = entry.getValue();

            sb.append("Thread: ").append(thread.getName()).append("\n");
            for (StackTraceElement element : stackTrace) {
                sb.append("\tat ").append(element).append("\n");
            }
            sb.append("\n\n");
        }

        FileLog.e("ANR thread dump\n" + sb.toString());
        // No automatic heap dump here: writing a 150 MB hprof suspends the
        // whole VM for seconds on top of the freeze being reported (users saw
        // it as the app dying) and bloated log archives to ~50 MB. The thread
        // dump above is what explains an ANR; a heap dump stays available
        // from the debug menu.
    }

    public static void fatal(final Throwable e, boolean logToAppCenter) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        if (logToAppCenter && BuildVars.DEBUG_VERSION && needSent(e)) {
            AndroidUtilities.appCenterLog(e);
        }
        ensureInitied();
        e.printStackTrace();
        if (getInstance().streamWriter != null) {
            // An uncaught-exception handler cannot rely on logQueue: Android may terminate the
            // process immediately after the handler returns. Persist and flush on this thread.
            writeExceptionLogLineSync("FATAL", String.valueOf(e), e);
            // HPROF generation is deliberately private-debug only. Trying to dump a production
            // 128 MiB heap after OutOfMemoryError can erase the compact evidence and worsen death.
            if (e instanceof OutOfMemoryError && BuildVars.DEBUG_PRIVATE_VERSION
                    && !DeviceResourcePolicy.isConstrainedDevice()) {
                getInstance().dumpMemory(false);
            }
            if (BuildVars.DEBUG_PRIVATE_VERSION) {
                System.exit(2);
            }
        } else {
            e.printStackTrace();
            if (BuildVars.DEBUG_PRIVATE_VERSION) {
                System.exit(2);
            }
        }
    }

    private static boolean needSent(Throwable e) {
        if (e instanceof InterruptedException || e instanceof MediaCodecVideoConvertor.ConversionCanceledException || e instanceof IgnoreSentException) {
            return false;
        }
        return true;
    }

    /** Lines that say nothing and come by the thousand: one per every picture shown, one per every update behind a gap. */
    private static boolean isNoise(String message) {
        return message.startsWith("get file path ") || message.startsWith("HOLE IN CHANNEL ") && message.endsWith("will wait more time");
    }

    public static void d(final String message) {
        if (!BuildVars.LOGS_ENABLED || message != null && isNoise(message)) {
            return;
        }
        ensureInitied();
        Log.d(tag, message);
        writeLogLine("D", message);
    }

    public static void w(final String message) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        ensureInitied();
        Log.w(tag, message);
        writeLogLine("W", message);
    }

    public static void cleanupLogs() {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        try {
            // Keep prior sessions: they contain the fatal tail which the next process must export.
            // Size remains bounded by the existing user-configurable retention limit.
            pruneOldLogs(getMaxLogFiles());
        } catch (Throwable e) {
            Log.w(tag, "failed to prune log files", e);
        }
    }

    public static class IgnoreSentException extends Exception{

        public IgnoreSentException(String e) {
            super(e);
        }

    }
}
