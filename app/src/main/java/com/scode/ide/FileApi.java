package com.scode.ide;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** All file operations are sandboxed to a single project root selected by the user. */
public class FileApi {

    private static final long MAX_EDIT_SIZE = 4L * 1024 * 1024;

    private final Context context;
    private final SharedPreferences prefs;
    private File root;

    public FileApi(Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences("scode", Context.MODE_PRIVATE);
        this.root = new File(prefs.getString("root", App.get().projectsDir().getAbsolutePath()));
        if (!root.exists()) root.mkdirs();
    }

    public File root() {
        return root;
    }

    public void setRoot(String path) throws IOException {
        File f = new File(path);
        if (!f.exists()) {
            if (!f.mkdirs()) throw new IOException("无法创建目录: " + path);
        }
        if (!f.isDirectory()) throw new IOException("不是目录: " + path);
        root = f.getCanonicalFile();
        prefs.edit().putString("root", root.getAbsolutePath()).apply();
    }

    /** Resolves a user supplied path and refuses anything outside the project root. */
    public File resolve(String path) throws IOException {
        if (path == null || path.isEmpty()) path = root.getAbsolutePath();
        File f = new File(path);
        if (!f.isAbsolute()) f = new File(root, path);
        String canonical = f.getCanonicalPath();
        String rootPath = root.getCanonicalPath();
        if (!canonical.equals(rootPath) && !canonical.startsWith(rootPath + File.separator)) {
            throw new IOException("路径超出项目目录: " + path);
        }
        return new File(canonical);
    }

    public String relative(File file) throws IOException {
        String rootPath = root.getCanonicalPath();
        String path = file.getCanonicalPath();
        if (path.equals(rootPath)) return "";
        return path.substring(rootPath.length() + 1);
    }

    public String list(String path) {
        try {
            File dir = resolve(path);
            File[] children = dir.listFiles();
            List<JSONObject> entries = new ArrayList<>();
            if (children != null) {
                Arrays.sort(children, Comparator
                        .comparing((File f) -> !f.isDirectory())
                        .thenComparing(f -> f.getName().toLowerCase()));
                for (File child : children) {
                    JSONObject o = new JSONObject();
                    o.put("name", child.getName());
                    o.put("path", child.getAbsolutePath());
                    o.put("rel", relative(child));
                    o.put("dir", child.isDirectory());
                    o.put("size", child.isDirectory() ? 0 : child.length());
                    o.put("sizeText", child.isDirectory() ? "" : Util.humanSize(child.length()));
                    o.put("hidden", child.getName().startsWith("."));
                    entries.add(o);
                }
            }
            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("path", dir.getAbsolutePath());
            result.put("root", root.getAbsolutePath());
            result.put("entries", new JSONArray(entries));
            return result.toString();
        } catch (Exception e) {
            return error(e);
        }
    }

    public String read(String path) {
        try {
            File file = resolve(path);
            if (!file.exists()) throw new IOException("文件不存在");
            if (file.isDirectory()) throw new IOException("这是一个目录");
            if (file.length() > MAX_EDIT_SIZE) throw new IOException("文件过大，无法在内置编辑器中打开");
            String content = Util.readText(file);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("path", file.getAbsolutePath());
            o.put("rel", relative(file));
            o.put("size", file.length());
            o.put("content", content);
            return o.toString();
        } catch (Exception e) {
            return error(e);
        }
    }

    public String write(String path, String content) {
        try {
            File file = resolve(path);
            Util.writeText(file, content == null ? "" : content);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("path", file.getAbsolutePath());
            o.put("rel", relative(file));
            o.put("size", file.length());
            return o.toString();
        } catch (Exception e) {
            return error(e);
        }
    }

    public String mkdir(String path) {
        try {
            File file = resolve(path);
            if (!file.exists() && !file.mkdirs()) throw new IOException("创建目录失败");
            return ok(file);
        } catch (Exception e) {
            return error(e);
        }
    }

    public String create(String path, boolean dir) {
        try {
            File file = resolve(path);
            if (file.exists()) throw new IOException("已存在同名文件或目录");
            if (dir) {
                if (!file.mkdirs()) throw new IOException("创建目录失败");
            } else {
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                if (!file.createNewFile()) throw new IOException("创建文件失败");
            }
            return ok(file);
        } catch (Exception e) {
            return error(e);
        }
    }

    public String rename(String from, String to) {
        try {
            File src = resolve(from);
            File dst = resolve(to);
            if (!src.exists()) throw new IOException("源文件不存在");
            if (dst.exists()) throw new IOException("目标已存在");
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (!src.renameTo(dst)) throw new IOException("重命名失败");
            return ok(dst);
        } catch (Exception e) {
            return error(e);
        }
    }

    public String delete(String path) {
        try {
            File file = resolve(path);
            if (file.getCanonicalPath().equals(root.getCanonicalPath()))
                throw new IOException("不能删除项目根目录");
            Util.deleteRecursive(file);
            JSONObject o = new JSONObject();
            o.put("ok", true);
            return o.toString();
        } catch (Exception e) {
            return error(e);
        }
    }

    public String stat(String path) {
        try {
            File file = resolve(path);
            if (!file.exists()) throw new IOException("不存在");
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("path", file.getAbsolutePath());
            o.put("rel", relative(file));
            o.put("dir", file.isDirectory());
            o.put("size", file.length());
            o.put("sizeText", Util.humanSize(file.length()));
            o.put("modified", file.lastModified());
            return o.toString();
        } catch (Exception e) {
            return error(e);
        }
    }

    private String ok(File file) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("path", file.getAbsolutePath());
        o.put("rel", relative(file));
        return o.toString();
    }

    static String error(Exception e) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
            return o.toString();
        } catch (Exception ignored) {
            return "{\"ok\":false,\"error\":\"unknown\"}";
        }
    }
}
