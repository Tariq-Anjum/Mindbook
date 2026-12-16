package app.mindbook;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Mindbook on the phone: your agents first (who needs you, who works, who finished), a live terminal you can type
 * into, then notes, inbox and settings. Flat and calm; everything is built in code with Android's own views.
 */
public final class Main extends Activity {
    private static volatile Main shown;
    private int BG, SURFACE, LINE, TEXT, MUTED, PRIMARY, ON_PRIMARY, T_BG, T_FG;
    private static final int WORKING = 0xFF6EA8FE, BLOCKED = 0xFFFFB454, DONE = 0xFF7FD88F, IDLE = 0xFF8B96A8;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private Store store;
    private SharedPreferences prefs;
    private FrameLayout root, page;
    private LinearLayout nav;
    private String view = "agents", status = "", note, noteSha, place = "notes", folder = "", viewRoot, viewPath;
    private String pane, paneTitle;            // the open terminal
    private JSONObject term;                   // last Herdr picture from the computer
    private boolean dirty, dark;
    private EditText editor;
    private TextView state, screen;
    private ScrollView screenScroll;
    private LinearLayout chips;
    private final Runnable save = this::saveNote, poll = this::pollPane, tick = this::loadTerm, botTick = this::loadBots;
    private JSONObject botsData;               // bots, kinds and suggestions from the computer
    private String botsSig = "";
    private int barTop, barBottom;
    private String lastScreen = "";

