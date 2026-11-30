package ru.doublejoy.asylumhelper;

import android.content.Context;

/** Сетевая выгрузка отключена: данные передаются только выбранным пользователем способом. */
public final class ProfileUploader {
    private ProfileUploader() {}
    public static String uploadAll(Context context) {
        return "FAIL: загрузка отключена. Используйте локальный экспорт снимков.";
    }
}
