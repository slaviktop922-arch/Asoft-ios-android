package com.asoft.ios;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * visionOS's six synthetic rooms (the places Home shows behind its icons), taken out of Apple's visionOS 27.2 Simulator
 * Runtime with range requests: not the 7.65 GB archive, only the segments that hold them. The recipe (assets/setup/
 * vision-rooms.json, written by tools/guests-setup/gen_vision_rooms.py; no byte of Apple's in it) says which segments of the
 * AEA archive, where in them the disk image's blocks are, and which of those make each file. The archive's key is asked of
 * Apple's asset server at the time, as Xcode asks it. Every file is checked against its SHA-256, so a wrong byte anywhere
 * stops the setup. No Android classes: HostedRoomsTest runs it on a PC JVM.
 */
final class HostedRooms {
    private HostedRooms() {}

    /** The network: a range of a URL, and one POST to the asset server. */
    interface Source {
        byte[] range(String url, long off, int len) throws IOException;

        byte[] post(String url, byte[] body) throws IOException;
    }

    /** LZFSE: @src unpacked to exactly @size bytes. */
    interface Lz {
        byte[] decode(byte[] src, int size) throws IOException;
    }

    /** Called with the bytes fetched or written so far and what they go to. */
    interface Progress {
        void step(boolean fetching, long done, long total);
    }

    static final class Entry {
        String path, sha256;
        long size;
        /** [chunk (-1: zeros), offset in the chunk's plain bytes, length] */
        final List<long[]> pieces = new ArrayList<>();
    }

    static final class Recipe {
        String assetType, build, url, audience, server;
        long assetBytes, chunkBytes, downloadBytes, roomsBytes;
        byte[] salt;
        int profile, segmentBytes, clusterSegments;
        /** plaintext segment index -> [offset in the archive, stored size, plain size] */
        final Map<Long, long[]> segments = new LinkedHashMap<>();
        /** pbzx chunk index -> [offset of its header in the plaintext, stored size] */
        final Map<Long, long[]> pbzx = new HashMap<>();
        /** [plain size, 0 stored / 1 LZFSE, offset in the decompressed stream, stored size] */
        final List<long[]> chunks = new ArrayList<>();
        final List<Entry> files = new ArrayList<>();
    }

    private static final int MAX_PIECE = 4 << 20;
    static final int THREADS = 8;

    private static IOException bad(String what) {
        return new IOException("vision-rooms.json: " + what);
    }

    private static Map<?, ?> object(Object o, String what) throws IOException {
        if (!(o instanceof Map)) {
            throw bad(what + " is not an object");
        }
        return (Map<?, ?>) o;
    }

    private static List<?> list(Object o, String what) throws IOException {
        if (!(o instanceof List) || ((List<?>) o).isEmpty()) {
            throw bad(what + " is not a list with something in it");
        }
        return (List<?>) o;
    }

    private static long[] numbers(Object o, int n, String what) throws IOException {
        if (!(o instanceof List) || ((List<?>) o).size() != n) {
            throw bad(what + " is not " + n + " numbers");
        }
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            Object v = ((List<?>) o).get(i);
            if (!(v instanceof Double) || (Double) v != Math.rint((Double) v)) {
                throw bad(what + " is not " + n + " numbers");
            }
            out[i] = ((Double) v).longValue();
        }
        return out;
    }

    private static long num(Map<?, ?> m, String key) throws IOException {
        Object o = m.get(key);
        if (!(o instanceof Double) || (Double) o < 0) {
            throw bad("no number \"" + key + "\"");
        }
        return ((Double) o).longValue();
    }

    private static String str(Map<?, ?> m, String key) throws IOException {
        String s = MiniJson.str(m, key);
        if (s.isEmpty()) {
            throw bad("no \"" + key + "\"");
        }
        return s;
    }

    /** The recipe of @json, its own consistency checked. */
    static Recipe parse(String json) throws IOException {
        Map<?, ?> top = object(MiniJson.parse(json), "the recipe");
        if (num(top, "format") != 1) {
            throw bad("format " + num(top, "format") + " is not one this app reads");
        }
        Recipe r = new Recipe();
        Map<?, ?> asset = object(top.get("asset"), "\"asset\"");
        r.assetType = str(asset, "type");
        r.build = str(asset, "build");
        r.url = str(asset, "url");
        r.audience = str(asset, "audience");
        r.server = str(asset, "server");
        r.assetBytes = num(asset, "bytes");
        if (!r.url.startsWith("https://") || !r.server.startsWith("https://")) {
            throw bad("an address is not https");
        }
        Map<?, ?> aea = object(top.get("aea"), "\"aea\"");
        r.salt = Unpack.hex(str(aea, "salt"));
        r.profile = (int) num(aea, "profile");
        r.segmentBytes = (int) num(aea, "segmentBytes");
        r.clusterSegments = (int) num(aea, "clusterSegments");
        r.chunkBytes = num(top, "chunkBytes");
        if (r.segmentBytes <= 0 || r.segmentBytes > MAX_PIECE || r.clusterSegments <= 0 || r.chunkBytes <= 0 || r.chunkBytes > MAX_PIECE) {
            throw bad("a size of the archive's layout is out of range");
        }
        for (Object o : list(top.get("segments"), "\"segments\"")) {
            long[] s = numbers(o, 4, "a segment");
            if (s[2] <= 0 || s[2] > r.segmentBytes || s[3] < s[2] || s[3] > r.segmentBytes || s[1] + s[2] > r.assetBytes) {
                throw bad("segment " + s[0] + " is out of range");
            }
            r.segments.put(s[0], new long[] {s[1], s[2], s[3]});
        }
        for (Object o : list(top.get("pbzx"), "\"pbzx\"")) {
            long[] p = numbers(o, 3, "a pbzx chunk");
            if (p[2] != r.chunkBytes) {
                throw bad("a chunk the rooms are in is packed: this app cannot unpack it");
            }
            r.pbzx.put(p[0], new long[] {p[1], p[2]});
        }
        for (Object o : list(top.get("chunks"), "\"chunks\"")) {
            long[] c = numbers(o, 4, "a disk chunk");
            if (c[0] <= 0 || c[0] > MAX_PIECE || c[1] > 1 || c[3] <= 0 || c[3] > MAX_PIECE) {
                throw bad("a disk chunk is out of range");
            }
            r.chunks.add(c);
        }
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (Object o : list(top.get("files"), "\"files\"")) {
            Map<?, ?> f = object(o, "a file");
            Entry e = new Entry();
            e.path = str(f, "path");
            e.sha256 = str(f, "sha256");
            e.size = num(f, "size");
            if (!HostedImage.safePath(e.path) || !paths.add(e.path) || !e.sha256.matches("[0-9a-f]{64}") || f.containsKey("decmpfs")) {
                throw bad("the file \"" + e.path + "\" is not one this app takes");
            }
            long total = 0;
            for (Object p : list(f.get("pieces"), e.path + "'s pieces")) {
                long[] q = numbers(p, 3, e.path + "'s piece");
                if (q[0] < -1 || q[0] >= r.chunks.size() || q[1] < 0 || q[2] <= 0 || (q[0] >= 0 && q[1] + q[2] > r.chunks.get((int) q[0])[0])) {
                    throw bad(e.path + " has a piece outside its chunk");
                }
                e.pieces.add(q);
                total += q[2];
            }
            // the last block of a file is whole on the disk: the pieces may run past its size, never short of it
            if (total < e.size) {
                throw bad(e.path + "'s pieces are short of its size");
            }
            r.files.add(e);
        }
        Map<?, ?> dl = object(top.get("download"), "\"download\"");
        r.downloadBytes = num(dl, "bytes");
        r.roomsBytes = num(top, "roomsBytes");
        return r;
    }

    /** The archive's key, asked of Apple's asset server: the asset of the recipe's build and size. */
    static byte[] assetKey(Recipe r, Source src) throws IOException {
        String body = "{\"AssetAudience\":\"" + r.audience + "\",\"AssetType\":\"" + r.assetType + "\",\"ClientVersion\":2,"
                + "\"ClientData\":{\"AllowXmlFallback\":false,\"DeviceAccessClient\":\"xcodebuild\"},\"RequestedBuild\":\"" + r.build + "\"}";
        String answer = new String(src.post(r.server, body.getBytes(StandardCharsets.UTF_8)), StandardCharsets.US_ASCII).trim();
        // a signed token (header.payload.signature) with the assets in its payload; the files are checked against their own pins,
        // so the answer's signature is not what they rest on
        String[] parts = answer.split("\\.");
        String json = parts.length == 3 ? new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8) : answer;
        Object root = MiniJson.parse(json);
        Object assets = root instanceof Map ? ((Map<?, ?>) root).get("Assets") : null;
        if (assets instanceof List) {
            for (Object o : (List<?>) assets) {
                if (o instanceof Map && r.build.equals(MiniJson.str((Map<?, ?>) o, "Build"))
                        && (long) MiniJson.num((Map<?, ?>) o, "_DownloadSize", -1) == r.assetBytes) {
                    String key = MiniJson.str((Map<?, ?>) o, "ArchiveDecryptionKey");
                    if (!key.isEmpty()) {
                        return Base64.getDecoder().decode(key);
                    }
                }
            }
        }
        throw new IOException("Apple's asset server no longer offers the visionOS " + r.build + " simulator runtime this build takes the rooms from");
    }

    private static byte[] le32(long v) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt((int) v).array();
    }

    private static byte[] cat(String a, byte[] b) {
        byte[] s = a.getBytes(StandardCharsets.US_ASCII);
        byte[] out = java.util.Arrays.copyOf(s, s.length + b.length);
        System.arraycopy(b, 0, out, s.length, b.length);
        return out;
    }

    static String sha256(File f) throws IOException {
        try (InputStream in = Files.newInputStream(f.toPath())) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) {
                d.update(buf, 0, n);
            }
            return HostedHashList.hex(d.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static boolean there(File f, Entry e) throws IOException {
        return f.isFile() && f.length() == e.size && sha256(f).equals(e.sha256);
    }

    /** Every file of the recipe is under @rooms with its size and SHA-256. */
    static boolean complete(Recipe r, File rooms) throws IOException {
        for (Entry e : r.files) {
            if (!there(new File(rooms, e.path), e)) {
                return false;
            }
        }
        return true;
    }

    private static File segmentFile(File work, long n) {
        return new File(work, "seg-" + n);
    }

    /** The segments not yet in @work, a few at a time; a segment is whole or not there (written aside and renamed). */
    private static void fetch(Recipe r, Source src, File work, Progress p, BooleanSupplier cancelled) throws IOException {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<Long>> running = new ArrayList<>();
            long total = 0, done = 0;
            for (Map.Entry<Long, long[]> s : r.segments.entrySet()) {
                long off = s.getValue()[0];
                int len = (int) s.getValue()[1];
                total += len;
                File f = segmentFile(work, s.getKey());
                if (f.length() == len) {
                    done += len;
                    continue;
                }
                running.add(pool.submit(() -> {
                    if (cancelled.getAsBoolean()) {
                        throw new IOException("stopped");
                    }
                    byte[] b = src.range(r.url, off, len);
                    if (b.length != len) {
                        throw new IOException("Apple's server gave " + b.length + " of " + len + " bytes of the runtime");
                    }
                    File part = new File(f.getPath() + ".part");
                    try (OutputStream o = new FileOutputStream(part)) {
                        o.write(b);
                    }
                    if (!part.renameTo(f)) {
                        throw new IOException("a piece of the rooms could not be kept");
                    }
                    return (long) len;
                }));
            }
            for (Future<Long> x : running) {
                try {
                    done += x.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("stopped");
                } catch (ExecutionException e) {
                    Throwable c = e.getCause();
                    throw c instanceof IOException ? (IOException) c : new IOException(String.valueOf(c));
                }
                p.step(true, done, total);
                if (cancelled.getAsBoolean()) {
                    throw new IOException("stopped");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** The decrypted, unpacked plaintext and disk chunks, a few kept. */
    private static final class Reader {
        private final Recipe r;
        private final File work;
        private final Lz lz;
        private final byte[] main;
        private final Map<Long, byte[]> segments = keep(8), chunks = keep(4);

        Reader(Recipe r, File work, Lz lz, byte[] key) throws IOException {
            this.r = r;
            this.work = work;
            this.lz = lz;
            main = Unpack.hkdf(key, r.salt, cat("AEA_AMK", le32(r.profile)), 32);
        }

        private static Map<Long, byte[]> keep(final int n) {
            return new LinkedHashMap<Long, byte[]>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, byte[]> e) {
                    return size() > n;
                }
            };
        }

        private byte[] segment(long n) throws IOException {
            byte[] have = segments.get(n);
            if (have != null) {
                return have;
            }
            long[] s = r.segments.get(n);
            if (s == null) {
                throw bad("segment " + n + " is needed and not listed");
            }
            byte[] raw = Files.readAllBytes(segmentFile(work, n).toPath());
            if (raw.length != s[1]) {
                throw new IOException("a piece of the rooms on the phone is short: tap Resume");
            }
            byte[] ck = Unpack.hkdf(main, new byte[0], cat("AEA_CK", le32(n / r.clusterSegments)), 32);
            byte[] m = Unpack.hkdf(ck, new byte[0], cat("AEA_SK", le32(n % r.clusterSegments)), 80);
            byte[] plain;
            try {
                Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(m, 32, 32, "AES"), new IvParameterSpec(m, 64, 16));
                plain = c.doFinal(raw);
            } catch (java.security.GeneralSecurityException e) {
                throw new IOException(e);
            }
            if (s[1] != s[2]) {
                plain = lz.decode(plain, (int) s[2]);
            }
            segments.put(n, plain);
            return plain;
        }

        /** @n bytes of the decompressed pbzx stream from @off: every chunk the rooms are in is a stored one. */
        private byte[] stream(long off, int n) throws IOException {
            byte[] out = new byte[n];
            int at = 0;
            while (at < n) {
                long i = off / r.chunkBytes, o = off % r.chunkBytes;
                long[] c = r.pbzx.get(i);
                if (c == null) {
                    throw bad("chunk " + i + " is needed and not listed");
                }
                long pos = c[0] + 16 + o;
                byte[] seg = segment(pos / r.segmentBytes);
                int from = (int) (pos % r.segmentBytes);
                int k = (int) Math.min(n - at, Math.min(seg.length - from, r.chunkBytes - o));
                if (k <= 0) {
                    throw new IOException("the runtime's archive ends inside the rooms");
                }
                System.arraycopy(seg, from, out, at, k);
                at += k;
                off += k;
            }
            return out;
        }

        byte[] chunk(long k) throws IOException {
            byte[] have = chunks.get(k);
            if (have != null) {
                return have;
            }
            long[] c = r.chunks.get((int) k);
            byte[] b = stream(c[2], (int) c[3]);
            if (c[1] == 1) {
                b = lz.decode(b, (int) c[0]);
            }
            if (b.length != c[0]) {
                throw new IOException("a block of the runtime's disk image is not its size");
            }
            chunks.put(k, b);
            return b;
        }
    }

    /**
     * The rooms of @r under @rooms: fetches what @work does not have, then writes and checks every file that is not there
     * already. @work is emptied when all files are right.
     */
    static void make(Recipe r, Source src, Lz lz, File work, File rooms, Progress p, BooleanSupplier cancelled) throws IOException {
        if (complete(r, rooms)) {
            deleteFiles(work);
            return;
        }
        if (!work.isDirectory() && !work.mkdirs()) {
            throw new IOException("the folder for the rooms could not be made");
        }
        byte[] key = assetKey(r, src);
        fetch(r, src, work, p, cancelled);
        Reader in = new Reader(r, work, lz, key);
        long done = 0;
        for (Entry e : r.files) {
            File f = new File(rooms, e.path);
            if (!there(f, e)) {
                f.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(f)) {
                    long left = e.size;
                    for (long[] piece : e.pieces) {
                        int n = (int) Math.min(left, piece[2]);
                        if (n <= 0) {
                            break;
                        }
                        if (piece[0] < 0) {
                            o.write(new byte[n]);
                        } else {
                            o.write(in.chunk(piece[0]), (int) piece[1], n);
                        }
                        left -= n;
                        if (cancelled.getAsBoolean()) {
                            throw new IOException("stopped");
                        }
                    }
                }
                if (!there(f, e)) {
                    f.delete();
                    deleteFiles(work);
                    throw new IOException("the room file " + e.path + " is not the pinned one: its pieces are fetched again at the next Resume");
                }
            }
            done += e.size;
            p.step(false, done, r.roomsBytes);
        }
        deleteFiles(work);
    }

    private static void deleteFiles(File work) {
        File[] all = work.listFiles();
        for (File f : all == null ? new File[0] : all) {
            f.delete();
        }
        work.delete();
    }

    /** The network as the phone has it; @rootCa: Apple's root certificate, which the asset server's chain ends in. */
    static Source network(byte[] rootCa) {
        return new Source() {
            private byte[] retried(IOCall call) throws IOException {
                IOException last = null;
                for (int i = 0; i < 6; i++) {
                    try {
                        return call.run();
                    } catch (IOException e) {
                        last = e;
                        try {
                            Thread.sleep(1000L * (i + 1));
                        } catch (InterruptedException x) {
                            Thread.currentThread().interrupt();
                            throw new IOException("stopped");
                        }
                    }
                }
                throw last;
            }

            @Override
            public byte[] range(String url, long off, int len) throws IOException {
                return retried(() -> {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(30_000);
                    c.setReadTimeout(60_000);
                    c.setRequestProperty("Range", "bytes=" + off + "-" + (off + len - 1));
                    c.setRequestProperty("Accept-Encoding", "identity");
                    if (c.getResponseCode() != 206) {
                        int code = c.getResponseCode();
                        c.disconnect();
                        throw new IOException("Apple's server answered " + code + " for a range of the runtime");
                    }
                    try (InputStream in = c.getInputStream()) {
                        return Io.readAll(in);
                    }
                });
            }

            @Override
            public byte[] post(String url, byte[] body) throws IOException {
                return retried(() -> {
                    HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection();
                    try {
                        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
                        ks.load(null, null);
                        ks.setCertificateEntry("apple-root", CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(rootCa)));
                        TrustManagerFactory t = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                        t.init(ks);
                        SSLContext s = SSLContext.getInstance("TLS");
                        s.init(null, t.getTrustManagers(), null);
                        c.setSSLSocketFactory(s.getSocketFactory());
                    } catch (java.security.GeneralSecurityException e) {
                        throw new IOException(e);
                    }
                    c.setConnectTimeout(30_000);
                    c.setReadTimeout(60_000);
                    c.setDoOutput(true);
                    c.setRequestMethod("POST");
                    c.setRequestProperty("Content-Type", "application/json");
                    c.setRequestProperty("User-Agent", "asoft-setup");
                    try (OutputStream o = c.getOutputStream()) {
                        o.write(body);
                    }
                    if (c.getResponseCode() != 200) {
                        throw new IOException("Apple's asset server answered " + c.getResponseCode());
                    }
                    try (InputStream in = c.getInputStream()) {
                        return Io.readAll(in);
                    }
                });
            }
        };
    }

    private interface IOCall {
        byte[] run() throws IOException;
    }

    /** LZFSE by the app's native decoder (Unpack, Apple's lzfse). */
    static Lz nativeLz() {
        return (src, size) -> {
            ByteBuffer in = ByteBuffer.allocateDirect(src.length), out = ByteBuffer.allocateDirect(size + 1);
            in.put(src);
            long n = Unpack.lzfse(in, 0, src.length, out, size + 1);
            if (n != size) {
                throw new IOException("a block of the runtime does not unpack");
            }
            byte[] b = new byte[size];
            out.position(0);
            out.get(b);
            return b;
        };
    }
}
