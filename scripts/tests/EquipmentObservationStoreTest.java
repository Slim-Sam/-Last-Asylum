package ru.doublejoy.asylumhelper;

import java.io.File;
import java.nio.file.Files;
import java.util.Base64;
import org.json.JSONObject;

/** JVM tests using org.json, not an Android/BlueStacks integration test. */
public class EquipmentObservationStoreTest {
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    interface Throwing { void run() throws Exception; }
    static void fails(Throwing work) throws Exception {
        try { work.run(); throw new AssertionError("Expected IOException"); }
        catch (java.io.IOException expected) { }
    }
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0], "observations");
        byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        EquipmentObservationStore store = new EquipmentObservationStore(dir);
        JSONObject fields = new JSONObject().put("hero", "Марлена").put("slot", "weapon").put("level", 60);
        String a = store.append(png, "screens/1.png", fields);
        fields.put("level", 70);
        String b = store.append(png, "screens/2.png", fields);
        check(!a.equals(b), "different observations merged");
        check(store.ids().size() == 2, "two observations not stored");
        EquipmentObservationStore reloaded = new EquipmentObservationStore(dir);
        JSONObject first = reloaded.read(a), second = reloaded.read(b);
        check(first.getJSONObject("observed").getInt("level") == 60, "history changed");
        check(second.getJSONObject("observed").getInt("level") == 70, "new observation missing");
        check(java.util.Arrays.equals(png, reloaded.readIcon(a)), "icon not restored");
        check(!reloaded.maySkipOpening(a) && !reloaded.maySkipOpening(b) && !reloaded.maySkipOpening("missing"), "unsafe skip");
        new File(dir, ".pending-not-finished").mkdir();
        check(reloaded.ids().size() == 2, "pending observation published");
        fails(() -> reloaded.append(new byte[]{1}, "source", fields));
        fails(() -> reloaded.append(png, " ", fields));
        fails(() -> reloaded.read("../outside"));
        fails(() -> reloaded.append(png, "source", new JSONObject().put("huge", new String(new char[300000]).replace('\0', 'x'))));
        check(reloaded.ids().size() == 2, "invalid input changed entries");
        Files.write(new File(dir, a + "/icon.png").toPath(), new byte[]{1, 2});
        fails(() -> reloaded.read(a));
        fails(() -> reloaded.readIcon(a));
        check(reloaded.read(b).getJSONObject("observed").getInt("level") == 70, "another observation damaged");
        // Bounded store: the first append of a new instance (one run) keeps the newest cap-1 records
        // and removes interrupted staging directories; existing records are never modified.
        File capped = new File(args[0], "capped");
        EquipmentObservationStore cap1 = new EquipmentObservationStore(capped, 3);
        String[] old = new String[3];
        for (int i = 0; i < 3; i++) old[i] = cap1.append(png, "screens/c" + i + ".png", new JSONObject().put("n", i));
        for (int i = 0; i < 3; i++) check(new File(capped, old[i] + "/observation.json").setLastModified(1000000000000L + i * 60000L), "mtime");
        File stale = new File(capped, ".pending-stale"); check(stale.mkdir() && new File(stale, "icon.png").createNewFile(), "stale pending");
        EquipmentObservationStore cap2 = new EquipmentObservationStore(capped, 3);
        String fresh = cap2.append(png, "screens/c3.png", new JSONObject().put("n", 3));
        java.util.List<String> kept = cap2.ids();
        check(kept.size() == 3 && !kept.contains(old[0]) && kept.contains(old[1]) && kept.contains(old[2]) && kept.contains(fresh),
            "oldest record pruned, newest kept: " + kept);
        check(!stale.exists() && !new File(capped, old[0]).exists(), "pruned directories removed");
        check(cap2.read(old[1]).getJSONObject("observed").getInt("n") == 1, "kept record untouched");
        cap2.append(png, "screens/c4.png", new JSONObject().put("n", 4));
        check(cap2.ids().size() == 4, "pruning runs once per instance, not on every append");
        fails(() -> new EquipmentObservationStore(new File(args[0], "bad-cap"), 0));
        File cache = new File(args[0], "cache"); check(cache.mkdir(), "cache unavailable");
        EquipmentStorageSelfTest.run(cache);
        check(cache.list().length == 1, "self-test did not use its own cache");
        fails(() -> EquipmentStorageSelfTest.run(new File(args[0], "missing-cache")));
        System.out.println("OK append-only observations, reload, invalid inputs, tamper, disabled skip, synthetic self-test (JVM)");
    }
}
