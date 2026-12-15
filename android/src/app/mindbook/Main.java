package app.mindbook;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** One screen, built in code: wallpaper, a solid sheet for content, glass dock at the bottom (thumb zone). */
public final class Main extends Activity {
    private static final int TEXT = 0xFFF1F5F9, MUTED = 0xFFCBD5E1, PRIMARY = 0xFF8AB4FF, ON_PRIMARY = 0xFF0B1020;
    private static volatile Main shown;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Store store;
    private SharedPreferences prefs;
    private FrameLayout root, page;
    private ImageView wall;
    private LinearLayout dock;
    private String view = "home", note, noteSha, agent, agentTitle, status = "", place, folder = "", viewRoot, viewPath;
    private boolean dirty;
    private EditText editor;
    private TextView where, state;
    private final Runnable save = this::saveNote, poll = this::pollAgent;
    private int barTop, barBottom;

    static void refresh() { Main m = shown; if (m != null) m.runOnUiThread(m::reload); }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = Sync.store(this);
        prefs = getSharedPreferences(Sync.PREFS, 0);
        Glass.black = prefs.getBoolean("black", false);
        Link.channels(this);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        else getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        root = new FrameLayout(this);
        wall = new ImageView(this);
        wall.setScaleType(ImageView.ScaleType.FIT_XY);
        root.addView(wall, new FrameLayout.LayoutParams(-1, -1));
        page = new FrameLayout(this);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setPadding(dp(8), dp(6), dp(8), dp(6));
        String[][] items = {{"home", "Home"}, {"notes", "Files"}, {"search", "Search"}, {"agents", "Agents"}, {"inbox", "Inbox"}};
        int[] icons = {R.drawable.ic_home, R.drawable.ic_notes, R.drawable.ic_search, R.drawable.ic_agents, R.drawable.ic_inbox};
        for (int i = 0; i < items.length; i++) {
            ImageButton b = new ImageButton(this);
            b.setImageResource(icons[i]);
            b.setContentDescription(items[i][1]);
            b.setTag(items[i][0]);
            String target = items[i][0];
            b.setOnClickListener(v -> show(target));
            dock.addView(b, new LinearLayout.LayoutParams(dp(56), dp(56)));
        }
        Glass.dress(dock, 32, .05f);
        FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(dock, dl);
        root.setOnApplyWindowInsetsListener((v, ins) -> { insets(ins); return ins; });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> { if (r - l != or - ol || b - t != ob - ot) wallpaper(); });
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        if (prefs.getBoolean("listen", false)) Link.start(this);
        if (!hasTailscale() && !prefs.getBoolean("askedTailscale", false)) {
            prefs.edit().putBoolean("askedTailscale", true).apply();
            new AlertDialog.Builder(this).setTitle("Add-on: Tailscale")
                    .setMessage("Mindbook talks to your computer through Tailscale, a free app that links your own devices privately and "
                            + "encrypted, at home or away. Install it on this phone and your computer, signed in to the same account. "
                            + "Your notes never pass through Tailscale's servers.\n\nYou can also do this later in Settings.")
                    .setPositiveButton("Get Tailscale", (d, w) -> getTailscale()).setNegativeButton("Later", null).show();
        }
        show("home");
        handle(getIntent());
    }

    private void wallpaper() {
        int w = root.getWidth(), h = root.getHeight();
        if (w == 0 || h == 0) return;
        Glass.backdrop = new Glass.Backdrop(Scene.draw(w / 2, h / 2)); // half size: it is blurred or under glass anyway
        wall.setImageBitmap(Glass.black ? null : Glass.backdrop.sharp);
        wall.setBackgroundColor(Color.BLACK);
        root.invalidate();
        dock.invalidate();
    }

    private void insets(WindowInsets ins) {
        int top, bottom, ime = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top = bars.top; bottom = bars.bottom;
            ime = ins.getInsets(WindowInsets.Type.ime()).bottom;
        } else { top = ins.getSystemWindowInsetTop(); bottom = ins.getSystemWindowInsetBottom(); }
        barTop = top; barBottom = bottom;
        boolean typing = ime > bottom;
        dock.setVisibility(typing ? View.GONE : View.VISIBLE);
        ((FrameLayout.LayoutParams) dock.getLayoutParams()).bottomMargin = bottom + dp(12);
        page.setPadding(0, top, 0, typing ? ime : bottom + dp(84));
        dock.requestLayout();
    }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); handle(intent); }

    private void handle(Intent i) {
        if (i == null) return;
        if (Intent.ACTION_VIEW.equals(i.getAction()) && i.getData() != null) link(i.getData().toString());
        else if (Intent.ACTION_SEND.equals(i.getAction()) && i.getStringExtra(Intent.EXTRA_TEXT) != null) {
            String text = i.getStringExtra(Intent.EXTRA_TEXT), subject = i.getStringExtra(Intent.EXTRA_SUBJECT);
            try { openNote(store.add("Notes", subject != null ? subject : "Shared", text + "\n")); syncSoon(); }
            catch (Exception e) { toast("Could not save: " + e.getMessage()); }
        } else if (i.getStringExtra("open") != null) openNote(i.getStringExtra("open"));
        setIntent(new Intent());
    }

    private void link(String text) {
        try { toast("Linked to " + Sync.link(this, text)); syncSoon(); show("home"); }
        catch (Exception e) { toast(e.getMessage()); }
    }

    @Override protected void onResume() {
        super.onResume();
        shown = this;
        syncSoon();
        if ("agent".equals(view)) pollAgent();
        if (Update.due()) checkUpdate(false);
    }

    /** GitHub releases: offer a newer Mindbook; byHand also reports "newest" and errors. */
    private void checkUpdate(boolean byHand) {
        io.execute(() -> {
            try {
                Update.Release r = Update.check(this);
                ui.post(() -> {
                    if (r == null) { if (byHand) toast("You have the newest Mindbook (" + Update.version(this) + ")"); return; }
                    new AlertDialog.Builder(this).setTitle("Mindbook " + r.version + " is ready")
                            .setMessage(r.notes.isEmpty() ? "A newer version is on GitHub." : r.notes)
                            .setPositiveButton("Install", (d, w) -> installUpdate(r)).setNegativeButton("Later", null).show();
                });
            } catch (Exception e) { if (byHand) ui.post(() -> toast("Could not check for updates: " + e.getMessage())); }
        });
    }

    private static final String TAILSCALE = "com.tailscale.ipn";

    private boolean hasTailscale() {
        try { getPackageManager().getPackageInfo(TAILSCALE, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    /** The Play Store page, or the web page when there is no store app. */
    private void getTailscale() {
        try { startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=" + TAILSCALE))); }
        catch (android.content.ActivityNotFoundException e) {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://tailscale.com/download/android")));
        }
    }

    private void installUpdate(Update.Release r) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + getPackageName())));
            toast("Allow Mindbook to install updates, then come back and tap Install again.");
            return;
        }
        toast("Downloading Mindbook " + r.version + "…");
        io.execute(() -> {
            try { Update.install(this, r); }
            catch (Exception e) { ui.post(() -> toast("Update not installed: " + e.getMessage())); }
        });
    }
    @Override protected void onPause() { super.onPause(); saveNote(); shown = null; ui.removeCallbacks(poll); }

    /** Back goes up one step: a file to its folder, a folder to its parent, any screen to Home, Home leaves the app. */
    private void back() {
        switch (view) {
            case "note": saveNote(); place = "notes"; folder = parent(note); show("notes"); break;
            case "view": show("notes"); break;
            case "notes": up(); break;
            case "agent": show("agents"); break;
            case "home": moveTaskToBack(true); break;
            default: show("home");
        }
    }

    @Override public void onBackPressed() { back(); }

    // ---------- sync ----------
    private void syncSoon() {
        io.execute(() -> {
            Sync s = Sync.of(this);
            if (s == null) { status = "Not linked to your computer yet"; ui.post(this::reload); return; }
            try { s.run(); status = "In step with your computer"; }
            catch (Sync.HttpError e) { status = "Your computer said: " + e.getMessage(); }
            catch (Exception e) { status = "Computer out of reach: notes are kept here"; }
            ui.post(this::reload);
        });
    }

    /** Redraw lists after a sync, but never under the user's typing. */
    private void reload() {
        if (view.equals("note")) { if (!dirty) refreshNote(); }
        else if (!view.equals("agent")) show(view);
    }

    /** A note open but untouched follows the computer's newer version. */
    private void refreshNote() {
        try {
            byte[] data = store.read(note);
            if (Store.sha(data).equals(noteSha)) return;
            int at = editor.getSelectionStart();
            noteSha = Store.sha(data);
            editor.setText(new String(data, StandardCharsets.UTF_8));
            dirty = false;
            ui.removeCallbacks(save);
            state.setText("Updated from your computer");
            if (state.getTag() instanceof View) ((View) state.getTag()).setAlpha(.5f);
            editor.setSelection(Math.min(Math.max(0, at), editor.length()));
        } catch (Exception ignored) { } // gone or unreadable: the next save writes it back as ours
    }

    // ---------- building blocks ----------
    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    private TextView pill(String s, boolean primary, View.OnClickListener click) {
        TextView t = text(s, 16, primary ? ON_PRIMARY : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(48));
        t.setPadding(dp(20), 0, dp(20), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(999));
        if (primary) bg.setColor(PRIMARY); else { bg.setColor(0x14FFFFFF); bg.setStroke(dp(1), 0x5CF1F5F9); }
        t.setBackground(bg);
        t.setOnClickListener(click);
        return t;
    }

    private View row(String title, String meta, String badge, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(56));
        r.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(title, 16, TEXT, true);
        t.setMaxLines(2);
        words.addView(t);
        if (meta != null && !meta.isEmpty()) { TextView m = text(meta, 13, MUTED, false); m.setMaxLines(3); words.addView(m); }
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (badge != null) {
            TextView b = text(badge, 12, badge.equals("working") ? 0xFFFBBF24 : badge.equals("blocked") ? 0xFFFF8A8A : 0xFF4ADE80, true);
            b.setPadding(dp(10), dp(3), dp(10), dp(3));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(999)); bg.setStroke(dp(1), b.getCurrentTextColor());
            b.setBackground(bg);
            r.addView(b);
        }
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        r.setBackgroundResource(tv.resourceId);
        r.setOnClickListener(click);
        return r;
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(0x24F1F5F9);
        d.setLayoutParams(new LinearLayout.LayoutParams(-1, Math.max(1, dp(.5f))));
        return d;
    }

    /** A solid surface for content (verre: glass only on chrome). Returns the column to fill. */
    private LinearLayout sheet(String title) {
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.VERTICAL);
        s.setPadding(dp(20), dp(20), dp(20), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(28));
        bg.setColor(Glass.black ? 0xFF0A0C14 : 0xF2161C30);
        bg.setStroke(dp(1), 0x33FFFFFF);
        s.setBackground(bg);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
        lp.setMargins(dp(12), dp(12), dp(12), dp(4));
        page.addView(s, lp);
        if (title != null) { TextView h = text(title, 28, TEXT, true); h.setPadding(dp(4), 0, 0, dp(12)); s.addView(h); }
        return s;
    }

    private LinearLayout scrollList(LinearLayout parent) {
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        parent.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        return list;
    }

    /** The computer answered with a refusal, or could not be reached at all: say which. */
    static String why(Exception e) {
        return e instanceof Sync.HttpError ? "Your computer said: " + e.getMessage() : "Computer out of reach. Is it on, with Tailscale connected?";
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- screens ----------
    void show(String v) {
        if (!v.equals("note")) saveNote();
        ui.removeCallbacks(poll);
        view = v;
        page.removeAllViews();
        for (int i = 0; i < dock.getChildCount(); i++) {
            ImageButton b = (ImageButton) dock.getChildAt(i);
            boolean on = b.getTag().equals(v) || (v.equals("agent") && b.getTag().equals("agents")) || ((v.equals("note") || v.equals("view")) && b.getTag().equals("notes"));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(on ? TEXT : Color.TRANSPARENT);
            b.setBackground(bg);
            b.setColorFilter(on ? ON_PRIMARY : TEXT);
        }
        switch (v) {
            case "notes": notes(); break;
            case "search": search(); break;
            case "agents": agents(); break;
            case "agent": agent(); break;
            case "inbox": inbox(); break;
            case "settings": settings(); break;
            case "note": editor(); break;
            case "view": viewer(); break;
            default: home();
        }
    }

    private List<Store.Note> all() {
        try { return store.notes(); } catch (Exception e) { return new ArrayList<>(); }
    }

    private void home() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(24), dp(12), dp(24), dp(12));
        page.addView(col, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.END);
        ImageButton more = new ImageButton(this);
        more.setImageResource(R.drawable.ic_more);
        more.setContentDescription("Settings");
        more.setOnClickListener(x -> show("settings"));
        Glass.dress(more, 24, .05f);
        top.addView(more, new LinearLayout.LayoutParams(dp(56), dp(48)));
        col.addView(top);
        TextClock date = new TextClock(this);
        date.setFormat12Hour("EEEE d MMMM"); date.setFormat24Hour("EEEE d MMMM");
        TextClock time = new TextClock(this);
        time.setFormat12Hour("h:mm"); time.setFormat24Hour("HH:mm");
        for (TextView t : new TextView[]{date, time}) { t.setTextColor(Color.WHITE); t.setShadowLayer(dp(8), 0, dp(1), 0x73000000); }
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22); date.setTypeface(Typeface.DEFAULT_BOLD);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 84); time.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        col.addView(date); col.addView(time);
        List<Store.Note> notes = all();
        long unread = notes.stream().filter(n -> n.path.startsWith("Inbox/")).count();
        TextView st = text(unread > 0 ? unread + (unread == 1 ? " message from your agents" : " messages from your agents") : status.isEmpty() ? "All quiet" : status, 18, Color.WHITE, false);
        st.setShadowLayer(dp(8), 0, dp(1), 0x73000000);
        if (unread > 0) st.setOnClickListener(x -> show("inbox"));
        col.addView(st);
        col.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
        notes.removeIf(n -> n.path.startsWith("Inbox/"));
        notes.sort(Comparator.comparingLong((Store.Note n) -> n.mtime).reversed());
        if (notes.isEmpty()) return;
        TextView label = text("RECENT", 13, Color.WHITE, true);
        label.setLetterSpacing(.12f);
        label.setPadding(dp(6), 0, 0, dp(8));
        col.addView(label);
        GridLayout shelf = new GridLayout(this);
        shelf.setColumnCount(2);
        shelf.setPadding(dp(8), dp(8), dp(8), dp(8));
        Glass.dress(shelf, 28, 0);
        for (Store.Note n : notes.subList(0, Math.min(4, notes.size()))) {
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setPadding(dp(14), dp(12), dp(14), dp(12));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(20)); bg.setColor(0x1AFFFFFF); bg.setStroke(dp(1), 0x47FFFFFF);
            tile.setBackground(bg);
            TextView t = text(n.title, 15, TEXT, true); t.setMaxLines(2);
            tile.addView(t, new LinearLayout.LayoutParams(-1, 0, 1));
            tile.addView(text(n.path.contains("/") ? n.path.substring(0, n.path.indexOf('/')) : "Notes", 12, MUTED, false));
            tile.setOnClickListener(x -> openNote(n.path));
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f));
            lp.width = 0; lp.height = dp(96);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            shelf.addView(tile, lp);
        }
        col.addView(shelf, new LinearLayout.LayoutParams(-1, -2));
    }

    // ---------- files ----------
    /** Friendly names for common read-only folders; the computer decides which ones exist (~/.config/mindbook/roots). */
    private static final String[][] NAMES = {
            {"notes", "My notes"}, {"brain", "Brain (memory)"}, {"policy", "Policy and rules"}, {"docs", "Docs"},
            {"prompts", "Prompt log"}, {"claude", "Claude sessions"}, {"codex", "Codex sessions"}, {"pi", "Pi sessions"}};

    private static String label(String root) {
        for (String[] p : NAMES) if (p[0].equals(root)) return p[1];
        return root.isEmpty() ? root : Character.toUpperCase(root.charAt(0)) + root.substring(1);
    }

    /** A row with an icon in front: folders and files. */
    private View item(int icon, String title, String meta, View.OnClickListener click) {
        LinearLayout r = (LinearLayout) row(title, meta, null, click);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(PRIMARY);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(24), dp(24));
        lp.rightMargin = dp(16);
        r.addView(i, 0, lp);
        return r;
    }

    /** Top bar: a back pill, the title, and room on the right for actions. */
    private LinearLayout bar(LinearLayout s, String back, Runnable onBack, String title) {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        if (back != null) bar.addView(pill("‹ " + back, false, x -> onBack.run()));
        TextView t = text(title, back == null ? 28 : 18, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(dp(back == null ? 4 : 12), 0, dp(8), 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        s.addView(bar);
        return bar;
    }

    private static String parent(String folder) { return folder.contains("/") ? folder.substring(0, folder.lastIndexOf('/')) : ""; }
    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static String join(String folder, String name) { return folder.isEmpty() ? name : folder + "/" + name; }

    /** Places, then folders and files: My notes from this phone, the rest read live from the computer. */
    private void notes() {
        LinearLayout s = sheet(null);
        if (place == null) {
            bar(s, null, null, "Files");
            LinearLayout list = scrollList(s);
            list.addView(item(R.drawable.ic_notes, "My notes", "On this phone and your computer. You can edit these.", x -> open("notes", "")));
            Sync sync = Sync.of(this);
            TextView h = text(sync != null ? "ON YOUR COMPUTER (read only)" : "Link your computer in Settings to see its folders", 12, MUTED, true);
            h.setPadding(dp(16), dp(20), 0, dp(6));
            list.addView(h);
            if (sync == null) return;
            io.execute(() -> {
                try {
                    JSONArray roots = new JSONObject(sync.get("/api/info")).optJSONArray("roots");
                    ui.post(() -> {
                        if (!view.equals("notes") || place != null || roots == null) return;
                        for (int i = 0; i < roots.length(); i++) {
                            String r = roots.optString(i);
                            list.addView(item(R.drawable.ic_notes, label(r), null, x -> open(r, "")));
                        }
                        if (roots.length() == 0) list.addView(text("None shared. Add folders on the computer in ~/.config/mindbook/roots.", 14, MUTED, false));
                    });
                } catch (Exception e) { ui.post(() -> { if (view.equals("notes") && place == null) list.addView(text(why(e), 14, MUTED, false)); }); }
            });
            return;
        }
        String title = folder.isEmpty() ? label(place) : name(folder);
        LinearLayout top = bar(s, folder.isEmpty() ? "Files" : name(parent(folder)).isEmpty() ? label(place) : name(parent(folder)), this::up, title);
        LinearLayout list = scrollList(s);
        if (place.equals("notes")) {
            top.addView(pill("New", true, x -> newNote()));
            java.util.TreeSet<String> dirs = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            List<Store.Note> files = new ArrayList<>();
            String prefix = folder.isEmpty() ? "" : folder + "/";
            for (Store.Note n : all()) {
                if (!n.path.startsWith(prefix)) continue;
                String rest = n.path.substring(prefix.length());
                if (rest.contains("/")) dirs.add(rest.substring(0, rest.indexOf('/'))); else files.add(n);
            }
            files.sort(Comparator.comparingLong((Store.Note n) -> n.mtime).reversed());
            for (String d : dirs) list.addView(item(R.drawable.ic_notes, d, null, x -> open("notes", join(folder, d))));
            for (Store.Note n : files) list.addView(item(R.drawable.ic_note, n.title, DateUtils.getRelativeTimeSpanString(n.mtime).toString(), x -> openNote(n.path)));
            if (dirs.isEmpty() && files.isEmpty()) list.addView(text("Nothing here yet. Tap New to write a note.", 15, MUTED, false));
            return;
        }
        Sync sync = Sync.of(this);
        if (sync == null) return;
        list.addView(text("Opening…", 15, MUTED, false));
        String root = place, at = folder;
        io.execute(() -> {
            try {
                JSONArray a = new JSONArray(sync.get("/api/tree?root=" + Sync.q(root) + "&path=" + Sync.q(at)));
                ui.post(() -> {
                    if (!view.equals("notes") || !root.equals(place) || !at.equals(folder)) return;
                    list.removeAllViews();
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject e = a.optJSONObject(i);
                        String n = e.optString("name"), path = join(at, n);
                        if (e.optBoolean("dir")) list.addView(item(R.drawable.ic_notes, n, null, x -> open(root, path)));
                        else list.addView(item(R.drawable.ic_note, n, size(e.optLong("size")) + " · " + DateUtils.getRelativeTimeSpanString(e.optLong("mtime") * 1000), x -> view(root, path)));
                    }
                    if (a.length() == 0) list.addView(text("This folder is empty.", 15, MUTED, false));
                });
            } catch (Exception e) { ui.post(() -> { list.removeAllViews(); list.addView(text(why(e), 15, MUTED, false)); }); }
        });
    }

    private static String size(long b) { return b < 1024 ? b + " B" : b < 1 << 20 ? (b >> 10) + " KB" : String.format(Locale.ROOT, "%.1f MB", b / 1048576.0); }

    private void open(String root, String at) { place = root; folder = at; show("notes"); }

    /** One level up: folder, then place list. */
    private void up() {
        if (place == null) { show("home"); return; }
        if (folder.isEmpty()) place = null; else folder = parent(folder);
        show("notes");
    }

    private void newNote() {
        EditText name = new EditText(this);
        name.setHint("Title");
        new AlertDialog.Builder(this).setTitle("New note").setView(name)
                .setPositiveButton("Create", (d, w) -> {
                    String t = name.getText().toString().trim();
                    try { openNote(store.add(folder.isEmpty() ? "Notes" : folder, t.isEmpty() ? "Note" : t, "")); syncSoon(); }
                    catch (Exception e) { toast(e.getMessage()); }
                }).setNegativeButton("Cancel", null).show();
    }

    void openNote(String path) { note = path; show("note"); }

    private void view(String root, String path) { viewRoot = root; viewPath = path; show("view"); }

    /** A computer file, read only, with ways to keep a copy. */
    private void viewer() {
        LinearLayout s = sheet(null);
        LinearLayout top = bar(s, folder.isEmpty() ? label(viewRoot) : name(folder), () -> show("notes"), name(viewPath));
        TextView body = text("Opening…", 13, TEXT, false);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, 0, 1);
        lp.topMargin = dp(12);
        s.addView(sv, lp);
        Sync sync = Sync.of(this);
        if (sync == null) return;
        String root = viewRoot, path = viewPath;
        io.execute(() -> {
            byte[] data;
            String shown;
            try { data = sync.call("GET", "/api/read?root=" + Sync.q(root) + "&path=" + Sync.q(path), null, 30000); shown = new String(data, StandardCharsets.UTF_8); }
            catch (Exception e) { data = null; shown = why(e); }
            byte[] got = data;
            String text = shown;
            ui.post(() -> {
                if (!view.equals("view")) return;
                body.setText(text);
                if (got != null) top.addView(more(name(path), got, () -> {
                    try { openNote(store.add("Notes", name(path).replaceAll("\\.[^.]+$", ""), text)); syncSoon(); toast("Copied into My notes"); }
                    catch (Exception e) { toast(e.getMessage()); }
                }, null));
            });
        });
    }

    /** The ⋯ menu: save a copy to the phone's storage, share, and the screen's own extra action. */
    private ImageButton more(String fileName, byte[] data, Runnable copyToNotes, Runnable trash) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(R.drawable.ic_more);
        b.setContentDescription("More");
        b.setColorFilter(TEXT);
        b.setBackground(null);
        b.setMinimumWidth(dp(48)); b.setMinimumHeight(dp(48));
        b.setOnClickListener(x -> {
            List<String> labels = new ArrayList<>(java.util.Arrays.asList("Save a copy to phone", "Share"));
            if (copyToNotes != null) labels.add("Copy into My notes");
            if (trash != null) labels.add("Move to trash");
            new AlertDialog.Builder(this).setItems(labels.toArray(new String[0]), (d, which) -> {
                byte[] now = data != null ? data : editor.getText().toString().getBytes(StandardCharsets.UTF_8);
                switch (labels.get(which)) {
                    case "Save a copy to phone": export(fileName, now); break;
                    case "Share":
                        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, fileName).putExtra(Intent.EXTRA_TEXT, new String(now, StandardCharsets.UTF_8)), "Share"));
                        break;
                    case "Copy into My notes": copyToNotes.run(); break;
                    default: trash.run();
                }
            }).show();
        });
        return b;
    }

    private byte[] exportData;

    /** Android's own "save as" picker: Downloads, Documents, a USB stick or a cloud drive. */
    private void export(String fileName, byte[] data) {
        exportData = data;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime(fileName)).putExtra(Intent.EXTRA_TITLE, fileName), 7);
    }

    /** The file's own type, so Android keeps "notes.md" instead of renaming it "notes.md.txt". */
    private static String mime(String fileName) {
        String ext = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        String type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return type != null ? type : ext.equals("md") ? "text/markdown" : "application/octet-stream";
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 7 || result != RESULT_OK || data == null || data.getData() == null || exportData == null) return;
        try (java.io.OutputStream out = getContentResolver().openOutputStream(data.getData())) {
            out.write(exportData);
            toast("Saved a copy");
        } catch (Exception e) { toast("Not saved: " + e.getMessage()); }
        exportData = null;
    }

    private void editor() {
        LinearLayout s = sheet(null);
        String back = parent(note).isEmpty() ? "My notes" : name(parent(note));
        String heading;
        try { heading = Store.title(note, store.read(note)); } catch (Exception e) { heading = name(note); }
        LinearLayout top = bar(s, back, () -> { saveNote(); place = "notes"; folder = parent(note); show("notes"); }, heading);
        TextView saveBtn = pill("Save", true, x -> { saveNote(); });
        top.addView(saveBtn);
        top.addView(more(name(note), null, null, () -> new AlertDialog.Builder(this).setMessage("Move this note to the trash? You can get it back on your computer.")
                .setPositiveButton("Move to trash", (d, w) -> {
                    try { store.remove(note); syncSoon(); toast("Moved to trash"); dirty = false; place = "notes"; folder = parent(note); show("notes"); }
                    catch (Exception e) { toast(e.getMessage()); }
                }).setNegativeButton("Cancel", null).show()));
        state = text("", 12, MUTED, false);
        state.setPadding(dp(4), dp(10), 0, dp(4));
        s.addView(state);
        where = state;
        editor = new EditText(this);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextColor(TEXT);
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        editor.setLineSpacing(0, 1.35f);
        editor.setBackground(null);
        editor.setInputType(EditorInfo.TYPE_CLASS_TEXT | EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE | EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES);
        try { byte[] data = store.read(note); noteSha = Store.sha(data); editor.setText(new String(data, StandardCharsets.UTF_8)); state.setText("Saved · " + note); }
        catch (Exception e) { state.setText("Could not open: " + e.getMessage()); editor.setEnabled(false); }
        dirty = false;
        saveBtn.setAlpha(.5f);
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            public void onTextChanged(CharSequence c, int a, int b, int d) { }
            public void afterTextChanged(Editable e) { dirty = true; saveBtn.setAlpha(1f); state.setText("Not saved yet · saves by itself in a moment"); ui.removeCallbacks(save); ui.postDelayed(save, 1500); }
        });
        state.setTag(saveBtn);
        s.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void saveNote() {
        ui.removeCallbacks(save);
        if (!dirty || editor == null || note == null) return;
        try {
            byte[] data = editor.getText().toString().getBytes(StandardCharsets.UTF_8);
            if (!store.writeIf(note, data, noteSha)) {   // the computer changed this note while it was open: keep both
                note = Store.conflictName(note);
                store.write(note, data);
                toast("This note changed on your computer too. Your text is kept as a separate copy.");
            }
            noteSha = Store.sha(data);
            dirty = false;
            state.setText("Saved · " + note);
            if (state.getTag() instanceof View) ((View) state.getTag()).setAlpha(.5f);
            syncSoon();
        } catch (Exception e) { toast("Not saved: " + e.getMessage()); }
    }

    private void search() {
        LinearLayout s = sheet("Search");
        EditText q = new EditText(this);
        q.setHint("Notes, memory, agent sessions");
        q.setTextColor(TEXT); q.setHintTextColor(MUTED);
        q.setSingleLine(true);
        q.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        s.addView(q);
        LinearLayout list = scrollList(s);
        q.setOnEditorActionListener((v, action, ev) -> {
            String words = q.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            if (words.isEmpty()) return true;
            for (Store.Note n : all()) {
                try {
                    String body = store.text(n.path), low = body.toLowerCase(Locale.ROOT);
                    int at = low.indexOf(words);
                    if (at < 0 && !n.title.toLowerCase(Locale.ROOT).contains(words)) continue;
                    String around = at < 0 ? "" : body.substring(Math.max(0, at - 60), Math.min(body.length(), at + 90)).replace('\n', ' ');
                    list.addView(row(n.title, around, "here", x -> openNote(n.path)));
                } catch (Exception ignored) { }
            }
            Sync sync = Sync.of(this);
            if (sync != null) io.execute(() -> {
                try {
                    JSONArray hits = new JSONArray(sync.get("/api/search?q=" + Sync.q(words)));
                    ui.post(() -> {
                        for (int i = 0; i < hits.length(); i++) {
                            JSONObject h = hits.optJSONObject(i);
                            String root = h.optString("root"), path = h.optString("path");
                            if (root.equals("notes")) continue; // already listed from this phone's copy
                            list.addView(row(path.substring(path.lastIndexOf('/') + 1), h.optString("text"), root, x -> { place = root; folder = parent(path); view(root, path); }));
                        }
                    });
                } catch (Exception e) { ui.post(() -> list.addView(text("Computer out of reach: showing this phone's notes only.", 13, MUTED, false))); }
            });
            return true;
        });
        q.requestFocus();
    }

    private void agents() {
        LinearLayout s = sheet("Agents");
        LinearLayout list = scrollList(s);
        Sync sync = Sync.of(this);
        if (sync == null) { list.addView(text("Link this phone to your computer in Settings (the ⋯ button on Home).", 15, MUTED, false)); return; }
        list.addView(text("Asking your computer…", 15, MUTED, false));
        io.execute(() -> {
            try {
                JSONArray a = new JSONArray(sync.get("/api/agents"));
                ui.post(() -> {
                    if (!view.equals("agents")) return;
                    list.removeAllViews();
                    for (int i = 0; i < a.length(); i++) {
                        JSONObject x = a.optJSONObject(i);
                        String pane = x.optString("pane"), title = x.optString("title", x.optString("agent"));
                        list.addView(row(title, x.optString("task"), x.optString("status"), v -> { agent = pane; agentTitle = title; show("agent"); }));
                        list.addView(divider());
                    }
                });
            } catch (Exception e) { ui.post(() -> { list.removeAllViews(); list.addView(text(why(e), 15, MUTED, false)); }); }
        });
    }

    private TextView screen;

    private void agent() {
        LinearLayout s = sheet(null);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(pill("Agents", false, x -> show("agents")));
        TextView name = text("  " + agentTitle, 16, TEXT, true);
        name.setSingleLine(true);
        bar.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        s.addView(bar);
        ScrollView sv = new ScrollView(this);
        screen = text("…", 12, TEXT, false);
        screen.setTypeface(Typeface.MONOSPACE);
        screen.setTextIsSelectable(true);
        sv.addView(screen);
        sv.setTag("scroll");
        s.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout composer = new LinearLayout(this);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(14), dp(4), dp(6), dp(4));
        Glass.dress(composer, 26, .25f);
        EditText ask = new EditText(this);
        ask.setHint("Message this agent");
        ask.setTextColor(TEXT); ask.setHintTextColor(MUTED);
        ask.setBackground(null);
        ask.setMaxLines(5);
        composer.addView(ask, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton send = new ImageButton(this);
        send.setImageResource(R.drawable.ic_send);
        send.setContentDescription("Send");
        send.setColorFilter(ON_PRIMARY);
        GradientDrawable round = new GradientDrawable(); round.setShape(GradientDrawable.OVAL); round.setColor(PRIMARY);
        send.setBackground(round);
        composer.addView(send, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = dp(8);
        s.addView(composer, cl);
        send.setOnClickListener(x -> {
            String msg = ask.getText().toString().trim();
            Sync sync = Sync.of(this);
            if (msg.isEmpty() || sync == null) return;
            send.setEnabled(false);
            io.execute(() -> {
                String result;
                try { sync.post("/api/agent", new JSONObject().put("pane", agent).put("text", msg)); result = null; }
                catch (Exception e) { result = e.getMessage(); }
                String r = result;
                ui.post(() -> { send.setEnabled(true); if (r == null) { ask.setText(""); toast("Sent"); ui.postDelayed(poll, 1500); } else toast("Not sent: " + r); });
            });
        });
        pollAgent();
    }

    /** Reads the agent's screen every 4 s, only while this screen is open and the app is in front. */
    private void pollAgent() {
        ui.removeCallbacks(poll);
        Sync sync = Sync.of(this);
        if (!view.equals("agent") || sync == null || shown != this) return;
        String pane = agent;
        io.execute(() -> {
            String out;
            try { out = sync.get("/api/agent?pane=" + Sync.q(pane)); } catch (Exception e) { out = why(e); }
            String o = out.replaceAll("\\s+$", "");
            ui.post(() -> {
                if (!view.equals("agent") || screen == null) return;
                if (!o.contentEquals(screen.getText())) {   // unchanged screen: leave everything where it is
                    ScrollView sv = (ScrollView) screen.getParent();
                    boolean atEnd = sv.getScrollY() + sv.getHeight() >= screen.getHeight() - dp(40);
                    int y = sv.getScrollY();
                    screen.setText(o);
                    sv.post(() -> { if (atEnd) sv.fullScroll(View.FOCUS_DOWN); else sv.scrollTo(0, y); });
                }
                ui.postDelayed(poll, 4000);
            });
        });
    }

    private void inbox() {
        LinearLayout s = sheet("Inbox");
        s.addView(text("Messages your agents left for you.", 14, MUTED, false));
        LinearLayout list = scrollList(s);
        List<Store.Note> notes = all();
        notes.removeIf(n -> !n.path.startsWith("Inbox/"));
        notes.sort(Comparator.comparingLong((Store.Note n) -> n.mtime).reversed());
        for (Store.Note n : notes) { list.addView(row(n.title, DateUtils.getRelativeTimeSpanString(n.mtime).toString(), null, x -> openNote(n.path))); list.addView(divider()); }
        if (notes.isEmpty()) list.addView(text("No messages.", 16, MUTED, false));
    }

    private void settings() {
        LinearLayout s = sheet("Settings");
        LinearLayout list = scrollList(s);
        Sync sync = Sync.of(this);
        list.addView(text(sync == null ? "Not linked to a computer." : "Linked to " + sync.base, 16, TEXT, true));
        list.addView(text(status, 14, MUTED, false));
        EditText link = new EditText(this);
        link.setHint("Paste the link from your computer");
        link.setTextColor(TEXT); link.setHintTextColor(MUTED);
        link.setSingleLine(true);
        list.addView(link);
        list.addView(pill("Link", true, x -> link(link.getText().toString())));
        list.addView(text("On the computer, run: mindbook url  — or open Mindbook there and copy its address.", 13, MUTED, false));
        Switch listen = new Switch(this);
        listen.setText("Get messages from agents when the app is closed");
        listen.setTextColor(TEXT);
        listen.setMinHeight(dp(56));
        listen.setChecked(prefs.getBoolean("listen", false));
        listen.setOnCheckedChangeListener((b, on) -> { prefs.edit().putBoolean("listen", on).apply(); if (on) Link.start(this); else Link.stop(this); });
        list.addView(listen);
        Switch black = new Switch(this);
        black.setText("Black look for OLED screens");
        black.setTextColor(TEXT);
        black.setMinHeight(dp(56));
        black.setChecked(Glass.black);
        black.setOnCheckedChangeListener((b, on) -> { prefs.edit().putBoolean("black", on).apply(); Glass.black = on; wallpaper(); show("settings"); });
        list.addView(black);
        list.addView(pill("Sync now", false, x -> { syncSoon(); toast("Syncing"); }));
        list.addView(pill("Check for updates", false, x -> checkUpdate(true)));
        if (!hasTailscale()) list.addView(pill("Add-on: get Tailscale to reach your computer from anywhere", false, x -> getTailscale()));
        list.addView(text("Mindbook " + Update.version(this) + " · notes stay on this phone and your computer; the app asks GitHub only for updates.", 12, MUTED, false));
        for (int i = 0; i < list.getChildCount(); i++) ((LinearLayout.LayoutParams) list.getChildAt(i).getLayoutParams()).topMargin = dp(10);
    }
}
