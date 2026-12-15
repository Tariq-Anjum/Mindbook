package app.mindbook;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Talks to the computer's Mindbook server and keeps the phone's copy in step with it.
 * The computer is the hub: each write says which version it was based on, so nothing is overwritten unseen; when both
 * sides changed a note, both versions are kept (the server writes ours next to it as a ".conflict-" copy).
 */
final class Sync {
    static final String PREFS = "mindbook";
    final String base, token;
    final Store store;

    private Sync(String base, String token, Store store) { this.base = base; this.token = token; this.store = store; }

    static Store store(Context c) { return new Store(c.getFilesDir()); }

    /** null until the phone is linked to a computer. */
    static Sync of(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, 0);
        String url = p.getString("url", ""), token = p.getString("token", "");
        return url.isEmpty() || token.isEmpty() ? null : new Sync(url, token, store(c));
    }

    /** Accepts the link the computer shows: http://HOST:4142/#t=TOKEN or mindbook://pair?u=http://HOST:4142&t=TOKEN. */
    static String link(Context c, String text) throws IOException {
        Uri u = Uri.parse(text.trim());
        String url, token;
        if ("mindbook".equals(u.getScheme())) { url = u.getQueryParameter("u"); token = u.getQueryParameter("t"); }
        else {
            String frag = u.getFragment() == null ? "" : u.getFragment();
            token = frag.startsWith("t=") ? frag.substring(2) : null;
            url = u.getScheme() + "://" + u.getEncodedAuthority();
        }
        if (url == null || token == null || !token.matches("[0-9a-f]{16,128}")) throw new IOException("That is not a Mindbook link");
        Uri parsed = Uri.parse(url);
        if (!"http".equals(parsed.getScheme()) || !allowed(parsed.getHost())) throw new IOException("Only this phone's own link or a Tailscale address can be used");
        c.getSharedPreferences(PREFS, 0).edit().putString("url", url).putString("token", token).apply();
        return url;
    }

    /** The same rule as the server: loopback (adb reverse) or Tailscale. Notes never go to a LAN or public address in clear text. */
    static boolean allowed(String host) {
        if (host == null) return false;
        if (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1")) return true;
        if (!host.matches("[0-9.]+|[0-9a-fA-F:\\[\\]]+")) return false; // only literal addresses, never a name that could resolve elsewhere
        try {
            byte[] a = InetAddress.getByName(host.replace("[", "").replace("]", "")).getAddress();
            if (a.length == 4) return (a[0] & 255) == 100 && (a[1] & 0xC0) == 64;
            return (a[0] & 255) == 0xfd && (a[1] & 255) == 0x7a && (a[2] & 255) == 0x11 && (a[3] & 255) == 0x5c && (a[4] & 255) == 0xa1 && (a[5] & 255) == 0xe0;
        } catch (IOException e) { return false; }
    }

    static final class HttpError extends IOException {
        final int code;
        HttpError(int code, String body) { super(message(body, code)); this.code = code; }
        private static String message(String body, int code) {
            try { return new JSONObject(body).getString("error"); } catch (Exception e) { return "server answered " + code; }
        }
    }

    static String q(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    byte[] call(String method, String path, byte[] body, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(5000);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("Authorization", "Bearer " + token);
        if (body != null) {
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) { out.write(body); }
        }
        int code = c.getResponseCode();
        try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
            byte[] data = in == null ? new byte[0] : Store.readAll(in);
            if (code >= 400) throw new HttpError(code, new String(data, StandardCharsets.UTF_8));
            return data;
        } finally { c.disconnect(); }
    }

    String get(String path) throws IOException { return new String(call("GET", path, null, 20000), StandardCharsets.UTF_8); }

    String post(String path, JSONObject body) throws IOException {
        return new String(call("POST", path, body.toString().getBytes(StandardCharsets.UTF_8), 20000), StandardCharsets.UTF_8);
    }

    /** Waits up to 25 s on the server for any change; returns the new change mark. */
    String waitFor(String mark) throws Exception {
        return new JSONObject(new String(call("GET", "/api/wait?since=" + q(mark), null, 40000), StandardCharsets.UTF_8)).getString("mark");
    }

    private static final Object LOCK = new Object();

    /** One sync round. Returns Inbox notes that arrived on this phone for the first time. */
    List<String> run() throws Exception {
        synchronized (LOCK) {
            Map<String, String> remote = new TreeMap<>();
            JSONArray files = new JSONArray(get("/api/files"));
            for (int i = 0; i < files.length(); i++) remote.put(files.getJSONObject(i).getString("path"), files.getJSONObject(i).getString("sha"));
            Map<String, String> local = store.scan(), seen = store.seen();
            boolean first = !store.synced(); // the first sync brings old messages too: do not ring for those
            TreeSet<String> all = new TreeSet<>(remote.keySet());
            all.addAll(local.keySet());
            all.addAll(seen.keySet());
            List<String> arrived = new ArrayList<>();
            for (String p : all) {
                String r = remote.get(p), l = local.get(p), b = seen.get(p);
                if (Objects.equals(l, r)) { if (r == null) seen.remove(p); else seen.put(p, r); continue; }
                if (l == null && r == null) { seen.remove(p); continue; }        // deleted on both sides
                if (Objects.equals(l, b)) {                                      // only the computer changed it
                    if (r == null) { store.remove(p); seen.remove(p); continue; }
                    if (pull(p, r, l, seen) && b == null && p.startsWith("Inbox/")) arrived.add(p);
                } else if (l == null) {                                          // deleted here
                    if (!Objects.equals(r, b)) { pull(p, r, null, seen); continue; } // ...but changed there: keep theirs
                    try { call("DELETE", "/api/file?path=" + q(p) + "&base=" + q(b), null, 20000); seen.remove(p); }
                    catch (HttpError e) { if (e.code != 409) throw e; }          // changed meanwhile: next round restores it
                } else {                                                         // changed here (maybe there too): send ours
                    byte[] mine = store.read(p);
                    String from = r == null || b == null ? "" : b;               // deleted there: put it back; new on both: server keeps both
                    JSONObject res = new JSONObject(new String(call("PUT", "/api/file?path=" + q(p) + "&base=" + q(from), mine, 20000), StandardCharsets.UTF_8));
                    String side = res.optString("conflict", "");
                    if (side.isEmpty() || res.isNull("conflict")) { seen.put(p, Store.sha(mine)); continue; }
                    store.write(side, mine);                                     // both kept: ours under the conflict name, theirs at p
                    seen.put(side, Store.sha(mine));
                    if (r != null) pull(p, r, Store.sha(mine), seen); else seen.remove(p);
                }
            }
            store.saveSeen(seen);
            if (first) arrived.clear();
            return arrived;
        }
    }

    /** Takes the computer's version, unless either side changed meanwhile (then the next round sorts it out). */
    private boolean pull(String p, String sha, String local, Map<String, String> seen) throws IOException {
        byte[] data = call("GET", "/api/file?path=" + q(p), null, 20000);
        if (!Store.sha(data).equals(sha) || !store.writeIf(p, data, local)) return false;
        seen.put(p, sha);
        return true;
    }
}
