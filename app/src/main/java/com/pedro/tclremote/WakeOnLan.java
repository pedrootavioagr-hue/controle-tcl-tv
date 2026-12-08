package com.pedro.tclremote;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * Sends a Wake-on-LAN "magic packet" so the TV can be turned on from full
 * standby (network still alive, but not reachable via TCP). Requires the
 * TV's MAC address and that Wake-on-LAN is enabled in the TV's network
 * settings.
 */
public class WakeOnLan {

    public static void wake(String macAddress, String broadcastAddress) throws Exception {
        byte[] macBytes = parseMac(macAddress);
        byte[] packet = new byte[6 + 16 * macBytes.length];
        for (int i = 0; i < 6; i++) {
            packet[i] = (byte) 0xFF;
        }
        for (int i = 6; i < packet.length; i += macBytes.length) {
            System.arraycopy(macBytes, 0, packet, i, macBytes.length);
        }

        InetAddress address = InetAddress.getByName(
                broadcastAddress == null || broadcastAddress.isEmpty() ? "255.255.255.255" : broadcastAddress);

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            DatagramPacket udp = new DatagramPacket(packet, packet.length, address, 9);
            socket.send(udp);
        }
    }

    private static byte[] parseMac(String mac) {
        String[] parts = mac.trim().split("[:\\-]");
        if (parts.length != 6) {
            throw new IllegalArgumentException("MAC inválido, use o formato AA:BB:CC:DD:EE:FF");
        }
        byte[] bytes = new byte[6];
        for (int i = 0; i < 6; i++) {
            bytes[i] = (byte) Integer.parseInt(parts[i], 16);
        }
        return bytes;
    }

    /** Best-effort broadcast address for the current Wi-Fi subnet, assuming a /24. */
    public static String guessBroadcastFromIp(String tvIp) {
        try {
            String[] parts = tvIp.split("\\.");
            if (parts.length == 4) {
                return parts[0] + "." + parts[1] + "." + parts[2] + ".255";
            }
        } catch (Exception ignored) {
        }
        return "255.255.255.255";
    }
}
