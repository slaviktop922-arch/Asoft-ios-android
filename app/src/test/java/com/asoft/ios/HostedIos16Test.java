package com.asoft.ios;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * iOS 16.7.16 (20H392), the hosted mode's fourth system (HostedSystem.IOS16): its own folder, preferences, arguments and set, on
 * the one engine. The other three are pinned by HostedBeforeGuestsTest and HostedWatchTest.
 */
public class HostedIos16Test {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final File DATA = new File("/f/run/data"), SESSION = new File("/f/run/session");

    // -- the system

    @Test
    public void ownFolderPrefsAndRam() {
        HostedSystem s = HostedSystem.IOS16;
        assertSame(s, HostedSystem.of("hosted16"));
        assertEquals("hosted16", s.id);
        assertEquals("hosted16", s.prefs);
        assertEquals("iOS 16", s.name);
        assertEquals(3072, s.ramMiB);
        assertEquals(3072, HostedPrefs.clampRam(s.ramMiB));
        assertEquals("hosted_hosted16", s.channelId());
        assertEquals("image_stamp_hosted16", s.keyed("image_stamp"));
        assertTrue(s.ios16());
        assertTrue(s.own());
        assertFalse(s.ios27());
        assertFalse(s.watch());
        for (HostedSystem o : new HostedSystem[] {HostedSystem.IOS27, HostedSystem.MACOS, HostedSystem.WATCHOS}) {
            assertNotEquals(o.id, s.id);
            assertNotEquals(o.prefs, s.prefs);
            assertFalse(o.ios16());
        }
        // the home page's order
        assertEquals(Arrays.asList(HostedSystem.IOS27, HostedSystem.MACOS, HostedSystem.WATCHOS, HostedSystem.IOS16, HostedSystem.IOS7, HostedSystem.DUO,
                HostedSystem.VISIONOS), Arrays.asList(HostedSystem.ALL));
        assertNull(HostedSystem.of("hosted160"));
        assertTrue(HostedSystem.WATCHOS.own());
        assertFalse(HostedSystem.IOS27.own());
        assertFalse(HostedSystem.MACOS.own());
        // no setup names it
        assertEquals(s, SetupService.hostedTarget(s.id));
    }

    // -- the arguments

    @Test
    public void ios16Arguments() throws IOException {
        File image = tmp.newFolder("image");
        List<String> sets = HostedRun.ios16BootArgsAdd("Europe/Istanbul");
        List<String> cmd = HostedRun.command(HostedSystem.IOS16, "/lib/libxnuhost.so", image, DATA, SESSION, HostedSystem.IOS16.ramMiB, sets);
        assertEquals(Arrays.asList("/lib/libxnuhost.so", "--session-abi", "1", "--mode", "overlay", "--image", image.getPath(),
                "--data", DATA.getPath(), "--session", SESSION.getPath(), "--ram", "3072M", "--display", "shm", "--no-input",
                "--set", "input-socket=1", "--set", "wifi=user", "--set", "cpus=4", "--set", "clusters=EEPPPP", "--set", "baseband=off", "--set", "gpu=2d",
                "--set", "boot-args-add=asoft-timezone=Europe/Istanbul", "--set", "boot-args-add=asoft-display-ppi=458"), cmd);
        // the engine keeps the last of a repeated key: the service joins them into the one setting
        assertEquals(Arrays.asList("/lib/libxnuhost.so", "--session-abi", "1", "--mode", "overlay", "--image", image.getPath(),
                "--data", DATA.getPath(), "--session", SESSION.getPath(), "--ram", "3072M", "--display", "shm", "--no-input",
                "--set", "input-socket=1", "--set", "wifi=user", "--set", "cpus=4", "--set", "clusters=EEPPPP", "--set", "baseband=off", "--set", "gpu=2d",
                "--set", "boot-args-add=asoft-timezone=Europe/Istanbul asoft-display-ppi=458"),
                HostedRun.joinBootArgsAdd(cmd));
        // the network of iOS 27; no keyboard, no pointer, no Actuator argument, no render=fast
        for (String x : cmd) {
            assertFalse(x, x.contains("actuator") || x.startsWith("render") || x.startsWith("keyboard") || x.startsWith("mouse"));
        }
    }

