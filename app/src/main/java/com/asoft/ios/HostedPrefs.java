package com.asoft.ios;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * The hosted XNU mode's few settings (iOS 27 or macOS without root: HostedService, HostedRun). Pure numbers apart from the
 * preference files, so they are unit-tested (HostedRunTest). Where a setting lives: a system's own lines (its last end, run
 * marker, screen quality) in its file ({@link HostedSystem#prefs}); the RAM choice, and the size a new store gets, in iOS 27's
 * (the other systems' RAM choices are in their own files, and macOS's store size comes from its manifest); the small window's switches in the shared file (HostedShared).
 */
final class HostedPrefs {
    private HostedPrefs() {}

    private static final String PREFS = "hosted27";
    private static final String KEY_RAM = "ram-mib";

    /** What iOS 27's guest may be given (MiB); every system's list is in HostedRam. 4096 is what the S25 runs measured used. */
    static final int[] RAM_CHOICES_MIB = HostedRam.IOS27;
    static final int DEFAULT_RAM_MIB = HostedSystem.IOS27.ramMiB;

    /** @mib when it is one of iOS 27's choices, else its default. */
    static int clampRam(int mib) {
        return HostedRam.clamp(HostedSystem.IOS27, mib);
    }

    /** iOS 27's guest RAM: {@link #ramMiB(Context, HostedSystem)}. */
    static int ramMiB(Context c) {
        return ramMiB(c, HostedSystem.IOS27);
    }

    /**
     * @s's guest RAM: the stored choice while @s still offers it and it fits this phone, else what this phone gets while none is
     * chosen ({@link HostedRam#defaultFor}). The choice is stored in @s's own file under one key, which for iOS 27 is the file
     * and the key it always used.
     */
    static int ramMiB(Context c, HostedSystem s) {
        return HostedRam.resolve(s, p(c, s).getInt(KEY_RAM, 0), totalMem(c));
    }

    /** What this phone gets for iOS 27 while none is chosen. */
    static int ramDefault(Context c) {
        return ramDefault(c, HostedSystem.IOS27);
    }

    /** What this phone gets for @s while none is chosen ({@link HostedRam#defaultFor} of ActivityManager's totalMem). */
    static int ramDefault(Context c, HostedSystem s) {
        return HostedRam.defaultFor(s, totalMem(c));
    }

    /** The phone's total memory (ActivityManager's totalMem); 0 when it cannot be read. */
    static long totalMem(Context c) {
        android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return 0;
        }
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem;
    }

    /** The iOS 27 menu's line for the guest RAM: "iOS 27's memory: 4 GB…". */
    static String ramMenu(int mib) {
        return HostedRam.menu(HostedSystem.IOS27, mib);
    }

    /**
     * One choice of the memory list: the size, then what sets it apart. Less than this phone's default leaves Android more;
     * more can have Android close iOS. (HostedRam.label adds the fit and "not tried on a phone yet".)
     */
    static String ramLabel(int mib, int defaultMiB) {
        return mib / 1024 + " GB (" + HostedRam.relation("iOS", mib, defaultMiB) + ")";
    }

    /** The run lines and the store size of @s live in its own preference file (iOS 27's is "hosted27"). */
    private static android.content.SharedPreferences p(Context c, HostedSystem s) {
        return c.getSharedPreferences(s.prefs, Context.MODE_PRIVATE);
    }

    static void setRamMiB(Context c, int mib) {
        setRamMiB(c, HostedSystem.IOS27, mib);
    }

    static void setRamMiB(Context c, HostedSystem s, int mib) {
        p(c, s).edit().putInt(KEY_RAM, HostedRam.clamp(s, mib)).apply();
    }

    private static final String KEY_DATA_GIB = "data-gib";

    /** The disk size a new Data store gets (HostedData.SIZES_GIB), in GiB; a store that is there keeps its own. */
    static int dataGib(Context c) {
        return dataGib(c, HostedSystem.IOS27);
    }

    static int dataGib(Context c, HostedSystem s) {
        return HostedData.sizeGib(p(c, s).getInt(KEY_DATA_GIB, HostedData.DEFAULT_GIB));
    }

    static void setDataGib(Context c, int gib) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_DATA_GIB, HostedData.sizeGib(gib)).apply();
    }

    private static final String KEY_LAST_END = "last-end", KEY_LAST_END_AT = "last-end-at";

    /**
     * How the last run ended and when (epoch ms), kept because Android often ends the app's own process right after the guest
     * ended in the background, and the panel's line went with it.
     */
    static void setLastEnd(Context c, String text, long atMs) {
        setLastEnd(c, HostedSystem.IOS27, text, atMs);
    }

    static void setLastEnd(Context c, HostedSystem s, String text, long atMs) {
        // commit, not apply: the run thread calls this and Android often ends the process right after, which would lose an apply;
        // the run marker goes in the same edit, so a line and a marker are never both there for one run
        p(c, s).edit().putString(KEY_LAST_END, text).putLong(KEY_LAST_END_AT, atMs)
                .remove(KEY_RUN_AT).remove(KEY_RUN_LIMIT).commit();
    }

    private static final String KEY_RUN_AT = "run-at", KEY_RUN_LIMIT = "run-limit";

    /**
     * The run marker: written (commit) right after xnuhost was spawned, with when (epoch ms) and the limit state's name, and
     * cleared by {@link #setLastEnd}. A marker that is still there when the app finds no run means the run ended without the app
     * seeing it (HostedService.settleUnseenEnd).
     */
    static void setRunStarted(Context c, long atMs, String limitState) {
        setRunStarted(c, HostedSystem.IOS27, atMs, limitState);
    }

    static void setRunStarted(Context c, HostedSystem s, long atMs, String limitState) {
        p(c, s).edit().putLong(KEY_RUN_AT, atMs).putString(KEY_RUN_LIMIT, limitState).commit();
    }

    /** When the marked run started (epoch ms); 0 when there is no marker. */
    static long runStartedAt(Context c) {
        return runStartedAt(c, HostedSystem.IOS27);
    }

    static long runStartedAt(Context c, HostedSystem s) {
        return p(c, s).getLong(KEY_RUN_AT, 0);
    }

    /** The limit state's name the marked run started with; "" when there is none. */
    static String runLimit(Context c) {
        return runLimit(c, HostedSystem.IOS27);
    }

    static String runLimit(Context c, HostedSystem s) {
        return p(c, s).getString(KEY_RUN_LIMIT, "");
    }

    private static final String KEY_LAST_RUN_MS = "last-run-ms";

    /**
     * How long @s's last run lived, spawn to end, in ms: 0 for a run whose end the app did not see (HostedService.settleUnseenEnd).
     * HostedRun.keepExtraGeneration reads it at @s's next start, for @s's own logs, so it lives in @s's own file
     * ({@link #lastRunFile}): another system's run does not decide it.
     */
    static void setLastRunMs(Context c, HostedSystem s, long ms) {
        c.getSharedPreferences(lastRunFile(s), Context.MODE_PRIVATE).edit().putLong(KEY_LAST_RUN_MS, Math.max(0, ms)).commit();
    }

    /** @s's last run's length in ms; -1 when none is known. */
    static long lastRunMs(Context c, HostedSystem s) {
        return c.getSharedPreferences(lastRunFile(s), Context.MODE_PRIVATE).getLong(KEY_LAST_RUN_MS, -1);
    }

    /**
     * The file @s's last run length is kept in: its own preference file. Every system wrote iOS 27's file ("hosted27") before; that
     * is still iOS 27's own, so its value carries on, and another system starts from none known (one start without the extra log
     * generation at most).
     */
    static String lastRunFile(HostedSystem s) {
        return s.prefs;
    }

    private static final String KEY_LAST_READY_S = "last-ready-s";
    private static final String KEY_METAL_CACHE = "metal-cache-made";

    /**
     * Whether a Metal start of this system has reached its first picture, so the plug-in's shader cache (kept on the guest's Data store;
     * no file name of it is known to the app) has been made. Set by HostedService, cleared when the Data store is erased.
     */
    static boolean metalCacheMade(Context c, HostedSystem s) {
        return p(c, s).getBoolean(KEY_METAL_CACHE, false);
    }

    static void setMetalCacheMade(Context c, HostedSystem s, boolean made) {
        p(c, s).edit().putBoolean(KEY_METAL_CACHE, made).apply();
    }

    /** How long the last start in the app took to the guest's first picture, in seconds (HostedService), for the home card's line. */
    static void setLastReadyS(Context c, int seconds) {
        setLastReadyS(c, HostedSystem.IOS27, seconds);
    }

    static void setLastReadyS(Context c, HostedSystem s, int seconds) {
        p(c, s).edit().putInt(KEY_LAST_READY_S, seconds).apply();
    }

    /** 0 when no start of this app reached its first picture yet. */
    static int lastReadyS(Context c) {
        return lastReadyS(c, HostedSystem.IOS27);
    }

    static int lastReadyS(Context c, HostedSystem s) {
        return p(c, s).getInt(KEY_LAST_READY_S, 0);
    }

    /** "" when there is none. */
    static String lastEnd(Context c) {
        return lastEnd(c, HostedSystem.IOS27);
    }

    static String lastEnd(Context c, HostedSystem s) {
        return p(c, s).getString(KEY_LAST_END, "");
    }

    /** 0 when there is none. */
    static long lastEndAt(Context c) {
        return lastEndAt(c, HostedSystem.IOS27);
    }

    static long lastEndAt(Context c, HostedSystem s) {
        return p(c, s).getLong(KEY_LAST_END_AT, 0);
    }

    private static final String KEY_RENDER_FAST = "render-fast";

    /**
     * The screen quality: fast (the default) has xnuhost draw the guest at two thirds of the panel (960 x 2080 at @2x on the S25
     * Ultra, where full is 1440 x 3120 at @3x): less for the GPU and the CPU to do, so the phone stays cooler and Android,
     * which keeps running beside the guest here, keeps more room. It is xnuhost's own render=fast (HostedDisplay.Plan.sets
     * adds it); the screen takes the frame's size from the engine's hello, so nothing else changes. Read when a run starts.
     */
    static boolean renderFast(Context c) {
        return renderFast(c, HostedSystem.IOS27);
    }

    /**
     * @s's own choice, in its own file. macOS had no choice of its own while the setting was iOS 27's alone: the first time it is
     * read, it takes iOS 27's value as it is then (the default when iOS 27 never chose) and keeps it as its own, so that a later
     * change on either side does not move the other.
     */
    static boolean renderFast(Context c, HostedSystem s) {
        android.content.SharedPreferences own = p(c, s);
        if (s.duo()) {
            // its own file alone, nothing from iOS 27's. Fast: both panels at two thirds (932 x 1356 and 1338 x 1902 at @2x), which
            // the engine does for 24C69 only (xh_render_fast_foldable); an older one says so and draws them in full
            return own.getBoolean(KEY_RENDER_FAST, true);
        }
        if (!s.ios27()) {
            Object first = PrefsCarry.inherit(own.getAll(), KEY_RENDER_FAST, p(c, HostedSystem.IOS27).getAll(), KEY_RENDER_FAST, Boolean.TRUE);
            if (first != null) {
                android.content.SharedPreferences.Editor e = own.edit();
                HostedShared.put(e, KEY_RENDER_FAST, first);
                e.apply();
            }
        }
        return own.getBoolean(KEY_RENDER_FAST, true);
    }

    static void setRenderFast(Context c, boolean fast) {
        setRenderFast(c, HostedSystem.IOS27, fast);
    }

    static void setRenderFast(Context c, HostedSystem s, boolean fast) {
        p(c, s).edit().putBoolean(KEY_RENDER_FAST, fast).apply();
    }

    private static final String KEY_PHONE_FRAME = "phone_frame";
    /** The choices of "Phone around the screen", by their stored number: Phone5s's finishes, and off. */
    static final int PHONE_FRAME_OFF = 3;
    static final String[] PHONE_FRAMES = {"Space grey", "Silver", "Gold", "Off"};

    /** What iOS 7's running screen has around it: a finish of Phone5s (space grey unless chosen), or PHONE_FRAME_OFF. */
    static int phoneFrame(Context c) {
        int f = p(c, HostedSystem.IOS7).getInt(KEY_PHONE_FRAME, PHONE_FRAME_OFF);
        return f >= 0 && f <= PHONE_FRAME_OFF ? f : Phone5s.SPACE_GREY;
    }

    static void setPhoneFrame(Context c, int f) {
        p(c, HostedSystem.IOS7).edit().putInt(KEY_PHONE_FRAME, f).apply();
    }

    /** The finish of the drawn iPhone 5s: the frame's, space grey while there is none. */
    static int ios7Finish(Context c) {
        int f = phoneFrame(c);
        return f == PHONE_FRAME_OFF ? Phone5s.SPACE_GREY : f;
    }

    private static final String KEY_HZ60 = "hz60";

    /**
     * @s draws at most 60 frames a second (the engine's hz=60, HostedRun.frameRateSets); false: the panel's rate. macOS and iOS 27
     * have the choice here, both 60 Hz until it is switched (hz60Default). Read when a run starts.
     */
    static boolean hz60(Context c, HostedSystem s) {
        return p(c, s).getBoolean(KEY_HZ60, hz60Default(s));
    }

    /**
     * The mode without root starts macOS and iOS 27 at 60 Hz: macOS as in the rooted mode (RootedPrefs.hz60Default: the panel's
     * 120 Hz made the phone much hotter), iOS 27 by the user's word (2026-12-21), with the rate shown on its page so that nobody
     * takes 60 for the most the phone can do. The rooted mode's iOS 27 keeps its own default (the panel's).
     */
    static boolean hz60Default(HostedSystem s) {
        return s == HostedSystem.MACOS || s.full();
    }

    /** Whether @s has the frame rate's choice in the mode without root. */
    static boolean hasFrameRate(HostedSystem s) {
        return s == HostedSystem.MACOS || s.full();
    }

    /** iOS 27's quick link under its button: the rate it starts at, in the fewest words. */
    static String frameRateQuick(boolean hz60) {
        return hz60 ? "60 Hz" : "Panel's rate";
    }

    static void setHz60(Context c, HostedSystem s, boolean on) {
        p(c, s).edit().putBoolean(KEY_HZ60, on).apply();
    }

    static final String FRAME_RATE_TITLE = "Frame rate";

    /** The frame rate's word: "60 Hz" or "the panel's". */
    static String frameRateLabel(boolean hz60) {
        return hz60 ? "60 Hz" : "the panel's";
    }

    /** The menu item: the title, the word, and the dots of an item that asks. */
    static String frameRateMenu(boolean hz60) {
        return FRAME_RATE_TITLE + ": " + frameRateLabel(hz60) + "\u2026";
    }

    /** What the question says: the default and what the panel's rate costs (RootedPrefs.frameRateLine says the same in the rooted mode). */
    static String frameRateExplain(HostedSystem s) {
        // the heat was measured for macOS only (RootedPrefs.hz60Default); iOS 27's line claims no more than is known
        return s.name + " draws at most 60 frames a second by default. " + (s == HostedSystem.MACOS
                ? "The panel's rate can make the phone much hotter and use much more battery."
                : "The panel's rate is smoother on a 120 Hz screen, and the phone runs warmer and uses more battery.");
    }

    private static final String KEY_FAST_MEMORY = "fast_memory";

    /**
     * @s's "Fast memory": 16 KiB pages (the kernel kit's word) and the cache file (HostedCacheFile; macOS has none). On until the
     * user turns it off, the way back for a phone that does badly with it. Each system has its own; read when a run starts.
     */
    static boolean fastMemory(Context c, HostedSystem s) {
        return p(c, s).getBoolean(KEY_FAST_MEMORY, true);
    }

    static void setFastMemory(Context c, HostedSystem s, boolean on) {
        p(c, s).edit().putBoolean(KEY_FAST_MEMORY, on).apply();
    }

    static final String FAST_MEMORY_TITLE = "Fast memory";

    /** What the question says under the title: what @s does with it, and when to turn it off. */
    static String fastMemoryExplain(HostedSystem s) {
        return s.name + " uses larger memory pages" + (HostedCacheFile.of(s) == null && !s.duo() ? ""
                : " and reads Apple's system files straight from their image") + ", so it starts sooner. Turn it off if " + s.name
                + " does badly on this phone.";
    }

    /** The rooted screen's line under the switch. */
    static String fastMemoryLine(HostedSystem s) {
        return s.name + " starts sooner. Turn off if it does badly on this phone";
    }

    static String fastMemoryLabel(boolean on) {
        return on ? "On" : "Off";
    }

    /** The menu item: the title, the word, and the dots of an item that asks. */
    static String fastMemoryMenu(boolean on) {
        return FAST_MEMORY_TITLE + ": " + fastMemoryLabel(on) + "\u2026";
    }

    private static final String KEY_METAL = "metal";

    /**
     * iOS 16's graphics choice: true (the default) lets the guest use the phone's GPU through the Metal add-on (HostedAddon16), as
     * iOS 27 and macOS do; false draws on the CPU (2D, slow). A phone whose GPU cannot be used, a kernel older than the Metal path
     * needs and a missing add-on start on the CPU whatever the choice, with a warning (HostedAddon16.draw). Only iOS 16 has the
     * choice (watchOS's add-on is its own switch); read when a run starts, so a change is for the next start.
     */
    static boolean ios16Metal(Context c) {
        return p(c, HostedSystem.IOS16).getBoolean(KEY_METAL, true);
    }

    static void setIos16Metal(Context c, boolean on) {
        p(c, HostedSystem.IOS16).edit().putBoolean(KEY_METAL, on).apply();
    }

    /**
     * The watch's graphics choice, as iOS 16's (ios16Metal): true (the default) lets the watch use the phone's GPU through the Metal
     * add-on (HostedAddonWatch), as iOS 27 and macOS do; false draws on the CPU (slow). A phone whose GPU cannot be used, a kernel older
     * than the Metal path needs and a missing add-on start on the CPU whatever the choice, with a warning (HostedAddonWatch.draw).
     */
    static boolean watchMetal(Context c) {
        return p(c, HostedSystem.WATCHOS).getBoolean(KEY_METAL, true);
    }

    static void setWatchMetal(Context c, boolean on) {
        p(c, HostedSystem.WATCHOS).edit().putBoolean(KEY_METAL, on).apply();
    }

    private static final String KEY_HEAD_TRACKING = "head-tracking";

    /** visionOS's head follows the phone (HostedHeadSensor): on unless turned off with the bar's head button. */
    static boolean headTracking(Context c) {
        return p(c, HostedSystem.VISIONOS).getBoolean(KEY_HEAD_TRACKING, true);
    }

    static void setHeadTracking(Context c, boolean on) {
        p(c, HostedSystem.VISIONOS).edit().putBoolean(KEY_HEAD_TRACKING, on).apply();
    }

    private static final String KEY_WALKING = "walking";

    /** visionOS's walking mode (HostedWalkMode says whether it is on: the camera's permission counts too): off unless turned on. */
    static boolean walking(Context c) {
        return p(c, HostedSystem.VISIONOS).getBoolean(KEY_WALKING, false);
    }

    static void setWalking(Context c, boolean on) {
        p(c, HostedSystem.VISIONOS).edit().putBoolean(KEY_WALKING, on).apply();
    }

    private static final String KEY_GOGGLE_EYES = "goggles-eyes-mm", KEY_GOGGLE_SIZE = "goggles-size";

    /** The goggles' lenses (HostedGoggles): the distance between them in mm. */
    static int goggleEyes(Context c) {
        return HostedLens.eyes(p(c, HostedSystem.VISIONOS).getInt(KEY_GOGGLE_EYES, HostedLens.EYES_MM));
    }

    static void setGoggleEyes(Context c, int mm) {
        p(c, HostedSystem.VISIONOS).edit().putInt(KEY_GOGGLE_EYES, HostedLens.eyes(mm)).apply();
    }

    /** The picture's size in the goggles, in percent of its true angles. */
    static int goggleSize(Context c) {
        return HostedLens.size(p(c, HostedSystem.VISIONOS).getInt(KEY_GOGGLE_SIZE, HostedLens.SIZE));
    }

    static void setGoggleSize(Context c, int percent) {
        p(c, HostedSystem.VISIONOS).edit().putInt(KEY_GOGGLE_SIZE, HostedLens.size(percent)).apply();
    }

    private static final String KEY_PAD_SPEED = "pad-speed", KEY_PAD_STEPS = "pad-turn-steps", KEY_PAD_AIR = "pad-air",
            KEY_PAD_HINT = "pad-hint", KEY_VR_REMOTE = "vr-remote", KEY_VR_NAME = "vr-remote-name";

    /** visionOS's controller (HostedPad): the pointer's speed, 0 slow to 2 fast. */
    static int padSpeed(Context c) {
        return Math.max(0, Math.min(2, p(c, HostedSystem.VISIONOS).getInt(KEY_PAD_SPEED, 1)));
    }

    static void setPadSpeed(Context c, int speed) {
        p(c, HostedSystem.VISIONOS).edit().putInt(KEY_PAD_SPEED, speed).apply();
    }

    /** The right stick turns in steps of 30 degrees instead of smoothly. */
    static boolean padSteps(Context c) {
        return p(c, HostedSystem.VISIONOS).getBoolean(KEY_PAD_STEPS, false);
    }

    static void setPadSteps(Context c, boolean steps) {
        p(c, HostedSystem.VISIONOS).edit().putBoolean(KEY_PAD_STEPS, steps).apply();
    }

    /** The air pointer: PadCore.AIR_OFF, AIR_HELD (while R1 is held) or AIR_ALWAYS. */
    static int padAir(Context c) {
        return Math.max(0, Math.min(2, p(c, HostedSystem.VISIONOS).getInt(KEY_PAD_AIR, PadCore.AIR_HELD)));
    }

    static void setPadAir(Context c, int mode) {
        p(c, HostedSystem.VISIONOS).edit().putInt(KEY_PAD_AIR, mode).apply();
    }

    /**
     * visionOS's own pointer follows the app's ring (a kernel that takes a hovering contact; nothing without one).
     */
    static boolean visionOwnPointer(Context c) {
        // never chosen: on where the kernel of the last run takes a hovering contact (it follows the app's pointer then)
        return p(c, HostedSystem.VISIONOS).getBoolean("pad-own-pointer", visionHoverKernel(c));
    }

    /** The last visionOS run's kernel takes a hovering contact (its log says so). */
    static boolean visionHoverKernel(Context c) {
        return p(c, HostedSystem.VISIONOS).getBoolean("pad-hover-kernel", false);
    }

    static void setVisionHoverKernel(Context c, boolean on) {
        p(c, HostedSystem.VISIONOS).edit().putBoolean("pad-hover-kernel", on).apply();
    }

    static void setVisionOwnPointer(Context c, boolean on) {
        p(c, HostedSystem.VISIONOS).edit().putBoolean("pad-own-pointer", on).apply();
    }

    /** A controller model's buttons and sticks as the user set them (PadMapping.write), null: the defaults. */
    static String padMap(Context c, String model) {
        return p(c, HostedSystem.VISIONOS).getString("pad-map:" + model, null);
    }

    static void setPadMap(Context c, String model, String map) {
        android.content.SharedPreferences.Editor e = p(c, HostedSystem.VISIONOS).edit();
        if (map == null) {
            e.remove("pad-map:" + model);
        } else {
            e.putString("pad-map:" + model, map);
        }
        e.apply();
    }

    /** True once: the first time a controller is used. */
    static boolean padHintFirstTime(Context c) {
        android.content.SharedPreferences s = p(c, HostedSystem.VISIONOS);
        if (s.getBoolean(KEY_PAD_HINT, false)) {
            return false;
        }
        s.edit().putBoolean(KEY_PAD_HINT, true).apply();
        return true;
    }

    /** The paired VR remote's Bluetooth address (HostedVrRemote), null: none. */
    static String vrRemote(Context c) {
        return p(c, HostedSystem.VISIONOS).getString(KEY_VR_REMOTE, null);
    }

    static String vrRemoteName(Context c) {
        return p(c, HostedSystem.VISIONOS).getString(KEY_VR_NAME, "VR controller");
    }

    static void setVrRemote(Context c, String address, String name) {
        p(c, HostedSystem.VISIONOS).edit().putString(KEY_VR_REMOTE, address).putString(KEY_VR_NAME, name).apply();
    }

    private static final String KEY_VISION_CAMERA = "camera-room";

    /** visionOS stands in what the phone's camera sees, not in its living room (VisionCameraMode): off unless chosen. Read when a run starts. */
    static boolean visionCamera(Context c) {
        return p(c, HostedSystem.VISIONOS).getBoolean(KEY_VISION_CAMERA, false);
    }

    static void setVisionCamera(Context c, boolean on) {
        p(c, HostedSystem.VISIONOS).edit().putBoolean(KEY_VISION_CAMERA, on).apply();
    }

    private static final String KEY_PACING = "pacing", KEY_VSYNC_LOCK = "vsync-lock";

    /** Frame pacing (HostedPacing): 0 off (the default), 1 or 2. Read when a run starts. */
    static int pacing(Context c) {
        return HostedPacing.clamp(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PACING, 0));
    }

    static void setPacing(Context c, int mode) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_PACING, HostedPacing.clamp(mode)).apply();
    }

    /** Lock to the panel's refresh (HostedPacing): off unless turned on. Read when a run starts. */
    static boolean vsyncLock(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_VSYNC_LOCK, false);
    }

    static void setVsyncLock(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_VSYNC_LOCK, on).apply();
    }


    private static final String KEY_CPU_DRAW_OK = "cpu-draw-ok";

    /** The user said yes, once, to the warning of CPU drawing (HostedCpuDraw); kept with the app's data, so a reinstall asks again. */
    static boolean cpuDrawConfirmed(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CPU_DRAW_OK, false);
    }

    static void setCpuDrawConfirmed(Context c) {
        setCpuDrawConfirmed(c, HostedSystem.IOS27);
    }

    /** Each system is asked once (iOS 27's key is the one it always had; another system's has its id after it). */
    static boolean cpuDrawConfirmed(Context c, HostedSystem s) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(s.keyed(KEY_CPU_DRAW_OK), false);
    }

    static void setCpuDrawConfirmed(Context c, HostedSystem s) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(s.keyed(KEY_CPU_DRAW_OK), true).commit();
    }

    static final String KEY_SMALL_WINDOW = "small-window", KEY_SMALL_WINDOW_TOLD = "small-window-told";

    /**
     * The small window (SmallWindow): leaving the guest's screen keeps it on the display in picture-in-picture, for either system.
     * On unless switched off. Kept in the shared file (HostedShared).
     */
    static boolean smallWindow(Context c) {
        return HostedShared.prefs(c).getBoolean(KEY_SMALL_WINDOW, true);
    }

    static void setSmallWindow(Context c, boolean on) {
        HostedShared.prefs(c).edit().putBoolean(KEY_SMALL_WINDOW, on).apply();
    }

    /** True the first time only: the small window's one explaining toast has not been shown yet (and now counts as shown). */
    static boolean smallWindowFirstTime(Context c) {
        android.content.SharedPreferences p = HostedShared.prefs(c);
        if (p.getBoolean(KEY_SMALL_WINDOW_TOLD, false)) {
            return false;
        }
        p.edit().putBoolean(KEY_SMALL_WINDOW_TOLD, true).apply();
        return true;
    }

    private static final String KEY_DISPLAY_SIZE = "display-size", KEY_DISPLAY_ZOOM = "display-zoom";

    /**
     * The screen iOS 27 is drawn for (HostedDisplay): "auto", the screen the start is asked on (a foldable's inner or
     * cover screen, whichever shows the app then), unless the user fixed a "WIDTHxHEIGHT". Read when a run starts.
     */
    static String displaySize(Context c) {
        return HostedDisplay.cleanSize(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DISPLAY_SIZE, HostedDisplay.AUTO));
    }

    static void setDisplaySize(Context c, String size) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DISPLAY_SIZE, HostedDisplay.cleanSize(size)).apply();
    }

    /**
     * The size of iOS 27's interface on that screen, in percent (HostedDisplay.ZOOMS), or HostedDisplay.ZOOM_AUTO while
     * none was chosen by hand (nothing stored, as on an install from before this was kept apart from 100 %): the start
     * then takes HostedDisplay.defaultZoom of the screen. Read when a run starts.
     */
    static int displayZoom(Context c) {
        int stored = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_DISPLAY_ZOOM, HostedDisplay.ZOOM_AUTO);
        return stored <= 0 ? HostedDisplay.ZOOM_AUTO : HostedDisplay.clampZoom(stored);
    }

    /** Keeps the chosen UI size; HostedDisplay.ZOOM_AUTO forgets it (back to the screen's default). */
    static void setDisplayZoom(Context c, int percent) {
        android.content.SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (percent <= 0) {
            e.remove(KEY_DISPLAY_ZOOM);
        } else {
            e.putInt(KEY_DISPLAY_ZOOM, HostedDisplay.clampZoom(percent));
        }
        e.apply();
    }

    /** What the running system's screen says when its picture was started for another screen than the one it is shown on (HostedScreenActivity). */
    static String otherScreenHint(HostedSystem system) {
        return system.name + " was started for another screen size. Turn it off and start it again to fill this one.";
    }

    /** A dev build's measuring runs: more arguments for xnuhost, one a line, in this file of the mode's folder. */
    static final String DEV_ARGS = "dev-args.txt";

    /**
     * The lines of @file as arguments (blank lines and lines starting with # left out), empty when it is not there or not
     * readable. For measuring runs of a dev build only (an input script, the frame counter): HostedService adds them
     * after its own arguments in a debug build, never in a release. A file that names --runtime gives nothing at all
     * (HostedRun.command says why that folder is never read).
     */
    static List<String> devArgs(java.io.File file) {
        List<String> args = new ArrayList<>();
        if (file == null || !file.isFile() || file.length() > 65536) {
            return args;
        }
        try {
            for (String line : java.nio.file.Files.readAllLines(file.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String a = line.trim();
                if (a.isEmpty() || a.startsWith("#")) {
                    continue;
                }
                if (a.indexOf(0) >= 0 || a.equals("--runtime") || a.startsWith("--runtime=") || a.startsWith("runtime=")) {
                    return new ArrayList<>();
                }
                args.add(a);
            }
        } catch (java.io.IOException | RuntimeException e) {
            return new ArrayList<>();
        }
        return args;
    }

    /** What the setting row and the panel call the quality. */
    static String renderLabel(boolean renderFast) {
        return renderFast ? "Fast" : "Full";
    }

    /**
     * What a run takes from the phone's memory, in bytes: three quarters of the guest's RAM (its pages are touched over
     * a session) plus 1.5 GiB for xnuhost's own mappings and the GPU's (the S25 runs: KGSL's mapping 1.4-1.7 GB,
     * MemAvailable 1.0-1.8 GB while it ran at 4096M). An estimate from those runs, not a limit Android states.
     */
    static long needBytes(int ramMiB) {
        long mib = ramMiB * 3L / 4 + 1536;
        return mib << 20;
    }
}
