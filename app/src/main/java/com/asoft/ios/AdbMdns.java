package com.asoft.ios;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Where this phone's Wireless debugging listens: adbd picks a new port at every switch-on, and another for
 * each pairing dialog, and says so only over mDNS on the Wi-Fi ("_adb-tls-connect._tcp", "_adb-tls-pairing._tcp").
 * Another phone on the same Wi-Fi may announce the same: only this phone's own addresses count.
 */
final class AdbMdns {
    static final String CONNECT = "_adb-tls-connect._tcp", PAIRING = "_adb-tls-pairing._tcp";

    interface Listener {
        /** This phone announces the service at @port; -1: it took the announcement back. */
        void port(int port);

        /** The resolved endpoint. Older listeners may keep consuming only the port. */
        default void service(InetAddress host, int port) {
            port(port);
        }
    }

    /** A resolved mDNS endpoint belonging to this phone. */
    static final class Endpoint {
        final InetAddress host;
        final int port;

        Endpoint(InetAddress host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    /** A numeric host string suitable for Socket/InetSocketAddress, or empty when unresolved. */
    static String hostText(InetAddress host) {
        return host == null ? "" : host.getHostAddress();
    }

    /** Prefer a real interface address over loopback when Android supplies both. */
    @SuppressWarnings("deprecation")
    private static InetAddress serviceHost(NsdServiceInfo info) {
        InetAddress host = info.getHost();
        if (host != null && !host.isLoopbackAddress()) {
            return host;
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            for (InetAddress address : info.getHostAddresses()) {
                if (address != null && !address.isLoopbackAddress()) {
                    return address;
                }
            }
        }
        return host;
    }

    private final NsdManager nsd;
    private final String type;
    private final Listener listener;
    private volatile boolean running;
    /** The announcement we passed on, to know its withdrawal. */
    private volatile String found;

    private final NsdManager.DiscoveryListener discovery = new NsdManager.DiscoveryListener() {
        @Override
        public void onStartDiscoveryFailed(String serviceType, int error) {
            running = false;
        }

        @Override
        public void onStopDiscoveryFailed(String serviceType, int error) {
        }

        @Override
        public void onDiscoveryStarted(String serviceType) {
        }

        @Override
        public void onDiscoveryStopped(String serviceType) {
        }

        @Override
        public void onServiceFound(NsdServiceInfo info) {
            resolve(info, 3);
        }

        @Override
        public void onServiceLost(NsdServiceInfo info) {
            if (running && info.getServiceName() != null && info.getServiceName().equals(found)) {
                found = null;
                listener.port(-1);
            }
        }
    };

    AdbMdns(Context c, String type, Listener listener) {
        nsd = c.getSystemService(NsdManager.class);
        this.type = type;
        this.listener = listener;
    }

    void start() {
        if (!running) {
            running = true;
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery);
        }
    }

    void stop() {
        if (running) {
            running = false;
            try {
                nsd.stopServiceDiscovery(discovery);
            } catch (IllegalArgumentException ignored) {
                // it never started
            }
        }
    }

    /** Android before 14 resolves one name at a time and fails the others: a few more tries. */
    private void resolve(NsdServiceInfo info, int triesLeft) {
        if (!running) {
            return;
        }
        nsd.resolveService(info, new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo i, int error) {
                if (triesLeft > 1) {
                    new Thread(() -> {
                        try {
                            Thread.sleep(400);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        resolve(info, triesLeft - 1);
                    }, "adb-mdns-retry").start();
                }
            }

            @Override
            public void onServiceResolved(NsdServiceInfo i) {
                if (running && isOwnService(i) && i.getPort() > 0) {
                    found = i.getServiceName();
                    listener.service(serviceHost(i), i.getPort());
                }
            }
        });
    }

    private static boolean isOwnService(NsdServiceInfo info) {
        if (info == null) {
            return false;
        }
        java.util.List<InetAddress> locals = localAddresses();
        @SuppressWarnings("deprecation")
        InetAddress host = info.getHost();
        if (ownAddress(host, locals)) {
            return true;
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            for (InetAddress a : info.getHostAddresses()) {
                if (ownAddress(a, locals)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static java.util.List<InetAddress> localAddresses() {
        java.util.List<InetAddress> list = new java.util.ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                list.addAll(Collections.list(n.getInetAddresses()));
            }
        } catch (SocketException | NullPointerException ignored) {
            // no interfaces to ask
        }
        return list;
    }

    /** True if @a is loopback or matches any raw IP bytes in @locals (ignoring IPv6 scope_id differences). */
    static boolean ownAddress(InetAddress a, Iterable<InetAddress> locals) {
        if (a == null) {
            return false;
        }
        if (a.isLoopbackAddress()) {
            return true;
        }
        byte[] target = a.getAddress();
        if (target == null) {
            return false;
        }
        for (InetAddress mine : locals) {
            if (mine != null && (mine.equals(a) || java.util.Arrays.equals(mine.getAddress(), target))) {
                return true;
            }
        }
        return false;
    }

    /** The endpoint this phone announces for @type, waiting up to @timeoutMs; null when none. Not on the main thread. */
    static Endpoint findEndpoint(Context c, String type, long timeoutMs) {
        CountDownLatch done = new CountDownLatch(1);
        Endpoint[] endpoint = {null};
        AdbMdns m = new AdbMdns(c, type, new Listener() {
            @Override
            public void port(int port) {
                // A withdrawal does not produce a usable endpoint.
            }

            @Override
            public void service(InetAddress host, int port) {
                if (host != null && port > 0) {
                    endpoint[0] = new Endpoint(host, port);
                    done.countDown();
                }
            }
        });
        m.start();
        try {
            done.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            m.stop();
        }
        return endpoint[0];
    }

    /** The port-only form kept for callers that do not open a socket. */
    static int find(Context c, String type, long timeoutMs) {
        Endpoint endpoint = findEndpoint(c, type, timeoutMs);
        return endpoint == null ? -1 : endpoint.port;
    }
}
