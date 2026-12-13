package com.scode.ide;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Runs the local preview server: bundled static PHP first, then Ubuntu PHP, then a plain file server. */
public class PreviewServer {

    private Process process;
    private ServerSocket fallbackSocket;
    private int port = 8080;
    private String root;
    private String mode = "off";
    private final StringBuilder log = new StringBuilder();
    private final LinuxManager linux;

    public PreviewServer(LinuxManager linux) {
        this.linux = linux;
    }

    public synchronized boolean isRunning() {
        return "php-static".equals(mode) || "php-ubuntu".equals(mode) || "static".equals(mode);
    }

    public synchronized int port() {
        return port;
    }

    public synchronized String mode() {
        return mode;
    }

    public String logText() {
        synchronized (log) {
            return log.toString();
        }
    }

    private void append(String line) {
        synchronized (log) {
            log.append(line).append('\n');
            if (log.length() > 60000) log.delete(0, log.length() - 60000);
        }
    }

    public synchronized String start(String rootPath, int requestedPort, String preferredMode) {
        stop();
        this.root = rootPath;
        int basePort = requestedPort <= 0 ? 8080 : requestedPort;
        File php = linux.staticPhpBinary();
        for (int attempt = 0; attempt < 3; attempt++) {
            this.port = basePort + attempt;
            // 已安装 Ubuntu 时优先用系统 PHP：扩展齐全，且能直连 MariaDB
            if (!"static".equals(preferredMode) && linux.hasUbuntuPhp() && tryStartUbuntuPhp(rootPath)) {
                return status();
            }
            if (!"static".equals(preferredMode) && php.exists() && tryStartPhp(php, rootPath, "php-static")) {
                return status();
            }
            if (startFallback(rootPath)) return status();
        }
        mode = "off";
        return FileApi.error(new IOException("预览服务器启动失败: " + logText()));
    }

    private boolean tryStartPhp(File php, String rootPath, String label) {
        try {
            File ini = new File(App.get().home(), "php/php.ini");
            writeIni(ini);
            List<String> cmd = new ArrayList<>();
            cmd.add(php.getAbsolutePath());
            cmd.add("-c");
            cmd.add(ini.getAbsolutePath());
            cmd.add("-S");
            cmd.add("0.0.0.0:" + port);
            cmd.add("-t");
            cmd.add(rootPath);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.directory(new File(rootPath));
            pb.environment().put("TMPDIR", App.get().tmpDir().getAbsolutePath());
            pb.environment().put("PATH", "/system/bin:/system/xbin");
            process = pb.start();
            mode = label;
            drain(process);
            if (awaitPort(8000)) return true;
            append("静态 PHP 未能监听端口，尝试其它运行时…");
            stop();
        } catch (Exception e) {
            append("启动静态 PHP 失败: " + e.getMessage());
            stop();
        }
        return false;
    }

    private boolean tryStartUbuntuPhp(String rootPath) {
        try {
            List<String> cmd = linux.prootCommand(rootPath,
                    "php -S 0.0.0.0:" + port + " -t /root/project 2>&1");
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.directory(App.get().linuxDir());
            pb.environment().clear();
            for (String e : linux.prootEnv()) {
                int i = e.indexOf('=');
                if (i > 0) pb.environment().put(e.substring(0, i), e.substring(i + 1));
            }
            process = pb.start();
            mode = "php-ubuntu";
            drain(process);
            if (awaitPort(15000)) return true;
            append("Ubuntu PHP 未能监听端口");
            stop();
        } catch (Exception e) {
            append("启动 Ubuntu PHP 失败: " + e.getMessage());
            stop();
        }
        return false;
    }

    private boolean startFallback(String rootPath) {
        try {
            fallbackSocket = new ServerSocket();
            fallbackSocket.setReuseAddress(true);
            fallbackSocket.bind(new InetSocketAddress("0.0.0.0", port));
            mode = "static";
            append("已启动内置静态服务器（PHP 不可用，.php 文件将不会被解析）");
            Thread t = new Thread(() -> {
                while (!fallbackSocket.isClosed()) {
                    try {
                        Socket socket = fallbackSocket.accept();
                        new Thread(() -> handleStatic(socket)).start();
                    } catch (IOException e) {
                        break;
                    }
                }
            }, "scode-static-server");
            t.setDaemon(true);
            t.start();
            return true;
        } catch (Exception e) {
            append("静态服务器启动失败: " + e.getMessage());
            return false;
        }
    }

