package com.scode.ide;

import android.app.Application;
import android.util.Log;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class App extends Application {

    private static App instance;

    public static App get() {
        return instance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        installCrashHandler();
        ensureDirs();
    }

    public File home() {
        return getFilesDir();
    }

    public File tmpDir() {
        File f = new File(home(), "tmp");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public File projectsDir() {
        File external = getExternalFilesDir(null);
        File base = external != null ? external : home();
        File f = new File(base, "projects");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public File linuxDir() {
        File f = new File(home(), "linux");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public File rootfsDir() {
        return new File(linuxDir(), "ubuntu");
    }

    public File nativeLibDir() {
        return new File(getApplicationInfo().nativeLibraryDir);
    }

    private void ensureDirs() {
        tmpDir();
        projectsDir();
        linuxDir();
        new File(linuxDir(), "proot-tmp").mkdirs();
    }

    private void installCrashHandler() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                StringWriter sw = new StringWriter();
                throwable.printStackTrace(new PrintWriter(sw));
                File log = new File(home(), "crash.log");
                Util.appendText(log, new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date()) + "\n" + sw + "\n\n");
                Log.e("SCode", sw.toString());
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }
}
