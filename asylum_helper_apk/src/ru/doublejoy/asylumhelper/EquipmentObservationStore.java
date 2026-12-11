package ru.doublejoy.asylumhelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Append-only (bounded to the newest MAX_ENTRIES), local research store for equipment
 * observations, NOT an identity cache. Each observation keeps its own icon and raw, attributed observations.
 * No observation written here is sufficient to skip opening an item.
 * Callers must provide a crop from the correct, previously saved screenshot; this
 * class does not validate screen identity, crop contents, OCR or provenance.
 */
final class EquipmentObservationStore {
    private static final int MAX_ICON_BYTES = 2 * 1024 * 1024;
    private static final int MAX_JSON_BYTES = 256 * 1024;
    private static final byte[] PNG_MAGIC = {(byte)137,80,78,71,13,10,26,10};
    /** Nothing reads these records back (skip is disabled, they are not uploaded), but every opened
     * slot adds one: without a cap the store grows by megabytes per run on internal storage. */
    static final int MAX_ENTRIES = 2000;
    private final File root;
    private final int maxEntries;
    private boolean pruned;

    EquipmentObservationStore(File root) throws IOException { this(root, MAX_ENTRIES); }

    EquipmentObservationStore(File root, int maxEntries) throws IOException {
        if (maxEntries < 1) throw new IOException("Недопустимый предел наблюдений");
        this.maxEntries = maxEntries;
        if (root == null) throw new IOException("Нет каталога наблюдений");
        this.root = root.getCanonicalFile();
        if (!this.root.isDirectory() && !this.root.mkdirs() && !this.root.isDirectory())
            throw new IOException("Не удалось создать каталог наблюдений");
    }

    /**
     * Stores a distinct observation atomically as a directory. fields is a JSON
     * object of caller observations, not verified facts. source is a reference,
     * not proof that an actual screenshot was saved. Existing entries are never
     * replaced or merged. Pending directories from interruptions are ignored.
     */
    synchronized String append(byte[] iconPng, String source, JSONObject fields) throws IOException {
        if (iconPng == null || iconPng.length < PNG_MAGIC.length || iconPng.length > MAX_ICON_BYTES)
            throw new IOException("Недопустимый размер иконки");
        for (int i = 0; i < PNG_MAGIC.length; i++)
            if (iconPng[i] != PNG_MAGIC[i]) throw new IOException("Иконка должна быть PNG");
        if (source == null || source.trim().isEmpty() || source.length() > 1024 || fields == null)
            throw new IOException("Нужны ссылка на источник и сведения наблюдения");
        if (!pruned) { pruned = true; pruneOldest(maxEntries - 1); }
        final String id = UUID.randomUUID().toString();
        final JSONObject meta;
        try {
            // Deep-copy to prevent later mutation of the caller's object.
            JSONObject copy = new JSONObject(fields.toString());
            meta = new JSONObject();
            meta.put("schema", 1);
            meta.put("id", id);
            meta.put("created_epoch_ms", System.currentTimeMillis());
            meta.put("source_reference", source.trim());
            meta.put("icon_sha256", sha256(iconPng));
            meta.put("observed", copy);
            meta.put("status", "unverified");
            meta.put("skip_allowed", false);
        } catch (JSONException e) { throw new IOException("Некорректные сведения наблюдения", e); }
        byte[] json = meta.toString().getBytes(StandardCharsets.UTF_8);
        if (json.length > MAX_JSON_BYTES) throw new IOException("Сведения слишком велики");
        File stage = new File(root, ".pending-" + id), target = new File(root, id);
        if (target.exists() || !stage.mkdir()) throw new IOException("Не удалось создать запись");
        // File contents are synced before the directory becomes visible. On failure
        // do not touch old entries: a hidden staging directory may remain.
        writeNew(new File(stage, "icon.png"), iconPng);
        writeNew(new File(stage, "observation.json"), json);
        if (target.exists() || !stage.renameTo(target)) throw new IOException("Не удалось завершить запись");
        return id;
    }

