package app.mindbook;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stays connected to the computer while the owner wants messages: one waiting request at a time (the server answers
 * when something changes, or after 25 s), then a sync. New Inbox notes become notifications; if an agent sent one,
 * the owner can answer from the notification and the answer goes straight to that agent.
 */
public final class Link extends Service {
    static final String MESSAGES = "messages", QUIET = "link";
    private static final Pattern REPLY_TO = Pattern.compile("<!-- reply-to: ([A-Za-z0-9:_-]+) -->");
    private volatile boolean running;
    private Thread worker;

    static void start(Context c) { c.startForegroundService(new Intent(c, Link.class)); }
    static void stop(Context c) { c.stopService(new Intent(c, Link.class)); }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(MESSAGES, "Messages from agents", NotificationManager.IMPORTANCE_HIGH));
        NotificationChannel quiet = new NotificationChannel(QUIET, "Connected to computer", NotificationManager.IMPORTANCE_MIN);
        quiet.setShowBadge(false);
        nm.createNotificationChannel(quiet);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        channels(this);
        Notification n = new Notification.Builder(this, QUIET).setSmallIcon(R.drawable.ic_inbox)
                .setContentTitle("Mindbook is listening for your agents").setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, Main.class), PendingIntent.FLAG_IMMUTABLE)).build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        if (!running) {
            running = true;
            worker = new Thread(this::loop, "mindbook-link");
            worker.start();
        }
        return START_STICKY;
    }

    private void loop() {
        String mark = "";
        while (running) {
            Sync sync = Sync.of(this);
            try {
                if (sync == null) { Thread.sleep(30000); continue; }
                String now = sync.waitFor(mark);
                if (!now.equals(mark)) {
                    List<String> arrived = sync.run();
                    for (String p : arrived) show(this, sync.store, p);
                    alerts(this, sync);
                    Main.refresh();
                    mark = now;
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                try { Thread.sleep(15000); } catch (InterruptedException stop) { return; } // computer off or out of reach: try again later
            }
        }
    }

    static void show(Context c, Store store, String path) {
        try {
            String text = store.text(path);
            String title = Store.title(path, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Matcher m = REPLY_TO.matcher(text);
            String body = REPLY_TO.matcher(text).replaceAll("").replaceFirst("^# [^\\n]*\\n+", "").trim();
            Intent open = new Intent(c, Main.class).putExtra("open", path);
            Notification.Builder b = new Notification.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_inbox)
                    .setContentTitle(title).setContentText(body).setStyle(new Notification.BigTextStyle().bigText(body)).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(c, path.hashCode(), open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            if (m.find()) {
                Intent reply = new Intent(c, Reply.class).putExtra("pane", m.group(1)).putExtra("id", path.hashCode());
                PendingIntent pi = PendingIntent.getBroadcast(c, path.hashCode(), reply, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                b.addAction(new Notification.Action.Builder(null, "Answer", pi)
                        .addRemoteInput(new RemoteInput.Builder(Reply.KEY).setLabel("Answer the agent").build()).build());
            }
            c.getSystemService(NotificationManager.class).notify(path.hashCode(), b.build());
        } catch (Exception ignored) { } // a note that cannot be read stays in the Inbox list
    }

    /** Agent alerts from the computer: one needs you (answer from the notification), one finished, an answer is ready. */
    static void alerts(Context c, Sync sync) {
        android.content.SharedPreferences prefs = c.getSharedPreferences(Sync.PREFS, 0);
        try {
            org.json.JSONObject term = new org.json.JSONObject(sync.get("/api/term"));
            long now = term.optLong("seq", 0), since = prefs.getLong("alertSeq", -1);
            if (since < 0 || now < since) { prefs.edit().putLong("alertSeq", now).apply(); return; } // first run or computer restarted
            if (now == since) return;
            org.json.JSONArray list = new org.json.JSONArray(sync.get("/api/events?since=" + since));
            prefs.edit().putLong("alertSeq", now).apply();
            for (int i = 0; i < list.length(); i++) {
                org.json.JSONObject e = list.getJSONObject(i);
                String kind = e.optString("kind"), agent = e.optString("agent"), what = e.optString("what"), pane = e.optString("pane");
                if (e.optBoolean("bot")) { // a bot made suggestions: one tap opens Bots
                    if (!kind.equals("needs")) continue;
                    int bid = ("bot" + e.optLong("seq")).hashCode();
                    Intent open = new Intent(c, Main.class).putExtra("view", "bots");
                    c.getSystemService(NotificationManager.class).notify(bid, new Notification.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_bots)
                            .setContentTitle(what).setContentText("Nothing happens until you say yes. Tap to look.").setAutoCancel(true)
                            .setContentIntent(PendingIntent.getActivity(c, bid, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build());
                    continue;
                }
                if (kind.equals("answer")) continue; // answers arrive as Inbox notes, already shown
                boolean needs = kind.equals("needs-you");
                if (!needs && !prefs.getBoolean("notifyFinished", true)) continue;
                int id = ("alert" + e.optLong("seq")).hashCode();
                Intent open = new Intent(c, Main.class).putExtra("pane", pane);
                Notification.Builder b = new Notification.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_agents)
                        .setContentTitle(needs ? agent + " needs you" : agent + " finished").setContentText(what).setAutoCancel(true)
                        .setContentIntent(PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
                if (!pane.isEmpty()) {
                    Intent reply = new Intent(c, Reply.class).putExtra("pane", pane).putExtra("id", id);
                    PendingIntent pi = PendingIntent.getBroadcast(c, id, reply, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    b.addAction(new Notification.Action.Builder(null, "Answer", pi)
                            .addRemoteInput(new RemoteInput.Builder(Reply.KEY).setLabel("Answer " + agent).build()).build());
                }
                c.getSystemService(NotificationManager.class).notify(id, b.build());
            }
        } catch (Exception ignored) { } // no Herdr on the computer, or out of reach: nothing to show
    }

    @Override public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
