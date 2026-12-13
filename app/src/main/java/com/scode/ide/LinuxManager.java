package com.scode.ide;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Manages the proot based Ubuntu rootfs: extraction, launching and the web stack setup.
 */
public class LinuxManager {

    public interface Progress {
        void onProgress(int percent, String message);

        void onLog(String line);

        void onDone(boolean ok, String message);
    }

    private static final String ROOTFS_ASSET = "linux/rootfs.pkg";
    private static final String MARKER = ".scode-installed";

    private final Context context;
    private final File base;
    private final File rootfs;

    public LinuxManager(Context context) {
        this.context = context;
        this.base = App.get().linuxDir();
        this.rootfs = App.get().rootfsDir();
    }

    public File rootfs() {
        return rootfs;
    }

    public boolean isInstalled() {
        return new File(rootfs, MARKER).exists() && new File(rootfs, "etc/os-release").exists();
    }

    public boolean hasUbuntuPhp() {
        return new File(rootfs, "usr/bin/php").exists();
    }

    public boolean hasUbuntuDb() {
        return new File(rootfs, "usr/sbin/mariadbd").exists();
    }

    public File prootBinary() {
        return new File(App.get().nativeLibDir(), "libproot.so");
    }

    public File staticPhpBinary() {
        return new File(App.get().nativeLibDir(), "libphpcli.so");
    }

