package org.telegram.zastogram.pathtest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Stable masked ids for the "Check connection" log, and the one rule that keeps secrets out of it.
 *
 * The id is {@code ep-} plus the first 8 hex digits of SHA-256 over {@code host:port} (host lower-cased). It uses
 * NOTHING else: no secret, no user name, no password. It is the same on every device and in every run, so the owner
 * can compare the phone's log with the PC's log of the same host without either log naming it. (A host name can be
 * guessed and hashed by someone who already has a candidate; that is the accepted price of a stable id, and the real
 * name only goes into the file when the owner ticks it for that run.)
 *
 * Pure Java on purpose: no Android classes, so it runs in the JVM unit tests.
 */
public final class PathTestIds {

    private PathTestIds() {
    }

    public static String hostId(String host, int port) {
        String normalized = (host == null ? "" : host.trim().toLowerCase(Locale.ROOT)) + ":" + port;
        return "ep-" + sha256Hex(normalized).substring(0, 8);
    }

    /**
     * Closed vocabulary for every free-text field that reaches the log (result detail, phase, profile name).
     * Anything else is replaced, so a secret or a user name that somehow reached a detail cannot be written.
     * Lower-case letters, digits and {@code _ . : = -}, at most 48 characters.
     */
    private static final Pattern SAFE_TOKEN = Pattern.compile("[a-z0-9_.:=-]{0,48}");
    /** A hex or base64 secret is one long run of letters and digits; a diagnostic word is short and has separators. */
    private static final Pattern LONG_RUN = Pattern.compile("[a-z0-9]{15,}");
    /** Real details carry small numbers (a status, a millisecond count), never a long digit string. */
    private static final Pattern LONG_DIGITS = Pattern.compile("[0-9]{7,}");

    public static String safeToken(String value) {
        if (value == null) {
            return "";
        }
        if (!SAFE_TOKEN.matcher(value).matches()
                || LONG_RUN.matcher(value).find()
                || LONG_DIGITS.matcher(value).find()) {
            return "redacted";
        }
        return value;
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                out.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
