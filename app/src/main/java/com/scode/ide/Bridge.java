package com.scode.ide;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** JavaScript bridge exposed to the editor UI. */
public class Bridge {

    private final MainActivity activity;
    private final WebView webView;
    private final FileApi fs;
    private final LinuxManager linux;
    private final PreviewServer server;
    private final Context context;

    private TerminalSession terminal;
    private String terminalMode = "host";

    public Bridge(MainActivity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        this.context = activity;
        this.fs = new FileApi(activity);
        this.linux = new LinuxManager(activity);
        this.server = new PreviewServer(linux);
    }

    // ------------------------------------------------------------------ events

    void emit(String type, String payload) {
        final String script = "window.__scodeEvent&&window.__scodeEvent('" + type + "',"
                + (payload == null ? "null" : "'" + payload.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "\\r") + "'")
                + ");";
        activity.runOnUiThread(() -> {
            try {
                webView.evaluateJavascript(script, null);
            } catch (Throwable ignored) {
            }
        });
    }

    void emitJson(String type, JSONObject payload) {
        final String script = "window.__scodeEvent&&window.__scodeEvent('" + type + "',"
                + payload.toString() + ");";
        activity.runOnUiThread(() -> {
            try {
                webView.evaluateJavascript(script, null);
            } catch (Throwable ignored) {
            }
        });
    }

    // ------------------------------------------------------------------- state

    @JavascriptInterface
    public String bootstrap() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("root", fs.root().getAbsolutePath());
            o.put("home", App.get().home().getAbsolutePath());
            o.put("version", "1.0.0");
            o.put("device", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
            o.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown");
            o.put("linux", new JSONObject(linux.statusJson()));
            o.put("storageManager", Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager());
            o.put("serverRunning", server.isRunning());
            o.put("serverPort", server.port());
            o.put("lanIp", NetUtils.localIp());
            return o.toString();
        } catch (Exception e) {
            return FileApi.error(e);
        }
    }

    @JavascriptInterface
    public String deviceInfo() {
        return bootstrap();
    }

    // --------------------------------------------------------------------- fs

    @JavascriptInterface
    public String fsList(String path) {
        return fs.list(path);
    }

    @JavascriptInterface
    public String fsRead(String path) {
        return fs.read(path);
    }

    @JavascriptInterface
    public String fsWrite(String path, String content) {
        return fs.write(path, content);
    }

    @JavascriptInterface
    public String fsCreate(String path, boolean dir) {
        return fs.create(path, dir);
    }

    @JavascriptInterface
    public String fsMkdir(String path) {
        return fs.mkdir(path);
    }

    @JavascriptInterface
    public String fsDelete(String path) {
        return fs.delete(path);
    }

    @JavascriptInterface
    public String fsRename(String from, String to) {
        return fs.rename(from, to);
    }

    @JavascriptInterface
    public String fsStat(String path) {
        return fs.stat(path);
    }

    @JavascriptInterface
    public String setRoot(String path) {
        try {
            fs.setRoot(path);
            return bootstrap();
        } catch (Exception e) {
            return FileApi.error(e);
        }
    }

    @JavascriptInterface
    public String requestStorage() {
        activity.requestStoragePermission();
        return "{\"ok\":true}";
    }

    // ----------------------------------------------------------------- server

    @JavascriptInterface
    public String serverStart(String root, int port, String mode) {
        String target = root;
        if (target == null || target.isEmpty()) target = fs.root().getAbsolutePath();
        try {
            target = fs.resolve(target).getAbsolutePath();
        } catch (Exception e) {
            target = fs.root().getAbsolutePath();
        }
        String result = server.start(target, port, mode);
        emitJson("server", safeJson(result));
        return result;
    }

    @JavascriptInterface
    public String serverStop() {
        String result = server.stop();
        emitJson("server", safeJson(result));
        return result;
    }

    @JavascriptInterface
    public String serverStatus() {
        return server.status();
    }

    @JavascriptInterface
    public String serverLog() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("log", server.logText());
            return o.toString();
        } catch (Exception e) {
            return FileApi.error(e);
        }
    }

    // ------------------------------------------------------------------ linux

    @JavascriptInterface
    public String linuxStatus() {
        return linux.statusJson();
    }

    @JavascriptInterface
    public void linuxInstall() {
        linux.install(new LinuxManager.Progress() {
            @Override
            public void onProgress(int percent, String message) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("percent", percent);
                    o.put("message", message);
                    emitJson("linux:progress", o);
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onLog(String line) {
                emit("linux:log", line);
            }

            @Override
            public void onDone(boolean ok, String message) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("ok", ok);
                    o.put("message", message);
                    o.put("status", new JSONObject(linux.statusJson()));
                    emitJson("linux:done", o);
                } catch (Exception ignored) {
                }
            }
        });
    }

    @JavascriptInterface
    public void linuxSetupWeb() {
        if (!linux.isInstalled()) {
            emit("linux:log", "请先安装 Ubuntu 环境");
            return;
        }
        runConsoleTask("安装 PHP + MariaDB", "bash /root/.scode/setup-web.sh 2>&1");
    }

    @JavascriptInterface
    public void linuxStartDb() {
        runConsoleTask("启动 MariaDB", "bash /root/.scode/start-mysql.sh 2>&1");
    }

    @JavascriptInterface
    public void linuxStopDb() {
        runConsoleTask("停止 MariaDB", "bash /root/.scode/stop-mysql.sh 2>&1");
    }

    /** 运行 proot / rootfs 自检，把详细结果推给前端。 */
    @JavascriptInterface
    public void linuxDiagnose() {
        emit("console:clear", "环境自检");
        new Thread(() -> {
            emit("console", "[自检] proot + Ubuntu rootfs…");
            String json = linux.diagnoseJson();
            try {
                org.json.JSONObject o = new org.json.JSONObject(json);
                String log = o.optString("log", "");
                for (String line : log.split("\n")) {
                    if (!line.trim().isEmpty()) emit("console", line);
                }
                String retry = o.optString("retryLog", "");
                for (String line : retry.split("\n")) {
                    if (!line.trim().isEmpty()) emit("console", line);
                }
                if (o.optString("hint").length() > 0) emit("console", "[提示] " + o.optString("hint"));
                boolean ok = o.optBoolean("exec", false);
                emit("console", ok ? "[完成] Ubuntu 可以正常启动" : "[失败] Ubuntu 启动自检未通过");
                if (!ok) {
                    emit("console", "常见原因：机型禁止执行应用私有目录二进制 / 未安装 rootfs / 存储空间不足");
                    emit("console", "可尝试：重新安装 Ubuntu 环境，或在设置里关闭「使用 seccomp 加速」后重试");
                }
                emitJson("linux:diag", o);
            } catch (Exception e) {
                emit("console", "[异常] " + e.getMessage());
            }
        }, "scode-doctor").start();
    }

    private void runConsoleTask(String label, String script) {
        emit("console:clear", label);
        linux.runScript(label, script, new LinuxManager.Progress() {
            @Override
            public void onProgress(int percent, String message) {
            }

            @Override
            public void onLog(String line) {
                emit("console", line);
            }

            @Override
            public void onDone(boolean ok, String message) {
                emit("console", (ok ? "[完成] " : "[失败] ") + message);
                emitJson("linux:task", new JSONObject());
            }
        });
    }

    @JavascriptInterface
    public void ubuntuShellCommand(String command) {
        termStart("ubuntu", 80, 24);
        termRun(command);
    }

    // --------------------------------------------------------------- terminal

    @JavascriptInterface
    public void termStart(final String mode, final int cols, final int rows) {
        final String wanted = mode == null ? "host" : mode;
        final boolean sameMode = terminal != null && terminal.isRunning() && wanted.equals(terminalMode);
        terminalMode = wanted;
        if (sameMode) {
            terminal.resize(rows, cols);
            emit("term:ready", terminalMode);
            return;
        }
        // 模式变化时必须重启会话，否则会沿用上一个 shell（例如停在宿主 shell 里）
        if (terminal != null && terminal.isRunning()) {
            terminal.stop();
            terminal = null;
        }
        if ("ubuntu".equals(terminalMode) && !linux.isInstalled()) {
            emit("term:data", "Ubuntu 环境尚未安装，请先在侧边栏「Linux 环境」中安装。\r\n");
            emit("term:exit", "1");
            return;
        }

        List<String> argv = new ArrayList<>();
        List<String> env = new ArrayList<>();
        String cwd;

        if ("ubuntu".equals(terminalMode)) {
            argv.addAll(linux.prootCommand(fs.root().getAbsolutePath(), null));
            env.addAll(java.util.Arrays.asList(linux.prootEnv()));
            cwd = App.get().linuxDir().getAbsolutePath();
        } else {
            argv.add("/system/bin/sh");
            argv.add("-i");
            env.add("PATH=/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin");
            env.add("HOME=" + App.get().home().getAbsolutePath());
            env.add("TMPDIR=" + App.get().tmpDir().getAbsolutePath());
            env.add("TERM=xterm-256color");
            env.add("LANG=C.UTF-8");
            cwd = fs.root().getAbsolutePath();
        }

        terminal = new TerminalSession();
        final int colsFinal = Math.max(cols, 20);
        final int rowsFinal = Math.max(rows, 8);
        if ("ubuntu".equals(terminalMode)) {
            emit("term:data", "\u001b[38;5;244m正在启动 proot + Ubuntu 24.04…\u001b[0m\r\n");
        }
        boolean started = terminal.start(argv.toArray(new String[0]), env.toArray(new String[0]), cwd,
                new TerminalSession.Listener() {
                    @Override
                    public void onData(String base64) {
                        emit("term:data", base64);
                    }

                    @Override
                    public void onExit(int exitCode) {
                        emit("term:exit", String.valueOf(exitCode));
                    }
                });
        if (started) {
            terminal.resize(rowsFinal, colsFinal);
            emit("term:ready", terminalMode);
        } else {
            emit("term:data", "终端启动失败\r\n");
            emit("term:exit", "1");
        }
    }

    @JavascriptInterface
    public void termWrite(String base64) {
        if (terminal != null && terminal.isRunning()) {
            terminal.write(Util.unbase64(base64));
        }
    }

    @JavascriptInterface
    public void termRun(String command) {
        if (terminal != null && terminal.isRunning()) {
            terminal.write((command + "\n").getBytes());
        }
    }

    @JavascriptInterface
    public void termResize(int cols, int rows) {
        if (terminal != null && terminal.isRunning()) terminal.resize(rows, cols);
    }

    @JavascriptInterface
    public void termStop() {
        if (terminal != null) terminal.stop();
    }

    @JavascriptInterface
    public boolean termRunning() {
        return terminal != null && terminal.isRunning();
    }

    @JavascriptInterface
    public String termMode() {
        return terminalMode;
    }

    // ---------------------------------------------------------------- helpers

    @JavascriptInterface
    public void keepScreenOn(final boolean on) {
        activity.runOnUiThread(() -> activity.setKeepScreenOn(on));
    }

    @JavascriptInterface
    public void log(String message) {
        android.util.Log.i("SCodeJS", String.valueOf(message));
    }

    @JavascriptInterface
    public String sampleProject() {
        try {
            File root = fs.root();
            File index = new File(root, "index.php");
            if (!index.exists()) {
                Util.writeText(index, SampleProject.INDEX_PHP);
                Util.writeText(new File(root, "assets/style.css"), SampleProject.STYLE_CSS);
                Util.writeText(new File(root, "assets/app.js"), SampleProject.APP_JS);
                Util.writeText(new File(root, "README.md"), SampleProject.README);
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("index", index.getAbsolutePath());
            return o.toString();
        } catch (Exception e) {
            return FileApi.error(e);
        }
    }

    static JSONObject safeJson(String raw) {
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", false);
                o.put("error", raw);
            } catch (Exception ignored) {
            }
            return o;
        }
    }

    public void shutdown() {
        if (terminal != null) terminal.stop();
        server.stop();
    }
}
