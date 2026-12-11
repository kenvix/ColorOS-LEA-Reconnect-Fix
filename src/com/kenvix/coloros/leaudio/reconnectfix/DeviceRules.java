package com.kenvix.coloros.leaudio.reconnectfix;

import java.util.UUID;

public final class DeviceRules {
    private DeviceRules() {}

    public static boolean isPureLeAudio(int type, UUID[] uuids) {
        if (type != 2 || uuids == null) return false;
        boolean hasLeAudio = false;
        for (UUID uuid : uuids) {
            if (uuid == null) continue;
            if (uuid.equals(uuid16(0x184e))) hasLeAudio = true;
            for (int classic : new int[]{0x1108, 0x110a, 0x110b, 0x110d, 0x111e, 0x111f, 0x1131}) {
                if (uuid.equals(uuid16(classic))) return false;
            }
        }
        return hasLeAudio;
    }

    private static UUID uuid16(int value) {
        return new UUID(((long) value << 32) | 0x1000L, 0x800000805f9b34fbL);
    }
}


