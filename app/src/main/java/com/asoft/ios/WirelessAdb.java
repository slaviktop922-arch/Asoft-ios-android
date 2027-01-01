package com.asoft.ios;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;

/**
 * The app's own adb connection to this phone, over Android 11's Wireless debugging (as Shizuku does it): once
 * the user has paired the app (WadbPairService: the code from Settings' pairing dialog), the app connects to
 * adbd's port on this very phone with its own key and runs commands in adb's shell (uid 2000). What that is
 * for: "am kill-all" while iOS runs (MemoryCleaner). Android 14 and later let an app end only its own
 * background processes, and without the room iOS's 4 to 8 GB make Android end this app, iOS with it.
 *
 * adbd picks a new port every time Wireless debugging is switched on, and says so only over mDNS on the Wi-Fi
 * (AdbMdns): the last port is tried first, then the announcement. After a restart of the phone Wireless
 * debugging is off until the user turns it on again; the pairing itself stays (Settings lists the key under
 * "Paired devices" until it is removed there).
 */
final class WirelessAdb {
    private static final String PREFS = "asoft", PAIRED = "wadb-paired", PORT = "wadb-port", HOST = "wadb-host", REFUSED = "wadb-refused";
    private static final Object LOCK = new Object();
    /**
     * Written under LOCK only; read without it by {@link #connected()}, which the settings screen asks every 1.5 s
     * on the main thread while shell() may hold LOCK for 12 s and more (A#234, A#297: ANR).
     */
    private static volatile AdbConnection conn;
    /** Why the last try to connect failed, in the screen's words; null after one that worked. */
    static volatile String lastError;
    /** How long a call looks for adbd's port over mDNS when the last one no longer answers (a caller can allow less). */
    static final int SEARCH_MS = 6_000;
    /** Counts the pairings made and forgotten, so a memory of a failed try (HostedAdbReach.Memo) does not outlive a new pairing. */
    private static volatile int epoch;

    private WirelessAdb() {}

    static int epoch() {
        return epoch;
    }

