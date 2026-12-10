package ru.doublejoy.asylumhelper;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Process-local barriers for frame work that can outlive a service instance. */
final class CaptureVisibilityGuard {
    private static final Set<Object> pending = Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());
    private CaptureVisibilityGuard() {}
    static synchronized void begin(Object token) { if (token != null) pending.add(token); }
    static synchronized void end(Object token) { if (token != null) pending.remove(token); }
    static synchronized boolean busy() { return !pending.isEmpty(); }
}