    @Test
    public void metalIsTheDefaultAndNeedsTheAddonInTheSet() throws IOException {
        File image = tmp.newFolder("withaddon");
        List<String> sets = HostedRun.ios16BootArgsAdd("Europe/Istanbul");
        // no add-on: gpu=2d, whatever is asked
        List<String> twoD = HostedRun.command(HostedSystem.IOS16, "/e", image, DATA, SESSION, 3072, sets);
        assertTrue(twoD.contains("gpu=2d"));
        assertEquals(twoD, HostedRun.command(HostedSystem.IOS16, "/e", image, DATA, SESSION, 3072, sets, true));
        assertEquals(twoD, HostedRun.command(HostedSystem.IOS16, "/e", image, DATA, SESSION, 3072, sets, false));
        // the add-on next to kernel.kc and no CPU drawing (the default call): no gpu setting at all, gpu stays auto and the engine opens
        // the phone's KGSL; the rest of the line is the same
        assertTrue(new File(image, HostedRun.WATCH_ADDON).createNewFile());
        List<String> cmd = HostedRun.command(HostedSystem.IOS16, "/e", image, DATA, SESSION, 3072, sets);
        assertEquals(cmd, HostedRun.command(HostedSystem.IOS16, "/e", image, DATA, SESSION, 3072, sets, false));
        for (String x : cmd) {
            assertFalse(x, x.startsWith("gpu="));
        }
        List<String> expected = new ArrayList<>(twoD);
        int at = expected.indexOf("gpu=2d");
        expected.remove(at);
        expected.remove(at - 1);
        assertEquals(expected, cmd);
        // CPU drawing (the user's choice, a phone whose GPU cannot be used, an old kernel): gpu=2d once, the add-on stays in the set
        assertEquals(twoD, HostedRun.command(HostedSystem.IOS16, "/e", image, DATA, SESSION, 3072, sets, true));
    }

    @Test
    public void anIos16StartDrawsOnTheGpuOnlyWhenEverythingIsThere() {
        // (gateCpu, wantMetal, kernelWaits, addonThere)
        assertEquals(HostedAddon16.Draw.METAL, HostedAddon16.draw(false, true, false, true));
        assertEquals(HostedAddon16.Draw.CPU_CHOSEN, HostedAddon16.draw(false, false, false, true));
        assertEquals(HostedAddon16.Draw.CPU_CHOSEN, HostedAddon16.draw(true, false, true, false));
        assertEquals(HostedAddon16.Draw.CPU_GATE, HostedAddon16.draw(true, true, true, false));
        assertEquals(HostedAddon16.Draw.CPU_KERNEL, HostedAddon16.draw(false, true, true, true));
        assertEquals(HostedAddon16.Draw.CPU_ADDON, HostedAddon16.draw(false, true, false, false));
        // the two that the user did not choose are said in the words of CPU drawing (HostedGate.cpuDrawWarning), never silently
        String why = "iOS 16's kernel is older than the one the phone's GPU needs in this version.";
        assertEquals(why + " iOS 16 will be drawn by the CPU only, so it will open slower, and nothing that needs 3D will work.",
                HostedAddon16.fallbackWarning(HostedAddon16.Draw.CPU_KERNEL, why));
        String addon = HostedAddon16.fallbackWarning(HostedAddon16.Draw.CPU_ADDON, null);
        assertTrue(addon, addon.startsWith("The phone's GPU plug-in for iOS 16 could not be had") && addon.contains("drawn by the CPU only"));
        assertNull(HostedAddon16.fallbackWarning(HostedAddon16.Draw.METAL, why));
        assertNull(HostedAddon16.fallbackWarning(HostedAddon16.Draw.CPU_CHOSEN, why));
        assertNull(HostedAddon16.fallbackWarning(HostedAddon16.Draw.CPU_GATE, why));
    }

