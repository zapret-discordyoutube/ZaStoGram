package org.telegram.zastogram.pathtest;

/**
 * JNI bridge of the native probe (jni/zsg_net/tgnet/pathtest). Registered from TgNetWrapper.cpp, so the library is already
 * loaded by the time any of these is called.
 */
public final class PathTestNative {

    private PathTestNative() {
    }

    public static final int KIND_NAIVE = 1;
    public static final int KIND_WSS_OFFICIAL = 2;
    public static final int KIND_FAKETLS = 3;
    public static final int KIND_CONTROL = 4;

    /**
     * One attempt through the REAL client code. {@code address} is a numeric address the caller resolved,
     * {@code name} the SNI / proxy host, {@code profile} the FakeTLS profile id (or the DC id for the official WSS
     * route). Returns {@code class=...;tcp_ms=...;ttfb_ms=...;total_ms=...;app=...;detail=...}.
     */
    public static native String native_attempt(int kind, String address, int port, String name, int profile,
                                               int timeoutMs, int afterTlsMs);

    /** {@code connect_host|port|domain|kind} of the route the client would take to this DC now, or empty. */
    public static native String native_describeOfficial(int dcId);

    /** {@code default=3;1:firefox:0,2:android_chrome:1,...}: every FakeTLS profile, "withheld" flag last. */
    public static native String native_fakeTlsProfiles();
}
