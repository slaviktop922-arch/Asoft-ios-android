package com.asoft.ios;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

/** The phone gate's decisions and words (HostedGate): the S25 Ultra passes, the Galaxy S9+ and the others are refused with their own reasons. */
public class HostedGateTest {
    private static final long MIB = 1L << 20;

    /** The S25 Ultra: 12 GB (MemTotal 10,513 MiB), Adreno 830, kernel 6.6, Android 17, the engine's real selftest. */
    private static HostedGate.Facts s25() {
        HostedGate.Facts f = new HostedGate.Facts();
        f.abi = "arm64-v8a";
        f.sdk = 37;
        f.release = "17";
        f.selftest = HostedSelftest.parse(HostedSelftestTest.S25_APP, 0, false);
        f.gpu = HostedGate.GPU_ADRENO;
        f.kernelRelease = "6.6.30-android15-8-g3a1e2b0c4d5f-abogki373145874-4k";
        f.totalRamBytes = 10_513 * MIB;
        f.model = "SM-S938B";
        return f;
    }

    /** The Galaxy S9+ (SM-G965F): Exynos 9810 / Mali-G72, Armv8.0 (no PAC), kernel 4.9, Android 10, 6 GB. */
    private static HostedGate.Facts s9plus() {
        HostedGate.Facts f = new HostedGate.Facts();
        f.abi = "arm64-v8a";
        f.sdk = 29;
        f.release = "10";
        f.selftest = HostedSelftest.parse("[ 1.0] xnuhost I xnuhost: session ABI 1, mode takeover, pid 9\n"
                + "[ 1.0] xnuhost I host: page 4096, user VA 39 bits, counter 26000000 Hz, PAC no\n"
                + "[ 1.0] xnuhost I selftest: executable shared memfd mapping: yes\n"
                + "[ 1.0] xnuhost I selftest: task factory: started; system-call trapping (seccomp): yes\n"
                + "[ 1.0] xnuhost I selftest: this host lacks something xnuhost needs (see above)\n", 1 << 8, false);
        f.gpu = HostedGate.GPU_MALI;
        f.kernelRelease = "4.9.118-17301850";
        f.totalRamBytes = 5_700 * MIB;
        f.model = "SM-G965F";
        return f;
    }