    private void drain(final Process p) {
        Thread t = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) append(line);
            } catch (IOException ignored) {
            }
        }, "scode-server-log");
        t.setDaemon(true);
        t.start();
    }

    private boolean awaitPort(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 400);
                return true;
            } catch (IOException ignored) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    return false;
                }
            }
        }
        return false;
    }

    private void writeIni(File ini) throws IOException {
        if (ini.exists()) return;
        Util.writeText(ini,
                "display_errors=On\n"
                        + "display_startup_errors=On\n"
                        + "error_reporting=E_ALL\n"
                        + "log_errors=On\n"
                        + "output_buffering=0\n"
                        + "date.timezone=Asia/Shanghai\n"
                        + "memory_limit=256M\n"
                        + "upload_max_filesize=64M\n"
                        + "post_max_size=64M\n"
                        + "default_charset=UTF-8\n"
                        + "variables_order=EGPCS\n"
                        + "opcache.enable=1\n"
                        + "session.save_path=\"" + App.get().tmpDir().getAbsolutePath() + "\"\n"
                        + "sys_temp_dir=\"" + App.get().tmpDir().getAbsolutePath() + "\"\n");
    }

    public synchronized String stop() {
        if (process != null) {
            process.destroy();
            try {
                process.waitFor();
            } catch (InterruptedException ignored) {
            }
            process = null;
        }
        if (fallbackSocket != null) {
            try {
                fallbackSocket.close();
            } catch (IOException ignored) {
            }
            fallbackSocket = null;
        }
        mode = "off";
        return status();
    }

    public synchronized String status() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("running", isRunning());
            o.put("port", port);
            o.put("mode", mode);
            o.put("url", "http://127.0.0.1:" + port + "/");
            o.put("root", root == null ? "" : root);
            o.put("log", logText());
            return o.toString();
        } catch (Exception e) {
            return FileApi.error(e);
        }
    }

    // ---------------------------------------------------------------- fallback

    private void handleStatic(Socket socket) {
        try (Socket s = socket;
             InputStream in = new BufferedInputStream(s.getInputStream());
             OutputStream out = s.getOutputStream()) {
            String requestLine = readLine(in);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String path = parts[1];
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            path = java.net.URLDecoder.decode(path, "UTF-8");
            while (String.valueOf(path).startsWith("/")) path = path.substring(1);
            if (path.isEmpty()) path = "index.html";
            File file = new File(root, path);
            if (file.isDirectory()) file = new File(file, "index.html");
            if (!file.exists()) {
                byte[] body = "<h1>404</h1>".getBytes(StandardCharsets.UTF_8);
                out.write(("HTTP/1.1 404 Not Found\r\nContent-Length: " + body.length
                        + "\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.write(body);
                return;
            }
            if (file.getName().endsWith(".php")) {
                byte[] body = "<h1>PHP runtime unavailable</h1><p>请在 SCode 中安装 PHP 运行时。</p>"
                        .getBytes(StandardCharsets.UTF_8);
                out.write(("HTTP/1.1 500 Internal Server Error\r\nContent-Length: " + body.length
                        + "\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.write(body);
                return;
            }
            byte[] body = new byte[(int) file.length()];
            try (InputStream fin = new FileInputStream(file)) {
                int offset = 0;
                while (offset < body.length) {
                    int n = fin.read(body, offset, body.length - offset);
                    if (n < 0) break;
                    offset += n;
                }
            }
            String mime = mimeOf(file.getName());
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length
                    + "\r\nContent-Type: " + mime
                    + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write(body);
        } catch (Exception ignored) {
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) break;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static String mimeOf(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html; charset=utf-8";
        if (n.endsWith(".css")) return "text/css; charset=utf-8";
        if (n.endsWith(".js") || n.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (n.endsWith(".json")) return "application/json; charset=utf-8";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".ico")) return "image/x-icon";
        if (n.endsWith(".woff2")) return "font/woff2";
        if (n.endsWith(".woff")) return "font/woff";
        if (n.endsWith(".ttf")) return "font/ttf";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        return "text/plain; charset=utf-8";
    }
}