    @Test
    public void thePickerNamesADownloadOnlyWhenOneIsNeeded() {
        // (pinsWhole, inSet, carried)
        assertTrue(HostedAddon16.downloadNeeded(true, false, false));
        assertFalse(HostedAddon16.downloadNeeded(true, true, false));   // already laid in the set
        assertFalse(HostedAddon16.downloadNeeded(true, false, true));   // the build carries it (a debug asset)
        assertFalse(HostedAddon16.downloadNeeded(false, false, false)); // no usable pins: nothing to fetch
    }

    @Test
    public void theWatchKeepsItsAddonPresenceAsItsChoice() throws IOException {
        File image = tmp.newFolder("watch");
        assertTrue(HostedRun.watchSets(image).contains("gpu=2d"));
        assertTrue(new File(image, HostedRun.WATCH_ADDON).createNewFile());
        assertFalse(HostedRun.watchSets(image).contains("gpu=2d"));
        assertFalse(HostedRun.command(HostedSystem.WATCHOS, "/e", image, DATA, SESSION, 3072, null).contains("gpu=2d"));
    }

    @Test
    public void iosSixteensAddonIsPinnedAndItsKernelWordIsInTheConfs() throws IOException {
        // runtime.json: its own entry, whole, a CDHash list the engine reads (one line per code file) and the file setup/hosted16.json pins
        String runtime = read(repo("app/src/main/assets/hosted/runtime.json"));
        HostedAddon.Pins p = HostedAddon16.pins(runtime);
        assertNotNull(p);
        assertNull(p.problem, p.problem);
        assertEquals(9882824L, p.size);
        assertTrue(p.sha256.startsWith("e4ef3ee9"));
        assertEquals(2, p.entries.size());
        assertEquals("9e8b195b3bc05b0867567f4f03698d966e2d3094 NativeAdrenoMetal.bundle/NativeAdrenoMetal\n"
                + "cba441ceb634fbb02a37372aacec1917af128911 NativeAdrenoMetal.bundle/libvulkan_freedreno.dylib\n", HostedAddon.listText(p));
        assertEquals("https://github.com/alpersamur3/asoft-ios-android/releases/download/kits-0.2.0/hosted16-gpu-addon-20H392.bin",
                HostedAddon.downloadUrl(read(repo("setup/hosted16.json")), p, HostedAddon16.HOSTED_JSON));
        // iOS 27's entry is still its own
        HostedAddon.Pins p27 = HostedAddon.parse(runtime);
        assertNotNull(p27);
        assertFalse(p27.sha256.equals(p.sha256));
        // the set's conf in the repository has the display-ready word (kernel 0164); the kit's copy is the same file
        String conf = read(repo("tools/ios16/xnuhost.conf"));
        assertTrue(conf.contains(" asoft-display-ready=1"));
        assertEquals(conf, read(repo("setup/phone/ios16/xnuhost.conf")));
    }

    @Test
    public void theAddonIsUsableOnlyAsPinned() throws IOException {
        HostedAddon.Pins p = HostedAddon16.pins(read(repo("app/src/main/assets/hosted/runtime.json")));
        File image = tmp.newFolder("laid");
        assertFalse(HostedAddon16.usable(image, p));
        assertFalse(HostedAddon16.usable(image, null));
        // one file of the two, or other bytes, is not it (HostedAddon.state)
        assertTrue(new File(image, HostedAddon.ADDON).createNewFile());
        assertFalse(HostedAddon16.usable(image, p));
    }

    @Test
    public void aDevArgsBootArgsAddJoinsToo() throws IOException {
        List<String> cmd = new ArrayList<>(HostedRun.command(HostedSystem.IOS16, "/e", tmp.newFolder("i"), DATA, SESSION, 3072,
                HostedRun.ios16BootArgsAdd("UTC")));
        cmd.addAll(Arrays.asList("--set", "boot-args-add=oneios-ubt=x", "--set", "frames=1"));
        List<String> joined = HostedRun.joinBootArgsAdd(cmd);
        assertEquals(1, joined.stream().filter(x -> x.startsWith("boot-args-add=")).count());
        assertTrue(joined.contains("boot-args-add=asoft-timezone=UTC asoft-display-ppi=458 oneios-ubt=x"));
        assertTrue(joined.contains("frames=1"));
    }

