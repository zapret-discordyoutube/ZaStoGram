package org.telegram.zastogram.net;

import android.os.SystemClock;
import android.text.TextUtils;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

import java.util.HashMap;

/** Log lines about answers of the server that could not be parsed. */
public final class TlParseLog {

    private TlParseLog() {
    }

    private static final long TL_UNMAPPED_CONSTRUCTOR_LOG_INTERVAL_MS = 30_000;
    private static final long TL_UNMAPPED_SUMMARY_INTERVAL_MS = 60_000;
    private static final HashMap<Integer, UnmappedConstructorStats> unmappedConstructorStats = new HashMap<>();

    private static class UnmappedConstructorStats {
        long lastLogTime;
        long lastSummaryTime;
        int count;
    }

    public static void logTlDebugUnmappedConstructor(int constructor) {
        if (!BuildVars.LOGS_ENABLED) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        UnmappedConstructorStats stats = unmappedConstructorStats.get(constructor);
        if (stats == null) {
            stats = new UnmappedConstructorStats();
            unmappedConstructorStats.put(constructor, stats);
        }
        stats.count++;
        if (stats.lastLogTime == 0 || now - stats.lastLogTime >= TL_UNMAPPED_CONSTRUCTOR_LOG_INTERVAL_MS) {
            stats.lastLogTime = now;
            FileLog.d(String.format("tl_debug_unmapped_constructor constructor=0x%x context=java_parser action=ignored", constructor));
        }
        if (stats.lastSummaryTime == 0) {
            stats.lastSummaryTime = now;
            return;
        }
        if (now - stats.lastSummaryTime >= TL_UNMAPPED_SUMMARY_INTERVAL_MS) {
            FileLog.d(String.format("tl_debug_unmapped_summary constructor=0x%x count=%d", constructor, stats.count));
            stats.lastSummaryTime = now;
            stats.count = 0;
        }
    }

    public static void logTlParseExceptionContext(TLObject request, Throwable error, int constructor, int requestToken, long requestMsgId, int connectionType, int dcId, int responseSize, boolean dropAnswer) {
        StringBuilder builder = new StringBuilder(dropAnswer ? "tl_parse_drop_answer_ignored" : "tl_parse_exception_context");
        builder.append(" raw_constructor=0x").append(Integer.toHexString(constructor));
        builder.append(" expected_response=").append(expectedResponseType(request));
        builder.append(" request=").append(request == null ? "null" : request.getClass().getSimpleName());
        builder.append(" request_token=").append(requestToken);
        builder.append(" request_msg_id=0x").append(Long.toHexString(requestMsgId));
        builder.append(" conType=").append(connectionType);
        builder.append(" dc=").append(dcId);
        builder.append(" response_size=").append(responseSize);
        builder.append(" ").append(fileRequestContext(request));
        builder.append(" error=").append(error == null ? "null" : error.getClass().getSimpleName());
        String message = error == null ? null : error.getMessage();
        if (!TextUtils.isEmpty(message)) {
            builder.append(" message=").append(message.replace(' ', '_'));
        }
        if (dropAnswer) {
            builder.append(" action=ignored");
            FileLog.d(builder.toString());
        } else {
            FileLog.e(builder.toString());
        }
    }

    private static String expectedResponseType(TLObject request) {
        if (request instanceof TLMethod_upload_getFile) {
            return "TLGen_upload_File{0x96a18d5,0xf18cda44}";
        }
        if (request instanceof TLMethod_upload_getCdnFile) {
            return "TLGen_upload_CdnFile{0xa99fca4f,0xeea8e46e}";
        }
        if (request instanceof TLMethod_upload_getFileHashes) {
            return "Vector<TL_fileHash>";
        }
        if (request instanceof TLMethod_upload_getCdnFileHashes) {
            return "Vector<TL_fileHash>";
        }
        return request == null ? "unknown" : request.getClass().getName() + ".deserializeResponse";
    }

    private static String fileRequestContext(TLObject request) {
        if (request instanceof TLMethod_upload_getFile) {
            TLMethod_upload_getFile getFile = (TLMethod_upload_getFile) request;
            return "file=" + inputFileLocationContext(getFile.location)
                    + " offset=" + getFile.offset
                    + " limit=" + getFile.limit
                    + " precise=" + getFile.precise
                    + " cdn_supported=" + getFile.cdn_supported;
        }
        if (request instanceof TLMethod_upload_getCdnFile) {
            TLMethod_upload_getCdnFile getCdnFile = (TLMethod_upload_getCdnFile) request;
            return "file=cdn_token:" + (getCdnFile.file_token == null ? 0 : getCdnFile.file_token.length)
                    + " offset=" + getCdnFile.offset
                    + " limit=" + getCdnFile.limit;
        }
        return "file=unknown offset=unknown limit=unknown";
    }

    private static String inputFileLocationContext(TLGen_InputFileLocation location) {
        if (location == null) {
            return "null";
        }
        StringBuilder builder = new StringBuilder(location.getClass().getSimpleName());
        if (location.id != 0) {
            builder.append(":id=").append(location.id);
        }
        if (location.volume_id != 0 || location.local_id != 0) {
            builder.append(":volume=").append(location.volume_id).append(":local=").append(location.local_id);
        }
        if (!TextUtils.isEmpty(location.thumb_size)) {
            builder.append(":thumb=").append(location.thumb_size);
        }
        return builder.toString();
    }
}
