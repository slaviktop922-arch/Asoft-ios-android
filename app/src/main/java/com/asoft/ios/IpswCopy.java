package com.asoft.ios;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** Tracks and safely copies the iOS 7 IPSW selected by the user. */
final class IpswCopy {
    static final IpswCopy IOS7 = new IpswCopy();
    private boolean running;
    private String failed = "";
    private long done, total;

    synchronized boolean begin(long bytes) {
        if (running) return false;
        running = true;
        failed = "";
        done = 0;
        total = bytes;
        return true;
    }

    void run(InputStream in, File out) throws IOException {
        byte[] buffer = new byte[1 << 20];
        try (OutputStream output = new FileOutputStream(out)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                long copied = add(read);
                if (copied > size()) {
                    throw new IOException("the file is longer than the expected IPSW size");
                }
                output.write(buffer, 0, read);
            }
        }
    }

    private synchronized long add(int bytes) {
        done += bytes;
        return done;
    }

    private synchronized long size() { return total; }

    synchronized void end(String why) {
        running = false;
        failed = why == null ? "" : why;
    }

    synchronized boolean running() { return running; }
    synchronized String failed() { return failed; }
    synchronized void forget() { failed = ""; }

    synchronized String line() {
        return String.format(Locale.ROOT,
                "Copying your IPSW file: %.2f of %.2f GB. Set up can start when it is done.",
                done / 1e9, total / 1e9);
    }

    static String taken(long rest) {
        return "Your IPSW file is ready: Set up uses it. Only " + SetupFormat.gb(rest)
                + " (a kernel file) still comes from Apple.";
    }
}