    public String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("installed", isInstalled());
            o.put("php", hasUbuntuPhp());
            o.put("db", hasUbuntuDb());
            o.put("staticPhp", staticPhpBinary().exists());
            o.put("rootfs", rootfs.getAbsolutePath());
            o.put("sizeText", Util.humanSize(dirSize(rootfs)));
            o.put("proot", prootBinary().exists());
            o.put("version", "Ubuntu 24.04 LTS (arm64)");
            return o.toString();
        } catch (Exception e) {
            return FileApi.error(e);
        }
    }

    public String[] prootEnv() {
        List<String> env = new ArrayList<>();
        env.add("PATH=/system/bin:/system/xbin:/vendor/bin");
        env.add("LD_LIBRARY_PATH=" + App.get().nativeLibDir().getAbsolutePath());
        env.add("PROOT_TMP_DIR=" + new File(base, "proot-tmp").getAbsolutePath());
        env.add("HOME=/root");
        env.add("TMPDIR=" + App.get().tmpDir().getAbsolutePath());
        env.add("TERM=xterm-256color");
        env.add("LANG=C.UTF-8");
        return env.toArray(new String[0]);
    }

    /** Builds the proot command line used by the terminal. */
    public List<String> prootCommand(String projectRoot, String command) {
        List<String> cmd = new ArrayList<>();
        cmd.add(prootBinary().getAbsolutePath());
        cmd.add("--link2symlink");
        cmd.add("--kill-on-exit");
        cmd.add("-0");
        cmd.add("-r");
        cmd.add(rootfs.getAbsolutePath());
        cmd.add("-b");
        cmd.add("/dev");
        cmd.add("-b");
        cmd.add("/proc");
        cmd.add("-b");
        cmd.add("/sys");
        cmd.add("-b");
        cmd.add("/system");
        if (new File("/dev/shm").exists()) {
            cmd.add("-b");
            cmd.add("/dev/shm");
        }
        if (projectRoot != null) {
            cmd.add("-b");
            cmd.add(projectRoot + ":/root/project");
        }
        cmd.add("-b");
        cmd.add(App.get().projectsDir().getAbsolutePath() + ":/root/projects");
        cmd.add("-b");
        cmd.add(new File(base, "proot-tmp").getAbsolutePath() + ":/tmp");
        cmd.add("-w");
        cmd.add("/root");
        cmd.add("/usr/bin/env");
        cmd.add("-i");
        cmd.add("HOME=/root");
        cmd.add("TERM=xterm-256color");
        cmd.add("LANG=C.UTF-8");
        cmd.add("LC_ALL=C.UTF-8");
        cmd.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        cmd.add("SHELL=/bin/bash");
        if (command == null) {
            cmd.add("/bin/bash");
            cmd.add("-l");
        } else {
            cmd.add("/bin/bash");
            cmd.add("-lc");
            cmd.add(command);
        }
        return cmd;
    }

    /** Launches the given apt/php/mysql task and streams its output. */
    public void runScript(final String label, final String script, final Progress progress) {
        new Thread(() -> {
            Process process = null;
            try {
                List<String> cmd = prootCommand(projectRoot(), script);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                pb.directory(base);
                pb.environment().clear();
                for (String e : prootEnv()) {
                    int i = e.indexOf('=');
                    if (i > 0) pb.environment().put(e.substring(0, i), e.substring(i + 1));
                }
                process = pb.start();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) progress.onLog(line);
                }
                int code = process.waitFor();
                progress.onDone(code == 0, code == 0 ? label + " 完成" : label + " 失败 (exit " + code + ")");
            } catch (Exception e) {
                progress.onDone(false, label + " 异常: " + e.getMessage());
            } finally {
                if (process != null) process.destroy();
            }
        }, "scode-script").start();
    }

    public String projectRoot() {
        File f = new File(context.getSharedPreferences("scode", Context.MODE_PRIVATE)
                .getString("root", App.get().projectsDir().getAbsolutePath()));
        return f.getAbsolutePath();
    }

    /** Extracts the bundled Ubuntu rootfs. Safe to call repeatedly. */
    public void install(final Progress progress) {
        new Thread(() -> {
            try {
                if (isInstalled()) {
                    progress.onDone(true, "Ubuntu 环境已就绪");
                    return;
                }
                progress.onProgress(1, "清理旧文件…");
                Util.deleteRecursive(rootfs);
                if (!rootfs.mkdirs()) throw new IllegalStateException("无法创建 rootfs 目录");

                progress.onProgress(5, "解压 Ubuntu 24.04 文件系统…");
                final long start = System.currentTimeMillis();
                try (InputStream in = context.getAssets().open(ROOTFS_ASSET)) {
                    new TarExtractor((entry, count) -> {
                        int percent = (int) Math.min(85, 5 + count * 80 / 3400);
                        progress.onProgress(percent, entry);
                    }).extractGz(in, rootfs);
                }
                progress.onProgress(88, "写入网络与软件源配置…");
                configureRootfs();
                progress.onProgress(98, "完成收尾…");
                Util.writeText(new File(rootfs, MARKER), String.valueOf(System.currentTimeMillis()));
                progress.onLog("解压耗时 " + ((System.currentTimeMillis() - start) / 1000) + " 秒");
                progress.onDone(true, "Ubuntu 24.04 安装完成");
            } catch (Exception e) {
                progress.onDone(false, "安装失败: " + e.getMessage());
            }
        }, "scode-ubuntu-install").start();
    }

    private void configureRootfs() throws Exception {
        // directories that are usually bind mounts on a real host
        for (String dir : new String[]{"dev", "dev/pts", "dev/shm", "proc", "sys", "run", "tmp",
                "root", "root/.scode", "var/lib/mysql", "var/log/mysql", "var/run"}) {
            //noinspection ResultOfMethodCallIgnored
            new File(rootfs, dir).mkdirs();
        }

        Util.writeText(new File(rootfs, "etc/resolv.conf"),
                "nameserver 223.5.5.5\nnameserver 8.8.8.8\nnameserver 1.1.1.1\n");

        Util.writeText(new File(rootfs, "etc/apt/sources.list"),
                "# SCode: Ubuntu 24.04 arm64 ports (http, 无需 ca-certificates)\n"
                        + "deb http://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports/ noble main restricted universe multiverse\n"
                        + "deb http://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports/ noble-updates main restricted universe multiverse\n"
                        + "deb http://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports/ noble-security main restricted universe multiverse\n"
                        + "deb http://ports.ubuntu.com/ubuntu-ports noble main restricted universe multiverse\n"
                        + "deb http://ports.ubuntu.com/ubuntu-ports noble-updates main restricted universe multiverse\n");

        Util.writeText(new File(rootfs, "etc/apt/apt.conf.d/99scode"),
                "APT::Install-Recommends \"false\";\n"
                        + "APT::Get::Assume-Yes \"true\";\n"
                        + "APT::Sandbox::User \"root\";\n"
                        + "Acquire::http::Pipeline-Depth \"0\";\n"
                        + "Acquire::ForceIPv4 \"true\";\n"
                        + "Acquire::Retries \"3\";\n"
                        + "Dpkg::Use-Pty \"false\";\n"
                        + "Dpkg::Options { \"--force-confdef\"; \"--force-confold\"; };\n");

        Util.writeText(new File(rootfs, "etc/profile.d/scode.sh"),
                "export LANG=C.UTF-8\n"
                        + "export PS1='\\[\\e[38;5;39m\\]\\u@\\[\\e[38;5;75m\\]ubuntu\\[\\e[0m\\]:\\[\\e[38;5;114m\\]\\w\\[\\e[0m\\]\\$ '\n"
                        + "alias ll='ls -alF'\n"
                        + "if [ -d /root/project ]; then cd /root/project; fi\n");

        Util.writeText(new File(rootfs, "root/.scode/setup-web.sh"),
                "#!/bin/bash\n"
                        + "set -e\n"
                        + "export DEBIAN_FRONTEND=noninteractive\n"
                        + "echo '>>> 更新 apt 索引'\n"
                        + "apt-get update\n"
                        + "echo '>>> 安装 PHP 8.3 + MariaDB 及常用工具'\n"
                        + "apt-get install -y --no-install-recommends \\\n"
                        + "  php-cli php-mysql php-mbstring php-curl php-xml php-zip php-gd \\\n"
                        + "  mariadb-server mariadb-client \\\n"
                        + "  curl ca-certificates git nano vim-tiny less procps\n"
                        + "echo '>>> 初始化 MariaDB 数据目录'\n"
                        + "mkdir -p /run/mysqld /var/log/mysql\n"
                        + "chown -R mysql:mysql /run/mysqld /var/log/mysql /var/lib/mysql\n"
                        + "if [ ! -d /var/lib/mysql/mysql ]; then\n"
                        + "  mariadb-install-db --user=mysql --datadir=/var/lib/mysql --auth-root-authentication-method=normal\n"
                        + "fi\n"
                        + "echo '>>> PHP 版本:'\n"
                        + "php -v | head -2\n"
                        + "echo '>>> 环境安装完成'\n");

        Util.writeText(new File(rootfs, "root/.scode/start-mysql.sh"),
                "#!/bin/bash\n"
                        + "mkdir -p /run/mysqld /var/log/mysql\n"
                        + "chown -R mysql:mysql /run/mysqld /var/log/mysql 2>/dev/null\n"
                        + "if [ ! -d /var/lib/mysql/mysql ]; then\n"
                        + "  mariadb-install-db --user=mysql --datadir=/var/lib/mysql --auth-root-authentication-method=normal >/dev/null 2>&1\n"
                        + "fi\n"
                        + "if [ -S /run/mysqld/mysqld.sock ]; then echo 'MariaDB 已在运行'; exit 0; fi\n"
                        + "nohup mariadbd --user=mysql --datadir=/var/lib/mysql \\\n"
                        + "  --socket=/run/mysqld/mysqld.sock --port=3306 --bind-address=127.0.0.1 \\\n"
                        + "  --skip-networking=0 > /var/log/mysql/error.log 2>&1 &\n"
                        + "for i in $(seq 1 20); do\n"
                        + "  [ -S /run/mysqld/mysqld.sock ] && break\n"
                        + "  sleep 0.5\n"
                        + "done\n"
                        + "if [ -S /run/mysqld/mysqld.sock ]; then\n"
                        + "  echo 'MariaDB 已启动: mysql -uroot'\n"
                        + "else\n"
                        + "  echo '启动失败，日志:' && tail -20 /var/log/mysql/error.log\n"
                        + "fi\n");

        Util.writeText(new File(rootfs, "root/.scode/stop-mysql.sh"),
                "#!/bin/bash\n"
                        + "mysqladmin --socket=/run/mysqld/mysqld.sock -uroot shutdown 2>/dev/null || \\\n"
                        + "  pkill -f mariadbd\n"
                        + "echo 'MariaDB 已停止'\n");

        Util.writeText(new File(rootfs, "root/.bashrc"),
                "source /etc/profile.d/scode.sh\n"
                        + "echo -e '\\e[38;5;39mSCode Ubuntu 24.04\\e[0m — php / mysql / apt 均可用'\n"
                        + "echo -e '首次使用请执行: \\e[33mscode-setup-web\\e[0m '\n"
                        + "echo -e '启动数据库: \\e[33mscode-start-mysql\\e[0m  项目目录: \\e[33m/root/project\\e[0m'\n");

        for (String name : new String[]{"setup-web.sh", "start-mysql.sh", "stop-mysql.sh"}) {
            new File(rootfs, "root/.scode/" + name).setExecutable(true, false);
        }

        // convenient commands inside the guest
        String wrapper = "#!/bin/sh\nexec /bin/bash /root/.scode/%s \"$@\"\n";
        writeExecutable("usr/local/bin/scode-setup-web", String.format(wrapper, "setup-web.sh"));
        writeExecutable("usr/local/bin/scode-start-mysql", String.format(wrapper, "start-mysql.sh"));
        writeExecutable("usr/local/bin/scode-stop-mysql", String.format(wrapper, "stop-mysql.sh"));
    }

    private void writeExecutable(String path, String content) throws Exception {
        File f = new File(rootfs, path);
        Util.writeText(f, content);
        f.setExecutable(true, false);
    }

    private static long dirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        long size = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (f.isDirectory()) size += dirSize(f);
            else size += f.length();
        }
        return size;
    }

    /** Command list for the apt setup task. */
    public List<String> setupWebCommand() {
        return prootCommand(projectRoot(), "bash /root/.scode/setup-web.sh 2>&1");
    }

    public static String[] toStringArray(List<String> list) {
        return list.toArray(new String[0]);
    }

    public static String join(List<String> list) {
        return Arrays.toString(list.toArray());
    }
}
