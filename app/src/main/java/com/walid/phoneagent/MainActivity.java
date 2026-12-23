package com.walid.phoneagent;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.io.File;

public class MainActivity extends Activity {
    private Prefs prefs;
    private FrameLayout frame;
    private LinearLayout contentHost;
    private ScrollView chatScroll;
    private View drawer;
    private boolean setupExpanded = false;
    private String savedTaskText = "";
    private LinearLayout setupBody;
    private IconView setupChevron;
    private TextView setupSummary;
    private String screen = "home";
    private String settingsCat = null;
    private EditText taskInput;
    // AI Provider settings (v3.22 multi-provider): fields for the provider
    // currently shown in the form; each provider saves separately in Prefs.
    private EditText providerKeyField, providerModelField, providerBaseField;
    private LinearLayout providerFields;
    private final List<Button> providerChips = new ArrayList<>();
    private String editingProvider = null;
    private TextView logView, setupView;
    private LinearLayout setupBox;
    private CheckBox confirmBox, bankingBox;
    private final StringBuilder logText = new StringBuilder();
    private BroadcastReceiver logReceiver;
    private int selectedFlow = -1;
    private OrbView orb;
    private Button voiceBtn;
    private TextView voiceStatus;
    private long selectedChatId = -1;
    private EditText chatInput;
    private LinearLayout chatMsgBox;
    private boolean chatBusy = false;
    private volatile int chatGeneration = 0; // v3.11 stop-all invalidates in-flight chat reply
    // Dictation (v2.3): record -> Gemini transcribe -> insert for review
    private AlertDialog dictDialog;
    private TextView dictStatus, dictLevel;
    private Button dictStopBtn;
    private OrbView dictOrb;
    private AudioRecorder dictRecorder;
    private SpeechRecognizer dictFallback;
    private EditText dictTarget;
    private boolean pendingDictationChat = false;
    private TextView shizukuStatusView;
    private TextView shizukuToggleLabel;
    private android.graphics.drawable.GradientDrawable shizukuTrackBg;
    private View shizukuThumb;
    private float shizukuThumbEndX;
    private String drawerQuery = "";

