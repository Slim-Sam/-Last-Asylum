package ru.doublejoy.asylumhelper;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Synthetic self-test in the app cache: no game screenshots or profile data. */
final class EquipmentStorageSelfTest {
    // A 1x1 synthetic PNG, not a game item.
    private static final String PNG_HEX = "89504e470d0a1a0a0000000d4948445200000001000000010804000000b51c0c020000000b4944415478da6364f80f00010501012718e3660000000049454e44ae426082";
    private static byte[] png() {
        byte[] bytes = new byte[PNG_HEX.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(PNG_HEX.substring(i*2, i*2+2), 16);
        return bytes;
    }
    static void run(File cache) throws IOException {
        if (cache == null || !cache.isDirectory()) throw new IOException("Каталог теста недоступен");
        File testDir = new File(cache, "equipment-selftest-" + UUID.randomUUID());
        EquipmentObservationStore store = new EquipmentObservationStore(testDir);
        try {
            byte[] image = png();
            String first = store.append(image, "test-only-1", new JSONObject().put("level", 1));
            String second = store.append(image, "test-only-2", new JSONObject().put("level", 2));
            EquipmentObservationStore reopened = new EquipmentObservationStore(testDir);
            if (first.equals(second) || reopened.ids().size() != 2
                    || reopened.read(first).getJSONObject("observed").getInt("level") != 1
                    || reopened.read(second).getJSONObject("observed").getInt("level") != 2
                    || !Arrays.equals(image, reopened.readIcon(first))
                    || reopened.maySkipOpening(first) || reopened.maySkipOpening(second))
                throw new IOException("Тестовые данные не совпали");
        } catch (JSONException e) { throw new IOException("Ошибка тестовых данных", e); }
        // Test-only cache; Android may remove it. The profile and queue are untouched.
    }
}
