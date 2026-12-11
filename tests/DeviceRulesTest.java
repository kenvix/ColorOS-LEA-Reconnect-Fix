package com.kenvix.coloros.leaudio.reconnectfix;

import java.util.UUID;

public final class DeviceRulesTest {
    private static final UUID LE_AUDIO = uuid16(0x184e);
    private static final UUID LE_1844 = uuid16(0x1844);
    private static final UUID LE_1846 = uuid16(0x1846);
    private static final UUID UNRELATED = UUID.fromString("12345678-1234-5678-9abc-def012345678");
    private static int checks;

    private DeviceRulesTest() {}

    public static void main(String[] args) {
        expect("type 2 with 184e", true, DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO}));
        expect("type 2 with 184e and 1844", true, DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO, LE_1844}));
        expect("type 2 with 184e and 1846", true, DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO, LE_1846}));
        expect("type 2 with 184e, 1844, and 1846", true,
                DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO, LE_1844, LE_1846}));

        expect("null UUID array", false, DeviceRules.isPureLeAudio(2, null));
        expect("empty UUID array", false, DeviceRules.isPureLeAudio(2, new UUID[]{}));
        expect("UUID array containing only null", false, DeviceRules.isPureLeAudio(2, new UUID[]{null}));
        expect("1844 without 184e", false, DeviceRules.isPureLeAudio(2, new UUID[]{LE_1844}));
        expect("1846 without 184e", false, DeviceRules.isPureLeAudio(2, new UUID[]{LE_1846}));
        expect("null entry before 184e", true, DeviceRules.isPureLeAudio(2, new UUID[]{null, LE_AUDIO}));
        expect("null entry after 184e", true, DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO, null}));
        expect("type 2 without 184e", false, DeviceRules.isPureLeAudio(2, new UUID[]{UNRELATED}));

        expect("type 1 with 184e", false, DeviceRules.isPureLeAudio(1, new UUID[]{LE_AUDIO}));
        expect("type 3 with 184e", false, DeviceRules.isPureLeAudio(3, new UUID[]{LE_AUDIO}));

        int[] classicUuids = {0x1108, 0x110a, 0x110b, 0x110d, 0x111e, 0x111f, 0x1131};
        for (int classic : classicUuids) {
            expect(String.format("classic UUID 0x%04x excludes device", classic), false,
                    DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO, uuid16(classic)}));
        }

        expect("unrelated 128-bit UUID alongside 184e", true,
                DeviceRules.isPureLeAudio(2, new UUID[]{LE_AUDIO, UNRELATED}));
        expect("unrelated 128-bit UUID without 184e", false,
                DeviceRules.isPureLeAudio(2, new UUID[]{UNRELATED}));
        System.out.printf("All %d DeviceRules checks passed.%n", checks);
    }

    private static void expect(String name, boolean expected, boolean actual) {
        if (expected != actual) {
            throw new AssertionError(name + ": expected " + expected + " but got " + actual);
        }
        checks++;
        System.out.println("PASS " + name);
    }

    private static UUID uuid16(int value) {
        return new UUID(((long) value << 32) | 0x1000L, 0x800000805f9b34fbL);
    }
}