    synchronized List<String> ids() throws IOException {
        String[] names = root.list();
        if (names == null) throw new IOException("Не удалось прочитать каталог наблюдений");
        List<String> ids = new ArrayList<>();
        for (String name : names) {
            if (isId(name) && new File(root, name).isDirectory()) ids.add(name);
        }
        Collections.sort(ids);
        return ids;
    }

    /** Read verifies the icon hash and fixed status; no corrupt record is trusted. */
    synchronized JSONObject read(String id) throws IOException {
        if (!isId(id)) throw new IOException("Недопустимый идентификатор наблюдения");
        File dir = new File(root, id);
        if (!dir.isDirectory()) throw new IOException("Наблюдение отсутствует");
        byte[] json = readLimited(new File(dir, "observation.json"), MAX_JSON_BYTES);
        byte[] icon = readLimited(new File(dir, "icon.png"), MAX_ICON_BYTES);
        try {
            JSONObject meta = new JSONObject(new String(json, StandardCharsets.UTF_8));
            if (meta.optInt("schema", -1) != 1 || !id.equals(meta.optString("id"))
                    || !"unverified".equals(meta.optString("status"))
                    || !Boolean.FALSE.equals(meta.opt("skip_allowed"))
                    || meta.optJSONObject("observed") == null
                    || !sha256(icon).equals(meta.optString("icon_sha256")))
                throw new IOException("Наблюдение повреждено или не поддерживается");
            return meta;
        } catch (JSONException e) { throw new IOException("Наблюдение повреждено", e); }
    }

    /** Returns icon bytes only if they still match the saved observation. */
    synchronized byte[] readIcon(String id) throws IOException {
        JSONObject meta = read(id);
        byte[] icon = readLimited(new File(new File(root, id), "icon.png"), MAX_ICON_BYTES);
        if (!sha256(icon).equals(meta.optString("icon_sha256")))
            throw new IOException("Иконка наблюдения повреждена");
        return icon;
    }

    /** Once per store instance (one run): keep the newest {@code keep} records and drop interrupted
     * hidden staging directories. Best effort; a failed delete never blocks the new observation. */
    private void pruneOldest(int keep) {
        File[] all = root.listFiles();
        if (all == null) return;
        List<File> entries = new ArrayList<>();
        for (File f : all) {
            if (!f.isDirectory()) continue;
            if (f.getName().startsWith(".pending-")) deleteEntry(f);
            else if (isId(f.getName())) entries.add(f);
        }
        if (entries.size() <= keep) return;
        Collections.sort(entries, (x, y) -> {
            int byTime = Long.compare(new File(x, "observation.json").lastModified(), new File(y, "observation.json").lastModified());
            return byTime != 0 ? byTime : x.getName().compareTo(y.getName());
        });
        for (int i = 0; i < entries.size() - keep; i++) deleteEntry(entries.get(i));
    }

    private static void deleteEntry(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) if (f.isFile()) f.delete();
        dir.delete();
    }

    /** Reuse is deliberately disabled until identity, state and completeness can be proved. */
    boolean maySkipOpening(String id) { return false; }

    private static boolean isId(String id) {
        return id != null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }
    private static void writeNew(File file, byte[] bytes) throws IOException {
        if (!file.createNewFile()) throw new IOException("Файл уже существует");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes); out.flush(); out.getFD().sync();
        }
    }
    private static byte[] readLimited(File file, int max) throws IOException {
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int n, total = 0;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (total > max) throw new IOException("Файл наблюдения слишком велик");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }
    private static String sha256(byte[] data) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder b = new StringBuilder(64);
            for (byte x : digest) b.append(String.format(java.util.Locale.ROOT, "%02x", x & 255));
            return b.toString();
        } catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 недоступен", e); }
    }
}
