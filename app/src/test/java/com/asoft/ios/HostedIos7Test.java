package com.asoft.ios;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** iOS 7.1.2 (11D257), the hosted mode's fifth system (HostedSystem.IOS7): a Home button, one OS volume. */
public class HostedIos7Test {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final File DATA = new File("/f/run/data"), SESSION = new File("/f/run/session");

    @Test
    public void ownFolderAndASetupLikeTheOthers() {
        HostedSystem s = HostedSystem.IOS7;
        assertSame(s, HostedSystem.of("hosted7"));
        assertEquals("hosted7", s.prefs);
        assertEquals("iOS 7", s.name);
        assertEquals("iOS", s.shortName);
        assertEquals("iPhone", s.device);
        assertEquals("hosted_hosted7", s.channelId());
        assertTrue(s.ios7() && s.own() && s.homeKey());
        assertFalse(s.metalChoice() || s.edgeGestures() || !s.bootScreen() || s.ios27() || s.ios16() || s.watch());
        assertTrue(Arrays.asList(HostedSystem.ALL).contains(s));
        assertEquals("hosted7.json", s.planFile());
        // the setup's notification, its Cancel and its section find it
        assertEquals(s, SetupService.hostedTarget(s.id));
        assertEquals(SetupActivity.PICK_KERNEL_7, SetupActivity.pickCode(s, false));
        assertEquals(SetupActivity.PICK_KERNEL_HASHES_7, SetupActivity.pickCode(s, true));
        for (HostedSystem o : HostedSystem.ALL) {
            assertTrue(o.id, o == s || SetupActivity.pickCode(o, false) != SetupActivity.PICK_KERNEL_7);
        }
        assertEquals(HostedSystem.IOS7, HostedRam.named("iOS 7"));
        assertEquals("ios7", LogsFilter.of(s));
    }

    @Test
    public void ramIsTwoOrThreeGiB() {
        assertArrayEquals(new int[] {2048, 3072}, HostedRam.choices(HostedSystem.IOS7));
        assertEquals(3072, HostedRam.clamp(HostedSystem.IOS7, 4096));
        assertEquals(2048, HostedRam.clamp(HostedSystem.IOS7, 2048));
        assertFalse(HostedRam.triedOnPhone(HostedSystem.IOS7, 3072));
    }

    @Test
    public void startArguments() throws IOException {
        File image = tmp.newFolder("image");
        List<String> cmd = HostedRun.command(HostedSystem.IOS7, "/e", image, DATA, SESSION, 3072,
                HostedRun.ios7BootArgsAdd("Europe/Istanbul", false), true);
        // no width, height, kernel or boot-args: they are the set's conf's
        assertEquals(Arrays.asList("/e", "--session-abi", "1", "--mode", "overlay", "--image", image.getPath(), "--data", DATA.getPath(),
                "--session", SESSION.getPath(), "--ram", "3072M", "--display", "shm", "--no-input", "--set", "input-socket=1",
                "--set", "cpus=4", "--set", "clusters=EEPPPP", "--set", "baseband=off", "--set", "gpu=2d", "--set", "wifi=user",
                "--set", "boot-args-add=asoft-timezone=Asia/Riyadh asoft-display-ppi=326 iosurface_debug=0x14"
                        + " oneios-grant=configd:com.apple.networking.ionetworkstack.user-client"),
                HostedRun.joinBootArgsAdd(cmd));
        // on the phone's GPU: no gpu=2d, with or without an add-on in the folder, and the words that publish it
        cmd = HostedRun.command(HostedSystem.IOS7, "/e", image, DATA, SESSION, 3072, HostedRun.ios7BootArgsAdd("Europe/Istanbul", true), false);
        assertFalse(cmd.contains("gpu=2d"));
        assertTrue(HostedRun.joinBootArgsAdd(cmd).contains("boot-args-add=asoft-timezone=Asia/Riyadh"
                + " asoft-display-ppi=326 iosurface_debug=0x14 oneios-grant=configd:com.apple.networking.ionetworkstack.user-client native-source-storage=1 vgpu-3d=1 droidvm-gpu-metal=1 oneios-gpu-metal=1 asoft-memlimit=backboardd:900,*:96"));
        // on the CPU an add-on lying in the folder changes nothing
        assertTrue(new File(image, HostedRun.WATCH_ADDON).createNewFile());
        assertTrue(HostedRun.command(HostedSystem.IOS7, "/e", image, DATA, SESSION, 3072, null, true).contains("gpu=2d"));
        assertEquals(3, HostedRun.ios7BootArgsAdd("GMT+03:00", false).size());
    }

