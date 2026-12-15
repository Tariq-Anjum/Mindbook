package app.mindbook;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/** The phone's own copy of the notebook: plain files in app-private storage, plus what was last synced (path, sha). */
final class Store {
    final File root;
    private final File seenFile, trash;

    Store(File appDir) {
        root = new File(appDir, "notes");
        seenFile = new File(appDir, "seen.tsv");
        trash = new File(appDir, "trash");
        root.mkdirs();
    }

    static final class Note {
        final String path, title;
        final long mtime;
        Note(String path, String title, long mtime) { this.path = path; this.title = title; this.mtime = mtime; }
    }

    static String sha(byte[] data) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) s.append(String.format("%02x", b));
            return s.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Same rule as the server: relative, no "..", no hidden parts. */
    static String check(String path) throws IOException {
        if (path == null || path.isEmpty() || path.length() > 400 || path.startsWith("/") || path.contains("\\")) throw new IOException("bad path");
        for (String part : path.split("/", -1)) if (part.isEmpty() || part.startsWith(".")) throw new IOException("bad path");
        return path;
    }

    File file(String path) throws IOException { return new File(root, check(path)); }

    static String stamp() {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    byte[] read(String path) throws IOException {
        try (FileInputStream in = new FileInputStream(file(path))) { return readAll(in); }
    }

    String text(String path) throws IOException { return new String(read(path), StandardCharsets.UTF_8); }

    /** Temporary file in the same folder, flushed to disk, then renamed: a crash leaves the old or the new text, never half. */
    synchronized void write(String path, byte[] data) throws IOException { replace(file(path), data); }

    /** Writes only if the file is still the version the caller saw (expect: its sha, or null for "absent"). */
    synchronized boolean writeIf(String path, byte[] data, String expect) throws IOException {
        File f = file(path);
        String now = f.isFile() ? sha(read(path)) : null;
        if (!java.util.Objects.equals(now, expect)) return false;
        replace(f, data);
        return true;
    }

    /** "Notes/a.md" -> "Notes/a.conflict-STAMP-phone.md": where our text goes when the note changed under us. */
    static String conflictName(String path) {
        int dot = path.lastIndexOf('.'), slash = path.lastIndexOf('/');
        String stem = dot > slash ? path.substring(0, dot) : path, ext = dot > slash ? path.substring(dot) : "";
        return stem + ".conflict-" + stamp() + "-phone" + ext;
    }

    private static void replace(File target, byte[] data) throws IOException {
        File dir = target.getParentFile();
        dir.mkdirs();
        File tmp = new File(dir, "." + target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(data); out.getFD().sync(); }
        if (!tmp.renameTo(target)) throw new IOException("could not save " + target.getName());
    }

    /** Never deletes: moves the file to the trash folder. */
    synchronized void remove(String path) throws IOException {
        File f = file(path);
        trash.mkdirs();
        if (f.exists() && !f.renameTo(new File(trash, stamp() + "-" + path.replace('/', '~')))) throw new IOException("could not move " + path);
    }

    /** Create-only new note, named like the server names them. */
    synchronized String add(String folder, String title, String body) throws IOException {
        String slug = title.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-|-$", "");
        if (slug.length() > 60) slug = slug.substring(0, 60);
        if (slug.isEmpty()) slug = "note";
        for (int n = 1; ; n++) {
            String path = folder + "/" + stamp() + "-" + slug + (n > 1 ? "-" + n : "") + ".md";
            File f = file(path);
            f.getParentFile().mkdirs();
            if (f.createNewFile()) {
                replace(f, ("# " + title.trim() + "\n\n" + body).getBytes(StandardCharsets.UTF_8));
                return path;
            }
        }
    }

    /** path -> sha of every visible file. */
    Map<String, String> scan() throws IOException {
        Map<String, String> out = new TreeMap<>();
        walk(root, "", out, null);
        return out;
    }

    List<Note> notes() throws IOException {
        List<Note> out = new ArrayList<>();
        walk(root, "", null, out);
        return out;
    }

    private void walk(File dir, String prefix, Map<String, String> shas, List<Note> notes) throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.getName().startsWith(".")) continue;
            String path = prefix + f.getName();
            if (f.isDirectory()) walk(f, path + "/", shas, notes);
            else if (f.isFile()) {
                if (shas != null) shas.put(path, sha(read(path)));
                if (notes != null) notes.add(new Note(path, title(path, read(path)), f.lastModified()));
            }
        }
    }

    static String title(String path, byte[] data) {
        return heading(path, data) + (path.contains(".conflict-") ? " (other version)" : "");
    }

    private static String heading(String path, byte[] data) {
        String head = new String(data, 0, Math.min(data.length, 400), StandardCharsets.UTF_8);
        for (String line : head.split("\n")) if (line.startsWith("# ")) return line.substring(2).trim();
        String name = path.substring(path.lastIndexOf('/') + 1).replaceAll("\\.(md|txt)$", "").replaceAll("^\\d{8}-\\d{6}-", "");
        return name.replace('-', ' ');
    }

    /** False until the first sync finished (even one with no notes). */
    boolean synced() { return seenFile.exists(); }

    Map<String, String> seen() {
        Map<String, String> out = new TreeMap<>();
        try (FileInputStream in = new FileInputStream(seenFile)) {
            for (String line : new String(readAll(in), StandardCharsets.UTF_8).split("\n")) {
                int tab = line.indexOf('\t');
                if (tab > 0) out.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (IOException ignored) { } // first run: nothing synced yet
        return out;
    }

    synchronized void saveSeen(Map<String, String> seen) throws IOException {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, String> e : seen.entrySet()) s.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        replace(seenFile, s.toString().getBytes(StandardCharsets.UTF_8));
    }
}
