package com.pedro.tclremote;

import android.content.Context;
import android.util.Log;

import com.google.protobuf.ByteString;
import com.pedro.tclremote.proto.PairingProto.Configuration;
import com.pedro.tclremote.proto.PairingProto.Options;
import com.pedro.tclremote.proto.PairingProto.OuterMessage;
import com.pedro.tclremote.proto.PairingProto.PairingRequest;
import com.pedro.tclremote.proto.PairingProto.Secret;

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
 * ("polo" protocol) on TCP port 6467. Field numbers and message shapes here
 * match Google's real polo.proto exactly (verified against the
 * google-tv-pairing-protocol / androidtvremote2 reference implementation),
 * which is required for the TV to understand them.
 *
 * This only needs to run once per TV: after it succeeds the same client
 * certificate (see CertStore) is accepted by the TV for future
 * remote-control connections on port 6466.
 */
public class PairingClient {

    private static final String TAG = "PairingClient";
    public static final int PAIRING_PORT = 6467;
    private static final String SERVICE_NAME = "atvremote";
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
            send(out, base()
                    .setPairingRequest(PairingRequest.newBuilder()
                            .setServiceName(SERVICE_NAME)
                            .setClientName(CLIENT_NAME))
                    .build());
            OuterMessage resp1 = readMessage(in);
            checkOk(resp1);
            if (!resp1.hasPairingRequestAck()) {
                throw new Exception("TV não confirmou o pedido de pareamento (resposta inesperada)");
            }

            // 2. Offer hexadecimal 6-digit encoding, acting as input device
            Options.Encoding hexEncoding = Options.Encoding.newBuilder()
                    .setType(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL)
                    .setSymbolLength(6)
                    .build();

            send(out, base()
                    .setOptions(Options.newBuilder()
                            .addInputEncodings(hexEncoding)
                            .setPreferredRole(Options.RoleType.ROLE_TYPE_INPUT))
                    .build());
            OuterMessage resp2 = readMessage(in);
            checkOk(resp2);

            // 3. Confirm configuration -> TV now shows the code
            send(out, base()
                    .setConfiguration(Configuration.newBuilder()
                            .setEncoding(hexEncoding)
                            .setClientRole(Options.RoleType.ROLE_TYPE_INPUT))
                    .build());
            OuterMessage resp3 = readMessage(in);
            checkOk(resp3);
            if (!resp3.hasConfigurationAck()) {
                throw new Exception("TV não confirmou a configuração (resposta inesperada)");
            }

            // 4. Ask caller for the 6-char hex code shown on the TV
            String code = codeCallback.waitForCode();
            if (code == null) return false;
            code = code.trim().toUpperCase();
            if (code.length() != 6 || !code.matches("[0-9A-F]{6}")) {
                throw new Exception("Código deve ter exatamente 6 caracteres hexadecimais");
            }

            byte[] hash = computeSecret(localKey, peerKey, code);

            // first byte of the hash must match the first 2 hex chars of the code (checksum)
            int expectedFirstByte = Integer.parseInt(code.substring(0, 2), 16);
            if ((hash[0] & 0xFF) != expectedFirstByte) {
                throw new Exception("Código incorreto");
            }

            send(out, base()
                    .setSecret(Secret.newBuilder().setSecret(ByteString.copyFrom(hash)))
                    .build());

            OuterMessage finalResp = readMessage(in);
            checkOk(finalResp);
            boolean ok = finalResp.hasSecretAck();
            Log.i(TAG, "Pairing result ok=" + ok);
            return ok;
        }
    }

    private static OuterMessage.Builder base() {
        return OuterMessage.newBuilder()
                .setProtocolVersion(1)
                .setStatus(OuterMessage.Status.STATUS_OK);
    }

    private static void checkOk(OuterMessage msg) throws Exception {
        if (msg.getStatus() != OuterMessage.Status.STATUS_OK) {
            throw new Exception("TV retornou erro: " + msg.getStatus());
        }
    }

    private static byte[] computeSecret(RSAPublicKey localKey, RSAPublicKey peerKey, String code) throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(toUnsignedBytes(localKey.getModulus()));
        sha256.update(toUnsignedBytes(localKey.getPublicExponent()));
        sha256.update(toUnsignedBytes(peerKey.getModulus()));
        sha256.update(toUnsignedBytes(peerKey.getPublicExponent()));

        // chars[2:6] of the 6-char code (2 bytes), per the real protocol.
        String middle4 = code.substring(2, 6);
        sha256.update(hexToBytes(middle4));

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
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static void send(OutputStream out, OuterMessage message) throws Exception {
        byte[] body = message.toByteArray();
        writeVarint(out, body.length);
        out.write(body);
        out.flush();
    }

    private static OuterMessage readMessage(InputStream in) throws Exception {
        int length = readVarint(in);
        byte[] buf = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(buf, read, length - read);
            if (n < 0) throw new java.io.EOFException("TV closed the connection during pairing");
            read += n;
        }
        return OuterMessage.parseFrom(buf);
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