    @Test
    public void oldZoneDataStillGivesTheRightTime() {
        assertEquals("Asia/Riyadh", Zones7.of("Europe/Istanbul"));
        assertEquals("Asia/Riyadh", Zones7.of("Europe/Moscow"));
        assertEquals("America/Phoenix", Zones7.of("America/Vancouver"));
        // the same clock as in 2014: the zone itself; one with no stand-in and a custom id too
        for (String same : new String[] {"Europe/Berlin", "America/New_York", "UTC", "Africa/Cairo", "GMT+03:00"}) {
            assertEquals(same, Zones7.of(same));
        }
        assertNull(Zones7.of(null));
    }

    @Test
    public void neverFastMemory() throws IOException {
        assertFalse(HostedSystem.IOS7.fastMemory());
        // no cache table, so no asoft-cache-file settings
        assertNull(HostedCacheFile.of(HostedSystem.IOS7));
        for (String x : HostedRun.command(HostedSystem.IOS7, "/e", tmp.newFolder("i"), DATA, SESSION, 3072,
                HostedRun.ios7BootArgsAdd("UTC", true), false)) {
            assertFalse(x, x.contains("asoft-vm-16k") || x.contains("asoft-cache-file"));
        }
        for (HostedSystem s : new HostedSystem[] {HostedSystem.IOS27, HostedSystem.MACOS, HostedSystem.WATCHOS, HostedSystem.IOS16}) {
            assertTrue(s.id, s.fastMemory());
        }
    }

    @Test
    public void theHomeKeyIsLinuxHomepage() {
        assertEquals(172, HostedInputLink.KEY_HOMEPAGE);
        assertTrue(HostedSystem.WATCHOS.homeKey());
        assertFalse(HostedSystem.IOS16.homeKey() || HostedSystem.IOS27.homeKey() || HostedSystem.MACOS.homeKey());
    }

    @Test
    public void theSetWithItsKernelIsAccepted() throws IOException {
        File image = tmp.newFolder("set");
        String[][] files = {{"os.img", "os"}, {"os.img.hashes", "hashes"}, {"data.seed", "data-seed"}, {"data.container", "data-container"},
                {"trust/static.trustcache", "trust-static"}, {"kernel.kc", "kernel"}, {"kernel.kc.hashes", "hashes"}, {"xnuhost.conf", "conf"},
                {"overlay/userland/xnuhost.conf", "overlay"}};
        assertTrue(HostedImage.check(write(image, files, null), HostedSystem.IOS7).ok);
        // the other systems' rules are what they were: iOS 16 and iOS 27 still need SystemOS and AppOS
        assertFalse(HostedImage.check(image, HostedSystem.IOS16).ok);
        assertFalse(HostedImage.check(image, HostedSystem.IOS27).ok);
        for (String role : HostedImage.IOS7_REQUIRED_ROLES) {
            HostedImage.Check c = HostedImage.check(write(image, files, role), HostedSystem.IOS7);
            assertEquals("manifest.json lists no " + role + " file", c.problem);
        }
    }

    /** A set of @files ({path, role}), one byte each, without the one of @without. */
    private static File write(File dir, String[][] files, String without) throws IOException {
        List<String> entries = new ArrayList<>();
        for (String[] f : files) {
            if (!f[1].equals(without)) {
                File file = new File(dir, f[0]);
                file.getParentFile().mkdirs();
                Files.write(file.toPath(), new byte[1]);
                entries.add("{\"path\":\"" + f[0] + "\",\"size\":1,\"role\":\"" + f[1] + "\"}");
            }
        }
        Files.write(new File(dir, HostedImage.MANIFEST).toPath(), ("{\"format\":1,\"os\":\"iOS\",\"version\":\"7.1.2\",\"kernel\":\"kernel.kc\","
                + "\"files\":[" + String.join(",", entries) + "]}").getBytes(StandardCharsets.UTF_8));
        return dir;
    }

