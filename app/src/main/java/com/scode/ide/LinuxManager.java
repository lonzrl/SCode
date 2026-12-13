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

    private static final String MIRROR_SCRIPT =
            "#!/bin/bash\n"
                    + "set -e\n"
                    + "echo '==> 切换到阿里云 ubuntu-ports 镜像'\n"
                    + "rm -f /etc/apt/sources.list.d/ubuntu.sources\n"
                    + "cat > /etc/apt/sources.list <<'EOF'\n"
                    + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble main restricted universe multiverse\n"
                    + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble-updates main restricted universe multiverse\n"
                    + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble-security main restricted universe multiverse\n"
                    + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble-backports main restricted universe multiverse\n"
                    + "EOF\n"
                    + "printf 'nameserver 223.5.5.5\\nnameserver 223.6.6.6\\n' > /etc/resolv.conf\n"
                    + "apt-get update\n"
                    + "echo '[完成] 已使用阿里云镜像'\n";

    private static final String DOCTOR_SCRIPT =
            "#!/bin/bash\n"
                    + "echo '--- SCode Ubuntu 自检 ---'\n"
                    + "echo \"内核: $(uname -srm 2>/dev/null)\"\n"
                    + "echo \"发行版: $(. /etc/os-release 2>/dev/null; echo $PRETTY_NAME)\"\n"
                    + "echo \"用户: $(id -un 2>/dev/null) uid=$(id -u)\"\n"
                    + "echo \"apt 源:\"\n"
                    + "grep -hE '^(deb|URIs:)' /etc/apt/sources.list /etc/apt/sources.list.d/*.sources 2>/dev/null | head -6\n"
                    + "echo \"php: $(php -v 2>/dev/null | head -1 || echo 未安装)\"\n"
                    + "echo \"mariadb: $((mariadbd --version 2>/dev/null || echo 未安装))\"\n"
                    + "if [ -S /run/mysqld/mysqld.sock ]; then echo 'MariaDB 运行中'; else echo 'MariaDB 未启动'; fi\n"
                    + "echo \"磁盘: $(df -h / | tail -1)\"\n";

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
        File nativeLib = new File(App.get().nativeLibDir(), "libproot.so");
        if (nativeLib.canExecute()) return nativeLib;
        return ensureCopy(nativeLib, new File(base, "bin/proot"));
    }

    /** proot 的 guest loader（强依赖，缺失时任何 Linux 程序都无法执行）。 */
    public File prootLoader() {
        File nativeLib = new File(App.get().nativeLibDir(), "libproot_loader.so");
        if (nativeLib.canExecute()) return nativeLib;
        return ensureCopy(nativeLib, new File(base, "bin/proot-loader"));
    }

    /** 部分机型解压后的 so 没有执行位，复制到私有目录并 chmod 755。 */
    private File ensureCopy(File src, File target) {
        if (!src.exists()) return src;
        boolean needsCopy = !target.exists() || target.length() != src.length() || !target.canExecute();
        if (needsCopy) {
            if (target.getParentFile() != null) target.getParentFile().mkdirs();
            try (InputStream in = new java.io.FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } catch (Exception e) {
                return src;
            }
            target.setExecutable(true, false);
            target.setReadable(true, false);
        }
        return target;
    }

    public File staticPhpBinary() {
        return new File(App.get().nativeLibDir(), "libphpcli.so");
    }

    /** 运行期目录：软链缓存、proot 临时目录、带 SONAME 的依赖库。 */
    public File prootTmpDir() {
        return new File(base, "proot-tmp");
    }

    public File supportLibDir() {
        return new File(base, "lib");
    }

    /**
     * proot 依赖 libtalloc.so.2 / libandroid-shmem.so，而 APK 内只能放 lib*.so，
     * 因此在私有目录生成带版本号的副本，并通过 LD_LIBRARY_PATH 提供给 proot。
     */
    public void prepareRuntime() {
        File libDir = supportLibDir();
        if (!libDir.exists()) libDir.mkdirs();
        copyNativeLib("libtalloc.so", new File(libDir, "libtalloc.so.2"));
        copyNativeLib("libtalloc.so", new File(libDir, "libtalloc.so"));
        copyNativeLib("libandroid-shmem.so", new File(libDir, "libandroid-shmem.so"));
        if (!prootTmpDir().exists()) prootTmpDir().mkdirs();
        try {
            new File(prootTmpDir(), ".keep").createNewFile();
        } catch (Exception ignored) {
        }
        if (rootfs.exists() && !new File(rootfs, ".l2s").exists()) {
            //noinspection ResultOfMethodCallIgnored
            new File(rootfs, ".l2s").mkdirs();
        }
    }

    private void copyNativeLib(String name, File target) {
        File src = new File(App.get().nativeLibDir(), name);
        if (!src.exists()) return;
        if (target.exists() && target.length() == src.length()) return;
        try (InputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            target.setReadable(true, false);
        } catch (Exception ignored) {
        }
    }

    private boolean noSeccomp() {
        return context.getSharedPreferences("scode", Context.MODE_PRIVATE)
                .getBoolean("proot_no_seccomp", false);
    }

    private void setNoSeccomp(boolean value) {
        context.getSharedPreferences("scode", Context.MODE_PRIVATE).edit()
                .putBoolean("proot_no_seccomp", value).apply();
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
        env.add("LD_LIBRARY_PATH=" + supportLibDir().getAbsolutePath() + ":"
                + App.get().nativeLibDir().getAbsolutePath());
        env.add("PROOT_LOADER=" + prootLoader().getAbsolutePath());
        env.add("PROOT_TMP_DIR=" + prootTmpDir().getAbsolutePath());
        // 硬链接模拟目录必须位于 rootfs 内（guest 可见），否则 dpkg 的 chown 会
        // 顺着模拟链接找不到文件 —— 这是此前 perl-base 报 ENOENT 的原因。
        env.add("PROOT_L2S_DIR=" + new File(rootfs, ".l2s").getAbsolutePath());
        if (noSeccomp()) env.add("PROOT_NO_SECCOMP=1");
        env.add("HOME=/root");
        env.add("TMPDIR=" + App.get().tmpDir().getAbsolutePath());
        env.add("TERM=xterm-256color");
        env.add("LANG=C.UTF-8");
        return env.toArray(new String[0]);
    }

    /** 实际启动 proot 的 ProcessBuilder（统一补齐运行期依赖目录）。 */
    public ProcessBuilder processBuilder(List<String> cmd, String workDir) {
        prepareRuntime();
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.directory(new File(workDir));
        pb.environment().clear();
        for (String e : prootEnv()) {
            int i = e.indexOf('=');
            if (i > 0) pb.environment().put(e.substring(0, i), e.substring(i + 1));
        }
        return pb;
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
        if (projectRoot != null && new File(projectRoot).exists()) {
            cmd.add("-b");
            cmd.add(projectRoot + ":/root/project");
        }
        File projects = App.get().projectsDir();
        if (projects != null && projects.exists()) {
            cmd.add("-b");
            cmd.add(projects.getAbsolutePath() + ":/root/projects");
        }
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
            StringBuilder tail = new StringBuilder();
            try {
                List<String> cmd = prootCommand(projectRoot(), script);
                ProcessBuilder pb = processBuilder(cmd, base.getAbsolutePath());
                process = pb.start();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        progress.onLog(line);
                        tail.append(line).append('\n');
                        if (tail.length() > 8000) tail.delete(0, 4000);
                    }
                }
                int code = process.waitFor();
                if (code != 0 && !noSeccomp() && needsNoSeccomp(tail.toString())) {
                    progress.onLog("[SCode] 检测到 seccomp 兼容问题，关闭 seccomp 后重试…");
                    setNoSeccomp(true);
                    process.destroy();
                    process = processBuilder(prootCommand(projectRoot(), script), base.getAbsolutePath()).start();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) progress.onLog(line);
                    }
                    code = process.waitFor();
                }
                if (code == 0) {
                    progress.onDone(true, label + " 完成");
                } else {
                    String hint = tail.toString().contains("can't open loader")
                            ? "（缺少 proot loader）" : "";
                    progress.onDone(false, label + " 失败" + hint + " exit " + code);
                }
            } catch (Exception e) {
                progress.onDone(false, label + " 异常: " + e.getMessage());
            } finally {
                if (process != null) process.destroy();
            }
        }, "scode-script").start();
    }

    private static boolean needsNoSeccomp(String output) {
        String s = output.toLowerCase(java.util.Locale.ROOT);
        return s.contains("seccomp") || s.contains("ptrace") || s.contains("operation not permitted");
    }

    /** 运行期自检：proot 能否启动、guest 能否执行、loader 是否存在。 */
    public String diagnoseJson() {
        org.json.JSONObject o = new org.json.JSONObject();
        StringBuilder log = new StringBuilder();
        try {
            prepareRuntime();
            o.put("proot", prootBinary().exists());
            o.put("loader", prootLoader().exists());
            o.put("rootfs", isInstalled());
            o.put("libraries", supportLibDir().list() == null ? "" :
                    android.text.TextUtils.join(",", supportLibDir().list()));

            String version = execCapture(new String[]{prootBinary().getAbsolutePath(), "--version"}, 20000);
            log.append("$ proot --version\n").append(version).append('\n');
            o.put("version", version.trim().split("\n")[0]);

            List<String> cmd = prootCommand(null, null);
            // 去掉末尾的 bash，换成最小化测试命令
            int idx = cmd.lastIndexOf("/bin/bash");
            if (idx > 0) {
                cmd = new ArrayList<>(cmd.subList(0, idx));
            }
            cmd.add("/bin/sh");
            cmd.add("-c");
            cmd.add("echo SCODE_OK; uname -m; id -u");
            String probe = execCapture(cmd.toArray(new String[0]), 30000);
            log.append("$ proot -r rootfs /bin/sh -c 'echo SCODE_OK'\n").append(probe).append('\n');
            boolean ok = probe.contains("SCODE_OK");
            o.put("exec", ok);
            o.put("ok", ok);
            o.put("log", log.toString());
            if (!ok && needsNoSeccomp(probe)) {
                o.put("hint", "疑似 seccomp 限制，已自动切换 PROOT_NO_SECCOMP 后重试一次");
                setNoSeccomp(true);
                String retry = execCapture(cmd.toArray(new String[0]), 30000);
                o.put("retryLog", retry);
                o.put("ok", retry.contains("SCODE_OK"));
                o.put("exec", retry.contains("SCODE_OK"));
            }
        } catch (Exception e) {
            try {
                o.put("ok", false);
                o.put("log", log + "\n异常: " + e);
            } catch (Exception ignored) {
            }
        }
        return o.toString();
    }

    private String execCapture(String[] cmd, long timeoutMs) {
        Process p = null;
        StringBuilder out = new StringBuilder();
        java.util.Timer timer = new java.util.Timer(true);
        try {
            p = processBuilder(Arrays.asList(cmd), base.getAbsolutePath()).start();
            final Process target = p;
            timer.schedule(new java.util.TimerTask() {
                @Override
                public void run() {
                    try {
                        target.destroy();
                    } catch (Exception ignored) {
                    }
                }
            }, timeoutMs);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) out.append(line).append('\n');
            }
            p.waitFor();
        } catch (Exception e) {
            out.append("异常: ").append(e.getMessage());
        } finally {
            timer.cancel();
            if (p != null) p.destroy();
        }
        return out.toString();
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
                progress.onProgress(92, "准备 proot 运行期依赖…");
                prepareRuntime();
                Util.writeText(new File(rootfs, MARKER), String.valueOf(System.currentTimeMillis()));
                progress.onProgress(96, "自检：启动 Ubuntu…");
                String diag = diagnoseJson();
                progress.onLog("自检结果: " + diag);
                boolean ok = diag.contains("\"exec\":true");
                progress.onLog("解压耗时 " + ((System.currentTimeMillis() - start) / 1000) + " 秒");
                if (ok) {
                    progress.onDone(true, "Ubuntu 24.04 安装完成");
                } else {
                    progress.onDone(false, "Ubuntu 已解压，但启动自检未通过，请在终端查看输出或点「环境自检」");
                }
            } catch (Exception e) {
                progress.onDone(false, "安装失败: " + e.getMessage());
            }
        }, "scode-ubuntu-install").start();
    }

    private void configureRootfs() throws Exception {
        // directories that are usually bind mounts on a real host
        for (String dir : new String[]{"dev", "dev/pts", "dev/shm", "proc", "sys", "run", "tmp",
                "root", "root/.scode", "var/lib/mysql", "var/log/mysql", "var/run", ".l2s"}) {
            //noinspection ResultOfMethodCallIgnored
            new File(rootfs, dir).mkdirs();
        }

        Util.writeText(new File(rootfs, "etc/resolv.conf"),
                "nameserver 223.5.5.5\nnameserver 223.6.6.6\nnameserver 8.8.8.8\n");

        // Ubuntu 24.04 默认使用 deb822 格式，必须覆盖，否则 apt 仍走海外 archive.ubuntu.com
        Util.deleteRecursive(new File(rootfs, "etc/apt/sources.list.d/ubuntu.sources"));
        Util.writeText(new File(rootfs, "etc/apt/sources.list"),
                "# SCode: 阿里云 Ubuntu 24.04 arm64 镜像（ubuntu-ports）\n"
                        + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble main restricted universe multiverse\n"
                        + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble-updates main restricted universe multiverse\n"
                        + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble-security main restricted universe multiverse\n"
                        + "deb http://mirrors.aliyun.com/ubuntu-ports/ noble-backports main restricted universe multiverse\n");
        Util.writeText(new File(rootfs, "etc/apt/sources.list.d/aliyun.sources"),
                "Types: deb\n"
                        + "URIs: http://mirrors.aliyun.com/ubuntu-ports/\n"
                        + "Suites: noble noble-updates noble-security noble-backports\n"
                        + "Components: main restricted universe multiverse\n"
                        + "Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg\n");
        Util.writeText(new File(rootfs, "etc/apt/preferences.d/99scode"),
                "Package: *\nPin: origin mirrors.aliyun.com\nPin-Priority: 1001\n");

        // 阻止 dpkg 在 proot 中调用 systemd（无 init，会导致 postinst 失败）
        writeExecutable("usr/sbin/policy-rc.d", "#!/bin/sh\nexit 101\n");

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
                        + "export DEBIAN_FRONTEND=noninteractive\n"
                        + "export LC_ALL=C\n"
                        + "set -o pipefail\n"
                        + "step(){ echo; echo \"==> $*\"; }\n"
                        + "fail(){ echo \"[失败] $*\"; exit 1; }\n"
                        + "step '检查网络 (mirrors.aliyun.com)'\n"
                        + "if ! (echo > /dev/tcp/mirrors.aliyun.com/80) >/dev/null 2>&1; then\n"
                        + "  echo '[警告] 无法连接阿里云镜像，请检查手机网络'\n"
                        + "fi\n"
                        + "step '修复上次中断的 dpkg 状态'\n"
                        + "dpkg --configure -a >/dev/null 2>&1 || true\n"
                        + "apt-get -f install -y >/dev/null 2>&1 || true\n"
                        + "step '更新软件索引 (阿里云 ubuntu-ports)'\n"
                        + "apt-get update || fail 'apt-get update 失败'\n"
                        + "step '安装 PHP 8.3 + MariaDB + 常用工具'\n"
                        + "apt-get install -y --no-install-recommends \\\n"
                        + "  php-cli php-mysql php-mbstring php-curl php-xml php-zip \\\n"
                        + "  mariadb-server mariadb-client \\\n"
                        + "  curl ca-certificates git nano less procps psmisc unzip || fail 'apt-get install 失败'\n"
                        + "step '初始化 MariaDB 数据目录'\n"
                        + "mkdir -p /run/mysqld /var/log/mysql\n"
                        + "chown -R mysql:mysql /run/mysqld /var/log/mysql 2>/dev/null\n"
                        + "if [ ! -d /var/lib/mysql/mysql ]; then\n"
                        + "  mariadb-install-db --user=mysql --datadir=/var/lib/mysql \\\n"
                        + "    --auth-root-authentication-method=normal || fail 'mariadb-install-db 失败'\n"
                        + "fi\n"
                        + "step '启动数据库并创建账号'\n"
                        + "bash /root/.scode/start-mysql.sh || true\n"
                        + "bash /root/.scode/db-init.sh || true\n"
                        + "step '验证安装'\n"
                        + "php -v | head -2\n"
                        + "mariadbd --version || true\n"
                        + "echo '[完成] PHP 与 MariaDB 已就绪，数据库账号 scode / scode'\n");

        Util.writeText(new File(rootfs, "root/.scode/start-mysql.sh"),
                "#!/bin/bash\n"
                        + "mkdir -p /run/mysqld /var/log/mysql\n"
                        + "chown -R mysql:mysql /run/mysqld /var/log/mysql 2>/dev/null\n"
                        + "if [ ! -d /var/lib/mysql/mysql ]; then\n"
                        + "  mariadb-install-db --user=mysql --datadir=/var/lib/mysql \\\n"
                        + "    --auth-root-authentication-method=normal >/dev/null 2>&1\n"
                        + "fi\n"
                        + "if [ -S /run/mysqld/mysqld.sock ]; then echo 'MariaDB 已在运行'; exit 0; fi\n"
                        + "nohup mariadbd --user=mysql --datadir=/var/lib/mysql \\\n"
                        + "  --socket=/run/mysqld/mysqld.sock --port=3306 --bind-address=127.0.0.1 \\\n"
                        + "  --skip-networking=0 --innodb-use-native-aio=0 --innodb-flush-method=fsync \\\n"
                        + "  > /var/log/mysql/error.log 2>&1 &\n"
                        + "for i in $(seq 1 40); do\n"
                        + "  [ -S /run/mysqld/mysqld.sock ] && break\n"
                        + "  sleep 0.5\n"
                        + "done\n"
                        + "if [ -S /run/mysqld/mysqld.sock ]; then\n"
                        + "  echo 'MariaDB 已启动'\n"
                        + "  bash /root/.scode/db-init.sh\n"
                        + "else\n"
                        + "  echo '启动失败，日志:' ; tail -20 /var/log/mysql/error.log\n"
                        + "fi\n");

        Util.writeText(new File(rootfs, "root/.scode/db-init.sh"),
                "#!/bin/bash\n"
                        + "for i in $(seq 1 40); do [ -S /run/mysqld/mysqld.sock ] && break; sleep 0.5; done\n"
                        + "if ! mysql -uroot -e 'SELECT 1' >/dev/null 2>&1; then\n"
                        + "  echo '数据库尚未运行，跳过账号初始化'\n"
                        + "  exit 0\n"
                        + "fi\n"
                        + "mysql -uroot <<'SQL'\n"
                        + "CREATE DATABASE IF NOT EXISTS scode CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;\n"
                        + "CREATE USER IF NOT EXISTS 'scode'@'localhost' IDENTIFIED BY 'scode';\n"
                        + "CREATE USER IF NOT EXISTS 'scode'@'127.0.0.1' IDENTIFIED BY 'scode';\n"
                        + "CREATE USER IF NOT EXISTS 'scode'@'%' IDENTIFIED BY 'scode';\n"
                        + "GRANT ALL PRIVILEGES ON *.* TO 'scode'@'localhost' WITH GRANT OPTION;\n"
                        + "GRANT ALL PRIVILEGES ON *.* TO 'scode'@'127.0.0.1' WITH GRANT OPTION;\n"
                        + "GRANT ALL PRIVILEGES ON *.* TO 'scode'@'%' WITH GRANT OPTION;\n"
                        + "FLUSH PRIVILEGES;\n"
                        + "SQL\n"
                        + "echo '数据库账号: scode / scode   示例库: scode   连接: mysql -uscode -pscode'\n");

        Util.writeText(new File(rootfs, "root/.scode/stop-mysql.sh"),
                "#!/bin/bash\n"
                        + "mysqladmin --socket=/run/mysqld/mysqld.sock -uroot shutdown 2>/dev/null || \\\n"
                        + "  pkill -f mariadbd\n"
                        + "echo 'MariaDB 已停止'\n");

        Util.writeText(new File(rootfs, "root/.bashrc"),
                "source /etc/profile.d/scode.sh\n"
                        + "echo -e '\\e[38;5;39mSCode Ubuntu 24.04\\e[0m — php / mysql / apt 均可用（阿里云镜像）'\n"
                        + "echo -e '首次使用: \\e[33mscode-setup-web\\e[0m  启动数据库: \\e[33mscode-start-mysql\\e[0m'\n"
                        + "echo -e '自检: \\e[33mscode-doctor\\e[0m  换源: \\e[33mscode-mirror\\e[0m  项目: \\e[33m/root/project\\e[0m'\n");

        for (String name : new String[]{"setup-web.sh", "start-mysql.sh", "stop-mysql.sh", "db-init.sh"}) {
            new File(rootfs, "root/.scode/" + name).setExecutable(true, false);
        }

        // convenient commands inside the guest
        String wrapper = "#!/bin/sh\nexec /bin/bash /root/.scode/%s \"$@\"\n";
        writeExecutable("usr/local/bin/scode-setup-web", String.format(wrapper, "setup-web.sh"));
        writeExecutable("usr/local/bin/scode-start-mysql", String.format(wrapper, "start-mysql.sh"));
        writeExecutable("usr/local/bin/scode-stop-mysql", String.format(wrapper, "stop-mysql.sh"));
        writeExecutable("usr/local/bin/scode-db-init", String.format(wrapper, "db-init.sh"));
        writeExecutable("usr/local/bin/scode-mirror", MIRROR_SCRIPT);
        writeExecutable("usr/local/bin/scode-doctor", DOCTOR_SCRIPT);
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
