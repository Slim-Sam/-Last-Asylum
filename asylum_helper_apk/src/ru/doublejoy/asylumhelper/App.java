package ru.doublejoy.asylumhelper;

import android.app.Application;

public class App extends Application {
    private static App inst;
    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        CrashDiagnostics.install(this);
        ModelUpdates.init(this);
    }
    public static App ctx() { return inst; }
}