    @Test
    public void withoutAPlainZoneTheOtherWordsStay() {
        for (String bad : new String[] {null, "", "GMT+03:00"}) {
            assertEquals(Arrays.asList("boot-args-add=asoft-display-ppi=458"),
                    HostedRun.ios16BootArgsAdd(bad));
        }
    }

    @Test
    public void ownCommandLineOfTheEngine() {
        // the one engine: iOS 16 starts the same file as the others
        assertTrue(HostedRun.ownCmdline(String.join("\0", "/lib/arm64/libxnuhost.so", "--session-abi", "1", "--mode", "overlay")));
        assertFalse(HostedRun.ownCmdline(String.join("\0", "/lib/arm64/libxnuhost16.so", "--session-abi", "1", "--mode", "overlay")));
    }

    @Test
    public void iosAndMacAndWatchArgumentsAreTheOnesBefore() throws IOException {
        File image = tmp.newFolder("w");
        for (HostedSystem s : new HostedSystem[] {HostedSystem.IOS27, HostedSystem.MACOS}) {
            assertEquals(HostedRun.command("/e", image, DATA, SESSION, 4096, null), HostedRun.command(s, "/e", image, DATA, SESSION, 4096, null));
        }
        assertEquals(Arrays.asList("/e", "--session-abi", "1", "--mode", "overlay", "--image", image.getPath(), "--data", DATA.getPath(),
                "--session", SESSION.getPath(), "--ram", "3072M", "--display", "shm", "--no-input", "--set", "input-socket=1", "--set", "wifi=user", "--set", "cpus=4",
                "--set", "clusters=EEPPPP", "--set", "baseband=off", "--set", "gpu=2d"),
                HostedRun.command(HostedSystem.WATCHOS, "/e", image, DATA, SESSION, 3072, null));
    }

    // -- the set