    // v3.0 unified: Home IS the conversation (chat + task together).
    private String pendingTask = null;
    private java.util.List<String> pendingTasks;
    private LinearLayout pendingBox;
    private boolean awaitingTaskReport = false;
    private TextView researchProgress;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = new Prefs(this);
        Ui.configure(this, prefs);
        buildShell();
        showScreen("home", false);
        logReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String msg = i.getStringExtra("msg");
                appendLog(msg);
                // v3.0: task result reports back into the same conversation.
                if (awaitingTaskReport && msg != null
                        && (msg.startsWith("🎉 Done") || msg.startsWith("❌")
                            || msg.contains("Stopped") || msg.contains("Bondho kora hoyeche"))) {
                    awaitingTaskReport = false;
                    JSONObject th = currentThread(true);
                    appendChatReply(th, msg.startsWith("🎉")
                        ? "Done! " + msg.replace("🎉 Done:", "").trim()
                            + "\n\nTell me if you need anything else — I'm right here."
                        : "I could not finish that task: " + msg
                            + "\n\nI can try again, or plan it a different way, if you like.");
                    if ("home".equals(screen)) showScreen("home", false);
                }
            }
        };
        IntentFilter f = new IntentFilter(AgentService.BROADCAST_LOG);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(logReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(logReceiver, f);
        VoiceController.setUiListener(new VoiceController.Listener() {
            @Override public void onVoiceState(int state, boolean on) {
                runOnUiThread(() -> refreshVoiceUi(state, null));
            }
            @Override public void onPartial(String text) {
                runOnUiThread(() -> refreshVoiceUi(-1, text));
            }
            @Override public void onLevel(float rms) {
                if (orb != null) orb.setLevel(rms);
            }
        });
        AgentService.chatVoiceHandler = text -> {
            if (!"home".equals(screen)) return false;
            runOnUiThread(() -> sendChat(text));
            return true;
        };
        handleIntentExtras(getIntent());
        ShizukuClient.init(this);
        PorterClient.init(this);
        maybeAskName();
        frame.postDelayed(this::maybeSetupPrompt, 600);
    }
    /** v3.0 first-launch name onboarding. Existing installs keep "Walid"
     *  (Prefs.userName); fresh installs are asked once. Editable in Settings. */
    private void maybeAskName() {
        if (prefs.nameOnboarded()) return;
        EditText nameInput = Ui.input(this, "Your name", "", false, 1);
        new AlertDialog.Builder(this)
            .setTitle("Hello! What is your name?")
            .setMessage("TapPilotX would like to know your name so it can call you "
                + "by name. Your name stays only on this phone.")
            .setView(nameInput)
            .setCancelable(false)
            .setPositiveButton("Save", (d, w) -> {
                prefs.setUserName(nameInput.getText().toString());
                toast("Hello, " + prefs.userName() + "!");
                showScreen("home", false);
            })
            .setNegativeButton("Skip", (d, w) -> {
                prefs.setUserName("Walid");
                showScreen("home", false);
            })
            .show();
    }
    /** Assist gesture / default assistant / overlay mic entry points. */
    private void handleIntentExtras(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("request_voice", false)) { toggleVoiceMode(true); return; }
        if (intent.getBooleanExtra("request_mic", false)) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 45);
            else toast("Microphone permission is granted — double-tap the orb to speak");
            return;
        }
        String act = intent.getAction();
        if (intent.getBooleanExtra("listen", false)
                || Intent.ACTION_ASSIST.equals(act)
                || Intent.ACTION_VOICE_COMMAND.equals(act)) {
            showScreen("home", false);
            // Orb dictation UI auto-start (assist invocation).
            frame.postDelayed(() -> startDictation(taskInput), 400);
        }
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
handleIntentExtras(intent);
    }
    @Override protected void onDestroy() {
        AgentService.chatVoiceHandler = null;
        VoiceController.setUiListener(null);
        try { unregisterReceiver(logReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }
    @Override protected void onResume() {
        super.onResume();
        // v3.5: silently re-pull the Shizuku binder if the process was
        // recycled — no Connect tap, no permission toggle needed.
        try { ShizukuClient.requestBinder(this); } catch (Exception ignored) {}
        Ui.configure(this, prefs);
        if ("home".equals(screen)) { refreshSetup(); refreshVoiceUi(AgentService.voiceState, null); }
        if ("settings".equals(screen)) { showScreen("settings", false); }
        // Restart wake listening if it was on but the service died.
        if (prefs.wakeEnabled() && !WakeWordService.running
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
            try { WakeWordService.start(this); } catch (Exception ignored) {}
        }
    }

    // ---------- voice mode (v2.2) ----------
    private void toggleVoiceMode(boolean forceOn) {
        if (AgentService.voiceOn && !forceOn) {
            AgentService.voiceOff(this);
            appendLog("🎙 Turning voice commands off…");
            refreshVoiceUi(VoiceController.STATE_OFF, null);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 42);
            return;
        }
        AgentService.voiceOn(this);
        appendLog("🎙 Turning voice commands on (listen-only)…");
    }
    @Override public void onRequestPermissionsResult(int request, String[] perms, int[] results) {
        super.onRequestPermissionsResult(request, perms, results);
        if (request == 43) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                startDictation(pendingDictationChat ? chatInput : taskInput);
            } else toast("Dictation will not work without microphone permission");
            return;
        }
        if (request == 44) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                prefs.setWakeEnabled(true);
                WakeWordService.start(this);
                toast("Hey CCC wake word ON");
            } else toast("The wake word will not work without microphone permission");
            if ("settings".equals(screen)) showScreen("settings", false);
            return;
        }
        if (request == 45) {
            toast(results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED
                ? "Microphone permission granted" : "Commands will not work without microphone permission");
            return;
        }
        if (request == 42) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                AgentService.voiceOn(this);
            } else {
                toast("Voice will not work without microphone permission");
                appendLog("🎙❌ Microphone permission was not granted — voice stayed off.");
            }
        }
    }
    private void refreshVoiceUi(int state, String partial) {
        boolean on = AgentService.voiceOn;
        if (orb != null && state >= 0) orb.setVoiceState(on ? Math.max(1, state) : 0);
        // v2.4: Home voice-commands card removed (mic dictation only).
        if (voiceStatus != null) {
            if (partial != null && !partial.isEmpty()) {
                voiceStatus.setText("🎙 " + partial + "…");
            } else if (!on) {
                voiceStatus.setText("Listen-only: the agent will not speak. The mic button is "
                    + "dictation (Gemini transcription); turn this on for spoken commands "
                    + "while a task runs: pause / stop / status / new task / yes / no.");
            } else {
                String st;
                switch (state) {
                    case VoiceController.STATE_THINKING: st = "Thinking…"; break;
                    case VoiceController.STATE_SPEAKING: st = "Listening… speak"; break;
                    default: st = "Listening… speak"; break;
                }
                voiceStatus.setText("🎙 " + st
                    + "  ·  Commands: pause / resume / stop / status / new task / yes / no");
            }
        }
    }
    @Override public void onBackPressed() {
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) { toggleDrawer(false); return; }
        if ("settings".equals(screen) && settingsCat != null) { settingsCat = null; showScreen("settings", false); return; }
        if (!"home".equals(screen)) { showScreen("home", true); return; }
        super.onBackPressed();
    }

    // ---------- shell: content + drawer (v3.9: NO bottom nav) ----------
    // Bottom Home/Tasks/Flows/Settings bar removed entirely — it kept
    // reappearing over Settings/other screens and overlapping content.
    // Navigation is drawer-only; Home stays clean chat.
    private void buildShell() {
        frame = new FrameLayout(this);
        frame.setBackground(Ui.pageBg());
        contentHost = new LinearLayout(this);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        frame.addView(contentHost, new FrameLayout.LayoutParams(-1, -1));
        drawer = buildDrawer();
        drawer.setVisibility(View.GONE);
        frame.addView(drawer, new FrameLayout.LayoutParams(-1, -1));
        setContentView(frame);
    }

    // ---------- v3.2 ChatGPT-style drawer: menu + chat sessions ----------
    private View buildDrawer() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(Color.argb(150, 0, 0, 0));
        wrap.setOnClickListener(v -> toggleDrawer(false));
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.parseColor("#101010"));
        panel.setPadding(Ui.dp(this, 16), Ui.dp(this, 30), Ui.dp(this, 16), Ui.dp(this, 16));
        panel.setOnClickListener(v -> {});
        // header: app name + search
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(this, "TapPilotX", 23, Ui.TEXT, true),
            new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout searchWrap = iconWrap(IconView.SEARCH, Ui.TEXT, 20, 10);
        searchWrap.setBackground(Ui.glass(this, 30, 999));
        head.addView(searchWrap);
        panel.addView(head);
        EditText search = Ui.input(this, "Search chats…", drawerQuery, false, 1);
        search.setVisibility(drawerQuery.isEmpty() ? View.GONE : View.VISIBLE);
        searchWrap.setOnClickListener(v -> {
            search.setVisibility(search.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            if (search.getVisibility() == View.VISIBLE) search.requestFocus();
        });
        search.setOnEditorActionListener((v, a, e) -> {
            drawerQuery = search.getText().toString().trim(); rebuildDrawer(); return true;
        });
        panel.addView(search);
        panel.addView(Ui.spacer(this, 6));
        // v3.9: whole drawer body (menu + sessions) scrolls as one —
        // the menu used to be fixed and the options below could not scroll.
        ScrollView drawerScroll = new ScrollView(this);
        drawerScroll.setFillViewport(true);
        drawerScroll.setVerticalScrollBarEnabled(false);
        LinearLayout menu = new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        // menu items mapping existing features
        menu.addView(drawerItem(IconView.SPARKLE, "Images", () -> {
            newChatSession(); toggleDrawer(false); showScreen("home", true);
            if (taskInput != null) taskInput.setText("Create an image: ");
        }));
        menu.addView(drawerItem(IconView.LIST, "Library", () -> {
            toggleDrawer(false); showScreen("history", true); }));
        menu.addView(drawerItem(IconView.GRID, "Projects", () -> {
            toggleDrawer(false); showScreen("flows", true); }));
        menu.addView(drawerItem(IconView.FLOWS, "Flows", () -> {
            toggleDrawer(false); showScreen("flows", true); }));
        menu.addView(drawerItem(IconView.CLOCK, "Scheduled", () -> {
            toggleDrawer(false); showScreen("scheduled", true); }));
        JSONObject curTh = currentThread(false);
        boolean deepNow = curTh != null && curTh.optBoolean("deep", false);
        menu.addView(drawerItem(IconView.SEARCH,
            "Deep Research: " + (deepNow ? "ON" : "OFF"), () -> {
            toggleDrawer(false); setDeepMode(!deepNow); }));
        menu.addView(drawerItem(IconView.LIST, "File analyze (PDF/text/image)", () -> {
            toggleDrawer(false); pickFile(); }));
        menu.addView(drawerItem(IconView.LIST, "Memory manager", () -> {
            toggleDrawer(false); showScreen("memory", true); }));
        menu.addView(drawerItem(IconView.CLOCK, "Live timeline", () -> {
            toggleDrawer(false); showScreen("timeline", true); }));
        menu.addView(drawerItem(IconView.SPARKLE, "Notifications", () -> {
            toggleDrawer(false); showScreen("notifs", true); }));
        menu.addView(drawerItem(IconView.AGENTS, "Explore", () -> {
            toggleDrawer(false); showScreen("agents", true); }));
        menu.addView(drawerItem(IconView.KEY, "API key", () -> {
            toggleDrawer(false); showApiKeySetup(); }));
        menu.addView(drawerItem(IconView.SETTINGS, "Settings", () -> {
            settingsCat = null; toggleDrawer(false); showScreen("settings", true); }));
        menu.addView(Ui.divider(this));
        // chat sessions (same scroll as menu)
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        JSONArray threads = prefs.chatThreads();
        String q = drawerQuery.toLowerCase(Locale.US);
        int shown = 0;
        for (int i = 0; i < threads.length(); i++) {
            JSONObject th = threads.optJSONObject(i); if (th == null) continue;
            String title = th.optString("title", "New chat");
            if (!q.isEmpty() && !title.toLowerCase(Locale.US).contains(q)) continue;
            shown++;
            long id = th.optLong("id");
            boolean active = id == selectedChatId
                || (selectedChatId < 0 && id == prefs.activeChatId());
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (active) row.setBackground(Ui.glass(this, 40, 14));
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 4), Ui.dp(this, 9));
            TextView tt = Ui.text(this, title, 15, active ? Ui.TEXT : Ui.MUTED, active);
            tt.setMaxLines(1); tt.setEllipsize(TextUtils.TruncateAt.END);
            tt.setOnClickListener(v -> {
                selectedChatId = id; prefs.setActiveChatId(id);
                restorePending(currentThread(true));
                toggleDrawer(false); showScreen("home", true);
            });
            tt.setOnLongClickListener(v -> { sessionOptions(id, title); return true; });
            row.addView(tt, new LinearLayout.LayoutParams(0, -2, 1f));
            IconView edit = new IconView(this, IconView.EDIT, Ui.FAINT, 17);
            edit.setPadding(Ui.dp(this, 7), Ui.dp(this, 7), Ui.dp(this, 7), Ui.dp(this, 7));
            edit.setOnClickListener(v -> renameSession(id, title));
            row.addView(edit);
            IconView del = new IconView(this, IconView.TRASH, Ui.FAINT, 17);
            del.setPadding(Ui.dp(this, 7), Ui.dp(this, 7), Ui.dp(this, 7), Ui.dp(this, 7));
            del.setOnClickListener(v -> deleteSession(id));
            row.addView(del);
            list.addView(row);
        }
        if (shown == 0) list.addView(Ui.text(this,
            q.isEmpty() ? "No chats yet — tap New Chat." : "Nothing found.",
            13, Ui.MUTED, false));
        menu.addView(list);
        drawerScroll.addView(menu);
        panel.addView(drawerScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        // bottom: New Chat + profile
        Button newChat = Ui.button(this, "✎  New Chat", true);
        newChat.setOnClickListener(v -> {
            newChatSession(); toggleDrawer(false); showScreen("home", true);
        });
        panel.addView(newChat);
        LinearLayout profile = new LinearLayout(this);
        profile.setOrientation(LinearLayout.HORIZONTAL);
        profile.setGravity(Gravity.CENTER_VERTICAL);
        profile.setPadding(0, Ui.dp(this, 8), 0, 0);
        String name = prefs.userName().isEmpty() ? "Walid" : prefs.userName();
        TextView avatar = Ui.text(this, name.substring(0, 1).toUpperCase(Locale.US),
            15, Color.BLACK, true);
        avatar.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL); circle.setColor(Color.WHITE);
        avatar.setBackground(circle);
        profile.addView(avatar, new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38)));
        LinearLayout ptxt = new LinearLayout(this);
        ptxt.setOrientation(LinearLayout.VERTICAL);
        ptxt.setPadding(Ui.dp(this, 12), 0, 0, 0);
        ptxt.addView(Ui.text(this, name, 15, Ui.TEXT, true));
        TextView igLink = Ui.text(this, "Instagram  @phobifez", 12.5f, Ui.MUTED, false);
        igLink.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        Ui.pressable(igLink);
        igLink.setOnClickListener(v -> openUrl("https://www.instagram.com/phobifez"));
        ptxt.addView(igLink);
        TextView ttLink = Ui.text(this, "TikTok  @oi.walid", 12.5f, Ui.MUTED, false);
        ttLink.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        Ui.pressable(ttLink);
        ttLink.setOnClickListener(v -> openUrl("https://www.tiktok.com/@oi.walid"));
        ptxt.addView(ttLink);
        TextView ghLink = Ui.text(this, "GitHub  walidhosaain", 12.5f, Ui.MUTED, false);
        ghLink.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
        Ui.pressable(ghLink);
        ghLink.setOnClickListener(v -> openUrl("https://github.com/walidhosaain"));
        ptxt.addView(ghLink);
        profile.addView(ptxt);
        panel.addView(profile);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
            (int) (getResources().getDisplayMetrics().widthPixels * 0.84), -1);
        plp.gravity = Gravity.START;
        panel.setTag("panel");
        wrap.addView(panel, plp);
        return wrap;
    }
    private void openUrl(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception e) { toast("Could not open the link"); }
    }
    private LinearLayout drawerItem(int icon, String label, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 11), Ui.dp(this, 8), Ui.dp(this, 11));
        IconView iv = new IconView(this, icon, Ui.TEXT, 21);
        row.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 21), Ui.dp(this, 21)));
        TextView tv = Ui.text(this, label, 16.5f, Ui.TEXT, false);
        tv.setPadding(Ui.dp(this, 16), 0, 0, 0);
        row.addView(tv);
        Ui.pressable(row);
        row.setOnClickListener(v -> action.run());
        return row;
    }
    /** New empty session, selected + persisted. Empty leftovers pruned. */
    private void newChatSession() {
        JSONArray threads = prefs.chatThreads();
        JSONArray kept = new JSONArray();
        for (int i = 0; i < threads.length(); i++) {
            JSONObject th = threads.optJSONObject(i); if (th == null) continue;
            JSONArray m = th.optJSONArray("messages");
            if (m != null && m.length() > 0) kept.put(th);
        }
        JSONObject t = new JSONObject();
        try {
            t.put("id", System.currentTimeMillis());
            t.put("title", "New chat");
            t.put("time", System.currentTimeMillis());
            t.put("messages", new JSONArray());
        } catch (Exception ignored) {}
        JSONArray n = new JSONArray(); n.put(t);
        for (int i = 0; i < kept.length() && i < 29; i++) n.put(kept.opt(i));
        prefs.saveChatThreads(n);
        selectedChatId = t.optLong("id");
        prefs.setActiveChatId(selectedChatId);
        pendingTask = null; savedTaskText = "";
    }
    private void renameSession(long id, String oldTitle) {
        EditText input = Ui.input(this, "Chat name", oldTitle, false, 1);
        new AlertDialog.Builder(this).setTitle("Rename chat").setView(input)
            .setPositiveButton("Save", (d, w) -> {
                String title = input.getText().toString().trim();
                if (title.isEmpty()) return;
                JSONArray threads = prefs.chatThreads();
                for (int i = 0; i < threads.length(); i++) {
                    JSONObject th = threads.optJSONObject(i);
                    if (th != null && th.optLong("id") == id)
                        try { th.put("title", title); } catch (Exception ignored) {}
                }
                prefs.saveChatThreads(threads); rebuildDrawer();
            })
            .setNegativeButton("Cancel", null).show();
    }
    private void deleteSession(long id) {
        JSONArray threads = prefs.chatThreads();
        JSONArray out = new JSONArray();
        for (int i = 0; i < threads.length(); i++) {
            JSONObject th = threads.optJSONObject(i);
            if (th != null && th.optLong("id") != id) out.put(th);
        }
        prefs.saveChatThreads(out);
        if (selectedChatId == id || prefs.activeChatId() == id) {
            selectedChatId = out.length() > 0 ? out.optJSONObject(0).optLong("id") : -1;
            prefs.setActiveChatId(selectedChatId);
            pendingTask = null;
        }
        rebuildDrawer();
        if ("home".equals(screen)) showScreen("home", false);
        toast("Chat deleted");
    }
    private void sessionOptions(long id, String title) {
        new AlertDialog.Builder(this).setTitle(title)
            .setItems(new String[]{"Rename", "Delete"}, (d, w) -> {
                if (w == 0) renameSession(id, title); else deleteSession(id);
            }).show();
    }
    /** Top-right key button: paste + save + test for the selected provider. */
    private void showApiKeySetup() {
        String provider = prefs.provider();
        String label = Prefs.providerLabel(provider);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        box.addView(Ui.text(this,
            "Paste your " + label + " API key. It stays on this phone only. "
            + providerKeyHelp(provider)
            + ("custom".equals(provider)
                ? " Set the base URL and model in Settings \u2192 AI Provider."
                : " To use a different provider, switch it in Settings \u2192 AI Provider."),
            13, Ui.MUTED, false));
        EditText keyInput = Ui.input(this, providerKeyHint(provider),
            prefs.providerKey(provider), true, 1);
        box.addView(keyInput);
        TextView status = Ui.text(this, prefs.hasKey(provider)
            ? "\u2713 Key saved for " + label
            : "No key saved for " + label + " yet",
            13, Ui.MUTED, true);
        box.addView(status);
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setTitle("\uD83D\uDD11 API key setup \u2014 " + label).setView(box)
            .setPositiveButton("Save", (d, w) -> {
                prefs.setProviderKeyOnly(provider, keyInput.getText().toString());
                toast(prefs.hasKey(provider)
                    ? label + " API key saved \u2713"
                    : "Key is empty \u2014 nothing saved");
                if ("home".equals(screen)) showScreen("home", false);
            })
            .setNeutralButton("Test", null)
            .setNegativeButton("Cancel", null).create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL)
            .setOnClickListener(v -> {
                prefs.setProviderKeyOnly(provider, keyInput.getText().toString());
                status.setText("Testing\u2026");
                new Thread(() -> {
                    String r;
                    try {
                        LlmClient client = new LlmClient(prefs);
                        r = "\u2713 Key works. Reply: " + client.testKey();
                    } catch (Exception e) { r = "\u2715 Test failed: " + e.getMessage(); }
                    String rr = r;
                    runOnUiThread(() -> status.setText(rr));
                }).start();
            }));
        dlg.show();
    }
    private void rebuildDrawer() {
        boolean was = drawer.getVisibility() == View.VISIBLE;
        frame.removeView(drawer);
        drawer = buildDrawer();
        drawer.setVisibility(was ? View.VISIBLE : View.GONE);
        frame.addView(drawer, new FrameLayout.LayoutParams(-1, -1));
    }
    private void toggleDrawer(boolean open) {
        if (open) {
            rebuildDrawer();
            drawer.setVisibility(View.VISIBLE);
            View panel = drawer.findViewWithTag("panel");
            panel.setTranslationX(-panel.getLayoutParams().width);
            panel.animate().translationX(0).setDuration(Ui.dur(360))
                .setInterpolator(new OvershootInterpolator(1.05f)).start();
        } else {
            View panel = drawer.findViewWithTag("panel");
            panel.animate().translationX(-panel.getLayoutParams().width)
                .setDuration(Ui.dur(260))
                .withEndAction(() -> drawer.setVisibility(View.GONE)).start();
        }
    }

    private LinearLayout pageRoot(String title) { return pageRoot(title, null); }
    private LinearLayout pageRoot(String title, String subtitle) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 20), Ui.dp(this, 22), Ui.dp(this, 20), Ui.dp(this, 36));
        scroll.addView(root);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout burgerWrap = new LinearLayout(this);
        burgerWrap.setGravity(Gravity.CENTER);
        burgerWrap.setBackground(Ui.glass(this, 30, 999));
        IconView burger = new IconView(this, IconView.MENU, Ui.TEXT, 20);
        burgerWrap.addView(burger, new LinearLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20)));
        burgerWrap.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        Ui.pressable(burgerWrap);
        burgerWrap.setOnClickListener(v -> toggleDrawer(true));
        top.addView(burgerWrap);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(this, 14), 0, 0, 0);
        titles.addView(Ui.title(this, title));
        if (subtitle != null) titles.addView(Ui.text(this, subtitle, 13, Ui.MUTED, false));
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        // v3.2: top-right key icon -> API key setup (paste/save/test)
        LinearLayout keyWrap = new LinearLayout(this);
        keyWrap.setGravity(Gravity.CENTER);
        keyWrap.setBackground(Ui.glass(this, 30, 999));
        IconView keyIcon = new IconView(this, IconView.KEY,
            prefs.hasKey() ? Ui.TEXT : Ui.MUTED, 20);
        keyWrap.addView(keyIcon, new LinearLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20)));
        keyWrap.setPadding(Ui.dp(this, 11), Ui.dp(this, 11), Ui.dp(this, 11), Ui.dp(this, 11));
        Ui.pressable(keyWrap);
        keyWrap.setOnClickListener(v -> showApiKeySetup());
        top.addView(keyWrap);
        root.addView(top);
        root.addView(Ui.spacer(this, 10));
        contentHost.removeAllViews();
        contentHost.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        Ui.enter(scroll, prefs.transition());
        return root;
    }
    private void showScreen(String s, boolean animate) {
        screen = s;
        Ui.configure(this, prefs);
        frame.setBackground(Ui.pageBg());
        switch (s) {
            case "chat": buildHome(); break; // v3.0 unified
            case "scheduled": buildScheduled(); break;
            case "history": buildHistory(); break;
            case "flows": buildFlows(); break;
            case "agents": buildAgents(); break;
            case "memory": buildMemory(); break;
            case "timeline": buildTimeline(); break;
            case "notifs": buildNotifs(); break;
            case "settings": buildSettings(); break;
            default: buildHome(); break;
        }
    }

    // ---------- Home: clean chat (v3.5, ChatGPT-style) ----------
    // Messages scroll in the middle; the input pill is FIXED at the bottom
    // so chat/command/task can always be given from below — no scrolling up,
    // no connect/setup/quick-action clutter on this screen (drawer+Settings).
    private void buildHome() {
        setupView = null; setupBox = null; setupSummary = null; orb = null;
        contentHost.removeAllViews();
        // top bar: drawer (sessions) left, new chat + API key right
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 6));
        LinearLayout burgerWrap = new LinearLayout(this);
        burgerWrap.setGravity(Gravity.CENTER);
        burgerWrap.setBackground(Ui.glass(this, 30, 999));
        burgerWrap.addView(new IconView(this, IconView.MENU, Ui.TEXT, 20),
            new LinearLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20)));
        burgerWrap.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        Ui.pressable(burgerWrap);
        burgerWrap.setOnClickListener(v -> toggleDrawer(true));
        top.addView(burgerWrap);
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        LinearLayout newWrap = new LinearLayout(this);
        newWrap.setGravity(Gravity.CENTER);
        newWrap.setBackground(Ui.glass(this, 30, 999));
        newWrap.addView(new IconView(this, IconView.EDIT, Ui.TEXT, 19),
            new LinearLayout.LayoutParams(Ui.dp(this, 19), Ui.dp(this, 19)));
        newWrap.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        Ui.pressable(newWrap);
        newWrap.setOnClickListener(v -> { newChatSession(); showScreen("home", false); });
        top.addView(newWrap);
        LinearLayout keyWrap = new LinearLayout(this);
        keyWrap.setGravity(Gravity.CENTER);
        keyWrap.setBackground(Ui.glass(this, 30, 999));
        keyWrap.addView(new IconView(this, IconView.KEY,
            prefs.hasKey() ? Ui.TEXT : Ui.MUTED, 19),
            new LinearLayout.LayoutParams(Ui.dp(this, 19), Ui.dp(this, 19)));
        keyWrap.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        Ui.pressable(keyWrap);
        keyWrap.setOnClickListener(v -> showApiKeySetup());
        LinearLayout.LayoutParams kwlp = new LinearLayout.LayoutParams(-2, -2);
        kwlp.setMargins(Ui.dp(this, 8), 0, 0, 0);
        top.addView(keyWrap, kwlp);
        contentHost.addView(top);
        // messages (scrollable middle)
        chatScroll = new ScrollView(this);
        chatScroll.setFillViewport(true);
        LinearLayout msgRoot = new LinearLayout(this);
        msgRoot.setOrientation(LinearLayout.VERTICAL);
        msgRoot.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 12));
        chatMsgBox = new LinearLayout(this);
        chatMsgBox.setOrientation(LinearLayout.VERTICAL);
        msgRoot.addView(chatMsgBox);
        pendingBox = new LinearLayout(this);
        pendingBox.setOrientation(LinearLayout.VERTICAL);
        msgRoot.addView(pendingBox);
        chatScroll.addView(msgRoot);
        contentHost.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        renderChatMessages();
        renderPendingTask();
        // fixed bottom input pill: + / text / mic / send
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(Ui.glass(this, 40, 30));
        pill.setElevation(Ui.dp(this, 6));
        pill.setPadding(Ui.dp(this, 6), Ui.dp(this, 5), Ui.dp(this, 5), Ui.dp(this, 5));
        LinearLayout plusWrap = iconWrap(IconView.PLUS, Ui.MUTED, 21, 9);
        plusWrap.setOnClickListener(v -> new AlertDialog.Builder(this)
            .setTitle("Attach / tools")
            .setItems(new String[]{"📄 File analyze (PDF/text/image)",
                    "🧠 Memory manager", "🕐 Live timeline",
                    "🔔 Notifications", "☰ Menu / sessions"},
                (d, w) -> {
                    if (w == 0) pickFile();
                    else if (w == 1) showScreen("memory", true);
                    else if (w == 2) showScreen("timeline", true);
                    else if (w == 3) showScreen("notifs", true);
                    else toggleDrawer(true);
                }).show());
        pill.addView(plusWrap);
        taskInput = new EditText(this);
        taskInput.setHint("Message TapPilotX…");
        taskInput.setHintTextColor(Ui.FAINT);
        taskInput.setTextColor(Ui.TEXT);
        taskInput.setTextSize(16 * Ui.FONT);
        taskInput.setBackground(null);
        taskInput.setMaxLines(4);
        taskInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        taskInput.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
        if (!savedTaskText.isEmpty()) taskInput.setText(savedTaskText);
        taskInput.setOnEditorActionListener((v, a, e) -> {
            if (a == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                runAgent(); return true;
            }
            return false;
        });
        pill.addView(taskInput, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout voiceWrap = iconWrap(IconView.MIC, Ui.MUTED, 21, 9);
        voiceWrap.setOnClickListener(v -> startDictation(taskInput));
        pill.addView(voiceWrap);
        LinearLayout runWrap = new LinearLayout(this);
        runWrap.setGravity(Gravity.CENTER);
        runWrap.setBackground(Ui.accentBg(this));
        runWrap.addView(new IconView(this, IconView.SEND, Color.BLACK, 19),
            new LinearLayout.LayoutParams(Ui.dp(this, 19), Ui.dp(this, 19)));
        runWrap.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        Ui.pressable(runWrap);
        runWrap.setOnClickListener(v -> runAgent());
        pill.addView(runWrap);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
        plp.setMargins(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 12));
        contentHost.addView(pill, plp);
        Ui.enter(chatScroll, prefs.transition());
    }

    private void buildScheduled() {
        LinearLayout root = pageRoot("Scheduled tasks", "The task starts only when you approve it");
        root.addView(scheduleCard());
    }

    // ---------- Scheduled tasks (v3.0) ----------
    private LinearLayout scheduleCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this,
            "When the time comes, a notification will arrive — the task starts only if you tap Approve; "
            + "otherwise nothing runs. You can also say it in chat: "
            + "\u201cplay a song on YouTube at 9 tomorrow morning, every day\u201d.",
            12.5f, Ui.FAINT, false));
        org.json.JSONArray a = prefs.schedules();
        if (a.length() == 0)
            card.addView(Ui.text(this, "No scheduled tasks yet.", 14, Ui.MUTED, false));
        for (int i = 0; i < a.length(); i++) {
            JSONObject sch = a.optJSONObject(i); if (sch == null) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(Ui.surface2(this, 12));
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
            row.setLayoutParams(rlp);
            row.addView(Ui.text(this, sch.optString("task"), 14.5f, Ui.TEXT, true));
            row.addView(Ui.text(this, "⏰ " + ScheduleReceiver.describe(sch),
                12.5f, Ui.MUTED, false));
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            long id = sch.optLong("id");
            boolean enabled = sch.optBoolean("enabled", true);
            Button toggle = Ui.chip(this, enabled ? "Turn off" : "Turn on");
            toggle.setOnClickListener(v -> {
                try { sch.put("enabled", !enabled); } catch (Exception ignored) {}
                ScheduleReceiver.saveOne(prefs, sch);
                if (!enabled) ScheduleReceiver.arm(this, sch);
                else ScheduleReceiver.cancel(this, id);
                showScreen("scheduled", false);
            });
            Button edit = Ui.chip(this, "Edit");
            edit.setOnClickListener(v -> showScheduleDialog(sch));
            Button del = Ui.chip(this, "Delete");
            del.setOnClickListener(v -> {
                org.json.JSONArray out = new org.json.JSONArray();
                org.json.JSONArray cur = prefs.schedules();
                for (int j = 0; j < cur.length(); j++) {
                    JSONObject o = cur.optJSONObject(j);
                    if (o != null && o.optLong("id") != id) out.put(o);
                }
                prefs.saveSchedules(out);
                ScheduleReceiver.cancel(this, id);
                toast("Scheduled task deleted");
                showScreen("scheduled", false);
            });
            btns.addView(toggle); btns.addView(edit); btns.addView(del);
            row.addView(btns);
            card.addView(row);
        }
        Button add = Ui.button(this, "+ Schedule task", true);
        add.setOnClickListener(v -> showScheduleDialog(null));
        card.addView(add);
        return card;
    }

    private void showScheduleDialog(JSONObject existing) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        EditText taskEdit = Ui.input(this, "Task — e.g. play an Alfaaz song on YouTube",
            existing == null ? "" : existing.optString("task"), false, 2);
        box.addView(taskEdit);
        final long[] when = {existing == null
            ? ScheduleReceiver.nextOccurrence(9, 0, true) : existing.optLong("time")};
        final String[] repeat = {existing == null ? "none" : existing.optString("repeat", "none")};
        TextView whenView = Ui.text(this, "", 14, Ui.TEXT, true);
        Runnable refreshWhen = () -> whenView.setText("⏰ "
            + new SimpleDateFormat("EEE d MMM yyyy, h:mm a", Locale.ENGLISH)
                .format(new Date(when[0]))
            + ("daily".equals(repeat[0]) ? " · daily"
                : "weekly".equals(repeat[0]) ? " · weekly" : " · once"));
        refreshWhen.run();
        box.addView(whenView);
        Button pick = Ui.button(this, "Pick date / time", false);
        pick.setOnClickListener(v -> {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.setTimeInMillis(when[0]);
            new android.app.DatePickerDialog(this, (dp, y, mo, d) -> {
                new android.app.TimePickerDialog(this, (tp, h, mi) -> {
                    java.util.Calendar c2 = java.util.Calendar.getInstance();
                    c2.set(y, mo, d, h, mi, 0);
                    c2.set(java.util.Calendar.MILLISECOND, 0);
                    when[0] = c2.getTimeInMillis();
                    refreshWhen.run();
                }, cal.get(java.util.Calendar.HOUR_OF_DAY),
                    cal.get(java.util.Calendar.MINUTE), false).show();
            }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH),
                cal.get(java.util.Calendar.DAY_OF_MONTH)).show();
        });
        box.addView(pick);
        LinearLayout repRow = Ui.segmentedContainer(this);
        for (String[] r : new String[][]{{"none", "Once"}, {"daily", "Daily"},
                {"weekly", "Weekly"}}) {
            Button b = Ui.chip(this, r[1]);
            Ui.styleSegment(this, b, r[0].equals(repeat[0]));
            b.setOnClickListener(v -> {
                repeat[0] = r[0]; refreshWhen.run();
                for (int i = 0; i < repRow.getChildCount(); i++)
                    Ui.styleSegment(this, (Button) repRow.getChildAt(i),
                        new String[][]{{"none"},{"daily"},{"weekly"}}[i][0].equals(repeat[0]));
            });
            repRow.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        box.addView(repRow);
        new AlertDialog.Builder(this)
            .setTitle(existing == null ? "Schedule task" : "Edit scheduled task")
            .setView(box)
            .setPositiveButton("Save", (d, w) -> {
                String task = taskEdit.getText().toString().trim();
                if (task.isEmpty()) { toast("Write the task first"); return; }
                if (when[0] <= System.currentTimeMillis()
                        && "none".equals(repeat[0])) {
                    toast("That time is in the past — pick a future time"); return;
                }
                JSONObject sch = existing == null ? new JSONObject() : existing;
                try {
                    if (existing == null) sch.put("id", System.currentTimeMillis());
                    sch.put("task", task);
                    sch.put("time", when[0]);
                    sch.put("repeat", repeat[0]);
                    sch.put("enabled", true);
                } catch (Exception ignored) {}
                ScheduleReceiver.saveOne(prefs, sch);
                ScheduleReceiver.arm(this, sch);
                toast("⏰ Scheduled: " + ScheduleReceiver.describe(sch));
                appendLog("⏰ Schedule saved: " + task + " — "
                    + ScheduleReceiver.describe(sch));
                showScreen("scheduled", false);
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Create a schedule from chat natural language; returns description. */
    private String createScheduleFromChat(String task, long time, String repeat) {
        JSONObject sch = new JSONObject();
        try {
            sch.put("id", System.currentTimeMillis());
            sch.put("task", task);
            sch.put("time", time);
            sch.put("repeat", repeat == null ? "none" : repeat);
            sch.put("enabled", true);
        } catch (Exception ignored) {}
        ScheduleReceiver.saveOne(prefs, sch);
        ScheduleReceiver.arm(this, sch);
        return ScheduleReceiver.describe(sch);
    }


    // ---------- Unified conversation threads (v3.0) ----------
    private JSONObject currentThread(boolean create) {
        if (selectedChatId < 0) selectedChatId = prefs.activeChatId();
        JSONArray threads = prefs.chatThreads();
        for (int i = 0; i < threads.length(); i++) {
            JSONObject t = threads.optJSONObject(i);
            if (t != null && t.optLong("id") == selectedChatId) return t;
        }
        if (!create) return threads.length() > 0 ? threads.optJSONObject(0) : null;
        JSONObject t = new JSONObject();
        try {
            t.put("id", System.currentTimeMillis());
            t.put("title", "New chat");
            t.put("time", System.currentTimeMillis());
            t.put("messages", new JSONArray());
        } catch (Exception ignored) {}
        JSONArray n = new JSONArray();
        n.put(t);
        for (int i = 0; i < threads.length() && i < 29; i++) n.put(threads.opt(i));
        prefs.saveChatThreads(n);
        selectedChatId = t.optLong("id");
        prefs.setActiveChatId(selectedChatId);
        return t;
    }
    private void saveThread(JSONObject thread) {
        JSONArray threads = prefs.chatThreads();
        for (int i = 0; i < threads.length(); i++) {
            JSONObject t = threads.optJSONObject(i);
            if (t != null && t.optLong("id") == thread.optLong("id")) {
                try { threads.put(i, thread); } catch (Exception ignored) {}
                break;
            }
        }
        prefs.saveChatThreads(threads);
    }

    private void scrollChatToBottom() {
        if (chatScroll != null)
            chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }
    private void renderChatMessages() {
        if (chatMsgBox == null) return;
        chatMsgBox.removeAllViews();
        JSONObject thread = currentThread(false);
        JSONArray msgs = thread == null ? null : thread.optJSONArray("messages");
        if (msgs == null || msgs.length() == 0) {
            TextView empty = Ui.text(this,
                "Hello, " + prefs.userName() + "\nHow can I help you today?",
                24, Ui.TEXT, true);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(Ui.dp(this, 8), Ui.dp(this, 90), Ui.dp(this, 8), Ui.dp(this, 4));
            chatMsgBox.addView(empty);
            scrollChatToBottom();
            return;
        }
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject m = msgs.optJSONObject(i); if (m == null) continue;
            chatMsgBox.addView(chatBubble(m.optString("role"), m.optString("text")));
        }
        scrollChatToBottom();
    }
    private LinearLayout chatBubble(String role, String text) {
        boolean user = "user".equals(role);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(user ? Gravity.END : Gravity.START);
        TextView bubble = Ui.text(this, text, 15, user ? Color.BLACK : Ui.TEXT, false);
        bubble.setTextIsSelectable(true);
        bubble.setBackground(user ? Ui.accentBg(this) : Ui.glass(this, 26, 18));
        bubble.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
        blp.setMargins(user ? Ui.dp(this, 48) : Ui.dp(this, 2), Ui.dp(this, 5),
                       user ? Ui.dp(this, 2) : Ui.dp(this, 48), Ui.dp(this, 5));
        row.addView(bubble, blp);
        return row;
    }

    /** Task-history summary fed to chat so answers about past tasks are real. */
    private String taskHistorySummary() {
        JSONArray recs = prefs.records();
        if (recs.length() == 0) return "(no tasks yet)";
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("d MMM yyyy h:mm a", Locale.ENGLISH);
        for (int i = 0; i < recs.length() && sb.length() < 12000; i++) {
            JSONObject o = recs.optJSONObject(i); if (o == null) continue;
            sb.append("- [").append(fmt.format(new Date(o.optLong("time")))).append("] ")
              .append(o.optString("task")).append(" — status: ")
              .append(o.optString("status")).append("\n");
            JSONArray steps = o.optJSONArray("steps");
            if (steps != null) for (int j = 0; j < steps.length() && sb.length() < 12000; j++) {
                JSONObject so = steps.optJSONObject(j); if (so == null) continue;
                sb.append("    * ").append(so.optString("text"))
                  .append(" (").append(so.optString("status")).append(")\n");
            }
        }
        return sb.toString();
    }

    private void setDeepMode(boolean deep) {
        JSONObject th = currentThread(true);
        try { th.put("deep", deep); } catch (Exception ignored) {}
        saveThread(th);
        toast(deep ? "🔎 Deep Research ON (in this chat)" : "Normal mode");
        showScreen("home", false);
    }

    /** v3.0 unified conversation: chat + plan + task in ONE thread, like
     *  talking to Muse. Questions answered naturally, plans remembered in
     *  the thread, phone tasks confirmed first then executed, result
     *  reported back here. */

    // ---------- v3.10 start-word confirmation ----------
    private static String normWord(String text) {
        return text.trim().toLowerCase(Locale.US)
            .replaceAll("[!.।,]+$", "").trim();
    }
    private static boolean isStartWord(String text) {
        String w = normWord(text);
        return w.equals("start") || w.equals("shuru") || w.equals("শুরু")
            || w.equals("go") || w.equals("ok") || w.equals("okay")
            || w.equals("ha") || w.equals("hya") || w.equals("হ্যাঁ")
            || w.equals("yes") || w.equals("koro") || w.equals("shuru koro")
            || w.equals("start koro") || w.equals("chalo") || w.equals("chalao")
            || w.equals("confirm") || w.equals("✅") || w.equals("ha shuru koro");
    }
    private static boolean isCancelWord(String text) {
        String w = normWord(text);
        return w.equals("na") || w.equals("no") || w.equals("cancel")
            || w.equals("thak") || w.equals("বাদ") || w.equals("na thak");
    }
    /** Numbered instruction lines ("1. ... 2. ...") in a pasted task. */
    private static int numberedSteps(String text) {
        int n = 0;
        for (String line : text.split("\n"))
            if (line.trim().matches("^\\d+[.)]\\s+.+")) n++;
        return n;
    }
    /** Whether it looks like a phone task — held as pending even if the LLM calls it chat.
     *  v3.33: English/Bangla multi-step instructions too (the Settings
     *  dark-mode/font task previously matched nothing, fell into the
     *  LLM chat call and hung in "Thinking" with no reply). */
    private static boolean looksLikePhoneTask(String text) {
        String w = " " + text.trim().toLowerCase(Locale.US) + " ";
        boolean numbered = numberedSteps(text) >= 2;
        // v3.34: questions / how-to / scheduled requests must reach the
        // LLM chat (which can answer or schedule) — deterministic intake
        // was swallowing "How to enable dark mode in settings?" and
        // "kal sokal 9 tay YouTube e gaan chalao" as immediate tasks.
        if (!numbered && (w.contains("kivabe") || w.contains("keno ")
                || w.contains("ki hobe") || w.contains("how do i")
                || w.contains("how can i") || w.contains("how to ")
                || w.contains("what is ") || w.contains("explain")
                || w.contains("parbo") || w.contains("uchit")
                || w.trim().endsWith("?")
                || w.contains(" tomorrow") || w.contains(" kal ")
                || w.contains(" kalke") || w.contains("protidin")
                || w.contains("every day") || w.contains(" daily")
                || w.contains(" weekly") || w.contains("schedule")))
            return false;
        String[] actions = {"kholo", "khule", "open koro", "open karo", "chalao",
            "play koro", "search koro", "search dao", "download", "install",
            "message pathao", "msg pathao", "call koro", "kotha bole", "kotha bolo",
            "alochona koro", "alochona korbe", "uttor dibe", "uttor dao",
            "screenshot nao", "alarm dao", "alarm set", "setting bodlao",
            "likhe dao", "type koro", "pathiye dao", "dekho giye", "giye dekho",
            "on koro", "off koro", "giye ", "dhuke ", "navigate", "enable",
            "disable", "turn on", "turn off", "increase", "decrease",
            "open the", "open settings", "go to", "set koro", "change koro",
            "barao", "komao", "bariye", "komiye",
            "\u099a\u09be\u09b2\u09c1", "\u09ac\u09a8\u09cd\u09a7",
            "\u09ac\u09be\u09a1\u09bc\u09be\u0993", "\u0995\u09ae\u09be\u0993",
            "\u0996\u09cb\u09b2\u09cb", "\u0997\u09bf\u09af\u09bc\u09c7"};
        String[] places = {"chatgpt", "youtube", "play store", "whatsapp",
            "facebook", "instagram", "chrome", "gmail", "messenger", "tiktok",
            "app", "phone", "settings", "setting", "display", "brightness",
            "dark mode", "font", "accessibility",
            "\u09b8\u09c7\u099f\u09bf\u0982\u09b8"};
        boolean act = false, place = false;
        for (String a : actions) if (w.contains(a)) { act = true; break; }
        for (String a : places) if (w.contains(a)) { place = true; break; }
        if (act && place) return true;
        // A pasted multi-step instruction is a task, not a chat question.
        return numbered && (act || place);
    }
    private void restorePending(JSONObject thread) {
        if (thread == null) { pendingTask = null; pendingTasks = null; return; }
        String t = thread.optString("pending_task", "").trim();
        pendingTask = t.isEmpty() ? null : t;
        pendingTasks = null;
        JSONArray arr = thread.optJSONArray("pending_tasks");
        if (arr != null && arr.length() > 1) {
            pendingTasks = new java.util.ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                String ti = arr.optString(i, "").trim();
                if (!ti.isEmpty()) pendingTasks.add(ti);
            }
            if (pendingTasks.size() <= 1) pendingTasks = null;
        }
    }
    private void persistPending(JSONObject thread) {
        if (thread == null) return;
        try {
            if (pendingTask == null) {
                thread.remove("pending_task"); thread.remove("pending_tasks");
            } else {
                thread.put("pending_task", pendingTask);
                if (pendingTasks != null && pendingTasks.size() > 1)
                    thread.put("pending_tasks", new JSONArray(pendingTasks));
                else thread.remove("pending_tasks");
            }
        } catch (Exception ignored) {}
        saveThread(thread);
    }
    private void clearPending(JSONObject thread) {
        pendingTask = null; pendingTasks = null;
        persistPending(thread);
    }
    private void sendChat(String text) {
        // v3.11 "stop all" — deterministic local, offline/online, no LLM.
        // Running task/queue/scheduled/overlay all disappear; no popup remains.
        if (AgentService.isStopAllCommand(text)) {
            JSONObject th = currentThread(true);
            clearPending(th);
            chatGeneration++;
            chatBusy = false;
            AgentService.stopAll(this);
            appendUserMsg(th, text);
            appendChatReply(th, "⏹ Stopped everything — the running task, queue, "
                + "scheduled tasks and on-screen popups are all cleared.");
            renderChatMessages(); renderPendingTask();
            return;
        }
        // v3.7 feedback learning: corrections/preferences are remembered
        try { Handbook.captureFeedback(prefs, text); } catch (Exception ignored) {}
        String low = text.trim().toLowerCase(Locale.US);
        JSONObject curTh = currentThread(true);
        restorePending(curTh);
        if (isStartWord(text)) {
            appendUserMsg(curTh, text);
            if (pendingTask != null) {
                String t = pendingTask;
                java.util.List<String> ts = pendingTasks;
                clearPending(curTh);
                renderChatMessages(); renderPendingTask();
                if (ts != null && ts.size() > 1) runConfirmedQueue(ts);
                else runConfirmedTask(t);
                return;
            }
            // If the pending task was lost, run the last phone-task instruction.
            JSONArray ms = curTh.optJSONArray("messages");
            String lastTask = null;
            if (ms != null) for (int i = ms.length() - 1; i >= 0; i--) {
                JSONObject m = ms.optJSONObject(i);
                if (m == null || !"user".equals(m.optString("role"))) continue;
                String mt = m.optString("text", "");
                if (!isStartWord(mt) && looksLikePhoneTask(mt)) { lastTask = mt; break; }
            }
            if (lastTask != null) {
                renderChatMessages(); renderPendingTask();
                runConfirmedTask(lastTask);
            } else {
                appendChatReply(curTh, "I could not tell which task to start — "
                    + "tell me the task once, then just write 'start' and I will begin automatically.");
                renderChatMessages(); renderPendingTask();
            }
            return;
        }
        if (pendingTask != null && isCancelWord(text)) {
            clearPending(curTh);
            appendUserMsg(curTh, text);
            appendChatReply(curTh, "Okay, I will not do that task now. "
                + "The plan stays in this chat — say the word later and I will start it.");
            renderChatMessages(); renderPendingTask();
            return;
        }
        // v3.8 offline basic commands (no net/API key needed)
        String offline = OfflineEngine.tryHandle(this, text);
        if (offline != null) {
            JSONObject th = currentThread(true);
            appendUserMsg(th, text);
            appendChatReply(th, offline);
            Agents.timeline(prefs, "⚡ Offline: " + text);
            Agents.audit(prefs, "Offline command: " + text);
            renderChatMessages();
            return;
        }
        if (low.contains("notification summary") || low.equals("notification dekhao")
                || low.contains("notification gulo dekhao")) {
            JSONObject th = currentThread(true);
            appendUserMsg(th, text);
            appendChatReply(th, "🔔 Notification summary:\n"
                + NotifyAgentService.summary(prefs));
            renderChatMessages(); return;
        }
        if (low.contains("report export") || low.contains("report share")
                || low.contains("research report dao")) {
            JSONObject th = currentThread(true);
            appendUserMsg(th, text);
            String rep = prefs.raw("last_research", "");
            appendChatReply(th, rep.isEmpty()
                ? "No research report yet — ask a question with Deep Research, "
                    + "then I can export the report."
                : "Opening the report in the share sheet…");
            renderChatMessages();
            if (!rep.isEmpty()) shareText("TapPilotX research report", rep);
            return;
        }
        if (low.equals("replay") || low.contains("abar chalao")
                || low.contains("last task abar")) {
            JSONArray recs = prefs.records();
            JSONObject th = currentThread(true);
            appendUserMsg(th, text);
            if (recs.length() > 0) {
                String last = recs.optJSONObject(0).optString("task", "");
                appendChatReply(th, "↻ Replaying the last task: " + last);
                renderChatMessages();
                runConfirmedTask(last);
            } else {
                appendChatReply(th, "There is no previous task to replay.");
                renderChatMessages();
            }
            return;
        }
        // v3.33 deterministic task intake: a clear phone task (esp. a
        // long multi-step one) is answered LOCALLY and instantly —
        // plan from its own numbered steps, held pending for "start".
        // It never enters the LLM chat call, so it can never hang in
        // "Thinking" with no reply (Walid's Settings task bug).
        if (!currentThread(true).optBoolean("deep", false)
                && looksLikePhoneTask(text)) {
            JSONObject th = currentThread(true);
            appendUserMsg(th, text);
            StringBuilder plan = new StringBuilder();
            for (String line : text.split("\n")) {
                String ln = line.trim();
                if (ln.matches("^\\d+[.)]\\s+.+") && plan.length() < 900)
                    plan.append(ln).append("\n");
            }
            appendChatReply(th, "Bujhlam, task ta ready kore rekhechi."
                + (plan.length() > 0 ? "\n\n🗂 Plan:\n" + plan.toString().trim() : "")
                + "\n\n▶ Shudhu 'start' likho, ami accessibility diye step by step"
                + " kore verify kore janabo. Screenshot shudhu accessibility te"
                + " kichu na dekhalei nibo.");
            pendingTask = text; pendingTasks = null;
            persistPending(th);
            appendLog("🗂 Pending task (deterministic intake, starts on start): "
                + text.substring(0, Math.min(120, text.length())));
            renderChatMessages(); renderPendingTask();
            return;
        }
        if (chatBusy) { toast("A reply is on its way — wait a moment"); return; }
        JSONObject thread = currentThread(true);
        appendUserMsg(thread, text);
        if ("home".equals(screen) || "chat".equals(screen)) renderChatMessages();
        if (!prefs.hasKey()) {
            appendChatReply(thread, "Add your Gemini API key in Settings first, "
                + prefs.userName() + " — then I can both chat and run tasks.");
            renderChatMessages();
            return;
        }
        chatBusy = true;
        final int chatGen = chatGeneration;
        final boolean deep = thread.optBoolean("deep", false);
        if (chatMsgBox != null) {
            LinearLayout bubbleRow = chatBubble("agent",
                deep ? "🔎 Starting deep research…" : "Thinking…");
            researchProgress = (TextView) bubbleRow.getChildAt(0);
            chatMsgBox.addView(bubbleRow);
            scrollChatToBottom();
        }
        final JSONObject fThread = thread;
        JSONArray msgs = thread.optJSONArray("messages");
        final JSONArray fMsgs = msgs == null ? new JSONArray() : msgs;
        String name = prefs.userName();
        new Thread(() -> {
            String reply; String task = null; String schedDesc = null;
            java.util.List<String> taskList = null;
            try {
                LlmClient llm = new LlmClient(prefs);
                llm.setDeadlineMs(deep ? 120000 : 45000); // v3.34 real deadline
                llm.setLogger(msg -> runOnUiThread(() -> appendLog(msg)));
                llm.setPreferredModel(Agents.modelFor(text, deep));
                String system =
                    "You are TapPilotX, " + name + "'s personal phone assistant. "
                    + "This is ONE unified conversation: you chat, answer questions, "
                    + "make plans and REMEMBER them in this thread, and when " + name
                    + " wants something done ON THE PHONE (open app, search, play, "
                    + "send message, download, set alarm, change setting...) you "
                    + "propose it as a task for confirmation.\n"
                    + "Reply with ONE JSON object only: {\"type\":\"chat|plan|task|schedule\","
                    + "\"reply\":\"your natural reply\",\"task\":\"exact phone task "
                    + "instruction, for type=task/schedule\",\"plan\":\"short numbered "
                    + "plan, for plan/task\",\"datetime\":\"yyyy-MM-dd HH:mm for "
                    + "schedule\",\"repeat\":\"none|daily|weekly\",\"tasks\":[\"task1\",\"task2\"]}.\n"
                    + "MULTI-TASK (v3.7): if one instruction contains several separate phone tasks, use type=task and put each separate self-contained instruction in the tasks array (they run serially from the queue, each depending on the previous one); list them in the reply and ask for confirmation. For a single task, leave tasks empty.\n"
                    + Agents.rolePrompt(text, deep)
                    + Handbook.contextFor(prefs, text)
                    + "Current date/time: "
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.ENGLISH)
                        .format(new Date()) + ". type=schedule when he asks to do "
                    + "something at a future time / daily / weekly (e.g. tomorrow at 9 in the morning, "
                    + "every day at 10 at night, or the same in Bangla/Banglish): task + datetime (next occurrence) + "
                    + "repeat. Tell him a notification will ask Approve at that time "
                    + "and nothing runs without his approval.\n"
                    + "STYLE: warm, natural, human-like, like a helpful friend — NOT "
                    + "short robotic one-liners. Give proper, slightly longer answers "
                    + "with explanation when useful. Match " + name + "'s language: "
                    + "Reply in the language he speaks/writes: Roman Bangla/Banglish by default and whenever he uses it, Bangla script for "
                    + "Bangla script, English for English, and any other language when he asks or uses it. Use his name occasionally. "
                    + "Emojis sparingly.\n"
                    + "type=chat for questions/conversation. type=plan when he asks to "
                    + "plan/decide — discuss and remember the plan in the thread. "
                    + "type=task when he wants ANYTHING done in another app / on the phone — including talking/discussing with ChatGPT or another app, asking it questions, playing, searching, messaging. That is a phone task, NOT chat with you. reply "
                    + "must summarise what you will do and ask for confirmation "
                    + "(e.g. 'Shall I start?' / 'Shuru korbo?'), plan = steps you will follow, task = "
                    + "self-contained instruction for the operator agent including "
                    + "relevant details from the conversation/plan. Never claim a task "
                    + "is done before it runs. Answer past-task questions ONLY from "
                    + "TASK HISTORY. Never ask for/repeat passwords, OTPs or PINs; "
                    + "payment/sign-in/password steps need his own approval/entry.\n\n"
                    + "TASK HISTORY (newest first):\n" + taskHistorySummary();
                StringBuilder user = new StringBuilder();
                // v3.33: cap history (12 msgs, clipped) — pasted long
                // tasks in history bloated every chat prompt and slowed
                // / hung the reply.
                int from = Math.max(0, fMsgs.length() - 12);
                for (int i = from; i < fMsgs.length(); i++) {
                    JSONObject m = fMsgs.optJSONObject(i); if (m == null) continue;
                    String mt = m.optString("text");
                    if (mt.length() > 700) mt = mt.substring(0, 700) + "…";
                    user.append("user".equals(m.optString("role")) ? name + ": " : "Agent: ")
                        .append(mt).append("\n");
                }
                String raw;
                // v3.33 hard chat timeout: "Thinking…" can never hang
                // forever. The call runs on a worker; on timeout the UI
                // is freed with an honest reply (task held pending).
                final String[] rawBox = {null};
                final Exception[] errBox = {null};
                Thread chatWorker = new Thread(() -> {
                try {
                if (deep) {
                    // Stage 1: decompose into sub-questions.
                    runOnUiThread(() -> { if (researchProgress != null)
                        researchProgress.setText("🔎 Breaking the question into sub-questions…"); });
                    String subs = "";
                    try {
                        subs = llm.completePlain(
                            "Break the user's latest question into 3-6 concrete "
                            + "sub-questions that must be answered for a thorough "
                            + "reply. List them numbered, nothing else.",
                            user.toString()).trim();
                    } catch (Exception ignored) {}
                    final String subsFinal = subs;
                    runOnUiThread(() -> { if (researchProgress != null)
                        researchProgress.setText("🔎 Researching"
                            + (subsFinal.isEmpty() ? "…" : " — sub-questions:\n" + subsFinal)); });
                    String deepSystem = system
                        + "\n\nDEEP RESEARCH MODE: think much longer and deeper. "
                        + "Work through each sub-question, weigh evidence and "
                        + "trade-offs, use web search grounding when available for "
                        + "current facts, and give a DETAILED structured answer/plan "
                        + "in the reply field (headings, steps, pros/cons, concrete "
                        + "recommendation). SOURCE CREDIBILITY (v3.7): judge each source's "
                    + "authority, date and relevance; cross-check important claims, "
                    + "state disagreements/uncertainty clearly, and structure the "
                    + "report with summary/findings/limitations/citations. "
                    + "Cite sources when web was used; if unsure "
                        + "say so instead of inventing. Still reply ONE JSON object; "
                        + "put the full detailed answer inside \"reply\" (sources "
                        + "appended after the JSON by the system are fine to keep).";
                    String deepUser = user.toString()
                        + (subs.isEmpty() ? "" : "\n\nSUB-QUESTIONS TO COVER:\n" + subs);
                    rawBox[0] = llm.completeDeep(deepSystem, deepUser).trim();
                    runOnUiThread(() -> { if (researchProgress != null)
                        researchProgress.setText("🔎 Putting the answer together…"); });
                } else {
                    rawBox[0] = llm.completePlain(system, user.toString()).trim();
                }
                } catch (Exception e) { errBox[0] = e; }
                }, "tappilot-chat-llm");
                chatWorker.setDaemon(true);
                chatWorker.start();
                chatWorker.join(deep ? 120000 : 45000);
                if (chatWorker.isAlive())
                    throw new Exception("⏱️ Reply is taking too long ("
                        + (deep ? 120 : 45) + "s) — connection/model slow. "
                        + "Task hole 'start' likho, ami shuru kore dibo; "
                        + "na hole abar bolo.");
                if (errBox[0] != null) throw errBox[0];
                raw = rawBox[0] == null ? "" : rawBox[0];
                try {
                    JSONObject o = LlmClient.parseAction(raw);
                    reply = o.optString("reply", "").trim();
                    String plan = o.optString("plan", "").trim();
                    if (!plan.isEmpty() && !reply.contains(plan))
                        reply = reply + "\n\n🗂 Plan:\n" + plan;
                    if ("task".equals(o.optString("type", ""))
                            && !o.optString("task", "").trim().isEmpty())
                        task = o.optString("task", "").trim();
                    org.json.JSONArray tarr = o.optJSONArray("tasks");
                    if (tarr != null && tarr.length() > 1) {
                        taskList = new java.util.ArrayList<>();
                        for (int i = 0; i < tarr.length(); i++) {
                            String ti = tarr.optString(i, "").trim();
                            if (!ti.isEmpty()) taskList.add(ti);
                        }
                        if (taskList.size() > 1 && task == null)
                            task = String.join(" + ", taskList);
                        if (taskList.size() <= 1) taskList = null;
                    }
                    if ("schedule".equals(o.optString("type", ""))
                            && !o.optString("task", "").trim().isEmpty()) {
                        try {
                            Date dt = new SimpleDateFormat("yyyy-MM-dd HH:mm",
                                Locale.ENGLISH).parse(o.optString("datetime", ""));
                            if (dt != null) {
                                String rep = o.optString("repeat", "none");
                                if (!rep.equals("daily") && !rep.equals("weekly"))
                                    rep = "none";
                                long tms = dt.getTime();
                                if (tms <= System.currentTimeMillis()
                                        && !"none".equals(rep))
                                    tms += "daily".equals(rep) ? 86400000L : 604800000L;
                                final long ft = tms; final String fr = rep;
                                final String ftask = o.optString("task", "").trim();
                                final String[] desc = {null};
                                runOnUiThread(() -> desc[0] =
                                    createScheduleFromChat(ftask, ft, fr));
                                Thread.sleep(300);
                                schedDesc = desc[0];
                            }
                        } catch (Exception ignored) {}
                    }
                    if (reply.isEmpty()) reply = raw;
                } catch (Exception parseFail) {
                    reply = raw; // plain-text fallback
                }
                if (reply.isEmpty()) reply = "Hmm, I did not get an answer — could you say that again?";
            } catch (Exception e) {
                String em = e.getMessage() == null ? "" : e.getMessage();
                reply = "Sorry " + name + ", I can't answer right now: " + em
                    + (em.contains("HTTP 429") ? ""
                       : "\nCheck your connection or API key and say it again — I'm here.");
            }
            if (deep && reply != null && reply.length() > 200)
                prefs.putRaw("last_research", reply);
            java.util.List<String> ftasks = taskList;
            String r = reply + (schedDesc != null
                ? "\n\n⏰ Scheduled: " + schedDesc
                    + ". When the time comes, a notification will ask you to Approve."
                : ""); String t = task;
            String ft = t; String fr = r;
            if (ft == null && looksLikePhoneTask(text)) {
                ft = text;
                fr = r + "\n\n▶ I have the task ready — just write 'start' and "
                    + "I will begin automatically, with no extra confirmation.";
            }
            final String fTask = ft; final String fReply = fr;
            runOnUiThread(() -> {
                if (chatGen != chatGeneration) return; // stop-all happened
                chatBusy = false;
                appendChatReply(fThread, fReply);
                if (fTask != null) {
                    pendingTask = fTask;
                    pendingTasks = ftasks;
                    persistPending(fThread);
                    appendLog("🗂 Pending task (starts when you write start): " + fTask);
                }
                if ("home".equals(screen) || "chat".equals(screen)) {
                    renderChatMessages(); renderPendingTask();
                }
            });
        }, "tappilot-chat").start();
    }
    private void appendUserMsg(JSONObject thread, String text) {
        JSONArray msgs = thread.optJSONArray("messages");
        if (msgs == null) { msgs = new JSONArray();
            try { thread.put("messages", msgs); } catch (Exception ignored) {} }
        try {
            JSONObject um = new JSONObject();
            um.put("role", "user"); um.put("text", text);
            um.put("time", System.currentTimeMillis());
            msgs.put(um);
            if ("New chat".equals(thread.optString("title")))
                thread.put("title", text.length() > 36 ? text.substring(0, 36) + "…" : text);
            thread.put("time", System.currentTimeMillis());
        } catch (Exception ignored) {}
        saveThread(thread);
    }
    /** Confirmation card for a proposed phone task, inside the conversation. */
    private void renderPendingTask() {
        if (pendingBox == null) return;
        restorePending(currentThread(false));
        pendingBox.removeAllViews();
        if (pendingTask == null) return;
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, "▶ Task ready — write 'start' to begin", 15, Ui.TEXT, true));
        card.addView(Ui.text(this, pendingTask, 14, Ui.MUTED, false));
        if (pendingTasks != null && pendingTasks.size() > 1) {
            StringBuilder q = new StringBuilder("🗂 Queue (runs serially):\n");
            for (int i = 0; i < pendingTasks.size(); i++)
                q.append(i + 1).append(". ").append(pendingTasks.get(i)).append("\n");
            card.addView(Ui.text(this, q.toString().trim(), 13.5f, Ui.MUTED, false));
        }
        card.addView(Ui.text(this, "⏱ " + Handbook.estimate(pendingTask),
            12.5f, Ui.FAINT, false));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button go = Ui.button(this, "Yes, start it", true);
        go.setOnClickListener(v -> {
            String t = pendingTask;
            java.util.List<String> ts = pendingTasks;
            clearPending(currentThread(true));
            renderPendingTask();
            if (ts != null && ts.size() > 1) runConfirmedQueue(ts);
            else runConfirmedTask(t);
        });
        Button no = Ui.button(this, "No, leave it", false);
        no.setOnClickListener(v -> {
            clearPending(currentThread(true)); renderPendingTask();
            JSONObject th = currentThread(true);
            appendChatReply(th, "Okay, I will not do it now. Tell me later if you want it.");
            renderChatMessages();
        });
        row.addView(go, new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(no, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(row);
        pendingBox.addView(card);
    }
    private void runConfirmedTask(String task) {
        if (!prefs.hasKey()) { toast("Add your API key in Settings first");
            // v3.34: pending was already cleared by "start" — restore it
            // so the task is not lost; after adding the key, "start" works.
            pendingTask = task; pendingTasks = null;
            persistPending(currentThread(true)); renderPendingTask();
            showScreen("settings", true); return; }
        JSONObject th = currentThread(true);
        appendChatReply(th, "Okay " + prefs.userName()
            + ", starting the task: " + task
            + "\nYou can watch the progress in the overlay; I will report back here when it finishes.");
        renderChatMessages();
        awaitingTaskReport = true;
        ensureAccessibilityThen(() -> {
            appendLog("Running: " + task);
            AgentService.start(this, task);
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
    }
    /** v3.7: run several tasks serially from the queue (with dependencies). */
    private void runConfirmedQueue(java.util.List<String> tasks) {
        if (!prefs.hasKey()) { toast("Add your API key in Settings first");
            pendingTasks = tasks;
            pendingTask = String.join(" + ", tasks);
            persistPending(currentThread(true)); renderPendingTask();
            showScreen("settings", true); return; }
        JSONObject th = currentThread(true);
        StringBuilder sb = new StringBuilder("Okay " + prefs.userName()
            + ", I have queued " + tasks.size() + " tasks; when one finishes, "
            + "the next starts on its own:\n");
        for (int i = 0; i < tasks.size(); i++)
            sb.append(i + 1).append(". ").append(tasks.get(i)).append("\n");
        appendChatReply(th, sb.toString().trim());
        renderChatMessages();
        awaitingTaskReport = true;
        ensureAccessibilityThen(() -> {
            appendLog("Queue running: " + tasks.size() + " tasks");
            AgentService.startQueue(this, tasks);
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        });
    }
    private void appendChatReply(JSONObject thread, String reply) {
        JSONArray msgs = thread.optJSONArray("messages");
        if (msgs == null) { msgs = new JSONArray(); try { thread.put("messages", msgs); } catch (Exception ignored) {} }
        try {
            JSONObject am = new JSONObject();
            am.put("role", "agent"); am.put("text", reply);
            am.put("time", System.currentTimeMillis());
            msgs.put(am);
            while (msgs.length() > 200) msgs.remove(0);
        } catch (Exception ignored) {}
        saveThread(thread);
        if ("chat".equals(screen) || "home".equals(screen)) renderChatMessages();
    }

    // ---------- Task History checklist ----------
    private void buildHistory() {
        LinearLayout root = pageRoot("Tasks", "History and step checklists");
        JSONArray recs = prefs.records();
        if (recs.length() == 0) {
            LinearLayout empty = Ui.card(this);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.addView(Ui.text(this, "No tasks yet", 17, Ui.TEXT, true));
            TextView sub = Ui.text(this, "Run your first task from Home and it will appear here with its step checklist.",
                13, Ui.MUTED, false);
            sub.setGravity(Gravity.CENTER);
            empty.addView(sub);
            Button go = Ui.button(this, "Go to Home", true);
            go.setOnClickListener(v -> showScreen("home", true));
            empty.addView(go);
            root.addView(empty);
            return;
        }
        for (int i = 0; i < recs.length(); i++) {
            JSONObject o = recs.optJSONObject(i); if (o == null) continue;
            long id = o.optLong("id");
            LinearLayout card = Ui.card(this);
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = Ui.text(this, o.optString("task"), 16, Ui.TEXT, true);
            t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            head.addView(statusBadge(o.optString("status", "done")));
            head.addView(iconBtn(IconView.EDIT, v -> editTextDialog("Edit task", o.optString("task"), val -> {
                JSONArray a = prefs.records();
                for (int j = 0; j < a.length(); j++) {
                    JSONObject r = a.optJSONObject(j);
                    if (r != null && r.optLong("id") == id) try { r.put("task", val); } catch (Exception ignored) {}
                }
                prefs.saveRecords(a); showScreen("history", false);
            })));
            head.addView(iconBtn(IconView.TRASH, v -> { deleteRecord(id); showScreen("history", false); }));
            card.addView(head);
            TextView when = Ui.text(this,
                new SimpleDateFormat("d MMM yyyy · h:mm a", Locale.ENGLISH).format(new Date(o.optLong("time"))),
                12, Ui.FAINT, false);
            when.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 2));
            card.addView(when);
            JSONArray steps = o.optJSONArray("steps");
            LinearLayout stepsBox = new LinearLayout(this);
            stepsBox.setOrientation(LinearLayout.VERTICAL);
            boolean longSteps = steps != null && steps.length() > 3;
            if (longSteps) stepsBox.setVisibility(View.GONE);
            if (steps != null) for (int j = 0; j < steps.length(); j++) {
                JSONObject so = steps.optJSONObject(j); if (so == null) continue;
                int stepIdx = j;
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(Ui.surface2(this, 12));
                row.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
                row.setLayoutParams(rlp);
                row.addView(new IconView(this, stepIcon(so.optString("text")), Ui.MUTED, 17),
                    new LinearLayout.LayoutParams(Ui.dp(this, 17), Ui.dp(this, 17)));
                TextView st = Ui.text(this, "  " + so.optString("text"), 14, Ui.TEXT, false);
                row.addView(st, new LinearLayout.LayoutParams(0, -2, 1f));
                row.addView(statusCircle(so.optString("status", "done")));
                row.addView(iconBtn(IconView.EDIT, v -> editTextDialog("Edit step", so.optString("text"), val -> {
                    JSONArray a = prefs.records();
                    for (int k = 0; k < a.length(); k++) {
                        JSONObject r = a.optJSONObject(k);
                        if (r != null && r.optLong("id") == id) {
                            JSONArray ss = r.optJSONArray("steps");
                            if (ss != null && stepIdx < ss.length())
                                try { ss.getJSONObject(stepIdx).put("text", val); } catch (Exception ignored) {}
                        }
                    }
                    prefs.saveRecords(a); showScreen("history", false);
                })));
                row.addView(iconBtn(IconView.TRASH, v -> {
                    JSONArray a = prefs.records();
                    for (int k = 0; k < a.length(); k++) {
                        JSONObject r = a.optJSONObject(k);
                        if (r != null && r.optLong("id") == id) {
                            JSONArray ss = r.optJSONArray("steps");
                            if (ss != null) ss.remove(stepIdx);
                        }
                    }
                    prefs.saveRecords(a); showScreen("history", false);
                }));
                stepsBox.addView(row);
            }
            card.addView(stepsBox);
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            if (steps != null && steps.length() > 0) {
                Button toggle = Ui.chip(this, longSteps
                    ? "Show " + steps.length() + " steps" : "Hide steps");
                if (!longSteps) stepsBox.setVisibility(View.VISIBLE);
                toggle.setOnClickListener(v -> {
                    boolean show = stepsBox.getVisibility() != View.VISIBLE;
                    stepsBox.setVisibility(show ? View.VISIBLE : View.GONE);
                    toggle.setText(show ? "Hide steps" : "Show " + steps.length() + " steps");
                });
                actions.addView(toggle);
            }
            Button again = Ui.chip(this, "Re-run");
            String task = o.optString("task");
            again.setOnClickListener(v -> { showScreen("home", true); taskInput.setText(task); });
            actions.addView(again);
            card.addView(actions);
            root.addView(card);
        }
        Button clear = Ui.button(this, "Clear all history", false);
        clear.setOnClickListener(v -> { prefs.clearHistory(); showScreen("history", false); });
        root.addView(clear);
    }
    private TextView statusCircle(String status) {
        String glyph; int color;
        switch (status) {
            case "done": glyph = "✓"; color = Ui.OK; break;
            case "running": glyph = "◐"; color = Ui.VIOLET; break;
            case "failed": glyph = "✕"; color = Ui.DANGER; break;
            case "stopped": glyph = "■"; color = Ui.MUTED; break;
            default: glyph = "○"; color = Ui.MUTED; break;
        }
        TextView t = Ui.text(this, glyph, 17, color, true);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setStroke(Ui.dp(this, 2), color);
        ring.setColor(Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)));
        t.setBackground(ring);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 7), Ui.dp(this, 3), Ui.dp(this, 7), Ui.dp(this, 3));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 8), 0);
        t.setLayoutParams(lp);
        return t;
    }
    private TextView statusBadge(String status) {
        int color; String label;
        switch (status) {
            case "done": color = Ui.OK; label = "Done"; break;
            case "running": color = Ui.VIOLET; label = "Running"; break;
            case "failed": color = Ui.DANGER; label = "Failed"; break;
            case "stopped": color = Ui.WARN; label = "Stopped"; break;
            case "idle": color = Ui.MUTED; label = "Idle"; break;
            default: color = Ui.MUTED; label = status; break;
        }
        TextView b = Ui.badge(this, label, color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(Ui.dp(this, 8), 0, Ui.dp(this, 2), 0);
        b.setLayoutParams(lp);
        return b;
    }
    private int stepIcon(String text) {
        String s = text.toLowerCase(Locale.US);
        if (s.contains("mail") || s.contains("email")) return IconView.MESSAGE;
        if (s.contains("open") || s.contains("khul")) return IconView.GRID;
        if (s.contains("type") || s.contains("likh") || s.contains("input")) return IconView.TYPE;
        if (s.contains("click") || s.contains("tap")) return IconView.HAND;
        if (s.contains("scroll") || s.contains("swipe")) return IconView.SWIPE;
        if (s.contains("wait")) return IconView.WAIT;
        if (s.contains("search")) return IconView.SEARCH;
        if (s.contains("done") || s.contains("complete")) return IconView.CHECK;
        return IconView.ACTIVITY;
    }
    private LinearLayout iconWrap(int icon, int color, float sizeDp, int padDp) {
        LinearLayout w = new LinearLayout(this);
        w.setGravity(Gravity.CENTER);
        IconView iv = new IconView(this, icon, color, sizeDp);
        w.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, sizeDp), Ui.dp(this, sizeDp)));
        w.setPadding(Ui.dp(this, padDp), Ui.dp(this, padDp), Ui.dp(this, padDp), Ui.dp(this, padDp));
        Ui.pressable(w);
        return w;
    }
    private LinearLayout iconBtn(int icon, View.OnClickListener l) {
        LinearLayout w = iconWrap(icon, Ui.MUTED, 18, 8);
        w.setOnClickListener(l);
        return w;
    }
    private interface TextCallback { void onText(String v); }
    private void editTextDialog(String title, String value, TextCallback cb) {
        EditText input = Ui.input(this, "", value, false, 2);
        new AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("Save", (d, w) -> cb.onText(input.getText().toString().trim()))
            .setNegativeButton("Cancel", null).show();
    }
    private void deleteRecord(long id) {
        JSONArray a = prefs.records(); JSONArray n = new JSONArray();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && o.optLong("id") != id) n.put(o);
        }
        prefs.saveRecords(n);
    }

    // ---------- Automation Flows ----------
    private void buildFlows() {
        LinearLayout root = pageRoot("Flows", "Visual automation, no AI needed");
        JSONArray flows = prefs.flows();
        Button create = Ui.button(this, "+  Create Flow", true);
        create.setOnClickListener(v -> editTextDialog("Flow name", "Morning Routine", name -> {
            JSONArray a = prefs.flows();
            try {
                JSONObject f = new JSONObject();
                f.put("name", name.isEmpty() ? "Flow" : name);
                f.put("steps", new JSONArray());
                a.put(f); prefs.saveFlows(a);
                selectedFlow = a.length() - 1;
            } catch (Exception ignored) {}
            showScreen("flows", false);
        }));
        root.addView(create);
        if (flows.length() == 0) {
            LinearLayout empty = Ui.card(this);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setPadding(Ui.dp(this, 20), Ui.dp(this, 28), Ui.dp(this, 20), Ui.dp(this, 24));
            IconView fi = new IconView(this, IconView.FLOWS, Ui.ACCENT, 34);
            LinearLayout.LayoutParams filp = new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34));
            filp.gravity = Gravity.CENTER_HORIZONTAL;
            filp.setMargins(0, 0, 0, Ui.dp(this, 10));
            empty.addView(fi, filp);
            TextView et = Ui.text(this, "No flows yet", 17, Ui.TEXT, true);
            et.setGravity(Gravity.CENTER);
            empty.addView(et);
            TextView es = Ui.text(this,
                "Build a routine from simple steps — open an app, wait, tap, type — and run it any time without AI.",
                13, Ui.MUTED, false);
            es.setGravity(Gravity.CENTER);
            es.setPadding(Ui.dp(this, 6), Ui.dp(this, 5), Ui.dp(this, 6), Ui.dp(this, 6));
            empty.addView(es);
            root.addView(empty);
            return;
        }
        if (selectedFlow < 0 || selectedFlow >= flows.length()) selectedFlow = 0;
        for (int i = 0; i < flows.length(); i++) {
            JSONObject f = flows.optJSONObject(i); if (f == null) continue;
            int idx = i;
            Button b = Ui.button(this, f.optString("name")
                + "  (" + (f.optJSONArray("steps") == null ? 0 : f.optJSONArray("steps").length()) + " steps)",
                i == selectedFlow);
            b.setOnClickListener(v -> { selectedFlow = idx; showScreen("flows", false); });
            root.addView(b);
        }
        JSONObject flow = flows.optJSONObject(selectedFlow);
        if (flow == null) return;
        JSONArray steps = flow.optJSONArray("steps");
        if (steps == null) { steps = new JSONArray(); try { flow.put("steps", steps); } catch (Exception ignored) {} }
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, flow.optString("name"), 20, Ui.TEXT, true));
        for (int j = 0; j < steps.length(); j++) {
            JSONObject so = steps.optJSONObject(j); if (so == null) continue;
            int stepIdx = j;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.surface2(this, 12));
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
            row.setLayoutParams(rlp);
            LinearLayout iconBadge = iconWrap(flowStepIcon(so.optString("type")), Ui.ACCENT, 18, 8);
            iconBadge.setBackground(Ui.accentSoft(this, 10));
            LinearLayout.LayoutParams iblp = new LinearLayout.LayoutParams(-2, -2);
            iblp.setMargins(0, 0, Ui.dp(this, 10), 0);
            iconBadge.setLayoutParams(iblp);
            row.addView(iconBadge);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(Ui.text(this, flowStepTitle(so.optString("type")), 15, Ui.TEXT, true));
            texts.addView(Ui.text(this, so.optString("value"), 13, Ui.MUTED, false));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(iconBtn(IconView.ARROW_UP, v -> moveFlowStep(stepIdx, -1)));
            row.addView(iconBtn(IconView.ARROW_DOWN, v -> moveFlowStep(stepIdx, 1)));
            row.addView(iconBtn(IconView.TRASH, v -> {
                JSONArray a = prefs.flows();
                JSONObject fl = a.optJSONObject(selectedFlow);
                if (fl != null && fl.optJSONArray("steps") != null) fl.optJSONArray("steps").remove(stepIdx);
                prefs.saveFlows(a); showScreen("flows", false);
            }));
            card.addView(row);
            if (j < steps.length() - 1) {
                TextView dots = Ui.text(this, "⋮", 14, Ui.FAINT, true);
                dots.setGravity(Gravity.CENTER);
                card.addView(dots);
            }
        }
        String[] types = {"open_app", "wait", "click", "input", "swipe", "back"};
        LinearLayout addRow1 = new LinearLayout(this); addRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout addRow2 = new LinearLayout(this); addRow2.setOrientation(LinearLayout.HORIZONTAL);
        for (int k = 0; k < types.length; k++) {
            String type = types[k];
            Button add = Ui.chip(this, "+ " + flowStepTitle(type));
            add.setOnClickListener(v -> addFlowStep(type));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
            (k < 3 ? addRow1 : addRow2).addView(add, lp);
        }
        card.addView(addRow1); card.addView(addRow2);
        Button runFlow = Ui.button(this, "Run flow", true);
        runFlow.setOnClickListener(v -> {
            JSONObject fl = prefs.flows().optJSONObject(selectedFlow);
            if (fl == null) return;
            ensureAccessibilityThen(() -> {
                AgentService.startFlow(this, fl.toString());
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
        });
        card.addView(runFlow);
        Button delFlow = Ui.button(this, "Delete flow", false);
        delFlow.setOnClickListener(v -> {
            JSONArray a = prefs.flows(); a.remove(selectedFlow);
            prefs.saveFlows(a); selectedFlow = -1; showScreen("flows", false);
        });
        card.addView(delFlow);
        root.addView(card);
    }
    private String flowStepTitle(String type) {
        switch (type) {
            case "open_app": return "Open App";
            case "wait": return "Wait";
            case "click": return "Click";
            case "input": return "Input Text";
            case "swipe": return "Swipe";
            case "back": return "Back";
            default: return type;
        }
    }
    private int flowStepIcon(String type) {
        switch (type) {
            case "open_app": return IconView.GRID;
            case "wait": return IconView.WAIT;
            case "click": return IconView.HAND;
            case "input": return IconView.TYPE;
            case "swipe": return IconView.SWIPE;
            case "back": return IconView.BACK;
            default: return IconView.ACTIVITY;
        }
    }
    private void addFlowStep(String type) {
        String hint, def;
        switch (type) {
            case "open_app": hint = "App name (e.g. Gmail)"; def = "Gmail"; break;
            case "wait": hint = "Seconds (e.g. 3)"; def = "3"; break;
            case "click": hint = "Button text (e.g. Sign In)"; def = "Sign In"; break;
            case "input": hint = "Text to type"; def = ""; break;
            case "swipe": hint = "up / down / left / right"; def = "up"; break;
            default: hint = "Back (no value needed)"; def = ""; break;
        }
        editTextDialog(flowStepTitle(type) + " — " + hint, def, val -> {
            JSONArray a = prefs.flows();
            JSONObject fl = a.optJSONObject(selectedFlow);
            if (fl == null) return;
            JSONArray steps = fl.optJSONArray("steps");
            if (steps == null) { steps = new JSONArray(); try { fl.put("steps", steps); } catch (Exception ignored) {} }
            try {
                JSONObject so = new JSONObject();
                so.put("type", type); so.put("value", val);
                steps.put(so);
            } catch (Exception ignored) {}
            prefs.saveFlows(a); showScreen("flows", false);
        });
    }
    private void moveFlowStep(int idx, int dir) {
        JSONArray a = prefs.flows();
        JSONObject fl = a.optJSONObject(selectedFlow);
        if (fl == null) return;
        JSONArray steps = fl.optJSONArray("steps");
        if (steps == null) return;
        int to = idx + dir;
        if (to < 0 || to >= steps.length()) return;
        try {
            Object tmp = steps.get(idx);
            steps.put(idx, steps.get(to));
            steps.put(to, tmp);
        } catch (Exception ignored) {}
        prefs.saveFlows(a); showScreen("flows", false);
    }

    // ---------- Agents dashboard ----------
    private void buildAgents() {
        LinearLayout root = pageRoot("Agents", "Overview and recent activity");
        JSONArray recs = prefs.records();
        int done = 0, failed = 0, running = 0, totalSteps = 0;
        for (int i = 0; i < recs.length(); i++) {
            JSONObject o = recs.optJSONObject(i); if (o == null) continue;
            String st = o.optString("status");
            if ("done".equals(st)) done++;
            else if ("failed".equals(st)) failed++;
            else if ("running".equals(st)) running++;
            JSONArray steps = o.optJSONArray("steps");
            if (steps != null) totalSteps += steps.length();
        }
        int finished = done + failed;
        int rate = finished == 0 ? 0 : Math.round(done * 100f / finished);
        root.addView(Ui.section(this, "Overview"));
        root.addView(statPair(IconView.AGENTS, "Active agents", AgentService.running ? "1" : "0",
            IconView.FLOWS, "Running workflows", String.valueOf(running)));
        root.addView(statPair(IconView.TASKS, "Tasks completed", String.valueOf(done),
            IconView.GAUGE, "Success rate", rate + "%"));
        root.addView(statPair(IconView.LIST, "Total steps", String.valueOf(totalSteps),
            IconView.HISTORY, "Total tasks", String.valueOf(recs.length())));

        root.addView(Ui.section(this, "Quick actions"));
        LinearLayout quick = Ui.card(this);
        Button newTask = Ui.button(this, "New task", true);
        newTask.setOnClickListener(v -> showScreen("home", true));
        quick.addView(newTask);
        Button flows = Ui.button(this, "Create automation flow", false);
        flows.setOnClickListener(v -> showScreen("flows", true));
        quick.addView(flows);
        Button history = Ui.button(this, "View task history", false);
        history.setOnClickListener(v -> showScreen("history", true));
        quick.addView(history);
        root.addView(quick);

        root.addView(Ui.section(this, "Agent status"));
        LinearLayout agent = Ui.card(this);
        LinearLayout agentHead = new LinearLayout(this);
        agentHead.setOrientation(LinearLayout.HORIZONTAL);
        agentHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout agentIcon = iconWrap(IconView.AGENTS, Ui.ACCENT, 20, 9);
        agentIcon.setBackground(Ui.accentSoft(this, 11));
        agentHead.addView(agentIcon);
        LinearLayout agentTitles = new LinearLayout(this);
        agentTitles.setOrientation(LinearLayout.VERTICAL);
        agentTitles.setPadding(Ui.dp(this, 12), 0, 0, 0);
        agentTitles.addView(Ui.text(this, "TapPilotX", 16, Ui.TEXT, true));
        agentTitles.addView(Ui.text(this, "Model · " + prefs.geminiModel(), 12.5f, Ui.MUTED, false));
        agentHead.addView(agentTitles, new LinearLayout.LayoutParams(0, -2, 1f));
        agentHead.addView(statusBadge(AgentService.running ? "running" : "idle"));
        agent.addView(agentHead);
        agent.addView(Ui.divider(this));
        agent.addView(Ui.text(this, AgentService.running
            ? "Running a task now. Use the floating panel to pause or stop."
            : "Idle — ready for the next task.",
            13, Ui.MUTED, false));
        root.addView(agent);

        root.addView(Ui.section(this, "Recent activity"));
        LinearLayout recent = Ui.card(this);
        if (recs.length() == 0)
            recent.addView(Ui.text(this, "No activity yet.", 13, Ui.MUTED, false));
        for (int i = 0; i < Math.min(8, recs.length()); i++) {
            JSONObject o = recs.optJSONObject(i); if (o == null) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(statusCircle(o.optString("status", "done")));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView t = Ui.text(this, o.optString("task"), 14, Ui.TEXT, false);
            t.setMaxLines(1); t.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(t);
            texts.addView(Ui.text(this,
                new SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(new Date(o.optLong("time"))),
                12, Ui.MUTED, false));
            row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
            recent.addView(row);
        }
        root.addView(recent);
    }
    private LinearLayout statPair(int i1, String l1, String v1, int i2, String l2, String v2) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Object[][] pairs = {{i1, l1, v1}, {i2, l2, v2}};
        for (Object[] pair : pairs) {
            LinearLayout c = Ui.card(this);
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(new IconView(this, (Integer) pair[0], Ui.ACCENT, 16),
                new LinearLayout.LayoutParams(Ui.dp(this, 16), Ui.dp(this, 16)));
            TextView label = Ui.text(this, (String) pair[1], 12.5f, Ui.MUTED, true);
            label.setPadding(Ui.dp(this, 7), 0, 0, 0);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            head.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            c.addView(head);
            TextView num = Ui.tabular(this, (String) pair[2], 30, Ui.TEXT);
            num.setPadding(0, Ui.dp(this, 6), 0, 0);
            c.addView(num);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(Ui.dp(this, 5), Ui.dp(this, 5), Ui.dp(this, 5), Ui.dp(this, 5));
            row.addView(c, lp);
        }
        return row;
    }

    // ---------- Settings: appearance + provider + about ----------
    private static final String[][] SETTINGS_FOLDERS = {
        {"general","General","Your name and basic options"},
        {"customisation","Customisation","Font size, transitions and animation"},
        {"ai","AI Provider","API key and model"},
        {"safety","Safety","Approvals and step limit"},
        {"voice","Voice & Wake Word","Voice commands and Hey CCC"},
        {"shizuku","Porter and Accessibility","Choose Porter, Shizuku or Accessibility"},
        {"log","Log","Agent activity log"},
        {"cache","Cache","Temporary files"},
        {"data","Data","History, export and clear"},
        {"queue","Queue, Memory & Diagnostics","Queue, memory and diagnostics"},
        {"scoreboard","Test Scoreboard","Standard task tests"},
        {"about","About","App information"},
    };
    private void buildSettings() {
        if (settingsCat == null) {
            LinearLayout root = pageRoot("Settings", "Choose a category");
            int[] folderIcons = {IconView.PERSON, IconView.SETTINGS, IconView.CHIP,
                IconView.LOCK, IconView.MIC, IconView.SHIZUKU, IconView.LIST,
                IconView.BOX, IconView.DATABASE, IconView.GAUGE, IconView.TASKS,
                IconView.INFO};
            for (int fi = 0; fi < SETTINGS_FOLDERS.length; fi++) {
                String[] f = SETTINGS_FOLDERS[fi];
                LinearLayout card = Ui.card(this);
                LinearLayout head = new LinearLayout(this);
                head.setOrientation(LinearLayout.HORIZONTAL);
                head.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout iconWrap = new LinearLayout(this);
                iconWrap.setGravity(Gravity.CENTER);
                iconWrap.setBackground(Ui.glass(this, 30, 12));
                iconWrap.setPadding(Ui.dp(this, 9), Ui.dp(this, 9),
                    Ui.dp(this, 9), Ui.dp(this, 9));
                iconWrap.addView(new IconView(this, folderIcons[fi], Ui.TEXT, 22),
                    new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));
                head.addView(iconWrap);
                LinearLayout texts = new LinearLayout(this);
                texts.setOrientation(LinearLayout.VERTICAL);
                texts.setPadding(Ui.dp(this, 14), 0, 0, 0);
                texts.addView(Ui.text(this, f[1], 16, Ui.TEXT, true));
                texts.addView(Ui.text(this, f[2], 13, Ui.MUTED, false));
                head.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
                card.addView(head);
                String cat = f[0];
                card.setOnClickListener(v -> { settingsCat = cat; showScreen("settings", false); });
                Ui.pressable(card);
                root.addView(card);
            }
            return;
        }
        LinearLayout root = buildSettingsAll();
        // Keep only the chosen folder's sections.
        java.util.Map<String,String> secCat = new java.util.HashMap<>();
        secCat.put("Your name","general"); secCat.put("Appearance","customisation");
        secCat.put("AI provider & API key","ai"); secCat.put("Safety","safety");
        secCat.put("Safety — Agent steps","safety");
        secCat.put("Voice / Wake word","voice");
        secCat.put("Wake word — \u201cHey CCC\u201d","voice");
        secCat.put("Porter and Accessibility","shizuku"); secCat.put("Log","log");
        secCat.put("Cache","cache"); secCat.put("Data","data");
        secCat.put("Queue · Memory · Diagnostics","queue");
        secCat.put("Test scoreboard","scoreboard"); secCat.put("About","about");
        // v3.15: section titles are UPPERCASED for display, so match the
        // original title stored in the view tag (the old text match never
        // fired and every category showed all settings). Non-matching
        // sections are REMOVED, not just hidden.
        String current = null;
        java.util.List<View> keep = new java.util.ArrayList<>();
        for (int i = 2; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            Object tag = child.getTag();
            if (tag instanceof String && ((String) tag).startsWith("section:")) {
                String title = ((String) tag).substring(8);
                if (secCat.containsKey(title)) current = secCat.get(title);
            }
            if (current != null && settingsCat.equals(current)) keep.add(child);
        }
        for (int i = root.getChildCount() - 1; i >= 2; i--)
            if (!keep.contains(root.getChildAt(i))) root.removeViewAt(i);
        Button back = Ui.button(this, "← All Settings", false);
        back.setOnClickListener(v -> { settingsCat = null; showScreen("settings", false); });
        root.addView(back, 2);
    }
    private LinearLayout buildSettingsAll() {
        LinearLayout root = pageRoot("Settings", "Choose a category");
        root.addView(Ui.section(this, "Your name"));
        LinearLayout nameCard = Ui.card(this);
        nameCard.addView(Ui.text(this,
            "The agent will call you by this name (Hello " + prefs.userName() + ").",
            13, Ui.MUTED, false));
        EditText nameEdit = Ui.input(this, "Your name", prefs.userName(), false, 1);
        nameCard.addView(nameEdit);
        Button saveName = Ui.button(this, "Save name", true);
        saveName.setOnClickListener(v -> {
            prefs.setUserName(nameEdit.getText().toString());
            toast("Hello, " + prefs.userName() + "!");
            showScreen("settings", false);
        });
        nameCard.addView(saveName);
        root.addView(nameCard);

        root.addView(Ui.section(this, "Appearance"));
        LinearLayout look = Ui.card(this);
        look.addView(Ui.text(this, "Black & white liquid glass theme — fixed.",
            14, Ui.MUTED, false));
        look.addView(Ui.spacer(this, 6));
        look.addView(Ui.text(this, "Font size", 15, Ui.TEXT, true));
        look.addView(optionRow(new String[][]{{"0.9", "Small"}, {"1.0", "Normal"}, {"1.15", "Large"}, {"1.3", "XL"}},
            String.valueOf(prefs.fontScale()), v -> { prefs.setFontScale(Float.parseFloat(v)); rebuildAll(); }));
        look.addView(Ui.text(this, "Page transition", 15, Ui.TEXT, true));
        look.addView(optionRow(new String[][]{{"slide", "Slide"}, {"fade", "Fade"}, {"zoom", "Zoom"}, {"none", "None"}},
            prefs.transition(), v -> { prefs.setTransition(v); rebuildAll(); }));
        look.addView(Ui.text(this, "Animation speed", 15, Ui.TEXT, true));
        look.addView(optionRow(new String[][]{{"0.6", "Slow"}, {"1.0", "Normal"}, {"1.6", "Fast"}, {"2.4", "Turbo"}},
            String.valueOf(prefs.animSpeed()), v -> { prefs.setAnimSpeed(Float.parseFloat(v)); rebuildAll(); }));
        root.addView(look);

        root.addView(Ui.section(this, "AI provider & API key"));
        LinearLayout setCard = Ui.card(this);
        setCard.addView(Ui.text(this,
            "Choose a provider. Each provider keeps its own API key and model, "
            + "so you can switch any time without losing the others. Keys stay "
            + "on this phone only (encrypted, backup off) \u2014 no key is baked "
            + "into the app. Voice transcription still uses your Gemini key.",
            13, Ui.MUTED, false));
        setCard.addView(Ui.spacer(this, 8));
        // Provider selector chips (3 per row); \u2713 = a key is saved.
        providerChips.clear();
        LinearLayout chipRow = null;
        for (int i = 0; i < Prefs.PROVIDERS.length; i++) {
            if (i % 3 == 0) {
                chipRow = new LinearLayout(this);
                chipRow.setOrientation(LinearLayout.HORIZONTAL);
                setCard.addView(chipRow);
            }
            String providerId = Prefs.PROVIDERS[i];
            Button chipBtn = Ui.chip(this, Prefs.PROVIDER_LABELS[i]);
            chipBtn.setSingleLine(true);
            chipBtn.setOnClickListener(v -> selectProvider(providerId));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
            clp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
            chipRow.addView(chipBtn, clp);
            providerChips.add(chipBtn);
        }
        // Key/model/(base) fields for the selected provider, filled by
        // bindProviderFields() so switching providers swaps them in place.
        providerFields = new LinearLayout(this);
        providerFields.setOrientation(LinearLayout.VERTICAL);
        setCard.addView(providerFields);
        Button save = Ui.button(this, "Save settings", true);
        save.setOnClickListener(v -> { saveSettings(); toast("Settings saved"); });
        setCard.addView(save);
        Button test = Ui.button(this, "Test selected provider key", false);
        test.setOnClickListener(v -> testKey(test));
        setCard.addView(test);
        root.addView(setCard);
        refreshProvider();

        root.addView(Ui.section(this, "Safety"));
        LinearLayout safetyCard = Ui.card(this);
                confirmBox = check("Ask approval only for important: password / sign-in / payment",
            prefs.confirmations());
        confirmBox.setOnCheckedChangeListener((b, v) -> prefs.setConfirmations(v));
        safetyCard.addView(confirmBox);
        safetyCard.addView(Ui.text(this,
            "Small tasks you explicitly asked for (send, submit, order, download, "
            + "install, click) run without approval. Turn these on only if you want "
            + "to be asked for them too:",
            12.5f, Ui.MUTED, false));
        CheckBox cSend = check("Ask before sending messages", prefs.confirmSend());
        cSend.setOnCheckedChangeListener((b, v) -> prefs.setConfirmSend(v));
        safetyCard.addView(cSend);
        CheckBox cSubmit = check("Ask before submit / order", prefs.confirmSubmitOrder());
        cSubmit.setOnCheckedChangeListener((b, v) -> prefs.setConfirmSubmitOrder(v));
        safetyCard.addView(cSubmit);
        CheckBox cDl = check("Ask before download / install", prefs.confirmDownloadInstall());
        cDl.setOnCheckedChangeListener((b, v) -> prefs.setConfirmDownloadInstall(v));
        safetyCard.addView(cDl);
        CheckBox cDel = check("Ask before delete", prefs.confirmDelete());
        cDel.setOnCheckedChangeListener((b, v) -> prefs.setConfirmDelete(v));
        safetyCard.addView(cDel);
        bankingBox = check("Ask before opening banking / payment apps (bKash, Nagad, banks…)",
            prefs.bankingAsk());
        bankingBox.setOnCheckedChangeListener((b, v) -> prefs.setBankingAsk(v));
        safetyCard.addView(bankingBox);
        root.addView(safetyCard);

        root.addView(Ui.section(this, "Voice / Wake word"));
        LinearLayout voiceSet = Ui.card(this);
        voiceSet.addView(Ui.text(this,
            "The agent only listens; it does not speak. Tap the mic/orb to record, and "
            + "Gemini transcribes the audio into the input box "
            + "(check it, then send). Without a Gemini key, or if it fails, the phone "
            + "speech recognition (bn-BD) is the fallback.\n\n"
            + "With Voice Commands on, say during a task: pause / resume / "
            + "stop / status / new task. Answer confirmations by voice.",
            13, Ui.MUTED, false));
        CheckBox spokenConfirm = check(
            "Spoken confirmation prompt (optional — default OFF)",
            prefs.spokenConfirm());
        spokenConfirm.setOnCheckedChangeListener((b, v) -> prefs.setSpokenConfirm(v));
        voiceSet.addView(spokenConfirm);
        voiceSet.addView(Ui.text(this,
            "When on, only the confirmation question is spoken once, so you can "
            + "answer by voice. The agent stays silent otherwise.",
            12, Ui.FAINT, false));
        Button voiceToggle = Ui.button(this,
            AgentService.voiceOn ? "🎙 Turn Voice Commands OFF" : "🎙 Turn Voice Commands ON",
            AgentService.voiceOn);
        voiceToggle.setOnClickListener(v -> { toggleVoiceMode(false); showScreen("settings", false); });
        voiceSet.addView(voiceToggle);
        root.addView(voiceSet);

        root.addView(Ui.section(this, "Wake word — \u201cHey CCC\u201d"));
        LinearLayout wakeCard = Ui.card(this);
        boolean wakeOn = prefs.wakeEnabled() && WakeWordService.running;
        wakeCard.addView(Ui.text(this,
            "Status: " + (wakeOn ? "ON — \u201cHey CCC\u201d wakes when it hears it"
                : prefs.wakeEnabled() ? "Enabled, but the service is not running — turn it on again"
                : "OFF")
            + "\nSay: hey ccc / hey si si si / hey see see see / ccc — then "
            + "say your command and the agent will start. You can say it together: "
            + "\u201cHey CCC, open the calculator\u201d.\n\n"
            + "⚠️ Battery warning: this repeatedly runs the phone speech recognizer "
            + "to listen for the wake word (no dedicated low-power chip), so it uses more battery "
            + "and some phones may beep softly. While a task/dictation runs, "
            + "wake listening pauses and resumes afterwards. "
            + "After a phone restart, open the app to start it again.",
            13, Ui.MUTED, false));
        Button wakeToggle = Ui.button(this,
            prefs.wakeEnabled() ? "🔕 Turn wake word OFF" : "🔔 Turn wake word ON (Hey CCC)",
            prefs.wakeEnabled());
        wakeToggle.setOnClickListener(v -> toggleWakeWord());
        wakeCard.addView(wakeToggle);
        wakeCard.addView(Ui.text(this, "Custom wake phrase (works alongside Hey CCC)",
            14, Ui.TEXT, true));
        EditText wakeCustom = Ui.input(this, "hey ccc", prefs.wakeCustom(), false, 1);
        wakeCard.addView(wakeCustom);
        Button wakeSave = Ui.button(this, "Save custom wake phrase", false);
        wakeSave.setOnClickListener(v -> {
            prefs.setWakeCustom(wakeCustom.getText().toString());
            toast("Wake phrase: " + prefs.wakeCustom());
            showScreen("settings", false);
        });
        wakeCard.addView(wakeSave);
        wakeCard.addView(Ui.text(this, "Sensitivity", 14, Ui.TEXT, true));
        wakeCard.addView(optionRow(new String[][]{
                {"strict", "Strict"}, {"normal", "Normal"}, {"loose", "Loose"}},
            prefs.wakeSensitivity(), v -> {
                prefs.setWakeSensitivity(v);
                toast("Wake sensitivity: " + v);
                showScreen("settings", false);
            }));
        wakeCard.addView(Ui.text(this,
            "Strict = exact \u201chey ccc\u201d style phrases. Normal = ccc / si si si "
            + "alone also works. Loose = similar sounds may also wake it "
            + "(more false wake-ups).",
            12, Ui.FAINT, false));
        root.addView(wakeCard);

        root.addView(Ui.section(this, "Safety — Agent steps"));
        LinearLayout stepCard = Ui.card(this);
        stepCard.addView(Ui.text(this,
            "Step limit per task. 0 = unlimited (default). Loop safety: if the same action "
            + "repeats 5 times on the same screen, the agent stops and asks.",
            13, Ui.MUTED, false));
        EditText stepInput = Ui.input(this, "0 = unlimited",
            String.valueOf(prefs.stepLimit()), false, 1);
        stepInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        stepCard.addView(stepInput);
        Button saveSteps = Ui.button(this, "Save step limit", false);
        saveSteps.setOnClickListener(v -> {
            int v2 = 0;
            try { v2 = Integer.parseInt(stepInput.getText().toString().trim()); }
            catch (Exception ignored) {}
            prefs.setStepLimit(Math.max(0, v2));
            toast(v2 <= 0 ? "Steps unlimited" : "Step limit " + v2);
        });
        stepCard.addView(saveSteps);
        root.addView(stepCard);


        // ---- Shizuku (own section) ----
        root.addView(Ui.section(this, "Porter and Accessibility"));
        root.addView(shizukuCard());

        // ---- Log (own section) ----
        root.addView(Ui.section(this, "Log"));
        LinearLayout logCard = Ui.card(this);
        logCard.addView(Ui.text(this, "Agent log", 15, Ui.TEXT, true));
        logView = Ui.text(this, logText.length() == 0 ? "Nothing has run yet." : logText.toString().trim(),
            13, Ui.MUTED, false);
        logView.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        logView.setTextIsSelectable(true);
        logView.setMaxLines(30);
        logView.setEllipsize(android.text.TextUtils.TruncateAt.START);
        logCard.addView(logView);
        Button exportLog = Ui.button(this, "Export / share log", false);
        exportLog.setOnClickListener(v -> shareText("TapPilotX log",
            logText.length() == 0 ? "(empty log)" : logText.toString()));
        logCard.addView(exportLog);
        Button clearLog = Ui.button(this, "Clear log", false);
        clearLog.setOnClickListener(v -> { logText.setLength(0); logView.setText(""); toast("Log cleared"); });
        logCard.addView(clearLog);
        root.addView(logCard);

        // ---- Cache (own section) ----
        root.addView(Ui.section(this, "Cache"));
        LinearLayout cacheCard = Ui.card(this);
        TextView cacheSize = Ui.text(this, "Cache size: " + fmtBytes(cacheBytes()), 14, Ui.MUTED, false);
        cacheCard.addView(cacheSize);
        cacheCard.addView(Ui.text(this,
            "Temporary files (dictation audio, thumbnails). Clearing does not delete settings, "
            + "API key, or task/chat history.", 12.5f, Ui.FAINT, false));
        Button clearCache = Ui.button(this, "Clear cache", true);
        clearCache.setOnClickListener(v -> {
            long freed = clearCacheFiles();
            cacheSize.setText("Cache size: " + fmtBytes(cacheBytes()));
            toast("Cache cleared (" + fmtBytes(freed) + " freed)");
        });
        cacheCard.addView(clearCache);
        root.addView(cacheCard);

        // ---- Data (own section) ----
        root.addView(Ui.section(this, "Data"));
        LinearLayout dataCard = Ui.card(this);
        dataCard.addView(Ui.text(this, dataSummary(), 13.5f, Ui.MUTED, false));
        Button exportData = Ui.button(this, "Export task + chat history", false);
        exportData.setOnClickListener(v -> shareText("TapPilotX data export", dataExportJson()));
        dataCard.addView(exportData);
        Button clearTasks = Ui.button(this, "Clear task history", false);
        clearTasks.setOnClickListener(v -> confirmDialog("Clear task history?",
            "All task records will be deleted. Chat history stays.", () -> {
                prefs.clearHistory(); toast("Task history cleared"); showScreen("settings", false);
            }));
        dataCard.addView(clearTasks);
        Button clearChat = Ui.button(this, "Clear chat history", false);
        clearChat.setOnClickListener(v -> confirmDialog("Clear chat history?",
            "All chat threads will be deleted. Task history stays.", () -> {
                prefs.clearChat(); selectedChatId = -1; toast("Chat history cleared");
                showScreen("settings", false);
            }));
        dataCard.addView(clearChat);
        Button clearFlows = Ui.button(this, "Clear automation flows", false);
        clearFlows.setOnClickListener(v -> confirmDialog("Clear flows?",
            "All saved automation flows will be deleted.", () -> {
                prefs.clearFlows(); toast("Flows cleared"); showScreen("settings", false);
            }));
        dataCard.addView(clearFlows);
        dataCard.addView(Ui.text(this,
            "API key and settings are not deleted here — they are in AI Provider / Customisation.",
            12, Ui.FAINT, false));
        root.addView(dataCard);

        // ---- v3.7 Handbook: queue / memory / diagnostics (small card) ----
        root.addView(Ui.section(this, "Queue · Memory · Diagnostics"));
        LinearLayout hbCard = Ui.card(this);
        hbCard.addView(Ui.text(this, Handbook.diagnostics(this, prefs),
            13.5f, Ui.MUTED, false));
        hbCard.addView(Ui.text(this, "🗂 Queue:\n" + Handbook.queueSummary(prefs),
            13f, Ui.MUTED, false));
        Button clearQueue = Ui.button(this, "Clear task queue", false);
        clearQueue.setOnClickListener(v -> confirmDialog("Clear queue?",
            "Queued tasks will be deleted. The running task stays.", () -> {
                Handbook.clearQueue(prefs); toast("Queue cleared");
                showScreen("settings", false);
            }));
        hbCard.addView(clearQueue);
        Button clearMem = Ui.button(this, "Clear learned memory", false);
        clearMem.setOnClickListener(v -> confirmDialog("Clear memory?",
            "Preference/correction/episodic memory will be deleted. Chat/task history stays.",
            () -> {
                Handbook.clearMemory(prefs); toast("Memory cleared");
                showScreen("settings", false);
            }));
        hbCard.addView(clearMem);
        hbCard.addView(Ui.text(this, "💡 " + Agents.predictive(prefs),
            13f, Ui.MUTED, false));
        hbCard.addView(Ui.text(this, "🔐 API key: "
            + (prefs.keysEncrypted() ? "Keystore encrypted ✅"
               : prefs.hasKey() ? "saved (will encrypt on next save)"
               : "not set")
            + "\n🛡 Audit log:\n" + Agents.auditSummary(prefs),
            12.5f, Ui.FAINT, false));
        Button memBtn = Ui.button(this, "🧠 Memory manager (view/edit/delete)", false);
        memBtn.setOnClickListener(v -> showScreen("memory", true));
        hbCard.addView(memBtn);
        Button tlBtn = Ui.button(this, "🕐 Live timeline", false);
        tlBtn.setOnClickListener(v -> showScreen("timeline", true));
        hbCard.addView(tlBtn);
        Button ntBtn = Ui.button(this, "🔔 Smart notifications", false);
        ntBtn.setOnClickListener(v -> showScreen("notifs", true));
        hbCard.addView(ntBtn);
        Button fileBtn = Ui.button(this, "📄 File analyze (PDF/text/image)", false);
        fileBtn.setOnClickListener(v -> pickFile());
        hbCard.addView(fileBtn);
        Button repBtn = Ui.button(this, "📤 Research report export/share", false);
        repBtn.setOnClickListener(v -> {
            String rep = prefs.raw("last_research", "");
            if (rep.isEmpty()) toast("No research report yet");
            else shareText("TapPilotX research report", rep);
        });
        hbCard.addView(repBtn);
        root.addView(hbCard);

        // ---- Test scoreboard (v2.6) ----
        root.addView(Ui.section(this, "Test scoreboard"));
        root.addView(scoreboardCard());


        root.addView(Ui.section(this, "About"));
        LinearLayout about = Ui.card(this);
        about.addView(Ui.text(this, "TapPilotX", 30, Ui.TEXT, true));
        about.addView(Ui.text(this, "Version " + appVersionName()
            + " · Your phone, on autopilot", 14, Ui.MUTED, false));
        about.addView(Ui.spacer(this, 10));
        about.addView(Ui.text(this,
            "Created by Walid Hossain\n\n"
            + "TapPilotX is an AI phone agent built by Walid Hossain, an Android "
            + "app maker and content creator from Bangladesh. Give it a task in "
            + "Bangla, Banglish or English — it reads the live screen, plans the "
            + "steps, moves a small mouse pointer to the exact target, taps, "
            + "types, scrolls, handles ads, and verifies from the screen that "
            + "the task is really complete before saying done.\n\n"
            + "What it can do: open apps, search and play songs/videos on "
            + "YouTube, install the exact app from the Play Store (never a "
            + "sponsored lookalike), fill forms, run multi-step and scheduled "
            + "tasks, deep research with sources, voice commands with the "
            + "\"Hey CCC\" wake word, and much more — with Porter, Shizuku or "
            + "plain Accessibility, whichever you prefer.\n\n"
            + "Bring your own AI key: Gemini, ChatGPT, Claude, Grok, Groq, DeepSeek, "
            + "OpenRouter or any OpenAI-compatible provider. Keys stay encrypted "
            + "on your phone.\n\n"
            + "Safety: the agent can tap the wrong thing — keep confirmations "
            + "on. It never types passwords, OTPs or PINs, and asks before "
            + "sign-in or payment. Some apps (including banking) may block "
            + "accessibility.\n\n"
            + "Follow Walid for new apps, updates and giveaways:", 14, Ui.MUTED, false));
        about.addView(Ui.spacer(this, 12));
        // Big tappable social logos
        LinearLayout social = new LinearLayout(this);
        social.setOrientation(LinearLayout.HORIZONTAL);
        social.setGravity(Gravity.CENTER);
        Object[][] socials = {
            {IconView.GITHUB, "GitHub", "walidhosaain", "https://github.com/walidhosaain"},
            {IconView.INSTAGRAM, "Instagram", "@phobifez", "https://www.instagram.com/phobifez"},
            {IconView.TIKTOK, "TikTok", "@oi.walid", "https://www.tiktok.com/@oi.walid"},
        };
        for (Object[] s : socials) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
            cell.setBackground(Ui.surface2(this, 18));
            Ui.pressable(cell);
            IconView logo = new IconView(this, (Integer) s[0], Ui.TEXT, 52);
            cell.addView(logo);
            TextView sn = Ui.text(this, (String) s[1], 14, Ui.TEXT, true);
            sn.setGravity(Gravity.CENTER); cell.addView(sn);
            TextView sh = Ui.text(this, (String) s[2], 12, Ui.MUTED, false);
            sh.setGravity(Gravity.CENTER); cell.addView(sh);
            final String url = (String) s[3];
            cell.setOnClickListener(v -> openUrl(url));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            clp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
            social.addView(cell, clp);
        }
        about.addView(social);
        root.addView(about);

        root.addView(Ui.section(this, "More apps by Walid"));
        LinearLayout appsCard = Ui.card(this);
        appsCard.addView(Ui.text(this,
            "Walid builds small, free Android tools end to end — liquid-glass "
            + "design, no ads, made for real daily use. Tap an app with a link "
            + "to open its page.", 14, Ui.MUTED, false));
        String[][] walidApps = {
            {"LiquidDrive", "Telegram as your cloud drive: upload, download, "
                + "preview and organise files in Telegram channels with a "
                + "liquid-glass interface.", "https://github.com/walidhosaain/liquiddrive"},
            {"HTML to APK Builder", "Turn any HTML file or website into a "
                + "real installable Android APK, right on your phone, with "
                + "live preview.", "https://github.com/walidhosaain/html-to-apk-builder"},
            {"Lumama", "A smooth LibVLC video player for local files and "
                + "direct stream links, with liquid-glass controls and "
                + "buffer settings.", "https://github.com/walidhosaain/lumama"},
            {"SphereShot 360", "Google Camera-style Photo Sphere: guided "
                + "38-dot capture, feature-matching stitching, equirectangular "
                + "360 viewer and Tiny Planet.", ""},
            {"FPSCam", "Forced 60fps video camera with a live real-FPS "
                + "counter and measured FPS after saving — no fake numbers.", ""},
            {"Metadata Cleaner", "Remove EXIF/GPS/XMP and AI info from "
                + "photos before sharing, fully offline, original untouched.", ""},
            {"WA Archive", "Automatic never-delete archive of WhatsApp "
                + "messages and media, saved offline on your phone.", ""},
            {"URL Player", "Direct LibVLC playback of media URLs and MKV "
                + "files with honest 15/30/60s buffer settings.", ""},
            {"SmoothCam", "Cinematic liquid-glass camera with depth-blur "
                + "portrait, LUT looks, rack focus and iPhone-style controls.", ""},
            {"Free Fire Giveaway", "Diamond giveaway for viewers: hidden "
                + "proof-of-watching codes in videos, entries with UID, "
                + "plus user and admin apps.", "https://free-fire-giveaway-fan.netlify.app"},
        };
        for (String[] wa : walidApps) {
            appsCard.addView(Ui.spacer(this, 10));
            TextView title = Ui.text(this, wa[0] + (wa[2].isEmpty() ? "" : "  ↗"),
                16, Ui.TEXT, true);
            appsCard.addView(title);
            appsCard.addView(Ui.text(this, wa[1], 13.5f, Ui.MUTED, false));
            if (!wa[2].isEmpty()) {
                final String url = wa[2];
                title.setOnClickListener(v -> openUrl(url));
                Ui.pressable(title);
            }
        }
        root.addView(appsCard);
        return root;
    }
    // ---------- Test scoreboard (v2.6): 10 standard tasks, pass/fail per version ----------
    private static final String[][] SCORE_TESTS = {
        {"calculator", "Calculator calculation", "Open the Calculator app and calculate 12+5"},
        {"youtube_play", "Play a YouTube song", "Play an Alfaaz song on YouTube"},
        {"chrome_download", "Chrome APK download", "Download an APK using Chrome"},
        {"whatsapp_msg", "WhatsApp message", "Send a 'test' message to my own number on WhatsApp"},
        {"settings_wifi", "Settings Wi-Fi", "Open Settings and go to the Wi-Fi page"},
        {"alarm", "Alarm set", "Open the Clock app and set a 7 AM alarm"},
        {"torch", "Torch on/off", "Turn the torch on from quick settings"},
        {"screenshot_app", "App open + back", "Open the Gallery app, then go back Home"},
        {"search_web", "Chrome search", "Search for 'today's weather' in Chrome"},
        {"scroll_list", "Scroll + tap", "Open Settings, scroll down and tap About phone"},
    };
    private LinearLayout scoreboardCard() {
        LinearLayout card = Ui.card(this);
        String version = "2.6";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        JSONArray board = prefs.scoreboard();
        int pass = 0, fail = 0;
        for (String[] t : SCORE_TESTS) {
            String r = scoreResult(board, t[0], version);
            if ("pass".equals(r)) pass++; else if ("fail".equals(r)) fail++;
        }
        card.addView(Ui.text(this, "v" + version + " score: " + pass + " pass · "
            + fail + " fail · " + (SCORE_TESTS.length - pass - fail) + " remaining",
            15, Ui.TEXT, true));
        card.addView(Ui.text(this,
            "Run each test, check it works, then mark Pass/Fail. "
            + "Results are saved per version — test again on a new version to "
            + "compare.", 12.5f, Ui.FAINT, false));
        for (String[] t : SCORE_TESTS) {
            String result = scoreResult(board, t[0], version);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(Ui.surface2(this, 12));
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
            row.setLayoutParams(rlp);
            String mark = "pass".equals(result) ? "✓ PASS"
                : "fail".equals(result) ? "✕ FAIL" : "○ pending";
            TextView title = Ui.text(this, mark + "  " + t[1], 14.5f,
                "pass".equals(result) ? Ui.OK : "fail".equals(result) ? Ui.DANGER : Ui.TEXT,
                true);
            row.addView(title);
            row.addView(Ui.text(this, t[2], 12.5f, Ui.MUTED, false));
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            Button run = Ui.chip(this, "▶ Run");
            run.setOnClickListener(v -> {
                showScreen("home", true);
                if (taskInput != null) taskInput.setText(t[2]);
                toast("Task filled in — tap send");
            });
            Button passBtn = Ui.chip(this, "✓ Pass");
            String ver = version;
            passBtn.setOnClickListener(v -> {
                prefs.recordScore(t[0], t[1], t[2], ver, "pass");
                showScreen("settings", false);
            });
            Button failBtn = Ui.chip(this, "✕ Fail");
            failBtn.setOnClickListener(v -> {
                prefs.recordScore(t[0], t[1], t[2], ver, "fail");
                showScreen("settings", false);
            });
            btns.addView(run); btns.addView(passBtn); btns.addView(failBtn);
            row.addView(btns);
            card.addView(row);
        }
        Button share = Ui.button(this, "Share scoreboard", false);
        share.setOnClickListener(v -> shareText("TapPilotX scoreboard",
            scoreboardText()));
        card.addView(share);
        return card;
    }
    private String scoreResult(JSONArray board, String id, String version) {
        for (int i = 0; i < board.length(); i++) {
            JSONObject o = board.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))
                    && version.equals(o.optString("version")))
                return o.optString("result", "");
        }
        return "";
    }
    private String scoreboardText() {
        StringBuilder sb = new StringBuilder("TapPilotX test scoreboard\n");
        JSONArray board = prefs.scoreboard();
        for (int i = 0; i < board.length(); i++) {
            JSONObject o = board.optJSONObject(i);
            if (o == null) continue;
            sb.append("v").append(o.optString("version")).append(" · ")
              .append(o.optString("title")).append(": ")
              .append(o.optString("result")).append(" (")
              .append(new SimpleDateFormat("d MMM h:mm a", Locale.ENGLISH)
                  .format(new Date(o.optLong("time")))).append(")\n");
        }
        return sb.toString();
    }

    private interface OptionCallback { void onPick(String v); }
    /** v3.9: liquid-glass segmented (drag/slide + tap, spring morph). */
    private View optionRow(String[][] options, String current, OptionCallback cb) {
        String[] labels = new String[options.length];
        int sel = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i][1];
            try { if (Math.abs(Float.parseFloat(options[i][0])
                    - Float.parseFloat(current)) < 0.01f) sel = i; }
            catch (Exception e) { if (options[i][0].equals(current)) sel = i; }
        }
        return new Ui.LiquidSegmented(this, labels, sel,
            index -> cb.onPick(options[index][0]));
    }
    private void rebuildAll() {
        Ui.configure(this, prefs);
        buildShell();
        showScreen(screen, false);
    }

    // ---------- shared helpers (from v1.1) ----------
    private LinearLayout chipPair(Button a, Button b) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (Button btn : new Button[]{a, b}) {
            btn.setSingleLine(true);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
            r.addView(btn, lp);
        }
        return r;
    }
    private Button chip(String label, String task) {
        Button b = Ui.chip(this, label);
        b.setOnClickListener(v -> {
            if (task.isEmpty()) showScreen("flows", true);
            else sendChat(task); // unified: the task starts after confirmation
        });
        return b;
    }
    private LinearLayout keyRow(EditText field) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        field.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        row.addView(field);
        LinearLayout eye = iconWrap(IconView.EYE, Ui.MUTED, 20, 10);
        eye.setOnClickListener(v -> {
            boolean hidden = (field.getInputType() & 0x80) != 0;
            field.setInputType(hidden ? 0x00000001 : 0x00000081);
            field.setSelection(field.getText().length());
        });
        row.addView(eye);
        return row;
    }
    private CheckBox check(String label, boolean value) {
        CheckBox c = new CheckBox(this);
        c.setText(label); c.setTextColor(Ui.TEXT); c.setTextSize(14 * Ui.FONT);
        c.setChecked(value);
        c.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        return c;
    }
    // ---------- AI provider form (v3.22 multi-provider) ----------
    private static String providerKeyHint(String provider) {
        switch (Prefs.normalizeProvider(provider)) {
            case "gemini": return "Paste your AIza\u2026 key";
            case "claude": return "Paste your sk-ant-\u2026 key";
            case "groq": return "Paste your gsk_\u2026 key";
            case "openrouter": return "Paste your sk-or-\u2026 key";
            case "custom": return "Paste the endpoint API key";
            default: return "Paste your sk-\u2026 key";
        }
    }
    private static String providerKeyHelp(String provider) {
        switch (Prefs.normalizeProvider(provider)) {
            case "gemini":
                return "Free key: aistudio.google.com \u2192 Get API key \u2192 Create API key.";
            case "openai":
                return "ChatGPT models through the OpenAI API "
                    + "(separate from a ChatGPT subscription). Key: platform.openai.com \u2192 API keys.";
            case "claude":
                return "Anthropic Claude through the Messages API, with vision. "
                    + "Key: console.anthropic.com \u2192 API keys.";
            case "grok":
                return "xAI Grok. Key: console.x.ai \u2192 API keys.";
            case "groq":
                return "Free key, no card: console.groq.com \u2192 API Keys \u2192 "
                    + "Create API Key. Fast model openai/gpt-oss-20b; free limit "
                    + "10 request/min, 100/day per model. Screenshot check "
                    + "automatically uses qwen/qwen3.8-27b.";
            case "deepseek":
                return "DeepSeek. Key: platform.deepseek.com \u2192 API keys. "
                    + "Screenshot vision depends on the model; if it fails, the agent falls back to text.";
            case "openrouter":
                return "One key for many models \u2014 enter the full model id, "
                    + "for example openai/gpt-4o-mini. Key: openrouter.ai \u2192 Keys.";
            default:
                return "Any OpenAI-compatible endpoint: enter its base URL "
                    + "(usually ending in /v1), its API key, and the exact model id.";
        }
    }
    private static String providerKeyUrl(String provider) {
        switch (Prefs.normalizeProvider(provider)) {
            case "gemini": return "https://aistudio.google.com/apikey";
            case "openai": return "https://platform.openai.com/api-keys";
            case "claude": return "https://console.anthropic.com/settings/keys";
            case "grok": return "https://console.x.ai/";
            case "groq": return "https://console.groq.com/keys";
            case "deepseek": return "https://platform.deepseek.com/api_keys";
            case "openrouter": return "https://openrouter.ai/keys";
            default: return null;
        }
    }
    /** Sync the provider form with the saved selected provider. */
    private void refreshProvider() {
        if (providerFields == null) return;
        bindProviderFields(prefs.provider());
        styleProviderChips();
    }
    private void styleProviderChips() {
        for (int i = 0; i < providerChips.size() && i < Prefs.PROVIDERS.length; i++) {
            String id = Prefs.PROVIDERS[i];
            Button b = providerChips.get(i);
            boolean selected = id.equals(editingProvider);
            b.setText(Prefs.PROVIDER_LABELS[i] + (prefs.hasKey(id) ? " \u2713" : ""));
            b.setBackground(selected ? Ui.accentBg(this) : Ui.surface2(this, 12));
            b.setTextColor(selected ? Color.BLACK : Ui.TEXT);
        }
    }
    /** Switch provider: keep whatever was typed for the previous one. */
    private void selectProvider(String provider) {
        String id = Prefs.normalizeProvider(provider);
        if (id.equals(editingProvider)) return;
        saveProviderFields();
        prefs.setProvider(id);
        bindProviderFields(id);
        styleProviderChips();
    }
    /** Fill key/model/(base) fields for one provider from Prefs. */
    private void bindProviderFields(String provider) {
        if (providerFields == null) return;
        String id = Prefs.normalizeProvider(provider);
        editingProvider = id;
        String label = Prefs.providerLabel(id);
        providerFields.removeAllViews();
        providerBaseField = null;
        providerFields.addView(Ui.text(this, label + " API key", 14, Ui.TEXT, true));
        providerKeyField = Ui.input(this, providerKeyHint(id), prefs.providerKey(id), true, 1);
        providerFields.addView(keyRow(providerKeyField));
        if (Prefs.isOpenAiCompatible(id)) {
            providerFields.addView(Ui.text(this, label + " base URL", 14, Ui.TEXT, true));
            String baseHint = Prefs.defaultBase(id);
            providerBaseField = Ui.input(this,
                baseHint.isEmpty() ? "https://your-endpoint.example/v1" : baseHint,
                prefs.providerBase(id), false, 1);
            providerFields.addView(providerBaseField);
        }
        providerFields.addView(Ui.text(this, label + " model", 14, Ui.TEXT, true));
        String modelHint = Prefs.defaultModel(id);
        providerModelField = Ui.input(this,
            modelHint.isEmpty() ? "Exact model id, e.g. llama-3.3-70b-versatile" : modelHint,
            prefs.providerModel(id), false, 1);
        providerFields.addView(providerModelField);
        if ("gemini".equals(id) || "groq".equals(id)) {
            LinearLayout modelRow = new LinearLayout(this);
            modelRow.setOrientation(LinearLayout.HORIZONTAL);
            for (String model : "groq".equals(id)
                    ? Prefs.GROQ_MODELS : Prefs.GEMINI_MODELS) {
                Button mb = Ui.chip(this, model.replace("gemini-", "")
                    .replace("openai/gpt-oss-", "gpt-oss-")
                    .replace("qwen/qwen3.8-27b", "qwen3.8-27b"));
                mb.setSingleLine(true);
                mb.setOnClickListener(v -> providerModelField.setText(model));
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -2, 1f);
                mlp.setMargins(Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3), Ui.dp(this, 3));
                modelRow.addView(mb, mlp);
            }
            providerFields.addView(modelRow);
        }
        providerFields.addView(Ui.text(this, providerKeyHelp(id), 13, Ui.MUTED, false));
        String url = providerKeyUrl(id);
        if (url != null) {
            Button guide = Ui.button(this, "Get a " + label + " API key", false);
            guide.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse(url))));
            providerFields.addView(guide);
        }
    }
    /** Persist the form fields under the provider they belong to. */
    private void saveProviderFields() {
        if (providerKeyField == null || editingProvider == null) return;
        prefs.saveProviderSettings(editingProvider,
            providerKeyField.getText().toString(),
            providerModelField == null ? "" : providerModelField.getText().toString(),
            providerBaseField == null ? null : providerBaseField.getText().toString());
        styleProviderChips();
    }
    private void saveSettings() {
        saveProviderFields();
        if (confirmBox != null) prefs.setConfirmations(confirmBox.isChecked());
        if (bankingBox != null) prefs.setBankingAsk(bankingBox.isChecked());
    }
    private void testKey(Button btn) {
        saveSettings();
        btn.setEnabled(false); btn.setText("Testing…");
        new Thread(() -> {
            String result;
            try {
                LlmClient client = new LlmClient(prefs);
                client.setLogger(msg -> runOnUiThread(() -> appendLog(msg)));
                result = "Key works. Reply: " + client.testKey();
            } catch (Exception e) {
                result = "Test failed: " + e.getMessage();
            }
            String r = result;
            runOnUiThread(() -> {
                btn.setEnabled(true); btn.setText("Test selected provider key");
                appendLog(r);
                toast(r.length() > 90 ? r.substring(0, 90) + "…" : r);
            });
        }).start();
    }
    private void runAgent() {
        String text = taskInput.getText().toString().trim();
        if (text.isEmpty()) { toast("Write something first"); return; }
        taskInput.setText(""); savedTaskText = "";
        sendChat(text); // v3.0 unified: chat/plan/task decided in conversation
    }

    /**
     * v2.6: a granted Shizuku permission is enough — if accessibility is off,
     * the app turns it on itself via Shizuku and starts the task. Only on a real
     * failure does it show the Shizuku guide; the real error stays in the log. (v3.0 Shizuku-only)
     */
    private void ensureAccessibilityThen(Runnable go) {
        if (PhoneAccessService.instance != null) { go.run(); return; }
        if ("accessibility".equals(connectionMode())) {
            toast("Turn on TapPilotX in Accessibility settings first");
            settingsCat = "shizuku"; showScreen("settings", false);
            return;
        }
        boolean porterMode = "porter".equals(connectionMode());
        new Thread(() -> {
            if (porterMode) PorterClient.enableAccessibility(this);
            else ShizukuClient.enableAccessibility(this);
            runOnUiThread(() -> {
                if (PhoneAccessService.instance != null) go.run();
                else {
                    toast(porterMode
                        ? "Allow the Porter permission first "
                            + "(Settings \u2192 Porter and Accessibility)"
                        : "Allow the Shizuku permission first "
                            + "(Settings \u2192 Porter and Accessibility)");
                    settingsCat = "shizuku"; showScreen("settings", false);
                }
                refreshSetup();
            });
        }, "tappilot-ensure-access").start();
    }
    private void setAlarm() {
        try {
            startActivity(new Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, 7).putExtra(AlarmClock.EXTRA_MINUTES, 0)
                .putExtra(AlarmClock.EXTRA_MESSAGE, "TapPilotX alarm")
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false));
        } catch (Exception e) {
            taskInput.setText("Open the Clock app and set a 7:00 AM alarm");
            toast("No alarm app found — task filled in instead");
        }
    }



    // ---------- Settings sections: Permissions / Log / Cache / Data (v2.5) ----------
    private void shareText(String title, String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, title);
            i.putExtra(Intent.EXTRA_TEXT, text);
            startActivity(Intent.createChooser(i, title));
        } catch (Exception e) { toast("Could not share: " + e.getMessage()); }
    }
    private void confirmDialog(String title, String msg, Runnable yes) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton("Clear", (d, w) -> yes.run())
            .setNegativeButton("Cancel", null).show();
    }
    private long dirBytes(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += dirBytes(k);
        return total;
    }
    private long cacheBytes() {
        return dirBytes(getCacheDir()) + dirBytes(getExternalCacheDir());
    }
    private long clearCacheFiles() {
        long before = cacheBytes();
        deleteChildren(getCacheDir());
        deleteChildren(getExternalCacheDir());
        return Math.max(0, before - cacheBytes());
    }
    private void deleteChildren(File dir) {
        if (dir == null) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) deleteChildren(k);
            try { k.delete(); } catch (Exception ignored) {}
        }
    }
    private String fmtBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024f);
        return String.format(Locale.US, "%.2f MB", b / (1024f * 1024f));
    }
    private String dataSummary() {
        long files = dirBytes(getFilesDir());
        return "Storage usage\n"
            + "App data (files): " + fmtBytes(files) + "\n"
            + "Cache: " + fmtBytes(cacheBytes()) + "\n"
            + "Task records: " + prefs.records().length() + "\n"
            + "Chat threads: " + prefs.chatThreads().length() + "\n"
            + "Automation flows: " + prefs.flows().length();
    }
    private String dataExportJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("app", "TapPilotX");
            o.put("exported_at", new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date()));
            o.put("tasks", prefs.records());
            o.put("chats", prefs.chatThreads());
            o.put("flows", prefs.flows());
            // API keys/settings deliberately excluded.
            return o.toString(2);
        } catch (Exception e) { return "{}"; }
    }

    // ---------- Shizuku one-tap setup (v2.3) ----------

    private boolean assistantOn() {
        try {
            String v = Settings.Secure.getString(getContentResolver(),
                "voice_interaction_service");
            if (v != null && v.contains(getPackageName())) return true;
            if (Build.VERSION.SDK_INT >= 29) {
                android.app.role.RoleManager rm =
                    (android.app.role.RoleManager) getSystemService(ROLE_SERVICE);
                if (rm != null && rm.isRoleHeld(
                        android.app.role.RoleManager.ROLE_ASSISTANT)) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private String shizukuStatusText() {
        return ShizukuClient.state().name()
            + (ShizukuClient.isConnected()
                ? " (uid " + ShizukuClient.executionUid() + ")" : "");
    }

    private String shizukuDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Shizuku: ").append(ShizukuClient.state()).append("\n");
        sb.append("Binder: ").append(ShizukuClient.isBinderAlive()
            ? "alive" : "not available").append("\n");
        sb.append("Permission: ").append(ShizukuClient.isPermissionGranted()
            ? "granted" : "not granted").append("\n");
        sb.append("UserService: ")
          .append(ShizukuClient.isUserServiceConnected()
            ? "connected" : "not connected").append("\n");
        sb.append("Shell: ").append(ShizukuClient.isShellVerified()
            ? "verified, uid " + ShizukuClient.executionUid()
            : "not verified").append("\n");
        long ok = ShizukuClient.lastSuccessAt();
        sb.append("Last successful connection: ").append(ok == 0 ? "never"
            : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date(ok)))
          .append("\n");
        String err = ShizukuClient.lastError();
        if (err != null && !err.isEmpty())
            sb.append("Last error: ").append(err).append("\n");
        sb.append("HyperOS tip: set TapPilotX and Shizuku battery to "
            + "Unrestricted and allow autostart; after a reboot, "
            + "start Shizuku again.\n");
        String log = ShizukuClient.diagnosticLog();
        if (!log.isEmpty()) sb.append("\nLog:\n").append(log);
        return sb.toString();
    }

    /** v3.21 simple connection: choose Shizuku OR Accessibility.
     *  Shizuku mode = just the permission toggle (allow in the Shizuku
     *  app / dialog, done). Accessibility mode lists the manual
     *  permissions. No pairing code, no USB, no shell diagnostics. */
    private String connectionMode() {
        android.content.SharedPreferences sp =
            getSharedPreferences("connection", MODE_PRIVATE);
        String mode = sp.getString("mode", "porter");
        // v3.24: Porter replaces Shizuku as the default mode.
        if ("shizuku".equals(mode) && !sp.getBoolean("porter_migrated", false)) {
            sp.edit().putString("mode", "porter")
                .putBoolean("porter_migrated", true).apply();
            return "porter";
        }
        return mode;
    }
    private void setConnectionMode(String mode) {
        getSharedPreferences("connection", MODE_PRIVATE).edit()
            .putString("mode", mode).apply();
        if ("settings".equals(screen)) showScreen("settings", false);
        refreshSetup();
    }

    private LinearLayout shizukuCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, "Porter and Accessibility", 16, Ui.TEXT, true));
        card.addView(Ui.text(this,
            "Choose how TapPilotX controls the phone. Either one is enough.",
            12.5f, Ui.FAINT, false));
        // Mode selector: Porter | Shizuku | Accessibility
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        String mode = connectionMode();
        boolean porterMode = "porter".equals(mode);
        boolean shizukuMode = "shizuku".equals(mode);
        Button bPorter = Ui.button(this, "Porter", porterMode);
        Button bShizuku = Ui.button(this, "Shizuku", shizukuMode);
        Button bAccess = Ui.button(this, "Accessibility",
            "accessibility".equals(mode));
        bPorter.setOnClickListener(v -> setConnectionMode("porter"));
        bShizuku.setOnClickListener(v -> setConnectionMode("shizuku"));
        bAccess.setOnClickListener(v -> setConnectionMode("accessibility"));
        seg.addView(bPorter, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        lp1.leftMargin = Ui.dp(this, 8);
        seg.addView(bShizuku, lp1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = Ui.dp(this, 8);
        seg.addView(bAccess, lp);
        card.addView(seg);

        if (porterMode) {
            shizukuStatusView = Ui.text(this,
                "Status: " + PorterClient.state()
                    + (PorterClient.isConnected()
                        ? " (uid " + PorterClient.executionUid() + ")" : ""),
                13.5f, Ui.MUTED, false);
            shizukuStatusView.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2));
            card.addView(shizukuStatusView);
            card.addView(Ui.text(this,
                "Turn the toggle on and tap Allow in Porter. "
                + "That is all — it connects instantly.",
                12.5f, Ui.FAINT, false));
            card.addView(porterToggleRow());
            TextView diag = Ui.text(this, porterDiagnosticsText(),
                11.5f, Ui.FAINT, false);
            diag.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
            card.addView(diag);
            // Details: guidelines hidden until tapped (v3.24)
            LinearLayout detailsBox = new LinearLayout(this);
            detailsBox.setOrientation(LinearLayout.VERTICAL);
            detailsBox.setVisibility(View.GONE);
            detailsBox.addView(Ui.text(this,
                "Porter gives TapPilotX ADB-level access, like Shizuku "
                + "but maintained. How to set up:\n"
                + "1) Download and install Porter (button below).\n"
                + "2) Open Porter and start it there — follow its own "
                + "steps (wireless debugging or computer, once).\n"
                + "3) Come back here, turn the Porter permission toggle "
                + "on and tap Allow in Porter's dialog. It connects "
                + "instantly — nothing else to set up.\n"
                + "4) After a phone reboot, start Porter again, then "
                + "the toggle connects as before.\n"
                + "Porter download: " + PorterClient.RELEASE_URL,
                12.5f, Ui.FAINT, false));
            Button download = Ui.button(this, "Download Porter", false);
            download.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(PorterClient.RELEASE_URL)));
                } catch (Exception ignored) {}
            });
            detailsBox.addView(download);
            Button detailsBtn = Ui.button(this, "Details \u25b8", false);
            detailsBtn.setOnClickListener(v -> {
                boolean show = detailsBox.getVisibility() != View.VISIBLE;
                detailsBox.setVisibility(show ? View.VISIBLE : View.GONE);
                detailsBtn.setText(show ? "Details \u25be" : "Details \u25b8");
            });
            card.addView(detailsBtn);
            card.addView(detailsBox);
            Button open = Ui.button(this,
                PorterClient.isInstalled(this) ? "Open Porter app"
                                               : "Install Porter", false);
            open.setOnClickListener(v -> {
                if (PorterClient.isInstalled(this)) openPorterApp();
                else showPorterGuide();
            });
            card.addView(open);
        } else if (shizukuMode) {
            shizukuStatusView = Ui.text(this, "Status: " + shizukuStatusText(),
                13.5f, Ui.MUTED, false);
            shizukuStatusView.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2));
            card.addView(shizukuStatusView);
            card.addView(Ui.text(this,
                "Turn the toggle on and allow TapPilotX in Shizuku. "
                + "That is all — nothing else to set up.",
                12.5f, Ui.FAINT, false));
            card.addView(shizukuToggleRow());
            TextView diag = Ui.text(this, shizukuDiagnosticsText(),
                11.5f, Ui.FAINT, false);
            diag.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 8));
            card.addView(diag);
            Button open = Ui.button(this,
                ShizukuClient.isInstalled(this) ? "Open Shizuku app"
                                                : "How do I start Shizuku?", false);
            open.setOnClickListener(v -> {
                if (ShizukuClient.isInstalled(this)) openShizukuApp();
                else showShizukuGuide();
            });
            card.addView(open);
        } else {
            card.addView(Ui.text(this,
                "Turn these on once. Accessibility is the main one; "
                + "the rest keep the agent running smoothly.",
                12.5f, Ui.FAINT, false));
            boolean accOn = ShizukuClient.isAccessibilityEnabled(this);
            card.addView(permRow("Accessibility", accOn,
                "Open Accessibility", v -> {
                    try {
                        startActivity(new Intent(
                            Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Exception e) { toast("Could not open settings"); }
                }));
            boolean overlayOn = Build.VERSION.SDK_INT < 23
                || Settings.canDrawOverlays(this);
            card.addView(permRow("Display over other apps", overlayOn,
                "Allow overlay", v -> {
                    try {
                        startActivity(new Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) { toast("Could not open settings"); }
                }));
            boolean batteryOn = false;
            try {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                batteryOn = pm != null
                    && pm.isIgnoringBatteryOptimizations(getPackageName());
            } catch (Exception ignored) {}
            card.addView(permRow("Battery — unrestricted", batteryOn,
                "Allow unrestricted battery", v -> {
                    try {
                        startActivity(new Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) { toast("Could not open settings"); }
                }));
            boolean notifOn = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            card.addView(permRow("Notifications", notifOn,
                "Allow notifications", v -> {
                    if (Build.VERSION.SDK_INT >= 33)
                        requestPermissions(new String[]{
                            Manifest.permission.POST_NOTIFICATIONS}, 46);
                }));
            boolean micOn = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
            card.addView(permRow("Microphone (voice)", micOn,
                "Allow microphone", v -> requestPermissions(
                    new String[]{Manifest.permission.RECORD_AUDIO}, 47)));
        }
        return card;
    }

    private LinearLayout permRow(String name, boolean on, String btnLabel,
            View.OnClickListener action) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(this, 10), 0, 0);
        box.addView(Ui.text(this, (on ? "✓  " : "○  ") + name
            + (on ? " — on" : " — off"), 14.5f, Ui.TEXT, true));
        // v3.24: Accessibility button always visible (on or off) so
        // the user can turn it on/off in system settings any time.
        if (!on || "Open Accessibility".equals(btnLabel)) {
            Button b = Ui.button(this, btnLabel, false);
            b.setOnClickListener(action);
            box.addView(b);
        }
        return box;
    }

    private volatile boolean shizukuSetupRunning = false;
    private boolean autoSetupRetried = false;

    private String appVersionName() {
        try {
            return getPackageManager()
                .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) { return ""; }
    }

    private boolean shizukuToggleOn() {
        return getSharedPreferences("connection", MODE_PRIVATE)
            .getBoolean("shizuku_enabled", true)
            && ShizukuClient.isConnected();
    }

    /** Animated toggle: thumb slides right + track turns green when on. */
    private LinearLayout shizukuToggleRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, "Shizuku permission", 15, Ui.TEXT, true));
        shizukuToggleLabel = Ui.text(this, shizukuToggleOn() ? "On" : "Off",
            12.5f, Ui.MUTED, false);
        texts.addView(shizukuToggleLabel);
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.FrameLayout track = new android.widget.FrameLayout(this);
        int trackW = Ui.dp(this, 58), trackH = Ui.dp(this, 32);
        android.graphics.drawable.GradientDrawable trackBg =
            new android.graphics.drawable.GradientDrawable();
        trackBg.setCornerRadius(trackH / 2f);
        shizukuTrackBg = trackBg;
        trackBg.setColor(shizukuToggleOn()
            ? android.graphics.Color.parseColor("#22C55E")
            : android.graphics.Color.parseColor("#3A3A3A"));
        track.setBackground(trackBg);
        View thumb = new View(this);
        android.graphics.drawable.GradientDrawable thumbBg =
            new android.graphics.drawable.GradientDrawable();
        thumbBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        thumbBg.setColor(android.graphics.Color.WHITE);
        thumb.setBackground(thumbBg);
        int thumbSize = Ui.dp(this, 26);
        android.widget.FrameLayout.LayoutParams tp =
            new android.widget.FrameLayout.LayoutParams(thumbSize, thumbSize);
        tp.gravity = Gravity.CENTER_VERTICAL;
        tp.leftMargin = Ui.dp(this, 3);
        track.addView(thumb, tp);
        float endX = trackW - thumbSize - Ui.dp(this, 6);
        shizukuThumb = thumb; shizukuThumbEndX = endX;
        thumb.setTranslationX(shizukuToggleOn() ? endX : 0f);
        row.addView(track, new LinearLayout.LayoutParams(trackW, trackH));
        row.setOnClickListener(v -> {
            if (shizukuSetupRunning) return;
            if (shizukuToggleOn()) {
                getSharedPreferences("connection", MODE_PRIVATE).edit()
                    .putBoolean("shizuku_enabled", false).apply();
                renderShizukuToggle(false);
                toast("Shizuku off");
                frame.postDelayed(() -> {
                    if ("settings".equals(screen)) showScreen("settings", false);
                }, 350);
            } else {
                getSharedPreferences("connection", MODE_PRIVATE).edit()
                    .putBoolean("shizuku_enabled", true).apply();
                shizukuSetup();
            }
        });
        Ui.pressable(row);
        return row;
    }

    private void renderShizukuToggle(boolean on) {
        if (shizukuToggleLabel != null) shizukuToggleLabel.setText(on ? "On" : "Off");
        if (shizukuTrackBg != null) shizukuTrackBg.setColor(
            android.graphics.Color.parseColor(on ? "#22C55E" : "#3A3A3A"));
        if (shizukuThumb != null) shizukuThumb.animate()
            .translationX(on ? shizukuThumbEndX : 0f).setDuration(220).start();
    }

    /** First-open setup prompt. Skipped when connection + key are ready. */
    private void maybeSetupPrompt() {
        if (!prefs.nameOnboarded()) return;
        // Shizuku mode + already allowed: quietly make sure the agent
        // can run, no prompt, no repeated permission ask.
        if ("shizuku".equals(connectionMode())
                && getSharedPreferences("connection", MODE_PRIVATE)
                    .getBoolean("shizuku_enabled", true)
                && ShizukuClient.pingBinder()
                && ShizukuClient.checkSelfPermission()
                && PhoneAccessService.instance == null) {
            shizukuSetup();
        }
        boolean keyOk = prefs.hasKey();
        boolean connOk = PhoneAccessService.instance != null
            || ("porter".equals(connectionMode())
                && PorterClient.isConnected())
            || ("shizuku".equals(connectionMode())
                && ShizukuClient.pingBinder()
                && ShizukuClient.checkSelfPermission());
        if (keyOk && connOk) return;
        StringBuilder msg = new StringBuilder();
        if (!connOk) msg.append("1) Settings → Porter and Accessibility: "
            + "choose Porter and allow the permission, or choose "
            + "Accessibility and turn it on.\n\n");
        if (!keyOk) msg.append("2) Add your Gemini API key in Settings "
            + "→ AI Provider.\n\n");
        msg.append("You only need to do this once.");
        AlertDialog.Builder b = new AlertDialog.Builder(this)
            .setTitle("Set up TapPilotX")
            .setMessage(msg.toString())
            .setNegativeButton("Later", null);
        if (!connOk) b.setPositiveButton("Set up connection", (d, w) -> {
            settingsCat = "shizuku"; showScreen("settings", false);
        });
        else b.setPositiveButton("Add API key", (d, w) -> {
            settingsCat = "ai"; showScreen("settings", false);
        });
        b.show();
    }

    private void refreshShizukuCard() {
        if (shizukuStatusView != null)
            shizukuStatusView.setText("Status: " + shizukuStatusText());
    }

    private void openShizukuApp() {
        Intent i = getPackageManager()
            .getLaunchIntentForPackage(ShizukuClient.MANAGER_PKG);
        if (i != null) startActivity(i);
        else showShizukuGuide();
    }

    private void showShizukuGuide() {
        new AlertDialog.Builder(this)
            .setTitle("Start Shizuku")
            .setMessage(
                "1) Install Shizuku from the Play Store / shizuku.rikka.app.\n"
                + "2) Open Shizuku and start it there (it shows its own "
                + "steps).\n"
                + "3) Come back here and turn the Shizuku permission "
                + "toggle on, then tap Allow.\n\n"
                + "Or switch the mode above to Accessibility and turn "
                + "that on instead — either one is enough.")
            .setPositiveButton("Shizuku app / download", (d, w) -> {
                if (ShizukuClient.isInstalled(this)) openShizukuApp();
                else {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://shizuku.rikka.app/download/")));
                    } catch (Exception ignored) {}
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    /** Toggle on = ask Shizuku permission (only if not already allowed),
     *  then done. Accessibility is enabled quietly in the background
     *  so tasks can run; nothing technical is shown. */
    private void shizukuSetup() {
        if (shizukuSetupRunning) return;
        if (!ShizukuClient.isInstalled(this)) {
            showShizukuGuide();
            if ("settings".equals(screen)) showScreen("settings", false);
            return;
        }
        shizukuSetupRunning = true;
        new Thread(() -> {
            String toastMsg;
            boolean ok = false;
            try {
                if (true) {
                    if (ShizukuClient.connectBlocking(this, true)) {
                        ok = ShizukuClient.enableAccessibility(this);
                        toastMsg = ok
                            ? "Shizuku connected and verified ✓"
                            : ShizukuClient.lastError();
                    } else {
                        toastMsg = ShizukuClient.lastError();
                    }
                }
            } catch (Exception e) {
                toastMsg = "Could not connect to Shizuku — open the "
                    + "Shizuku app and check it is running";
            }
            boolean granted = ok;
            String msg = toastMsg;
            shizukuSetupRunning = false;
            runOnUiThread(() -> {
                toast(msg);
                renderShizukuToggle(granted);
                refreshSetup();
                if ("settings".equals(screen)) showScreen("settings", false);
            });
        }, "tappilot-shizuku").start();
    }


    // ---------- Porter (v3.24, Shizuku alternative) ----------

    private volatile boolean porterSetupRunning = false;

    private boolean porterToggleOn() {
        return getSharedPreferences("connection", MODE_PRIVATE)
            .getBoolean("porter_enabled", true)
            && PorterClient.isConnected();
    }

    private String porterDiagnosticsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Porter: ").append(PorterClient.state()).append("\n");
        sb.append("Connection: ").append(PorterClient.connection() != null
            ? "held" : "not available").append("\n");
        sb.append("Permission: ").append(PorterClient.isPermissionGranted()
            ? "granted" : "not granted").append("\n");
        sb.append("Shell: ").append(PorterClient.isShellVerified()
            ? "verified, uid " + PorterClient.executionUid()
            : "not verified").append("\n");
        long ok = PorterClient.lastSuccessAt();
        sb.append("Last successful connection: ").append(ok == 0 ? "never"
            : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date(ok)))
          .append("\n");
        String err = PorterClient.lastError();
        if (err != null && !err.isEmpty())
            sb.append("Last error: ").append(err).append("\n");
        sb.append("HyperOS tip: set TapPilotX and Porter battery to "
            + "Unrestricted and allow autostart; after a reboot, "
            + "start Porter again.\n");
        String log = PorterClient.diagnosticLog();
        if (!log.isEmpty()) sb.append("\nLog:\n").append(log);
        return sb.toString();
    }

    /** Animated toggle, same look as the Shizuku one. */
    private LinearLayout porterToggleRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, "Porter permission", 15, Ui.TEXT, true));
        shizukuToggleLabel = Ui.text(this, porterToggleOn() ? "On" : "Off",
            12.5f, Ui.MUTED, false);
        texts.addView(shizukuToggleLabel);
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        android.widget.FrameLayout track = new android.widget.FrameLayout(this);
        int trackW = Ui.dp(this, 58), trackH = Ui.dp(this, 32);
        android.graphics.drawable.GradientDrawable trackBg =
            new android.graphics.drawable.GradientDrawable();
        trackBg.setCornerRadius(trackH / 2f);
        shizukuTrackBg = trackBg;
        trackBg.setColor(porterToggleOn()
            ? android.graphics.Color.parseColor("#22C55E")
            : android.graphics.Color.parseColor("#3A3A3A"));
        track.setBackground(trackBg);
        View thumb = new View(this);
        android.graphics.drawable.GradientDrawable thumbBg =
            new android.graphics.drawable.GradientDrawable();
        thumbBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        thumbBg.setColor(android.graphics.Color.WHITE);
        thumb.setBackground(thumbBg);
        int thumbSize = Ui.dp(this, 26);
        android.widget.FrameLayout.LayoutParams tp =
            new android.widget.FrameLayout.LayoutParams(thumbSize, thumbSize);
        tp.gravity = Gravity.CENTER_VERTICAL;
        tp.leftMargin = Ui.dp(this, 3);
        track.addView(thumb, tp);
        float endX = trackW - thumbSize - Ui.dp(this, 6);
        shizukuThumb = thumb; shizukuThumbEndX = endX;
        thumb.setTranslationX(porterToggleOn() ? endX : 0f);
        row.addView(track, new LinearLayout.LayoutParams(trackW, trackH));
        row.setOnClickListener(v -> {
            if (porterSetupRunning) return;
            if (porterToggleOn()) {
                getSharedPreferences("connection", MODE_PRIVATE).edit()
                    .putBoolean("porter_enabled", false).apply();
                renderShizukuToggle(false);
                toast("Porter off");
                frame.postDelayed(() -> {
                    if ("settings".equals(screen)) showScreen("settings", false);
                }, 350);
            } else {
                getSharedPreferences("connection", MODE_PRIVATE).edit()
                    .putBoolean("porter_enabled", true).apply();
                porterSetup();
            }
        });
        Ui.pressable(row);
        return row;
    }

    private void openPorterApp() {
        Intent i = getPackageManager()
            .getLaunchIntentForPackage(PorterClient.MANAGER_PKG);
        if (i != null) startActivity(i);
        else showPorterGuide();
    }

    private void showPorterGuide() {
        new AlertDialog.Builder(this)
            .setTitle("Start Porter")
            .setMessage(
                "1) Install Porter (link below).\n"
                + "2) Open Porter and start it there (it shows its own "
                + "steps).\n"
                + "3) Come back here and turn the Porter permission "
                + "toggle on, then tap Allow — it connects instantly.\n\n"
                + "Or switch the mode above to Accessibility and turn "
                + "that on instead — either one is enough.")
            .setPositiveButton("Porter download", (d, w) -> {
                if (PorterClient.isInstalled(this)) openPorterApp();
                else {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse(PorterClient.RELEASE_URL)));
                    } catch (Exception ignored) {}
                }
            })
            .setNegativeButton("Close", null)
            .show();
    }

    /** Toggle on = ask Porter permission (only if not already allowed).
     *  Allow in Porter's dialog resumes instantly — no polling — then
     *  shell verification + Accessibility enable in the same flow. */
    private void porterSetup() {
        if (porterSetupRunning) return;
        if (!PorterClient.isInstalled(this)) {
            showPorterGuide();
            if ("settings".equals(screen)) showScreen("settings", false);
            return;
        }
        porterSetupRunning = true;
        new Thread(() -> {
            String toastMsg;
            boolean ok = false;
            try {
                if (PorterClient.connectBlocking(this, true)) {
                    ok = PorterClient.enableAccessibility(this);
                    toastMsg = ok
                        ? "Porter connected and verified \u2713"
                        : PorterClient.lastError();
                } else {
                    toastMsg = PorterClient.lastError();
                }
            } catch (Exception e) {
                toastMsg = "Could not connect to Porter — open the "
                    + "Porter app and check it is running";
            }
            boolean granted = ok;
            String msg = toastMsg;
            porterSetupRunning = false;
            runOnUiThread(() -> {
                toast(msg);
                renderShizukuToggle(granted);
                refreshSetup();
                if ("settings".equals(screen)) showScreen("settings", false);
            });
        }, "tappilot-porter").start();
    }

    private void appendLogUi(String msg) {
        runOnUiThread(() -> appendLog(msg));
    }

    private void toggleWakeWord() {
        if (prefs.wakeEnabled()) {
            prefs.setWakeEnabled(false);
            WakeWordService.stop(this);
            toast("Wake word OFF");
            showScreen("settings", false);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 44);
            return;
        }
        prefs.setWakeEnabled(true);
        WakeWordService.start(this);
        toast("Hey CCC wake word ON — now say: Hey CCC");
        frame.postDelayed(() -> { if ("settings".equals(screen)) showScreen("settings", false); }, 600);
    }

    // ---------- dictation (v2.3): record -> Gemini -> insert for review ----------

    private void startDictation(EditText target) {
        if (target == null) { toast("Go to the Home/Chat screen first"); return; }
        if (dictDialog != null && dictDialog.isShowing()) return;
        dictTarget = target;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            pendingDictationChat = target == chatInput;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 43);
            return;
        }
        WakeWordService.pauseForMic();
        if (AgentService.voiceOn) {
            AgentService.voiceOff(this);
            appendLog("🎙 Voice commands turned off for dictation (mic conflict).");
            frame.postDelayed(this::beginDictation, 500);
        } else {
            frame.postDelayed(this::beginDictation, 250);
        }
    }

    private void beginDictation() {
        if (isFinishing()) return;
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = Ui.dp(this, 18);
        panel.setPadding(pad, pad, pad, pad);
        dictOrb = new OrbView(this);
        dictOrb.setVoiceState(1);
        panel.addView(dictOrb, new LinearLayout.LayoutParams(Ui.dp(this, 120), Ui.dp(this, 120)));
        dictStatus = Ui.text(this, "Listening… speak", 16, Ui.TEXT, true);
        dictStatus.setGravity(Gravity.CENTER);
        panel.addView(dictStatus);
        dictLevel = Ui.text(this, "○○○○○○○○○○  0s", 14, Ui.MUTED, false);
        dictLevel.setGravity(Gravity.CENTER);
        panel.addView(dictLevel);
        panel.addView(Ui.text(this,
            "It stops on its own when you pause. The text goes into the input box — check it, then send.",
            12, Ui.FAINT, false));
        dictStopBtn = Ui.button(this, "⏹ Stop — write it down", true);
        dictStopBtn.setOnClickListener(v -> {
            if (dictRecorder != null && dictRecorder.isRecording()) dictRecorder.stop();
            else if (dictFallback != null) {
                try { dictFallback.stopListening(); } catch (Exception ignored) {}
            } else dismissDictation();
        });
        panel.addView(dictStopBtn);
        Button cancel = Ui.button(this, "Cancel", false);
        cancel.setOnClickListener(v -> dismissDictation());
        panel.addView(cancel);
        dictDialog = new AlertDialog.Builder(this).setView(panel).setCancelable(false).create();
        dictDialog.show();

        if (prefs.geminiKey().trim().isEmpty()) {
            dictStatus.setText("No Gemini key — listening with phone recognition… speak");
            startFallbackDictation();
            return;
        }
        dictRecorder = new AudioRecorder();
        boolean ok = dictRecorder.start(this, new AudioRecorder.Listener() {
            @Override public void onLevel(float level, long elapsedMs) {
                if (dictOrb != null) dictOrb.setLevel(level * 10f);
                if (dictLevel != null) {
                    int bars = Math.round(level * 10);
                    StringBuilder b = new StringBuilder();
                    for (int i = 0; i < 10; i++) b.append(i < bars ? "●" : "○");
                    dictLevel.setText(b + "  " + (elapsedMs / 1000) + "s");
                }
            }
            @Override public void onStopped(java.io.File file, long elapsedMs, String reason) {
                transcribeDictation(file);
            }
            @Override public void onError(String msg) {
                if (dictStatus != null)
                    dictStatus.setText(msg + " Say it again with phone recognition…");
                startFallbackDictation();
            }
        }, 1200, 1800, 60000, 10000);
        if (!ok) startFallbackDictation();
    }

    private void transcribeDictation(java.io.File file) {
        if (dictStatus != null) dictStatus.setText("Transcribing… (Gemini transcription)");
        if (dictOrb != null) dictOrb.setVoiceState(2);
        if (dictStopBtn != null) dictStopBtn.setEnabled(false);
        new Thread(() -> {
            String text = null, error = null;
            try {
                text = new LlmClient(prefs).transcribeAudio(file);
            } catch (Exception e) {
                error = e.getMessage();
            } finally {
                file.delete();
            }
            final String fText = text, fError = error;
            runOnUiThread(() -> {
                if (fText != null && !fText.trim().isEmpty()) {
                    insertDictation(fText.trim());
                } else {
                    if (dictStatus != null) dictStatus.setText(
                        (fError != null ? fError : "Nothing was heard.")
                        + " Say it again with phone recognition…");
                    if (dictOrb != null) dictOrb.setVoiceState(1);
                    if (dictStopBtn != null) dictStopBtn.setEnabled(true);
                    startFallbackDictation();
                }
            });
        }, "tappilot-dictation").start();
    }

    /** Fallback: phone SpeechRecognizer (bn-BD + en), one shot. */
    private void startFallbackDictation() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            if (dictStatus != null) dictStatus.setText(
                "This phone has no speech recognition either. Add a Gemini key and try again.");
            if (dictStopBtn != null) { dictStopBtn.setEnabled(true); dictStopBtn.setText("Close"); }
            return;
        }
        try {
            if (dictFallback != null) dictFallback.destroy();
            dictFallback = SpeechRecognizer.createSpeechRecognizer(this);
            dictFallback.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rms) {
                    if (dictOrb != null) dictOrb.setLevel(rms);
                }
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onError(int error) {
                    if (dictStatus != null) dictStatus.setText(
                        "Not heard (error " + error + "). Tap the mic and try again.");
                    if (dictStopBtn != null) {
                        dictStopBtn.setEnabled(true); dictStopBtn.setText("Close");
                    }
                }
                @Override public void onResults(Bundle results) {
                    ArrayList<String> heard = results == null ? null
                        : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (heard != null && !heard.isEmpty()
                            && !heard.get(0).trim().isEmpty()) insertDictation(heard.get(0).trim());
                    else onError(SpeechRecognizer.ERROR_NO_MATCH);
                }
                @Override public void onPartialResults(Bundle partial) {
                    ArrayList<String> heard = partial == null ? null
                        : partial.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (heard != null && !heard.isEmpty() && dictStatus != null)
                        dictStatus.setText("🎙 " + heard.get(0) + "…");
                }
                @Override public void onEvent(int type, Bundle p) {}
            });
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD");
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD");
            ArrayList<String> extra = new ArrayList<>();
            extra.add("en-US"); extra.add("bn-BD");
            i.putExtra("android.speech.extra.ADDITIONAL_LANGUAGES", extra);
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1600);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000);
            frame.postDelayed(() -> {
                try { if (dictFallback != null) dictFallback.startListening(i); }
                catch (Exception e) {
                    if (dictStatus != null) dictStatus.setText("Recognition could not start: "
                        + e.getMessage());
                }
            }, 300);
        } catch (Exception e) {
            if (dictStatus != null) dictStatus.setText("Recognition error: " + e.getMessage());
        }
    }

    private void insertDictation(String text) {
        EditText target = dictTarget;
        dismissDictation();
        if (target == null) return;
        String existing = target.getText().toString().trim();
        target.setText(existing.isEmpty() ? text : existing + " " + text);
        target.setSelection(target.getText().length());
        target.requestFocus();
        if (target == taskInput) savedTaskText = target.getText().toString();
        toast("Written down — check it, then send");
        appendLog("🎙 Dictation: " + text);
    }

    private void dismissDictation() {
        if (dictRecorder != null) { dictRecorder.cancel(); dictRecorder = null; }
        if (dictFallback != null) {
            try { dictFallback.cancel(); dictFallback.destroy(); } catch (Exception ignored) {}
            dictFallback = null;
        }
        if (dictDialog != null) { dictDialog.dismiss(); dictDialog = null; }
        dictStatus = null; dictLevel = null; dictStopBtn = null; dictOrb = null;
    }

    private void voiceInput() { startDictation(taskInput); }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == 1001 && result == RESULT_OK && data != null) {
            ArrayList<String> heard = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (heard != null && !heard.isEmpty() && taskInput != null) taskInput.setText(heard.get(0));
        }
        handleFileResult(request, result, data);
    }
    private boolean accessibilityOn() {
        return ShizukuClient.isAccessibilityEnabled(this);
    }
    private void refreshSetup() {
        if (setupView == null) return;
        boolean access = accessibilityOn();
        boolean key = prefs.hasKey();
        boolean shizukuMode = !"accessibility".equals(connectionMode());
        boolean connOk = access || (shizukuMode
            && ShizukuClient.pingBinder()
            && ShizukuClient.checkSelfPermission());
        if (setupSummary != null) {
            setupSummary.setText(connOk && key
                ? "All set — ready" : "Tap to finish setup");
            setupSummary.setTextColor(connOk && key ? Ui.OK : Ui.MUTED);
        }
        setupView.setText(mark(connOk) + "  "
            + (shizukuMode ? "Shizuku permission (" + shizukuStatusText() + ")"
                           : "Accessibility (" + (access ? "on" : "off") + ")")
            + "\n" + mark(key) + "  API key set (" + prefs.provider() + ")\n"
            + "Settings \u2192 Porter and Accessibility to change mode.");
        setupBox.removeAllViews();
        if (!connOk) setupBox.addView(setupButton("Set up connection",
            v -> { settingsCat = "shizuku"; showScreen("settings", false); }));
        if (connOk && key)
            setupBox.addView(Ui.text(this, "Everything is ready. Talk to me or give me a task.",
                14, Ui.OK, true));
    }
    private String mark(boolean ok) { return ok ? "✓" : "○"; }
    private Button setupButton(String label, View.OnClickListener l) {
        Button b = Ui.button(this, label, false);
        b.setOnClickListener(l);
        return b;
    }
    private void appendLog(String msg) {
        if (msg == null || msg.isEmpty()) return;
        logText.append(msg).append('\n');
        if (logView != null) logView.setText(logText.toString().trim());
    }
    private void toast(String s) {
        if (!TextUtils.isEmpty(s)) Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------- v3.8 Memory manager ----------
    private void buildMemory() {
        LinearLayout root = pageRoot("Memory manager",
            "Preferences / corrections / experience — you can edit or delete them");
        JSONArray mem = Handbook.memory(prefs);
        if (mem.length() == 0) {
            LinearLayout c = Ui.card(this);
            c.addView(Ui.text(this, "Memory is empty. Say \"remember…\" (or \"mone rekho…\") in chat "
                + "and it will be saved here.", 14, Ui.MUTED, false));
            root.addView(c);
        }
        for (int i = mem.length() - 1; i >= 0; i--) {
            JSONObject o = mem.optJSONObject(i); if (o == null) continue;
            final long id = o.optLong("id");
            final String content = o.optString("content");
            LinearLayout c = Ui.card(this);
            c.addView(Ui.text(this, "[" + o.optString("type") + "] " + content,
                14, Ui.TEXT, false));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button edit = Ui.button(this, "Edit", false);
            edit.setOnClickListener(v -> {
                EditText in = Ui.input(this, "Memory", content, false, 3);
                new AlertDialog.Builder(this).setTitle("Edit memory")
                    .setView(in)
                    .setPositiveButton("Save", (d, w) -> {
                        Handbook.editMemory(prefs, id, in.getText().toString());
                        Agents.audit(prefs, "Memory edited");
                        showScreen("memory", false);
                    })
                    .setNegativeButton("Cancel", null).show();
            });
            Button del = Ui.button(this, "Delete", false);
            del.setOnClickListener(v -> {
                Handbook.deleteMemory(prefs, id);
                Agents.audit(prefs, "Memory deleted");
                toast("Memory deleted"); showScreen("memory", false);
            });
            row.addView(edit, new LinearLayout.LayoutParams(0, -2, 1f));
            row.addView(del, new LinearLayout.LayoutParams(0, -2, 1f));
            c.addView(row);
            root.addView(c);
        }
    }

    // ---------- v3.8 Live timeline ----------
    private void buildTimeline() {
        LinearLayout root = pageRoot("Live timeline",
            "Task steps with their times");
        LinearLayout c = Ui.card(this);
        TextView tv = Ui.text(this, Agents.timelineSummary(prefs),
            13.5f, Ui.MUTED, false);
        tv.setTextIsSelectable(true);
        c.addView(tv);
        Button refresh = Ui.button(this, "↻ Refresh", true);
        refresh.setOnClickListener(v -> showScreen("timeline", false));
        c.addView(refresh);
        Button share = Ui.button(this, "Share timeline", false);
        share.setOnClickListener(v -> shareText("TapPilotX timeline",
            Agents.timelineSummary(prefs)));
        c.addView(share);
        Button clear = Ui.button(this, "Clear timeline", false);
        clear.setOnClickListener(v -> {
            Agents.clearTimeline(prefs); showScreen("timeline", false);
        });
        c.addView(clear);
        root.addView(c);
    }

    // ---------- v3.8 Smart notifications ----------
    private void buildNotifs() {
        LinearLayout root = pageRoot("Smart notifications",
            "Summary + reply suggestion (never sent without approval)");
        LinearLayout c = Ui.card(this);
        boolean on = NotifyAgentService.instance != null;
        c.addView(Ui.text(this, "Notification Access: "
            + (on ? "ON ✅" : "OFF — turn it on for summaries"), 14, Ui.TEXT, true));
        Button enable = Ui.button(this, "Turn on Notification Access", !on);
        enable.setOnClickListener(v -> {
            try {
                startActivity(new Intent(
                    "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
            } catch (Exception e) { toast("Could not open Settings"); }
        });
        c.addView(enable);
        root.addView(c);
        JSONArray inbox = NotifyAgentService.inbox(prefs);
        if (inbox.length() == 0) {
            LinearLayout e = Ui.card(this);
            e.addView(Ui.text(this, NotifyAgentService.summary(prefs),
                14, Ui.MUTED, false));
            root.addView(e);
        }
        for (int i = inbox.length() - 1; i >= 0; i--) {
            JSONObject o = inbox.optJSONObject(i); if (o == null) continue;
            final String key = o.optString("key");
            final String title = o.optString("title");
            final String text = o.optString("text");
            LinearLayout card = Ui.card(this);
            card.addView(Ui.text(this, title, 15, Ui.TEXT, true));
            if (!text.isEmpty())
                card.addView(Ui.text(this, text, 13.5f, Ui.MUTED, false));
            card.addView(Ui.text(this, o.optString("pkg"), 11.5f, Ui.FAINT, false));
            if (o.optBoolean("canReply")) {
                Button reply = Ui.button(this, "💬 Reply suggestion", false);
                reply.setOnClickListener(v -> {
                    String sug = NotifyAgentService.suggestReply(title, text);
                    EditText in = Ui.input(this, "Reply", sug, false, 2);
                    new AlertDialog.Builder(this)
                        .setTitle("Send this reply?")
                        .setMessage("It will be sent only if you approve. "
                            + "Edit it first if you like.")
                        .setView(in)
                        .setPositiveButton("Yes, send it", (d, w) -> {
                            NotifyAgentService svc = NotifyAgentService.instance;
                            boolean ok = svc != null && svc.replyTo(key,
                                in.getText().toString().trim());
                            Agents.audit(prefs, "Notification reply "
                                + (ok ? "sent" : "failed"));
                            toast(ok ? "Reply sent ✓"
                                     : "Could not send the reply (has the notification gone?)");
                        })
                        .setNegativeButton("No", null).show();
                });
                card.addView(reply);
            }
            root.addView(card);
        }
        LinearLayout c2 = Ui.card(this);
        Button share = Ui.button(this, "Share summary", false);
        share.setOnClickListener(v -> shareText("Notification summary",
            NotifyAgentService.summary(prefs)));
        c2.addView(share);
        Button clear = Ui.button(this, "Clear notifications", false);
        clear.setOnClickListener(v -> {
            NotifyAgentService.clearInbox(prefs); showScreen("notifs", false);
        });
        c2.addView(clear);
        root.addView(c2);
    }

    // ---------- v3.8 File Intelligence ----------
    private static final int REQ_FILE = 4711;
    private void pickFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/pdf", "text/*", "image/*"});
            startActivityForResult(i, REQ_FILE);
        } catch (Exception e) { toast("Could not open the file picker"); }
    }
    private void handleFileResult(int req, int res, Intent data) {
        if (req != REQ_FILE || res != RESULT_OK || data == null
                || data.getData() == null) return;
        final Uri uri = data.getData();
        JSONObject th = currentThread(true);
        appendUserMsg(th, "📄 Analyse this file");
        appendChatReply(th, "Reading the file…");
        showScreen("home", false);
        new Thread(() -> {
            String result;
            try { result = analyzeFile(uri); }
            catch (Exception e) {
                result = "Could not analyse the file: " + e.getMessage();
            }
            final String r = result;
            runOnUiThread(() -> {
                JSONObject t2 = currentThread(true);
                appendChatReply(t2, r);
                renderChatMessages();
            });
        }, "tappilot-file").start();
    }
    private String analyzeFile(Uri uri) throws Exception {
        String type = getContentResolver().getType(uri);
        if (type == null) type = "";
        LlmClient llm = new LlmClient(prefs);
        llm.setPreferredModel(Agents.modelFor("file analysis compare", false));
        if (type.startsWith("image/")) {
            byte[] bytes = readAll(uri, 4 * 1024 * 1024);
            String b64 = android.util.Base64.encodeToString(bytes,
                android.util.Base64.NO_WRAP);
            String raw = llm.completeVision(
                "Reply ONE JSON only: {\"analysis\":\"detailed analysis of the image "
                    + "in Roman Bangla/Banglish by default (English if the image text is English): "
                    + "what is in it, a transcription of any text, the important points\"}",
                "Analyse this image.", b64);
            try {
                return "🖼 Image analysis:\n"
                    + LlmClient.parseAction(raw).optString("analysis", raw);
            } catch (Exception e) { return "🖼 Image analysis:\n" + raw; }
        }
        String text;
        if (type.contains("pdf")) text = extractPdfText(uri);
        else text = new String(readAll(uri, 512 * 1024),
            java.nio.charset.StandardCharsets.UTF_8);
        if (text.trim().isEmpty())
            return "No text could be extracted from the file (if it is a scanned PDF, "
                + "send it as an image and I will read it with vision).";
        if (text.length() > 24000) text = text.substring(0, 24000);
        String out = llm.completePlain(
            "You are TapPilotX File Intelligence. Read the user's file and give a summary "
                + "in Roman Bangla/Banglish by default (English if the file/user is in English), "
                + "the important points, any dates/numbers, and what it could be used for. "
                + "Do not invent anything that is not in the file.",
            "FILE CONTENT:\n" + text);
        Agents.audit(prefs, "File analysed (" + type + ")");
        return "📄 File analysis:\n" + out.trim();
    }
    private byte[] readAll(Uri uri, int max) throws Exception {
        java.io.InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("could not open the file");
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > max) break;
        }
        in.close();
        return bos.toByteArray();
    }
    /** Simple PDF text extraction: uncompressed Tj strings + Flate streams. */
    private String extractPdfText(Uri uri) throws Exception {
        byte[] data = readAll(uri, 8 * 1024 * 1024);
        String raw = new String(data, java.nio.charset.StandardCharsets.ISO_8859_1);
        StringBuilder out = new StringBuilder();
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("\\((?:\\\\.|[^\\\\()])*\\)\\s*Tj").matcher(raw);
        while (m.find() && out.length() < 24000) {
            String g = m.group();
            out.append(g.substring(1, g.lastIndexOf(')'))
                .replace("\\(", "(").replace("\\)", ")")
                .replace("\\\\", "\\")).append(' ');
        }
        if (out.toString().trim().length() < 40) {
            // try FlateDecode streams
            int idx = 0;
            while (out.length() < 24000) {
                int sIdx = raw.indexOf("stream", idx);
                if (sIdx < 0) break;
                int start = sIdx + 6;
                if (start < raw.length() && raw.charAt(start) == '\r') start++;
                if (start < raw.length() && raw.charAt(start) == '\n') start++;
                int eIdx = raw.indexOf("endstream", start);
                if (eIdx < 0) break;
                idx = eIdx + 9;
                try {
                    byte[] comp = raw.substring(start, eIdx)
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
                    java.util.zip.Inflater inf = new java.util.zip.Inflater();
                    inf.setInput(comp);
                    byte[] buf = new byte[65536];
                    int len = inf.inflate(buf);
                    inf.end();
                    if (len <= 0) continue;
                    String content = new String(buf, 0, len,
                        java.nio.charset.StandardCharsets.ISO_8859_1);
                    java.util.regex.Matcher mm = java.util.regex.Pattern
                        .compile("\\((?:\\\\.|[^\\\\()])*\\)\\s*Tj")
                        .matcher(content);
                    while (mm.find() && out.length() < 24000) {
                        String g = mm.group();
                        out.append(g.substring(1, g.lastIndexOf(')')))
                           .append(' ');
                    }
                } catch (Exception ignored) {}
            }
        }
        return out.toString();
    }

}
