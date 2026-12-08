package com.pedro.tclremote;

import android.content.Context;
import android.util.Log;

import com.pedro.tclremote.proto.RemoteProto.RemoteConfigure;
import com.pedro.tclremote.proto.RemoteProto.RemoteDeviceInfo;
import com.pedro.tclremote.proto.RemoteProto.RemoteKeyInject;
import com.pedro.tclremote.proto.RemoteProto.RemoteMessage;
import com.pedro.tclremote.proto.RemoteProto.RemotePingRequest;
import com.pedro.tclremote.proto.RemoteProto.RemotePingResponse;
import com.pedro.tclremote.proto.RemoteProto.RemoteSetActive;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Keeps a persistent TLS connection to the TV on port 6466 (remote control
 * channel of the Android TV Remote protocol v2) and sends key presses.
 * Must be used after PairingClient.pair() has succeeded at least once,
 * since it reuses the same client certificate stored by CertStore.
 */
public class RemoteClient {

    private static final String TAG = "RemoteClient";
    public static final int REMOTE_PORT = 6466;

    // Android KeyEvent codes, shared by this protocol.
    public static final int KEYCODE_POWER = 26;
    public static final int KEYCODE_HOME = 3;
    public static final int KEYCODE_BACK = 4;
    public static final int KEYCODE_MENU = 82;
    public static final int KEYCODE_DPAD_UP = 19;
    public static final int KEYCODE_DPAD_DOWN = 20;
    public static final int KEYCODE_DPAD_LEFT = 21;
    public static final int KEYCODE_DPAD_RIGHT = 22;
    public static final int KEYCODE_DPAD_CENTER = 23;
    public static final int KEYCODE_VOLUME_UP = 24;
    public static final int KEYCODE_VOLUME_DOWN = 25;
    public static final int KEYCODE_VOLUME_MUTE = 164;
    public static final int KEYCODE_CHANNEL_UP = 166;
    public static final int KEYCODE_CHANNEL_DOWN = 167;

    private static final int DIRECTION_SHORT = 3;

    public interface Listener {
        void onConnected();
        void onDisconnected(String reason);
    }

    private final Context context;
    private final String host;
    private final Listener listener;

    private SSLSocket socket;
    private OutputStream out;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final LinkedBlockingQueue<RemoteMessage> sendQueue = new LinkedBlockingQueue<>();
    private Thread readThread;
    private Thread writeThread;

    public RemoteClient(Context context, String host, Listener listener) {
        this.context = context.getApplicationContext();
        this.host = host;
        this.listener = listener;
    }

    public void connect() {
        if (running.get()) return;
        running.set(true);
        new Thread(this::runConnectionLoop, "tv-remote-conn").start();
    }

    private void runConnectionLoop() {
        try {
            SSLContext sslContext = TvSslContext.build(context);
            SSLSocketFactory factory = sslContext.getSocketFactory();
            socket = (SSLSocket) factory.createSocket();
            socket.connect(new InetSocketAddress(host, REMOTE_PORT), 8000);
            socket.setSoTimeout(20000);
            socket.startHandshake();

            InputStream in = socket.getInputStream();
            out = socket.getOutputStream();

            // Initial handshake expected by the TV.
            send(RemoteMessage.newBuilder()
                    .setRemoteConfigure(RemoteConfigure.newBuilder()
                            .setCode1(622)
                            .setDeviceInfo(RemoteDeviceInfo.newBuilder()
                                    .setModel("ControleTCL")
                                    .setVendor("Pedro")
                                    .setPackageName("com.pedro.tclremote")
                                    .setAppVersion("1.0")))
                    .build());

            send(RemoteMessage.newBuilder()
                    .setRemoteSetActive(RemoteSetActive.newBuilder().setActive(1))
                    .build());

            if (listener != null) listener.onConnected();

            writeThread = new Thread(() -> {
                try {
                    while (running.get()) {
                        RemoteMessage msg = sendQueue.take();
                        writeFrame(out, msg);
                    }
                } catch (InterruptedException ignored) {
                } catch (Exception e) {
                    Log.w(TAG, "write loop ended: " + e.getMessage());
                }
            }, "tv-remote-write");
            writeThread.start();

            // Read loop: answer pings, ignore everything else.
            while (running.get()) {
                RemoteMessage incoming = readFrame(in);
                if (incoming == null) break;
                if (incoming.hasRemotePingRequest()) {
                    RemotePingRequest ping = incoming.getRemotePingRequest();
                    send(RemoteMessage.newBuilder()
                            .setRemotePingResponse(RemotePingResponse.newBuilder()
                                    .setVal1(ping.getVal1()))
                            .build());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "connection ended: " + e.getMessage());
        } finally {
            running.set(false);
            closeQuietly();
            if (listener != null) listener.onDisconnected(host);
        }
    }

    /** Sends a single short key press (press+release in one message). */
    public void sendKey(int keyCode) {
        if (!running.get()) return;
        sendQueue.offer(RemoteMessage.newBuilder()
                .setRemoteKeyInject(RemoteKeyInject.newBuilder()
                        .setKeyCode(keyCode)
                        .setDirection(DIRECTION_SHORT))
                .build());
    }

    private void send(RemoteMessage msg) throws Exception {
        writeFrame(out, msg);
    }

    public void disconnect() {
        running.set(false);
        if (writeThread != null) writeThread.interrupt();
        closeQuietly();
    }

    private void closeQuietly() {
        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {
        }
    }

    public boolean isConnected() {
        return running.get();
    }

    private static void writeFrame(OutputStream out, RemoteMessage message) throws Exception {
        byte[] body = message.toByteArray();
        synchronized (out) {
            writeVarint(out, body.length);
            out.write(body);
            out.flush();
        }
    }

    private static RemoteMessage readFrame(InputStream in) throws Exception {
        int length = readVarint(in);
        if (length < 0) return null;
        byte[] buf = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(buf, read, length - read);
            if (n < 0) return null;
            read += n;
        }
        return RemoteMessage.parseFrom(buf);
    }

    private static void writeVarint(OutputStream out, int value) throws Exception {
        while (true) {
            if ((value & ~0x7F) == 0) {
                out.write(value);
                return;
            } else {
                out.write((value & 0x7F) | 0x80);
                value >>>= 7;
            }
        }
    }

    private static int readVarint(InputStream in) throws Exception {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = in.read();
            if (b < 0) return -1;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 35) throw new Exception("varint too long");
        }
        return result;
    }
}