    @Test
    public void anIos16SetHasAllFiveRoles() throws IOException {
        File dir = tmp.newFolder("set");
        String[] roles = {"os", "systemos", "app", "kernel", "data-seed"};
        StringBuilder b = new StringBuilder("{\"format\":1,\"os\":\"iOS\",\"version\":\"16.7.16\",\"build\":\"20H392\",\"device\":\"iPhone10,3\",\"files\":[");
        for (int i = 0; i < roles.length; i++) {
            Files.write(new File(dir, "f" + i).toPath(), new byte[10 + i]);
            b.append(i > 0 ? "," : "").append("{\"path\":\"f").append(i).append("\",\"size\":").append(10 + i).append(",\"role\":\"").append(roles[i]).append("\"}");
        }
        b.append("]}");
        Files.write(new File(dir, "manifest.json").toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
        HostedImage.Check c = HostedImage.check(dir, HostedSystem.IOS16);
        assertTrue(c.problem, c.ok);
        assertEquals(Arrays.asList(HostedImage.REQUIRED_ROLES), Arrays.asList(HostedImage.requiredRoles(HostedSystem.IOS16)));
    }

    // -- the gesture of the wake

    @Test
    public void theWakeTapIsOnTheLockScreensClock() {
        assertArrayEquals(new int[] {562, 194}, HostedGesture.wakeTap(1125, 2436));
        // the home swipe starts inside the bottom edge of this frame, in the middle (the PC runs' autopilot swiped from y 2420)
        int[][] p = HostedGesture.homeSwipe(1125, 2436);
        assertEquals(562, p[0][0]);
        assertEquals(2418, p[0][1]);
        assertEquals(1096, p[p.length - 1][1]);
    }

    @Test
    public void theFrameIsFittedAndTheTouchMapsToItsEdges() {
        // 1125 x 2436 in a 1440 x 3120 view: the same shape to a hair, so the bars beside it are 0 or 1 pixel, and the edges map to the edges
        int[] at = HostedTouch.fit(1125, 2436, 1440, 3120);
        assertEquals(1440, at[2]);
        assertTrue(Math.abs(at[3] - 3120) <= 2);
        assertEquals(0, HostedTouch.map(0 - at[0], 1125, at[2]));
        assertEquals(2435, HostedTouch.map(3119 - at[1], 2436, at[3]));
        assertEquals(2435, HostedTouch.map(3200, 2436, 3120));      // below the picture: clamped to the last row, which the home swipe starts near
        // on a wider phone (1080 x 2340) the picture is a column in the middle, and a touch in the bar is clamped to its edge
        int[] w = HostedTouch.fit(1125, 2436, 1080, 2340);
        assertTrue(Math.abs(w[3] - 2340) <= 2);
        assertEquals(0, HostedTouch.map(0 - w[0], 1125, w[2]));
        assertTrue(HostedTouch.map(1079 - w[0], 1125, w[2]) >= 1122);
        // a very wide view: a band with bars at the sides
        int[] n = HostedTouch.fit(1125, 2436, 1200, 2000);
        assertEquals(2000, n[3]);
        assertEquals((1200 - n[2]) / 2, n[0]);
        assertEquals(1124, HostedTouch.map(1200 - n[0], 1125, n[2]));      // past the right edge of the picture: the last column
    }

    // -- the files of the repository

    private static File repo(String path) {
        File f = new File("..", path);
        return f.isFile() ? f : new File(path);
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void runtimeJsonHasNoEngineOfIos16sOwn() throws IOException {
        Map<?, ?> root = (Map<?, ?>) MiniJson.parse(read(repo("app/src/main/assets/hosted/runtime.json")));
        assertNull(root.get("engine_16"));
        assertNull(root.get("engine_watch"));
        assertEquals("libxnuhost.so", MiniJson.str((Map<?, ?>) root.get("engine"), "file"));
    }

    private static String[] confKeys = {"width", "height", "hz", "scale", "display2", "boot-args"};

    /** The PC run i10's boot arguments, before the engine's and the app's own words (boot16g.sh, IOS16_BOOT_ARGS). */
    static final String I10_BASE = "debug=0x14e serial=3 -v kt_fixed_zones=120 -no_slto_panic ml-timeout-lock-panic-scale=40 tlto_us=0 "
            + "armcpu-self-ipi=1 armcpu-spi-ipi=1 use_contiguous_hint=0 interrupt-masked-debug-mode=0 sched_preemption_disable_debug_mode=0 "
            + "wdt=-1 sheng-smp=1 oneios-data-wait=3000";

    @Test
    public void theSetsConfIsTheBootArgumentsOfRunI10AndOnlyKeysTheEngineKnows() throws IOException {
        java.util.Map<String, String> kv = new java.util.HashMap<>();
        for (String line : read(repo("tools/ios16/xnuhost.conf")).split("\n")) {
            line = line.replace("\r", "");
            if (line.trim().isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            assertTrue(line, eq > 0);
            assertTrue(line, Arrays.asList(confKeys).contains(line.substring(0, eq)));
            kv.put(line.substring(0, eq), line.substring(eq + 1));
        }
        assertEquals("1125", kv.get("width"));
        assertEquals("2436", kv.get("height"));
        assertEquals("60", kv.get("hz"));
        assertEquals("3", kv.get("scale"));
        assertEquals("off", kv.get("display2"));         // the one engine's defaults (a second scanout, the pressure bridge) are not this system's
        // kernel k9's patch 0164 (the display driver says ready at the first frame the CPU copied): inert in a 2D run, what a Metal run needs
        assertEquals(I10_BASE + " asoft-display-ready=1", kv.get("boot-args"));
        // what the app adds is what i10 had after the base, in its order, and nothing else of its own
        String add = String.join(" ", HostedRun.ios16BootArgsAdd("Europe/Istanbul")).replace("boot-args-add=", "");
        assertEquals("asoft-timezone=Europe/Istanbul asoft-display-ppi=458", add);
    }
}