    @Test
    public void ios16DoesNotSelectTheIos27VulkanRouteOnMali() {
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_MALI;
        f.vulkanCarried = true;
        f.vulkanVersion = HostedGate.VULKAN_MIN;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS16);
        assertTrue(v.reasons.toString(), v.ok());
        assertTrue(v.cpuDraw);
        assertFalse(v.vulkanDraw);
    }

    @Test
    public void theS25UltraPassesWithoutANote() {
        HostedGate.Verdict v = HostedGate.decide(s25(), HostedSystem.IOS27);
        assertTrue(v.reasons.toString(), v.ok());
        assertNull(v.problem());
        assertNull(v.note);
    }

    @Test
    public void aPhoneThatPassesEverythingButWasNotTriedGetsANoteNotARefusal() {
        HostedGate.Facts f = s25();
        f.model = "SM-S928B";        // a Galaxy S24 Ultra with the same Adreno-class numbers
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok());
        assertNull(v.problem());
        assertEquals("Not tested on this phone model yet: iOS 27 has only been run on the Galaxy S25 Ultra (this is a SM-S928B).", v.note);
        f.model = "";
        assertEquals("Not tested on this phone model yet: iOS 27 has only been run on the Galaxy S25 Ultra.", HostedGate.decide(f, HostedSystem.IOS27).note);
        // the S25 Ultra in its other variants is the tested one
        f.model = "SM-S938U1";
        assertNull(HostedGate.decide(f, HostedSystem.IOS27).note);
    }

    @Test
    public void aRefusedPhoneGetsNoNote() {
        HostedGate.Facts f = s25();
        f.model = "SM-S928B";
        f.sdk = 28;
        f.release = "9";
        f.gpu = HostedGate.GPU_MALI;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertFalse(v.ok());
        assertNull(v.note);
    }

    @Test
    public void theGalaxyS9PlusIsRefusedForItsCpuAndNoLongerForItsGpu() {
        HostedGate.Verdict v = HostedGate.decide(s9plus(), HostedSystem.IOS27);
        assertFalse(v.ok());
        assertEquals(Arrays.asList(
                "This phone's CPU has no pointer authentication (Armv8.3 and newer cores have it); iOS 27 needs it."),
                v.reasons);
        // its Mali GPU is no reason any more (CPU drawing), and a Mali phone's kernel is not judged
        assertTrue(v.cpuDraw);
        assertFalse(v.problem().contains("kernel"));
        assertFalse(v.problem().contains("GPU"));
        assertEquals(1, v.problem().split("\n").length);
        // its 6 GB is no reason of its own, and a phone that is out gets no caution
        assertNull(v.note);
    }

    @Test
    public void aPhoneWithoutArm64IsRefusedAndSaysWhatItReports() {
        HostedGate.Facts f = s25();
        f.abi = "armeabi-v7a";
        f.selftest = null;      // the engine is not run on it
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertEquals(Arrays.asList("iOS 27 needs a 64-bit ARM phone; this one reports armeabi-v7a."), v.reasons);
        f.abi = "";
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).problem().contains("reports no CPU type"));
    }

    @Test
    public void anOldAndroidIsRefusedWithItsVersion() {
        HostedGate.Facts f = s25();
        f.sdk = 28;
        f.release = "9";
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertEquals(Arrays.asList("iOS 27 needs Android 10 or newer; this phone has Android 9."), v.reasons);
        // Android 10 itself is the floor the screen's native code asks for (API 29)
        f.sdk = 29;
        f.release = "10";
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).ok());
        assertEquals(29, HostedGate.MIN_SDK);
        f.sdk = 27;
        f.release = "";
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).problem().contains("Android (27)"));
    }

    @Test
    public void theEnginesOwnCheckOfTheCpuAndTheKernelIsOneOfTheReasons() {
        HostedGate.Facts f = s25();
        f.selftest = HostedSelftest.parse("[ 1.0] xnuhost I xnuhost: session ABI 1, mode takeover, pid 9\n"
                + "[ 1.0] xnuhost I host: page 4096, user VA 39 bits, counter 19200000 Hz, PAC yes, keys shared across fork and threads\n"
                + "[ 1.0] xnuhost I selftest: executable shared memfd mapping: yes\n"
                + "[ 1.0] xnuhost I selftest: task factory: started; system-call trapping (seccomp): NO\n"
                + "[ 1.0] xnuhost I selftest: this host lacks something xnuhost needs (see above)\n", 1 << 8, false);
        assertEquals(Arrays.asList("This phone's kernel does not let an app trap system calls (seccomp); iOS 27 needs that."),
                HostedGate.decide(f, HostedSystem.IOS27).reasons);
    }

    @Test
    public void aMissingEngineIsAReasonNotASilentPass() {
        // arm64 and Android pass, so the engine's check would have run: no result means the engine is not in this build, and with
        // no check of the CPU and the kernel the phone cannot be said to pass
        HostedGate.Facts f = s25();
        f.selftest = null;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertFalse(v.ok());
        assertEquals(Arrays.asList("iOS 27's engine (libxnuhost.so) is not in this build, so this phone cannot be checked."), v.reasons);
        assertNull(v.note);
        // on a phone that failed the first checks the engine was left out on purpose: no second reason for it
        f.abi = "armeabi-v7a";
        assertEquals(1, HostedGate.decide(f, HostedSystem.IOS27).reasons.size());
        f.abi = "arm64-v8a";
        f.sdk = 28;
        f.release = "9";
        assertEquals(1, HostedGate.decide(f, HostedSystem.IOS27).reasons.size());
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).problem().contains("Android 10 or newer"));
    }

    @Test
    public void anAdrenoPhoneWithAnOldKernelHasATooOldGpuDriver() {
        HostedGate.Facts f = s25();
        f.kernelRelease = "5.4.147-qgki-24152309-abG991USQU4AUKB";      // a Snapdragon 888 phone on its launch kernel
        HostedGate.Verdict v = HostedGate.decide(f);
        assertTrue(v.reasons.toString(), v.ok());
        assertTrue(v.cpuDraw);
        assertEquals("This phone has an Adreno GPU, but its GPU driver is too old (Linux kernel 5.4; it needs 5.10 or newer; the engine's own test"
                + " of the driver could not be read)." + IOS27_TAIL, v.note);
    }

    private static final String IOS27_TAIL = " iOS 27 will be drawn by the CPU only, and that is slow: even on the fastest phone tried, the lock screen"
            + " took about two minutes. The wallpaper stays black, and games and 3D apps will not work.";

    private static final String NONE_PROBE = "variant=none direct=EINVAL thread=EPERM node=/dev/kgsl-3d0";

    /** system x GPU case x probe x kernel: in or out, cpuDraw, gpuUnusable, and the exact warning. */
    @Test
    public void decisionTableOverSystemGpuProbeAndKernel() {
        HostedSystem[] systems = {HostedSystem.IOS27, HostedSystem.IOS16, HostedSystem.WATCHOS, HostedSystem.MACOS};
        String oldK = "5.4.147-qgki", newK = "6.6.30-android15-8";
        for (HostedSystem s : systems) {
            String tail = s.ios27() ? IOS27_TAIL : s == HostedSystem.MACOS ? " macOS will be drawn by the CPU only, so it will open slower,"
                    + " and nothing that needs 3D will work. When macOS was last tried without the GPU, its window server kept restarting and the desktop did not come up."
                    : " " + s.name + " will be drawn by the CPU only, so it will open slower, and nothing that needs 3D will work.";
            // Adreno, driver fine: GPU
            HostedGate.Facts f = s25();
            HostedGate.Verdict v = HostedGate.decide(f, s);
            assertTrue(s.name, v.ok() && !v.cpuDraw && !v.gpuUnusable);
            assertNull(v.note);
            f.selftest = probed("variant=thread direct=EINVAL thread=ok node=/dev/kgsl-3d0");
            f.kernelRelease = oldK;
            v = HostedGate.decide(f, s);
            assertTrue(s.name, v.ok() && !v.cpuDraw);
            // Adreno, probe none: CPU, with the probe's facts, whatever the kernel says
            for (String k : new String[] {oldK, newK, ""}) {
                f = s25();
                f.selftest = probed(NONE_PROBE);
                f.kernelRelease = k;
                v = HostedGate.decide(f, s);
                assertTrue(s.name, v.ok() && v.cpuDraw && v.gpuUnusable);
                assertEquals("This phone has an Adreno GPU, but its GPU driver" + (k.isEmpty() ? "" : k.startsWith("5.4") ? " (Linux kernel 5.4)" : " (Linux kernel 6.6)")
                        + " does not take the guest's memory from the engine, neither directly nor through its helper thread (EINVAL / EPERM)." + tail, v.note);
            }
            // Adreno, no probe line: the kernel number decides
            f = s25();
            f.kernelRelease = oldK;
            v = HostedGate.decide(f, s);
            assertTrue(s.name, v.ok() && v.cpuDraw && v.gpuUnusable);
            assertEquals("This phone has an Adreno GPU, but its GPU driver is too old (Linux kernel 5.4; it needs 5.10 or newer; the engine's own"
                    + " test of the driver could not be read)." + tail, v.note);
            f.kernelRelease = "custom";
            v = HostedGate.decide(f, s);
            assertTrue(s.name, v.ok() && v.cpuDraw);
            assertEquals("This phone has an Adreno GPU, but its Linux kernel version could not be read (\"custom\"), so its GPU driver cannot be judged." + tail, v.note);
            f.kernelRelease = newK;
            assertFalse(HostedGate.decide(f, s).cpuDraw);
            // the kernel skip leaves the old kernel alone
            f.kernelRelease = oldK;
            f.skip = HostedGate.skips(Arrays.asList("kernel"));
            assertFalse(s.name, HostedGate.decide(f, s).cpuDraw);
            // no Adreno: Mali and other, whatever the probe and kernel
            f = s25();
            f.gpu = HostedGate.GPU_MALI;
            f.kernelRelease = oldK;
            v = HostedGate.decide(f, s);
            assertTrue(s.name, v.ok() && v.cpuDraw && v.gpuUnusable);
            assertEquals("This phone's GPU (Mali) has no GPU path in the app yet." + tail, v.note);
            f.gpu = HostedGate.GPU_OTHER;
            assertEquals("This phone's GPU has no GPU path in the app yet." + tail, HostedGate.decide(f, s).note);
            // the dev word on an Adreno phone: CPU, but the GPU is still usable (rooted is not refused)
            f = s25();
            f.devCpuDraw = true;
            v = HostedGate.decide(f, s);
            assertTrue(s.name, v.ok() && v.cpuDraw && !v.gpuUnusable);
            assertEquals("CPU drawing was asked for in dev-gate.txt on this Adreno phone." + tail, v.note);
            // the other checks still refuse, with no note
            f = s25();
            f.gpu = HostedGate.GPU_MALI;
            f.sdk = 28;
            f.release = "9";
            v = HostedGate.decide(f, s);
            assertFalse(s.name, v.ok());
            assertNull(v.note);
        }
    }

    @Test
    public void noTextNamesTheProduct() {
        for (HostedSystem s : new HostedSystem[] {HostedSystem.IOS27, HostedSystem.IOS16, HostedSystem.WATCHOS, HostedSystem.MACOS}) {
            HostedGate.Facts f = s25();
            f.gpu = HostedGate.GPU_MALI;
            String all = HostedGate.decide(f, s).note + HostedGate.cpuDrawTitle(s) + HostedGate.rootedRefusal(s) + HostedGate.CPU_DRAW_YES;
            assertFalse(all, all.contains(Brand.NAME));
        }
        assertEquals("iOS 27 will be drawn by the CPU only", HostedGate.cpuDrawTitle(HostedSystem.IOS27));
        assertEquals(HostedGate.CPU_DRAW_TITLE, HostedGate.cpuDrawTitle(HostedSystem.IOS27));
        assertEquals("watchOS will be drawn by the CPU only", HostedGate.cpuDrawTitle(HostedSystem.WATCHOS));
        assertEquals("iOS 16 will be drawn by the CPU only", HostedGate.cpuDrawTitle(HostedSystem.IOS16));
        assertEquals("macOS will be drawn by the CPU only", HostedGate.cpuDrawTitle(HostedSystem.MACOS));
        assertEquals("Start with CPU drawing", HostedGate.CPU_DRAW_YES);
        assertEquals("The rooted mode of macOS draws on the phone's GPU, and this phone's GPU cannot be used. Drawing by the CPU is available without root.",
                HostedGate.rootedRefusal(HostedSystem.MACOS));
    }

    @Test
    public void theGuestPanelLineAgreesWithTheGate() {
        assertEquals("No Metal add-on in the set: the watch draws on the CPU.", HostedGate.guestDrawLine(HostedSystem.WATCHOS, false, false));
        assertEquals("The Metal add-on is in the set: the watch gets the phone's GPU.", HostedGate.guestDrawLine(HostedSystem.WATCHOS, true, false));
        assertEquals("The Metal add-on is in the set, but this phone's GPU cannot be used: the watch draws on the CPU.",
                HostedGate.guestDrawLine(HostedSystem.WATCHOS, true, true));
        assertEquals("iOS 16 draws on the CPU (2D).", HostedGate.guestDrawLine(HostedSystem.IOS16, true, true));
    }

    /** An engine's output with the probe line of the GPU driver in it (what the self-test prints on an Adreno phone). */
    private static HostedSelftest.Result probed(String probe) {
        return HostedSelftest.parse(HostedSelftestTest.S25_APP.replace("[ 15544.990] xnuhost E memory",
                "[ 15544.990] xnuhost I selftest: kgsl import: " + probe + "\n[ 15544.990] xnuhost E memory"), 0, false);
    }

    @Test
    public void anOldKernelWhoseDriverTookTheImportFromTheHelperThreadPasses() {
        HostedGate.Facts f = s25();
        f.kernelRelease = "5.4.147-qgki-24152309-abG991USQU4AUKB";      // the msm-5.4 driver: refuses the memfd in place, takes it from the thread
        f.selftest = probed("variant=thread direct=EINVAL thread=ok node=/dev/kgsl-3d0");
        HostedGate.Verdict v = HostedGate.decide(f);
        assertTrue(v.reasons.toString(), v.ok());
        f.kernelRelease = "4.19.157-perf";
        assertTrue(HostedGate.decide(f).ok());
    }

    @Test
    public void aDriverThatTakesTheImportInPlaceNeedsNoKernelNumber() {
        HostedGate.Facts f = s25();
        f.selftest = probed("variant=direct direct=ok thread=ok node=/dev/kgsl-3d0");
        f.kernelRelease = "";
        assertTrue(HostedGate.decide(f).ok());
        f.kernelRelease = "custom";
        assertTrue(HostedGate.decide(f).ok());
    }

    @Test
    public void aDriverThatRefusesBothWaysIsOutWithWhatEachSaid() {
        HostedGate.Facts f = s25();
        f.kernelRelease = "5.4.147-qgki";
        f.selftest = probed("variant=none direct=EINVAL thread=EPERM node=/dev/kgsl-3d0");
        assertTrue(HostedGate.decide(f).ok());
        assertTrue(HostedGate.decide(f).cpuDraw);
        assertTrue(HostedGate.decide(f).note.startsWith("This phone has an Adreno GPU, but its GPU driver (Linux kernel 5.4) does not take the guest's"
                + " memory from the engine, neither directly nor through its helper thread (EINVAL / EPERM)."));
        f.kernelRelease = "";                                   // the words do not need the number
        assertTrue(HostedGate.decide(f).note.startsWith("This phone has an Adreno GPU, but its GPU driver does not take"));
        // even a new kernel is judged by what the engine saw
        f.kernelRelease = "6.6.30";
        assertTrue(HostedGate.decide(f).cpuDraw);
    }

    @Test
    public void aProbeThatFoundNoNodeFallsBackToTheKernelNumber() {
        HostedGate.Facts f = s25();
        f.selftest = probed("variant=absent node=/dev/kgsl-3d0 error=Permission denied");
        assertFalse(HostedGate.decide(f).cpuDraw);              // 6.6: as before
        f.kernelRelease = "5.4.147-qgki";
        assertTrue(HostedGate.decide(f).note.contains("too old"));
    }

    @Test
    public void theKernelSkipAlsoSkipsTheProbe() {
        HostedGate.Facts f = s25();
        f.selftest = probed("variant=none direct=EINVAL thread=EPERM node=/dev/kgsl-3d0");
        f.skip = HostedGate.skips(Arrays.asList("kernel"));
        assertTrue(HostedGate.decide(f).ok());
    }

    @Test
    public void theKernelFloorIs5Point10WhenTheProbeLineIsMissing() {
        HostedGate.Facts f = s25();
        for (String ok : new String[] {"5.10.0", "5.10.168-android12-9-00001-gfd9", "5.15.74-android13-8", "6.1.75", "6.6.30-android15-8", "7.0.1", "10.2"}) {
            f.kernelRelease = ok;
            assertTrue(ok, HostedGate.decide(f, HostedSystem.IOS27).ok());
        }
        for (String old : new String[] {"5.9.9", "5.4.147", "4.19.157-perf", "4.14.186+", "3.18.31-perf"}) {
            f.kernelRelease = old;
            HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
            assertTrue(old, v.ok() && v.cpuDraw);
            assertTrue(old, v.note.startsWith("This phone has an Adreno GPU, but its GPU driver is too old"));
        }
    }

    @Test
    public void anUnreadableKernelIsSaidAndNotGuessed() {
        HostedGate.Facts f = s25();
        f.kernelRelease = "";
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).note.startsWith("This phone has an Adreno GPU, but its Linux kernel version could not be"
                + " read (\"\"), so its GPU driver cannot be judged."));
        f.kernelRelease = "custom";
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).note.contains("\"custom\""));
    }

    @Test
    public void aGpuThatIsNeitherAdrenoNorMaliIsNamedForItsMissingNode() {
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_OTHER;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.reasons.toString(), v.ok());
        assertTrue(v.cpuDraw);
        assertTrue(v.note, v.note.startsWith("This phone's GPU has no GPU path in the app yet. iOS 27 will be drawn by the CPU only"));
        assertFalse(v.note, v.note.contains("Mali"));
    }

    private static final String MALI_NOTE = "This phone's GPU (Mali) has no GPU path in the app yet. iOS 27 will be drawn by the CPU only,"
            + " and that is slow: even on the fastest phone tried, the lock screen took about two minutes. The wallpaper stays black,"
            + " and games and 3D apps will not work.";

    @Test
    public void aMaliPhoneRunsIos27InCpuDrawingWithTheWarningAsItsNote() {
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_MALI;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.reasons.toString(), v.ok());
        assertTrue(v.cpuDraw);
        assertEquals(MALI_NOTE, v.note);
        // the default entry point is iOS 27
        assertTrue(HostedGate.decide(f).cpuDraw);
        // the model note and the memory note come after it
        f.model = "SM-S928B";
        f.totalRamBytes = 7_400 * MIB;
        String n = HostedGate.decide(f).note;
        assertTrue(n, n.startsWith(MALI_NOTE + "\nNot tested on this phone model yet") && n.contains("\nThis phone has 7.8 GB"));
    }

    /** A Mali phone whose build carries the Vulkan way, with Vulkan 1.3. */
    private static HostedGate.Facts maliWithVulkan() {
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_MALI;
        f.vulkanCarried = true;
        f.vulkanVersion = HostedGate.VULKAN_MIN | 255;       // 1.3.255
        return f;
    }

    @Test
    public void aMaliPhoneWithVulkan13DrawsIos27ThroughItsVulkanDriverWithAnHonestNote() {
        HostedGate.Verdict v = HostedGate.decide(maliWithVulkan(), HostedSystem.IOS27);
        assertTrue(v.reasons.toString(), v.ok());
        assertTrue(v.vulkanDraw);
        assertFalse(v.cpuDraw);
        // the rooted mode still has only the Adreno path
        assertTrue(v.gpuUnusable);
        assertEquals("iOS 27 is drawn on this phone's GPU (Mali) through its Vulkan driver (Vulkan 1.3). This way is new: it has only run on"
                + " a Galaxy S25 Ultra standing in for such a phone. The first start downloads its GPU library (about 20 MB, once) and prepares"
                + " its shaders, so it is slower. If drawing on the GPU"
                + " fails, iOS 27 is turned off with the reason and the next start draws on the CPU.", v.note);
        // a GPU the app does not name (Xclipse ...) is the same way
        HostedGate.Facts other = maliWithVulkan();
        other.gpu = HostedGate.GPU_OTHER;
        HostedGate.Verdict o = HostedGate.decide(other, HostedSystem.IOS27);
        assertTrue(o.vulkanDraw && !o.cpuDraw);
        assertTrue(o.note, o.note.startsWith("iOS 27 is drawn on this phone's GPU through its Vulkan driver (Vulkan 1.3)."));
        // the model note comes after it
        HostedGate.Facts m = maliWithVulkan();
        m.model = "SM-S928B";
        assertTrue(HostedGate.decide(m, HostedSystem.IOS27).note.contains("slower. If drawing on the GPU fails, iOS 27 is turned off with the"
                + " reason and the next start draws on the CPU.\nNot tested on this phone model yet"));
    }

    @Test
    public void onlyIos27HasTheVulkanWay() {
        for (HostedSystem s : new HostedSystem[] {HostedSystem.MACOS, HostedSystem.IOS16, HostedSystem.WATCHOS}) {
            HostedGate.Verdict v = HostedGate.decide(maliWithVulkan(), s);
            assertFalse(s.name, v.vulkanDraw);
            assertTrue(s.name, v.cpuDraw);
            assertTrue(s.name, v.note.startsWith("This phone's GPU (Mali) has no GPU path in the app yet. "));
        }
    }

    @Test
    public void withoutTheVulkanWayAMaliPhoneDrawsOnTheCpuAndSaysWhy() {
        // a build without the GPU process: the words of before
        HostedGate.Facts f = maliWithVulkan();
        f.vulkanCarried = false;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok() && v.cpuDraw && !v.vulkanDraw);
        assertEquals(MALI_NOTE, v.note);
        // an older Vulkan
        f = maliWithVulkan();
        f.vulkanVersion = (1 << 22) | (1 << 12) | 128;   // 1.1.128
        v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok() && v.cpuDraw && !v.vulkanDraw);
        assertTrue(v.note, v.note.startsWith("This phone's GPU (Mali) has Vulkan 1.1; drawing on it needs Vulkan 1.3 or newer. iOS 27 will be drawn by the CPU only"));
        f.vulkanVersion = 0;
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).note.startsWith("This phone's GPU (Mali) reports no Vulkan; drawing on it needs Vulkan 1.3 or newer."));
        // it failed here before
        f = maliWithVulkan();
        f.vulkanFailed = "the phone's Vulkan driver refused the GPU device: no shaderInt64";
        v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok() && v.cpuDraw && !v.vulkanDraw);
        assertTrue(v.note, v.note.startsWith("Drawing on this phone's GPU (Mali) failed at an earlier start (the phone's Vulkan driver refused the"
                + " GPU device: no shaderInt64). The app tries it again after its next update. iOS 27 will be drawn by the CPU only"));
        // the CPU dev word wins
        f = maliWithVulkan();
        f.devCpuDraw = true;
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).cpuDraw);
        assertFalse(HostedGate.decide(f, HostedSystem.IOS27).vulkanDraw);
    }

    /** The dev word cpu-draw is not visionOS's: it has no CPU picture (gpu=2d ends in a crash loop of its display server). */
    @Test
    public void theCpuDrawWordIsNotForVisionOS() {
        HostedGate.Facts f = s25();
        f.devCpuDraw = true;
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).cpuDraw);
        assertFalse(HostedGate.decide(f, HostedSystem.VISIONOS).cpuDraw);
    }


    @Test
    public void aLayerWithTheVulkan13AdapterTakesAnOlderVulkanAndSaysSo() {
        // the pinned layer names Vulkan 1.1 as its floor (runtime.json vulkan_layer.vulkan_min)
        HostedGate.Facts f = maliWithVulkan();
        f.vulkanMin = (1 << 22) | (1 << 12);
        f.vulkanVersion = (1 << 22) | (1 << 12) | 128;   // 1.1.128, a Mali-G78's r38 driver
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok() && v.vulkanDraw && !v.cpuDraw);
        assertEquals("iOS 27 is drawn on this phone's GPU (Mali) through its Vulkan driver (Vulkan 1.1). This way is new: it has only run on"
                + " a Galaxy S25 Ultra standing in for such a phone. An adapter builds the Vulkan 1.3 parts it needs over this older driver;"
                + " that part has not run on a phone yet, and some effects may be drawn less exactly. The first start downloads its GPU library"
                + " (about 20 MB, once) and prepares its shaders, so it is slower. If drawing on the GPU fails, iOS 27 is turned off with the"
                + " reason and the next start draws on the CPU.", v.note);
        // 1.2 too; 1.3 and newer need no adapter and say nothing of it
        f.vulkanVersion = (1 << 22) | (2 << 12);
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).vulkanDraw);
        f.vulkanVersion = HostedGate.VULKAN_MIN | 255;
        assertFalse(HostedGate.decide(f, HostedSystem.IOS27).note.contains("adapter"));
        // under the layer's floor: the CPU, with that floor in the words
        f.vulkanVersion = 1 << 22;                         // 1.0
        v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok() && v.cpuDraw && !v.vulkanDraw);
        assertTrue(v.note, v.note.startsWith("This phone's GPU (Mali) has Vulkan 1.0; drawing on it needs Vulkan 1.1 or newer."));
        // a failure at an earlier start still sends it to the CPU
        f.vulkanVersion = (1 << 22) | (1 << 12);
        f.vulkanFailed = "the phone's Vulkan driver refused the GPU device: no shaderInt64";
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).cpuDraw);
    }

    @Test
    public void theVulkanDevWordDrawsAnAdrenoPhoneThroughItsVulkanDriver() {
        HostedGate.Facts f = s25();
        f.devVulkanDraw = true;
        f.vulkanCarried = true;
        f.vulkanVersion = HostedGate.VULKAN_MIN;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok() && v.vulkanDraw && !v.cpuDraw && !v.gpuUnusable);
        assertTrue(v.note, v.note.startsWith("Drawing through the Vulkan driver was asked for in dev-gate.txt on this Adreno phone. iOS 27 is drawn"
                + " on this phone's GPU (Adreno) through its Vulkan driver (Vulkan 1.3)."));
        // not a skip; with cpu-draw too, the CPU wins
        assertTrue(HostedGate.skips(Arrays.asList(HostedGate.DEV_VULKAN_DRAW)).isEmpty());
        f.devCpuDraw = true;
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).cpuDraw);
        // without the word an Adreno phone is unchanged
        f = s25();
        f.vulkanCarried = true;
        f.vulkanVersion = HostedGate.VULKAN_MIN;
        v = HostedGate.decide(f, HostedSystem.IOS27);
        assertFalse(v.vulkanDraw || v.cpuDraw);
        assertNull(v.note);
    }

    @Test
    public void theEndOfARunWhoseGpuProcessFailedSaysWhatComesNext() {
        assertEquals("Drawing on this phone's GPU failed (the GPU process ended (signal 11)), so iOS 27 was turned off. The next start draws"
                + " on the CPU, which is slow; the app tries the GPU again after its next update.",
                HostedGate.vulkanFailedText(HostedSystem.IOS27, "the GPU process ended (signal 11)"));
        assertEquals("1.3", HostedGate.vulkanText(HostedGate.VULKAN_MIN));
        assertEquals("1.4", HostedGate.vulkanText((1 << 22) | (4 << 12) | 309));
    }

    @Test
    public void cpuDrawingChangesNoOtherCheck() {
        // ABI, Android, the engine's self-check, the depac map: all still refuse a Mali phone
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_MALI;
        f.sdk = 28;
        f.release = "9";
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertFalse(v.ok());
        assertNull(v.note);
        f = s25();
        f.gpu = HostedGate.GPU_MALI;
        f.abi = "armeabi-v7a";
        assertFalse(HostedGate.decide(f, HostedSystem.IOS27).ok());
        f = s25();
        f.gpu = HostedGate.GPU_MALI;
        f.selftest = null;
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).problem().contains("engine"));
    }

    @Test
    public void macOsOnAMaliPhoneRunsInCpuDrawingWithItsHonestSentence() {
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_MALI;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.MACOS);
        assertTrue(v.reasons.toString(), v.ok());
        assertTrue(v.cpuDraw);
        assertEquals("This phone's GPU (Mali) has no GPU path in the app yet. macOS will be drawn by the CPU only, so it will open slower,"
                + " and nothing that needs 3D will work. When macOS was last tried without the GPU, its window server kept restarting and the desktop did not come up.", v.note);
        assertFalse(HostedGate.decide(f, HostedSystem.IOS16).note.contains("window server"));
    }

    @Test
    public void anAdrenoPhoneIsUnchangedByCpuDrawing() {
        HostedGate.Verdict v = HostedGate.decide(s25(), HostedSystem.IOS27);
        assertTrue(v.ok());
        assertFalse(v.cpuDraw);
        assertNull(v.note);
        // an old kernel on Adreno is still refused (the kernel check is Adreno-only, as before)
        HostedGate.Facts f = s25();
        f.selftest = HostedSelftest.parse(HostedSelftestTest.S25_APP, 0, false);
        f.kernelRelease = "4.9.118";
        f.selftest.kgslImport = null;
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).cpuDraw);       // an old kernel on Adreno is CPU drawing now, not a refusal
    }

    @Test
    public void theDevWordTurnsAnAdrenoPhoneIntoCpuDrawing() {
        HostedGate.Facts f = s25();
        f.devCpuDraw = true;
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.ok());
        assertTrue(v.cpuDraw);
        assertTrue(v.note, v.note.startsWith("CPU drawing was asked for in dev-gate.txt on this Adreno phone. iOS 27 will be drawn by the CPU only"));
        // it is not a skip
        assertFalse(HostedGate.SKIPPABLE.contains(HostedGate.DEV_CPU_DRAW));
        assertTrue(HostedGate.skips(Arrays.asList("cpu-draw")).isEmpty());
    }

    @Test
    public void theDevWordIsReadFromTheFileAndAReleaseBuildNeverReadsIt() throws java.io.IOException {
        java.io.File f = java.io.File.createTempFile("dev-gate", ".txt");
        try {
            java.nio.file.Files.write(f.toPath(), Arrays.asList("# x", " CPU-Draw "), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(HostedGate.devNames(f, HostedGate.DEV_CPU_DRAW));
            // HostedDevice.facts sets devCpuDraw only when debuggable; the gate itself never looks at a file, so a facts object
            // without the flag (a release build) is an unchanged phone
            HostedGate.Facts rel = s25();
            assertFalse(rel.devCpuDraw);
            assertFalse(HostedGate.decide(rel, HostedSystem.IOS27).cpuDraw);
        } finally {
            f.delete();
        }
    }

    @Test
    public void theKernelIsNotJudgedWithoutAnAdreno() {
        HostedGate.Facts f = s25();
        f.gpu = HostedGate.GPU_MALI;
        f.kernelRelease = "4.9.118";
        assertEquals(0, HostedGate.decide(f, HostedSystem.IOS27).reasons.size());
    }

    @Test
    public void theMemoryCautionIsForAPhoneWhereNoSizeFits() {
        // 4096 MiB guest: needBytes = three quarters of it + 1.5 GiB (4608 MiB); Android keeps 5000 MiB or half the phone, the smaller
        HostedGate.Facts f = s25();
        assertTrue(HostedGate.decide(f).ok());
        assertNull(HostedGate.decide(f).note);
        assertEquals(4096, HostedRam.defaultFor(HostedSystem.IOS27, f.totalRamBytes));
        // below it a phone is let in with a caution and the smallest size: nothing measured says it cannot run
        f.totalRamBytes = 7_400 * MIB;
        HostedGate.Verdict low = HostedGate.decide(f);
        assertTrue(low.ok());
        assertEquals("This phone has 7.8 GB of memory; iOS 27 has only been run with 9.7 GB or more. It starts with 3 GB here instead of 4,"
                + " and Android may still close it.", low.note);
        assertEquals(3072, HostedRam.defaultFor(HostedSystem.IOS27, f.totalRamBytes));
        // the smallest size fits from twice its need (3840 MiB: half the phone is Android's): no caution from there
        f.totalRamBytes = 2 * HostedPrefs.needBytes(3072) - 2;
        assertNotNull(HostedGate.decide(f).note);
        f.totalRamBytes = 2 * HostedPrefs.needBytes(3072);
        assertTrue(HostedGate.decide(f).ok());
        assertNull(HostedGate.decide(f).note);
        assertEquals(3072, HostedRam.defaultFor(HostedSystem.IOS27, f.totalRamBytes));
        // a total that was not read fits everything
        assertEquals(4096, HostedRam.defaultFor(HostedSystem.IOS27, 0));
        // another model below the estimate carries both cautions, the model's first
        f.totalRamBytes = 7_400 * MIB;
        f.model = "SM-S928B";
        String both = HostedGate.decide(f).note;
        assertTrue(both, both.startsWith("Not tested on this phone model yet") && both.contains("\nThis phone has 7.8 GB"));
        // a phone that is out for another reason gets no caution
        f.sdk = 28;
        f.release = "9";
        assertNull(HostedGate.decide(f).note);
    }

    @Test
    public void aDevFileCanSkipTheEstimatesButNotTheFacts() {
        HostedGate.Facts f = s25();
        f.totalRamBytes = 7_400 * MIB;
        f.skip = new HashSet<>(Arrays.asList("ram"));
        assertTrue(HostedGate.decide(f, HostedSystem.IOS27).ok());
        f.skip = HostedGate.skips(Arrays.asList("# comment", "", " RAM ", "kernel", "pointer-authentication", "selftest"));
        assertEquals(new HashSet<>(Arrays.asList("ram", "kernel")), f.skip);
        // gpu skipped: a Mali phone passes the GPU check, and with no Adreno there is no kernel check either
        HostedGate.Facts m = s9plus();
        m.selftest = HostedSelftest.parse(HostedSelftestTest.S25_APP, 0, false);
        m.skip = new HashSet<>(Arrays.asList("gpu", "ram"));
        assertTrue(HostedGate.decide(m, HostedSystem.IOS27).ok());
    }

    @Test
    public void theDevWordForALimitNotSeenLiftedIsALineOfItsOwnAndNoSkip() throws java.io.IOException {
        java.io.File f = java.io.File.createTempFile("dev-gate", ".txt");
        try {
            java.nio.file.Files.write(f.toPath(), Arrays.asList("# the limit screens", "ram", "  Limit-Unseen  "));
            assertTrue(HostedGate.devNames(f, HostedGate.DEV_LIMIT_UNSEEN));
            assertFalse(HostedGate.devNames(f, "phantom"));
            // it is not one of the skips: the gate's own checks never see it
            assertEquals(new HashSet<>(Arrays.asList("ram")), HostedGate.skipsOf(f));
            assertFalse(HostedGate.SKIPPABLE.contains(HostedGate.DEV_LIMIT_UNSEEN));
            java.nio.file.Files.write(f.toPath(), Arrays.asList("limit-unseen-not", "phantom"));
            assertFalse(HostedGate.devNames(f, HostedGate.DEV_LIMIT_UNSEEN));
        } finally {
            f.delete();
        }
        assertFalse(HostedGate.devNames(new java.io.File(f.getPath() + ".gone"), HostedGate.DEV_LIMIT_UNSEEN));
        assertFalse(HostedGate.devNames(null, HostedGate.DEV_LIMIT_UNSEEN));
    }

    @Test
    public void theDevWordForALimitThatCannotBeLiftedIsItsOwnLineToo() throws java.io.IOException {
        assertEquals("limit-cannot", HostedGate.DEV_LIMIT_CANNOT);
        assertFalse(HostedGate.SKIPPABLE.contains(HostedGate.DEV_LIMIT_CANNOT));
        java.io.File f = java.io.File.createTempFile("dev-gate", ".txt");
        try {
            java.nio.file.Files.write(f.toPath(), Arrays.asList("# the warning's screen", " Limit-Cannot "));
            assertTrue(HostedGate.devNames(f, HostedGate.DEV_LIMIT_CANNOT));
            // one word does not stand for the other
            assertFalse(HostedGate.devNames(f, HostedGate.DEV_LIMIT_UNSEEN));
            assertTrue(HostedGate.skipsOf(f).isEmpty());
            java.nio.file.Files.write(f.toPath(), Arrays.asList("limit-unseen"));
            assertFalse(HostedGate.devNames(f, HostedGate.DEV_LIMIT_CANNOT));
        } finally {
            f.delete();
        }
    }

    @Test
    public void theGateNeverSkipsTheCpu() {
        Set<String> skippable = HostedGate.SKIPPABLE;
        assertFalse(skippable.contains("selftest"));
        assertFalse(skippable.contains("arm64"));
        assertFalse(skippable.contains("sdk"));
        assertTrue(skippable.contains("phantom"));
    }

    @Test
    public void everyReasonIsOneSentenceAboutThisPhoneNotJargon() {
        // the S9+ and an old Android on a phone with no Adreno: every line is a sentence ending in a full stop
        HostedGate.Facts f = s9plus();
        f.sdk = 28;
        f.release = "9";
        f.abi = "armeabi-v7a";
        HostedGate.Verdict v = HostedGate.decide(f, HostedSystem.IOS27);
        assertTrue(v.reasons.size() >= 3);
        for (String r : v.reasons) {
            assertTrue(r, r.endsWith("."));
            assertFalse(r, r.contains("\n"));
            assertFalse(r, r.contains("EINVAL") || r.contains("KGSL"));
        }
    }

    @Test
    public void kernelReleasesAsUnameAndProcVersionPrintThem() {
        assertArrayEquals(new int[] {6, 6}, HostedGate.kernelVersion("6.6.30-android15-8-g3a1e2b0c4d5f-ab12-4k"));
        assertArrayEquals(new int[] {5, 10}, HostedGate.kernelVersion("5.10.168-android12-9-00001-gfd9"));
        assertArrayEquals(new int[] {5, 4}, HostedGate.kernelVersion("5.4.147-qgki-g2b6"));
        assertArrayEquals(new int[] {4, 14}, HostedGate.kernelVersion("4.14.186+"));
        assertArrayEquals(new int[] {6, 1}, HostedGate.kernelVersion("6.1"));
        assertArrayEquals(new int[] {6, 6}, HostedGate.kernelVersion("  6.6.30  "));
        // nothing after the minor but letters or nothing at all
        assertArrayEquals(new int[] {5, 15}, HostedGate.kernelVersion("5.15android"));
        assertArrayEquals(new int[] {5, 10}, HostedGate.kernelVersion("5.10"));
        assertArrayEquals(new int[] {6, 12}, HostedGate.kernelVersion("6.12rc1"));
        assertArrayEquals(new int[] {5, 4}, HostedGate.kernelVersion("5.4+"));
        // the minor is the whole number: 5.1 followed by a digit is 5.15, never 5.1
        assertArrayEquals(new int[] {5, 150}, HostedGate.kernelVersion("5.150.1"));
        assertArrayEquals(new int[] {5, 15}, HostedGate.kernelVersion("Linux version 5.15.74-android13-8-gabc (build-user@host) (Android clang)"));
        assertNotNull(HostedGate.kernelVersion("3.18.31-perf"));
        assertNull(HostedGate.kernelVersion(null));
        assertNull(HostedGate.kernelVersion(""));
        assertNull(HostedGate.kernelVersion("six.six"));
        assertNull(HostedGate.kernelVersion("6"));
        assertNull(HostedGate.kernelVersion("6.x.1"));
        assertNull(HostedGate.kernelVersion("99999999999.1"));
    }

    @Test
    public void theTestedModelIsTheS25UltraInAnyVariant() {
        assertTrue(HostedGate.modelOk("SM-S938B"));
        assertTrue(HostedGate.modelOk("SM-S938U"));
        assertFalse(HostedGate.modelOk("SM-S936B"));      // the S25+
        assertFalse(HostedGate.modelOk("SM-G965F"));
        assertFalse(HostedGate.modelOk(null));
    }

    @Test
    public void macOsGetsTheSameVerdictInItsOwnWords() {
        HostedGate.Facts f = s25();
        assertTrue(HostedGate.decide(f, HostedSystem.MACOS).ok());
        f.model = "SM-S948B";
        assertEquals("Not tested on this phone model yet: macOS has only been run on the Galaxy S25 Ultra (this is a SM-S948B).",
                HostedGate.decide(f, HostedSystem.MACOS).note);
        HostedGate.Facts mali = s25();
        mali.gpu = HostedGate.GPU_MALI;
        HostedGate.Verdict v = HostedGate.decide(mali, HostedSystem.MACOS);
        assertTrue(v.ok());
        assertFalse(v.note, v.note.contains("iOS"));
        HostedGate.Facts no = s25();
        no.abi = "armeabi-v7a";
        no.sdk = 27;
        no.release = "8.1";
        no.selftest = null;
        assertTrue(HostedGate.decide(no, HostedSystem.MACOS).problem().contains("macOS needs a 64-bit ARM phone"));
        assertTrue(HostedGate.decide(no, HostedSystem.MACOS).problem().contains("macOS needs Android 10 or newer"));
        HostedGate.Facts missing = s25();
        missing.selftest = null;
        assertEquals(Arrays.asList("macOS's engine (libxnuhost.so) is not in this build, so this phone cannot be checked."),
                HostedGate.decide(missing, HostedSystem.MACOS).reasons);
        HostedGate.Facts small = s25();
        small.totalRamBytes = 7_800_000_000L;
        // little memory is a note, as for iOS 27, in macOS's words
        assertTrue(HostedGate.decide(small, HostedSystem.MACOS).ok());
        String low = HostedGate.decide(small, HostedSystem.MACOS).note;
        assertTrue(low, low.startsWith("This phone has 7.8 GB of memory; macOS has only been run with"));
        assertFalse(low, low.contains("iOS"));
    }
}
