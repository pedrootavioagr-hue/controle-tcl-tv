package com.pedro.tclremote;

import android.content.Context;
import android.util.Log;

import com.google.protobuf.ByteString;
import com.pedro.tclremote.proto.PairingProto.PairingConfiguration;
import com.pedro.tclremote.proto.PairingProto.PairingEncoding;
import com.pedro.tclremote.proto.PairingProto.PairingMessage;
import com.pedro.tclremote.proto.PairingProto.PairingOption;
import com.pedro.tclremote.proto.PairingProto.PairingRequest;
import com.pedro.tclremote.proto.PairingProto.PairingSecret;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Implements the pairing handshake of the Android TV Remote protocol v2
 * on TCP port 6467. This only needs to run once per TV: after it succeeds
 * the same client certificate (see CertStore) is accepted by the TV for
 * future remote-control connections on port 6466.
 */
public class PairingClient {

    private static final String TAG = "PairingClient";
    public static final int PAIRING_PORT = 6467;
    private static final String SERVICE_NAME = "pedrotclremote";
    private static final String CLIENT_NAME = "Controle TCL";

    public interface CodeCallback {
        /** Called once the TV is showing its pairing code; must return what the user typed. */
        String waitForCode();
    }

    public static boolean pair(Context context, String host, CodeCallback codeCallback) throws Exception {
        SSLContext sslContext = TvSslContext.build(context);
        SSLSocketFactory factory = sslContext.getSocketFactory();

        try (SSLSocket socket = (SSLSocket) factory.createSocket()) {
            socket.connect(new InetSocketAddress(host, PAIRING_PORT), 10000);
            socket.setSoTimeout(15000);
            socket.startHandshake();

            Certificate[] localCerts = socket.getSession().getLocalCertificates();
            Certificate[] peerCerts = socket.getSession().getPeerCertificates();
            RSAPublicKey localKey = (RSAPublicKey) localCerts[0].getPublicKey();
            RSAPublicKey peerKey = (RSAPublicKey) peerCerts[0].getPublicKey();

            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            // 1. Pairing request
            send(out, PairingMessage.newBuilder()
                    .setStatus("STATUS_OK")
                    .setProtocolVersion(2)
                    .setPairingRequest(PairingRequest.newBuilder()
                            .setServiceName(SERVICE_NAME)
                            .setClientName(CLIENT_NAME))
                    .build());
            PairingMessage resp1 = readMessage(in);
            Log.i(TAG, "pairing_request_ack received: " + resp1.hasPairingRequestAck());

            // 2. Offer hexadecimal 6-digit encoding
            PairingEncoding encoding = PairingEncoding.newBuilder()
                    .setType(PairingEncoding.EncodingType.ENCODING_TYPE_HEXADECIMAL)
                    .setSymbolLength(6)
                    .build();

            send(out, PairingMessage.newBuilder()
                    .setStatus("STATUS_OK")
                    .setProtocolVersion(2)
                    .setPairingOption(PairingOption.newBuilder()
                            .setInputEncoding(encoding)
                            .setPreferredRole(false))
                    .build());
            readMessage(in);

            // 3. Confirm configuration -> TV now shows the code
            send(out, PairingMessage.newBuilder()
                    .setStatus("STATUS_OK")
                    .setProtocolVersion(2)
                    .setPairingConfiguration(PairingConfiguration.newBuilder()
                            .setEncoding(encoding)
                            .setClientRole(1))
                    .build());
            readMessage(in);

            // 4. Ask caller for the code shown on the TV
            String code = codeCallback.waitForCode();
            if (code == null || code.trim().length() < 4) {
                return false;
            }
            code = code.trim().toUpperCase();

            byte[] secret = computeSecret(localKey, peerKey, code);

            send(out, PairingMessage.newBuilder()
                    .setStatus("STATUS_OK")
                    .setProtocolVersion(2)
                    .setPairingSecret(PairingSecret.newBuilder()
                            .setSecret(ByteString.copyFrom(secret)))
                    .build());

            PairingMessage finalResp = readMessage(in);
            boolean ok = "STATUS_OK".equals(finalResp.getStatus()) || finalResp.hasPairingSecretAck();
            Log.i(TAG, "Pairing result status=" + finalResp.getStatus());
            return ok;
        }
    }

    private static byte[] computeSecret(RSAPublicKey localKey, RSAPublicKey peerKey, String code) throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(toUnsignedBytes(localKey.getModulus()));
        sha256.update(toUnsignedBytes(localKey.getPublicExponent()));
        sha256.update(toUnsignedBytes(peerKey.getModulus()));
        sha256.update(toUnsignedBytes(peerKey.getPublicExponent()));

        // last 4 hex chars of the code, packed as 2 bytes
        String last4 = code.length() >= 4 ? code.substring(code.length() - 4) : code;
        byte[] codeBytes = hexToBytes(last4);
        sha256.update(codeBytes);

        return sha256.digest();
    }

    private static byte[] toUnsignedBytes(java.math.BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return bytes;
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[(len + 1) / 2];
        int outIdx = 0;
        int i = 0;
        if (len % 2 != 0) {
            out[outIdx++] = (byte) Character.digit(hex.charAt(0), 16);
            i = 1;
        }
        for (; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            out[outIdx++] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static void send(OutputStream out, PairingMessage message) throws Exception {
        byte[] body = message.toByteArray();
        writeVarint(out, body.length);
        out.write(body);
        out.flush();
    }

    private static PairingMessage readMessage(InputStream in) throws Exception {
        int length = readVarint(in);
        byte[] buf = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(buf, read, length - read);
            if (n < 0) throw new java.io.EOFException("TV closed the connection during pairing");
            read += n;
        }
        return PairingMessage.parseFrom(buf);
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
            if (b < 0) throw new java.io.EOFException("TV closed the connection");
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        return result;
    }
}
