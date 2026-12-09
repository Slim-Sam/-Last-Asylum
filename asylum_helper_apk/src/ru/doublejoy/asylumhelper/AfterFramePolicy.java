package ru.doublejoy.asylumhelper;

/** Conservative allowlist, not a replacement for scene/identity/environment checks. */
final class AfterFramePolicy {
    static final long MAX_AGE_MS = 750L;
    private AfterFramePolicy() {}

    static boolean fresh(long acquiredAt, long now) {
        long age = now - acquiredAt;
        return acquiredAt >= 0 && age >= 0 && age <= MAX_AGE_MS;
    }

    static boolean reusable(String kind, String target, boolean verified, boolean retainEvidence,
                            long acquiredAt, long now) {
        if (!verified || retainEvidence || !fresh(acquiredAt, now) || !"tap".equals(kind)) return false;
        // No swipes/inertia, roster/hero identity changes, equipment reads, or skill proofs.
        return "Кнопка «Герой»".equals(target)
            || "Вкладка «Все»".equals(target)
            || "Вкладка «Звёзды»".equals(target)
            || "Вкладка «Пробуждение»".equals(target)
            || "Вкладка «Характеристики»".equals(target)
            || "Кнопка диаграммы параметров".equals(target)
            || "Кнопка «✕» таблицы параметров".equals(target);
    }
}