    static void refresh() { Main m = shown; if (m != null) m.runOnUiThread(m::reload); }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void colours() {
        String look = prefs.getString("look", "auto");
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        dark = look.equals("dark") || look.equals("black") || (look.equals("auto") && night);
        if (dark) {
            boolean black = look.equals("black");
            BG = black ? 0xFF000000 : 0xFF0E1116; SURFACE = black ? 0xFF0B0D10 : 0xFF161B22; LINE = 0xFF2A313C;
            TEXT = 0xFFE6EDF3; MUTED = 0xFFA3ADBB; PRIMARY = 0xFF6EA8FE; ON_PRIMARY = 0xFF0B1020;
        } else {
            BG = 0xFFF6F7F9; SURFACE = 0xFFFFFFFF; LINE = 0xFFDDE1E7; TEXT = 0xFF111827; MUTED = 0xFF4B5563; PRIMARY = 0xFF1D4ED8; ON_PRIMARY = 0xFFFFFFFF;
        }
        // Agent screens are drawn for dark terminals, so the terminal stays dark in every look.
        T_BG = look.equals("black") ? 0xFF000000 : 0xFF0D1117;
        T_FG = 0xFFD6DDE8;
        getWindow().getDecorView(); // makes the window's bars exist before they are coloured
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 30 && getWindow().getInsetsController() != null) {
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(dark ? 0 : light, light);
        }
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = Sync.store(this);
        prefs = getSharedPreferences(Sync.PREFS, 0);
        Link.channels(this);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        colours();
        root = new FrameLayout(this);
        page = new FrameLayout(this);
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        nav = new LinearLayout(this);
        FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(nav, nl);
        buildNav();
        root.setOnApplyWindowInsetsListener((v, ins) -> { insets(ins); return ins; });
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        if (prefs.getBoolean("listen", true)) { prefs.edit().putBoolean("listen", true).apply(); Link.start(this); }
        if (!hasTailscale() && !prefs.getBoolean("askedTailscale", false)) {
            prefs.edit().putBoolean("askedTailscale", true).apply();
            dialog().setTitle("Add-on: Tailscale")
                    .setMessage("Mindbook talks to your computer through Tailscale, a free app that links your own devices privately and "
                            + "encrypted, at home or away. Install it on this phone and your computer, signed in to the same account.\n\nYou can also do this later in Settings.")
                    .setPositiveButton("Get Tailscale", (d, w) -> getTailscale()).setNegativeButton("Later", null).show();
        }
        show("agents");
        handle(getIntent());
    }

    private void buildNav() {
        nav.removeAllViews();
        nav.setBackgroundColor(SURFACE);
        nav.setElevation(dp(4));
        String[][] items = {{"agents", "Agents"}, {"bots", "Bots"}, {"notes", "Notes"}, {"inbox", "Inbox"}, {"settings", "More"}};
        int[] icons = {R.drawable.ic_agents, R.drawable.ic_bots, R.drawable.ic_notes, R.drawable.ic_inbox, R.drawable.ic_more};
        for (int i = 0; i < items.length; i++) {
            LinearLayout b = new LinearLayout(this);
            b.setOrientation(LinearLayout.VERTICAL);
            b.setGravity(Gravity.CENTER);
            b.setTag(items[i][0]);
            ImageButton ic = new ImageButton(this);
            ic.setImageResource(icons[i]);
            ic.setBackground(null);
            ic.setClickable(false);
            ic.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            TextView t = text(items[i][1], 12, MUTED, false);
            t.setGravity(Gravity.CENTER);
            b.addView(ic, new LinearLayout.LayoutParams(dp(40), dp(30)));
            b.addView(t);
            b.setContentDescription(items[i][1]);
            String target = items[i][0];
            b.setOnClickListener(v -> show(target));
            b.setMinimumHeight(dp(56));
            nav.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        }
        markNav();
    }

    private void markNav() {
        String tab = view.equals("pane") ? "agents" : view.equals("note") || view.equals("view") ? "notes" : view;
        for (int i = 0; i < nav.getChildCount(); i++) {
            LinearLayout b = (LinearLayout) nav.getChildAt(i);
            boolean on = tab.equals(b.getTag());
            ((ImageButton) b.getChildAt(0)).setColorFilter(on ? PRIMARY : MUTED);
            ((TextView) b.getChildAt(1)).setTextColor(on ? PRIMARY : MUTED);
            b.setSelected(on);
        }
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
        nav.setVisibility(typing ? View.GONE : View.VISIBLE);
        nav.setPadding(0, dp(4), 0, bottom);
        page.setPadding(0, top, 0, typing ? ime : bottom + dp(64));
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
        else if (i.getStringExtra("pane") != null && !i.getStringExtra("pane").isEmpty()) openPane(i.getStringExtra("pane"), "");
        else if ("bots".equals(i.getStringExtra("view"))) show("bots");
        setIntent(new Intent());
    }

    private void link(String text) {
        try { toast("Linked to " + Sync.link(this, text)); syncSoon(); show("agents"); }
        catch (Exception e) { toast(e.getMessage()); }
    }

    @Override protected void onResume() {
        super.onResume();
        shown = this;
        syncSoon();
        loadTerm();
        if (view.equals("pane")) pollPane();
        if (view.equals("bots")) loadBots();
        if (Update.due()) checkUpdate(false);
    }

    @Override protected void onPause() { super.onPause(); saveNote(); shown = null; ui.removeCallbacks(poll); ui.removeCallbacks(tick); ui.removeCallbacks(botTick); }

    private void checkUpdate(boolean byHand) {
        io.execute(() -> {
            try {
                Update.Release r = Update.check(this);
                ui.post(() -> {
                    if (r == null) { if (byHand) toast("You have the newest Mindbook (" + Update.version(this) + ")"); return; }
                    dialog().setTitle("Mindbook " + r.version + " is ready")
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

    /** Back goes up one step and never jumps out of the app from inside it. */
    private void back() {
        switch (view) {
            case "note": saveNote(); place = "notes"; folder = parent(note); show("notes"); break;
            case "view": show("notes"); break;
            case "notes": if (!folder.isEmpty() || !place.equals("notes")) up(); else show("agents"); break;
            case "pane": show("agents"); break;
            case "agents": moveTaskToBack(true); break;
            default: show("agents");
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

    /** The Herdr picture every few seconds while the Agents list is open. */
    private void loadTerm() {
        ui.removeCallbacks(tick);
        io.execute(() -> {
            Sync s = Sync.of(this);
            JSONObject t = null;
            if (s != null) try { t = new JSONObject(s.get("/api/term")); } catch (Exception ignored) { }
            JSONObject got = t;
            ui.post(() -> {
                term = got;
                if (view.equals("agents")) show("agents");
                if (shown == this && (view.equals("agents") || view.equals("pane"))) ui.postDelayed(tick, 3000);
            });
        });
    }

    private void reload() {
        if (view.equals("note")) { if (!dirty) refreshNote(); }
        else if (view.equals("notes") || view.equals("inbox")) show(view);
    }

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
            editor.setSelection(Math.min(Math.max(0, at), editor.length()));
        } catch (Exception ignored) { }
    }

    // ---------- building blocks ----------
    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable box(int fill, int radius, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private TextView button(String s, boolean primary, View.OnClickListener click) {
        TextView b = text(s, 15, primary ? ON_PRIMARY : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setMinHeight(dp(44));
        b.setMinWidth(dp(44));
        b.setBackground(box(primary ? PRIMARY : SURFACE, 22, primary ? 0 : LINE));
        b.setOnClickListener(click);
        b.setFocusable(true);
        return b;
    }

    private TextView chip(String s, int stroke, View.OnClickListener click) {
        TextView b = text(s, 13, TEXT, false);
        b.setTypeface(Typeface.MONOSPACE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setMinHeight(dp(38));
        b.setMinWidth(dp(44));
        b.setSingleLine(true);
        b.setBackground(box(SURFACE, 19, stroke));
        b.setOnClickListener(click);
        return b;
    }

    private View dot(String status) {
        View d = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(colour(status));
        d.setBackground(g);
        d.setLayoutParams(new LinearLayout.LayoutParams(dp(10), dp(10)));
        return d;
    }

    private static int colour(String s) {
        switch (s == null ? "" : s) {
            case "working": return WORKING;
            case "blocked": return BLOCKED;
            case "done": return DONE;
            default: return IDLE;
        }
    }

    private static String said(String s) {
        switch (s == null ? "" : s) {
            case "working": return "working";
            case "blocked": return "needs you";
            case "done": return "finished";
            case "idle": return "ready";
            default: return "";
        }
    }

    private View row(View lead, String title, String meta, String badge, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(10), dp(16), dp(10));
        r.setMinimumHeight(dp(60));
        if (lead != null) { r.addView(lead); ((LinearLayout.LayoutParams) lead.getLayoutParams()).rightMargin = dp(14); }
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(title, 16, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(t);
        if (meta != null && !meta.isEmpty()) {
            TextView m = text(meta, 13, MUTED, false);
            m.setSingleLine(true);
            m.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(m);
        }
        r.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        if (badge != null && !badge.isEmpty()) {
            TextView b = text(badge, 12, MUTED, false);
            b.setPadding(dp(8), dp(2), dp(8), dp(2));
            b.setBackground(box(BG, 10, LINE));
            r.addView(b);
        }
        if (click != null) {
            r.setOnClickListener(click);
            TypedValue tv = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            r.setForeground(getDrawable(tv.resourceId));
        }
        return r;
    }

    private View header(String s) {
        TextView h = text(s.toUpperCase(Locale.ROOT), 12, MUTED, true);
        h.setLetterSpacing(.06f);
        h.setPadding(dp(16), dp(18), dp(16), dp(6));
        return h;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(1)));
        return v;
    }

    /** A screen: title bar (with optional back and action), then a scrolling list. Returns the list. */
    private LinearLayout screen(String title, String backLabel, Runnable onBack, View action) {
        page.removeAllViews();
        page.setBackgroundColor(BG);
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(12), dp(6));
        bar.setMinimumHeight(dp(56));
        if (onBack != null) {
            TextView b = text("‹ " + backLabel, 16, PRIMARY, true);
            b.setPadding(dp(8), dp(10), dp(12), dp(10));
            b.setOnClickListener(v -> onBack.run());
            bar.addView(b);
        }
        TextView t = text(title, onBack == null ? 26 : 18, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(onBack == null ? dp(8) : 0, 0, 0, 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) bar.addView(action);
        s.addView(bar);
        ScrollView sv = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, 0, dp(16));
        sv.addView(list);
        s.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        page.addView(s, new FrameLayout.LayoutParams(-1, -1));
        return list;
    }

    static String why(Exception e) { return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    void show(String v) {
        if (!v.equals("pane")) ui.removeCallbacks(poll);
        if (!v.equals("bots")) ui.removeCallbacks(botTick);
        view = v;
        markNav();
        switch (v) {
            case "notes": notes(); break;
            case "note": editor(); break;
            case "view": viewer(); break;
            case "inbox": inbox(); break;
            case "settings": settings(); break;
            case "pane": paneScreen(); break;
            case "bots": bots(); loadBots(); break;
            default: agents();
        }
    }

    // ---------- agents ----------
    private void agents() {
        TextView add = button("+ New", true, x -> newAgent());
        LinearLayout list = screen("Agents", null, null, add);
        Sync sync = Sync.of(this);
        TextView st = text(sync == null ? "Link this phone to your computer: on the computer run mindbook pair, or paste the link in More." : status, 13, MUTED, false);
        st.setPadding(dp(16), 0, dp(16), dp(4));
        list.addView(st);
        if (term == null) {
            if (sync != null) list.addView(padded(text("Looking for your agents…", 15, MUTED, false)));
            list.addView(askCard());
            return;
        }
        JSONArray tabs = term.optJSONArray("tabs"), spaces = term.optJSONArray("spaces");
        List<JSONObject> needs = new ArrayList<>();
        int working = 0, finished = 0;
        for (int i = 0; tabs != null && i < tabs.length(); i++) {
            JSONArray ps = tabs.optJSONObject(i).optJSONArray("panes");
            for (int j = 0; ps != null && j < ps.length(); j++) {
                JSONObject p = ps.optJSONObject(j);
                String s = p.optString("status");
                if (p.isNull("agent")) continue;
                if (s.equals("blocked")) needs.add(p);
                if (s.equals("working")) working++;
                if (s.equals("done")) finished++;
            }
        }
        TextView sum = text(working + " working · " + needs.size() + " need you · " + finished + " finished", 14, TEXT, false);
        sum.setPadding(dp(16), 0, dp(16), dp(4));
        list.addView(sum);
        if (!needs.isEmpty()) {
            list.addView(header("Needs you"));
            for (JSONObject p : needs) list.addView(agentRow(p, null));
        }
        for (int i = 0; spaces != null && i < spaces.length(); i++) {
            JSONObject sp = spaces.optJSONObject(i);
            list.addView(header(clean(sp.optString("label"))));
            for (int j = 0; tabs != null && j < tabs.length(); j++) {
                JSONObject t = tabs.optJSONObject(j);
                if (!t.optString("space").equals(sp.optString("id"))) continue;
                JSONObject main = mainPane(t);
                if (main != null) list.addView(agentRow(main, t));
            }
        }
        if (spaces == null || spaces.length() == 0) list.addView(padded(text("No agents yet. Tap + New to start one.", 15, MUTED, false)));
        list.addView(askCard());
    }

    private static String clean(String label) { return label.replaceFirst("^\\[\\d+\\]\\s*", ""); }

    private static JSONObject mainPane(JSONObject tab) {
        JSONArray ps = tab.optJSONArray("panes");
        JSONObject first = null;
        for (int i = 0; ps != null && i < ps.length(); i++) {
            JSONObject p = ps.optJSONObject(i);
            if (!p.isNull("agent")) return p;
            if (first == null && !"Sidebar".equals(p.optString("label"))) first = p;
        }
        return first;
    }

    private View agentRow(JSONObject p, JSONObject tab) {
        String agent = p.isNull("agent") ? "shell" : p.optString("agent");
        String title = p.optString("title");
        if (title.isEmpty() && tab != null) title = clean(tab.optString("label"));
        String meta = agent + (p.isNull("context") ? "" : " · " + p.optString("context"));
        String finalTitle = title;
        return row(dot(p.optString("status")), title.isEmpty() ? agent : title, meta, said(p.optString("status")), v -> openPane(p.optString("id"), finalTitle));
    }

    private View padded(View v) { v.setPadding(dp(16), dp(10), dp(16), dp(10)); return v; }

    /** Ask a tool once in the background; the answer comes to the Inbox. */
    private View askCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(12), dp(20), dp(12), 0);
        c.setLayoutParams(lp);
        c.setBackground(box(SURFACE, 16, LINE));
        c.addView(text("Ask in the background", 16, TEXT, true));
        c.addView(text("Only the final answer comes back, to your Inbox.", 13, MUTED, false));
        TextView go = button("Ask…", false, x -> askDialog());
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, -2);
        gl.topMargin = dp(10);
        c.addView(go, gl);
        return c;
    }

    private EditText field(String hint, String value, boolean multi) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextColor(TEXT);
        e.setHintTextColor(MUTED);
        if (!multi) e.setSingleLine(true); else { e.setMinLines(3); e.setGravity(Gravity.TOP); }
        return e;
    }

    private Spinner spinner(List<String> items) {
        Spinner s = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, items);
        s.setAdapter(a);
        return s;
    }

    private LinearLayout form() {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20), dp(8), dp(20), 0);
        return f;
    }

    private void withTools(java.util.function.Consumer<JSONObject> then) {
        Sync s = Sync.of(this);
        if (s == null) { toast("Link this phone to your computer first (More)."); return; }
        io.execute(() -> {
            try { JSONObject t = new JSONObject(s.get("/api/tools")); ui.post(() -> then.accept(t)); }
            catch (Exception e) { ui.post(() -> toast("Computer out of reach: " + why(e))); }
        });
    }

    private List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    private List<String> recentDirs() {
        LinkedHashSet<String> d = new LinkedHashSet<>();
        JSONArray tabs = term == null ? null : term.optJSONArray("tabs");
        for (int i = 0; tabs != null && i < tabs.length(); i++) {
            JSONArray ps = tabs.optJSONObject(i).optJSONArray("panes");
            for (int j = 0; ps != null && j < ps.length(); j++) if (!ps.optJSONObject(j).isNull("cwd")) d.add(ps.optJSONObject(j).optString("cwd"));
        }
        d.add("~");
        return new ArrayList<>(d);
    }

    private void newAgent() {
        withTools(tools -> {
            LinearLayout f = form();
            List<String> spaceNames = new ArrayList<>(), spaceIds = new ArrayList<>();
            JSONArray spaces = term == null ? null : term.optJSONArray("spaces");
            for (int i = 0; spaces != null && i < spaces.length(); i++) { spaceNames.add(clean(spaces.optJSONObject(i).optString("label"))); spaceIds.add(spaces.optJSONObject(i).optString("id")); }
            spaceNames.add("A new space"); spaceIds.add("");
            List<String> kinds = strings(tools.optJSONArray("agents"));
            kinds.add("just a shell");
            Spinner where = spinner(spaceNames), kind = spinner(kinds);
            List<String> dirs = recentDirs();
            Spinner dir = spinner(dirs);
            EditText other = field("…or another folder, like ~/project", "", false);
            EditText first = field("First message (optional)", "", true);
            f.addView(text("Where", 12, MUTED, false)); f.addView(where);
            f.addView(text("Agent", 12, MUTED, false)); f.addView(kind);
            f.addView(text("Folder", 12, MUTED, false)); f.addView(dir); f.addView(other);
            f.addView(first);
            dialog().setTitle("Start an agent").setView(f).setNegativeButton("Cancel", null)
                    .setPositiveButton("Start", (d, w) -> {
                        String k = kinds.get(kind.getSelectedItemPosition());
                        String cwd = other.getText().toString().trim().isEmpty() ? dirs.get(dir.getSelectedItemPosition()) : other.getText().toString().trim();
                        JSONObject body = new JSONObject();
                        try {
                            body.put("space", spaceIds.get(where.getSelectedItemPosition())).put("cwd", cwd)
                                    .put("kind", k.equals("just a shell") ? "" : k).put("prompt", first.getText().toString());
                        } catch (Exception ignored) { }
                        toast("Starting " + k + "…");
                        call("/api/start", body, r -> { try { openPane(new JSONObject(r).getString("pane"), k); } catch (Exception e) { toast(why(e)); } });
                    }).show();
        });
    }

    private void askDialog() {
        withTools(tools -> {
            LinearLayout f = form();
            List<String> names = strings(tools.optJSONArray("tasks"));
            if (names.isEmpty()) { toast("No agent tools on the computer (claude, codex, pi, opencode, agy)."); return; }
            Spinner tool = spinner(names);
            List<String> dirs = recentDirs();
            Spinner dir = spinner(dirs);
            EditText q = field("Question or small job", "", true);
            f.addView(text("Tool", 12, MUTED, false)); f.addView(tool);
            f.addView(text("Folder", 12, MUTED, false)); f.addView(dir);
            f.addView(q);
            dialog().setTitle("Ask in the background").setView(f).setNegativeButton("Cancel", null)
                    .setPositiveButton("Ask", (d, w) -> {
                        JSONObject body = new JSONObject();
                        try { body.put("tool", names.get(tool.getSelectedItemPosition())).put("cwd", dirs.get(dir.getSelectedItemPosition())).put("prompt", q.getText().toString()); }
                        catch (Exception ignored) { }
                        call("/api/task", body, r -> toast("Started. The answer arrives in your Inbox."));
                    }).show();
        });
    }

    private void call(String path, JSONObject body, java.util.function.Consumer<String> then) {
        Sync s = Sync.of(this);
        if (s == null) { toast("Link this phone to your computer first (More)."); return; }
        io.execute(() -> {
            try { String r = s.post(path, body); ui.post(() -> then.accept(r)); }
            catch (Exception e) { ui.post(() -> toast(why(e))); }
        });
    }

    // ---------- one terminal ----------
    private void openPane(String id, String title) { pane = id; paneTitle = title; lastScreen = ""; show("pane"); }

    private JSONObject paneInfo() {
        JSONArray tabs = term == null ? null : term.optJSONArray("tabs");
        for (int i = 0; tabs != null && i < tabs.length(); i++) {
            JSONArray ps = tabs.optJSONObject(i).optJSONArray("panes");
            for (int j = 0; ps != null && j < ps.length(); j++) if (pane.equals(ps.optJSONObject(j).optString("id"))) {
                JSONObject p = ps.optJSONObject(j);
                try { p.put("tabId", tabs.optJSONObject(i).optString("id")); } catch (Exception ignored) { }
                return p;
            }
        }
        return null;
    }

    private void paneScreen() {
        JSONObject info = paneInfo();
        String title = paneTitle == null || paneTitle.isEmpty() ? (info == null ? "Terminal" : info.optString("title")) : paneTitle;
        ImageButton more = new ImageButton(this);
        more.setImageResource(R.drawable.ic_more);
        more.setColorFilter(TEXT);
        more.setBackground(null);
        more.setContentDescription("More");
        more.setMinimumWidth(dp(48)); more.setMinimumHeight(dp(48));
        more.setOnClickListener(x -> paneMenu());
        page.removeAllViews();
        page.setBackgroundColor(BG);
        LinearLayout s = new LinearLayout(this);
        s.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(4), dp(4));
        TextView b = text("‹ Agents", 16, PRIMARY, true);
        b.setPadding(dp(8), dp(10), dp(12), dp(10));
        b.setOnClickListener(v -> show("agents"));
        bar.addView(b);
        if (info != null) { View d = dot(info.optString("status")); bar.addView(d); ((LinearLayout.LayoutParams) d.getLayoutParams()).rightMargin = dp(8); }
        TextView t = text(title, 16, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(more);
        s.addView(bar);

        screen = new TextView(this);
        screen.setTypeface(Typeface.MONOSPACE);
        screen.setTextSize(TypedValue.COMPLEX_UNIT_SP, prefs.getFloat("termSize", 11f));
        screen.setTextColor(T_FG);
        screen.setTextIsSelectable(true);
        screen.setPadding(dp(8), dp(6), dp(8), dp(6));
        screen.setText("Loading…");
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(screen);
        screenScroll = new ScrollView(this);
        screenScroll.setBackgroundColor(T_BG);
        screenScroll.addView(hs);
        s.addView(screenScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout composer = new LinearLayout(this);
        composer.setOrientation(LinearLayout.VERTICAL);
        composer.setBackgroundColor(SURFACE);
        composer.setPadding(dp(8), dp(6), dp(8), dp(6));
        HorizontalScrollView cs = new HorizontalScrollView(this);
        cs.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(this);
        cs.addView(chips);
        composer.addView(cs);
        fillChips("");
        LinearLayout input = new LinearLayout(this);
        input.setGravity(Gravity.CENTER_VERTICAL);
        EditText say = field(info != null && !info.isNull("agent") ? "Message " + info.optString("agent") : "Command", "", false);
        say.setSingleLine(false);
        say.setMaxLines(5);
        say.setBackground(box(BG, 20, LINE));
        say.setPadding(dp(14), dp(8), dp(14), dp(8));
        input.addView(say, new LinearLayout.LayoutParams(0, -2, 1));
        TextView send = button("Send", true, x -> { String v = say.getText().toString(); if (!v.trim().isEmpty()) { type(v, true); say.setText(""); } });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.leftMargin = dp(8);
        input.addView(send, sl);
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-1, -2);
        il.topMargin = dp(6);
        composer.addView(input, il);
        HorizontalScrollView ks = new HorizontalScrollView(this);
        ks.setHorizontalScrollBarEnabled(false);
        LinearLayout keys = new LinearLayout(this);
        String[][] k = {{"Esc", "esc"}, {"Tab", "tab"}, {"⇧Tab", "shift+tab"}, {"↑", "up"}, {"↓", "down"}, {"←", "left"}, {"→", "right"}, {"Enter", "enter"}, {"Ctrl C", "ctrl+c"}, {"Ctrl D", "ctrl+d"}, {"PgUp", "pageup"}, {"PgDn", "pagedown"}};
        for (String[] key : k) {
            TextView c = chip(key[0], LINE, x -> keys(key[1]));
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
            cl.rightMargin = dp(6);
            keys.addView(c, cl);
        }
        ks.addView(keys);
        LinearLayout.LayoutParams kl = new LinearLayout.LayoutParams(-1, -2);
        kl.topMargin = dp(6);
        composer.addView(ks, kl);
        s.addView(composer);
        page.addView(s, new FrameLayout.LayoutParams(-1, -1));
        pollPane();
    }

    private static final Pattern OWNER = Pattern.compile("(?:^|\\s|\u0060)(! ?(?:bash|sh|sudo|systemctl|git|gh)[^\\n\u0060]{2,200})");

    private void fillChips(String screenText) {
        if (chips == null) return;
        chips.removeAllViews();
        LinkedHashSet<String> cmds = new LinkedHashSet<>();
        Matcher m = OWNER.matcher(screenText);
        while (m.find()) cmds.add(m.group(1).trim());
        List<String> last = new ArrayList<>(cmds);
        for (String c : last.subList(Math.max(0, last.size() - 2), last.size())) {
            TextView b = chip(c.length() > 40 ? c.substring(0, 40) + "…" : c, BLOCKED, x -> confirmOwner(c));
            addChip(b);
        }
        for (String q : new String[]{"yes", "no", "continue", "1", "2", "3"}) addChip(chip(q, LINE, x -> type(q, true)));
    }

    private void addChip(View v) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2);
        l.rightMargin = dp(6);
        chips.addView(v, l);
    }

    /** Owner commands run with your rights, so they always ask first. */
    private void confirmOwner(String cmd) {
        dialog().setTitle("Send this to the agent?").setMessage(cmd + "\n\nThe agent asked you to run this yourself. It runs with your rights on the computer.")
                .setPositiveButton("Send", (d, w) -> type(cmd, true)).setNegativeButton("Cancel", null).show();
    }

    private void type(String text, boolean enter) {
        JSONObject b = new JSONObject();
        try { b.put("pane", pane).put("text", text).put("enter", enter); } catch (Exception ignored) { }
        call("/api/type", b, r -> { ui.removeCallbacks(poll); ui.postDelayed(poll, 400); });
    }

    private void keys(String key) {
        JSONObject b = new JSONObject();
        try { b.put("pane", pane).put("keys", new JSONArray().put(key)); } catch (Exception ignored) { }
        call("/api/keys", b, r -> { ui.removeCallbacks(poll); ui.postDelayed(poll, 300); });
    }

    private void pollPane() {
        ui.removeCallbacks(poll);
        if (!view.equals("pane") || pane == null) return;
        Sync s = Sync.of(this);
        if (s == null) return;
        io.execute(() -> {
            String got;
            try { got = s.get("/api/pane?lines=300&ansi=1&id=" + Sync.q(pane)); } catch (Exception e) { got = null; }
            String text = got;
            ui.post(() -> {
                if (!view.equals("pane") || screen == null) return;
                if (text == null) screen.setText(lastScreen.isEmpty() ? "Computer out of reach." : screen.getText());
                else if (!text.equals(lastScreen)) {
                    boolean atEnd = screenScroll.getScrollY() + screenScroll.getHeight() >= screen.getHeight() - dp(40);
                    lastScreen = text;
                    screen.setText(ansi(text.replaceAll("\\s+$", "")));
                    fillChips(text.replaceAll("\u001b\\[[0-9;?]*[A-Za-z]", ""));
                    if (atEnd || screen.getTag() == null) { screen.setTag(1); screenScroll.post(() -> screenScroll.fullScroll(View.FOCUS_DOWN)); }
                }
                if (shown == this) ui.postDelayed(poll, 1500);
            });
        });
    }

    private static final int[] PALETTE_DARK = {0xFF3B4252, 0xFFF07178, 0xFF8BD49C, 0xFFFFCB6B, 0xFF82AAFF, 0xFFC792EA, 0xFF89DDFF, 0xFFD6DDE8,
            0xFF6B7489, 0xFFFF8B92, 0xFFA8E6B4, 0xFFFFD98A, 0xFFA3C0FF, 0xFFD9B0F2, 0xFFB0EAFF, 0xFFFFFFFF};
    private static final int[] PALETTE_LIGHT = {0xFF1F2430, 0xFFC62828, 0xFF2E7D32, 0xFF9A6700, 0xFF1F5FBF, 0xFF7B3FB0, 0xFF00796B, 0xFF4A5263,
            0xFF5C6577, 0xFFD32F2F, 0xFF388E3C, 0xFFB07800, 0xFF2C6FD6, 0xFF8E4EC6, 0xFF00897B, 0xFF1F2430};

    private int c256(int n) {
        int[] pal = T_FG == 0xFF1F2430 ? PALETTE_LIGHT : PALETTE_DARK;
        if (n < 16) return pal[n];
        if (n >= 232) { int v = 8 + (n - 232) * 10; return 0xFF000000 | v << 16 | v << 8 | v; }
        n -= 16;
        int[] xt = {0, 95, 135, 175, 215, 255};
        return 0xFF000000 | xt[n / 36] << 16 | xt[n / 6 % 6] << 8 | xt[n % 6];
    }

    /** Terminal colours: only SGR codes are read; other escape codes are dropped. */
    CharSequence ansi(String s) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        Matcher m = Pattern.compile("\u001b\\[([0-9;]*)m|\u001b\\[[0-9;?]*[A-Za-ln-z]|\u001b\\][^\u0007]*\u0007|\r").matcher(s);
        int last = 0;
        Integer fg = null, bg = null;
        boolean bold = false, under = false;
        while (true) {
            boolean found = m.find();
            int end = found ? m.start() : s.length();
            if (end > last) {
                int a = out.length();
                out.append(s, last, end);
                int b = out.length();
                if (fg != null) out.setSpan(new ForegroundColorSpan(fg), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (bg != null) out.setSpan(new BackgroundColorSpan(bg), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (bold) out.setSpan(new StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (under) out.setSpan(new UnderlineSpan(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (!found) break;
            last = m.end();
            if (m.group(1) == null) continue;
            String[] parts = (m.group(1).isEmpty() ? "0" : m.group(1)).split(";");
            for (int i = 0; i < parts.length; i++) {
                int c;
                try { c = Integer.parseInt(parts[i]); } catch (NumberFormatException e) { continue; }
                if (c == 0) { fg = null; bg = null; bold = false; under = false; }
                else if (c == 1) bold = true; else if (c == 4) under = true; else if (c == 22) bold = false; else if (c == 24) under = false;
                else if (c >= 30 && c <= 37) fg = c256(c - 30); else if (c >= 90 && c <= 97) fg = c256(c - 82); else if (c == 39) fg = null;
                else if (c >= 40 && c <= 47) bg = c256(c - 40); else if (c >= 100 && c <= 107) bg = c256(c - 92); else if (c == 49) bg = null;
                else if ((c == 38 || c == 48) && i + 2 < parts.length && parts[i + 1].equals("5")) {
                    int v = c256(Integer.parseInt(parts[i + 2]));
                    if (c == 38) fg = v; else bg = v;
                    i += 2;
                } else if ((c == 38 || c == 48) && i + 4 < parts.length && parts[i + 1].equals("2")) {
                    int v = 0xFF000000 | Integer.parseInt(parts[i + 2]) << 16 | Integer.parseInt(parts[i + 3]) << 8 | Integer.parseInt(parts[i + 4]);
                    if (c == 38) fg = v; else bg = v;
                    i += 4;
                }
            }
        }
        return out;
    }

    private void paneMenu() {
        JSONObject info = paneInfo();
        String[] items = {"What changed here", "Finish: save as a note and close", "Bigger text", "Smaller text"};
        dialog().setItems(items, (d, w) -> {
            switch (w) {
                case 0: if (info != null) changes(info.optString("cwd")); break;
                case 1: if (info != null) finish(info); break;
                case 2: prefs.edit().putFloat("termSize", Math.min(16f, prefs.getFloat("termSize", 11f) + 1)).apply(); show("pane"); break;
                default: prefs.edit().putFloat("termSize", Math.max(7f, prefs.getFloat("termSize", 11f) - 1)).apply(); show("pane");
            }
        }).show();
    }

    private void changes(String cwd) {
        Sync s = Sync.of(this);
        if (s == null) return;
        io.execute(() -> {
            try {
                JSONObject c = new JSONObject(s.get("/api/changes?cwd=" + Sync.q(cwd)));
                String body = c.isNull("repo") ? cwd + " is not in a git repository."
                        : "On " + c.optString("branch") + "\n\n" + (c.optString("status").isEmpty() ? "No uncommitted changes." : c.optString("status")) + "\n" + c.optString("diff");
                ui.post(() -> {
                    TextView t = text("", 11, TEXT, false);
                    t.setTypeface(Typeface.MONOSPACE);
                    t.setText(colourDiff(body.length() > 60000 ? body.substring(0, 60000) + "\n…" : body));
                    t.setPadding(dp(16), dp(8), dp(16), dp(8));
                    t.setTextIsSelectable(true);
                    ScrollView sv = new ScrollView(this);
                    HorizontalScrollView h = new HorizontalScrollView(this);
                    h.addView(t);
                    sv.addView(h);
                    dialog().setTitle("What changed").setView(sv).setPositiveButton("Close", null).show();
                });
            } catch (Exception e) { ui.post(() -> toast(why(e))); }
        });
    }

    private CharSequence colourDiff(String d) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        int[] pal = T_FG == 0xFF1F2430 ? PALETTE_LIGHT : PALETTE_DARK;
        for (String line : d.split("\n", -1)) {
            int a = out.length();
            out.append(line).append('\n');
            int col = line.startsWith("+++") || line.startsWith("---") ? 0 : line.startsWith("+") ? pal[2] : line.startsWith("-") ? pal[1] : line.startsWith("@@") ? pal[4] : 0;
            if (col != 0) out.setSpan(new ForegroundColorSpan(col), a, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    private void finish(JSONObject info) {
        EditText title = field("Title", paneTitle == null || paneTitle.isEmpty() ? info.optString("title") : paneTitle, false);
        LinearLayout f = form();
        f.addView(text("Saves what the agent did as a note in Jobs, then closes its tab.", 13, MUTED, false));
        f.addView(title);
        dialog().setTitle("Finish this job").setView(f).setNegativeButton("Cancel", null)
                .setPositiveButton("Save and close", (d, w) -> {
                    JSONObject b = new JSONObject();
                    try { b.put("pane", pane).put("tab", info.optString("tabId")).put("title", title.getText().toString()).put("close", true); } catch (Exception ignored) { }
                    call("/api/finish", b, r -> { toast("Saved in Jobs"); syncSoon(); show("agents"); loadTerm(); });
                }).show();
    }

    // ---------- notes ----------
    private static String parent(String folder) { return folder.contains("/") ? folder.substring(0, folder.lastIndexOf('/')) : ""; }
    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static String join(String folder, String name) { return folder.isEmpty() ? name : folder + "/" + name; }

    private static final String[][] NAMES = {{"brain", "Brain (memory)"}, {"policy", "Policy and rules"}, {"docs", "Docs"}, {"prompts", "Prompt log"},
            {"claude", "Claude sessions"}, {"codex", "Codex sessions"}, {"pi", "Pi sessions"}};

    private static String label(String root) {
        for (String[] n : NAMES) if (n[0].equals(root)) return n[1];
        return root.isEmpty() ? root : Character.toUpperCase(root.charAt(0)) + root.substring(1);
    }

    private void up() {
        if (!folder.isEmpty()) folder = parent(folder);
        else place = "notes";
        show("notes");
    }

    private List<Store.Note> all() {
        try { return store.notes(); } catch (Exception e) { return new ArrayList<>(); }
    }

    private void notes() {
        boolean mine = place.equals("notes");
        TextView add = mine ? button("+ Note", true, x -> newNote()) : null;
        String title = mine ? (folder.isEmpty() ? "Notes" : name(folder)) : label(place) + (folder.isEmpty() ? "" : " / " + name(folder));
        boolean top = mine && folder.isEmpty();
        LinearLayout list = screen(title, top ? null : "Back", top ? null : this::up, add);
        if (mine) {
            if (top) list.addView(todoRow());
            java.util.TreeSet<String> dirs = new java.util.TreeSet<>();
            List<Store.Note> here = new ArrayList<>();
            String pre = folder.isEmpty() ? "" : folder + "/";
            for (Store.Note n : all()) {
                if (!n.path.startsWith(pre) || n.path.startsWith(".trash")) continue;
                String rest = n.path.substring(pre.length());
                if (rest.contains("/")) dirs.add(rest.substring(0, rest.indexOf('/')));
                else here.add(n);
            }
            here.sort((a, b) -> Long.compare(b.mtime, a.mtime));
            for (String d : dirs) { list.addView(row(icon(R.drawable.ic_notes), d, null, null, v -> { folder = join(folder, d); show("notes"); })); }
            for (Store.Note n : here) list.addView(row(icon(R.drawable.ic_note), n.title, DateUtils.getRelativeTimeSpanString(n.mtime).toString(), null, v -> openNote(n.path)));
            if (dirs.isEmpty() && here.isEmpty()) list.addView(padded(text("Nothing here yet. Tap + Note to write one.", 15, MUTED, false)));
            if (top) roots(list);
        } else {
            Sync s = Sync.of(this);
            if (s == null) return;
            list.addView(padded(text("Loading…", 14, MUTED, false)));
            io.execute(() -> {
                try {
                    JSONArray entries = new JSONArray(s.get("/api/tree?root=" + Sync.q(place) + "&path=" + Sync.q(folder)));
                    ui.post(() -> {
                        if (!view.equals("notes")) return;
                        list.removeAllViews();
                        for (int i = 0; i < entries.length(); i++) {
                            JSONObject e = entries.optJSONObject(i);
                            String n = e.optString("name");
                            boolean dir = e.optBoolean("dir");
                            list.addView(row(icon(dir ? R.drawable.ic_notes : R.drawable.ic_note), n, dir ? null : size(e.optLong("size")), null,
                                    v -> { if (dir) { folder = join(folder, n); show("notes"); } else { viewRoot = place; viewPath = join(folder, n); show("view"); } }));
                        }
                        if (entries.length() == 0) list.addView(padded(text("Empty folder.", 15, MUTED, false)));
                    });
                } catch (Exception e) { ui.post(() -> { list.removeAllViews(); list.addView(padded(text("Computer out of reach: " + why(e), 14, MUTED, false))); }); }
            });
        }
    }

    private View icon(int res) {
        ImageButton i = new ImageButton(this);
        i.setImageResource(res);
        i.setColorFilter(PRIMARY);
        i.setBackground(null);
        i.setClickable(false);
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(28), dp(28)));
        i.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        i.setPadding(0, 0, 0, 0);
        return i;
    }

    private static String size(long b) { return b < 1024 ? b + " B" : b < 1 << 20 ? (b >> 10) + " KB" : String.format(Locale.ROOT, "%.1f MB", b / 1048576.0); }

    private void roots(LinearLayout list) {
        Sync s = Sync.of(this);
        if (s == null) return;
        list.addView(header("On your computer (read only)"));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        list.addView(box);
        io.execute(() -> {
            try {
                JSONArray roots = new JSONObject(s.get("/api/info")).optJSONArray("roots");
                ui.post(() -> {
                    for (int i = 0; roots != null && i < roots.length(); i++) {
                        String r = roots.optString(i);
                        box.addView(row(icon(R.drawable.ic_notes), label(r), null, null, v -> { place = r; folder = ""; show("notes"); }));
                    }
                });
            } catch (Exception ignored) { }
        });
    }

    /** Open to-dos from every note on the computer, tick them here. */
    private View todoRow() {
        return row(icon(R.drawable.ic_inbox), "To-dos", "Open items from all your notes", null, v -> todos());
    }

    private void todos() {
        Sync s = Sync.of(this);
        if (s == null) { toast("Link this phone to your computer first (More)."); return; }
        io.execute(() -> {
            try {
                JSONArray t = new JSONArray(s.get("/api/todo"));
                ui.post(() -> {
                    LinearLayout f = form();
                    int open = 0;
                    for (int i = 0; i < t.length(); i++) {
                        JSONObject x = t.optJSONObject(i);
                        if (x.optBoolean("done")) continue;
                        open++;
                        android.widget.CheckBox c = new android.widget.CheckBox(this);
                        c.setText(x.optString("text") + "  · " + x.optString("title"));
                        c.setTextColor(TEXT);
                        c.setMinHeight(dp(48));
                        c.setOnCheckedChangeListener((b, on) -> {
                            JSONObject body = new JSONObject();
                            try { body.put("path", x.optString("path")).put("line", x.optInt("line")).put("done", on); } catch (Exception ignored) { }
                            call("/api/todo", body, r -> { toast(on ? "Done" : "Open again"); syncSoon(); });
                        });
                        f.addView(c);
                    }
                    if (open == 0) f.addView(text("Nothing open. Lines like - [ ] something in any note show up here.", 14, MUTED, false));
                    ScrollView sv = new ScrollView(this);
                    sv.addView(f);
                    dialog().setTitle("To-dos").setView(sv).setPositiveButton("Close", null).show();
                });
            } catch (Exception e) { ui.post(() -> toast(why(e))); }
        });
    }

    private void newNote() {
        EditText t = field("Title", "", false);
        LinearLayout f = form();
        f.addView(t);
        dialog().setTitle("New note").setView(f).setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (d, w) -> {
                    String title = t.getText().toString().trim();
                    if (title.isEmpty()) return;
                    try { openNote(store.add(folder.isEmpty() ? "Notes" : folder, title, "")); syncSoon(); } catch (Exception e) { toast(why(e)); }
                }).show();
    }

    void openNote(String path) { note = path; place = "notes"; show("note"); }

    private void viewer() {
        ImageButton more = moreButton(name(viewPath), null);
        LinearLayout list = screen(name(viewPath), "Back", () -> show("notes"), more);
        Sync s = Sync.of(this);
        if (s == null) return;
        TextView t = text("Loading…", 13, TEXT, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        list.addView(padded(t));
        io.execute(() -> {
            try {
                byte[] data = s.call("GET", "/api/read?root=" + Sync.q(viewRoot) + "&path=" + Sync.q(viewPath), null, 30000);
                ui.post(() -> { t.setText(new String(data, StandardCharsets.UTF_8)); more.setTag(data); });
            } catch (Exception e) { ui.post(() -> t.setText("Could not open: " + why(e))); }
        });
    }

    private ImageButton moreButton(String fileName, Runnable trash) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(R.drawable.ic_more);
        b.setContentDescription("More");
        b.setColorFilter(TEXT);
        b.setBackground(null);
        b.setMinimumWidth(dp(48)); b.setMinimumHeight(dp(48));
        b.setOnClickListener(x -> {
            List<String> labels = new ArrayList<>(java.util.Arrays.asList("Save a copy to phone", "Share"));
            if (trash != null) labels.add("Move to trash");
            dialog().setItems(labels.toArray(new String[0]), (d, which) -> {
                byte[] now = b.getTag() instanceof byte[] ? (byte[]) b.getTag() : editor != null ? editor.getText().toString().getBytes(StandardCharsets.UTF_8) : new byte[0];
                switch (labels.get(which)) {
                    case "Save a copy to phone": export(fileName, now); break;
                    case "Share":
                        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_SUBJECT, fileName).putExtra(Intent.EXTRA_TEXT, new String(now, StandardCharsets.UTF_8)), "Share"));
                        break;
                    default: trash.run();
                }
            }).show();
        });
        return b;
    }

    private byte[] exportData;

    private void export(String fileName, byte[] data) {
        exportData = data;
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(mime(fileName)).putExtra(Intent.EXTRA_TITLE, fileName), 7);
    }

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
        boolean addOnly = note.startsWith("Memory/");
        String heading;
        try { heading = Store.title(note, store.read(note)); } catch (Exception e) { heading = name(note); }
        ImageButton more = moreButton(name(note), addOnly ? null : () -> dialog().setMessage("Move this note to the trash? You can get it back on your computer.")
                .setPositiveButton("Move to trash", (d, w) -> {
                    try { store.remove(note); syncSoon(); toast("Moved to trash"); dirty = false; folder = parent(note); show("notes"); }
                    catch (Exception e) { toast(why(e)); }
                }).setNegativeButton("Cancel", null).show());
        LinearLayout list = screen(heading, "Notes", () -> { saveNote(); folder = parent(note); show("notes"); }, more);
        state = text(addOnly ? "Memory is add-only: it cannot be changed here" : "Saved · " + note, 12, MUTED, false);
        state.setPadding(dp(16), 0, dp(16), dp(4));
        list.addView(state);
        editor = new EditText(this);
        editor.setTextColor(TEXT);
        editor.setBackground(null);
        editor.setGravity(Gravity.TOP);
        editor.setMinLines(12);
        editor.setPadding(dp(16), dp(8), dp(16), dp(8));
        editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        editor.setEnabled(!addOnly);
        try { byte[] data = store.read(note); noteSha = Store.sha(data); editor.setText(new String(data, StandardCharsets.UTF_8)); }
        catch (Exception e) { editor.setText(""); noteSha = ""; }
        dirty = false;
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            public void onTextChanged(CharSequence c, int a, int b, int d) { }
            public void afterTextChanged(Editable e) { dirty = true; state.setText("Not saved yet · saves by itself in a moment"); ui.removeCallbacks(save); ui.postDelayed(save, 1200); }
        });
        list.addView(editor, new LinearLayout.LayoutParams(-1, -2));
    }

    private void saveNote() {
        if (!dirty || note == null || editor == null) return;
        try {
            byte[] data = editor.getText().toString().getBytes(StandardCharsets.UTF_8);
            store.write(note, data);
            noteSha = Store.sha(data);
            dirty = false;
            if (state != null) state.setText("Saved · " + note);
            syncSoon();
        } catch (Exception e) { toast("Not saved: " + why(e)); }
    }

    // ---------- bots ----------
    private static final String[] EVERY = {"hourly", "daily", "weekdays", "weekly"};
    private static final String[] EVERY_NAMES = {"Every hour", "Every day", "Weekdays", "Every week"};
    private static final String[] DAYS = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};

    /** Bots from the computer every few seconds while the Bots screen is open; redrawn only when something changed. */
    private void loadBots() {
        ui.removeCallbacks(botTick);
        Sync s = Sync.of(this);
        if (s == null) return;
        io.execute(() -> {
            JSONObject got = null;
            try { got = new JSONObject(s.get("/api/bots")); } catch (Exception ignored) { }
            JSONObject g = got;
            ui.post(() -> {
                if (!view.equals("bots")) return;
                String sig = g == null ? "" : g.toString();
                if (g != null && !sig.equals(botsSig)) { botsData = g; botsSig = sig; bots(); }
                ui.postDelayed(botTick, 4000);
            });
        });
    }

    private static String botState(String s) {
        switch (s) { case "working": return "Working…"; case "needs": return "Needs your yes"; case "paused": return "Paused"; default: return "Resting"; }
    }

    private static String when(JSONObject b) {
        String every = b.optString("every");
        int i = java.util.Arrays.asList(EVERY).indexOf(every);
        String w = i < 0 ? every : EVERY_NAMES[i];
        if (every.equals("hourly")) return w;
        return w + (every.equals("weekly") ? " on " + DAYS[b.optInt("day") % 7] : "") + " at " + b.optString("at");
    }

    private static String until(long t) {
        long d = t - System.currentTimeMillis() / 1000;
        if (t == 0) return "";
        return d < 3600 ? "in " + Math.max(1, d / 60) + " min" : d < 86400 ? "in " + Math.round(d / 3600.0) + " h" : "in " + Math.round(d / 86400.0) + " d";
    }

    private BotView face(String kind, String state, int size) {
        BotView v = new BotView(this);
        v.set(kind, state);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        return v;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(12), dp(10), dp(12), 0);
        c.setLayoutParams(lp);
        return c;
    }

    private LinearLayout flow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(8), 0, 0);
        return r;
    }

    private void addBtn(LinearLayout row, String label, boolean primary, View.OnClickListener click) {
        TextView b = button(label, primary, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = dp(8);
        row.addView(b, lp);
    }

    private void bots() {
        TextView add = button("+ New", true, x -> newBot());
        LinearLayout list = screen("Bots", null, null, add);
        if (Sync.of(this) == null) { list.addView(padded(text("Link this phone to your computer first (More).", 15, MUTED, false))); return; }
        if (botsData == null) { list.addView(padded(text("Looking for your bots…", 15, MUTED, false))); return; }
        TextView intro = text("Bots look around on their schedule, write a report to your Inbox and start coding jobs on their own. Moving files to the bin always waits for your yes.", 13, MUTED, false);
        intro.setPadding(dp(16), 0, dp(16), dp(4));
        list.addView(intro);
        JSONArray sugg = botsData.optJSONArray("suggestions"), bots = botsData.optJSONArray("bots");
        java.util.Map<String, JSONObject> byId = new java.util.HashMap<>();
        for (int i = 0; bots != null && i < bots.length(); i++) byId.put(bots.optJSONObject(i).optString("id"), bots.optJSONObject(i));
        if (sugg != null && sugg.length() > 0) {
            list.addView(header("Waiting for your yes (" + sugg.length() + ")"));
            for (int i = 0; i < sugg.length(); i++) list.addView(suggestion(sugg.optJSONObject(i), byId.get(sugg.optJSONObject(i).optString("bot"))));
        }
        list.addView(header("Your bots"));
        for (int i = 0; bots != null && i < bots.length(); i++) list.addView(botCard(bots.optJSONObject(i)));
        if (bots == null || bots.length() == 0) {
            LinearLayout c = card();
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setBackground(box(SURFACE, 16, LINE));
            c.addView(face("custom", "idle", 110));
            TextView t = text("No bots yet. Start with Watcher for your projects, Keeper for the computer, Tidy for old files or Scout for news.", 15, TEXT, false);
            t.setGravity(Gravity.CENTER);
            c.addView(t);
            LinearLayout r = flow(); r.setGravity(Gravity.CENTER); addBtn(r, "+ New bot", true, x -> newBot()); c.addView(r);
            list.addView(c);
        }
    }

    private View botCard(JSONObject b) {
        String st = b.optString("state");
        LinearLayout c = card();
        c.setBackground(box(SURFACE, 16, st.equals("needs") ? BLOCKED : st.equals("working") ? WORKING : LINE));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(face(b.optString("kind"), st, 84));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, 0, 0);
        info.addView(text(b.optString("name"), 18, TEXT, true));
        LinearLayout sr = new LinearLayout(this);
        sr.setGravity(Gravity.CENTER_VERTICAL);
        sr.addView(dot(st.equals("working") ? "working" : st.equals("needs") ? "blocked" : st.equals("idle") ? "done" : "idle"));
        TextView stt = text("  " + botState(st) + (b.optInt("waiting") > 0 ? " (" + b.optInt("waiting") + ")" : ""), 14, TEXT, true);
        sr.addView(stt);
        info.addView(sr);
        info.addView(text(b.optBoolean("on") ? when(b) + " · next " + until(b.optLong("next")) : "Paused · " + when(b), 13, MUTED, false));
        top.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(top);
        JSONArray runs = b.optJSONArray("runs");
        JSONObject last = runs != null && runs.length() > 0 ? runs.optJSONObject(runs.length() - 1) : null;
        TextView lt = text(last == null ? "Not run yet. Wake it to see what it finds."
                : "Last time (" + DateUtils.getRelativeTimeSpanString(last.optLong("at") * 1000) + "): " + last.optString("summary"), 14, TEXT, false);
        lt.setPadding(0, dp(8), 0, 0);
        c.addView(lt);
        String folder = b.optString("folder"), id = b.optString("id");
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout r = flow();
        addBtn(r, "Wake now", true, x -> botCall(jo("id", id, "run", true), b.optString("name") + " is working. Its report arrives in your Inbox."));
        Store.Note rep = latestReport(b.optString("name"));
        if (rep != null) addBtn(r, "Report", false, x -> openNote(rep.path));
        addBtn(r, "Job", false, x -> openNote(folder + "/SOUL.md"));
        addBtn(r, "Memory", false, x -> openNote(folder + "/MEMORY.md"));
        addBtn(r, "Settings", false, x -> botSchedule(b));
        addBtn(r, b.optBoolean("on") ? "Pause" : "Resume", false, x -> botCall(jo("id", id, "on", !b.optBoolean("on")), null));
        addBtn(r, "Remove", false, x -> dialog().setTitle("Remove " + b.optString("name") + "?").setMessage("Its notes (job and memory) stay in Bots.")
                .setNegativeButton("Keep", null).setPositiveButton("Remove", (d, w) -> botCall(jo("id", id, "remove", true), null)).show());
        hs.addView(r);
        c.addView(hs);
        return c;
    }

    private Store.Note latestReport(String name) {
        String tag = "-" + name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-") + "-report";
        Store.Note best = null;
        for (Store.Note n : all()) if (n.path.startsWith("Inbox/") && n.path.contains(tag) && (best == null || n.mtime > best.mtime)) best = n;
        return best;
    }

    private View suggestion(JSONObject s, JSONObject b) {
        String act = s.optString("act");
        LinearLayout c = card();
        c.setBackground(box(SURFACE, 14, BLOCKED));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(face(b == null ? "custom" : b.optString("kind"), "needs", 44));
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, 0, 0);
        String label = act.equals("TRASH") ? "Move to bin" : act.equals("ARCHIVE") ? "Archive" : act.equals("AGENT") ? "Agent job" : "You run";
        info.addView(text(label + " · " + (b == null ? s.optString("bot") : b.optString("name")), 13, MUTED, true));
        TextView target = text(s.optString("target"), 14, TEXT, true);
        target.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        info.addView(target);
        top.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        c.addView(top);
        TextView why = text(s.optString("why"), 14, TEXT, false);
        why.setPadding(0, dp(6), 0, 0);
        c.addView(why);
        LinearLayout r = flow();
        long id = s.optLong("id");
        if (act.equals("RUN-YOURSELF")) {
            addBtn(r, "Copy", false, x -> {
                ((android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(android.content.ClipData.newPlainText("command", s.optString("target")));
                toast("Copied. Run it in a terminal on the computer.");
            });
            addBtn(r, "Done", true, x -> answer(id, true));
        } else {
            addBtn(r, act.equals("AGENT") ? "Start it" : "Yes", true, x -> {
                if (act.equals("AGENT")) { answer(id, true); return; }
                dialog().setTitle(label + "?").setMessage(s.optString("target") + "\n\nIt goes to the computer's bin, so it can be brought back.")
                        .setNegativeButton("Not now", null).setPositiveButton("Yes", (d, w) -> answer(id, true)).show();
            });
        }
        addBtn(r, "No", false, x -> answer(id, false));
        c.addView(r);
        return c;
    }

    private static JSONObject jo(Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]); } catch (Exception ignored) { }
        return o;
    }

    private void answer(long id, boolean yes) {
        call("/api/suggestion", jo("id", id, "approve", yes), r -> {
            try { toast(new JSONObject(r).optString("result")); } catch (Exception e) { toast(why(e)); }
            botsSig = ""; loadBots();
        });
    }

    private void botCall(JSONObject body, String done) {
        call("/api/bot", body, r -> { if (done != null) toast(done); botsSig = ""; loadBots(); });
    }

    private void newBot() {
        if (botsData == null) { toast("Still looking for your computer…"); return; }
        LinearLayout f = form();
        JSONArray kinds = botsData.optJSONArray("kinds");
        List<String> names = new ArrayList<>(), ids = new ArrayList<>();
        for (int i = 0; kinds != null && i < kinds.length(); i++) { names.add(kinds.optJSONObject(i).optString("name")); ids.add(kinds.optJSONObject(i).optString("id")); }
        Spinner kind = spinner(names);
        BotView preview = face(ids.isEmpty() ? "custom" : ids.get(0), "idle", 96);
        TextView blurb = text("", 13, MUTED, false);
        kind.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> a, View v, int pos, long l) {
                preview.set(ids.get(pos), "idle");
                blurb.setText(kinds.optJSONObject(pos).optString("blurb"));
            }
            public void onNothingSelected(android.widget.AdapterView<?> a) { }
        });
        LinearLayout pv = new LinearLayout(this);
        pv.setGravity(Gravity.CENTER);
        pv.addView(preview);
        f.addView(pv);
        f.addView(text("Kind", 12, MUTED, false)); f.addView(kind); f.addView(blurb);
        EditText name = field("Name (optional)", "", false);
        EditText folders = field("Folders it looks at, one per line", "~", true);
        List<String> tools = strings(botsData.optJSONArray("tools"));
        Spinner tool = spinner(tools);
        f.addView(name); f.addView(folders);
        f.addView(text("Agent that thinks for it", 12, MUTED, false)); f.addView(tool);
        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        dialog().setTitle("New bot").setView(sv).setNegativeButton("Cancel", null).setPositiveButton("Make it", (d, w) -> {
            JSONArray dirs = new JSONArray();
            for (String line : folders.getText().toString().split("\n")) if (!line.trim().isEmpty()) dirs.put(line.trim());
            botCall(jo("make", ids.get(kind.getSelectedItemPosition()), "name", name.getText().toString(), "folders", dirs,
                    "tool", tools.isEmpty() ? "" : tools.get(tool.getSelectedItemPosition())), "Made. Wake now runs it at once.");
            syncSoon();
        }).show();
    }

    private void botSchedule(JSONObject b) {
        LinearLayout f = form();
        Spinner every = spinner(java.util.Arrays.asList(EVERY_NAMES));
        every.setSelection(Math.max(0, java.util.Arrays.asList(EVERY).indexOf(b.optString("every"))));
        EditText at = field("Time, like 08:00", b.optString("at"), false);
        Spinner day = spinner(java.util.Arrays.asList(DAYS));
        day.setSelection(b.optInt("day") % 7);
        List<String> tools = strings(botsData.optJSONArray("tools"));
        Spinner tool = spinner(tools);
        tool.setSelection(Math.max(0, tools.indexOf(b.optString("tool"))));
        f.addView(text("How often", 12, MUTED, false)); f.addView(every);
        f.addView(text("At", 12, MUTED, false)); f.addView(at);
        f.addView(text("Day (every week)", 12, MUTED, false)); f.addView(day);
        f.addView(text("Agent tool (harness)", 12, MUTED, false)); f.addView(tool);
        EditText model = field("Model (empty = the tool's default)", b.optString("model"), false);
        f.addView(text("Model", 12, MUTED, false)); f.addView(model);
        android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText("Start coding jobs on its own (moving files to the bin always waits for your yes)");
        auto.setTextColor(TEXT);
        auto.setChecked(b.optBoolean("auto", true));
        f.addView(auto);
        ScrollView sv = new ScrollView(this);
        sv.addView(f);
        dialog().setTitle(b.optString("name") + " settings").setView(sv).setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) ->
                botCall(jo("id", b.optString("id"), "every", EVERY[every.getSelectedItemPosition()], "at", at.getText().toString().trim(),
                        "day", day.getSelectedItemPosition(), "tool", tools.isEmpty() ? b.optString("tool") : tools.get(tool.getSelectedItemPosition()),
                        "model", model.getText().toString().trim(), "auto", auto.isChecked()), "Saved")).show();
    }

    // ---------- inbox ----------
    private void inbox() {
        LinearLayout list = screen("Inbox", null, null, null);
        List<Store.Note> in = new ArrayList<>();
        for (Store.Note n : all()) if (n.path.startsWith("Inbox/")) in.add(n);
        in.sort((a, b) -> Long.compare(b.mtime, a.mtime));
        for (Store.Note n : in) list.addView(row(icon(R.drawable.ic_inbox), n.title, DateUtils.getRelativeTimeSpanString(n.mtime).toString(), null, v -> openNote(n.path)));
        if (in.isEmpty()) list.addView(padded(text("Messages from your agents and answers to your questions arrive here.", 15, MUTED, false)));
    }

    // ---------- settings ----------
    private void settings() {
        LinearLayout list = screen("More", null, null, null);
        LinearLayout f = form();
        list.addView(f);
        Sync sync = Sync.of(this);
        f.addView(text(sync == null ? "Not linked to a computer." : "Linked to " + sync.base, 16, TEXT, true));
        f.addView(text(status, 14, MUTED, false));
        EditText link = field("Paste the link from your computer", "", false);
        f.addView(link);
        f.addView(button("Link", true, x -> link(link.getText().toString())));
        f.addView(text("On the computer, run: mindbook pair (QR code) or mindbook url.", 13, MUTED, false));
        Switch listen = new Switch(this);
        listen.setText("Alerts when an agent needs you or finishes, also with the app closed");
        listen.setTextColor(TEXT);
        listen.setMinHeight(dp(56));
        listen.setChecked(prefs.getBoolean("listen", true));
        listen.setOnCheckedChangeListener((b, on) -> { prefs.edit().putBoolean("listen", on).apply(); if (on) Link.start(this); else Link.stop(this); });
        f.addView(listen);
        Switch fin = new Switch(this);
        fin.setText("Also tell me when an agent finishes");
        fin.setTextColor(TEXT);
        fin.setMinHeight(dp(56));
        fin.setChecked(prefs.getBoolean("notifyFinished", true));
        fin.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("notifyFinished", on).apply());
        f.addView(fin);
        String[] looks = {"auto", "light", "dark", "black"};
        String[] lookNames = {"Look: same as the phone", "Look: light", "Look: dark", "Look: black (OLED)"};
        String cur = prefs.getString("look", "auto");
        int at = java.util.Arrays.asList(looks).indexOf(cur);
        f.addView(button(lookNames[Math.max(0, at)], false, x -> {
            prefs.edit().putString("look", looks[(Math.max(0, at) + 1) % looks.length]).apply();
            colours(); buildNav(); show("settings");
        }));
        f.addView(button("Sync now", false, x -> { syncSoon(); loadTerm(); toast("Syncing"); }));
        f.addView(button("Check for updates", false, x -> checkUpdate(true)));
        if (!hasTailscale()) f.addView(button("Add-on: get Tailscale to reach your computer from anywhere", false, x -> getTailscale()));
        f.addView(text("Mindbook " + Update.version(this) + " · notes stay on this phone and your computer; the app asks GitHub only for updates.", 12, MUTED, false));
        for (int i = 0; i < f.getChildCount(); i++) ((LinearLayout.LayoutParams) f.getChildAt(i).getLayoutParams()).topMargin = dp(10);
    }
}