    @Test
    public void theCardsWordsAndThePicturesShape() {
        assertEquals("the lock screen", HostedHomeState.firstPicture(HostedSystem.IOS7));
        String words = HostedHomeState.notWhole(HostedSystem.IOS7, "x", "/d");
        assertTrue(words, words.endsWith("It goes in /d (Set up on the Setup page makes it from Apple's file on this phone)."));
        assertEquals("iOS 7 draws on the CPU (2D).", HostedGate.guestDrawLine(HostedSystem.IOS7, false, true));
        assertEquals("iOS 7 draws on the phone's GPU.", HostedGate.guestDrawLine(HostedSystem.IOS7, false, false));
        assertFalse(HostedDisplay.otherScreen(HostedSystem.IOS7, 640, 1136, 1440, 3120));
        assertFalse(HostedDisplay.otherScreen(HostedSystem.IOS7, 640, 1136, 2000, 2000));
        assertTrue(HostedDisplay.otherScreen(HostedSystem.IOS7, 1136, 640, 1136, 640));
    }

    /** A ready one's line names the chip, as iOS 27's does; the last run and the data stay in Details. */
    @Test
    public void theReadyLineNamesTheChipAndDetailsSaysWhatItIsNot() {
        HostedHomeState.Facts f = new HostedHomeState.Facts();
        f.system = HostedSystem.IOS7;
        f.checked = f.setWhole = f.engine = true;
        f.lastRun = "Last run: yesterday, stopped";
        f.chipLine = HostedCard.chipLine("SM8750");
        HostedGuestFacts.fill(f, f.system, true, null, true, false, false, "iOS 7 draws on the phone's GPU.", (id, args) -> "");
        HostedHomeState.State s = HostedHomeState.decide(f);
        assertEquals(SystemLine.Kind.READY, s.kind);
        assertEquals("on this phone's Snapdragon 8 Elite", s.line);
        assertTrue(s.full, s.full.contains(HostedGuestFacts.IOS7) && s.full.contains("Last run: yesterday"));
        assertTrue(HostedGuestFacts.IOS7, HostedGuestFacts.IOS7.contains("iPhone 5s") && HostedGuestFacts.IOS7.contains("No phone calls")
                && HostedGuestFacts.IOS7.contains("no App Store"));
        // another system's card says nothing of the kind
        HostedHomeState.Facts other = new HostedHomeState.Facts();
        HostedGuestFacts.fill(other, HostedSystem.IOS16, true, null, true, false, true, "x", (id, args) -> "");
        assertEquals("x", other.extra);
    }

    /** Before it is set up: Set up, "from Apple" without a time, and what it is in Details. */
    @Test
    public void notThereOffersSetUp() {
        HostedSetupHome.Facts sf = new HostedSetupHome.Facts();
        sf.system = HostedSystem.IOS7;
        sf.imageProblem = HostedSetupText.NOTHING;
        HostedHomeState.Facts f = new HostedHomeState.Facts();
        f.system = HostedSystem.IOS7;
        f.checked = true;
        f.setup = HostedSetupHome.line(sf);
        HostedHomeState.State s = HostedHomeState.decide(f);
        assertEquals(SystemLine.Kind.NOT_THERE, s.kind);
        assertEquals("from Apple", s.line);
        assertEquals(HostedGuestFacts.IOS7, s.full);
        assertEquals("Get iOS 7", SystemLine.of(s.kind, "iOS 7", s.line, s.button, 0, true, false).button);
    }

    @Test
    public void theGateDrawsOnTheAdrenoAndAsksNothing() {
        HostedGate.Facts f = new HostedGate.Facts();
        f.abi = "arm64-v8a";
        f.sdk = 37;
        f.release = "17";
        f.selftest = HostedSelftest.parse(HostedSelftestTest.S25_APP, 0, false);
        f.gpu = HostedGate.GPU_ADRENO;
        f.kernelRelease = "6.6.30-android15-8-g3a1e2b0c4d5f-abogki373145874-4k";
        f.model = "SM-S938B";
        f.totalRamBytes = 12L << 30;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS7);
        assertTrue(v.reasons.toString(), v.ok() && !v.cpuDraw);
        assertNull(v.note);
    }
}
