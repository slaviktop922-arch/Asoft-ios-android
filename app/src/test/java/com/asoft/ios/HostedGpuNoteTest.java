package com.asoft.ios;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

/** HostedRun.gpuNote: xnuhost's one line about the GPU (main.c, gpu3d_kgsl.c), as the app log says it after the first frame. */
public class HostedGpuNoteTest {
    private static final String ON = "[     1.204] I gpu: drm2kgsl on /dev/kgsl-3d0: chip 0x44010000 (gpu id 810), GPU addresses 0x100000000 + 63 GiB, "
            + "3 priorities; pool 512 MiB; runs of pages (auto)";

    @Test
    public void theAdrenoLineSaysThreeD() {
        assertEquals("gpu: 3D on the phone's GPU (drm2kgsl on /dev/kgsl-3d0: chip 0x44010000 (gpu id 810), GPU addresses 0x100000000 + 63 GiB, "
                + "3 priorities; pool 512 MiB; runs of pages (auto))", HostedRun.gpuNote("[     0.010] I disk 0: image\n" + ON + "\n"));
    }

    @Test
    public void backendSelectionTimeComesFromTheEngineMonotonicTimestamp() {
        assertEquals(1204, HostedRun.gpuInitMs(ON));
        assertEquals(1100, HostedRun.gpuInitMs("[     1.100] I gpu: 2D only: /dev/kgsl-3d0: Permission denied\\n"));
        assertEquals(301, HostedRun.gpuInitMs("[     0.300] I gpu-host: started libasoftgpuhost.so (pid 9)\\n"
                + "[     0.301] I gpu: asoft-gpu=remote: /arm-io/reims-gpu\\n"));
        assertEquals(-1, HostedRun.gpuInitMs("no graphics backend line"));
    }

    @Test
    public void theTwoDLineSaysWhy() {
        assertEquals("gpu: 2D only, iOS draws on the CPU: /dev/kgsl-3d0: Permission denied",
                HostedRun.gpuNote("[     1.100] I gpu: 2D only: /dev/kgsl-3d0: Permission denied\n"));
    }

    @Test
    public void theVulkanLineSaysThreeDThroughTheVulkanDriver() {
        assertEquals("gpu: 3D on the phone's GPU through its Vulkan driver (asoft-gpu=remote: /arm-io/reims-gpu: registers 0x2a0000000 + 0x10000,"
                + " region 0x9c0000000 + 1024 MiB (memfd offset 0x100000000), SPIs 300..303)",
                HostedRun.gpuNote("[     0.300] I gpu-host: started libasoftgpuhost.so (pid 9)\n[     0.301] I gpu: asoft-gpu=remote: /arm-io/reims-gpu:"
                        + " registers 0x2a0000000 + 0x10000, region 0x9c0000000 + 1024 MiB (memfd offset 0x100000000), SPIs 300..303\n"));
        // its failure line is not it
        assertNull(HostedRun.gpuNote("[     0.300] E gpu: asoft-gpu=remote: the GPU process could not be started\n"));
    }

    @Test
    public void laterGpuLinesAreNotTheStartsLine() {
        // the 60 s counters and the blob table also start with "gpu: ": only the start's line answers
        assertNull(HostedRun.gpuNote("[    60.000] I gpu: blob table: 64 slots (12 blobs live)\n[    61.000] I gpu: 60 s host: backboardd fences 9\n"));
        assertNull(HostedRun.gpuNote(""));
        assertNull(HostedRun.gpuNote((String) null));
    }

    @Test
    public void theLogFileIsReadFromItsStart() throws IOException {
        File log = File.createTempFile("xnuhost", ".log");
        try {
            Files.write(log.toPath(), ("[     0.001] I start\n" + ON + "\n").getBytes(StandardCharsets.UTF_8));
            assertEquals(HostedRun.gpuNote(ON), HostedRun.gpuNote(log));
            assertNull(HostedRun.gpuNote(new File(log.getPath() + ".missing")));
        } finally {
            log.delete();
        }
    }
}
