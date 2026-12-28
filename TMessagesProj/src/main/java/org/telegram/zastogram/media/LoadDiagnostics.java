package org.telegram.zastogram.media;

import android.text.TextUtils;

import org.telegram.messenger.FileLoadOperation;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.SecureDocument;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.WebFile;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** What happened to the last file loads of an account; shown in the technical info of a message. */
public final class LoadDiagnostics {

    public static final int ERROR_INVALID_LOCATION = 2;
    private static final int KEPT_FILES = 128;
    private static final int WAIT_MS = 750;

    private final Utilities.CallbackReturn<String, FileLoadOperation> activeOperations;
    private final LinkedHashMap<String, String> recent = new LinkedHashMap<String, String>(KEPT_FILES, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > KEPT_FILES;
        }
    };

    public LoadDiagnostics(Utilities.CallbackReturn<String, FileLoadOperation> activeOperations) {
        this.activeOperations = activeOperations;
    }

    /** Every avatar and sticker comes here, so only a short line is kept. */
    public void onFinished(String fileName, FileLoadOperation operation) {
        if (!TextUtils.isEmpty(fileName) && operation != null) {
            put(fileName, "event: finished\nfile_key: " + fileName + "\ncurrent_dc: " + operation.getDiagnosticDatacenterId() + "\ntotal_bytes: " + operation.totalBytesCount);
        }
    }

    public void onFailed(String fileName, FileLoadOperation operation, int reason) {
        if (TextUtils.isEmpty(fileName) || operation == null) {
            return;
        }
        try {
            put(fileName, operation.getDiagnosticSnapshot("failed(reason=" + reason + ")"));
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    private void put(String fileName, String snapshot) {
        synchronized (recent) {
            recent.put(fileName, snapshot);
        }
    }

    public String get(String fileName) {
        if (TextUtils.isEmpty(fileName)) {
            return "none (file key unavailable)";
        }
        return onStageQueue(() -> {
            FileLoadOperation operation = activeOperations.run(fileName);
            if (operation != null) {
                try {
                    return operation.getDiagnosticSnapshot("active");
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
            synchronized (recent) {
                String snapshot = recent.get(fileName);
                return snapshot != null ? snapshot : "none (no active or recent operation)";
            }
        }, "snapshot_timeout");
    }

    /** The datacenter a file is being loaded from, 0 when it is not being loaded. */
    public int getDatacenterId(String fileName) {
        if (TextUtils.isEmpty(fileName)) {
            return 0;
        }
        return onStageQueue(() -> {
            FileLoadOperation operation = activeOperations.run(fileName);
            return operation != null ? operation.getDiagnosticDatacenterId() : 0;
        }, 0);
    }

    /** The operations live on stageQueue; a busy queue must not freeze the screen that asks. */
    private static <T> T onStageQueue(Utilities.Callback0Return<T> read, T onTimeout) {
        if (Thread.currentThread() == Utilities.stageQueue) {
            return read.run();
        }
        Object[] result = new Object[1];
        CountDownLatch ready = new CountDownLatch(1);
        Utilities.stageQueue.postRunnable(() -> {
            try {
                result[0] = read.run();
            } finally {
                ready.countDown();
            }
        });
        try {
            if (ready.await(WAIT_MS, TimeUnit.MILLISECONDS) && result[0] != null) {
                //noinspection unchecked
                return (T) result[0];
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return onTimeout;
    }

    public static boolean isInvalidName(String fileName) {
        return TextUtils.isEmpty(fileName) || fileName.contains("" + Integer.MIN_VALUE) || fileName.startsWith("0_0");
    }

    public void onInvalidLocation(String fileName, TLRPC.Document document, SecureDocument secureDocument, WebFile webDocument, TLRPC.TL_fileLocationToBeDeprecated location, ImageLocation imageLocation) {
        FileLog.e((document != null && fileName.startsWith("0_0") ? "file_loader_missing_hash" : "file_loader_invalid_location")
                + " fileName=" + fileName
                + " document=" + safeDocInfo(document)
                + " location=" + safeLocationInfo(secureDocument, webDocument, location, imageLocation));
        if (!TextUtils.isEmpty(fileName)) {
            put(fileName, "event: invalid_location\nfile_key: " + fileName + "\nlast_error: invalid media location");
        }
    }

    private static String safeDocInfo(TLRPC.Document document) {
        if (document == null) {
            return "null";
        }
        String documentName = FileLoader.getDocumentFileName(document);
        return "{class=" + document.getClass().getSimpleName()
                + " id=" + document.id
                + " dc=" + document.dc_id
                + " size=" + document.size
                + " mime=" + document.mime_type
                + " name=" + (documentName != null ? documentName : "")
                + " accessHashSet=" + (document.access_hash != 0)
                + " fileReferenceBytes=" + (document.file_reference != null ? document.file_reference.length : -1)
                + "}";
    }

    private static String safeLocationInfo(SecureDocument secureDocument, WebFile webDocument, TLRPC.TL_fileLocationToBeDeprecated location, ImageLocation imageLocation) {
        if (location != null) {
            return "{type=fileLocation dc=" + location.dc_id + " volume=" + location.volume_id + " local=" + location.local_id + "}";
        } else if (secureDocument != null && secureDocument.secureFile != null) {
            return "{type=secureDocument dc=" + secureDocument.secureFile.dc_id + " id=" + secureDocument.secureFile.id + "}";
        } else if (webDocument != null) {
            return "{type=webDocument urlHash=" + Utilities.MD5(webDocument.url) + " size=" + webDocument.size + "}";
        } else if (imageLocation != null) {
            return "{type=imageLocation dc=" + imageLocation.dc_id + " documentId=" + imageLocation.documentId + " photoId=" + imageLocation.photoId + " size=" + imageLocation.currentSize + " imageType=" + imageLocation.imageType + "}";
        }
        return "null";
    }

    public static void append(StringBuilder result, String key, Object value) {
        if (result.length() > 0) {
            result.append('\n');
        }
        result.append(key).append(": ").append(value != null ? value : "null");
    }

    public static String connectionType(int value) {
        int lane = value & 0x0000ffff;
        String name;
        if (lane == ConnectionsManager.ConnectionTypeDownload) {
            name = "download";
        } else if (lane == ConnectionsManager.ConnectionTypeUpload) {
            name = "upload";
        } else if (lane == ConnectionsManager.ConnectionTypeGeneric) {
            name = "generic";
        } else {
            name = "type_" + lane;
        }
        return name + "(" + value + ")";
    }

    public static String fileReference(byte[] reference) {
        return reference == null ? "none" : "bytes=" + reference.length + ",sha256=" + Utilities.bytesToHex(Utilities.computeSHA256(reference));
    }
}
