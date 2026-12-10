package ru.doublejoy.asylumhelper;

/** Reuse an already captured frame for the next decision, never as a second observation. */
final class AfterFramePolicy {
    static final long MAX_AGE_MS = 750L;
    private AfterFramePolicy() {}

    static boolean fresh(long acquiredAt, long now) {
        long age = now - acquiredAt;
        return acquiredAt >= 0 && age >= 0 && age <= MAX_AGE_MS;
    }

    static long settleDelayMs(String kind,String target,long defaultDelayMs) {
        return "swipe".equals(kind) && target!=null && target.startsWith("Таблица параметров (прокрутка")
            ? 1200L : defaultDelayMs;
    }

    static boolean reusable(String kind, String target, boolean verified, boolean retainEvidence,
                            long acquiredAt, long now) {
        // Retention controls later evidence cleanup, not whether the live bitmap
        // may be analyzed once. Runner preserves capture ID, saves after.jpg and
        // does not use this same capture to authorize cleanup.
        if (!verified || !fresh(acquiredAt, now) || target == null) return false;
        // A chart swipe is reused only when its viewport fingerprint actually
        // changed and the expected chart scene was verified. Runner waits longer
        // for inertia first. Unchanged/unknown swipes still require a fresh frame.
        if ("swipe".equals(kind)) return target.startsWith("Таблица параметров (прокрутка");
        if (!"tap".equals(kind)) return false;
        // Each entry also has an explicit screenshotExpectation in the engine.
        // Engine independently checks the current scene, identity and danger
        // before any next action. Selection proofs still need distinct frame IDs.
        return "Кнопка «Герой»".equals(target)
            || "Вкладка «Все»".equals(target)
            || "Вкладка «Звёзды»".equals(target)
            || "Вкладка «Навык»".equals(target)
            || "Вкладка «Пробуждение»".equals(target)
            || "Вкладка «Характеристики»".equals(target)
            || "Кнопка диаграммы параметров".equals(target)
            || "Кнопка «✕» таблицы параметров".equals(target)
            || "Слот эксклюзивного оружия".equals(target)
            || target.startsWith("Слот снаряжения «")
            || target.startsWith("Параметр «")
            || "Кнопка «!» базовых характеристик".equals(target)
            || "Кнопка «✕» окна базовых характеристик".equals(target)
            || "Верхняя вкладка «Повысить»".equals(target)
            || "Кнопка «✕» окна снаряжения".equals(target)
            || "Кнопка «✕» эксклюзивного оружия".equals(target)
            || target.startsWith("Повторное нажатие «")
            || "Повторное закрытие окна показателя".equals(target);
    }
}
