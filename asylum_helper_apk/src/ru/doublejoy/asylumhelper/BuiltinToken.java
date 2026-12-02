package ru.doublejoy.asylumhelper;

/** Значение вставляется только в копию источников при ручной сборке. */
final class BuiltinToken {
    private BuiltinToken() {}
    static String value(){return "__HELPER_BUILTIN_TOKEN__".startsWith("__HELPER_") ? "" : "__HELPER_BUILTIN_TOKEN__";}
}
