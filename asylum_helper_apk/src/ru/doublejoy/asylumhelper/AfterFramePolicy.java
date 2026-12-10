package ru.doublejoy.asylumhelper;

/** Reuse an already captured frame for the next decision, never as a second observation. */
final class AfterFramePolicy {
    static final long MAX_AGE_MS = 750L;
    private AfterFramePolicy() {}

    static boolean fresh(long acquiredAt, long now) {
        long age = now - acquiredAt;
        return acquiredAt >= 0 && age >= 0 && age <= MAX_AGE_MS;
    }

    // For chart scrolling there is no separate confirmation capture: the
    // next normal capture is both the result of the swipe and the next input.
    static boolean chartUsesNextFrame(String kind,String target) {
        return "swipe".equals(kind) && target!=null && target.startsWith("Таблица параметров (прокрутка");
    }

    // Only audited actions: verification still runs on the next ordinary
    // frame. Do not generalize to hero changes or skill selections.
    static boolean usesNextFrame(String kind,String target) {
        if (target == null) return false;
        return chartUsesNextFrame(kind,target)
            || ("swipe".equals(kind) && "Прокрутка списка героев".equals(target))
            || ("back".equals(kind) && "Системное «Назад»".equals(target))
            || ("tap".equals(kind) && ("Кнопка диаграммы параметров".equals(target)
                || "Вкладка «Звёзды»".equals(target)
                || "Вкладка «Характеристики»".equals(target)));
    }

    static long settleDelayMs(String kind,String target,long defaultDelayMs) {
        return chartUsesNextFrame(kind,target) ? 1200L : defaultDelayMs;
    }

    static boolean reusable(String kind, String target, boolean verified, boolean retainEvidence,
                            long acquiredAt, long now) {
        // Retention controls later evidence cleanup, not whether the live bitmap
        // may be analyzed once. Runner preserves capture ID, saves after.jpg and
        // does not use this same capture to authorize cleanup.
        if (!verified || !fresh(acquiredAt, now) || target == null || usesNextFrame(kind,target)) return false;
        // Chart swipes bypass the confirmation-capture path entirely.
        if (!"tap".equals(kind)) return false;
        // Each entry also has an explicit screenshotExpectation in the engine.
        // Engine independently checks the current scene, identity and danger
        // before any next action. Selection proofs still need distinct frame IDs.
        return "Кнопка «Герой»".equals(target)
            || "Вкладка «Все»".equals(target)
            || "Вкладка «Навык»".equals(target)
            || "Вкладка «Пробуждение»".equals(target)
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
