package com.scode.ide;

import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Minimal tar.gz extractor that understands the layout of the Ubuntu base rootfs. */
public class TarExtractor {

    public interface Progress {
        void onProgress(String currentEntry, long bytesRead);
    }

    private final Progress progress;
    private long totalBytes;
    private long entries;

    public TarExtractor(Progress progress) {
        this.progress = progress;
    }

    public void extractGz(InputStream rawInput, File destination) throws IOException {
        if (!destination.exists() && !destination.mkdirs()) throw new IOException("无法创建目录");
        try (GZIPInputStream gz = new GZIPInputStream(new BufferedInputStream(rawInput, 1 << 16), 1 << 16)) {
            byte[] header = new byte[512];
            String pendingLongName = null;
            String pendingPaxPath = null;
            String pendingPaxLink = null;

            while (true) {
                if (!readFully(gz, header, 512)) break;
                if (isZeroBlock(header)) break;

                String name = readString(header, 0, 100);
                long size = readOctal(header, 124, 12);
                int mode = (int) readOctal(header, 100, 8);
                char type = (char) (header[156] == 0 ? '0' : header[156]);
                String linkName = readString(header, 157, 100);
                String prefix = readString(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;

                long dataBlocks = (size + 511) / 512;

                if (type == 'L') { // GNU long name
                    byte[] data = readData(gz, size);
                    pendingLongName = new String(data, StandardCharsets.UTF_8).replace("\0", "").trim();
                    skipPadding(gz, dataBlocks * 512 - size);
                    continue;
                }
                if (type == 'x' || type == 'X') { // pax extended header
                    byte[] data = readData(gz, size);
                    String pax = new String(data, StandardCharsets.UTF_8);
                    for (String line : pax.split("\n")) {
                        int space = line.indexOf(' ');
                        if (space <= 0) continue;
                        String kv = line.substring(space + 1);
                        if (kv.startsWith("path=")) pendingPaxPath = kv.substring(5);
                        else if (kv.startsWith("linkpath=")) pendingPaxLink = kv.substring(9);
                    }
                    skipPadding(gz, dataBlocks * 512 - size);
                    continue;
                }
                if (type == 'g') { // global pax header, ignore payload
                    skipFully(gz, dataBlocks * 512);
                    continue;
                }

                if (pendingPaxPath != null) {
                    name = pendingPaxPath;
                    pendingPaxPath = null;
                }
                if (pendingLongName != null) {
                    name = pendingLongName;
                    pendingLongName = null;
                }
                if (pendingPaxLink != null) {
                    linkName = pendingPaxLink;
                    pendingPaxLink = null;
                }

                name = name.replaceFirst("^\\./", "");
                if (name.isEmpty() || name.equals(".")) {
                    skipFully(gz, dataBlocks * 512);
                    continue;
                }

                File target = new File(destination, name);
                if (!isInside(destination, target)) {
                    skipFully(gz, dataBlocks * 512);
                    continue;
                }

                if (progress != null && (entries % 40) == 0) {
                    progress.onProgress(name, entries);
                }
                entries++;

                switch (type) {
                    case '5': {
                        //noinspection ResultOfMethodCallIgnored
                        target.mkdirs();
                        chmod(target, 0755);
                        skipFully(gz, dataBlocks * 512);
                        break;
                    }
                    case '2': {
                        ensureParent(target);
                        deleteQuietly(target);
                        try {
                            Os.symlink(linkName, target.getAbsolutePath());
                        } catch (Exception e) {
                            // Fallback: create an empty file so extraction never fails
                            //noinspection ResultOfMethodCallIgnored
                            target.createNewFile();
                        }
                        skipFully(gz, dataBlocks * 512);
                        break;
                    }
                    case '1': {
                        ensureParent(target);
                        File source = new File(destination, linkName);
                        if (source.exists()) {
                            try {
                                Os.link(source.getAbsolutePath(), target.getAbsolutePath());
                            } catch (Exception e) {
                                copyFile(source, target);
                            }
                        }
                        skipFully(gz, dataBlocks * 512);
                        break;
                    }
                    case '0':
                    case '7': {
                        ensureParent(target);
                        long remaining = size;
                        try (FileOutputStream out = new FileOutputStream(target)) {
                            byte[] buf = new byte[1 << 16];
                            while (remaining > 0) {
                                int n = gz.read(buf, 0, (int) Math.min(buf.length, remaining));
                                if (n < 0) throw new IOException("tar 数据被截断");
                                out.write(buf, 0, n);
                                remaining -= n;
                                totalBytes += n;
                            }
                        }
                        chmod(target, mode);
                        skipPadding(gz, dataBlocks * 512 - size);
                        break;
                    }
                    default: {
                        // device nodes, fifos: consume and ignore
                        skipFully(gz, dataBlocks * 512);
                    }
                }
            }
        }
    }

    public long bytesRead() {
        return totalBytes;
    }

    private static void chmod(File file, int mode) {
        try {
            Os.chmod(file.getAbsolutePath(), mode);
        } catch (Exception ignored) {
        }
    }

    private static void ensureParent(File file) {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
    }

    private static void deleteQuietly(File file) {
        if (file.exists()) Util.deleteRecursive(file);
    }

    private static void copyFile(File source, File target) {
        try (InputStream in = new java.io.FileInputStream(source);
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (IOException ignored) {
        }
    }

    private static boolean isInside(File root, File file) throws IOException {
        String rootPath = root.getCanonicalPath();
        String path = file.getCanonicalPath();
        return path.equals(rootPath) || path.startsWith(rootPath + File.separator);
    }

    private static byte[] readData(InputStream in, long size) throws IOException {
        byte[] data = new byte[(int) size];
        if (!readFully(in, data, (int) size)) throw new IOException("tar 读取失败");
        return data;
    }

    private static void skipPadding(InputStream in, long padding) throws IOException {
        if (padding > 0) skipFully(in, padding);
    }

    private static void skipFully(InputStream in, long amount) throws IOException {
        byte[] buf = new byte[8192];
        long remaining = amount;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) return;
            remaining -= n;
        }
    }

    private static boolean readFully(InputStream in, byte[] buffer, int length) throws IOException {
        int offset = 0;
        while (offset < length) {
            int n = in.read(buffer, offset, length - offset);
            if (n < 0) return false;
            offset += n;
        }
        return true;
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) return false;
        }
        return true;
    }

    private static String readString(byte[] header, int offset, int length) {
        int end = offset;
        while (end < offset + length && header[end] != 0) end++;
        return new String(header, offset, end - offset, StandardCharsets.UTF_8).trim();
    }

    private static long readOctal(byte[] header, int offset, int length) {
        long value = 0;
        for (int i = offset; i < offset + length; i++) {
            byte b = header[i];
            if (b == 0 || b == ' ') continue;
            if (b < '0' || b > '7') continue;
            value = value * 8 + (b - '0');
        }
        return value;
    }
}