    /**
     * Whether the phone is connected to a Wi-Fi network, which Wireless debugging needs (adbd announces its port on it, and Android
     * turns Wireless debugging off with it): 1 yes, 0 no, -1 cannot tell. No network call; the app declares ACCESS_NETWORK_STATE.
     */
    @SuppressWarnings("deprecation")
    static int wifiConnected(Context c) {
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm == null) {
                return -1;
            }
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return 1;
                }
            }
            return 0;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** Wireless debugging came with Android 11. */
    static boolean supported() {
        return Build.VERSION.SDK_INT >= 30;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static File dir(Context c) {
        return new File(c.getNoBackupFilesDir(), "adb");
    }

    static boolean paired(Context c) {
        return supported() && prefs(c).getBoolean(PAIRED, false);
    }

    /** The phone no longer takes the key (the pairing was removed in Settings): pairing again is the way on. */
    static boolean refused(Context c) {
        return prefs(c).getBoolean(REFUSED, false);
    }

    /** The name Settings lists the key under ("Paired devices"). */
    static String name(Context c) {
        return c.getPackageName().endsWith(".dev") ? "ASoftware-iOS-dev" : "ASoftware-iOS";
    }

    /**
     * Wireless debugging's switch, when Android lets the app read it: 1 on, 0 off, -1 unknown. (Wi-Fi off turns
     * it off too.)
     */
    static int switchedOn(Context c) {
        try {
            return android.provider.Settings.Global.getInt(c.getContentResolver(), "adb_wifi_enabled", 0) != 0 ? 1 : 0;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** The phone's "adb_wifi_enabled" setting as it stands, null when it cannot be read or is not there. */
    private static String setting(Context c) {
        try {
            return android.provider.Settings.Global.getString(c.getContentResolver(), "adb_wifi_enabled");
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** True only when @setting ("adb_wifi_enabled") says off: a missing or unreadable setting is not "off". */
    static boolean knownOff(String setting) {
        return setting != null && setting.trim().equals("0");
    }

    /**
     * Pairs the app's key with the pairing dialog at @port of this phone, with its six digits. Throws
     * AdbPairing.WrongCode for a code that did not match (the dialog is gone then: the next try needs a new one).
     */
    static void pair(Context c, String host, int port, String code) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("the pairing service's device address was not resolved; reopen the pairing dialog");
        }
        AdbKey key;
        try {
            key = AdbKey.of(dir(c));
        } catch (GeneralSecurityException e) {
            throw new IOException("no adb key: " + e.getMessage(), e);
        }
        String id = AdbPairing.pair(key, name(c), host, port, code);
        prefs(c).edit().putBoolean(PAIRED, true).putBoolean(REFUSED, false).putString(HOST, host).commit();
        epoch++;
        AppLog.note(c, "wireless adb: paired with this phone (" + id + ") as " + name(c));
        synchronized (LOCK) {
            close();
        }
    }

    /** Compatibility entry point: resolve the pairing service instead of assuming that adbd listens on loopback. */
    static void pair(Context c, int port, String code) throws IOException {
        AdbMdns.Endpoint endpoint = AdbMdns.findEndpoint(c, AdbMdns.PAIRING, SEARCH_MS);
        if (endpoint == null) {
            throw new IOException("the pairing service's device address was not found over mDNS");
        }
        pair(c, AdbMdns.hostText(endpoint.host), port > 0 ? port : endpoint.port, code);
    }

    /** Forgets the pairing on the app's side: the key is deleted. Settings keeps its entry until removed there. */
    static void unpair(Context c) {
        synchronized (LOCK) {
            close();
            AdbKey.delete(dir(c));
            prefs(c).edit().remove(PAIRED).remove(PORT).remove(HOST).remove(REFUSED).commit();
            lastError = null;
            epoch++;
        }
        AppLog.note(c, "wireless adb: unpaired (the app's key is deleted)");
    }

    private static void close() {
        AdbConnection k = conn;
        if (k != null) {
            conn = null;
            k.close();
        }
    }

    /** Never waits for LOCK: the main thread asks it (showSettings, status). */
    static boolean connected() {
        AdbConnection k = conn;
        return k != null && !k.closed();
    }

    /** The open connection, or a new one: the last port first, then the one adbd announces now (looked for up to @searchMs). */
    private static AdbConnection connection(Context c, int searchMs) throws IOException {
        if (conn != null && !conn.closed()) {
            return conn;
        }
        conn = null;
        AdbKey key;
        try {
            key = AdbKey.of(dir(c));
        } catch (GeneralSecurityException e) {
            throw new IOException("no adb key: " + e.getMessage(), e);
        }
        int last = prefs(c).getInt(PORT, -1);
        String lastHost = prefs(c).getString(HOST, "");
        if (last > 0 && !lastHost.isEmpty()) {
            try {
                conn = AdbConnection.open(key, lastHost, last, 3_000);
                return conn;
            } catch (AdbConnection.NotPaired e) {
                throw e;
            } catch (IOException e) {
                // Wireless debugging was switched off and on since: resolve its current address and port
            }
        }
        // Known to be off (after a phone restart, until the user turns it on again): no announcement will come, so
        // the mDNS wait is skipped (the idea came from a fork, Palexi-Debug 4dd069a). Unknown is not off.
        if (knownOff(setting(c))) {
            throw new IOException("Wireless debugging is off (Settings > Developer options)");
        }
        AdbMdns.Endpoint endpoint = AdbMdns.findEndpoint(c, AdbMdns.CONNECT, searchMs);
        if (endpoint == null) {
            throw new IOException(switchedOn(c) == 0 ? "Wireless debugging is off (Settings > Developer options)"
                    : "Wireless debugging's device address and port were not found: is it on, and the phone on Wi-Fi?");
        }
        String host = AdbMdns.hostText(endpoint.host);
        conn = AdbConnection.open(key, host, endpoint.port, 5_000);
        prefs(c).edit().putString(HOST, host).putInt(PORT, endpoint.port).apply();
        return conn;
    }

    /**
     * Runs @command in adb's shell on this phone and returns what it printed. Not on the UI thread: a first
     * call looks for adbd's port (up to 6 s). Throws when the app is not paired, the phone refuses the key, or
     * Wireless debugging is off.
     */
    static String shell(Context c, String command, int timeoutMs) throws IOException {
        return shell(c, command, timeoutMs, SEARCH_MS);
    }

    /**
     * As above, with the port search limited to @searchMs. A call that finds no way in (no port announced, a port that does not
     * answer) fails after one search: a second one right after would find the same at the same cost (it was two, 12 s, before).
     */
    static String shell(Context c, String command, int timeoutMs, int searchMs) throws IOException {
        if (!paired(c)) {
            throw new IOException("not paired");
        }
        synchronized (LOCK) {
            IOException failed = null;
            for (int i = 0; i < 2; i++) {
                boolean reused = connected();
                boolean opened = false;
                try {
                    AdbConnection k = connection(c, searchMs);
                    opened = true;
                    String out = k.shell(command, timeoutMs);
                    lastError = null;
                    if (refused(c)) {
                        prefs(c).edit().putBoolean(REFUSED, false).apply();
                    }
                    return out;
                } catch (AdbConnection.NotPaired e) {
                    close();
                    prefs(c).edit().putBoolean(REFUSED, true).apply();
                    lastError = "This phone no longer accepts the app's key: pair again";
                    throw e;
                } catch (IOException e) {
                    close();
                    failed = e;
                    if (!opened || !reused) {
                        // no way in, or a connection made just now failed: another one finds the same
                        break;
                    }
                    // a connection from before Wireless debugging was switched off and on: once more, a new one
                }
            }
            lastError = failed.getMessage();
            throw failed;
        }
    }

    /** One line for the screen: the pairing and the connection as they are now. */
    static String status(Context c) {
        if (!supported()) {
            return "Needs Android 11 or later";
        }
        if (!paired(c)) {
            return "Not paired";
        }
        if (refused(c)) {
            return "Paired, but the phone no longer accepts the key: pair again";
        }
        if (connected()) {
            return "Paired and connected";
        }
        if (switchedOn(c) == 0) {
            return "Paired; Wireless debugging is off now";
        }
        String e = lastError;
        return "Paired" + (e == null ? "" : "; not connected: " + e);
    }
}
