package app.mindbook;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import org.json.JSONObject;

/** An answer typed into a message notification: sent to the agent that asked. */
public final class Reply extends BroadcastReceiver {
    static final String KEY = "answer";

    @Override public void onReceive(Context c, Intent intent) {
        Bundle in = RemoteInput.getResultsFromIntent(intent);
        CharSequence text = in == null ? null : in.getCharSequence(KEY);
        String pane = intent.getStringExtra("pane");
        int id = intent.getIntExtra("id", 0);
        if (text == null || pane == null) return;
        PendingResult done = goAsync();
        new Thread(() -> {
            String result;
            try {
                Sync sync = Sync.of(c);
                if (sync == null) throw new IllegalStateException("not linked");
                sync.post("/api/type", new JSONObject().put("pane", pane).put("text", text.toString()).put("enter", true));
                result = "Sent to the agent";
            } catch (Exception e) {
                result = "Not sent: " + e.getMessage();
            }
            c.getSystemService(NotificationManager.class).notify(id, new Notification.Builder(c, Link.MESSAGES)
                    .setSmallIcon(R.drawable.ic_inbox).setContentTitle(result).setContentText(text).setTimeoutAfter(8000).build());
            done.finish();
        }).start();
    }
}
