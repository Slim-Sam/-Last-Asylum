package ru.doublejoy.asylumhelper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import ru.doublejoy.asylumhelper.EquipmentOpPlan.Kind;
import ru.doublejoy.asylumhelper.EquipmentOpPlan.Op;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Place;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Append-only journal of equipment operations. Each operation is written as
 * «planned» before the tap and «done» after the post-check. A «planned» line
 * without «done» means the game state is unknown: restore is refused.
 * Restore = reverse of done operations of one session, newest first; after a
 * successful restore the session is closed and cannot be restored again.
 */
final class EquipmentJournal {
    private static final class Entry {
        final String session;
        final long seq;
        final Op op;
        boolean done;
        boolean closed;

        Entry(String session, long seq, Op op) {
            this.session = session;
            this.seq = seq;
            this.op = op;
        }
    }

    private final File file;
    private final List<Entry> entries = new ArrayList<>();

    EquipmentJournal(File file) throws IOException {
        if (file == null) throw new IllegalArgumentException("Missing journal file");
        this.file = file;
        if (file.exists()) load();
    }

    void planned(String session, long seq, Op op) throws IOException {
        append(encodeOp("planned", session, seq, op));
        entries.add(new Entry(session, seq, op));
    }

    void done(String session, long seq) throws IOException {
        Entry e = find(session, seq);
        if (e == null || e.done) throw new IllegalStateException("No planned operation for done");
        append("done" + "\t" + safe(session) + "\t" + seq);
        e.done = true;
    }

    void restored(String session) throws IOException {
        append("restored" + "\t" + safe(session) + "\t0");
        for (Entry e : entries) if (e.session.equals(session)) e.closed = true;
    }

    boolean hasUnfinished() {
        for (Entry e : entries) if (!e.done && !e.closed) return true;
        return false;
    }

    /** Reverse plan of this session's completed operations, validated against the current snapshot. */
    EquipmentOpPlan.Plan restorePlan(String session, Snapshot current) {
        if (hasUnfinished()) throw new IllegalStateException("Unfinished operation: restore refused");
        List<Op> reversed = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (e.session.equals(session) && e.done && !e.closed) reversed.add(e.op.reversed());
        }
        if (reversed.isEmpty()) throw new IllegalStateException("Nothing to restore");
        return new EquipmentOpPlan.Plan(current, reversed);
    }

    private Entry find(String session, long seq) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (e.session.equals(session) && e.seq == seq && !e.closed) return e;
        }
        return null;
    }

    private void load() throws IOException {
        for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            if ("planned".equals(f[0])) {
                entries.add(new Entry(f[1], Long.parseLong(f[2]), decodeOp(f)));
            } else if ("done".equals(f[0])) {
                Entry e = find(f[1], Long.parseLong(f[2]));
                if (e == null || e.done) throw new IOException("Corrupt journal: done without planned");
                e.done = true;
            } else if ("restored".equals(f[0])) {
                for (Entry e : entries) if (e.session.equals(f[1])) e.closed = true;
            } else {
                throw new IOException("Corrupt journal line");
            }
        }
    }

    private static Op decodeOp(String[] f) {
        Kind kind = Kind.valueOf(f[3]);
        Place a = new Place(f[4], Slot.valueOf(f[5]));
        Place b = new Place(f[6], Slot.valueOf(f[7]));
        return new Op(kind, a, b, f[8], f[9]);
    }

    private static String encodeOp(String tag, String session, long seq, Op op) {
        return tag + "\t" + safe(session) + "\t" + seq + "\t" + op.kind.name() + "\t"
                + safe(op.a.hero) + "\t" + op.a.slot.name() + "\t"
                + safe(op.b.hero) + "\t" + op.b.slot.name() + "\t"
                + safe(op.itemA) + "\t" + safe(op.itemB);
    }

    private static String safe(String s) {
        if (s == null || s.indexOf('\t') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0)
            throw new IllegalArgumentException("Unsafe journal field");
        return s;
    }

    private void append(String line) throws IOException {
        File dir = file.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create journal dir");
        try (FileOutputStream out = new FileOutputStream(file, true);
             Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            w.write(line);
            w.write('\n');
            w.flush();
            out.getFD().sync();
        }
    }
}
