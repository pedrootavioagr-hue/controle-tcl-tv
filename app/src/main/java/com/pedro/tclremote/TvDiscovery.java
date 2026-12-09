package com.pedro.tclremote;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Finds Android TVs on the local Wi-Fi network automatically, using the
 * mDNS/NSD service that the Android TV Remote protocol advertises
 * ("_androidtvremote2._tcp"), so the user doesn't have to type the TV's IP.
 */
public class TvDiscovery {

    private static final String TAG = "TvDiscovery";
    private static final String SERVICE_TYPE = "_androidtvremote2._tcp.";

    public static class FoundTv {
        public final String name;
        public final String host;
        public FoundTv(String name, String host) {
            this.name = name;
            this.host = host;
        }
    }

    public interface Callback {
        void onFound(List<FoundTv> tvs);
    }

    private final NsdManager nsdManager;
    private final List<FoundTv> results = new ArrayList<>();
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private NsdManager.DiscoveryListener discoveryListener;
    private int pendingResolves = 0;

    public TvDiscovery(Context context) {
        nsdManager = (NsdManager) context.getApplicationContext()
                .getSystemService(Context.NSD_SERVICE);
    }

    /** Scans for ~4 seconds and calls back on the main thread with whatever it found. */
    public void search(Callback callback) {
        results.clear();
        finished.set(false);
        Handler mainHandler = new Handler(Looper.getMainLooper());

        discoveryListener = new NsdManager.DiscoveryListener() {
            @Override
            public void onDiscoveryStarted(String serviceType) {
                Log.i(TAG, "Discovery started");
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                synchronized (TvDiscovery.this) {
                    pendingResolves++;
                }
                resolve(serviceInfo, mainHandler);
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                Log.w(TAG, "Start discovery failed: " + errorCode);
                finish(mainHandler, callback);
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }
        };

        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
        } catch (Exception e) {
            Log.w(TAG, "discoverServices failed: " + e.getMessage());
            finish(mainHandler, callback);
            return;
        }

        mainHandler.postDelayed(() -> finish(mainHandler, callback), 4500);
    }

    private void resolve(NsdServiceInfo serviceInfo, Handler mainHandler) {
        NsdManager.ResolveListener resolveListener = new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                synchronized (TvDiscovery.this) {
                    pendingResolves--;
                }
            }

            @Override
            public void onServiceResolved(NsdServiceInfo serviceInfo) {
                synchronized (TvDiscovery.this) {
                    pendingResolves--;
                    String host = serviceInfo.getHost() != null
                            ? serviceInfo.getHost().getHostAddress() : null;
                    if (host != null) {
                        results.add(new FoundTv(serviceInfo.getServiceName(), host));
                    }
                }
            }
        };

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                nsdManager.resolveService(serviceInfo, java.util.concurrent.Executors.newSingleThreadExecutor(), resolveListener);
            } else {
                nsdManager.resolveService(serviceInfo, resolveListener);
            }
        } catch (Exception e) {
            synchronized (this) {
                pendingResolves--;
            }
        }
    }

    private void finish(Handler mainHandler, Callback callback) {
        if (finished.getAndSet(true)) return;
        try {
            if (discoveryListener != null) nsdManager.stopServiceDiscovery(discoveryListener);
        } catch (Exception ignored) {
        }
        // give pending resolves a brief moment to land
        mainHandler.postDelayed(() -> callback.onFound(new ArrayList<>(results)), 300);
    }
}
