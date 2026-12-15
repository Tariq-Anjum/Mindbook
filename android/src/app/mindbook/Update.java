package app.mindbook;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Updates from Mindbook's GitHub releases (owner rule: store-free self-update; batisseur docs/APP-SELF-UPDATE.md),
 * ported from LiQuiD's Update.java with the Snipt phone lessons: the check reads only the release JSON, the app is
 * downloaded after the user taps Install, checked (SHA256SUMS, package, higher versionCode), and Android always asks.
 */
final class Update {
    static final String REPO = "Tariq-Anjum/Mindbook", APK = "Mindbook.apk";
    private static final int MOST_APK = 8_000_000, MOST_TEXT = 200_000, HOPS = 5;
    private static final long RETRY_MS = 2 * 60_000;
    private static volatile boolean done;
    private static volatile long tried;
    private Update() { }

    static final class Release {
        final String version, notes, apkUrl, sumsUrl;
        Release(String version, String notes, String apkUrl, String sumsUrl) { this.version = version; this.notes = notes; this.apkUrl = apkUrl; this.sumsUrl = sumsUrl; }
    }

    /** Once per start; after a failure (no network yet) again two minutes later. */
    static boolean due() { return !done && (tried == 0 || System.currentTimeMillis() - tried > RETRY_MS); }

    static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException e) { return "?"; }
    }

    /** "v1.4" is newer than "1.3.1"; anything unreadable is not. */
    static boolean newer(String latest, String mine) {
        String l = latest.replaceFirst("^[vV]", "");
        if (!l.matches("\\d{1,6}(\\.\\d{1,6}){0,4}") || !mine.matches("\\d{1,6}(\\.\\d{1,6}){0,4}")) return false;
        String[] a = l.split("\\."), b = mine.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? Integer.parseInt(a[i]) : 0, y = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    static String notes(String body) {
        StringBuilder out = new StringBuilder();
        for (String line : body.split("\\r?\\n")) {
            String plain = line.replaceAll("[#*_`>]", "").replaceFirst("^\\s*[-+]\\s+", "").trim();
            if (plain.isEmpty()) continue;
            if (out.length() > 0) out.append('\n');
            out.append(plain);
            if (out.length() > 400) return out.substring(0, 397) + "\u2026";
        }
        return out.toString();
    }

    static String hashFor(String sums, String name) {
        for (String line : sums.split("\n")) {
            String[] part = line.trim().split("\\s+\\*?");
            if (part.length == 2 && part[1].equals(name) && part[0].matches("[0-9a-fA-F]{64}")) return part[0].toLowerCase(Locale.ROOT);
        }
        return null;
    }

    static boolean trusted(URL url) {
        String host = url.getHost().toLowerCase(Locale.ROOT);
        return "https".equals(url.getProtocol()) && (host.equals("github.com") || host.equals("api.github.com") || host.endsWith(".githubusercontent.com"));
    }

    /** Slow, small: reads the release description only. Null when this is the newest version (or there are no releases). */
    static Release check(Context c) throws IOException {
        tried = System.currentTimeMillis();
        try {
            JSONObject release = new JSONObject(text("https://api.github.com/repos/" + REPO + "/releases/latest"));
            done = true;
            String tag = release.getString("tag_name");
            if (release.optBoolean("draft") || release.optBoolean("prerelease") || !newer(tag, version(c))) return null;
            String apkUrl = null, sumsUrl = null;
            JSONArray assets = release.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.getString("name").equals(APK)) apkUrl = a.getString("browser_download_url");
                if (a.getString("name").equals("SHA256SUMS")) sumsUrl = a.getString("browser_download_url");
            }
            if (apkUrl == null || sumsUrl == null) throw new IOException("The newest release has no app in it");
            return new Release(tag.replaceFirst("^[vV]", ""), notes(release.optString("body", "")), apkUrl, sumsUrl);
        } catch (NotFound e) {
            done = true;
            return null; // no releases published yet
        } catch (org.json.JSONException e) { throw new IOException("Unexpected answer from GitHub", e); }
    }

    /** Slow: downloads and checks the app, then hands it to Android, which asks the user to confirm. */
    static void install(Context c, Release r) throws IOException {
        String want = hashFor(text(r.sumsUrl), APK);
        if (want == null) throw new IOException("The release lists no checksum for the app");
        File apk = new File(c.getCacheDir(), "update.apk");
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (OutputStream out = new FileOutputStream(apk)) { get(r.apkUrl, new DigestOut(out, sha), MOST_APK); }
            if (!want.equals(hex(sha.digest()))) throw new IOException("The download is damaged");
            PackageInfo info = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            PackageInfo mine = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (info == null || !c.getPackageName().equals(info.packageName) || info.getLongVersionCode() <= mine.getLongVersionCode())
                throw new IOException("The download is not a newer Mindbook");
            PackageInstaller installer = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
            int id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                try (OutputStream out = session.openWrite(APK, 0, apk.length()); InputStream in = new FileInputStream(apk)) {
                    byte[] part = new byte[65536];
                    for (int n = in.read(part); n >= 0; n = in.read(part)) out.write(part, 0, n);
                    session.fsync(out);
                }
                Intent result = new Intent(c, UpdateDone.class);
                session.commit(PendingIntent.getBroadcast(c, id, result, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
            } catch (IOException | RuntimeException e) {
                installer.abandonSession(id);
                throw e instanceof IOException ? (IOException) e : new IOException(e);
            }
        } catch (java.security.NoSuchAlgorithmException | PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        } finally {
            if (!apk.delete()) apk.deleteOnExit();
        }
    }

    private static final class NotFound extends IOException { NotFound() { super("not found"); } }

    private static String text(String url) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        get(url, out, MOST_TEXT);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    /** Only https and only GitHub, every redirect hop checked. */
    private static void get(String address, OutputStream out, int most) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop <= HOPS; hop++) {
            if (!trusted(url)) throw new IOException("Not a GitHub address");
            HttpURLConnection web = (HttpURLConnection) url.openConnection();
            try {
                web.setConnectTimeout(10_000); web.setReadTimeout(20_000);
                web.setInstanceFollowRedirects(false);
                web.setRequestProperty("User-Agent", "Mindbook");
                web.setRequestProperty("Accept", url.getHost().equals("api.github.com") ? "application/vnd.github+json" : "*/*");
                int code = web.getResponseCode();
                if (code / 100 == 3 && web.getHeaderField("Location") != null) { url = new URL(url, web.getHeaderField("Location")); continue; }
                if (code == 404) throw new NotFound();
                if (code != 200) throw new IOException("GitHub answered " + code);
                try (InputStream in = web.getInputStream()) {
                    byte[] part = new byte[32768];
                    int total = 0;
                    for (int n = in.read(part); n >= 0; n = in.read(part)) {
                        total += n;
                        if (total > most) throw new IOException("Answer too large");
                        out.write(part, 0, n);
                    }
                }
                return;
            } finally { web.disconnect(); }
        }
        throw new IOException("Too many redirects");
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.toString();
    }

    private static final class DigestOut extends OutputStream {
        private final OutputStream out;
        private final MessageDigest sha;
        DigestOut(OutputStream out, MessageDigest sha) { this.out = out; this.sha = sha; }
        @Override public void write(int b) throws IOException { out.write(b); sha.update((byte) b); }
        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); sha.update(b, off, len); }
    }
}
