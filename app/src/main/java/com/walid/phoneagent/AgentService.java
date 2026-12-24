package com.walid.phoneagent;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Foreground service running the agent loop:
 *  task + UI tree + history -> LLM -> ONE JSON action -> execute -> repeat (max 40). */
public class AgentService extends Service implements VoiceController.Host {
    public static final String EXTRA_TASK = "task";
    public static final String EXTRA_FLOW = "flow";
    public static final String EXTRA_QUEUE_ID = "queue_id";
    public static final String ACTION_STOP = "com.walid.phoneagent.STOP";
    public static final String ACTION_STOP_ALL = "com.walid.phoneagent.STOP_ALL";
    public static final String ACTION_VOICE_ON = "com.walid.phoneagent.VOICE_ON";
    public static final String ACTION_VOICE_OFF = "com.walid.phoneagent.VOICE_OFF";
    public static final String ACTION_WAKE_TASK = "com.walid.phoneagent.WAKE_TASK";
    public static final String ACTION_PAUSE = "com.walid.phoneagent.PAUSE";
    public static final String ACTION_RESUME = "com.walid.phoneagent.RESUME";
    public static final String BROADCAST_LOG = "com.walid.phoneagent.LOG";
    public static volatile boolean running = false;
    public static volatile boolean voiceOn = false;
    public static volatile int voiceState = VoiceController.STATE_OFF;
    /** Chat screen registers here: spoken utterances go to chat (no task
     *  execution) while it returns true. */
    public interface ChatVoiceHandler { boolean onUtterance(String text); }
    public static volatile ChatVoiceHandler chatVoiceHandler;
    private static volatile AgentService instance;
    /** v2.3 listen-only: chat replies are never spoken. Kept as a no-op. */
    public static void speakVoiceReply(String text) { }

    private static final int DEFAULT_PROGRESS_TOTAL = 40; // display only; steps unlimited by default
    // Approval policy (v2.2): only important actions ask by default —
    // password / sign-in / payment / banking / transfer. Send, submit,
    // order, download, install, delete ask only if their toggle is on.
    private static final Pattern IMPORTANT = Pattern.compile(
        "(?i)\\b(password|passcode|otp|pin|sign[- ]?in|log[- ]?in|login|"
        + "pay|payment|transfer|withdraw|checkout|banking|taka pathao)\\b");
    private static final Pattern CAT_SEND = Pattern.compile(
        "(?i)\\b(send|pathiye|pathao)\\b");
    private static final Pattern CAT_SUBMIT_ORDER = Pattern.compile(
        "(?i)\\b(submit|order|place order|buy now|kine|order koro)\\b");
    private static final Pattern CAT_DOWNLOAD_INSTALL = Pattern.compile(
        "(?i)\\b(download|download anyway|install|uninstall)\\b");
    private static final Pattern CAT_DELETE = Pattern.compile(
        "(?i)\\b(delete|remove|muche)\\b");
    private static final Pattern SECRET = Pattern.compile(
        "(?i)\\b(password|passcode|otp|pin code|one[- ]time code|verification code)\\b");
    // Known banking / mobile-money package substrings (ask-first list).
    private static final String[] BANKING = {
        "bkash", "nagad", "rocket", "dbbl", "dutchbangla", "bank", "upay",
        "tap.", "pathaopay", "cellfin", "islami", "citybank", "bracbank",
        "easternbank", "pubalibank", "sonalibank", "agrani", "janata",
        "trustbank", "mutualtrust", "primebank", "southeastbank", "ific",
        "payoneer", "paypal", "wise", "binance"
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopRequested = false;
    // v3.11 hard stop: generation guard so a stale worker (blocked in an
    // LLM call when Stop was pressed) can never re-show overlay/cursor or
    // start the next queued task after everything was cleared.
    private volatile int taskGeneration = 0;
    private volatile boolean hardStopped = false;
    private volatile boolean paused = false;
    private long recordId = -1;
    private String finishedStatus = null;
    private final List<String[]> overlaySteps = new ArrayList<>();
    private int progressStep = 0, progressTotal = 0; // 0 = unlimited steps
    private VoiceController voice;
    private volatile String currentTask = "";
    private volatile String currentStatus = "";
    private volatile String voiceAnswer = null;
    private volatile String pendingVoiceTask = null;
    private Button overlayMicBtn; // v3.27: removed from panel (kept null)
    private volatile String priorityExtra = ""; // v3.27 highest-priority extra command
    private volatile boolean extraInterrupt = false; // v3.30 double-tap listening/transcribing
    private long lastOrbTapAt = 0; // v3.29 double-tap voice command
    private Runnable orbSingleTapRunnable;
    private Thread worker;
    private WindowManager wm;
    private View overlayView;
    private TextView overlayText;
    private LinearLayout overlayStepBox;
    private View overlayProgressFill;
    private Button overlayPauseBtn;
    // v2.4 overlay orb + voice extra-command injection
    private View overlayPanel;
    private OrbView overlayOrb;
    private LinearLayout overlayOrbRow;
    private TextView overlaySummary;
    private volatile String overlaySummaryText = "";
    private volatile String lastActionSummary = "";
    private WindowManager.LayoutParams overlayLp;
    private volatile boolean overlayCollapsed = false;
    private volatile boolean overlayRecording = false;
    private AudioRecorder overlayRecorder;
    private final java.util.concurrent.ConcurrentLinkedQueue<String> extraCommands =
        new java.util.concurrent.ConcurrentLinkedQueue<>();
    private View dialogView;
    private Prefs prefs;
    // v3.4 visible mouse cursor overlay (non-touchable, tip = exact tap point)
    private CursorView cursorView;
    private WindowManager.LayoutParams cursorLp;
    private volatile float cursorX = -1, cursorY = -1;
    private volatile boolean cursorShown = false;
    private int youtubeAdWaits = 0;
    // v3.7 handbook: queue + memory/feedback layer
    private long currentQueueId = -1;
    private String lastTaskResult = "";
    private String currentPlanText = "";
    private static volatile String cachedApps = null;
    private java.util.List<String> currentHistory;
    // v3.35 completion gate: last judge verdict detail (worker thread).
    private volatile double lastJudgeConfidence = -1;
    // v3.38: ledger of the running task, for judge/deterministic
    // completion gates (worker thread writes, same thread reads).
    private volatile TaskLedger currentLedger = null;
    private volatile boolean lastJudgeVerified = false;
    private volatile String lastJudgeEvidence = "";
    private volatile String lastJudgeMissing = "";

    static final String SYSTEM_PROMPT =
        "You are TapPilotX, an operator agent controlling an Android phone for the user "
        + "through accessibility. You receive the user's task (Bangla or English), the current "
        + "screen as a list of elements with [index], and your step history.\n"
        + "Reply with ONE JSON object ONLY — no markdown, no extra text:\n"
        + "{\"action\":\"click|tap|long_click|type|type_keyboard|ime_action|key_event|clear_text|swipe|scroll|scroll_down|scroll_up|scroll_left|scroll_right|back|home|recents|notifications|"
        + "open_app|clipboard|adjust|wait|ask_user|confirm|done\",\"index\":-1,\"text\":\"\",\"x\":0,\"y\":0,"
        + "\"x2\":0,\"y2\":0,\"nx\":-1,\"ny\":-1,\"app\":\"\",\"confidence\":0.9,\"target\":\"exact visible label of the element you will tap\","
        + "\"reason\":\"\",\"message\":\"\"}\n"
        + "Rules:\n"
        + "- ANALYSE BEFORE TAP (v3.0): read the WHOLE current screen first, decide the "
        + "exact target, put its exact visible label in \"target\", then act. Never tap "
        + "hastily or guess. Prefer click by [index] (exact bounds centre is used); "
        + "coordinate tap ONLY for canvas/game elements with no index; when a "
        + "screenshot is attached give nx,ny as 0-1000 relative coordinates of the "
        + "target centre (0,0 = top-left, 1000,1000 = bottom-right) and the app "
        + "converts them to exact screen pixels — do not compute pixels yourself. Never tap "
        + "nearby/random points hoping to hit — one precise tap, verify, then re-analyse.\n"
        + "- Use element [index] values from the CURRENT screen for click/long_click/type. "
        + "tap = coordinate tap: x,y are SCREEN PIXELS (use the @x,y centre shown for an element, "
        + "or estimate from element bounds). Use tap when a click FAILED or no index fits. "
        + "Coordinates x2,y2 are for swipe.\n"
        + "- HISTORY may say an action FAILED with screen unchanged. NEVER repeat that identical "
        + "action on the same screen: use tap with coordinates, a different element, scroll, or back.\n"
        + "- LOOP ESCAPE (v3.6): if history says LOOP/FAILED/BLOCKED, that exact action "
        + "is BANNED on this screen — change strategy completely: different element, "
        + "coordinate tap from vision, opposite scroll, back, or re-search. Never "
        + "repeat scroll_down just because it is familiar; if the target is already "
        + "visible, tap it instead of scrolling.\n"
        + "- Downloads (Chrome etc.): after tapping Download, watch for prompt buttons "
        + "\"Download anyway\", \"Keep\", \"Open\" and click the right one (confirm if asked). "
        + "If nothing seems to happen, use action=notifications to check download progress, "
        + "then back. A download may take a while — wait and re-check before re-tapping Download.\n"
        + "- SLIDERS (v3.34): an element flagged slider shows value= and range= "
        + "(font size, brightness, volume). NEVER click/tap a slider centre — that "
        + "jumps it to the middle value. To change it exactly one level use "
        + "action=adjust, index=slider [index], text=increase or decrease; then "
        + "re-read the new value= to verify exactly one level changed. If the "
        + "toggle/switch already shows checked for the wanted state, do NOT click "
        + "it again (that turns it off).\n"
        + "- type / type_keyboard: put the text in \"text\" and the editable element index in \"index\". "
        + "type_keyboard types character-by-character like a real keyboard (use it for search boxes). "
        + "clear_text empties the editable element in \"index\".\n"
        + "- KEYBOARD: you CANNOT see the on-screen keyboard or its search/enter key in the "
        + "elements. After typing into ANY search box, ALWAYS submit with action=ime_action, "
        + "text=search (YouTube, Chrome, Play Store, in-app search). For forms/messages use "
        + "text=go|done|send|next|enter as fits. key_event with text=enter is the same as "
        + "ime_action enter. Never look for a keyboard search button to click.\n"
        + "- USER EXTRA COMMAND (HIGHEST PRIORITY): a small info/task the user "
        + "gives mid-task (orb double-tap) to help when you are stuck. Do JUST "
        + "that first, do not replace/abandon the main task or plan; if it says "
        + "a step is already done, skip repeating it. Then resume the existing "
        + "plan from where you left off.\n"
        + "- COPY/LINK (v3.27): after tapping Copy/Copy link ONCE, verify before "
        + "any repeat: read action=clipboard or look for a 'copied' toast/menu "
        + "closing. If the clipboard holds the link/text, copying is DONE — never "
        + "tap Copy again, go to the next step. The app hard-blocks a 3rd identical "
        + "action and bans repeats, so change strategy instead of looping.\n"
        + "- SCROLL DIRECTION (content direction, NOT finger): action=scroll_down (or scroll "
        + "text=down) = see content BELOW, e.g. find a Download button lower on the page; the "
        + "app swipes the finger UP for you. action=scroll_up (scroll text=up) = see content "
        + "ABOVE. scroll text=left|right likewise. NEVER use scroll text=down thinking finger "
        + "down — finger-down at the top triggers pull-to-refresh and reloads the page. "
        + "User saying 'scroll down' / 'niche scroll koro' ALWAYS means scroll_down. "
        + "scroll_left = see content/tabs/pictures to the LEFT (finger swipes right); "
        + "scroll_right = see content to the RIGHT, next tab/picture (finger swipes left). "
        + "Moving right / next picture or tab ('dan dike', 'porer picture/tab') = scroll_right.\n"
        + "- SCROLL AMOUNT is automatic (v3.43): small straight scrolls when options/buttons "
        + "are visible (lists: nothing gets skipped), faster only on text-only screens. "
        + "After each list action (e.g. unfollow) the list shifts: re-read the elements, "
        + "act on the next visible item, scroll small only when no actionable item remains "
        + "visible; never scroll twice in a row without re-reading.\n"
        + "- swipe: explicit FINGER direction in text=up|down|left|right (finger up reveals "
        + "below), or exact coordinates x,y -> x2,y2. Prefer scroll_down/scroll_up for paging.\n"
        + "- open_app: app = visible app name or package name.\n"
        + "- One small step at a time. After each action you will see the new screen.\n"
        + "- Verify from the screen that the task is really complete before action=done; "
        + "message = short completion summary. COMPLETION (v3.35): claim done ONCE "
        + "when the end state is visible. NEVER loop back/scroll/wait just to "
        + "'check whether it is complete' — if unsure, claim done and the app "
        + "asks the user Yes/No on screen; repeated checking is banned.\n"
        + "- ask_user when the task is ambiguous, information is missing, or a password/OTP/PIN "
        + "is needed. NEVER type passwords, OTPs or PINs yourself.\n"
        + "- confirm ONLY before important actions: password entry, sign-in/log-in, payment, "
        + "banking, money transfer. Do NOT ask confirmation for small explicitly-tasked actions "
        + "(sending a message, submit, order, download, install, clicking) — just do them. "
        + "Use action=confirm with message describing exactly what will happen, and include the "
        + "real action details in the other fields (index/text/app) so it can run after approval; "
        + "set \"text\" to the pending action name (e.g. \"click\") when confirming a click.\n"
        + "- If an element is not visible, scroll or go back; do not guess indices.\n"
        + "- THINK-VERIFY-ACT (v3.4): every step, first READ the whole screen and say in "
        + "\"reason\" what you actually see (app/page state), the exact target, and the "
        + "expected result. After acting, compare the new screen with that expectation; "
        + "if it did not happen, do NOT repeat blindly — diagnose (wrong item? ad? "
        + "sponsored? still loading? need scroll?) and change strategy. You SEE a live "
        + "HYBRID (v3.33): ACCESSIBILITY FIRST, MAXIMUM. Normally NO screenshot "
        + "is attached — act from the accessibility element list by [index] "
        + "(exact node click, fastest + most accurate; YouTube/Play Store/"
        + "Settings buttons are all in that list). A screenshot is attached "
        + "ONLY when accessibility cannot see the screen (sparse/canvas/game/"
        + "image-only web UI) or after repeated failure; "
        + "then choose the badge [index] you can actually see on the target. A small "
        + "mouse cursor pointer glides to your exact target, a small press shows at "
        + "the mouse tip on click.\n"
        + "- PLAY STORE INSTALL VERIFICATION (v3.4, CRITICAL): search results put "
        + "SPONSORED/ad apps at the TOP (e.g. searching Free Fire shows PUBG Mobile Lite / "
        + "PUBG Mobile Flash first). NEVER tap Install or open the first result blindly. "
        + "Read EVERY visible result's exact app name; elements marked SPONSORED-AD are "
        + "ads — ignore them unless the sponsored app's name EXACTLY matches the requested "
        + "app. Only open a result whose title matches the requested name (all name words, "
        + "e.g. 'Free' AND 'Fire'); if no exact match is visible, scroll_down and keep "
        + "reading names. BUT if the EXACT requested app is already visible (often the "
        + "FIRST result, with NO sponsored label), do NOT scroll at all — open it "
        + "immediately, or tap its Install button if shown. Scrolling past a visible "
        + "exact match is a mistake. On the app page, re-verify the big title exactly matches the "
        + "requested app BEFORE tapping Install; if the title differs (different game, "
        + "'Lite'/'Flash'/clone variant not asked for), go back / scroll — do NOT install. "
        + "The app also blocks Install taps when the page title does not match the task.\n"
        + "- YOUTUBE PLAY (v3.4, CRITICAL): searching is NOT the task — the video must "
        + "actually PLAY. After ime_action search, read the results, scroll_down if the "
        + "right video is not visible, and tap the actual video title/thumbnail matching "
        + "the query (not a channel avatar, not an ad, not a Shorts shelf unless asked). "
        + "AD TYPES — analyse which one it is: (1) FEED/SEARCH Sponsored card in the "
        + "results list is NOT a video ad and has NO Skip button — never wait in front "
        + "of it; scroll_down past it and tap the real video below. (2) PRE-ROLL ad "
        + "inside the video player ('Visit advertiser', countdown, 'Skip ad in N'): "
        + "tap 'Skip ad' as soon as it appears (the app also auto-taps Skip); if no "
        + "skip yet, wait — never tap the ad body/'Visit advertiser'. Waiting is ONLY "
        + "for pre-roll player ads, never for feed Sponsored cards. "
        + "After tapping a video, verify playback (pause icon, progress bar moving, video "
        + "title) before done; if it is still on search results, you have NOT finished — "
        + "tap a video. If a video will not play, scroll and try the next matching result.\n"
        + "- CONFIDENCE (v3.7): set confidence 0-1 honestly. Below 0.45 the app "
        + "blocks the tap and re-analyses with vision - never guess-tap. "
        + "action=clipboard reads copied text (secrets redacted) when the task "
        + "needs copied link/text. LEARNED MEMORY in the prompt = user "
        + "preferences/corrections/past experience: follow them; if they conflict "
        + "with the latest user instruction, the latest wins. Do not lose context in "
        + "cross-app tasks; when the app changes, read the new screen and verify.\n"
        + "- CROSS-APP (v3.8): action=open_url text=full URL/deep-link (https://, "
        + "youtube://, tel:, mailto:) opens an app/page directly; action=clipboard_set "
        + "text=... puts text on the clipboard to carry it from one app to another, then "
        + "read it back with action=clipboard; action=undo = roll back the previous step (back). "
        + "Never put sensitive text on the clipboard.\n"
        + "- reason and message in the user's language (Roman Bangla/Banglish by default, English if the user uses English), short and clear.";

    @Override public void onCreate() { super.onCreate(); instance = this; }
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String act = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(act) || ACTION_STOP_ALL.equals(act)) {
            stopAllNow("notification/intent");
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(act)) { paused = true; log("⏸ Pause (wake command)."); return START_NOT_STICKY; }
        if (ACTION_RESUME.equals(act)) { paused = false; log("▶️ Resume (wake command)."); return START_NOT_STICKY; }
        if (ACTION_WAKE_TASK.equals(act)) {
            String cmd = intent.getStringExtra(EXTRA_TASK);
            if (cmd != null && !cmd.trim().isEmpty()) onVoiceTask(cmd.trim());
            else if (!running && !voiceOn) stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_VOICE_ON.equals(act)) { turnVoiceOn(); return START_NOT_STICKY; }
        if (ACTION_VOICE_OFF.equals(act)) {
            turnVoiceOff();
            if (!running) stopSelf();
            else startForegroundCompat(currentStatus.isEmpty() ? "TapPilotX is running…" : currentStatus);
            return START_NOT_STICKY;
        }
        String task = intent == null ? "" : intent.getStringExtra(EXTRA_TASK);
        String flowJson = intent == null ? null : intent.getStringExtra(EXTRA_FLOW);
        if ((task == null || task.trim().isEmpty()) && flowJson == null) {
            if (!voiceOn && !running) stopSelf();
            return START_NOT_STICKY;
        }
        currentQueueId = intent == null ? -1 : intent.getLongExtra(EXTRA_QUEUE_ID, -1);
        begin(task == null ? null : task.trim(), flowJson);
        return START_NOT_STICKY;
    }

    private volatile boolean autoEnableInProgress = false;
    // v3.5: after a task (incl. manual Stop from the ball) the service stays
    // alive idle for a while instead of stopSelf() — stopSelf let MIUI kill
    // the process, dropping the Shizuku binder + accessibility bind, so the
    // next command demanded Shizuku on-off + Connect again. Stop now stops
    // ONLY the task; connection stays, next command runs directly.
    private final Runnable idleStop = () -> {
        if (!running && !voiceOn) { stopForeground(true); stopSelf(); }
    };
    private void stayReadyIdle() {
        startForegroundCompat("TapPilotX is ready — give a command");
        main.removeCallbacks(idleStop);
        main.postDelayed(idleStop, 15 * 60 * 1000L);
    }

    /** Start a task/flow in this (possibly already voice-running) service.
     *  v2.6: if accessibility is off but Shizuku permission is granted, the
     *  service enables it itself via Shizuku before blocking — one granted
     *  permission is enough. Only blocks if that truly fails. */
    private boolean begin(String task, String flowJson) {
        main.removeCallbacks(idleStop);
        if (running) {
            if (flowJson == null && task != null && !task.trim().isEmpty()) {
                if (prefs == null) prefs = new Prefs(this);
                long qid = Handbook.enqueue(prefs, task.trim(), 0, 0, "");
                log("🗂 Task added to the queue (#" + qid + ") - it will start on its own "
                    + "when the current task finishes: " + task.trim());
                return true;
            }
            log("⚠️ Agent already running — stop it first."); return false;
        }
        prefs = new Prefs(this);
        if (PhoneAccessService.instance == null) {
            if (autoEnableInProgress) return false;
            autoEnableInProgress = true;
            Ui.configure(this, prefs);
            startForegroundCompat("TapPilotX ready");
            new Thread(() -> {
                ShizukuClient.enableAccessibility(this);
                autoEnableInProgress = false;
                main.post(() -> {
                    if (PhoneAccessService.instance != null) {
                        begin(task, flowJson);
                    } else if (ShizukuClient.isAccessibilityEnabled(this)) {
                        // Enabled in settings, bind still in flight — wait and
                        // retry silently instead of failing to the guide.
                        log("⚡ Accessibility is enabled and binding — waiting a moment, then retrying…");
                        main.postDelayed(() -> {
                            if (PhoneAccessService.instance != null) begin(task, flowJson);
                            else {
                                log("❌ Accessibility did not turn on — check Settings → Porter and Accessibility.");
                                stayReadyIdle();
                            }
                        }, 15000);
                    } else {
                        log("❌ Accessibility did not turn on — check that the Shizuku app is "
                            + "running, allow TapPilotX in Shizuku and try again. Or turn it on "
                            + "in system settings in Accessibility mode.");
                        android.widget.Toast.makeText(this,
                            "Accessibility did not turn on — check Settings",
                            android.widget.Toast.LENGTH_LONG).show();
                        if (voiceOn && voice != null)
                            voice.speakImportant("Accessibility did not turn on. Check Shizuku and say it again.");
                        else stayReadyIdle();
                    }
                });
            }, "tappilot-auto-enable").start();
            return false;
        }
        if (flowJson == null && !prefs.hasKey()) {
            log("❌ No API key is set — add a Gemini key in Settings, then Save + Test.");
            if (voiceOn && voice != null)
                voice.speakImportant("No API key is set. Add a Gemini key in Settings and say it again.");
            else stopSelf();
            return false;
        }
        stopRequested = false;
        hardStopped = false;
        taskGeneration++;
        paused = false;
        extraInterrupt = false; // v3.31: never inherit a leaked voice interrupt
        finishedStatus = null;
        overlaySteps.clear();
        running = true;
        currentTask = flowJson != null ? "Flow" : task;
        Ui.configure(this, prefs);
        startForegroundCompat("TapPilotX is running…");
        showOverlay("Starting…");
        showCursor();
        if (flowJson != null) {
            worker = new Thread(() -> runFlow(flowJson), "tappilot-flow");
        } else {
            recordId = prefs.addRecord(task, "running");
            progressTotal = prefs.stepLimit(); // 0 = unlimited
            worker = new Thread(() -> runLoop(task), "tappilot");
        }
        worker.start();
        return true;
    }

    // ---------- voice mode (v2.2) ----------

    private VoiceController voice() {
        if (voice == null) {
            if (prefs == null) prefs = new Prefs(this);
            voice = new VoiceController(this, prefs, this);
        }
        return voice;
    }

    private boolean micGranted() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED;
    }

    private void turnVoiceOn() {
        prefs = new Prefs(this);
        Ui.configure(this, prefs);
        if (!micGranted()) {
            log("🎙❌ No microphone permission — turn on Voice Commands in the app and grant the permission.");
            android.widget.Toast.makeText(this,
                "Grant microphone permission first (Voice Commands)", android.widget.Toast.LENGTH_LONG).show();
            voiceOn = false;
            if (!running) stopSelf();
            return;
        }
        voiceOn = true;
        startForegroundCompat(running ? currentStatus : "🎙 Voice commands on (listen-only)…");
        voice().start();
        refreshOverlayMic();
    }

    private void turnVoiceOff() {
        voiceOn = false;
        voiceState = VoiceController.STATE_OFF;
        if (voice != null) voice.stop();
        refreshOverlayMic();
    }

    /** Toggle from the running-task overlay (already a foreground service,
     *  so no background FGS start is needed). */
    private void toggleVoiceFromOverlay() {
        if (voiceOn) {
            turnVoiceOff();
            startForegroundCompat(currentStatus.isEmpty() ? "TapPilotX is running…" : currentStatus);
        } else if (micGranted()) {
            turnVoiceOn();
        } else {
            log("🎙 Microphone permission is needed — opening the app; turn on Voice Commands and grant it.");
            Intent i = new Intent(this, MainActivity.class)
                .putExtra("request_voice", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        }
    }

    /** Foreground with microphone type while voice mode is active. */
    private void startForegroundCompat(String text) {
        currentStatus = text;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                if (voiceOn && micGranted())
                    type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                startForeground(1, buildNotification(text), type);
            } else {
                startForeground(1, buildNotification(text));
            }
        } catch (Exception e) {
            // e.g. mic type refused: fall back so the task itself still runs.
            try { startForeground(1, buildNotification(text)); } catch (Exception ignored) {}
            log("ℹ️ Could not set the foreground service type: " + e.getMessage());
        }
    }

    /** Task/flow ended: stay alive for voice mode, else stop as before. */
    /** v3.7 multi-task queue: starts the next queued task on its own,
     *  honouring dependency/condition/priority. One UI, so serial. */
    private boolean startNextQueued() {
        try {
            if (prefs == null) prefs = new Prefs(this);
            JSONObject next = Handbook.nextRunnable(this, prefs, lastTaskResult);
            if (next == null) return false;
            final long qid = next.optLong("id");
            final String instr = next.optString("instruction");
            Handbook.updateQueue(prefs, qid, "RUNNING", null);
            log("🗂 Starting the next task from the queue: " + instr);
            startForegroundCompat("Starting the queued task...");
            main.postDelayed(() -> {
                if (!running) { currentQueueId = qid; begin(instr, null); }
            }, 700);
            return true;
        } catch (Exception e) { return false; }
    }

    private void finishService() {
        main.post(() -> { removeOverlay(); removeDialog(); removeCursor(); });
        if (hardStopped) {
            pendingVoiceTask = null;
            extraCommands.clear();
            if (voiceOn) startForegroundCompat("🎙 Voice commands on (listen-only)…");
            else stayReadyIdle(); // Shizuku stays connected, no popup remains
            return;
        }
        String next = pendingVoiceTask;
        pendingVoiceTask = null;
        if (next != null) {
            // Wake/voice replacement task: run it even if voice commands off.
            startForegroundCompat("Starting the new task…");
            main.postDelayed(() -> { if (!running) begin(next, null); }, 700);
        } else if (startNextQueued()) {
            // v3.7: the next queued task starts on its own
        } else if (voiceOn) {
            startForegroundCompat("🎙 Voice commands on (listen-only)…");
        } else {
            // v3.5: task stopped/finished — stay connected & ready (above).
            stayReadyIdle();
        }
    }

    // VoiceController.Host
    @Override public boolean isTaskRunning() { return running; }
    @Override public boolean isTaskPaused() { return paused; }
    @Override public String statusText() {
        if (!running) return voiceOn
            ? "No task is running right now."
            : "Voice commands are off.";
        return "Task running: " + currentTask + ". Step " + progressStep
            + (progressTotal > 0 ? " of " + progressTotal : "")
            + (paused ? ". It is paused right now." : ".");
    }
    @Override public void onVoiceTask(String task) {
        if (running) {
            // New spoken task replaces the current one.
            pendingVoiceTask = task;
            stopRequested = true;
            paused = false;
            log("🎙 New task received — stopping the previous one and starting this: " + task);
        } else {
            main.post(() -> begin(task, null));
        }
    }
    @Override public void pauseTask(boolean pause) {
        paused = pause;
        main.post(() -> {
            if (overlayPauseBtn != null) overlayPauseBtn.setText(paused ? "Resume" : "Pause");
            if (overlayText != null && paused) overlayText.setText("Paused");
        });
        log(pause ? "⏸ Paused by voice." : "▶️ Resumed by voice.");
    }
    @Override public void stopTask() { stopAllNow("voice"); }

    /** v3.11 "stop all" — deterministic, offline/online, no LLM.
     *  The running task + queue + pending scheduled tasks + overlay panel/orb +
     *  dialog + mouse cursor all disappear at once; no popup stays on screen.
     *  The Shizuku/accessibility connection stays (service idle and ready), so
     *  the next command needs no permission again. */
    public void stopAllNow(String source) {
        taskGeneration++;           // stale worker invalid
        hardStopped = true;
        stopRequested = true;
        paused = false;
        extraInterrupt = false; // v3.31: stop-all clears a pending voice interrupt
        pendingVoiceTask = null;
        extraCommands.clear();
        currentQueueId = -1;
        try {
            if (prefs == null) prefs = new Prefs(this);
            Handbook.clearQueue(prefs);
            cancelAllSchedules();
        } catch (Exception ignored) {}
        if (voice != null) { try { voice.clearPending(); } catch (Exception ignored) {} }
        Thread w = worker;
        if (w != null) w.interrupt(); // break it out of the LLM f.get()/sleep
        running = false;
        // Remove overlay/dialog/cursor at once — do not wait for the worker.
        main.post(() -> { removeOverlay(); removeDialog(); removeCursor(); });
        removeOverlay(); removeDialog(); removeCursor();
        log("⏹ Stop all (" + source + ") — task, queue, scheduled tasks and overlay all stopped.");
        if (voiceOn) startForegroundCompat("🎙 Voice commands on (listen-only)…");
        else stayReadyIdle();
    }

    /** Cancel all pending scheduled tasks: remove the alarm + approve
     *  notification and disable the entry (it stays in the list and can be turned on again). */
    private void cancelAllSchedules() {
        if (prefs == null) prefs = new Prefs(this);
        org.json.JSONArray a = prefs.schedules();
        for (int i = 0; i < a.length(); i++) {
            org.json.JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            ScheduleReceiver.cancel(this, o.optLong("id"));
            try { o.put("enabled", false); } catch (Exception ignored) {}
        }
        prefs.saveSchedules(a);
    }

    /** Deterministic matcher that recognises "stop all" from chat/voice/wake. */
    public static boolean isStopAllCommand(String text) {
        if (text == null) return false;
        String w = text.trim().toLowerCase(java.util.Locale.US)
            .replaceAll("[!.।,]+$", "").trim();
        switch (w) {
            case "stop": case "stop all": case "all stop": case "stop koro":
            case "sob stop": case "shob stop": case "sob bondho":
            case "shob bondho": case "sob bondho koro": case "shob bondho koro":
            case "bondho": case "bondho koro": case "thamiye dao":
            case "sob thamiye dao": case "stop everything":
            case "সব বন্ধ": case "সব বন্ধ করো": case "বন্ধ করো":
            case "বন্ধ": case "স্টপ": case "সব থামিয়ে দাও":
                return true;
            default: return false;
        }
    }

    /** Stop-all from anywhere: on the instance if the service is running,
     *  otherwise clear the persisted queue/scheduled tasks (no overlay without the service). */
    public static void stopAll(Context c) {
        AgentService inst = instance;
        if (inst != null) { inst.stopAllNow("chat"); return; }
        try {
            Prefs p = new Prefs(c);
            Handbook.clearQueue(p);
            org.json.JSONArray a = p.schedules();
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                ScheduleReceiver.cancel(c, o.optLong("id"));
                try { o.put("enabled", false); } catch (Exception ignored) {}
            }
            p.saveSchedules(a);
        } catch (Exception ignored) {}
        running = false;
    }
    @Override public void onVoiceFatal(String message) {
        // Recognizer/permission dead, or user said "voice off".
        turnVoiceOff();
        if (!running) stopSelf();
        else startForegroundCompat(currentStatus.isEmpty() ? "TapPilotX is running…" : currentStatus);
    }
    // log(String) below satisfies Host.log.

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        stopRequested = true;
        running = false;
        voiceOn = false;
        voiceState = VoiceController.STATE_OFF;
        if (voice != null) voice.stop();
        removeOverlay();
        removeDialog();
        removeCursor();
        super.onDestroy();
    }

    private void runLoop(String task) {
        final int gen = taskGeneration;
        List<String> history = new ArrayList<>();
        Set<String> approvedBanking = new HashSet<>();
        // Loop / failed-action safety (v2.2)
        java.util.Map<String, Integer> failedTargets = new java.util.HashMap<>();
        String lastFailedSig = "";
        int lastFailedScreenHash = 0;
        // v3.6 loop-escape + deterministic ad/store handling state
        java.util.Map<String, Integer> sigCounts = new java.util.HashMap<>();
        Set<String> bannedSigs = new HashSet<>();
        int escapeStage = 0;
        int sameScreenSteps = 0;
        int lastScreenHash = 0;
        // v3.27 repeat loop guard, v3.28 audit fix: COPY-like actions
        // stay screen-independent (copy menus/toasts change the screen,
        // which used to clear sigCounts and let Copy loop forever; max
        // 2 EXECUTED copy taps in the whole task). Other actions are
        // keyed on action+target+index/coords+screen, so legitimate
        // repeats on a changed screen (scrolling, Next, different
        // same-label elements, different coordinate taps) are NOT
        // banned as loops. Scroll/swipe/ime/key repeats keep their
        // existing streak + same-screen loop-escape guards.
        java.util.Deque<String> recentActionKeys = new java.util.ArrayDeque<>();
        Set<String> repeatBanned = new HashSet<>();
        int copyActionCount = 0; // executed copy taps only (v3.28)
        boolean copyVerified = false;
        String clipboardBaseline = null; // clipboard before first copy
        boolean clipboardBaselineSet = false;
        priorityExtra = "";
        int youtubeFeedScrolls = 0;
        int scrollDownStreak = 0; // v3.7: across changing screens too
        Set<Integer> feedAdHashes = new HashSet<>();
        Set<Integer> psAutoHashes = new HashSet<>();
        String psInstallKey = ""; int psInstallAttempts = 0; // v3.30
        String ytSkipKey = ""; int ytSkipAttempts = 0; // v3.32 audit
        String psInstallExhaustedKey = ""; // v3.31: card whose fast path gave up
        int stepLimit = prefs.stepLimit(); // 0 = unlimited
        progressTotal = stepLimit;
        log("▶ Task: " + task + (stepLimit > 0 ? " (step limit " + stepLimit + ")" : " (unlimited steps)"));
        try {
            PhoneAccessService access = PhoneAccessService.instance;
            if (access == null) { log("❌ The accessibility service is not on. Turn it on in Setup."); return; }
            if (!prefs.hasKey()) { log("❌ No API key is set. Add a Gemini key in Settings."); return; }
            LlmClient llm = new LlmClient(prefs);
            llm.setLogger(this::log);
            llm.setPreferredModel(Agents.modelFor(task, false));
            log("🤖 " + Agents.roleFor(task, false) + " lead · reasoning "
                + Agents.reasoningLevel(task, false) + " · model "
                + Agents.modelFor(task, false));
            Agents.timeline(prefs, "▶ Task started: " + task);
            Agents.audit(prefs, "Task started: " + task);
            String apps = cachedApps;
            if (apps == null) {
                try { apps = access.launchableApps(60); } catch (Exception ignored) { apps = ""; }
                cachedApps = apps;
            }

            // v2.6 plan-first: short plan + end-state check, shown in the
            // overlay checklist before acting. Degrades gracefully.
            String[] planAndCheck = planTask(llm, task);
            String planText = planAndCheck[0], doneCheck = planAndCheck[1];
            if (!planText.isEmpty()) {
                log("🗂 Plan:\n" + planText
                    + (doneCheck.isEmpty() ? "" : "\n✔ Done check: " + doneCheck));
                for (String line : planText.split("\n"))
                    if (!line.trim().isEmpty()) recordStep("🗂 " + line.trim(), "pending");
                currentPlanText = planText; currentHistory = history;
                history.add("PLAN (follow it, adapt if screen differs): " + planText.replace('\n', ';')
                    + (doneCheck.isEmpty() ? "" : " | DONE WHEN: " + doneCheck));
            }
            // v3.37 structured task ledger: subgoal states + evidence,
            // so completed work is never repeated (Walid: agent forgot
            // Accessibility player was already ON and re-entered it).
            TaskLedger ledger = TaskLedger.fromTask(task);
            currentLedger = ledger;
            log("🧾 " + ledger.statusLine());
            int consecutiveFails = 0;
            int lastVisionStep = -10;
            String lastVisionPkg = "";
            int verifyAttempts = 0;
            // v3.35 completion-loop gate state.
            int completionPopupCooldownUntilStep = 0;
            int checkingStreak = 0;
            boolean completionSuspected = false;
            String completionSuspectWhy = "";
            String lastJudgeMissingKey = "";
            int sameJudgeMissingCount = 0;
            // v3.36: unnamed-element taps keyed independently of shifting
            // indices/screen hash (Downloads rows kept resetting guards).
            java.util.Map<String, Integer> unnamedTapCounts = new java.util.HashMap<>();
            lastJudgeConfidence = -1; // no stale % from a previous task

            for (int step = 1; stepLimit == 0 || step <= stepLimit; step++) {
                if (!waitWhilePaused()) { log("⏹ Stopped."); return; }
                progressStep = step;
                if (stopRequested) { log("⏹ Stopped."); return; }
                // v3.28: a pending orb extra command outranks the
                // deterministic fast paths / judge below — skip them
                // this step so the extra command is drained into the
                // prompt and done FIRST, then the main task resumes.
                boolean extraPending = extraInterrupt || !extraCommands.isEmpty();
                long stepT0 = System.currentTimeMillis();
                long treeT0 = stepT0;
                String screen = access.snapshot();
                long treeMs = System.currentTimeMillis() - treeT0;
                boolean judgedThisStep = false;
                String fg = access.foregroundPackage();

                // v3.6 YouTube ad TYPES (no LLM call burned):
                //  - PRE-ROLL player ad: Skip button -> auto-tap; countdown
                //    -> wait. ONLY this type is ever waited on.
                //  - FEED/SEARCH Sponsored card: NOT a video ad, NO Skip
                //    exists — scroll_down past it to the real results.
                //    (v3.4 waited in front of feed ads: the stuck bug.)
                if (isYouTube(fg) && !extraPending) {
                    String adState = youtubeAdState(access);
                    if ("skip".equals(adState)) {
                        PhoneAccessService.Element skip = findSkipAd(access);
                        log("⏭ YouTube pre-roll ad — clicking Skip ad with the pointer.");
                        setDotHighlight(skip.bounds);
                        moveCursorTo(skip.bounds.centerX(), skip.bounds.centerY(),
                            "Skip ad", true);
                        cursorClickRipple(skip.bounds);
                        // v3.32 audit: node first, but if the same Skip
                        // button survives 2 node clicks (accepted, no-op),
                        // force a real gesture tap — never loop on Skip.
                        String skipKey = skip.bounds.centerX() + "," + skip.bounds.centerY();
                        if (!skipKey.equals(ytSkipKey)) { ytSkipKey = skipKey; ytSkipAttempts = 0; }
                        ytSkipAttempts++;
                        setOverlayVisible(false);
                        try { access.clickIndexDetailed(skip.index, ytSkipAttempts > 2 && !accessibilityOnly(task), accessibilityOnly(task)); }
                        finally { setOverlayVisible(true); }
                        history.add("Step " + step + ": there was a YouTube PRE-ROLL ad — Skip ad "
                            + "was auto-clicked. Now verify the real video is playing; "
                            + "if not, tap the video from the results.");
                        youtubeAdWaits = 0;
                        sleep(700);
                        continue;
                    }
                    if ("preroll".equals(adState) && youtubeAdWaits < 8) {
                        youtubeAdWaits++;
                        log("📺 A YouTube pre-roll ad is playing — waiting for Skip to appear ("
                            + youtubeAdWaits + ")…");
                        updateOverlay("📺 Pre-roll ad, waiting for Skip…");
                        sleep(3500);
                        continue;
                    }
                    if ("feed".equals(adState) && youtubeFeedScrolls < 4
                            && !feedAdHashes.contains(screen.hashCode())
                            && youtubeFeedLike(access) && !youtubePlaying(access)) {
                        feedAdHashes.add(screen.hashCode());
                        youtubeFeedScrolls++;
                        log("📜 YouTube feed Sponsored card — this is not a skippable ad, "
                            + "scrolling past it (" + youtubeFeedScrolls + ").");
                        updateOverlay("📜 Scrolling past the Sponsored card…");
                        cursorWheelScroll("down");
                        setOverlayVisible(false);
                        try { access.scrollContent("down", 1f, accessibilityOnly(task)); }
                        finally { setOverlayVisible(true); }
                        history.add("Step " + step + ": there was a YouTube FEED Sponsored card "
                            + "(NOT a skippable ad) — scrolled past it with scroll_down. Now "
                            + "tap the matching real video title/thumbnail; do not wait "
                            + "in front of the ad.");
                        youtubeAdWaits = 0;
                        sleep(650);
                        continue;
                    }
                    if (!"preroll".equals(adState)) youtubeAdWaits = 0;
                } else youtubeAdWaits = 0;

                // v3.30 Walid rule, every step/screen BEFORE any LLM or
                // scroll: verify exact app ANYWHERE visible. Found ->
                // Install/open directly, never scroll past it. Not found
                // -> LLM may scroll down/up/right/left as needed; next
                // screen is re-verified here before another scroll.
                if (isPlayStore(fg) && isInstallTask(task) && !extraPending) {
                    List<String> psWords = requestedNameWords(task);
                    PhoneAccessService.Element exact = psWords.isEmpty() ? null
                        : playStoreExactTitle(access, psWords);
                    if (exact != null) {
                        PhoneAccessService.Element install =
                            playStoreInstallNear(access, exact);
                        if (install != null) {
                            String key = exact.label() + "@" + install.bounds.centerX()
                                + "," + install.bounds.centerY();
                            if (!key.equals(psInstallKey)) {
                                psInstallKey = key; psInstallAttempts = 0;
                            }
                            if (psInstallAttempts >= 3) {
                                // v3.31: do NOT loop here forever — fall
                                // through to deterministicComplete / judge /
                                // LLM on this same card. Keyed like
                                // psInstallKey, so a new task/app/card gets
                                // a fresh fast path.
                                if (!key.equals(psInstallExhaustedKey)) {
                                    psInstallExhaustedKey = key;
                                    log("🎯 Play Store: Install still visible after 3 verified taps "
                                        + "— handing this card to vision/judge instead of looping.");
                                    history.add("Step " + step + ": Play Store exact app + Install "
                                        + "still visible after 3 verified taps — do NOT scroll past it; "
                                        + "use vision/judge on this same card.");
                                }
                            } else {
                            psInstallAttempts++;
                            log("🎯 Play Store: exact app \"" + clip(exact.label())
                                + "\" + Install button visible — clicking Install directly with the "
                                + "pointer, without scrolling.");
                            updateOverlay("🎯 Found the exact app — clicking Install…");
                            setDotHighlight(install.bounds);
                            moveCursorTo(install.bounds.centerX(),
                                install.bounds.centerY(), "Install", true);
                            cursorClickRipple(install.bounds);
                            if (extraInterrupt || !extraCommands.isEmpty()) {
                                // v3.31: extra command arrived during the
                                // cursor glide — do not tap Install; the
                                // extra command is done first next step.
                                psInstallAttempts--; // tap never happened
                                history.add("Step " + step + ": Play Store Install tap "
                                    + "NOT executed — a PRIORITY EXTRA COMMAND arrived; "
                                    + "do that first, then resume.");
                                sleep(300); continue;
                            }
                            setOverlayVisible(false);
                            String m;
                            try { m = access.clickIndexDetailed(install.index, false, accessibilityOnly(task)); } // v3.32 node first, verified below + tap retry
                            finally { setOverlayVisible(true); }
                            boolean installing = waitPlayStoreExactInstalling(access, exact, 6000);
                            String afterPs = access.snapshot();
                            if (!installing && !"failed".equals(m)
                                    && psInstallAttempts < 3 && !accessibilityOnly(task)
                                    && !extraInterrupt && extraCommands.isEmpty()) {
                                psInstallAttempts++;
                                // Short exact-centre tap retry, verify again.
                                PhoneAccessService.Element again =
                                    playStoreInstallNear(access, exact);
                                if (again != null) {
                                    setDotHighlight(again.bounds);
                                    moveCursorTo(again.bounds.centerX(),
                                        again.bounds.centerY(), "Install", true);
                                    cursorClickRipple(again.bounds);
                                    setOverlayVisible(false);
                                    try {
                                        access.tap(again.bounds.centerX(),
                                            again.bounds.centerY(), 50);
                                    } finally { setOverlayVisible(true); }
                                    installing = waitPlayStoreExactInstalling(access, exact, 6000);
                                    afterPs = access.snapshot();
                                }
                            }
                            history.add("Step " + step + ": Play Store exact app \""
                                + clip(exact.label()) + "\" was visible — clicked Install directly "
                                + "without scrolling (short pointer tap, "
                                + m + "). " + (installing
                                    ? "Installing/Open/Pending is visible — verify and say "
                                        + "done; do not tap Install again."
                                    : "Installing is not visible yet — read the screen and "
                                        + "verify; if the Install button is there, short-tap its exact centre, do not scroll."));
                            sleep(600);
                            continue;
                            }
                        } else if (psAutoHashes.contains(screen.hashCode())) {
                            // Already opened this exact screen once; let LLM/judge handle it.
                        } else {
                        psAutoHashes.add(screen.hashCode());
                        log("🎯 Play Store: exact app \"" + clip(exact.label())
                            + "\" visible — opening it directly without scrolling.");
                        updateOverlay("🎯 Opening the exact app…");
                        setDotHighlight(exact.bounds);
                        moveCursorTo(exact.bounds.centerX(), exact.bounds.centerY(),
                            exact.label(), true);
                        cursorClickRipple(exact.bounds);
                        setOverlayVisible(false);
                        try { access.clickIndexDetailed(exact.index, false, accessibilityOnly(task)); } // v3.32 node first
                        finally { setOverlayVisible(true); }
                        history.add("Step " + step + ": Play Store exact app \""
                            + clip(exact.label()) + "\" was first/visible (not sponsored) "
                            + "— opened it directly without scrolling. Now verify the title "
                            + "on the app page and tap Install; do not scroll_down.");
                        sleep(900);
                        continue;
                        }
                    }
                }

                // v3.36 Downloads/APK completion: a matching .apk already
                // sitting in Downloads (Walid screenshot: SnapTube .apk,
                // "Just now") is end-state evidence. Download-only tasks
                // auto-stop; install/ambiguous tasks ask Yes/No instead
                // of repeatedly tapping the unnamed file row.
                if (step > 1 && !extraPending) {
                    String dlEvidence = downloadsApkEvidence(task, access, fg);
                    if (dlEvidence != null && dlEvidence.startsWith("VERIFIED")) {
                        log("🎉 Complete: " + dlEvidence.substring(9).trim());
                        finishedStatus = "done";
                        updateOverlay("🎉 Complete");
                        recordStep("🎉 Complete", "done");
                        if (voiceOn && voice != null)
                            voice.speakImportant("Task complete. Download hoye geche.");
                        return;
                    }
                    if (dlEvidence != null && dlEvidence.startsWith("SUSPECT")
                            && step >= completionPopupCooldownUntilStep) {
                        int ans = askCompletionApproval(
                            dlEvidence.substring(8).trim(), 0.85);
                        if (ans > 0) {
                            log("🎉 Complete (user approved): " + dlEvidence);
                            finishedStatus = "done";
                            updateOverlay("🎉 Complete");
                            recordStep("🎉 Complete", "done");
                            return;
                        }
                        if (ans < 0) {
                            finishedStatus = "stopped";
                            log("⏹ Completion approval timed out/unavailable "
                                + "— stopped instead of tapping the Downloads "
                                + "file repeatedly (not verified complete).");
                            updateOverlay("⏹ Stopped");
                            return;
                        }
                        completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                        history.add("USER APPROVAL at step " + step
                            + ": user tapped NO — the downloaded file in "
                            + "Downloads is NOT the finished task yet. Do the "
                            + "concrete next step (e.g. open/install it if the "
                            + "task asked), do not repeatedly tap unnamed rows.");
                        continue;
                    }
                }

                // v3.25: provably done? Finish now, no extra LLM step.
                if (step > 1 && !extraPending) {
                    String doneNow = deterministicComplete(task, access, fg);
                    if (doneNow != null) {
                        log("🎉 Complete: " + doneNow);
                        finishedStatus = "done";
                        updateOverlay("🎉 Complete");
                        recordStep("🎉 Complete", "done");
                        if (voiceOn && voice != null)
                            voice.speakImportant("Task complete. " + doneNow);
                        return;
                    }
                }

                // v3.25: periodic judge — if the task already finished
                // (download done, in game, firing, song playing...) stop
                // and say complete instead of taking more actions.
                // v3.37: judge every 6 steps (was 4) and not while the
                // ledger still has pending subgoals with recent progress
                // — that extra LLM call blocked the step for seconds.
                if (step >= 6 && step % 6 == 0 && !extraPending
                        && step >= completionPopupCooldownUntilStep
                        && (ledger.allCompleted() || consecutiveFails > 0
                            || step % 12 == 0)) {
                    judgedThisStep = true;
                    String judged = judgeComplete(llm, task, doneCheck, access, screen);
                    if (judged != null && judged.startsWith("VERIFIED")) {
                        // 100%-tier proof (deterministic or judge >=0.95):
                        // auto-stop, no approval needed.
                        log("🎉 Complete: " + judged.substring(11).trim());
                        finishedStatus = "done";
                        updateOverlay("🎉 Complete");
                        recordStep("🎉 Complete", "done");
                        if (voiceOn && voice != null)
                            voice.speakImportant("Task complete.");
                        return;
                    }
                    if (judged != null && judged.startsWith("SUSPECT")) {
                        // Likely complete but NOT 100% — ask the user
                        // on screen instead of looping verify/back/scroll.
                        completionSuspected = true;
                        completionSuspectWhy = judged;
                        if (step >= completionPopupCooldownUntilStep) {
                            int ans = askCompletionApproval(judged,
                                lastJudgeConfidence);
                            if (ans > 0) {
                                log("🎉 Complete (user approved): " + judged);
                                finishedStatus = "done";
                                updateOverlay("🎉 Complete");
                                recordStep("🎉 Complete", "done");
                                return;
                            }
                            if (ans < 0) {
                                finishedStatus = "stopped";
                                log("⏹ Completion approval timed out/unavailable "
                                    + "— stopped to prevent a verify loop "
                                    + "(not marked verified complete).");
                                updateOverlay("⏹ Stopped");
                                return;
                            }
                            completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                            completionSuspected = false;
                            checkingStreak = 0;
                            history.add("USER APPROVAL at step " + step
                                + ": user tapped NO — task is NOT complete "
                                + "yet. Do the concrete missing step now; do "
                                + "NOT loop back/scroll/wait to 'check "
                                + "completion', and do not claim done again "
                                + "until real progress is made.");
                            continue;
                        }
                    } else if (judged != null) {
                        String missKey = judged.trim().toLowerCase(Locale.US);
                        if (missKey.equals(lastJudgeMissingKey))
                            sameJudgeMissingCount++;
                        else { lastJudgeMissingKey = missKey; sameJudgeMissingCount = 1; }
                        history.add("JUDGE at step " + step + ": not complete yet — "
                            + judged + ". Adapt the plan to finish exactly this. "
                            + "Do NOT repeatedly back/scroll/wait to re-check; "
                            + "do the missing concrete action.");
                    }
                }

                // v3.37 deterministic toggle fast path (no LLM call):
                // a pending toggle subgoal whose exact switch is visible
                // is completed instantly if already in the wanted state,
                // or clicked directly if not. This is the exact Walid
                // case: Accessibility player already ON must never be
                // re-entered; the agent moves to the next subgoal.
                if (!extraPending) {
                    boolean ledgerMoved = true;
                    while (ledgerMoved) {
                        ledgerMoved = false;
                        for (PhoneAccessService.Element te : access.elements()) {
                            if (!te.checkable) continue;
                            String teLabel = ledgerLabel(access, te);
                            TaskLedger.Subgoal tg =
                                ledger.pendingToggleFor(teLabel);
                            if (tg == null) continue;
                            boolean wantOn = tg.toggleOn;
                            if (te.checked == wantOn) {
                                ledger.markCompleted(tg, "\"" + clip(teLabel)
                                    + "\" switch already " + (wantOn ? "ON" : "OFF")
                                    + " (accessibility checked=" + te.checked + ")");
                                log("🧾 Ledger: subgoal done — " + clip(tg.text)
                                    + " (switch already " + (wantOn ? "ON" : "OFF")
                                    + ", no repeat). " + ledger.statusLine());
                                history.add("LEDGER: subgoal \"" + clip(tg.text)
                                    + "\" is COMPLETED (switch already "
                                    + (wantOn ? "ON" : "OFF") + "). Do NOT re-enter "
                                    + "or re-toggle it; do the next subgoal.");
                                ledgerMoved = true;
                            }
                            break;
                        }
                    }
                }

                // Banking / payment app gate (ask once per package per run).
                if (prefs.bankingAsk() && isBanking(fg) && !approvedBanking.contains(fg)) {
                    boolean ok = askOverlay("🏦 Banking/payment app",
                        "The agent is about to work in the \"" + fg + "\" app.\n"
                        + "Task: " + task + "\n\nAllow it?",
                        "Allow", "Stop");
                    if (!ok || stopRequested) { log("⏹ Not allowed into the banking app; stopped."); return; }
                    approvedBanking.add(fg);
                }

                updateOverlay("Step " + step + (stepLimit > 0 ? "/" + stepLimit : "") + " — reading the screen…");
                // v3.13 badge/element sync: re-snapshot IMMEDIATELY before
                // the screenshot and build BOTH the prompt text (screen +
                // contextHint indices below) and the red badges from this
                // one captured list — badge N is provably prompt element
                // [N], even if the screen moved since the step-start
                // snapshot the deterministic checks used.
                // v3.25: reuse the step-start snapshot (badges + prompt stay
                // in sync from this one list) instead of re-snapshotting.
                // v3.26: deterministic/judge snapshots above replaced the
                // element list while `screen` stayed step-start — refresh
                // both together so badges, indices and prompt text match.
                // v3.37 speed: reuse the step-start snapshot (one tree
                // traversal per step, not two). Only re-snapshot when
                // the judge replaced the element list this step.
                if (judgedThisStep) {
                    long rt0 = System.currentTimeMillis();
                    screen = access.snapshot();
                    treeMs += System.currentTimeMillis() - rt0;
                }
                fg = access.foregroundPackage();
                List<PhoneAccessService.Element> promptElements = access.elements();
                boolean passwordScreen = false;
                for (PhoneAccessService.Element pe : promptElements)
                    if (pe.password) { passwordScreen = true; break; }
                PhoneAccessService.Shot shot = null;
                // v3.12 LIVE SCREEN: screenshot vision EVERY step (Walid:
                // agent must SEE the live screen like a browser pointer,
                // not blindly point from text). Password screens are
                // never screenshotted. Vision failure falls back to text.
                // v3.32 HYBRID: accessibility first. Screenshot vision
                // ONLY as fallback — sparse/canvas tree (game, video
                // player, image-only UI), after a failure, or in a loop
                // escape. No more app-change / every-4th-step screenshots:
                // rich trees act from exact element nodes (faster, less
                // Gemini quota, more accurate than vision coordinates).
                // Final completion still uses the screenshot judge.
                int clickableCount = 0;
                for (PhoneAccessService.Element pe : promptElements)
                    if (pe.clickable || pe.editable) clickableCount++;
                // v3.33 ACCESSIBILITY MAXIMUM: screenshot ONLY when the
                // tree is truly sparse/canvas (game, image-only web UI:
                // <6 elements or nothing clickable), after 2+ straight
                // failures, or deep loop escape. One failure / a normal
                // YouTube/Settings screen NEVER triggers a screenshot.
                // Accessibility-only tasks never screenshot at all.
                boolean sparseTree = promptElements.size() < 6 || clickableCount == 0;
                boolean needVision = !accessibilityOnly(task)
                    && (sparseTree || consecutiveFails >= 2 || escapeStage >= 2);
                if (!passwordScreen && needVision) {
                    setOverlayVisible(false);
                    setCursorVisible(false);
                    shot = access.takeScreenshotJpeg(promptElements);
                    setCursorVisible(true);
                    setOverlayVisible(true);
                    if (shot != null) lastVisionPkg = fg;
                    if (shot != null) {
                        lastVisionStep = step;
                        log("👁 Vision fallback (" + (sparseTree
                            ? "sparse/canvas tree, accessibility cannot see it"
                            : "repeated failure/loop") + ") — screenshot + numbered marks…");
                    } else {
                        log("👁 Could not take a screenshot — trying with text elements.");
                    }
                }
                StringBuilder user = new StringBuilder();
                // v3.27: drain extra commands BEFORE building the prompt so
                // the newest one sits at the very top as highest priority.
                String extraCmd;
                while ((extraCmd = extraCommands.poll()) != null) {
                    priorityExtra = extraCmd;
                    String low0 = extraCmd.toLowerCase(Locale.US);
                    // v3.28: "copy hoye geche, porer step e jao" bans
                    // re-copy; "copy kore porer step e jao" (do copy,
                    // then next) must NOT — so porer/next step alone is
                    // no longer a done trigger, done-words are.
                    if ((low0.contains("copy") || low0.contains("link"))
                            && (low0.contains("hoye geche") || low0.contains("hoye gese")
                                || low0.contains("hoyechhe") || low0.contains("hoyeche")
                                || low0.contains("hoise") || low0.contains("hoyse")
                                || low0.contains("done") || low0.contains("sesh")
                                || low0.contains("shesh") || low0.contains("complete")
                                || low0.contains("bad dao") || low0.contains("baad dao")
                                || low0.contains("skip")))
                        copyVerified = true; // user says copy done: ban re-copy
                    else if ((low0.contains("copy") || low0.contains("link"))
                            && (low0.contains("abar") || low0.contains("again")
                                || low0.contains("koro") || low0.contains("kor ")))
                        // v3.28: user explicitly asks to copy (again) —
                        // highest priority overrides the re-copy ban, so
                        // a second distinct copy in one task is possible
                        // when he asks for it.
                        { copyVerified = false; copyActionCount = 0;
                          clipboardBaselineSet = false; }
                    history.add("PRIORITY EXTRA COMMAND (user, mid-task, do FIRST): \""
                        + clip(extraCmd) + "\"");
                    log("🎙 Extra command (priority): " + extraCmd);
                }
                if (!priorityExtra.isEmpty())
                    user.append("PRIORITY EXTRA COMMAND (small help while stuck: "
                        + "do JUST this first, then resume the existing plan; "
                        + "do not replace the main task): ")
                        .append(priorityExtra).append("\n\n");
                user.append("TASK: ").append(task).append("\n\n");
                user.append(ledger.promptBlock()).append("\n");
                if (step == 1 && !planText.isEmpty())
                    user.append("PLAN:\n").append(planText).append("\n")
                        .append(doneCheck.isEmpty() ? "" : "DONE WHEN: " + doneCheck + "\n")
                        .append("\n");
                if (!priorityExtra.isEmpty()) {
                    String lowCmd = priorityExtra.toLowerCase(Locale.US);
                    String scrollHint = "";
                    if (lowCmd.contains("scroll down") || lowCmd.contains("niche scroll")
                            || lowCmd.contains("scroll niche") || lowCmd.contains("niche jao")
                            || lowCmd.contains("nicher dike"))
                        scrollHint = " MAPPING: user wants content BELOW -> you MUST use "
                            + "action=scroll_down next (finger swipes up; do NOT pull down / refresh).";
                    else if (lowCmd.contains("scroll up") || lowCmd.contains("upore scroll")
                            || lowCmd.contains("scroll upore") || lowCmd.contains("upore jao"))
                        scrollHint = " MAPPING: user wants content ABOVE -> use action=scroll_up.";
                    else if (lowCmd.contains("scroll right") || lowCmd.contains("dane scroll")
                            || lowCmd.contains("dan dike") || lowCmd.contains("porer picture")
                            || lowCmd.contains("porer tab"))
                        scrollHint = " MAPPING: user wants content RIGHT / next -> use action=scroll_right.";
                    else if (lowCmd.contains("scroll left") || lowCmd.contains("bame scroll")
                            || lowCmd.contains("bam dike") || lowCmd.contains("ager picture")
                            || lowCmd.contains("ager tab"))
                        scrollHint = " MAPPING: user wants content LEFT / previous -> use action=scroll_left.";
                    if (!scrollHint.isEmpty())
                        user.append("EXTRA COMMAND MAPPING:" + scrollHint + "\n\n");
                }
                if (!apps.isEmpty() && step == 1)
                    user.append("Installed apps (name=package): ").append(apps).append("\n\n");
                if (step == 1) {
                    user.append(Agents.rolePrompt(task, false));
                    String memCtx = Handbook.contextFor(prefs, task);
                    if (!memCtx.isEmpty()) user.append(memCtx).append("\n");
                    String resHint = Handbook.resourceHint(this);
                    if (!resHint.isEmpty()) user.append(resHint).append("\n");
                }
                user.append("RECENT HISTORY (ledger above is the source of "
                    + "truth for what is done):\n");
                // v3.37: last 12 entries, clipped — the ledger carries
                // completed-state, so 30 verbose entries only slowed
                // every LLM call.
                java.util.List<String> histView = new ArrayList<>();
                for (int hi = Math.max(0, history.size() - 12);
                        hi < history.size(); hi++)
                    histView.add(clip(history.get(hi), 170));
                if (histView.isEmpty()) user.append("(none yet)\n");
                for (String h : histView) user.append("- ").append(h).append('\n');
                user.append("\nCURRENT SCREEN:\n").append(screen);
                String ctxHint = contextHint(task, fg, access, ledger);
                if (!ctxHint.isEmpty()) user.append("\n").append(ctxHint).append("\n");
                user.append("\nReply with ONE JSON action only.");
                priorityExtra = ""; // injected once at top; history keeps it

                JSONObject a = null;
                String prompt = user.toString();
                if (shot != null) {
                    prompt = prompt + "\n\nLIVE SCREENSHOT ATTACHED (" + shot.imgW + "x"
                        + shot.imgH + " image of a " + shot.screenW + "x" + shot.screenH
                        + " screen). RED NUMBERED BADGES = set-of-marks: badge N sits "
                        + "on element [N] in the text list. LOOK at the image, find "
                        + "the target visually, then click by that badge [index] — "
                        + "the app taps its exact bounds centre with a small mouse cursor "
                        + "pointer. Only if the target has NO badge (canvas/game/"
                        + "image-only), reply action=tap with nx,ny = exact centre "
                        + "in 0-1000 RELATIVE coordinates and target=exact label. "
                        + "Never guess an index you cannot see on the image; if the "
                        + "target is not visible, scroll/back instead of tapping.";
                }
                long llmT0 = System.currentTimeMillis();
                for (int attempt = 0; attempt < 2 && a == null; attempt++) {
                    String raw;
                    try {
                        raw = shot != null && attempt == 0
                            ? completeVisionWithTimeout(llm, prompt, shot.base64)
                            : completeWithTimeout(llm, prompt);
                    } catch (Exception e) {
                        if (shot != null && attempt == 0) {
                            log("👁 Vision failed (" + e.getMessage() + ") — trying with text.");
                            shot = null;
                            continue;
                        }
                        // v3.33 timeout recovery: one retry on the fast
                        // lite model instead of dying silently.
                        if (attempt == 0 && e.getMessage() != null
                                && e.getMessage().contains("⏱")) {
                            log("⏱️ Step reply timed out — retrying once on the fast model…");
                            llm.setPreferredModel("gemini-3.5-flash-lite");
                            shot = null;
                            continue;
                        }
                        log("❌ " + e.getMessage());
                        return;
                    }
                    if (stopRequested) { log("⏹ Stopped."); return; }
                    try {
                        JSONObject parsed = LlmClient.parseAction(raw);
                        String act = parsed.optString("action", "").trim().toLowerCase(Locale.US);
                        if (!isKnownAction(act))
                            throw new Exception("unknown action: " + act);
                        a = parsed;
                    } catch (Exception e) {
                        if (attempt == 0) {
                            log("⚠️ Step " + step + ": the LLM gave a wrong reply; asking again with a correction…");
                            prompt = user.toString() + "\n\nYour previous reply was invalid ("
                                + e.getMessage() + "). Reply with ONE valid JSON action object only, "
                                + "action must be one of click,tap,long_click,adjust,type,type_keyboard,ime_action,key_event,clear_text,swipe,scroll,scroll_down,scroll_up,scroll_left,scroll_right,back,home,"
                                + "recents,notifications,open_app,clipboard,clipboard_set,open_url,undo,wait,ask_user,confirm,done.";
                        } else {
                            log("❌ The LLM keeps giving wrong replies — task stopped. Try again.");
                            history.add("Step " + step + ": invalid reply twice");
                            return;
                        }
                    }
                }
                if (a == null) return;
                long llmMs = System.currentTimeMillis() - llmT0;
                String action = a.optString("action", "").trim().toLowerCase(Locale.US);
                // v3.1: vision taps arrive as 0-1000 relative coords; convert
                // here so image-vs-screen pixel confusion cannot misplace taps.
                if (shot != null && (action.equals("tap") || action.equals("long_click"))) {
                    double nx = a.optDouble("nx", -1), ny = a.optDouble("ny", -1);
                    if (nx >= 0 && nx <= 1000 && ny >= 0 && ny <= 1000) {
                        int px = (int) Math.round(nx / 1000.0 * (shot.screenW - 1));
                        int py = (int) Math.round(ny / 1000.0 * (shot.screenH - 1));
                        try { a.put("x", px); a.put("y", py); } catch (Exception ignored) {}
                        log("🎯 Vision target " + (int) nx + "," + (int) ny
                            + " (0-1000) -> " + px + "," + py + " px");
                    }
                }
                int index = a.optInt("index", -1);
                // v3.33/v3.34 accessibility-only enforcement: no coordinate
                // taps. Convert ONLY when the point is inside an element
                // (v3.33 fell back to the NEAREST clickable anywhere, and
                // if none existed the coordinate tap still executed).
                if (accessibilityOnly(task)
                        && (action.equals("tap")
                            || (action.equals("long_click") && index < 0))) {
                    int tx = (int) a.optDouble("x"), ty = (int) a.optDouble("y");
                    int bestIdx = -1; long bestArea = Long.MAX_VALUE;
                    for (PhoneAccessService.Element pe : promptElements) {
                        if (!(pe.clickable || pe.editable || pe.checkable)) continue;
                        if (!pe.bounds.contains(tx, ty)) continue;
                        long area = (long) pe.bounds.width() * pe.bounds.height();
                        if (area < bestArea) { bestArea = area; bestIdx = pe.index; }
                    }
                    if (bestIdx >= 0) {
                        log("♿ Accessibility-only: coordinate " + action
                            + " converted to element [" + bestIdx + "].");
                        if (action.equals("tap")) action = "click";
                        index = bestIdx;
                        try { a.put("action", action); a.put("index", bestIdx); }
                        catch (Exception ignored) {}
                    } else {
                        log("♿ Accessibility-only: coordinate " + action
                            + " blocked — no element at that point; pick an [index].");
                        history.add("Step " + step + ": BLOCKED coordinate " + action
                            + " (accessibility-only task, no screenshots/coordinate "
                            + "clicks). Choose the exact element by [index] from the "
                            + "accessibility list, scroll, or go back.");
                        action = "wait"; index = -1;
                        try { a.put("action", "wait"); } catch (Exception ignored) {}
                    }
                }
                if (accessibilityOnly(task) && action.equals("swipe")) {
                    double dx = a.optDouble("x2") - a.optDouble("x");
                    double dy = a.optDouble("y2") - a.optDouble("y");
                    String dirTxt = a.optString("text", "").toLowerCase(Locale.US);
                    String conv;
                    if (dirTxt.contains("down")) conv = "scroll_up";
                    else if (dirTxt.contains("left")) conv = "scroll_right";
                    else if (dirTxt.contains("right")) conv = "scroll_left";
                    else if (Math.abs(dx) > Math.abs(dy)) conv = dx < 0 ? "scroll_right" : "scroll_left";
                    else conv = dy > 0 ? "scroll_up" : "scroll_down";
                    log("♿ Accessibility-only: coordinate swipe converted to " + conv + " (node scroll).");
                    action = conv; index = -1;
                    try { a.put("action", conv); a.put("text", ""); } catch (Exception ignored) {}
                }
                String text = a.optString("text", "");
                String reason = a.optString("reason", "");
                String message = a.optString("message", "");
                log("Step " + step + ": " + action
                    + (index >= 0 ? " [" + index + "]" : "")
                    + (!text.isEmpty() && !"confirm".equals(action) ? " \"" + clip(text) + "\"" : "")
                    + (!reason.isEmpty() ? " — " + reason : ""));
                Agents.timeline(prefs, "Step " + step + ": " + action
                    + (reason.isEmpty() ? "" : " — " + reason));
                String stepLabel = "Step " + step + ": " + action
                    + (!reason.isEmpty() ? " — " + reason : "");
                String targetLabel0 = "";
                PhoneAccessService.Element el0 = access.elementAt(index);
                if (el0 != null) targetLabel0 = el0.label();
                recordStep(stepLabel, "running");
                lastActionSummary = actionSummary(action, text, a.optString("app", ""),
                    targetLabel0, reason);
                updateOverlay(stepLabel);
                currentStatus = stepLabel;

                // --- v3.35 checking-loop intercept: repeated
                // back/scroll/wait whose reason is only "checking if
                // complete" is the exact loop Walid reported. Second
                // one in a row -> on-screen Yes/No approval INSTEAD of
                // executing it. Yes = finish now, No = allow this one
                // action and continue (popup cooldown, no re-ask loop).
                {
                    String chkHay = (reason + " " + message).toLowerCase(Locale.US);
                    boolean checkingAction = action.equals("back")
                        || action.equals("home") || action.equals("recents")
                        || action.equals("wait") || action.startsWith("scroll");
                    // Narrow phrases only (v3.39 audit: broad
                    // "verif"/"complete"/"finish" counted two legit
                    // Backs — "player verified ON, going back" then
                    // "toggle complete, back for the song" — as a
                    // checking loop and popped Yes/No mid-task; a
                    // 10s timeout then stopped the task before the
                    // song). Checking = asking whether it is done.
                    boolean checkingReason = chkHay.contains("checking")
                        || chkHay.contains("check if")
                        || chkHay.contains("check whether")
                        || chkHay.contains("check kore")
                        || chkHay.contains("verify if")
                        || chkHay.contains("verify whether")
                        || chkHay.contains("verifying completion")
                        || chkHay.contains("verify completion")
                        || chkHay.contains("is it complete")
                        || chkHay.contains("is it done")
                        || chkHay.contains("is it finished")
                        || chkHay.contains("complete hoyeche kina")
                        || chkHay.contains("shesh hoyeche kina")
                        || chkHay.contains("sesh hoyeche kina")
                        || chkHay.contains("complete kina")
                        || chkHay.contains("shesh kina");
                    if (checkingAction && checkingReason) checkingStreak++;
                    else if (isExecutable(action) && !checkingAction)
                        checkingStreak = 0;
                    if (checkingStreak >= 2
                            && step >= completionPopupCooldownUntilStep
                            && !extraPending) {
                        completionSuspected = true;
                        completionSuspectWhy = "repeated checking ("
                            + action + ": " + clip(reason) + ")";
                        int ans = askCompletionApproval(
                            "Agent bar bar check korche kaj shesh hoyeche kina "
                            + "(" + action + "). " + clip(reason),
                            lastJudgeConfidence);
                        if (ans > 0) {
                            log("🎉 Complete (user approved, checking loop stopped).");
                            finishedStatus = "done";
                            updateOverlay("🎉 Complete");
                            recordStep("🎉 Complete", "done");
                            return;
                        }
                        if (ans < 0) {
                            finishedStatus = "stopped";
                            log("⏹ Completion approval timed out/unavailable "
                                + "— stopped to prevent a checking loop "
                                + "(not marked verified complete).");
                            updateOverlay("⏹ Stopped");
                            return;
                        }
                        completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                        completionSuspected = false;
                        checkingStreak = 0;
                        history.add("USER APPROVAL at step " + step
                            + ": user tapped NO — task is NOT complete yet. "
                            + "Continue with the concrete missing action; "
                            + "do NOT loop back/scroll/wait to 'check "
                            + "completion' again.");
                        // fall through: execute this one action
                    }
                }

                // --- v3.6 intercepts: known-wrong moves converted ---
                // YouTube FEED Sponsored card: waiting/clicking the ad is
                // always wrong — scroll past it instead.
                if (isYouTube(fg) && "feed".equals(youtubeAdState(access))
                        && (action.equals("wait")
                            || ((action.equals("click") || action.equals("tap"))
                                && targetLabel0.toLowerCase(Locale.US)
                                    .contains("sponsored")))) {
                    log("📜 No waiting/clicking on a YouTube feed ad — changed it to scroll_down.");
                    action = "scroll_down"; text = ""; index = -1;
                    history.add("Step " + step + ": CONVERTED — never wait/click on a feed Sponsored card "
                        + "(it is not a skippable ad); scroll_down past it and "
                        + "tap the real video.");
                }
                // Play Store: Install + exact title visible -> scrolling
                // away is always wrong; tap Install instead.
                if (isPlayStore(fg) && isInstallTask(task)
                        && (action.equals("scroll_down") || action.equals("scroll_up")
                            || action.equals("scroll_left") || action.equals("scroll_right")
                            || action.equals("scroll") || action.equals("wait")
                            || action.equals("swipe")
                            || ((action.equals("click") || action.equals("tap"))
                                && index >= 0))) {
                    List<String> psW = requestedNameWords(task);
                    PhoneAccessService.Element ex = psW.isEmpty() ? null
                        : playStoreExactTitle(access, psW);
                    PhoneAccessService.Element inst = ex == null ? null
                        : playStoreInstallNear(access, ex);
                    boolean convertPs = action.equals("scroll_down")
                        || action.equals("scroll_up")
                        || action.equals("scroll_left") || action.equals("scroll_right")
                        || action.equals("scroll")
                        || action.equals("wait") || action.equals("swipe")
                        || (ex != null && index == ex.index);
                    if (ex != null && convertPs) {
                        PhoneAccessService.Element target = inst != null ? inst : ex;
                        log("🎯 Play Store exact app visible anywhere — "
                            + action + " blocked, clicking "
                            + (inst != null ? "Install" : "exact app") + " instead.");
                        action = "click"; index = target.index; text = "";
                        el0 = target; targetLabel0 = target.label();
                        history.add("Step " + step + ": CONVERTED scroll/wait -> "
                            + (inst != null ? "Install" : "exact app")
                            + " click (exact app already visible; scroll only "
                            + "when exact app is NOT found, re-verify each screen).");
                    }
                }

                // --- v3.7 blind scroll streak: loop detection keyed on
                // the screen hash never fires while scrolling keeps
                // changing the screen, so "scroll, scroll, scroll..."
                // ran forever. After 3 straight scroll_downs, force a
                // vision re-analyse before any more scrolling. ---
                if (action.equals("scroll_down") || action.equals("scroll")) {
                    if (scrollDownStreak >= 3) {
                        scrollDownStreak = 0;
                        consecutiveFails = Math.max(consecutiveFails, 1);
                        log("🔁 Scrolled 3 times in a row — stopping blind scrolling "
                            + "and re-reading the accessibility elements.");
                        history.add("Step " + step + ": SCROLL STREAK — "
                            + "3 scroll_downs in a row and the target still "
                            + "has not been tapped. Stop blind scrolling; "
                            + "read the accessibility element list carefully "
                            + "— tap the target by [index] if listed, otherwise go "
                            + "back/re-search/use another strategy.");
                        recordStep(stepLabel, "failed");
                        sleep(600);
                        continue;
                    }
                    scrollDownStreak++;
                } else if (!action.equals("wait")) {
                    scrollDownStreak = 0;
                }

                // --- v3.36 unnamed-element tap guard ---
                // Downloads/file rows often expose only android.view.View
                // with no text/desc. Index + screen hash shift between
                // snapshots, so the old repeat guard reset and the agent
                // tapped the same unnamed row forever, overlay showing
                // "Tapping android.view.Vi...". Key by package + class +
                // coarse bounds instead; 3rd such tap never executes —
                // judge, then Yes/No approval, then stop/continue.
                // v3.39: an unnamed switch that is a ledger toggle
                // target is exempt — the ledger repeat guard below
                // owns its repeats. Counting it here meant the legit
                // ON tap (1) + two ledger-blocked repeats (2,3)
                // triggered judge/Yes-No instead of the ledger
                // redirect, and a No then re-opened the loop.
                if ((action.equals("click") || action.equals("tap")
                        || action.equals("long_click"))
                        && el0 != null && el0.unnamed() && !extraPending
                        && !isLedgerToggleTarget(access, el0, ledger)) {
                    String uKey = fg + "|" + action + "|" + el0.cls + "|"
                        + (el0.bounds.centerX() / 128) + ","
                        + (el0.bounds.centerY() / 128) + "|"
                        + (el0.bounds.width() / 128) + "x"
                        + (el0.bounds.height() / 128);
                    int uCount = unnamedTapCounts.merge(uKey, 1, Integer::sum);
                    if (uCount >= 3) {
                        log("🔁 Unnamed item tapped repeatedly with no progress "
                            + "— verifying instead of tapping again.");
                        String dlEvidence = downloadsApkEvidence(task, access, fg);
                        String judged = dlEvidence != null ? dlEvidence
                            : judgeComplete(llm, task, doneCheck, access);
                        if (judged != null && judged.startsWith("VERIFIED")) {
                            log("🎉 Complete: " + judged.substring(9).trim());
                            finishedStatus = "done";
                            updateOverlay("🎉 Complete");
                            recordStep("🎉 Complete", "done");
                            return;
                        }
                        if (step >= completionPopupCooldownUntilStep) {
                            int ans = askCompletionApproval(
                                judged != null && judged.startsWith("SUSPECT")
                                    ? judged.substring(8).trim()
                                    : "Agent ekta unnamed item bar bar tap korche, "
                                      + "screen e progress hocche na. Kaj ta ki "
                                      + "complete hoye geche?",
                                lastJudgeConfidence);
                            if (ans > 0) {
                                log("🎉 Complete (user approved, unnamed-tap loop stopped).");
                                finishedStatus = "done";
                                updateOverlay("🎉 Complete");
                                recordStep("🎉 Complete", "done");
                                return;
                            }
                            if (ans < 0) {
                                finishedStatus = "stopped";
                                log("⏹ Completion approval timed out/unavailable "
                                    + "— stopped to prevent an unnamed-tap loop "
                                    + "(not marked verified complete).");
                                updateOverlay("⏹ Stopped");
                                return;
                            }
                            completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                            unnamedTapCounts.put(uKey, 0);
                            history.add("USER APPROVAL at step " + step
                                + ": user tapped NO — task is NOT complete. "
                                + "Do NOT tap that unnamed item again; pick a "
                                + "named element / different concrete step.");
                            recordStep(stepLabel, "failed");
                            sleep(500);
                            continue;
                        }
                        history.add("Step " + step + ": LOOP GUARD — unnamed "
                            + "item tap blocked after repeated no-progress taps. "
                            + "Pick a named element or claim done for approval.");
                        recordStep(stepLabel, "failed");
                        sleep(500);
                        continue;
                    }
                }

                // --- v3.27 repeat loop guard, v3.28 audit fix ---
                // Copy-like: screen-independent, max 2 EXECUTED taps in
                // the whole task, 3rd never executed. Other actions:
                // same action+target+place on the SAME screen at most
                // 2x in the recent window, then judge/next step. A
                // changed screen (progress) or a different place is a
                // legitimate repeat, not a loop.
                if (extraInterrupt || !extraCommands.isEmpty()) {
                    // v3.28: extra command arrived while the LLM was
                    // thinking — do NOT execute this in-flight proposal
                    // (e.g. one more Copy tap). Next step drains it at
                    // the top of the prompt and does it FIRST.
                    log("🎙 Extra command received — pausing this step, doing that first.");
                    history.add("Step " + step + ": proposed " + action
                        + " NOT executed — a PRIORITY EXTRA COMMAND arrived "
                        + "mid-step and must be done first; then resume the task.");
                    recordStep(stepLabel, "failed");
                    sleep(300);
                    continue;
                }
                {
                    String rTarget = (targetLabel0 == null || targetLabel0.trim().isEmpty()
                            ? a.optString("target", "") : targetLabel0)
                        .trim().toLowerCase(Locale.US);
                    boolean copyLike = isCopyLike(action, rTarget, reason, text);
                    int rX = el0 != null ? el0.bounds.centerX() : (int) a.optDouble("x");
                    int rY = el0 != null ? el0.bounds.centerY() : (int) a.optDouble("y");
                    String rKey = action + "|" + rTarget + "|" + index
                        + "|" + (rX / 48) + "," + (rY / 48) + "|"
                        + (text == null ? "" : text.trim().toLowerCase(Locale.US))
                        + "|" + a.optString("app", "").toLowerCase(Locale.US)
                        + (copyLike ? "|copy" : "|" + screen.hashCode());
                    boolean repeatable = action.startsWith("scroll")
                        || action.equals("swipe") || action.equals("ime_action")
                        || action.equals("key_event");
                    boolean executable = isExecutable(action) && !repeatable
                        && !action.equals("wait") && !action.equals("done")
                        && !action.equals("ask_user") && !action.equals("confirm");
                    if (executable && copyLike && copyVerified) {
                        log("🔁 Copy already verified/user-confirmed — re-copy blocked, next step.");
                        history.add("Step " + step + ": LOOP GUARD — copy is already "
                            + "DONE (verified clipboard or user said so). Do NOT copy "
                            + "again; move to the NEXT step of the task now.");
                        recordStep(stepLabel, "failed");
                        sleep(400);
                        continue;
                    }
                    if (executable && copyLike && !clipboardBaselineSet) {
                        clipboardBaseline = clipboardText();
                        clipboardBaselineSet = true;
                    }
                    if (executable) {
                        int inWindow = 0;
                        for (String k : recentActionKeys) if (k.equals(rKey)) inWindow++;
                        boolean alreadyBanned = repeatBanned.contains(rKey);
                        boolean overLimit = alreadyBanned
                            || inWindow >= 2 || (copyLike && copyActionCount >= 2);
                        if (overLimit) {
                            repeatBanned.add(rKey);
                            log("🔁 Loop guard: \"" + action + "\" on \""
                                + clip(rTarget) + "\" already done 2x — "
                                + "not repeating; verifying + next step.");
                            String clipNow = clipboardText();
                            // v3.28: a non-empty clipboard alone proves
                            // nothing (stale content) — it must have
                            // CHANGED since before the first copy tap.
                            if (copyLike && clipNow != null && !clipNow.trim().isEmpty()
                                    && !clipNow.equals(clipboardBaseline)) {
                                copyVerified = true;
                                history.add("Step " + step + ": LOOP GUARD — copy "
                                    + "VERIFIED, the clipboard changed after the copy "
                                    + "tap and holds the copied text/link. Copying is "
                                    + "DONE; never tap Copy again, go to the NEXT step.");
                            } else {
                                String judged = alreadyBanned
                                    ? "already banned (judge skipped)"
                                    : judgeComplete(llm, task, doneCheck, access);
                                if (!alreadyBanned && judged != null
                                        && judged.startsWith("VERIFIED")) {
                                    log("🎉 Complete: " + judged.substring(11).trim());
                                    finishedStatus = "done";
                                    updateOverlay("🎉 Complete");
                                    recordStep("🎉 Complete", "done");
                                    return;
                                }
                                if (!alreadyBanned && judged != null
                                        && judged.startsWith("SUSPECT")
                                        && step >= completionPopupCooldownUntilStep) {
                                    int ans = askCompletionApproval(judged,
                                        lastJudgeConfidence);
                                    if (ans > 0) {
                                        log("🎉 Complete (user approved): " + judged);
                                        finishedStatus = "done";
                                        updateOverlay("🎉 Complete");
                                        recordStep("🎉 Complete", "done");
                                        return;
                                    }
                                    if (ans < 0) {
                                        finishedStatus = "stopped";
                                        log("⏹ Completion approval timed out/"
                                            + "unavailable — stopped to prevent "
                                            + "a loop (not verified complete).");
                                        updateOverlay("⏹ Stopped");
                                        return;
                                    }
                                    completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                                    completionSuspected = false;
                                    checkingStreak = 0;
                                }
                                history.add("Step " + step + ": LOOP GUARD — \""
                                    + action + "\" on \"" + clip(rTarget)
                                    + "\" was already executed 2 times and is now "
                                    + "BANNED. Judge: " + (judged == null ? "unavailable" : judged)
                                    + ". Do the NEXT different step / different "
                                    + "strategy; never repeat this action.");
                            }
                            recordStep(stepLabel, "failed");
                            consecutiveFails = Math.max(consecutiveFails, 1);
                            sleep(500);
                            continue;
                        }
                        recentActionKeys.addLast(rKey);
                        while (recentActionKeys.size() > 8) recentActionKeys.pollFirst();
                        // copyActionCount increments only after a copy
                        // tap actually executes (below), so proposals
                        // blocked by confirm/pre-tap checks do not burn
                        // the 2-copy budget.
                    }
                }

                // --- v3.6 loop detection + ESCAPE (no 5x-then-ask) ---
                // Same action+screen 3x, a banned repeat, or the screen
                // unchanged for 4 steps -> ban it and rotate strategy:
                // context scroll -> back -> vision coords -> opposite
                // scroll/re-search -> only then ask the user.
                if (screen.hashCode() == lastScreenHash) sameScreenSteps++;
                else { sameScreenSteps = 0; sigCounts.clear(); }
                lastScreenHash = screen.hashCode();
                String signature = action + "|" + index + "|" + text + "|"
                    + a.optString("app", "") + "|" + (int) a.optDouble("x") + ","
                    + (int) a.optDouble("y") + "|" + screen.hashCode();
                boolean genericAction = action.startsWith("scroll")
                    || action.equals("wait") || action.equals("swipe");
                String loopKey = genericAction
                    ? action + "|" + screen.hashCode() : signature;
                int loopCount = sigCounts.merge(loopKey, 1, Integer::sum);
                boolean looped = !action.equals("done") && !action.equals("ask_user")
                    && !action.equals("confirm")
                    && (bannedSigs.contains(loopKey) || bannedSigs.contains(signature)
                        || loopCount >= 3
                        || (sameScreenSteps >= 4 && !action.equals("wait")));
                if (looped) {
                    bannedSigs.add(loopKey);
                    bannedSigs.add(signature);
                    // v3.35: if completion is suspected, ask the user
                    // BEFORE the scroll/back escape dance — that dance
                    // is exactly the loop Walid saw after the work was
                    // already done.
                    if ((completionSuspected || checkingStreak >= 1
                            || sameJudgeMissingCount >= 2)
                            && step >= completionPopupCooldownUntilStep
                            && !extraPending) {
                        int ans = askCompletionApproval(
                            "Kaj ta mone hocche complete, kintu agent loop e "
                            + "atke jacche (" + action + "). "
                            + completionSuspectWhy,
                            lastJudgeConfidence);
                        if (ans > 0) {
                            log("🎉 Complete (user approved, loop stopped).");
                            finishedStatus = "done";
                            updateOverlay("🎉 Complete");
                            recordStep("🎉 Complete", "done");
                            return;
                        }
                        if (ans < 0) {
                            finishedStatus = "stopped";
                            log("⏹ Completion approval timed out/unavailable "
                                + "— stopped to prevent a loop "
                                + "(not marked verified complete).");
                            updateOverlay("⏹ Stopped");
                            return;
                        }
                        completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                        completionSuspected = false;
                        checkingStreak = 0;
                        history.add("USER APPROVAL at step " + step
                            + ": user tapped NO — task is NOT complete yet; "
                            + "continue with a different concrete action.");
                    }
                    String alt;
                    int stage = escapeStage++;
                    log("🔁 Stuck in a loop (" + action + ") — changing strategy, "
                        + "escape stage " + (stage + 1) + ".");
                    if (stage == 0) {
                        String dir = isYouTube(fg) ? "down"
                            : action.equals("scroll_down") ? "up" : "down";
                        cursorWheelScroll(dir);
                        setOverlayVisible(false);
                        boolean ok;
                        try { ok = access.scrollContent(dir, 1f, accessibilityOnly(task)); }
                        finally { setOverlayVisible(true); }
                        alt = "scroll " + dir + " (context/opposite direction)"
                            + (ok ? "" : " — scroll failed, next stage goes back");
                    } else if (stage == 1) {
                        boolean ok = access.global(
                            AccessibilityService.GLOBAL_ACTION_BACK);
                        alt = "went BACK and re-read the screen" + (ok ? "" : " (back failed)");
                    } else if (stage == 2) {
                        consecutiveFails = Math.max(consecutiveFails, 2);
                        lastVisionStep = -10;
                        alt = accessibilityOnly(task)
                            ? "re-read the accessibility elements and click a DIFFERENT exact [index] (accessibility-only: no screenshot, no coordinate tap)"
                            : "find the exact target centre with screenshot VISION and "
                            + "coordinate-tap it (nx,ny) — repeating the previous action is banned";
                    } else if (stage == 3) {
                        cursorWheelScroll("up");
                        setOverlayVisible(false);
                        try { access.scrollContent("up", 1f, accessibilityOnly(task)); }
                        finally { setOverlayVisible(true); }
                        alt = "scroll UP back to the top and re-search/re-analyse — "
                            + "if the target is visible, tap it directly without scrolling";
                    } else {
                        boolean cont = askOverlay("🔁 Stuck in a loop",
                            "The agent has tried many ways and is still stuck in the same place ("
                            + action + ").\nTap Continue to reset the counter and "
                            + "try again from scratch. Otherwise tap Stop.",
                            "Continue", "Stop");
                        if (!cont || stopRequested) {
                            finishedStatus = "stopped";
                            log("⏹ Stopped because of the loop.");
                            return;
                        }
                        escapeStage = 0;
                        sigCounts.clear();
                        bannedSigs.clear();
                        sameScreenSteps = 0;
                        alt = "the user tapped Continue — counter reset, new strategy";
                    }
                    history.add("Step " + step + ": LOOP ESCAPE — \"" + action
                        + "\" is BANNED on this screen (do not repeat it). Strategy change: "
                        + alt + ". Next step, use a different element/coordinate tap/back/"
                        + "re-search; if the target is visible, tap it without scrolling.");
                    recordStep(stepLabel, "failed");
                    sleep(800);
                    continue;
                }

                // --- never repeat an identical FAILED action on this
                //     screen: context alternative, not blind scroll_down ---
                String failSig = action + "|" + index + "|" + targetLabel0 + "|"
                    + (int) a.optDouble("x") + "," + (int) a.optDouble("y");
                if (failSig.equals(lastFailedSig)
                        && screen.hashCode() == lastFailedScreenHash
                        && isExecutable(action)) {
                    int fails = failedTargets.getOrDefault(failSig, 1);
                    bannedSigs.add(signature);
                    log("🚫 The same failed action was about to be retried — blocked; changing strategy.");
                    String alt;
                    if (isDownloadish(targetLabel0 + " " + reason)
                            && !isPlayStore(fg)) {
                        alt = checkDownloadNotifications(access);
                    } else if (isYouTube(fg)
                            && "feed".equals(youtubeAdState(access))) {
                        cursorWheelScroll("down");
                        setOverlayVisible(false);
                        try { access.scrollContent("down", 1f, accessibilityOnly(task)); }
                        finally { setOverlayVisible(true); }
                        alt = "scrolled past the feed Sponsored card";
                    } else if (action.startsWith("scroll")) {
                        boolean ok = access.global(
                            AccessibilityService.GLOBAL_ACTION_BACK);
                        alt = "went BACK instead of repeating the scroll" + (ok ? "" : " (failed)");
                    } else {
                        consecutiveFails = Math.max(consecutiveFails, 1);
                        alt = "pick a DIFFERENT element by [index] from the "
                            + "accessibility list (parent row / same label elsewhere); "
                            + "do not click this element again";
                    }
                    history.add("Step " + step + ": BLOCKED repeat of FAILED " + action
                        + " on \"" + clip(targetLabel0) + "\" (failures=" + fails + "); "
                        + "strategy change: " + alt
                        + ". The next step MUST differ: coordinate tap, another element, back "
                        + "or re-search.");
                    recordStep(stepLabel, "failed");
                    if (voiceOn && voice != null)
                        voice.speakImportant("The click did not work and the screen did not change. Trying another way.");
                    sleep(800);
                    continue;
                }

                // Hard secret rule: never type into password fields / secret tasks.
                boolean secretTask = SECRET.matcher(task).find()
                    || SECRET.matcher(text).find() && "type".equals(action);
                if (("type".equals(action) || "type_keyboard".equals(action))
                        && (access.isPasswordTarget(index) || secretTask)) {
                    boolean cont = askOverlay("🔐 Password / OTP / PIN",
                        "I will not type this — for safety, type it yourself.\n"
                        + "When you are done, tap Continue and the agent will look at the screen and carry on.",
                        "Continue", "Stop");
                    history.add("Step " + step + ": paused for user to enter secret manually");
                    if (!cont || stopRequested) { log("⏹ Stopped."); return; }
                    sleep(600);
                    continue;
                }

                // Confirmation gate (v2.2 policy): important only by default.
                boolean needsConfirm = false;
                String confirmDesc = "";
                String confirmHay = reason + " " + message + " " + targetLabel0 + " "
                    + ("type".equals(action) ? "" : text) + " " + a.optString("app", "");
                if ("confirm".equals(action)) {
                    confirmDesc = !message.isEmpty() ? message : reason;
                    // The pending real action rides in text (e.g. "click") per prompt.
                    String pending = text.trim().toLowerCase(Locale.US);
                    if (!isExecutable(pending)) pending = "click";
                    a.put("_pending", pending);
                    needsConfirm = confirmNeededFor(confirmHay);
                    if (!needsConfirm)
                        log("ℹ️ Small action — proceeding without approval: " + clip(confirmDesc));
                } else if (isExecutable(action)) {
                    if (confirmNeededFor(confirmHay)) {
                        needsConfirm = true;
                        confirmDesc = describe(action, index, text, targetLabel0, a);
                    }
                }
                if (needsConfirm) {
                    boolean ok = askOverlay("⚠️ Please confirm", confirmDesc
                        + "\n\nTask: " + task, "Approve", "Reject");
                    if (!ok) {
                        log("🚫 You rejected it — telling the agent.");
                        history.add("Step " + step + ": user REJECTED: " + confirmDesc
                            + " — do not retry this; ask_user or choose a safer path");
                        if (stopRequested) return;
                        sleep(600);
                        continue;
                    }
                    log("✅ Approved.");
                    if ("confirm".equals(action)) action = a.optString("_pending", "click");
                } else if ("confirm".equals(action)) {
                    action = a.optString("_pending", "click"); // no approval needed
                }

                // v3.0 pre-tap verification: analyse, wait for UI to settle,
                // re-read, confirm target identity — no hasty/random taps.
                if (action.equals("click") || action.equals("tap")
                        || action.equals("long_click")) {
                    String wantTarget = a.optString("target", "").trim();
                    updateOverlay("🔎 Analysing the screen and checking the target…");
                    String stable = access.waitForStableScreen(600);
                    if (index >= 0) {
                        int cx0 = el0 == null ? 0 : el0.bounds.centerX();
                        int cy0 = el0 == null ? 0 : el0.bounds.centerY();
                        String label0 = targetLabel0;
                        int freshIdx = access.findMatchingIndex(label0, cx0, cy0);
                        if (freshIdx < 0) {
                            log("🚫 Target \"" + clip(label0) + "\" is no longer on screen — re-analysing instead of tapping.");
                            history.add("Step " + step + ": PRE-TAP BLOCKED — target \""
                                + clip(label0) + "\" no longer on screen after settle; "
                                + "re-analyse the new screen, do not tap blindly");
                            recordStep(stepLabel, "failed");
                            consecutiveFails++;
                            sleep(500);
                            continue;
                        }
                        index = freshIdx;
                        el0 = access.elementAt(index);
                        if (el0 != null) targetLabel0 = el0.label();
                    }
                    // v3.39: compare against the ROW label too. An
                    // unnamed switch's label() is its raw class
                    // (androidx...SwitchCompat) while the prompt
                    // tells the model target = "exact visible label"
                    // ("Accessibility player") — the old check
                    // blocked every such tap, burned consecutive
                    // fails and triggered screenshot vision on a
                    // rich YouTube screen.
                    String rowLab = el0 == null ? targetLabel0
                        : ledgerLabel(access, el0);
                    boolean targetOk = wantTarget.isEmpty()
                        || labelContainsEither(targetLabel0, wantTarget)
                        || labelContainsEither(rowLab, wantTarget);
                    if (!targetOk && el0 != null)
                        for (String cand : rowCandidateLabels(access, el0))
                            if (labelContainsEither(cand, wantTarget)) {
                                targetOk = true; break;
                            }
                    if (!wantTarget.isEmpty() && index >= 0 && !targetOk) {
                        log("🚫 Target mismatch: wanted \"" + clip(wantTarget)
                            + "\" but the element is \"" + clip(rowLab) + "\" — tap blocked.");
                        history.add("Step " + step + ": PRE-TAP BLOCKED — target mismatch: "
                            + "wanted \"" + clip(wantTarget) + "\" but element [" + index
                            + "] is \"" + clip(rowLab) + "\". Re-analyse and pick "
                            + "the correct element; never tap a mismatched element");
                        recordStep(stepLabel, "failed");
                        consecutiveFails++;
                        sleep(500);
                        continue;
                    }
                    screen = stable;
                    fg = access.foregroundPackage();
                }

                // v3.4/v3.6 Play Store guard: never install/open a sponsored
                // or name-mismatched app. Scroll ONLY if the exact title is
                // not visible — never scroll past a visible exact match.
                String psBlock = playStoreGuard(task, fg, action, targetLabel0, access);
                if (psBlock != null) {
                    log("🛑 Play Store verify: " + psBlock);
                    List<String> psW2 = requestedNameWords(task);
                    boolean exactVisible = !psW2.isEmpty()
                        && playStoreExactTitle(access, psW2) != null;
                    history.add("Step " + step + ": BLOCKED by Play Store verification — "
                        + psBlock + (exactVisible
                            ? " The exact title IS VISIBLE — do NOT scroll; open the exact "
                                + "result, verify the title, then Install."
                            : " Read every result name, ignore SPONSORED-AD items, "
                                + "scroll_down until the EXACT requested app title is "
                                + "visible, open it, verify the page title, only then Install."));
                    recordStep(stepLabel, "failed");
                    consecutiveFails++;
                    if (!exactVisible) {
                        cursorWheelScroll("down");
                        setOverlayVisible(false);
                        try { access.scrollContent("down", 1f, accessibilityOnly(task)); }
                        finally { setOverlayVisible(true); }
                    }
                    sleep(900);
                    continue;
                }

                // v3.7 confidence gate: low-confidence tap block + vision recheck
                double conf = a.optDouble("confidence", 0.9);
                if (conf < 0.45 && (action.equals("click") || action.equals("tap")
                        || action.equals("long_click"))) {
                    log("🤔 Low confidence (" + conf + ") - guess-tap blocked, "
                        + "re-analysing with vision.");
                    history.add("Step " + step + ": LOW-CONFIDENCE tap BLOCKED "
                        + "(confidence " + conf + "). Re-read the accessibility elements and confirm the exact "
                        + "target [index] before tapping; if you cannot, use ask_user.");
                    consecutiveFails = Math.max(consecutiveFails, 1);
                    lastVisionStep = -10;
                    recordStep(stepLabel, "failed");
                    sleep(400);
                    continue;
                }

                // v3.37 deterministic repeat guard: never execute a
                // click that repeats a COMPLETED ledger subgoal (unless
                // live evidence contradicts it or user said No recently
                // — handled inside the ledger). Redirect to next subgoal.
                // v3.39: coordinate taps (index=-1, the fallback the
                // prompt/history push after a failed click) used to
                // bypass this guard entirely (el0==null) and could
                // tap the completed switch back OFF. Resolve the
                // element at / snapped-to from the point, mirroring
                // snapToElement, and guard that.
                PhoneAccessService.Element guardEl = el0;
                if (guardEl == null && (action.equals("click")
                        || action.equals("long_click")
                        || action.equals("tap")))
                    guardEl = elementAtPoint(access,
                        (int) a.optDouble("x"), (int) a.optDouble("y"));
                if ((action.equals("click") || action.equals("long_click")
                        || action.equals("tap")) && guardEl != null) {
                    // v3.38: an unnamed switch takes its row label; a
                    // row-text click takes the row switch's checked
                    // state, so evidence contradiction (switch really
                    // OFF) reopens instead of blocking forever.
                    Boolean checkedState = guardEl.checkable
                        ? Boolean.valueOf(guardEl.checked)
                        : rowSwitchChecked(access, guardEl);
                    TaskLedger.Subgoal blocked = ledger.repeatBlock(
                        ledgerLabel(access, guardEl), checkedState, step);
                    // v3.39: also check each named label in the row
                    // on its own — a nav row's joined label
                    // ("Accessibility <summary words>") fails the
                    // re-entry subset test, while its title alone
                    // ("Accessibility") is exactly the re-entry.
                    if (blocked == null)
                        for (String cand
                                : rowCandidateLabels(access, guardEl)) {
                            blocked = ledger.repeatBlock(cand,
                                checkedState, step);
                            if (blocked != null) break;
                        }
                    if (blocked != null) {
                        log("🧾 Repeat blocked: \"" + clip(blocked.text)
                            + "\" already completed (" + clip(blocked.evidence)
                            + ") — moving to the next subgoal instead.");
                        history.add("Step " + step + ": BLOCKED repeat of "
                            + "COMPLETED subgoal \"" + clip(blocked.text)
                            + "\" (evidence: " + clip(blocked.evidence)
                            + "). That work is DONE. Do the ACTIVE subgoal "
                            + "from the ledger now; do not re-enter that screen.");
                        recordStep(stepLabel, "failed");
                        sleep(120);
                        continue;
                    }
                }

                // v3.4 mouse: move pointer smoothly onto the exact target,
                // hover-confirm (ring + label in log), then click/scroll.
                moveCursorForAction(access, action, a, index, text, targetLabel0, el0);

                // v3.12 final fresh verify: screen may have changed while
                // the dot glided / LLM replied. Re-snapshot; if the target
                // vanished, do NOT click — re-analyse next step. If it
                // moved, follow it to its new exact centre.
                if ((action.equals("click") || action.equals("long_click"))
                        && index >= 0 && el0 != null) {
                    String freshScreen = access.snapshot();
                    int freshIdx = access.findMatchingIndex(targetLabel0,
                        el0.viewId, el0.bounds.centerX(), el0.bounds.centerY());
                    if (freshIdx < 0) {
                        log("🚫 The target vanished before the click — looking at the live screen again instead of clicking.");
                        history.add("Step " + step + ": PRE-CLICK BLOCKED — target \""
                            + clip(targetLabel0) + "\" vanished before click; "
                            + "re-analyse the live screenshot, never click blind.");
                        recordStep(stepLabel, "failed");
                        consecutiveFails++;
                        sleep(400);
                        continue;
                    }
                    PhoneAccessService.Element freshEl = access.elementAt(freshIdx);
                    // v3.13: blink highlight follows the FRESH bounds,
                    // not the pre-glide ones, moved or not.
                    if (freshEl != null) setDotHighlight(freshEl.bounds);
                    if (freshEl != null && (Math.abs(freshEl.bounds.centerX()
                            - el0.bounds.centerX()) > 24
                            || Math.abs(freshEl.bounds.centerY()
                            - el0.bounds.centerY()) > 24)) {
                        index = freshIdx; el0 = freshEl;
                        moveCursorTo(el0.bounds.centerX(), el0.bounds.centerY(),
                            targetLabel0, true);
                    } else {
                        index = freshIdx;
                        if (freshEl != null) el0 = freshEl;
                    }
                    screen = freshScreen;
                    fg = access.foregroundPackage();
                }

                // v3.28 last-moment priority check: an extra command
                // that arrived during confirm/cursor-glide still wins
                // over executing this proposal.
                if (extraInterrupt || !extraCommands.isEmpty()) {
                    log("🎙 Extra command received — not executing this step, doing that first.");
                    history.add("Step " + step + ": proposed " + action
                        + " NOT executed — a PRIORITY EXTRA COMMAND arrived "
                        + "before execution and must be done first; then resume.");
                    recordStep(stepLabel, "failed");
                    sleep(300);
                    continue;
                }
                boolean stepFailed = false;
                switch (action) {
                    case "done": {
                        String doneMsg = !message.isEmpty() ? message : reason;
                        // v3.35 completion gate: 100%-tier proof auto-stops;
                        // likely-but-unsure asks the user Yes/No on screen;
                        // clearly-missing continues ONCE with the missing
                        // step, a second failed done-claim asks the user
                        // instead of looping verify/back/scroll forever
                        // (old code blindly accepted the 3rd done claim).
                        {
                            verifyAttempts++;
                            String verdict = verifyDone(llm, task, doneCheck, access);
                            boolean sureDone = verdict != null
                                && verdict.startsWith("VERIFIED");
                            boolean suspectDone = verdict != null
                                && verdict.startsWith("SUSPECT");
                            if (!sureDone) {
                                boolean askUser = suspectDone
                                    || verdict == null || verifyAttempts >= 2;
                                if (askUser
                                        && step >= completionPopupCooldownUntilStep) {
                                    int ans = askCompletionApproval(
                                        doneMsg + (verdict == null
                                            ? " (verification unavailable)"
                                            : " — " + verdict),
                                        lastJudgeConfidence);
                                    if (ans < 0) {
                                        finishedStatus = "stopped";
                                        log("⏹ Completion approval timed out/"
                                            + "unavailable — stopped to prevent "
                                            + "a verify loop (not marked "
                                            + "verified complete).");
                                        updateOverlay("⏹ Stopped");
                                        return;
                                    }
                                    if (ans == 0) {
                                        completionPopupCooldownUntilStep = step + 8; ledger.userSaidNo(step);
                                        completionSuspected = false;
                                        checkingStreak = 0;
                                        history.add("USER APPROVAL at step " + step
                                            + ": user tapped NO — task is NOT "
                                            + "complete yet. Do the concrete "
                                            + "missing step"
                                            + (verdict == null ? ""
                                                : " (" + verdict + ")")
                                            + "; do NOT loop back/scroll/wait "
                                            + "to check completion, and do not "
                                            + "claim done again until real "
                                            + "progress is made.");
                                        recordStep(stepLabel, "failed");
                                        stepFailed = true;
                                        sleep(400);
                                        break;
                                    }
                                    log("🎉 Done (user approved): " + doneMsg);
                                } else if (askUser) {
                                    // User already said No recently: block
                                    // repeat done-claims during cooldown.
                                    history.add("Step " + step + ": done claim "
                                        + "BLOCKED — user recently said the "
                                        + "task is NOT complete. Make real "
                                        + "progress on the missing step first; "
                                        + "do not check/back/scroll in a loop.");
                                    recordStep(stepLabel, "failed");
                                    stepFailed = true;
                                    consecutiveFails++;
                                    sleep(400);
                                    break;
                                } else {
                                    completionSuspected = true;
                                    completionSuspectWhy = verdict;
                                    log("🔎 Verify: the task is not complete yet — " + verdict);
                                    planText = planText + "\nAdapted: " + verdict; currentPlanText = planText; history.add("Step " + step + ": you claimed done (\""
                                        + clip(doneMsg) + "\") but end-state verification FAILED: "
                                        + verdict + ". Continue the task / re-plan; do not claim "
                                        + "done again until the end state is visible, and do "
                                        + "not loop back/scroll/wait just to re-check.");
                                    recordStep(stepLabel, "failed");
                                    stepFailed = true;
                                    consecutiveFails++;
                                    sleep(600);
                                    break;
                                }
                            } else {
                                log("🔎 Verify: " + verdict);
                            }
                        }
                        log("🎉 Done: " + doneMsg);
                        recordStep(stepLabel, "done");
                        finishedStatus = "done";
                        updateOverlay("🎉 Done");
                        if (voiceOn && voice != null)
                            voice.speakImportant("Task finished. " + doneMsg);
                        return;
                    }
                    case "ask_user": {
                        voiceAnswer = null;
                        boolean cont = askOverlay(VoiceController.PENDING_QUESTION,
                            "❓ The agent is asking",
                            !message.isEmpty() ? message : reason,
                            "Continue", "Stop");
                        history.add("Step " + step + ": asked user: " + message
                            + (voiceAnswer != null
                                ? " — user answered by voice: \"" + clip(voiceAnswer) + "\""
                                : " — user pressed " + (cont ? "Continue" : "Stop")));
                        if (!cont || stopRequested) { log("⏹ Stopped."); return; }
                        break;
                    }
                    case "wait":
                        sleep(2000);
                        history.add("Step " + step + ": waited");
                        break;
                    default: {
                        // Verified execution: compare UI tree + foreground
                        // package before/after; a click that changes nothing
                        // is FAILED, never reported as done.
                        String result = executeVerified(access, action, a, index, text,
                            screen, fg, targetLabel0, reason,
                            el0 == null ? 0 : el0.bounds.centerX(),
                            el0 == null ? 0 : el0.bounds.centerY());
                        history.add("Step " + step + ": " + action
                            + (index >= 0 ? " [" + index + "]" : "")
                            + (!text.isEmpty() ? " \"" + clip(text) + "\"" : "")
                            + " -> " + result);
                        // v3.27 copy verify, v3.28 audit fix: count only
                        // EXECUTED copy taps, and verify by clipboard
                        // CHANGE from the pre-copy baseline (or a copied
                        // toast) — stale clipboard content alone is not
                        // proof the tap worked.
                        String copyTarget = targetLabel0 == null
                                || targetLabel0.trim().isEmpty()
                            ? a.optString("target", "") : targetLabel0;
                        if (isCopyLike(action, copyTarget, reason, text)
                                && !action.equals("clipboard_set")) {
                            copyActionCount++;
                            if (!result.startsWith("FAILED")) {
                                sleep(500);
                                String clipAfter = clipboardText();
                                String afterScr = "";
                                try { afterScr = access.snapshot().toLowerCase(Locale.US); }
                                catch (Exception ignored) {}
                                boolean toast = afterScr.contains("copied")
                                    || afterScr.contains("link copied");
                                boolean changed = clipAfter != null
                                    && !clipAfter.trim().isEmpty()
                                    && !clipAfter.equals(clipboardBaseline);
                                if (changed || toast) {
                                    copyVerified = true;
                                    log("✓ Copy verified (clipboard changed/toast) — will not copy again.");
                                    history.add("COPY VERIFIED: the clipboard changed "
                                        + "after the copy tap (or a copied toast showed), "
                                        + "so copying succeeded. Copying is DONE — do "
                                        + "NOT tap Copy again; go to the next step.");
                                } else {
                                    history.add("Copy tapped but the clipboard did not "
                                        + "change from before the tap — it may already "
                                        + "hold the needed link/text, or the tap missed. "
                                        + "Verify the content with action=clipboard "
                                        + "before any repeat; max 2 executed copy taps "
                                        + "total, then move to the next step.");
                                }
                            }
                        }
                        if (result.startsWith("FAILED")) {
                            log("✕ " + result);
                            stepFailed = true;
                            consecutiveFails++;
                            recordStep(stepLabel, "failed");
                            failedTargets.merge(failSig, 1, Integer::sum);
                            lastFailedSig = failSig;
                            lastFailedScreenHash = screen.hashCode();
                            if (voiceOn && voice != null)
                                voice.speakImportant("The click did not work and the screen did not change. "
                                    + "I will try another way.");
                        } else {
                            consecutiveFails = 0;
                            escapeStage = 0;
                            // v3.37 ledger evidence: a toggle now in the
                            // wanted state completes its subgoal with
                            // evidence, so it can never be repeated.
                            for (PhoneAccessService.Element te : access.elements()) {
                                if (!te.checkable) continue;
                                String teLabel = ledgerLabel(access, te);
                                TaskLedger.Subgoal tg =
                                    ledger.pendingToggleFor(teLabel);
                                if (tg != null && te.checked == tg.toggleOn) {
                                    ledger.markCompleted(tg, "\""
                                        + clip(teLabel) + "\" switch "
                                        + (te.checked ? "ON" : "OFF")
                                        + " verified in accessibility tree");
                                    log("🧾 Ledger: subgoal done — "
                                        + clip(tg.text) + ". "
                                        + ledger.statusLine());
                                    history.add("LEDGER: subgoal \""
                                        + clip(tg.text) + "\" COMPLETED and "
                                        + "verified. Never repeat it; next subgoal.");
                                }
                            }
                            log("✓ " + result);
                            if (voiceOn && voice != null && !reason.isEmpty())
                                voice.speakStatus(reason);
                        }
                        break;
                    }
                }
                if (!stepFailed) recordStep(stepLabel, "done");
                log("⏱ Step " + step + " timing: screen read " + treeMs
                    + "ms · prompt " + prompt.length() + " chars · AI reply "
                    + llmMs + "ms · action+verify "
                    + Math.max(0, System.currentTimeMillis() - stepT0 - treeMs - llmMs)
                    + "ms · " + ledger.statusLine());
                sleep(60);
            }
            log("⏹ Step limit (" + stepLimit + ") reached — the task did not complete. "
                + "You can raise the limit in Settings or set it to 0 (unlimited).");
            if (voiceOn && voice != null)
                voice.speakImportant("Step limit reached; the task did not complete.");
        } catch (Exception e) {
            finishedStatus = "failed";
            log("❌ Error: " + e.getMessage());
            if (voiceOn && voice != null)
                voice.speakImportant("Something went wrong; the task stopped. " + e.getMessage());
        } finally {
            String finalStatus = finishedStatus != null ? finishedStatus
                : (stopRequested ? "stopped" : "failed");
            if (recordId > 0)
                prefs.updateRecord(recordId, finalStatus, null, null);
            try {
                Handbook.recordOutcome(prefs, task, finalStatus,
                    currentPlanText, currentHistory);
                lastTaskResult = task + " -> " + finalStatus;
                if (currentQueueId > 0) {
                    Handbook.updateQueue(prefs, currentQueueId,
                        "done".equals(finalStatus) ? "COMPLETED"
                            : "stopped".equals(finalStatus) ? "CANCELLED" : "FAILED",
                        lastTaskResult);
                    currentQueueId = -1;
                }
            } catch (Exception ignored) {}
            if (gen == taskGeneration) { running = false; finishService(); }
        }
    }

    private void recordStep(String text, String status) {
        synchronized (overlaySteps) {
            boolean found = false;
            for (int i = overlaySteps.size() - 1; i >= 0; i--) {
                if (overlaySteps.get(i)[0].equals(text) && !"done".equals(overlaySteps.get(i)[1])) {
                    overlaySteps.get(i)[1] = status; found = true; break;
                }
            }
            if (!found) overlaySteps.add(new String[]{text, status});
        }
        if (recordId > 0 && prefs != null) prefs.updateRecord(recordId, null, text, status);
        refreshOverlaySteps();
    }
    private boolean waitWhilePaused() {
        if (paused && prefs != null && currentQueueId > 0)
            Handbook.checkpoint(prefs, currentQueueId,
                "paused at " + System.currentTimeMillis());
        while (paused && !stopRequested) sleep(250);
        return !stopRequested;
    }

    /** Visual automation flow: fixed steps via accessibility, no LLM. */
    private void runFlow(String flowJson) {
        final int gen = taskGeneration;
        String name = "Flow";
        try {
            JSONObject flow = new JSONObject(flowJson);
            name = flow.optString("name", "Flow");
            JSONArray steps = flow.optJSONArray("steps");
            if (steps == null) steps = new JSONArray();
            recordId = prefs.addRecord("🔀 Flow: " + name, "running");
            progressTotal = Math.max(1, steps.length());
            PhoneAccessService access = PhoneAccessService.instance;
            if (access == null) { finishedStatus = "failed"; log("❌ Accessibility is not on."); return; }
            log("▶ Flow: " + name + " (" + steps.length() + " steps)");
            for (int i = 0; i < steps.length(); i++) {
                if (!waitWhilePaused()) { log("⏹ Flow stopped."); return; }
                progressStep = i + 1;
                JSONObject so = steps.getJSONObject(i);
                String type = so.optString("type"), value = so.optString("value");
                String label = "Step " + (i + 1) + ": " + type + (value.isEmpty() ? "" : " — " + value);
                recordStep(label, "running");
                lastActionSummary = actionSummary(type, value, value, value, "");
                updateOverlay(label);
                boolean ok = true;
                switch (type) {
                    case "open_app": ok = access.openApp(value) != null; sleep(1500); break;
                    case "wait": {
                        int secs = 3;
                        try { secs = Math.max(0, Math.min(60, Integer.parseInt(value.trim()))); } catch (Exception ignored) {}
                        for (int s2 = 0; s2 < secs * 4 && !stopRequested; s2++) { waitWhilePaused(); sleep(250); }
                        break;
                    }
                    case "click": {
                        if (confirmNeededFor(value)) {
                            boolean approved = askOverlay("⚠️ Please confirm",
                                "The flow is about to click \"" + value + "\". Allow it?",
                                "Approve", "Reject");
                            if (!approved) { recordStep(label, "failed"); log("🚫 Rejected — flow stopped."); return; }
                        }
                        access.snapshot();
                        ok = false;
                        for (PhoneAccessService.Element el : access.elements()) {
                            if (el.label().toLowerCase(Locale.US).contains(value.toLowerCase(Locale.US))) {
                                setDotHighlight(el.bounds);
                                moveCursorTo(el.bounds.centerX(), el.bounds.centerY(),
                                    el.label(), true);
                                cursorClickRipple(el.bounds);
                                ok = !"failed".equals(access.clickIndexDetailed(el.index, true)); break;
                            }
                        }
                        break;
                    }
                    case "input": {
                        access.snapshot();
                        ok = false;
                        for (PhoneAccessService.Element el : access.elements()) {
                            if (el.editable && !el.password) { ok = access.typeText(el.index, value); break; }
                        }
                        break;
                    }
                    case "swipe": ok = access.swipeFinger(value.isEmpty() ? "up" : value); break;
                    case "back": ok = access.global(AccessibilityService.GLOBAL_ACTION_BACK); break;
                    default: ok = false; break;
                }
                recordStep(label, ok ? "done" : "failed");
                log((ok ? "✅ " : "⚠️ FAILED ") + label);
                if (!ok) { finishedStatus = "failed"; return; }
                sleep(900);
            }
            finishedStatus = "done";
            log("🎉 Flow done: " + name);
            if (voiceOn && voice != null) voice.speakImportant("Flow finished: " + name);
            updateOverlay("🎉 Flow done");
        } catch (Exception e) {
            finishedStatus = "failed";
            log("❌ Flow error: " + e.getMessage());
        } finally {
            if (recordId > 0)
                prefs.updateRecord(recordId, finishedStatus != null ? finishedStatus
                    : (stopRequested ? "stopped" : "failed"), null, null);
            if (gen == taskGeneration) { running = false; finishService(); }
        }
    }

    /** v2.2 approval policy: important (password/sign-in/payment/banking/
     *  transfer) asks if that toggle is on; send/submit/order/download/
     *  install/delete ask only if their own toggle is on (default off). */
    private boolean confirmNeededFor(String hay) {
        if (hay == null) return false;
        if (IMPORTANT.matcher(hay).find()) return prefs.confirmations();
        if (CAT_SEND.matcher(hay).find()) return prefs.confirmSend();
        if (CAT_SUBMIT_ORDER.matcher(hay).find()) return prefs.confirmSubmitOrder();
        if (CAT_DOWNLOAD_INSTALL.matcher(hay).find()) return prefs.confirmDownloadInstall();
        if (CAT_DELETE.matcher(hay).find()) return prefs.confirmDelete();
        return false;
    }

    private boolean isKnownAction(String action) {
        switch (action) {
            case "click": case "tap": case "long_click": case "adjust": case "type": case "type_keyboard":
            case "ime_action": case "key_event": case "clear_text": case "swipe": case "scroll":
            case "scroll_down": case "scroll_up": case "scroll_left": case "scroll_right":
            case "back": case "home": case "recents": case "notifications":
            case "open_app": case "clipboard": case "clipboard_set": case "open_url":
            case "undo": case "wait": case "ask_user": case "confirm": case "done":
                return true;
            default: return false;
        }
    }


    /** v3.25 accuracy: snap a vision coordinate tap to the exact centre
     *  of the clickable element containing it (or nearest within 56dp),
     *  so near-miss coordinates still land on the real button. */
    private float[] snapToElement(PhoneAccessService access, float x, float y) {
        try {
            float maxDist = Ui.dp(this, 56);
            PhoneAccessService.Element best = null; double bestD = Double.MAX_VALUE;
            for (PhoneAccessService.Element e : access.elements()) {
                if (!(e.clickable || e.editable || e.checkable) || !e.enabled) continue;
                // v3.26: never snap a canvas/game tap to the centre of a
                // near-fullscreen clickable surface (video player/game).
                if (e.bounds.width() > access.screenWidth() * 0.85
                        && e.bounds.height() > access.screenHeight() * 0.5) continue;
                if (e.bounds.contains((int) x, (int) y)) {
                    double d = Math.hypot(e.bounds.centerX() - x, e.bounds.centerY() - y);
                    // smallest containing element wins (icon over big card)
                    double score = d + Math.sqrt((double) e.bounds.width() * e.bounds.height()) * 0.15;
                    if (score < bestD) { bestD = score; best = e; }
                }
            }
            if (best == null) {
                for (PhoneAccessService.Element e : access.elements()) {
                    if (!(e.clickable || e.editable || e.checkable) || !e.enabled) continue;
                    if (e.bounds.width() > access.screenWidth() * 0.85
                            && e.bounds.height() > access.screenHeight() * 0.5) continue;
                    double d = Math.hypot(e.bounds.centerX() - x, e.bounds.centerY() - y);
                    if (d < bestD) { bestD = d; best = e; }
                }
                if (bestD > maxDist) best = null;
            }
            if (best != null) {
                String snapLab = friendlyLabel(best.label());
                log("🎯 Snapped tap to \"" + clip(snapLab.isEmpty()
                    ? "item" : snapLab) + "\" exact centre "
                    + best.bounds.centerX() + "," + best.bounds.centerY());
                return new float[]{best.bounds.centerX(), best.bounds.centerY()};
            }
        } catch (Exception ignored) {}
        return new float[]{x, y};
    }

    private boolean isPlayTask(String task) {
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        return t.contains("youtube") || t.contains("gaan") || t.contains("song")
            || t.contains("video") || t.contains("play kor") || t.contains("chalao")
            || t.contains("গান") || t.contains("ভিডিও");
    }
    /** Extra requirements beyond simply playing (volume/skip/like/...):
     *  deterministic auto-complete must not cut those short. */
    private boolean hasExtraPlayRequirements(String task) {
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        return t.contains("volume") || t.contains("skip") || t.contains("like")
            || t.contains("comment") || t.contains("subscribe") || t.contains("second")
            || t.contains("sekend") || t.contains("forward") || t.contains("quality")
            || t.contains("fullscreen") || t.contains("full screen")
            || t.contains("pause") || t.contains("download") || t.contains("repeat")
            || t.contains("loop") || t.contains("minute") || t.contains("minit")
            || t.contains("share") || t.contains("save") || t.contains("next")
            || t.contains("porer") || t.contains("bondho") || t.contains("stop")
            || t.contains("playlist") || t.contains("queue") || t.contains("speed")
            || t.contains("caption") || t.contains("subtitle") || t.contains("rewind")
            || t.contains("backward") || t.contains("pichone") || t.contains("samne");
    }
    private String youtubeTimeLabel(PhoneAccessService access) {
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim();
            if (l.matches("^\\d+:\\d{2}(:\\d{2})?\\s*/\\s*\\d+:\\d{2}(:\\d{2})?$")
                    || l.matches("^\\d+:\\d{2}(:\\d{2})?$")) return l;
        }
        return "";
    }
    /** v3.25 deterministic end-state check (no LLM call): returns a
     *  completion message when the task is provably done, else null.
     *  YouTube: pause icon + playback time advancing over ~1.2s. */
    /** v3.26: pause icon specifically (seek bar exists while paused too). */
    private boolean youtubePauseVisible(PhoneAccessService access) {
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim().toLowerCase(Locale.US);
            if (l.equals("pause video") || l.equals("pause")) return true;
        }
        return false;
    }
    /** v3.26: requested song/video title must be visible in the player
     *  area (top half, non-editable, non-sponsored) — a previously
     *  playing or wrongly tapped video must never auto-complete.
     *  Generic tasks ("gaan chalao") have no title words: any playing
     *  video counts. Majority of significant words must match one
     *  title element; otherwise the screenshot judge decides. */
    private boolean youtubeTitleMatches(String task, PhoneAccessService access) {
        java.util.Set<String> stop = new java.util.HashSet<>(java.util.Arrays.asList(
            "gaan", "gan", "song", "songs", "chalao", "chalaw", "play", "koro",
            "kor", "dao", "youtube", "video", "music", "please", "plz", "ekta",
            "akta", "amar", "amake", "the", "a", "an", "er", "ta", "ti", "sunbo",
            "shunbo", "sunao", "shunao", "lagao", "start", "kore", "dite", "chai"));
        List<String> words = new ArrayList<>();
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        for (String w : t.split("[^a-z0-9]+"))
            if (w.length() >= 2 && !stop.contains(w) && !words.contains(w)) words.add(w);
        if (words.isEmpty()) return true;
        int need = (words.size() + 1) / 2;
        int maxTop = (int) (access.screenHeight() * 0.55);
        for (PhoneAccessService.Element e : access.elements()) {
            if (e.editable || e.bounds.top > maxTop) continue;
            String label = e.label().toLowerCase(Locale.US);
            if (label.contains("sponsored")) continue;
            String norm = " " + label.replaceAll("[^a-z0-9]+", " ") + " ";
            int hit = 0;
            for (String w : words) if (norm.contains(" " + w + " ")) hit++;
            if (hit >= need) return true;
        }
        return false;
    }
    /** Search-results pages have an editable search box; the player
     *  page does not. A miniplayer + matching result title must not
     *  count as the requested video playing. */
    private boolean hasEditableField(PhoneAccessService access) {
        for (PhoneAccessService.Element e : access.elements())
            if (e.editable) return true;
        return false;
    }
    /** v3.26: installing/Open must belong to the EXACT app (near its
     *  title, no Install button still beside it) — any "Open"/"Cancel"/%
     *  elsewhere on a search-results page is not completion. */
    private boolean playStoreExactInstalling(PhoneAccessService access,
            PhoneAccessService.Element exact) {
        if (playStoreInstallNear(access, exact) != null) return false;
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim().toLowerCase(Locale.US);
            boolean state = l.equals("open") || l.startsWith("installing")
                || l.equals("pending") || l.startsWith("downloading")
                || l.matches("^\\d{1,3}%.*");
            if (!state) continue;
            long dy = Math.abs((long) e.bounds.centerY() - exact.bounds.centerY());
            boolean sameCard = dy <= Math.max(140, access.screenHeight() * 0.14)
                || (e.bounds.centerY() > exact.bounds.centerY()
                    && dy <= access.screenHeight() * 0.30);
            if (sameCard && !sponsoredNear(access, e)) return true;
        }
        return false;
    }
    /** v3.27: copy/link-copy style action? */
    private boolean isCopyLike(String action, String target, String reason, String text) {
        if (action == null) return false;
        String a = action.toLowerCase(Locale.US);
        if (a.equals("clipboard_set")) return true;
        if (!(a.equals("click") || a.equals("tap") || a.equals("long_click")))
            return false;
        String hay = ((target == null ? "" : target) + " "
            + (reason == null ? "" : reason) + " "
            + (text == null ? "" : text)).toLowerCase(Locale.US);
        return hay.contains("copy link") || hay.contains("copy url")
            || hay.contains("copy text") || hay.trim().equals("copy")
            || hay.contains(" copy ") || hay.startsWith("copy ")
            || hay.contains("link copy") || hay.contains("copy kor");
    }

    /** v3.27: current clipboard text (internal verify only, never logged). */
    private String clipboardText() {
        try {
            android.content.ClipboardManager cm =
                (android.content.ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            android.content.ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return null;
            CharSequence cs = cd.getItemAt(0).coerceToText(this);
            return cs == null ? null : cs.toString();
        } catch (Exception e) { return null; }
    }

    /** v3.36: Downloads screen already holding the requested .apk.
     *  Returns VERIFIED... for download-only tasks, SUSPECT... when
     *  install/open may still remain or the filename match is loose. */
    private String downloadsApkEvidence(String task, PhoneAccessService access,
                                        String fg) {
        try {
            if (!isInstallTask(task)) return null;
            String t = task == null ? "" : task.toLowerCase(Locale.US);
            boolean installExplicit = t.contains("install")
                || t.contains("ইনস্টল") || t.contains("setup kor")
                || t.contains("open kor") || t.contains("chalao");
            boolean downloadsScreen = false, justNow = false;
            String apkName = "";
            for (PhoneAccessService.Element e : access.elements()) {
                String l = e.label().trim();
                String low = l.toLowerCase(Locale.US);
                if (low.equals("downloads") || low.contains("download history")
                        || (fg != null && fg.toLowerCase(Locale.US).contains("download")))
                    downloadsScreen = true;
                if (low.equals("just now")) justNow = true;
                if (low.contains(".apk") && apkName.isEmpty()) apkName = l;
            }
            if (!downloadsScreen || apkName.isEmpty()) return null;
            String normFile = apkName.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]", "");
            List<String> words = requestedNameWords(task);
            boolean matched = words.isEmpty();
            for (String w : words) {
                String nw = w.replaceAll("[^a-z0-9]", "");
                if (nw.length() >= 3 && normFile.contains(nw)) matched = true;
            }
            String evidence = "Downloads e file ta ache: " + clip(apkName)
                + (justNow ? " (Just now)" : "") + ".";
            if (matched && !installExplicit)
                return "VERIFIED Download complete — " + evidence;
            if (matched)
                return "SUSPECT " + evidence
                    + " Download hoye geche mone hocche; install/open baki thakle No dao.";
            return "SUSPECT " + evidence
                + " Eta ki tomar chaowa file? Complete hole Yes dao.";
        } catch (Exception ignored) { return null; }
    }

    private String deterministicComplete(String task, PhoneAccessService access,
                                         String fg) {
        try {
            // v3.38: never auto-complete while a toggle subgoal is
            // still unverified — a song already playing must not skip
            // the Accessibility-player step.
            TaskLedger lg = currentLedger;
            if (lg != null && lg.hasPendingToggle()) return null;
            // Title words come from the ACTIVE subgoal, not the whole
            // combined task (accessibility/player/tarpor words never
            // appear in a song title, so the old check never fired
            // for combined tasks and completion fell to the judge).
            String titleTask = task;
            if (lg != null && lg.size() >= 2 && lg.active() != null)
                titleTask = lg.active().text;
            if (isYouTube(fg) && isPlayTask(task) && !hasExtraPlayRequirements(task)
                    && youtubePlaying(access)
                    && !hasEditableField(access)
                    && youtubeTitleMatches(titleTask, access)
                    && !"preroll".equals(youtubeAdState(access))
                    && !"skip".equals(youtubeAdState(access))) {
                String t1 = youtubeTimeLabel(access);
                sleep(t1.isEmpty() ? 250 : 800);
                access.snapshot();
                String t2 = youtubeTimeLabel(access);
                boolean advancing = !t1.isEmpty() && !t2.isEmpty() && !t1.equals(t2);
                // Complete only on real proof: time advancing, or a
                // visible pause icon with no frozen time label. A seek
                // bar alone (paused) or empty labels prove nothing.
                if (youtubeTitleMatches(titleTask, access)
                        && (advancing || (youtubePauseVisible(access)
                            && (t1.isEmpty() || t2.isEmpty()))))
                    return "The requested video/song is playing (playback verified"
                        + (t2.isEmpty() ? "" : ", time " + t2) + ").";
            }
            if (isPlayStore(fg) && isInstallTask(task)) {
                List<String> w = requestedNameWords(task);
                PhoneAccessService.Element exact = w.isEmpty() ? null
                    : playStoreExactTitle(access, w);
                if (exact != null && playStoreExactInstalling(access, exact))
                    return "The exact app is installing/installed (verified on screen).";
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** v3.33: user explicitly demanded accessibility-only (no
     *  screenshots / no coordinates) — enforce it in code, not prompt. */
    static boolean accessibilityOnly(String task) {
        // v3.34: natural phrasings were missed ("accessibility only",
        // "accessibility-only", "no screenshot", "without screenshots",
        // "no coordinate clicks") so enforcement never switched on.
        String t = task == null ? "" : task.toLowerCase(Locale.US).replace('-', ' ');
        return t.contains("accessibility only") || t.contains("only accessibility")
            || t.contains("exclusively") && t.contains("accessibility")
            || t.contains("using accessibility only")
            || t.contains("do not use screenshot") || t.contains("don't use screenshot")
            || t.contains("do not take screenshot") || t.contains("don't take screenshot")
            || t.contains("no screenshot") || t.contains("without screenshot")
            || t.contains("screenshot chara") || t.contains("screenshot nio na")
            || t.contains("screenshot niba na") || t.contains("screenshot nioNa".toLowerCase(Locale.US))
            || t.contains("shudhu accessibility") || t.contains("accessibility diyei")
            || t.contains("no coordinate") || t.contains("without coordinate")
            || t.contains("coordinate click chara") || t.contains("coordinate tap chara");
    }
    /** Tasks whose end state is genuinely visual (game/video) — a
     *  screenshot judge is justified there, and only there / sparse. */
    static boolean visualTask(String task) {
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        return t.contains("game") || t.contains("firing") || t.contains("fire koro")
            || t.contains("video") || t.contains("gaan") || t.contains("song")
            || t.contains("youtube") || t.contains("play koro");
    }

    /** v3.25 instant local plan (no LLM latency) for common tasks;
     *  returns null for complex tasks that deserve an LLM plan. */
    private String[] localPlan(String task) {
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        // v3.34: the task's own numbered steps outrank generic
        // YouTube/install plans (a numbered task mentioning YouTube
        // used to get the generic play plan instead of its own steps).
        {
            StringBuilder steps = new StringBuilder();
            if (task != null) for (String line : task.split("\n")) {
                String ln = line.trim();
                if (ln.matches("^\\d+[.)]\\s+.+") && steps.length() < 900)
                    steps.append(ln).append("\n");
            }
            if (steps.length() > 0)
                return new String[]{steps.toString().trim()
                    + "\nVerify each step from the accessibility elements"
                    + " before the next; report which steps completed/failed.",
                    "Every numbered step visibly applied on screen"
                    + " (checked from accessibility elements, not assumed)"};
        }
        // v3.38: a multi-part task ("Accessibility player on koro,
        // tarpor gaan play koro") must keep ALL its subgoals in the
        // plan — the generic YouTube play plan below erased the
        // toggle subgoal and sent the agent straight to the song.
        {
            TaskLedger lg = TaskLedger.fromTask(task);
            if (lg.size() >= 2) {
                StringBuilder steps = new StringBuilder();
                for (int i = 0; i < lg.size(); i++)
                    steps.append(i + 1).append(". ")
                        .append(lg.subgoals().get(i).text.trim()).append("\n");
                steps.append("Do the subgoals IN ORDER; verify each from "
                    + "the accessibility elements (switch checked/state, "
                    + "playback) before the next; never repeat a "
                    + "completed subgoal.");
                return new String[]{steps.toString(),
                    "Every subgoal visibly completed in order (toggle "
                    + "state verified in elements; final subgoal end "
                    + "state visible, e.g. song actually playing)"};
            }
        }
        boolean otherApp = t.contains("facebook") || t.contains("whatsapp")
            || t.contains("instagram") || t.contains("tiktok") || t.contains("gallery")
            || t.contains("messenger") || t.contains("telegram");
        if (!otherApp && (t.contains("youtube") || isPlayTask(task))) {
            if (t.contains("youtube") || t.contains("gaan") || t.contains("song")
                    || t.contains("video"))
                return new String[]{
                    "1. Open YouTube\n2. Search the requested video/song and submit\n"
                    + "3. Scroll past any feed Sponsored card, tap the matching real video\n"
                    + "4. Skip/wait only pre-roll player ads\n"
                    + "5. Verify playback is actually playing, then finish",
                    "Video actually playing (pause icon + time advancing), not search results, not an ad"};
        }
        if (isInstallTask(task) && (t.contains("play store") || t.contains("playstore")
                || t.contains("install") || t.contains("download")))
            return new String[]{
                "1. Open Play Store and search the exact app name\n"
                + "2. Read every result name, ignore sponsored/ad results\n"
                + "3. Open the exact-title app (scroll only if not visible)\n"
                + "4. Verify the app-page title, tap Install\n"
                + "5. Verify Installing/Open, then finish",
                "Exact requested app page showing Installing/Open"};
        // v3.33 deterministic settings/multi-step plan: use the task's
        // own numbered steps — no LLM plan call, no hang, adapt live.
        {
            StringBuilder steps = new StringBuilder();
            if (task != null) for (String line : task.split("\n")) {
                String ln = line.trim();
                if (ln.matches("^\\d+[.)]\\s+.+") && steps.length() < 900)
                    steps.append(ln).append("\n");
            }
            if (steps.length() > 0)
                return new String[]{steps.toString().trim()
                    + "\nVerify each step from the accessibility elements"
                    + " before the next; report which steps completed/failed.",
                    "Every numbered step visibly applied on screen"
                    + " (checked from accessibility elements, not assumed)"};
            if (t.contains("settings") || t.contains("setting")
                    || t.contains("dark mode") || t.contains("font size")
                    || t.contains("display"))
                return new String[]{
                    "1. Open Settings (open_app Settings)\n"
                    + "2. Read elements, tap the exact named row by [index]"
                    + " (scroll only if not visible, re-read after scroll)\n"
                    + "3. Toggle/adjust exactly as asked; verify checked/state"
                    + " in the elements\n"
                    + "4. Back to the needed screen, verify both changes,"
                    + " report each step done/failed",
                    "Requested setting state visible in accessibility elements"};
        }
        if (task != null && task.length() <= 90 && !t.contains(" then ")
                && !t.contains("tarpor") && !t.contains(" and then "))
            return new String[]{
                "1. Read the current screen\n2. Open the needed app/screen\n"
                + "3. Tap/type the exact target\n4. Verify the result on screen, then finish",
                "Requested result visible on screen"};
        return null;
    }

    /** Plan-first: instant local plan for common tasks (v3.25 speed);
     *  LLM plan only for complex/multi-step tasks. Adapted on failure. */
    private String[] planTask(LlmClient llm, String task) {
        String[] local = localPlan(task);
        if (local != null) return local;
        try {
            updateOverlay("🗂 Making a plan…");
            String raw = completeWithTimeout(llm,
                "TASK: " + task + "\n\nReply with ONE JSON object only: "
                + "{\"plan\":[\"short step 1\",\"short step 2\"],"
                + "\"done_check\":\"observable end state proving completion\"} "
                + "Plan = 3-6 short steps in the user's language (Roman Bangla/English mix by default). "
                + "done_check = what must be visible/true on screen when truly done "
                + "(e.g. song playing with pause icon, APK downloaded notification, "
                + "message shown in chat). "
                + "If the task is Play Store install/download: plan MUST include reading "
                + "every search result name, ignoring sponsored/ad results at the top, "
                + "scrolling ONLY if the exact title is not visible (if it is first/"
                + "visible with no sponsored label, open+Install directly, no scroll), "
                + "verifying the app-page title matches before Install. "
                + "If the task is YouTube/video/song play: plan MUST include submitting "
                + "search, scrolling past any feed Sponsored card (that ad has no Skip "
                + "— never wait before it), tapping the actual matching video result, "
                + "skipping/waiting ONLY pre-roll player ads, verifying playback "
                + "— search results alone are NOT done. No markdown.");
            JSONObject o = LlmClient.parseAction(raw);
            JSONArray arr = o.optJSONArray("plan");
            StringBuilder plan = new StringBuilder();
            if (arr != null) for (int i = 0; i < arr.length() && i < 8; i++) {
                if (plan.length() > 0) plan.append('\n');
                plan.append(i + 1).append(". ").append(arr.optString(i));
            }
            return new String[]{plan.toString(), o.optString("done_check", "")};
        } catch (Exception e) {
            log("🗂 Could not make a plan (" + e.getMessage() + ") — continuing without one.");
            return new String[]{"", ""};
        }
    }


    /** v3.25 separate AI JUDGE: fresh screenshot + strict visual verdict
     *  for ANY task (song playing, download finished, entered the game,
     *  firing in game, message sent, install done...). Returns
     *  "VERIFIED — evidence" only on visible proof with confidence
     *  >= 0.8; a reason string when not done; null if judge unavailable.
     *  Password screens are never screenshotted (text judge instead). */
    private String judgeComplete(LlmClient llm, String task, String doneCheck,
                                 PhoneAccessService access) {
        return judgeComplete(llm, task, doneCheck, access, null);
    }
    private String judgeComplete(LlmClient llm, String task, String doneCheck,
                                 PhoneAccessService access, String knownScreen) {
        try {
            // v3.37: reuse the step snapshot when given (one less
            // full tree traversal + serialization per judge call).
            String screen = knownScreen != null ? knownScreen : access.snapshot();
            List<PhoneAccessService.Element> els = access.elements();
            boolean password = false;
            for (PhoneAccessService.Element e : els) if (e.password) password = true;
            PhoneAccessService.Shot shot = null;
            // v3.33: judge from accessibility elements on rich trees
            // (Settings/YouTube buttons are all in the tree). Screenshot
            // judge ONLY sparse/canvas or genuinely visual tasks, and
            // never for accessibility-only tasks.
            int judgeClickable = 0;
            for (PhoneAccessService.Element e : els)
                if (e.clickable || e.editable) judgeClickable++;
            boolean judgeSparse = els.size() < 6 || judgeClickable == 0;
            // v3.34: visualTask (any "youtube"/"video" task) used to force
            // a judge screenshot even on a rich YouTube tree — exactly
            // Walid's complaint. Rich tree = elements judge, always.
            if (!password && !accessibilityOnly(task) && judgeSparse) {
                setOverlayVisible(false); setCursorVisible(false);
                shot = access.takeScreenshotJpeg(els);
                setCursorVisible(true); setOverlayVisible(true);
                if (shot != null) log("⚖️ Judge screenshot (sparse tree).");
            } else {
                log("⚖️ Judge from accessibility elements (no screenshot).");
            }
            TaskLedger jlg = currentLedger;
            String prompt = "You are a strict completion JUDGE. You did NOT do the task; "
                + "judge only visible evidence.\nTASK: " + task
                + (jlg == null ? "" : "\n" + jlg.promptBlock()
                    + "COMPLETED subgoals above are already proven by their "
                    + "evidence — do not demand to see them again on this "
                    + "screen; judge only whether the remaining subgoal(s) "
                    + "are visibly done.\n")
                + "\nDONE WHEN: " + (doneCheck == null || doneCheck.isEmpty()
                    ? "the requested end state is visibly achieved" : doneCheck)
                + "\nFOREGROUND: " + access.foregroundPackage()
                + "\nSCREEN ELEMENTS:\n" + screen
                + "\n\nJudge examples: song/video = actually playing (pause icon, "
                + "progress/time), NOT search results or an ad. Download = finished "
                + "notification/file/Open button, NOT a progress bar still moving. "
                + "Entering a game = in-game HUD/world visible, NOT loading/login/"
                + "lobby menu unless the task only asked to open it. Firing in a "
                + "game = gameplay with weapon/HUD and firing/combat evidence, NOT "
                + "just standing in lobby. Install = Installing finished/Open on the "
                + "exact app. Message = the sent message visible in the chat.\n"
                + "If evidence is ambiguous, partial, loading, or a different "
                + "item/app/song than requested, verified=false.\n"
                + "confidence = probability (0.0-1.0) that the WHOLE task is "
                + "fully complete, NOT confidence in your verdict. "
                + "Reply ONE JSON only: {\"verified\":true|false,"
                + "\"confidence\":0.0-1.0,\"evidence\":\"what is visibly proving it\","
                + "\"missing\":\"what is still missing\"}";
            String raw = shot != null
                ? completeVisionWithTimeout(llm, prompt, shot.base64)
                : completeWithTimeout(llm, prompt);
            JSONObject o = LlmClient.parseAction(raw);
            boolean verified = o.optBoolean("verified", false);
            double conf = o.optDouble("confidence", 0);
            String evidence = o.optString("evidence", "");
            String missing = o.optString("missing", "");
            log("⚖️ Judge: verified=" + verified + " confidence=" + conf
                + (evidence.isEmpty() ? "" : " evidence: " + clip(evidence))
                + (missing.isEmpty() ? "" : " missing: " + clip(missing)));
            lastJudgeVerified = verified;
            lastJudgeConfidence = conf;
            lastJudgeEvidence = evidence;
            lastJudgeMissing = missing;
            // v3.35: auto-stop ONLY on 100%-tier proof (judge >=0.95;
            // deterministic proof is handled separately). Likely-done
            // (verified, 0.55-0.95) returns SUSPECT -> the app asks the
            // user Yes/No on screen instead of looping verify/back/scroll.
            // v3.38: a pending toggle subgoal is deterministically
            // verifiable and not yet verified — the whole task cannot
            // be VERIFIED complete yet, whatever this screen shows.
            if (verified && jlg != null && jlg.hasPendingToggle())
                return "a toggle subgoal is still pending in the ledger "
                    + "(" + jlg.statusLine() + ") — finish and verify it first";
            if (verified && conf >= 0.95)
                return "VERIFIED — " + (evidence.isEmpty() ? "end state visible" : evidence);
            if (verified && conf >= 0.55)
                return "SUSPECT — " + (evidence.isEmpty()
                    ? "end state probably visible" : evidence)
                    + " (confidence " + Math.round(conf * 100) + "%)";
            return missing.isEmpty() ? "the end state is not visibly proven yet"
                : missing;
        } catch (Exception e) {
            log("⚖️ Judge unavailable (" + e.getMessage() + ").");
            lastJudgeConfidence = -1;
            return null;
        }
    }

    /** v2.6 verify-done: fresh screen + LLM verdict. Returns "VERIFIED ..."
     *  or a mismatch reason; null = verification unavailable (accept done). */
    private String verifyDone(LlmClient llm, String task, String doneCheck,
                              PhoneAccessService access) {
        try {
            String det = deterministicComplete(task, access,
                access.foregroundPackage());
            if (det != null) return "VERIFIED — " + det;
            updateOverlay("⚖️ Judge is verifying completion from the live screen…");
            String judged = judgeComplete(llm, task, doneCheck, access);
            if (judged != null) return judged;
            sleep(200);
            String screen = access.snapshot();
            String raw = completeWithTimeout(llm,
                "TASK: " + task + "\nDONE WHEN: "
                + (doneCheck == null || doneCheck.isEmpty() ? "task visibly complete" : doneCheck)
                + "\n\nCURRENT SCREEN:\n" + screen
                + "\n\nIs the end state actually achieved on this screen? "
                + "Strict checks: YouTube/video task = video actually playing (pause icon/"
                + "progress/title), NOT search results, NOT an ad. Play Store install = "
                + "the EXACT requested app page showing Installing/Open, NOT a sponsored "
                + "or different-name app. "
                + "Reply ONE JSON only: {\"verified\":true|false,\"reason\":\"short\"}");
            JSONObject o = LlmClient.parseAction(raw);
            // Fallback verdict carries no confidence: likely-done is
            // SUSPECT (ask user), never 100%-tier auto-stop.
            return o.optBoolean("verified", false)
                ? "SUSPECT — " + o.optString("reason", "end state probably visible")
                : o.optString("reason", "the end state is not visible");
        } catch (Exception e) {
            log("🔎 Could not verify (" + e.getMessage() + ") — accepting it as done.");
            return null;
        }
    }

    private String completeVisionWithTimeout(LlmClient llm, String prompt, String b64)
            throws Exception {
        // v3.34: fresh client per attempt with a hard deadline — the old
        // shared client kept running past the timeout (model fallback x
        // retries) in parallel with the retry, burning quota.
        LlmClient call = new LlmClient(prefs);
        call.setLogger(this::log);
        call.setPreferredModel(llm.preferredModel());
        call.setDeadlineMs(75000);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            Future<String> f = ex.submit(() -> call.completeVision(SYSTEM_PROMPT, prompt, b64));
            return f.get(75, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new Exception("⏱️ The vision reply is taking too long (75s).");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(String.valueOf(c));
        } finally {
            ex.shutdownNow();
        }
    }

    /** One LLM step may take at most 60s (incl. retries/fallback). */
    private String completeWithTimeout(LlmClient llm, String prompt) throws Exception {
        LlmClient call = new LlmClient(prefs);
        call.setLogger(this::log);
        call.setPreferredModel(llm.preferredModel());
        call.setDeadlineMs(60000);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        try {
            Future<String> f = ex.submit(() -> call.complete(SYSTEM_PROMPT, prompt));
            return f.get(60, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new Exception("⏱️ The AI reply is taking too long (60s) — check your connection and try again.");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception) throw (Exception) c;
            throw new Exception(String.valueOf(c));
        } finally {
            ex.shutdownNow();
        }
    }

    private boolean isExecutable(String action) {
        return action.equals("click") || action.equals("tap") || action.equals("long_click") || action.equals("adjust") || action.equals("type")
            || action.equals("type_keyboard") || action.equals("ime_action") || action.equals("key_event")
            || action.equals("clear_text")
            || action.equals("open_app") || action.equals("swipe") || action.equals("scroll")
            || action.equals("scroll_down") || action.equals("scroll_up")
            || action.equals("scroll_left") || action.equals("scroll_right");
    }

    private String describe(String action, int index, String text, String label, JSONObject a) {
        StringBuilder s = new StringBuilder();
        s.append("The agent is about to do this:\n\n• ").append(action);
        if (!label.isEmpty()) s.append(" → \"").append(clip(label)).append('"');
        else if (index >= 0) s.append(" → element [").append(index).append(']');
        if ("type".equals(action) && !text.isEmpty())
            s.append("\n• Text: \"").append(clip(text)).append('"');
        String app = a.optString("app", "");
        if (!app.isEmpty()) s.append("\n• App: ").append(app);
        return s.toString();
    }

    private String execute(PhoneAccessService access, String action, JSONObject a, int index, String text) {
        boolean a11yOnly = accessibilityOnly(currentTask);
        // Hide our overlay during gestures: a tap under the floating panel
        // would hit the panel, not the app (a real cause of "clicks" that
        // never land, e.g. a Download button near the top of Chrome).
        boolean gesture = action.equals("click") || action.equals("tap")
            || action.equals("long_click") || action.equals("swipe") || action.equals("scroll")
            || action.equals("scroll_down") || action.equals("scroll_up")
            || action.equals("scroll_left") || action.equals("scroll_right")
            || action.equals("ime_action") || action.equals("key_event");
        if (gesture) setOverlayVisible(false); // cursor is non-touchable: keep it visible
        if (action.equals("click") || action.equals("tap") || action.equals("long_click"))
            cursorClickRipple(); // small tip press, seen before the tap lands
        try {
            switch (action) {
                case "adjust": {
                    String d = text == null ? "" : text.trim().toLowerCase(Locale.US);
                    int dir = (d.contains("increase") || d.contains("up") || d.contains("+")
                            || d.contains("barao") || d.contains("bariye")) ? 1
                        : (d.contains("decrease") || d.contains("down") || d.contains("-")
                            || d.contains("komao") || d.contains("komiye")) ? -1 : 0;
                    if (dir == 0 || index < 0)
                        return "FAILED adjust: need index=slider [index] and text=increase|decrease";
                    return access.adjustIndex(index, dir);
                }
                case "click": {
                    if (index >= 0) {
                        String m = access.clickIndexDetailed(index, false, a11yOnly); // v3.32 node first; v3.34 a11y-only = node only, slider never centre-clicked
                        if ("slider".equals(m))
                            return "FAILED click [" + index + "]: that is a slider — centre click would jump it to the middle. Use action=adjust index=" + index + " text=increase|decrease for exactly one level";
                        return "failed".equals(m) ? "FAILED click [" + index + "]"
                            : "clicked [" + index + "] via " + m;
                    }
                    if (a11yOnly) return "FAILED click: accessibility-only task, no coordinate clicks — use an element [index]";
                    float[] sp = snapToElement(access, (float) a.optDouble("x"),
                        (float) a.optDouble("y"));
                    return access.tap(sp[0], sp[1], 50)
                        ? "tapped coords " + (int) sp[0] + "," + (int) sp[1] + " via gesture"
                        : "FAILED tap coords";
                }
                case "tap": {
                    if (a11yOnly) return "FAILED tap: accessibility-only task, no coordinate clicks — use an element [index]";
                    float[] sp = snapToElement(access, (float) a.optDouble("x"),
                        (float) a.optDouble("y"));
                    return access.tap(sp[0], sp[1], 50)
                        ? "tapped coords " + (int) sp[0] + "," + (int) sp[1] + " via gesture"
                        : "FAILED tap coords";
                }
                case "long_click": {
                    if (index >= 0) {
                        String m = access.longClickIndexDetailed(index, false, a11yOnly); // v3.32 node first
                        return "failed".equals(m) ? "FAILED long_click [" + index + "]"
                            : "long-clicked [" + index + "] via " + m;
                    }
                    if (a11yOnly) return "FAILED long_click: accessibility-only task, no coordinate clicks — use an element [index]";
                    return access.tap((float) a.optDouble("x"), (float) a.optDouble("y"), 650)
                        ? "long-tapped coords via gesture" : "FAILED long tap";
                }
                case "type":
                    return access.typeKeyboard(index, text, true)
                        ? "typed (keyboard-style)" : "FAILED type (no editable field / password field)";
                case "type_keyboard":
                    return access.typeKeyboard(index, text, a.optBoolean("clear", true))
                        ? "typed (keyboard-style)" : "FAILED type_keyboard (no editable field / password field)";
                case "clear_text":
                    return access.clearText(index) ? "field cleared" : "FAILED clear_text (no editable field)";
                case "ime_action": {
                    String kind = text.isEmpty() ? "search" : text.trim().toLowerCase(Locale.US);
                    String m = access.imeAction(index, kind, a11yOnly);
                    return "failed".equals(m)
                        ? "FAILED ime_action " + kind + " (the keyboard action key could not be pressed — "
                            + "try tapping a suggestion/result element instead)"
                        : "pressed keyboard " + kind + " key via " + m;
                }
                case "key_event": {
                    String key = text.isEmpty() ? "enter" : text.trim().toLowerCase(Locale.US);
                    if (key.equals("enter") || key.equals("search") || key.equals("go")
                            || key.equals("done") || key.equals("send") || key.equals("next")) {
                        String m = access.imeAction(index, key, a11yOnly);
                        return "failed".equals(m) ? "FAILED key_event " + key
                            : "pressed keyboard " + key + " key via " + m;
                    }
                    if (key.equals("back"))
                        return access.global(AccessibilityService.GLOBAL_ACTION_BACK)
                            ? "back key" : "FAILED key_event back";
                    return "FAILED key_event: unsupported key \"" + key + "\" (use enter/search/back)";
                }
                case "swipe": {
                    if (a11yOnly) return "FAILED swipe: accessibility-only task — use scroll_down/scroll_up (node scroll)";
                    double sx = a.optDouble("x"), sy = a.optDouble("y");
                    double ex = a.optDouble("x2"), ey = a.optDouble("y2");
                    if ((sx == 0 && sy == 0 && ex == 0 && ey == 0) && !text.trim().isEmpty())
                        return access.swipeFinger(text)
                            ? "swiped finger " + text.trim().toLowerCase(Locale.US)
                            : "FAILED swipe " + text;
                    float[] st = PhoneAccessService.straightenSwipe(
                        (float) sx, (float) sy, (float) ex, (float) ey);
                    return access.swipe(st[0], st[1], st[2], st[3], 240)
                        ? "swiped (straightened to dominant axis, no diagonal drift)"
                        : "FAILED swipe";
                }
                case "scroll_down":
                    return access.scrollContent("down", 1f, a11yOnly)
                        ? access.lastScrollInfo + " — scrolled down (finger swiped up, content below revealed)"
                        : "FAILED scroll_down";
                case "scroll_up":
                    return access.scrollContent("up", 1f, a11yOnly)
                        ? access.lastScrollInfo + " — scrolled up (finger swiped down from mid-screen, content above revealed)"
                        : "FAILED scroll_up";
                case "scroll_left":
                    return access.scrollContent("left", 1f, a11yOnly)
                        ? access.lastScrollInfo + " — scrolled left (finger swiped right, content/tab/picture left revealed)"
                        : "FAILED scroll_left";
                case "scroll_right":
                    return access.scrollContent("right", 1f, a11yOnly)
                        ? access.lastScrollInfo + " — scrolled right (finger swiped left, next content/tab/picture revealed)"
                        : "FAILED scroll_right";
                case "scroll": {
                    String dir = PhoneAccessService.normalizeContentDirection(
                        text.isEmpty() ? "down" : text);
                    return access.scrollContent(dir, 1f, a11yOnly)
                        ? access.lastScrollInfo + " — scrolled " + dir + " (content direction)"
                        : "FAILED scroll " + dir;
                }
                case "back": return access.global(AccessibilityService.GLOBAL_ACTION_BACK) ? "back" : "FAILED back";
                case "home": return access.global(AccessibilityService.GLOBAL_ACTION_HOME) ? "home" : "FAILED home";
                case "recents": return access.global(AccessibilityService.GLOBAL_ACTION_RECENTS) ? "recents" : "FAILED recents";
                case "notifications":
                    return access.global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                        ? "notifications opened (check download progress, then back)" : "FAILED notifications";
                case "open_app": {
                    String app = a.optString("app", text);
                    String opened = access.openApp(app);
                    sleep(700);
                    return opened != null ? "opened " + opened : "FAILED open_app: " + app + " (app not found)";
                }
                case "clipboard": {
                    android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    CharSequence clipText = null;
                    if (cm != null && cm.hasPrimaryClip()
                            && cm.getPrimaryClip() != null
                            && cm.getPrimaryClip().getItemCount() > 0)
                        clipText = cm.getPrimaryClip().getItemAt(0)
                            .coerceToText(this);
                    if (clipText == null || clipText.toString().trim().isEmpty())
                        return "clipboard is empty";
                    String ct = clipText.toString().trim();
                    String lowCt = ct.toLowerCase(Locale.US);
                    if (lowCt.contains("password") || lowCt.contains("otp"))
                        return "the clipboard contains something sensitive - not read";
                    return "clipboard text: " + clip(ct);
                }
                case "undo":
                    return access.global(AccessibilityService.GLOBAL_ACTION_BACK)
                        ? "undid / went back" : "FAILED undo";
                case "clipboard_set": {
                    if (text == null || text.trim().isEmpty())
                        return "FAILED clipboard_set: text is empty";
                    String lt = text.toLowerCase(Locale.US);
                    if (lt.contains("password") || lt.contains("otp"))
                        return "FAILED clipboard_set: sensitive text will not be stored";
                    android.content.ClipboardManager cm2 =
                        (android.content.ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    cm2.setPrimaryClip(android.content.ClipData
                        .newPlainText("tappilot", text));
                    return "put on the clipboard: " + clip(text);
                }
                case "open_url": {
                    String url = text == null ? "" : text.trim();
                    if (url.isEmpty()) url = a.optString("app", "").trim();
                    if (url.isEmpty()) return "FAILED open_url: url is empty";
                    if (!url.contains("://") && !url.startsWith("tel:")
                            && !url.startsWith("mailto:"))
                        url = "https://" + url;
                    Intent vi = new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(vi);
                    sleep(700);
                    return "opened link: " + clip(url);
                }
                default: return "FAILED unknown action: " + action;
            }
        } catch (Exception e) {
            return "FAILED " + action + ": " + e.getMessage();
        } finally {
            if (gesture) setOverlayVisible(true);
        }
    }

    private void setOverlayVisible(boolean visible) {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        main.post(() -> {
            try {
                if (overlayView != null)
                    overlayView.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
            } catch (Exception ignored) {}
            latch.countDown();
        });
        try { latch.await(400, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!visible) sleep(60); // let the window actually leave the touch path
    }

    private boolean isDownloadish(String hay) {
        String h = hay == null ? "" : hay.toLowerCase(Locale.US);
        return h.contains("download") || h.contains("ডাউনলোড")
            || h.contains("install") || h.contains("ইনস্টল");
    }

    /** Open the notification shade, look for download progress, go back. */
    private String checkDownloadNotifications(PhoneAccessService access) {
        try {
            if (!access.global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
                return "could not open the notification shade";
            sleep(1600);
            String shade = access.snapshot();
            String found = null;
            for (String line : shade.split("\n")) {
                String l = line.toLowerCase(Locale.US);
                if (l.contains("download") || l.contains("%")) { found = clip(line); break; }
            }
            access.global(AccessibilityService.GLOBAL_ACTION_BACK);
            sleep(700);
            return found != null
                ? "checked notification shade: " + found
                : "checked notification shade: no download progress visible";
        } catch (Exception e) {
            return "notification check failed: " + e.getMessage();
        }
    }

    /**
     * Execute, then VERIFY: re-snapshot and compare UI-tree hash + foreground
     * package. Click accepted by the node but screen unchanged (classic
     * Chrome/web behaviour) -> gesture tap at the element bounds centre and
     * verify again. Still unchanged -> FAILED, fed back to the LLM.
     * Download clicks get a longer wait before judging "unchanged".
     */
    private String executeVerified(PhoneAccessService access, String action, JSONObject a,
                                   int index, String text, String beforeScreen,
                                   String beforePkg, String targetLabel, String reason,
                                   int boundsCx, int boundsCy) {
        boolean downloadish = isDownloadish(targetLabel + " " + reason + " " + text);
        String friendlyTarget = friendlyLabel(targetLabel);
        if (friendlyTarget.isEmpty()) friendlyTarget = "item";
        String result = execute(access, action, a, index, text);
        if (result.startsWith("FAILED")) return result;
        boolean installish = (targetLabel + " " + reason).toLowerCase(Locale.US)
            .contains("install");
        // v3.25: poll for the change instead of a fixed 1s sleep —
        // most taps land in ~250ms, so steps finish sooner.
        String after = beforeScreen; String afterPkg = beforePkg;
        boolean scrollAction = action.startsWith("scroll") || action.equals("swipe");
        long waitMs = installish ? 1800 : downloadish ? 4000 : scrollAction ? 450 : 700;
        long deadline = System.currentTimeMillis() + waitMs;
        while (true) {
            sleep(scrollAction ? 60 : 120);
            after = access.snapshot();
            afterPkg = access.foregroundPackage();
            if (after.hashCode() != beforeScreen.hashCode()
                    || (afterPkg != null && !afterPkg.equals(beforePkg))
                    || (installish && playStoreInstalling(after))) break;
            if (System.currentTimeMillis() >= deadline) break;
        }
        boolean changed = after.hashCode() != beforeScreen.hashCode()
            || (afterPkg != null && !afterPkg.equals(beforePkg))
            || (installish && playStoreInstalling(after));
        boolean scrollLike = action.equals("scroll") || action.equals("swipe")
            || action.equals("scroll_down") || action.equals("scroll_up")
            || action.equals("scroll_left") || action.equals("scroll_right");
        if (scrollLike && looksLikeRefresh(after) && !looksLikeRefresh(beforeScreen))
            return "FAILED " + action + ": pull-to-refresh detected (page reloading) — "
                + "the finger pulled DOWN from the top. To see content below use "
                + "action=scroll_down (finger swipes UP); do NOT repeat a downward pull.";
        if (changed) return result + " — screen changed ✓";
        if (scrollLike && !action.equals("swipe") && !accessibilityOnly(currentTask)) {
            // v3.0: scroll did not move — one longer swipe, then verify again.
            String dir = action.startsWith("scroll_") ? action.substring(7)
                : PhoneAccessService.normalizeContentDirection(text.isEmpty() ? "down" : text);
            log("ℹ️ The screen did not move on scroll — trying again with a longer swipe…");
            setOverlayVisible(false);
            boolean ok;
            try { ok = access.scrollContent(dir, 1.5f); }
            finally { setOverlayVisible(true); }
            if (ok) {
                sleep(350);
                String afterS = access.snapshot();
                if (afterS.hashCode() != beforeScreen.hashCode()
                        && !looksLikeRefresh(afterS))
                    return result + " (longer swipe) — screen changed ✓";
            }
            return "FAILED " + action + ": screen did not move even after a longer "
                + "swipe. Content may already be at the end, or this area does not "
                + "scroll that way. Try the opposite direction, a coordinate swipe "
                + "on the content area, or tap the target directly.";
        }

        boolean clickLike = action.equals("click") || action.equals("long_click")
            || action.equals("tap");
        if (clickLike && index >= 0 && result.contains("via node")
                && !accessibilityOnly(currentTask)) {
            // Node said yes, nothing happened: real finger tap at bounds centre.
            log("ℹ️ The node click did not change the screen — trying a gesture tap at the bounds centre…");
            setOverlayVisible(false);
            String m;
            try {
                // Tap the ORIGINAL element bounds centre captured before the
                // action (the verify snapshot rebuilt the element list, so
                // indices may have shifted — bounds are the stable target).
                int cx = boundsCx, cy = boundsCy;
                if (cx <= 0 || cy <= 0) { cx = (int) a.optDouble("x"); cy = (int) a.optDouble("y"); }
                m = (cx > 0 && cy > 0 && access.tap(cx, cy,
                        action.equals("long_click") ? 650 : 50)) ? "gesture" : "failed";
            } finally {
                setOverlayVisible(true);
            }
            if (!"failed".equals(m)) {
                // v3.37: poll for the change instead of a fixed sleep.
                long dl2 = System.currentTimeMillis()
                    + (installish ? 1800 : downloadish ? 4000 : 900);
                String after2 = beforeScreen;
                while (true) {
                    sleep(120);
                    after2 = access.snapshot();
                    if (after2.hashCode() != beforeScreen.hashCode()
                            || System.currentTimeMillis() >= dl2) break;
                }
                String pkg2 = access.foregroundPackage();
                if (after2.hashCode() != beforeScreen.hashCode()
                        || (pkg2 != null && !pkg2.equals(beforePkg))
                        || (installish && playStoreInstalling(after2)))
                    return "clicked [" + index + "] via gesture fallback (short tap, "
                        + "exact centre) — screen changed ✓"
                        + (installish && playStoreInstalling(after2)
                            ? " Installing/Open is visible." : "");
            }
            return "FAILED " + action + " [" + index + "] \"" + clip(friendlyTarget)
                + "\": node click AND gesture tap both left the screen unchanged. "
                + "Do NOT repeat this click; try tap with different coordinates, "
                + "a different element, scroll, back"
                + (downloadish ? ", or notifications to check download progress" : "") + ".";
        }
        if (clickLike || scrollLike || action.equals("adjust")
                || action.equals("open_app") || action.equals("back")
                || action.equals("home") || action.equals("type")
                || action.equals("type_keyboard") || action.equals("ime_action")
                || action.equals("key_event")) {
            return "FAILED " + action + (index >= 0 ? " [" + index + "]" : "")
                + " \"" + clip(friendlyTarget) + "\": screen unchanged after the action. "
                + "Do NOT repeat it identically; try tap coordinates, a different "
                + "element, scroll or back"
                + (downloadish ? ", or notifications to check download progress" : "") + ".";
        }
        return result + " — screen unchanged (ok for this action)";
    }

    private boolean looksLikeRefresh(String screen) {
        if (screen == null) return false;
        String s = screen.toLowerCase(Locale.US);
        return s.contains("refreshing") || s.contains("pull to refresh")
            || s.contains("release to refresh");
    }

    private boolean isBanking(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.US);
        if (p.equals(getPackageName())) return false;
        for (String b : BANKING) if (p.contains(b)) return true;
        return false;
    }

    // ---------- overlay UI ----------

    private WindowManager.LayoutParams overlayParams(int gravity, int y) {
        int type = Build.VERSION.SDK_INT >= 26
            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lp.gravity = gravity;
        lp.y = y;
        return lp;
    }

    /**
     * Running-task overlay (v2.4): full glass panel that collapses to a
     * small round Gemini-style orb on tap; tap orb to expand again. Both
     * states drag anywhere on screen (orb snaps to nearest edge), and the
     * position + collapsed state are remembered across tasks.
     */
    private void showOverlay(String status) {
        if (hardStopped || stopRequested) return;
        if (!Settings.canDrawOverlays(this)) { log("ℹ️ No overlay permission — the agent will run, but Stop must be tapped in the notification; any confirmation will be rejected for safety."); return; }
        main.post(() -> {
            if (hardStopped || stopRequested) return;
            try {
                removeOverlay();
                if (prefs == null) prefs = new Prefs(this);
                wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                int screenW = getResources().getDisplayMetrics().widthPixels;
                int screenH = getResources().getDisplayMetrics().heightPixels;

                LinearLayout panel = new LinearLayout(this);
                panel.setOrientation(LinearLayout.VERTICAL);
                panel.setBackground(Ui.surface(this, 18)); panel.setElevation(Ui.dp(this, 12));
                int pad = Ui.dp(this, 14);
                panel.setPadding(pad, pad, pad, pad);
                overlayText = Ui.text(this, status, 14, Ui.TEXT, true);
                panel.addView(overlayText);
                TextView collapseHint = Ui.text(this, "Tap panel = small orb · double-tap orb = voice command · drag = move",
                    11, Ui.FAINT, false);
                panel.addView(collapseHint);
                android.widget.FrameLayout track = new android.widget.FrameLayout(this);
                android.graphics.drawable.GradientDrawable trackBg = new android.graphics.drawable.GradientDrawable();
                trackBg.setColor(Color.argb(60, 255, 255, 255));
                trackBg.setCornerRadius(Ui.dp(this, 999));
                track.setBackground(trackBg);
                overlayProgressFill = new View(this);
                overlayProgressFill.setBackground(Ui.accentBg(this));
                track.addView(overlayProgressFill, new android.widget.FrameLayout.LayoutParams(0, Ui.dp(this, 7)));
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 7));
                tlp.setMargins(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
                panel.addView(track, tlp);
                overlayStepBox = new LinearLayout(this);
                overlayStepBox.setOrientation(LinearLayout.VERTICAL);
                panel.addView(overlayStepBox);
                LinearLayout btns = new LinearLayout(this);
                btns.setOrientation(LinearLayout.HORIZONTAL);
                overlayPauseBtn = Ui.button(this, paused ? "Resume" : "Pause", false);
                overlayPauseBtn.setSingleLine(true);
                overlayPauseBtn.setOnClickListener(v -> {
                    paused = !paused;
                    overlayPauseBtn.setText(paused ? "Resume" : "Pause");
                    log(paused ? "⏸ Paused." : "▶️ Resumed.");
                    if (overlayText != null && paused) overlayText.setText("Paused");
                });
                Button stop = Ui.button(this, "Stop", false);
                stop.setSingleLine(true);
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setColor(Color.WHITE);
                bg.setCornerRadius(Ui.dp(this, 18));
                stop.setBackground(bg);
                stop.setTextColor(Color.BLACK);
                stop.setOnClickListener(v -> stopAllNow("overlay Stop button"));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f);
                blp.setMargins(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), 0);
                // v3.29: no Command button / no tap-hold (Walid) — voice
                // extra command = double-tap collapsed orb, speak.
                overlayMicBtn = null;
                btns.addView(overlayPauseBtn, blp);
                btns.addView(stop, blp);
                panel.addView(btns);
                overlayPanel = panel;

                // Collapsed orb: round glowing ball + short summary pill beside
                // it (flips side near screen edge). Tap = expand, drag = move.
                overlayOrb = new OrbView(this);
                overlayOrb.setVoiceState(2);
                overlayOrb.setFixedSizeDp(44);
                int orbSize = Ui.dp(this, 44);
                overlaySummary = Ui.text(this,
                    overlaySummaryText.isEmpty() ? shortSummary(status) : overlaySummaryText,
                    12.5f, Ui.TEXT, true);
                overlaySummary.setSingleLine(true);
                overlaySummary.setEllipsize(android.text.TextUtils.TruncateAt.END);
                overlaySummary.setMaxWidth(Ui.dp(this, 168));
                overlaySummary.setBackground(Ui.surface(this, 999));
                overlaySummary.setPadding(Ui.dp(this, 12), Ui.dp(this, 7),
                    Ui.dp(this, 12), Ui.dp(this, 7));
                overlayOrbRow = new LinearLayout(this);
                overlayOrbRow.setOrientation(LinearLayout.HORIZONTAL);
                overlayOrbRow.setGravity(Gravity.CENTER_VERTICAL);
                overlayOrbRow.addView(overlayOrb,
                    new LinearLayout.LayoutParams(orbSize, orbSize));
                LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(-2, -2);
                sumLp.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
                overlayOrbRow.addView(overlaySummary, sumLp);

                android.widget.FrameLayout root = new android.widget.FrameLayout(this);
                root.addView(panel, new android.widget.FrameLayout.LayoutParams(
                    (int) (screenW * 0.9), -2));
                root.addView(overlayOrbRow, new android.widget.FrameLayout.LayoutParams(-2, orbSize));
                overlayView = root;

                overlayCollapsed = prefs.overlayCollapsed();
                WindowManager.LayoutParams lp = overlayParams(Gravity.TOP | Gravity.START, 0);
                overlayLp = lp;
                applyOverlayCollapsed(false);
                int savedX = prefs.overlayX(), savedY = prefs.overlayY();
                if (savedX >= 0 && savedY >= 0) { lp.x = savedX; lp.y = savedY; }
                else {
                    lp.x = overlayCollapsed ? screenW - collapsedWidth(screenW) - Ui.dp(this, 8)
                                            : (int) (screenW * 0.05);
                    lp.y = Ui.dp(this, 36);
                }
                clampOverlay(lp, screenW, screenH);
                attachOverlayTouch(panel, lp, screenW, screenH, true);
                attachOverlayTouch(overlayOrbRow, lp, screenW, screenH, false);
                wm.addView(root, lp);
                root.setAlpha(0f);
                root.animate().alpha(1f).setDuration(Ui.dur(320)).start();
                refreshOverlaySteps();
            } catch (Exception e) {
                log("ℹ️ Could not show the overlay: " + e.getMessage());
            }
        });
    }

    private int collapsedWidth(int screenW) {
        return Math.min(screenW - Ui.dp(this, 16), Ui.dp(this, 230));
    }

    /** Short live action words for the pill beside the orb:
     *  "Opening YouTube…", "Tapping Search…", "Typing Alfaz…", "Waiting…" */
    /** v3.36: strip raw Android class names from user-facing text. */
    private static String friendlyLabel(String s) {
        if (s == null) return "";
        String out = s.trim()
            .replaceAll("(?i)android\\.(view|widget|app|content)\\.[A-Za-z0-9_.$]+", "item")
            .replaceAll("(?i)\\b[A-Za-z]+(\\.[A-Za-z]+){2,}\\b", "item");
        return out.equalsIgnoreCase("item") ? "" : out;
    }

    private String actionSummary(String action, String text, String app,
                                 String target, String reason) {
        target = friendlyLabel(target);
        reason = friendlyLabel(reason);
        String a = action == null ? "" : action.toLowerCase(Locale.US);
        String obj = "";
        switch (a) {
            case "open_app": obj = firstNonEmpty(app, text, target); return "Opening " + clipShort(obj, 22) + "…";
            case "click": case "tap": case "long_click":
                obj = firstNonEmpty(target, reason);
                return obj.isEmpty() ? "Tapping…" : "Tapping " + clipShort(obj, 22) + "…";
            case "type": case "type_keyboard":
                return text == null || text.isEmpty() ? "Typing…"
                    : "Typing " + clipShort(text, 22) + "…";
            case "ime_action": case "key_event": {
                String k = text == null || text.isEmpty() ? "enter" : text.trim();
                return "search".equalsIgnoreCase(k) ? "Searching…" : "Pressing " + k + "…";
            }
            case "clear_text": return "Clearing text…";
            case "scroll_down": return "Scrolling down…";
            case "scroll_up": return "Scrolling up…";
            case "scroll_left": return "Scrolling left…";
            case "scroll_right": return "Scrolling right…";
            case "scroll": case "swipe": return "Scrolling…";
            case "wait": return "Waiting…";
            case "back": return "Going back…";
            case "home": return "Going home…";
            case "recents": return "Opening recents…";
            case "notifications": return "Checking notifications…";
            case "ask_user": return "Asking you…";
            case "confirm": return "Waiting for approval…";
            case "done": return "Done ✓";
            case "input": return text == null || text.isEmpty() ? "Typing…"
                    : "Typing " + clipShort(text, 22) + "…";
            default:
                return reason == null || reason.isEmpty() ? "Working…"
                    : clipShort(reason, 34) + "…";
        }
    }
    private static String firstNonEmpty(String... vals) {
        for (String v : vals) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }
    private static String clipShort(String v, int max) {
        v = v == null ? "" : v.replace('\n', ' ').trim();
        return v.length() > max ? v.substring(0, max - 1).trim() + "…" : v;
    }

    private String shortSummary(String status) {
        String t = status == null ? "" : status.trim();
        String low = t.toLowerCase(Locale.US);
        if (low.contains("reading the screen") || low.contains("screen porchhi") || low.contains("screen porchi"))
            return "Reading screen…";
        if (low.startsWith("step") && !lastActionSummary.isEmpty())
            return lastActionSummary;
        if (low.contains("extra command")) return "Got the extra command…";
        if (low.contains("listening") || low.contains("shunchi") || low.contains("likhtechi")) return "Listening…";
        if (low.contains("done")) return "Done ✓";
        if (low.contains("paused")) return "Paused";
        if (low.contains("starting") || low.contains("shuru")) return "Starting…";
        int dash = t.indexOf(" — ");
        if (dash >= 0 && low.startsWith("step")) t = t.substring(dash + 3);
        t = t.replaceAll("^[\\p{So}\\p{Sk}️⏹⏸▶🎙🎉🔵▣✓✕◐○\\s]+", "").trim();
        if (t.isEmpty() && currentTask != null && !currentTask.isEmpty()) t = currentTask;
        if (t.length() > 36) t = t.substring(0, 35).trim() + "…";
        return t.isEmpty() ? "Working…" : t;
    }

    private void applyOverlayCollapsed(boolean animate) {
        if (overlayPanel == null || overlayOrbRow == null || overlayLp == null) return;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        overlayPanel.setVisibility(overlayCollapsed ? View.GONE : View.VISIBLE);
        overlayOrbRow.setVisibility(overlayCollapsed ? View.VISIBLE : View.GONE);
        overlayLp.width = overlayCollapsed ? collapsedWidth(screenW) : (int) (screenW * 0.9);
        overlayLp.height = overlayCollapsed ? Ui.dp(this, 44)
            : WindowManager.LayoutParams.WRAP_CONTENT;
        clampOverlay(overlayLp, screenW, screenH);
        if (overlayCollapsed) flipSummarySide(screenW);
        try { if (wm != null && overlayView != null) wm.updateViewLayout(overlayView, overlayLp); }
        catch (Exception ignored) {}
        if (prefs != null) prefs.setOverlayPos(overlayLp.x, overlayLp.y, overlayCollapsed);
    }

    /** Summary pill on the side away from the nearest screen edge: orb near
     *  the right edge -> pill on its left, and vice versa. Never clipped
     *  because the whole row is clamped inside the screen. */
    private void flipSummarySide(int screenW) {
        if (overlayOrbRow == null || overlayOrb == null || overlaySummary == null) return;
        boolean pillLeft = overlayLp.x + collapsedWidth(screenW) / 2 > screenW / 2;
        boolean currentlyLeft = overlayOrbRow.getChildCount() > 0
            && overlayOrbRow.getChildAt(0) == overlaySummary;
        if (pillLeft == currentlyLeft) return;
        overlayOrbRow.removeAllViews();
        int orbSize = Ui.dp(this, 44);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(-2, -2);
        sumLp.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        if (pillLeft) {
            overlayOrbRow.addView(overlaySummary, sumLp);
            overlayOrbRow.addView(overlayOrb, new LinearLayout.LayoutParams(orbSize, orbSize));
            overlayOrbRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        } else {
            overlayOrbRow.addView(overlayOrb, new LinearLayout.LayoutParams(orbSize, orbSize));
            overlayOrbRow.addView(overlaySummary, sumLp);
            overlayOrbRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        }
    }

    private void clampOverlay(WindowManager.LayoutParams lp, int screenW, int screenH) {
        int w = overlayCollapsed ? collapsedWidth(screenW) : (int) (screenW * 0.9);
        lp.x = Math.max(0, Math.min(lp.x, Math.max(0, screenW - w)));
        lp.y = Math.max(0, Math.min(lp.y, Math.max(0, screenH - Ui.dp(this, 80))));
    }

    /** Drag anywhere; a clean tap (little movement) toggles panel <-> orb. */
    private void attachOverlayTouch(View view, WindowManager.LayoutParams lp,
                                    int screenW, int screenH, boolean isPanel) {
        final int[] startXY = new int[2];
        final float[] startTouch = new float[2];
        final long[] downAt = new long[1];
        final boolean[] dragged = new boolean[1];
        view.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    startXY[0] = lp.x; startXY[1] = lp.y;
                    startTouch[0] = e.getRawX(); startTouch[1] = e.getRawY();
                    downAt[0] = System.currentTimeMillis();
                    dragged[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - startTouch[0];
                    float dy = e.getRawY() - startTouch[1];
                    if (Math.abs(dx) > Ui.dp(this, 8) || Math.abs(dy) > Ui.dp(this, 8)) {
                        dragged[0] = true;
                    }
                    if (dragged[0]) {
                        lp.x = startXY[0] + (int) dx;
                        lp.y = startXY[1] + (int) dy;
                        clampOverlay(lp, screenW, screenH);
                        if (overlayCollapsed) flipSummarySide(screenW);
                        try { wm.updateViewLayout(overlayView, lp); } catch (Exception ignored) {}
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!dragged[0] && System.currentTimeMillis() - downAt[0] < 400
                            && e.getAction() == MotionEvent.ACTION_UP) {
                        { // v3.30 double-tap panel OR orb
                            long now = System.currentTimeMillis();
                            if (now - lastOrbTapAt <= 650) {
                                // v3.29: double-tap orb = voice extra command.
                                lastOrbTapAt = 0;
                                if (orbSingleTapRunnable != null)
                                    main.removeCallbacks(orbSingleTapRunnable);
                                if (overlayRecording) stopOrbCommand();
                                else startOrbCommand();
                            } else {
                                lastOrbTapAt = now;
                                if (orbSingleTapRunnable != null)
                                    main.removeCallbacks(orbSingleTapRunnable);
                                orbSingleTapRunnable = () -> {
                                    if (overlayRecording) return;
                                    overlayCollapsed = isPanel ? true : false;
                                    clampOverlay(lp, screenW, screenH);
                                    applyOverlayCollapsed(true);
                                    log(isPanel ? "🔵 Overlay collapsed to an orb — double-tap for voice." : "▣ Overlay panel opened.");
                                };
                                main.postDelayed(orbSingleTapRunnable, 680);
                            }
                            return true;
                        }
                    } else if (dragged[0]) {
                        if (overlayCollapsed) {
                            // Edge snap for the orb.
                            int w = collapsedWidth(screenW);
                            lp.x = (lp.x + w / 2 < screenW / 2)
                                ? Ui.dp(this, 8) : screenW - w - Ui.dp(this, 8);
                            flipSummarySide(screenW);
                            try { wm.updateViewLayout(overlayView, lp); } catch (Exception ignored) {}
                        }
                        clampOverlay(lp, screenW, screenH);
                        if (prefs != null)
                            prefs.setOverlayPos(lp.x, lp.y, overlayCollapsed);
                    }
                    return true;
                default: return false;
            }
        });
    }

    /**
     * Overlay 🎙 Command (v2.4): record -> Gemini Banglish transcription ->
     * inject as an extra/helper command into the running task. The agent
     * re-plans with it on the next step. Not a pause/stop keyword listener.
     */
    /** v3.29 orb double-tap voice command start. */
    private void startOrbCommand() {
        if (overlayRecording) return;
        extraInterrupt = true; paused = true; // interrupt immediately
        log("🎙 Orb double-tapped — task paused, listening for extra command…");
        updateOverlay("🎙 Listening… speak the extra command");
        if (overlayOrb != null) overlayOrb.setVoiceState(1);
        recordOverlayCommand();
    }

    /** v3.29 manual stop (double-tap again): transcribe + inject. */
    private void stopOrbCommand() {
        if (overlayRecorder != null && overlayRecorder.isRecording())
            overlayRecorder.stop();
        if (overlayOrb != null) overlayOrb.setVoiceState(2);
    }

    private void recordOverlayCommand() {
        if (overlayRecording) {
            if (overlayRecorder != null && overlayRecorder.isRecording()) overlayRecorder.stop();
            return;
        }
        if (!micGranted()) {
            extraInterrupt = false; paused = false;
            if (overlayOrb != null) overlayOrb.setVoiceState(2);
            log("🎙 Microphone permission is needed — opening the app; please grant it.");
            Intent i = new Intent(this, MainActivity.class)
                .putExtra("request_mic", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        }
        if (voiceOn) turnVoiceOff(); // avoid mic conflict with recognizer loop
        WakeWordService.pauseForMic();
        overlayRecording = true;
        refreshOverlayMic();
        updateOverlay("🎙 Listening… speak, then pause to send");
        overlayRecorder = new AudioRecorder();
        boolean ok = overlayRecorder.start(this, new AudioRecorder.Listener() {
            @Override public void onLevel(float level, long elapsedMs) {
                if (overlayOrb != null) overlayOrb.setLevel(level * 10f);
            }
            @Override public void onStopped(java.io.File file, long elapsedMs, String reason) {
                updateOverlay("🎙 Transcribing… (Gemini transcription)");
                new Thread(() -> {
                    String text = null, error = null;
                    try {
                        text = new LlmClient(prefs).transcribeAudio(file);
                    } catch (Exception e) {
                        error = e.getMessage();
                    } finally {
                        file.delete();
                    }
                    overlayRecording = false;
                    extraInterrupt = false;
                    main.post(() -> {
                        refreshOverlayMic();
                        if (overlayOrb != null) overlayOrb.setVoiceState(2);
                    });
                    if (text != null && !text.trim().isEmpty()) {
                        String cmd = text.trim();
                        extraCommands.offer(cmd);
                        log("🎙 Extra command (text): " + cmd);
                        recordStep("🎙 Extra command: " + clip(cmd), "done");
                        updateOverlay("🎙 Extra command: " + clip(cmd));
                        if (paused) { paused = false; log("▶️ Resumed after the extra command."); }
                    } else {
                        paused = false;
                        log("🎙 The command was not understood" + (error != null ? ": " + error : "."));
                        updateOverlay("🎙 The command was not understood — try again");
                    }
                }, "tappilot-overlay-command").start();
            }
            @Override public void onError(String msg) {
                overlayRecording = false;
                // v3.31: a failed voice capture must not hang the task —
                // clear the interrupt and resume the main task normally.
                extraInterrupt = false; paused = false;
                if (overlayOrb != null) overlayOrb.setVoiceState(2);
                refreshOverlayMic();
                log("🎙 " + msg);
                updateOverlay("🎙 " + msg);
            }
        }, 1200, 1800, 60000, 8000); // v3.29 double-tap: speech-end silence auto-stop
        if (!ok) { overlayRecording = false; extraInterrupt = false; paused = false; refreshOverlayMic(); }
    }

    private void refreshOverlaySteps() {
        main.post(() -> {
            if (overlayStepBox == null) return;
            overlayStepBox.removeAllViews();
            List<String[]> copy;
            synchronized (overlaySteps) { copy = new ArrayList<>(overlaySteps); }
            int from = Math.max(0, copy.size() - 6);
            for (int i = from; i < copy.size(); i++) {
                String[] st = copy.get(i);
                String glyph; int color;
                switch (st[1]) {
                    case "done": glyph = "✓"; color = Ui.OK; break;
                    case "running": glyph = "◐"; color = Ui.VIOLET; break;
                    case "failed": glyph = "✕"; color = Ui.DANGER; break;
                    default: glyph = "○"; color = Ui.MUTED; break;
                }
                TextView row = Ui.text(this, glyph + "  " + st[0], 13,
                    "running".equals(st[1]) ? Ui.TEXT : Ui.MUTED, "running".equals(st[1]));
                row.setMaxLines(1);
                row.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
                overlayStepBox.addView(row);
            }
            if (overlayProgressFill != null && overlayStepBox.getWidth() > 0) {
                int trackW = overlayStepBox.getWidth();
                int done = 0;
                for (String[] st : copy) if ("done".equals(st[1])) done++;
                float frac = progressTotal <= 0
                    ? Math.min(0.95f, progressStep / (progressStep + 8f)) // unlimited: asymptotic
                    : Math.min(1f, Math.max(progressStep, done) / (float) progressTotal);
                android.widget.FrameLayout.LayoutParams flp =
                    (android.widget.FrameLayout.LayoutParams) overlayProgressFill.getLayoutParams();
                flp.width = Math.max(Ui.dp(this, 10), (int) (trackW * frac));
                flp.height = Ui.dp(this, 7);
                overlayProgressFill.setLayoutParams(flp);
            }
        });
    }

    private void updateOverlay(String statusIn) {
        final String status = friendlyLabel(statusIn);
        if (hardStopped) return;
        overlaySummaryText = shortSummary(status);
        main.post(() -> {
            if (overlayText != null && !paused) overlayText.setText(status);
            if (overlaySummary != null) overlaySummary.setText(overlaySummaryText);
        });
        refreshOverlaySteps();
        updateNotification(status);
    }

    private void removeOverlay() {
        if (overlayRecorder != null) { overlayRecorder.cancel(); overlayRecorder = null; }
        overlayRecording = false;
        // v3.31: cancel() fires no callback, so clear the voice interrupt
        // here or the task hangs in waitWhilePaused forever.
        extraInterrupt = false; paused = false;
        try { if (wm != null && overlayView != null) wm.removeView(overlayView); } catch (Exception ignored) {}
        overlayView = null; overlayText = null; overlayStepBox = null;
        overlayProgressFill = null; overlayPauseBtn = null; overlayMicBtn = null;
        overlayPanel = null; overlayOrb = null; overlayOrbRow = null;
        overlaySummary = null; overlayLp = null;
    }

    private void refreshOverlayMic() {
        main.post(() -> {
            if (overlayMicBtn != null)
                overlayMicBtn.setText(overlayRecording ? "⏹ Stop" : "🎙 Command");
        });
    }

    private void removeDialog() {
        try { if (wm != null && dialogView != null) wm.removeView(dialogView); } catch (Exception ignored) {}
        dialogView = null;
    }

    /** v3.35 completion approval (Walid's solution to the verify loop):
     *  when the work looks complete but is NOT 100% proven, pause and ask
     *  the user on screen instead of looping back/scroll/checking.
     *  Returns 1 = Yes finish now, 0 = No continue the task,
     *  -1 = no answer in time / cannot show / stopped (caller stops the
     *  task WITHOUT marking it verified, so the loop can never resume).
     *  Countdown is 10s (3s is too short to read + tap); buttons work
     *  immediately, voice yes/no also works when voice mode is on. */
    private int askCompletionApproval(String evidence, double confidence) {
        if (hardStopped || stopRequested) return -1;
        boolean canOverlay = Settings.canDrawOverlays(this);
        if (!canOverlay && !voiceOn) {
            log("⚠️ Completion approval could not be shown (no overlay "
                + "permission) — stopping instead of looping.");
            return -1;
        }
        final int seconds = 10;
        String confTxt = confidence >= 0
            ? " (~" + Math.round(confidence * 100) + "% sure)" : "";
        String body = "Kaj ta mone hocche complete hoye geche" + confTxt
            + ", kintu 100% sure na.\n\n"
            + (evidence == null ? "" : clip(evidence) + "\n\n")
            + "Shesh korbo?\nYes = ekhanei stop · No = kaj continue koro";
        log("❓ Completion approval: " + clip(evidence) + confTxt);
        updateOverlay("❓ Kaj shesh korbo? Yes / No");
        final CountDownLatch latch = new CountDownLatch(1);
        final int[] result = {-1};
        final boolean[] answered = {false};
        if (voiceOn && voice != null) {
            voice.setPending(VoiceController.PENDING_CONFIRM, answer -> {
                if ("yes".equals(answer)) result[0] = 1;
                else if ("no".equals(answer)) result[0] = 0;
                else return;
                answered[0] = true;
                log("🎙 Voice answer: " + answer);
                main.post(this::removeDialog);
                latch.countDown();
            });
            voice().speakConfirm("Kaj ta mone hocche complete. Shesh korbo? "
                + "Say yes or no.");
        }
        if (canOverlay) main.post(() -> {
            try {
                removeDialog();
                wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                        new int[]{Color.parseColor("#262626"),
                            Color.parseColor("#0A0A0A")});
                bg.setCornerRadius(Ui.dp(this, 18));
                bg.setStroke(Ui.dp(this, 1), Color.argb(90, 255, 255, 255));
                card.setBackground(bg);
                int pad = Ui.dp(this, 18);
                card.setPadding(pad, pad, pad, pad);
                card.addView(Ui.text(this, "✅ Kaj ta ki shesh korbo?",
                    19, Ui.TEXT, true));
                TextView b = Ui.text(this, body, 15, Ui.MUTED, false);
                LinearLayout.LayoutParams blp =
                    new LinearLayout.LayoutParams(-1, -2);
                blp.setMargins(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
                card.addView(b, blp);
                TextView count = Ui.text(this,
                    "⏳ " + seconds + "s — answer na dile loop bondho korte "
                    + "task stop hobe (verified bola hobe na)",
                    13, Ui.OK, true);
                card.addView(count);
                // Live countdown label; worker thread enforces deadline.
                for (int i = 1; i <= seconds; i++) {
                    final int left = seconds - i;
                    main.postDelayed(() -> {
                        if (!answered[0] && dialogView == card)
                            count.setText(left > 0
                                ? "⏳ " + left + "s — answer na dile loop "
                                    + "bondho korte task stop hobe "
                                    + "(verified bola hobe na)"
                                : "⏳ Time shesh — task stop hocche");
                    }, i * 1000L);
                }
                Button yes = Ui.button(this, "Yes — shesh koro", true);
                Button no = Ui.button(this, "No — continue koro", false);
                yes.setOnClickListener(v -> {
                    result[0] = 1; answered[0] = true;
                    if (voice != null) voice.clearPending();
                    removeDialog(); latch.countDown();
                });
                no.setOnClickListener(v -> {
                    result[0] = 0; answered[0] = true;
                    if (voice != null) voice.clearPending();
                    removeDialog(); latch.countDown();
                });
                card.addView(yes);
                card.addView(no);
                dialogView = card;
                WindowManager.LayoutParams lp = overlayParams(Gravity.CENTER, 0);
                lp.width = (int) (getResources().getDisplayMetrics()
                    .widthPixels * 0.88);
                lp.flags = 0; // focusable so buttons reliably receive taps
                wm.addView(card, lp);
            } catch (Exception e) {
                log("⚠️ Completion approval overlay error: " + e.getMessage());
                if (!voiceOn) latch.countDown();
            }
        });
        try {
            long deadline = System.currentTimeMillis() + seconds * 1000L;
            while (System.currentTimeMillis() < deadline) {
                if (latch.await(200, TimeUnit.MILLISECONDS)) break;
                if (stopRequested || hardStopped) {
                    if (voice != null) voice.clearPending();
                    main.post(this::removeDialog);
                    return -1;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (voice != null) voice.clearPending();
            main.post(this::removeDialog);
            return -1;
        }
        if (voice != null) voice.clearPending();
        main.post(this::removeDialog);
        if (!answered[0])
            log("⏳ Completion approval: no answer in " + seconds + "s.");
        return answered[0] ? result[0] : -1;
    }

    /** Blocking confirmation / question overlay. Returns true = approve/continue.
     *  Falls back to a log + auto-reject when overlay permission is missing
     *  (never silently approve a risky action). */
    private boolean askOverlay(String title, String body, String okLabel, String cancelLabel) {
        return askOverlay(VoiceController.PENDING_CONFIRM, title, body, okLabel, cancelLabel);
    }

    /** Blocking confirmation / question. Overlay buttons AND (voice mode on)
     *  a spoken yes/no both work; a spoken yes counts only for this pending
     *  prompt. No overlay + no voice -> auto-reject (never silently approve).
     *  No overlay + voice -> spoken prompt alone can approve. */
    private boolean askOverlay(int kind, String title, String body,
                               String okLabel, String cancelLabel) {
        if (hardStopped || stopRequested) return false;
        boolean canOverlay = Settings.canDrawOverlays(this);
        if (!canOverlay && !voiceOn) {
            log("⚠️ The confirmation could not be shown because there is no overlay permission — rejected for safety: " + title);
            return false;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] result = {false};
        if (voiceOn && voice != null) {
            voice.setPending(kind, answer -> {
                if ("yes".equals(answer)) result[0] = true;
                else if ("no".equals(answer)) result[0] = false;
                else { result[0] = true; voiceAnswer = answer; }
                log("🎙 Voice answer: " + answer);
                main.post(this::removeDialog);
                latch.countDown();
            });
            String spoken = title + ". " + body + (kind == VoiceController.PENDING_QUESTION
                ? " Say your answer, or say yes or no."
                : " Say yes or no.");
            voice().speakConfirm(spoken); // spoken only if toggle ON (default off)
        } else if (prefs != null && prefs.spokenConfirm()) {
            voice().speakConfirm(title + ". " + body);
        }
        if (canOverlay) main.post(() -> {
            try {
                removeDialog();
                wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    new int[]{Color.parseColor("#262626"), Color.parseColor("#0A0A0A")});
                bg.setCornerRadius(Ui.dp(this, 18));
                bg.setStroke(Ui.dp(this, 1), Color.argb(90, 255, 255, 255));
                card.setBackground(bg);
                int p = Ui.dp(this, 18);
                card.setPadding(p, p, p, p);
                card.addView(Ui.text(this, title, 18, Ui.TEXT, true));
                TextView b = Ui.text(this, body, 15, Ui.MUTED, false);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
                blp.setMargins(0, Ui.dp(this, 10), 0, Ui.dp(this, 6));
                card.addView(b, blp);
                if (voiceOn) {
                    TextView vh = Ui.text(this, "🎙 You can also say yes / no out loud", 13, Ui.OK, true);
                    card.addView(vh);
                }
                Button ok = Ui.button(this, okLabel, true);
                Button cancel = Ui.button(this, cancelLabel, false);
                ok.setOnClickListener(v -> {
                    result[0] = true;
                    if (voice != null) voice.clearPending();
                    removeDialog(); latch.countDown();
                });
                cancel.setOnClickListener(v -> {
                    result[0] = false;
                    if (voice != null) voice.clearPending();
                    removeDialog(); latch.countDown();
                });
                card.addView(ok);
                card.addView(cancel);
                dialogView = card;
                WindowManager.LayoutParams lp = overlayParams(Gravity.CENTER, 0);
                lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.88);
                lp.flags = 0; // focusable so buttons reliably receive taps
                wm.addView(card, lp);
            } catch (Exception e) {
                log("⚠️ Confirmation overlay error: " + e.getMessage());
                if (!voiceOn) latch.countDown();
            }
        });
        try {
            // Wait up to 5 minutes for the user; stop button also releases via poll.
            long deadline = System.currentTimeMillis() + 5 * 60 * 1000;
            while (System.currentTimeMillis() < deadline) {
                if (latch.await(500, TimeUnit.MILLISECONDS)) break;
                if (stopRequested) {
                    if (voice != null) voice.clearPending();
                    main.post(this::removeDialog);
                    return false;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (voice != null) voice.clearPending();
            return false;
        }
        if (voice != null) voice.clearPending();
        return result[0];
    }

    // ---------- notification / log ----------

    private Notification buildNotification(String text) {
        String channel = "phone_agent";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                channel, "TapPilotX", NotificationManager.IMPORTANCE_LOW));
        }
        Intent stopIntent = new Intent(this, AgentService.class).setAction(ACTION_STOP_ALL);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 1, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, channel) : new Notification.Builder(this);
        b.setContentTitle(voiceOn ? "TapPilotX 🎙 Commands on" : "TapPilotX")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPi)
            .setOngoing(true);
        if (voiceOn) {
            Intent voiceOffIntent = new Intent(this, AgentService.class).setAction(ACTION_VOICE_OFF);
            PendingIntent voiceOffPi = PendingIntent.getService(this, 3, voiceOffIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(android.R.drawable.ic_btn_speak_now, "Commands off", voiceOffPi);
        }
        return b.build();
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(1, buildNotification(text));
        } catch (Exception ignored) {}
    }

    public void log(String msg) {
        Intent i = new Intent(BROADCAST_LOG);
        i.setPackage(getPackageName());
        i.putExtra("msg", msg);
        sendBroadcast(i);
    }

    public static void start(Context c, String task) {
        Intent i = new Intent(c, AgentService.class).putExtra(EXTRA_TASK, task);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    /** v3.7: several tasks from one instruction - queue them and run serially.
     *  Dependency: each next task depends on the previous one. */
    public static void startQueue(Context c, java.util.List<String> tasks) {
        if (tasks == null || tasks.isEmpty()) return;
        Prefs p = new Prefs(c);
        long prev = 0;
        for (String t : tasks) prev = Handbook.enqueue(p, t, 0, prev, "");
        JSONObject next = Handbook.nextRunnable(p, "");
        if (next != null && !running) {
            Handbook.updateQueue(p, next.optLong("id"), "RUNNING", null);
            Intent i = new Intent(c, AgentService.class)
                .putExtra(EXTRA_TASK, next.optString("instruction"))
                .putExtra(EXTRA_QUEUE_ID, next.optLong("id"));
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        }
    }
    public static void startFlow(Context c, String flowJson) {
        Intent i = new Intent(c, AgentService.class).putExtra(EXTRA_FLOW, flowJson);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }
    public static void voiceOn(Context c) {
        Intent i = new Intent(c, AgentService.class).setAction(ACTION_VOICE_ON);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }
    public static void voiceOff(Context c) {
        Intent i = new Intent(c, AgentService.class).setAction(ACTION_VOICE_OFF);
        c.startService(i);
    }
    /** Wake-word command: pause/resume/stop while running, else run as task
     *  (replacing the current task if one is running). */
    public static void wakeTask(Context c, String command) {
        String n = VoiceController.normalize(command);
        String act = null;
        if (isStopAllCommand(command) || n.equals("stop all")
                || n.equals("sob bondho") || n.equals("সব বন্ধ")) act = ACTION_STOP_ALL;
        else if (running && (n.equals("pause") || n.equals("thamo") || n.equals("পজ")
                || n.equals("থামো"))) act = ACTION_PAUSE;
        else if (running && (n.equals("resume") || n.equals("chalao") || n.equals("রিজিউম")))
            act = ACTION_RESUME;
        Intent i = new Intent(c, AgentService.class)
            .setAction(act != null ? act : ACTION_WAKE_TASK)
            .putExtra(EXTRA_TASK, command);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }
    public static void stop(Context c) { stopAll(c); }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }


    // ---------- v3.4 mouse cursor + Play Store / YouTube guards ----------

    /** v3.12 small mouse pointer (Walid Option 1): ~8dp white dot + thin
     *  ring at the exact tap point, smooth glide, click ripple, and the
     *  clicked button BLINKS (highlight ring pulse over its bounds).
     *  Full-screen non-touchable overlay; dot centre == tap point. */
    private static class CursorView extends View {
        float density;
        volatile float dotX = -100, dotY = -100;
        volatile long rippleAt = 0;
        volatile long hoverAt = 0;
        volatile long blinkAt = 0;
        volatile Rect highlight = null;
        volatile int wheelDir = 0;
        volatile long wheelUntil = 0;
        CursorView(Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            setWillNotDraw(false);
        }
        float dp(float v) { return v * density; }
        @Override protected void onDraw(Canvas cv) {
            super.onDraw(cv);
            // v3.27 tip alignment: overlay window origin can sit below
            // the status bar, so drawing at absolute dotX/dotY appeared
            // slightly BELOW the real click point. Shift by the window's
            // actual on-screen location so tip == exact tap point.
            int[] loc = new int[2];
            getLocationOnScreen(loc);
            cv.translate(-loc[0], -loc[1]);
            long now = System.currentTimeMillis();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            // v3.25: NO big button blink/highlight. Only a small, light
            // press dip at the mouse tip: tiny ring 3->9dp over 220ms.
            float pressScale = 1f;
            if (now - rippleAt < 220) {
                float t = (now - rippleAt) / 220f;
                pressScale = 1f - 0.18f * (float) Math.sin(t * Math.PI);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.4f));
                p.setColor(Color.argb((int) (200 * (1 - t)), 255, 255, 255));
                cv.drawCircle(dotX, dotY, dp(3 + 6 * t), p);
                postInvalidateDelayed(16);
            }
            // scroll chevrons beside dot
            if (wheelDir != 0 && now < wheelUntil) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(2.2f));
                p.setColor(Color.WHITE);
                float off = ((now / 120) % 3) * dp(3);
                for (int i = 0; i < 2; i++) {
                    float yy = dotY + (wheelDir > 0 ? -dp(10) + i * dp(9) + off
                                                   : dp(10) - i * dp(9) - off);
                    Path ch = new Path();
                    float cxp = dotX + dp(18);
                    if (wheelDir > 0) {
                        ch.moveTo(cxp - dp(6), yy); ch.lineTo(cxp, yy + dp(6));
                        ch.lineTo(cxp + dp(6), yy);
                    } else {
                        ch.moveTo(cxp - dp(6), yy); ch.lineTo(cxp, yy - dp(6));
                        ch.lineTo(cxp + dp(6), yy);
                    }
                    cv.drawPath(ch, p);
                }
                postInvalidateDelayed(50);
            } else if (wheelDir != 0) wheelDir = 0;
            // v3.22 small mouse arrow (smaller than the old cursor);
            // the arrow TIP is the exact tap point.
            Path arrow = new Path();
            float ps = pressScale;
            arrow.moveTo(dotX, dotY);
            arrow.lineTo(dotX, dotY + dp(16 * ps));
            arrow.lineTo(dotX + dp(4.2f * ps), dotY + dp(12.2f * ps));
            arrow.lineTo(dotX + dp(6.6f * ps), dotY + dp(17.5f * ps));
            arrow.lineTo(dotX + dp(9.2f * ps), dotY + dp(16.2f * ps));
            arrow.lineTo(dotX + dp(6.9f * ps), dotY + dp(11.2f * ps));
            arrow.lineTo(dotX + dp(11.5f * ps), dotY + dp(11.2f * ps));
            arrow.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(110, 0, 0, 0));
            cv.save(); cv.translate(dp(1), dp(1.5f)); cv.drawPath(arrow, p); cv.restore();
            p.setColor(Color.WHITE);
            cv.drawPath(arrow, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.1f));
            p.setColor(Color.argb(230, 0, 0, 0));
            cv.drawPath(arrow, p);
            // v3.27: tiny dot exactly at the tip = the real click point.
            p.setStyle(Paint.Style.FILL);
            p.setColor(Color.argb(255, 30, 144, 255));
            cv.drawCircle(dotX, dotY, dp(1.6f), p);
        }
    }

    private void showCursor() {
        if (hardStopped || stopRequested) return;
        if (!Settings.canDrawOverlays(this)) return;
        main.post(() -> {
            if (hardStopped || stopRequested) return;
            try {
                if (cursorView != null) return;
                if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                int screenW = getResources().getDisplayMetrics().widthPixels;
                int screenH = getResources().getDisplayMetrics().heightPixels;
                if (cursorX < 0) { cursorX = screenW / 2f; cursorY = screenH * 0.45f; }
                cursorView = new CursorView(this);
                cursorView.dotX = cursorX; cursorView.dotY = cursorY;
                int size = WindowManager.LayoutParams.MATCH_PARENT;
                int type = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
                cursorLp = new WindowManager.LayoutParams(size, size, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
                cursorLp.gravity = Gravity.TOP | Gravity.START;
                positionCursorWindow();
                wm.addView(cursorView, cursorLp);
                cursorShown = true;
                log("• Mouse pointer on — I will watch the live screen and click the exact target.");
            } catch (Exception e) {
                log("ℹ️ Could not show the mouse pointer: " + e.getMessage());
            }
        });
    }

    private void positionCursorWindow() {
        if (cursorLp == null) return;
        cursorLp.x = 0; cursorLp.y = 0; // fullscreen; dot at cursorX/Y
        if (cursorView != null) { cursorView.dotX = cursorX; cursorView.dotY = cursorY; }
    }

    private void removeCursor() {
        try { if (wm != null && cursorView != null) wm.removeView(cursorView); }
        catch (Exception ignored) {}
        cursorView = null; cursorLp = null; cursorShown = false;
    }

    private void setCursorVisible(boolean visible) {
        final CountDownLatch latch = new CountDownLatch(1);
        main.post(() -> {
            try { if (cursorView != null)
                cursorView.setVisibility(visible ? View.VISIBLE : View.INVISIBLE); }
            catch (Exception ignored) {}
            latch.countDown();
        });
        try { latch.await(400, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!visible) sleep(60);
    }

    /** Smoothly glide the mouse tip to (x,y), hover-confirm, return when there.
     *  Worker-thread blocking (animation on main). No-op without overlay. */
    private void moveCursorTo(float x, float y, String label, boolean confirmHover) {
        if (!Settings.canDrawOverlays(this)) return;
        if (cursorView == null) { showCursor(); sleep(250); }
        if (cursorView == null) return;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        x = Math.max(2, Math.min(screenW - 2, x));
        y = Math.max(2, Math.min(screenH - 2, y));
        float fromX = cursorX, fromY = cursorY;
        double dist = Math.hypot(x - fromX, y - fromY);
        long dur = dist < 8 ? 30 : Math.min(180, Math.max(80, (long) (dist * 0.18))); // v3.37 faster glide
        final float tx = x, ty = y;
        final CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            if (cursorView == null) { done.countDown(); return; }
            cursorView.setVisibility(View.VISIBLE);
            long start = System.currentTimeMillis();
            Runnable[] frame = new Runnable[1];
            frame[0] = () -> {
                if (cursorView == null) { done.countDown(); return; }
                float t = Math.min(1f, (System.currentTimeMillis() - start) / (float) dur);
                float e = 1f - (float) Math.pow(1f - t, 3); // ease-out cubic
                cursorX = fromX + (tx - fromX) * e;
                cursorY = fromY + (ty - fromY) * e;
                positionCursorWindow();
                try { wm.updateViewLayout(cursorView, cursorLp); } catch (Exception ignored) {}
                cursorView.invalidate();
                if (t < 1f) main.postDelayed(frame[0], 16);
                else {
                    cursorX = tx; cursorY = ty;
                    positionCursorWindow();
                    try { wm.updateViewLayout(cursorView, cursorLp); } catch (Exception ignored) {}
                    cursorView.hoverAt = System.currentTimeMillis();
                    cursorView.invalidate();
                    done.countDown();
                }
            };
            main.post(frame[0]);
        });
        try { done.await(dur + 900, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (confirmHover) {
            String friendly = friendlyLabel(label);
            if (!friendly.isEmpty())
                log("• Mouse reached the target: \"" + clip(friendly)
                    + "\" — confirming, then clicking.");
            sleep(25); // brief hover-confirm, then a short click (no hold)
        }
    }

    /** Ripple + button blink for the highlight already set this step
     *  (moveCursorForAction / pre-click fresh verify). Highlight is
     *  cleared at the start of every move, so it can never be stale. */
    private void cursorClickRipple() {
        main.post(() -> {
            if (cursorView != null) {
                long now = System.currentTimeMillis();
                cursorView.rippleAt = now;
                // small tip press only
                cursorView.invalidate();
            }
        });
        sleep(40);
    }

    /** v3.13: deterministic/flow clicks pass their OWN target bounds —
     *  highlight and blink are set in the same main-thread post, so a
     *  previous target's rect can never blink in the wrong place. */
    private void cursorClickRipple(Rect bounds) {
        final Rect b = bounds == null ? null : new Rect(bounds);
        main.post(() -> {
            if (cursorView != null) {
                long now = System.currentTimeMillis();
                cursorView.highlight = b;
                cursorView.rippleAt = now;
                // small tip press only
                cursorView.invalidate();
            }
        });
        sleep(40);
    }

    private void setDotHighlight(Rect bounds) {
        // v3.25: big button highlight removed (Walid) — click feedback is
        // only the small press dip at the mouse tip. Kept as a no-op so
        // deterministic paths need no special casing.
    }

    /** Mouse wheel animation at screen centre-ish, then caller scrolls. */
    private void cursorWheelScroll(String contentDirection) {
        setDotHighlight(null); // new move: no stale blink rect
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        String dir = PhoneAccessService.normalizeContentDirection(contentDirection);
        // v3.43: no glide/sleep before scrolling (YouTube lag) — wheel
        // animation is posted instantly at screen centre, scroll starts now.
        main.post(() -> {
            if (cursorView != null) {
                cursorX = screenW * 0.5f; cursorY = screenH * 0.52f;
                positionCursorWindow();
                cursorView.wheelDir = "up".equals(dir) || "left".equals(dir) ? -1 : 1;
                cursorView.wheelUntil = System.currentTimeMillis() + 500;
                cursorView.invalidate();
            }
        });
        log("• Mouse scroll " + dir + "…");
    }

    /** Position the mouse for the chosen action before it executes. */
    private void moveCursorForAction(PhoneAccessService access, String action,
                                     JSONObject a, int index, String text,
                                     String targetLabel,
                                     PhoneAccessService.Element el) {
        try {
            setDotHighlight(null); // new target/move: reset, then set below
            switch (action) {
                case "click": case "tap": case "long_click": {
                    float x, y;
                    if (index >= 0 && el != null) {
                        x = el.bounds.centerX(); y = el.bounds.centerY();
                    } else {
                        x = (float) a.optDouble("x"); y = (float) a.optDouble("y");
                    }
                    if (el != null) setDotHighlight(el.bounds);
                    else if (x > 0 && y > 0) {
                        int h = Ui.dp(this, 24);
                        setDotHighlight(new Rect((int) x - h, (int) y - h,
                            (int) x + h, (int) y + h));
                    }
                    if (x > 0 && y > 0) moveCursorTo(x, y,
                        targetLabel == null || targetLabel.isEmpty()
                            ? a.optString("target", "") : targetLabel, true);
                    break;
                }
                case "type": case "type_keyboard": case "clear_text":
                    if (index >= 0 && el != null)
                        moveCursorTo(el.bounds.centerX(), el.bounds.centerY(),
                            targetLabel, true);
                    break;
                case "scroll_down": cursorWheelScroll("down"); break;
                case "scroll_up": cursorWheelScroll("up"); break;
                case "scroll_left": cursorWheelScroll("left"); break;
                case "scroll_right": cursorWheelScroll("right"); break;
                case "scroll":
                    cursorWheelScroll(text.isEmpty() ? "down" : text); break;
                case "swipe": {
                    double sx = a.optDouble("x"), sy = a.optDouble("y");
                    double ex = a.optDouble("x2"), ey = a.optDouble("y2");
                    if (sx > 0 && sy > 0 && ex > 0 && ey > 0) {
                        moveCursorTo((float) sx, (float) sy, "", false);
                        moveCursorTo((float) ex, (float) ey, "", false);
                    } else {
                        // finger direction -> content direction is opposite
                        String d = text.trim().toLowerCase(Locale.US);
                        cursorWheelScroll(d.contains("down") ? "up"
                            : d.contains("left") ? "right"
                            : d.contains("right") ? "left" : "down");
                    }
                    break;
                }
                default: break; // open_app/back/wait/done: cursor stays put
            }
        } catch (Exception ignored) {}
    }

    private boolean isYouTube(String fg) {
        return fg != null && fg.contains("youtube");
    }
    private boolean isPlayStore(String fg) {
        return fg != null && fg.equals("com.android.vending");
    }

    private PhoneAccessService.Element findSkipAd(PhoneAccessService access) {
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim().toLowerCase(Locale.US);
            // "Skip ad in 3" is the countdown, NOT a clickable Skip yet;
            // treating it as Skip made the agent tap a disabled button
            // instead of waiting for the real Skip (v3.7).
            if (l.matches(".*skip ad in \\d+.*") || !e.enabled) continue;
            if (l.equals("skip ad") || l.equals("skip ads")
                    || l.startsWith("skip ad ")
                    || l.equals("skip") && e.clickable)
                return e;
        }
        return null;
    }

    /**
     * v3.6 YouTube ad TYPE classification — the v3.4 bug was treating a
     * feed Sponsored card as a playing pre-roll ad and waiting for a Skip
     * button that never exists there.
     *  "skip"    = pre-roll player ad, Skip button visible now
     *  "preroll" = pre-roll player ad counting down (Visit advertiser /
     *              "ad will end" / "skip ad in N" / "Ad · 0:12")
     *  "feed"    = Sponsored/ad card in home/search results list —
     *              scroll past it, NEVER wait
     *  "none"    = no ad markers
     * Sponsored alone is ALWAYS feed, never pre-roll.
     */
    private String youtubeAdState(PhoneAccessService access) {
        if (findSkipAd(access) != null) return "skip";
        boolean feed = false;
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim().toLowerCase(Locale.US);
            if (l.contains("visit advertiser") || l.contains("ad will end")
                    || l.matches(".*skip ad in \\d+.*")
                    || l.matches("^ad [·•] \\d+:\\d+.*")
                    || l.matches("^ad \\d+:\\d+.*"))
                return "preroll";
            if (l.contains("sponsored") || l.startsWith("ad •")
                    || l.startsWith("ad ·") || l.equals("ad"))
                feed = true;
        }
        return feed ? "feed" : "none";
    }

    private boolean youtubeAdPlaying(PhoneAccessService access) {
        String st = youtubeAdState(access);
        return "skip".equals(st) || "preroll".equals(st);
    }

    /** Home/search feed markers (so a Sponsored card under a playing
     *  video is not auto-scrolled away from the player). */
    private boolean youtubeFeedLike(PhoneAccessService access) {
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim().toLowerCase(Locale.US);
            if (e.editable || l.equals("all") || l.equals("videos")
                    || l.equals("shorts") || l.contains("views")
                    || l.matches("^\\d+:\\d{2}(:\\d{2})?$")
                    || l.contains("search youtube") || l.equals("search"))
                return true;
        }
        return false;
    }

    private boolean youtubePlaying(PhoneAccessService access) {
        for (PhoneAccessService.Element e : access.elements()) {
            String l = e.label().trim().toLowerCase(Locale.US);
            if (l.equals("pause video") || l.equals("pause")
                    || l.contains("seek bar") || l.contains("video progress"))
                return true;
        }
        return false;
    }

    private boolean isInstallTask(String task) {
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        return t.contains("install") || t.contains("download")
            || t.contains("namiye") || t.contains("namau") || t.contains("namaw")
            || t.contains("ইনস্টল") || t.contains("ডাউনলোড");
    }

    /** Best exact-title element for the requested app: non-sponsored,
     *  non-editable, all name words present; exact/short titles win. */
    /** Variant words that make a title a DIFFERENT app than requested
     *  (PUBG Mobile LITE / Free Fire MAX / ... Flash) unless the user
     *  actually asked for that variant. */
    private boolean hasUnrequestedVariant(String norm, List<String> words) {
        Set<String> variants = new HashSet<>(java.util.Arrays.asList(
            "lite", "flash", "max", "pro", "plus", "mini", "hd", "mod",
            "unlimited", "offline", "clone", "beta", "test", "advance",
            "advanced", "ob", "hack", "cheat", "generator",
            // v3.31: different-app suffixes that used to slip through
            "business", "copilot", "state", "new", "x", "go", "kids",
            "premium", "vip", "royal", "alpha", "fake", "simulator",
            "sim", "guide", "tips", "wallpaper", "wallpapers", "diamond"));
        for (String tok : norm.split(" "))
            if (variants.contains(tok) && !words.contains(tok)) return true;
        return false;
    }

    /** True when a Sponsored/Ad label element sits in the same result
     *  row as this element. The badge is a SEPARATE accessibility
     *  element from the app title, so checking the title text alone
     *  (v3.6) never saw it — a sponsored row looked "exact, not
     *  sponsored" and the fast path auto-opened/installed it. */
    private boolean sponsoredNear(PhoneAccessService access,
            PhoneAccessService.Element e) {
        int h = access.screenHeight();
        for (PhoneAccessService.Element o : access.elements()) {
            if (o.index == e.index) continue;
            String l = o.label().trim().toLowerCase(Locale.US);
            if (!(l.contains("sponsored") || l.equals("ad")
                    || l.startsWith("ad \u2022") || l.startsWith("ad \u00b7")))
                continue;
            int dy = e.bounds.centerY() - o.bounds.centerY();
            // v3.30: "Sponsored" is a card header well above title/Install
            // (~5-7% of screen in Walid's screenshot); old -4% missed it.
            // It owns the NEXT card only: another Install/title between
            // it and this element means this is the following clean card
            // (GitHub below sponsored Affro).
            if (dy < -h * 0.03 || dy > h * 0.20) continue;
            boolean intervening = false;
            for (PhoneAccessService.Element m : access.elements()) {
                if (m.index == o.index || m.index == e.index) continue;
                int my = m.bounds.centerY();
                if (my <= o.bounds.centerY() || my >= e.bounds.centerY()) continue;
                String ml = m.label().trim().toLowerCase(Locale.US);
                if (ml.equals("install") || ml.equals("open")
                        || isPlayStoreTitleLike(ml)) { intervening = true; break; }
            }
            if (!intervening) return true;
        }
        return false;
    }

    private boolean isPlayStoreTitleLike(String low) {
        if (low == null || low.length() < 2 || low.length() > 60) return false;
        if (low.contains("sponsored") || low.equals("install") || low.equals("open")
                || low.equals("uninstall") || low.contains("in-app purchases")
                || low.contains("downloads") || low.contains("reviews")
                || low.matches("^[0-9.]+\\s*\\u2605.*") || low.matches("^\\d+[kmb+].*")
                || low.equals("everyone") || low.equals("teen")
                || low.startsWith("ask play") || low.startsWith("what do users")
                || low.startsWith("are there")) return false;
        return low.matches(".*[a-z].*");
    }

    /** v3.30: "GitHub mobile" task -> official title is just "GitHub".
     *  Optional descriptors need not appear; distinctive/variant must.
     *  v3.31: strict — after dropping optional descriptors from BOTH
     *  sides the token sets must be EQUAL, so "WhatsApp" no longer
     *  matches "WhatsApp Business", "PUBG Mobile" no longer matches
     *  "PUBG NEW STATE", and "GitHub mobile" no longer matches
     *  "GitHub Copilot". The only extra tokens allowed are a known
     *  publisher prefix ("Garena Free Fire" for "Free Fire",
     *  "Microsoft Teams" for "Teams") and the official
     *  "WhatsApp Messenger" title for "WhatsApp". A subtitle after a
     *  colon ("Spotify: Music and Podcasts") is not part of the name. */
    private boolean titleMatchesRequested(String title, List<String> words) {
        if (title == null || words.isEmpty()) return false;
        String head = title.toLowerCase(Locale.US);
        int colon = head.indexOf(':');
        if (colon > 0) head = head.substring(0, colon);
        List<String> titleTokens = new ArrayList<>();
        for (String tok : head.split("[^a-z0-9]+")) {
            if (tok.isEmpty() || tok.equals("mobile") || tok.equals("android")
                    || tok.equals("official")) continue;
            if (!titleTokens.contains(tok)) titleTokens.add(tok);
        }
        List<String> req = new ArrayList<>();
        for (String w : words) {
            if (w.equals("mobile") || w.equals("android") || w.equals("official"))
                continue;
            if (!req.contains(w)) req.add(w);
        }
        if (req.isEmpty() || titleTokens.isEmpty()) return false;
        // Exact token-set equality (order-free).
        if (titleTokens.size() == req.size()
                && new HashSet<>(titleTokens).equals(new HashSet<>(req)))
            return true;
        if (titleTokens.size() > req.size()) {
            // Known publisher prefix + exact requested name after it.
            Set<String> publishers = new HashSet<>(java.util.Arrays.asList(
                "garena", "google", "microsoft", "meta", "samsung", "adobe"));
            int extra = titleTokens.size() - req.size();
            if (extra <= 2
                    && publishers.containsAll(titleTokens.subList(0, extra))
                    && titleTokens.subList(extra, titleTokens.size()).equals(req))
                return true;
            // Official title "WhatsApp Messenger" for a "WhatsApp" task.
            if (req.equals(java.util.Collections.singletonList("whatsapp"))
                    && titleTokens.equals(java.util.Arrays.asList("whatsapp", "messenger")))
                return true;
        }
        return false;
    }

    private PhoneAccessService.Element playStoreExactTitle(
            PhoneAccessService access, List<String> words) {
        String joined = String.join(" ", words);
        PhoneAccessService.Element best = null;
        int bestScore = -1;
        for (PhoneAccessService.Element e : access.elements()) {
            if (e.editable) continue;
            if (e.bounds.centerX() < 0 || e.bounds.centerY() < 0
                    || e.bounds.centerX() > access.screenWidth()
                    || e.bounds.centerY() > access.screenHeight()) continue;
            String label = e.label();
            String low = label.toLowerCase(Locale.US);
            if (low.contains("sponsored") || low.startsWith("ad •")
                    || low.startsWith("ad ·") || low.equals("install")
                    || low.equals("open") || low.equals("uninstall"))
                continue;
            if (!titleMatchesRequested(label, words)) continue;
            String norm = (low.indexOf(':') > 0
                    ? low.substring(0, low.indexOf(':')) : low)
                .replaceAll("[^a-z0-9]+", " ").trim(); // v3.31: no subtitle
            // A variant/clone title is not the requested app, and a
            // sponsored row is never auto-opened/installed: both fall
            // back to the LLM path with the guard, never the fast path.
            if (hasUnrequestedVariant(norm, words)) continue;
            if (sponsoredNear(access, e)) continue;
            int requiredWords = 0;
            for (String w : words)
                if (!w.equals("mobile") && !w.equals("android")
                        && !w.equals("official")) requiredWords++;
            int extraTokens = norm.split(" ").length - requiredWords;
            if (extraTokens > 3) continue; // description text, not a title
            // Fewest extra words wins ("Garena Free Fire" beats a longer
            // lookalike); no startsWith bonus for variant-style titles.
            int score = 100 - extraTokens * 12;
            if (e.bounds.top < access.screenHeight() / 2) score += 5;
            score += Math.min(10, e.bounds.height() / 12);
            if (score > bestScore) { bestScore = score; best = e; }
        }
        return best;
    }

    /** v3.31: app-page developer/category lines ("GitHub, Inc.",
     *  "Garena International", "Tools \u2022 Contains ads") — metadata
     *  under the title, never another app's title. */
    private boolean isPlayStoreDeveloperOrCategoryLine(String low) {
        if (low == null) return false;
        if (low.contains("\u2022") || low.contains("\u00b7")
                || low.contains("contains ads")) return true;
        if (low.matches(".*\\b(inc|llc|ltd|corp|corporation|gmbh|pte|company)\\.?$"))
            return true;
        if (low.endsWith(" technologies") || low.endsWith(" labs")
                || low.endsWith(" studio") || low.endsWith(" studios")
                || low.endsWith(" international")) return true;
        Set<String> categories = new HashSet<>(java.util.Arrays.asList(
            "tools", "developer tools", "productivity", "entertainment",
            "social", "communication", "education", "finance", "shopping",
            "photography", "music & audio", "video players & editors",
            "personalization", "health & fitness", "travel & local",
            "news & magazines", "books & reference", "business",
            "lifestyle", "sports", "weather", "maps & navigation",
            "food & drink", "dating", "events", "house & home",
            "libraries & demo", "medical", "parenting", "beauty",
            "comics", "art & design", "auto & vehicles", "action",
            "adventure", "arcade", "board", "card", "casino", "casual",
            "puzzle", "racing", "role playing", "simulation", "strategy",
            "trivia", "word", "educational", "music", "games"));
        return categories.contains(low);
    }

    /** Install button belonging to the exact title: nearest Install
     *  element vertically (list row or app page), never a far sponsored
     *  row's button when a nearer one exists. */
    private PhoneAccessService.Element playStoreInstallNear(
            PhoneAccessService access, PhoneAccessService.Element exact) {
        PhoneAccessService.Element best = null;
        long bestScore = Long.MAX_VALUE;
        int h = access.screenHeight();
        for (PhoneAccessService.Element e : access.elements()) {
            String low = e.label().trim().toLowerCase(Locale.US);
            if (!(low.equals("install") || low.equals("\u0987\u09a8\u09b8\u09cd\u099f\u09b2"))) continue;
            if (!e.enabled || sponsoredNear(access, e)) continue;
            if (e.bounds.centerX() < 0 || e.bounds.centerY() < 0
                    || e.bounds.centerX() > access.screenWidth()
                    || e.bounds.centerY() > access.screenHeight()) continue;
            long dy = Math.abs((long) e.bounds.centerY() - exact.bounds.centerY());
            boolean sameRow = e.bounds.top <= exact.bounds.bottom + h * 0.03
                && e.bounds.bottom >= exact.bounds.top - h * 0.03;
            boolean appPageBelow = e.bounds.centerY() > exact.bounds.centerY()
                && dy <= h * 0.25;
            if (!sameRow && !appPageBelow) continue;
            if (!sameRow) {
                boolean intervening = false;
                for (PhoneAccessService.Element m : access.elements()) {
                    int my = m.bounds.centerY();
                    if (my <= exact.bounds.centerY() || my >= e.bounds.centerY()) continue;
                    String ml = m.label().trim().toLowerCase(Locale.US);
                    // v3.31: the app-page developer line ("GitHub, Inc.")
                    // and category line sit between title and Install —
                    // they are not another app's title, so they must not
                    // reject this Install button.
                    if (m.index != exact.index
                            && isPlayStoreTitleLike(ml)
                            && !isPlayStoreDeveloperOrCategoryLine(ml)
                            && !m.label().equalsIgnoreCase(exact.label())) {
                        intervening = true; break;
                    }
                }
                if (intervening) continue;
            }
            long score = dy - (sameRow ? h : 0);
            if (score < bestScore) { bestScore = score; best = e; }
        }
        return best;
    }

    /** v3.30: poll Installing/Pending/%/Open on exact card only. */
    private boolean waitPlayStoreExactInstalling(PhoneAccessService access,
            PhoneAccessService.Element exact, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        List<String> words = new ArrayList<>();
        for (String w : exact.label().toLowerCase(Locale.US).split("[^a-z0-9]+"))
            if (w.length() >= 2) words.add(w);
        while (System.currentTimeMillis() < end) {
            if (extraInterrupt || !extraCommands.isEmpty()) return false;
            sleep(700);
            access.snapshot();
            PhoneAccessService.Element fresh = words.isEmpty() ? exact
                : playStoreExactTitle(access, words);
            if (fresh != null && playStoreExactInstalling(access, fresh)) return true;
        }
        return false;
    }

    private boolean playStoreInstalling(String screen) {
        if (screen == null) return false;
        String s2 = screen.toLowerCase(Locale.US);
        return s2.contains("\"installing") || s2.contains("installing…")
            || s2.contains("\"pending") || s2.contains("\"cancel")
            || s2.contains("downloading") || s2.contains("\"open\"")
            || s2.matches("(?s).*\\b\\d{1,3}%.*");
    }

    /** Significant requested-app name words from the task (for Play Store
     *  title matching): drop command/filler words, keep name words. */
    private List<String> requestedNameWords(String task) {
        Set<String> stop = new HashSet<>(java.util.Arrays.asList(
            "play", "store", "google", "download", "install", "game", "games",
            "app", "apps", "koro", "kor", "dao", "de", "theke", "ekta", "akta",
            "amar", "amake", "please", "plz", "kore", "dite", "chai", "lagbe",
            "open", "khelo", "khelbo", "nam", "name", "er", "ta", "ti", "the",
            "a", "an", "in", "on", "from", "for", "me", "my", "this", "that",
            "youtube", "video", "playstore", "search", "diye", "daw", "den"));
        List<String> words = new ArrayList<>();
        String t = task == null ? "" : task.toLowerCase(Locale.US);
        for (String w : t.split("[^a-z0-9]+")) {
            if (w.length() < 2 || stop.contains(w)) continue;
            if (!words.contains(w)) words.add(w);
        }
        return words;
    }

    private boolean titleMatchesWords(String title, List<String> words) {
        if (title == null || words.isEmpty()) return false;
        String t = " " + title.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", " ") + " ";
        for (String w : words) if (!t.contains(" " + w + " ")) return false;
        return true;
    }

    /**
     * Play Store guard (v3.4). Returns a block reason or null.
     * - Tapping a SPONSORED/ad result whose name does not exactly match the
     *   requested app: blocked.
     * - Tapping Install when no visible title matches the requested app
     *   name words: blocked (this is the Free Fire -> PUBG sponsored bug).
     */
    private String playStoreGuard(String task, String fg, String action,
                                  String targetLabel,
                                  PhoneAccessService access) {
        if (!isPlayStore(fg)) return null;
        if (!action.equals("click") && !action.equals("tap")
                && !action.equals("long_click")) return null;
        List<String> words = requestedNameWords(task);
        String label = targetLabel == null ? "" : targetLabel;
        String low = label.toLowerCase(Locale.US);
        boolean installTap = low.equals("install") || low.startsWith("install ")
            || low.contains("install button") || low.equals("ইনস্টল");
        boolean sponsoredTap = low.contains("sponsored") || low.startsWith("ad •")
            || low.startsWith("ad ·");
        if (sponsoredTap && !words.isEmpty() && !titleMatchesWords(label, words))
            return "sponsored/ad result \"" + clip(label) + "\" is not the requested app ("
                + String.join(" ", words) + ") — a sponsored top result must not be "
                + "installed/opened.";
        if (installTap && !words.isEmpty()) {
            // A clean exact title (no unrequested variant, not a
            // sponsored row) verifies the Install tap.
            if (playStoreExactTitle(access, words) != null) return null;
            // Only a variant/sponsored lookalike matches: block. (A
            // plain word match used to pass here — PUBG Mobile LITE
            // satisfied a "PUBG Mobile" task.)
            for (PhoneAccessService.Element e : access.elements()) {
                String el = e.label();
                if (el == null || el.equalsIgnoreCase("install")) continue;
                if (titleMatchesWords(el, words))
                    return "only a variant/sponsored lookalike \""
                        + clip(el) + "\" is on screen, not the exact \""
                        + String.join(" ", words) + "\" — a Lite/Flash/MAX "
                        + "or sponsored app must not be installed. Go back and "
                        + "find the non-sponsored app with the exact name.";
            }
            return "the app name was not verified before tapping Install — no \""
                + String.join(" ", words) + "\" title is on screen (it may be a different sponsored app). "
                + "Find the app with the exact name, verify its title, and only then Install.";
        }
        return null;
    }

    /** Per-step app-specific thinking hint injected into the LLM prompt. */
    /**
     * v3.38 audit fix: label for ledger matching. A settings switch
     * widget usually carries NO text/content-description of its own —
     * "Accessibility player" is a separate TextView in the same row —
     * so displayLabel() was "item" and the ledger's already-ON fast
     * path, post-action evidence and repeat guard never matched the
     * real YouTube switch. When the element is unnamed, join the
     * named elements inside its row (smallest ancestor wider than the
     * element and at most ~4x its height; fallback: a vertical band
     * around the element). Named elements keep their own label.
     */
    /** Named labels inside this element's row (title, summary...),
     *  top-to-bottom. For a named element, just its own label. */
    private List<String> rowCandidateLabels(PhoneAccessService access,
                               PhoneAccessService.Element e) {
        List<String> out = new ArrayList<>();
        if (e == null) return out;
        if (!e.unnamed()) { out.add(e.displayLabel()); return out; }
        Rect row = rowBounds(e);
        List<PhoneAccessService.Element> cands = new ArrayList<>();
        for (PhoneAccessService.Element o : access.elements()) {
            if (o == e || o.unnamed() || o.password) continue;
            int cx = o.bounds.centerX(), cy = o.bounds.centerY();
            if (cx >= row.left && cx <= row.right
                    && cy >= row.top && cy <= row.bottom)
                cands.add(o);
        }
        cands.sort((x, y) -> x.bounds.top != y.bounds.top
            ? Integer.compare(x.bounds.top, y.bounds.top)
            : Integer.compare(x.bounds.left, y.bounds.left));
        for (PhoneAccessService.Element o : cands) {
            String lab = o.displayLabel();
            if (!lab.equals("item") && !out.contains(lab)) out.add(lab);
        }
        return out;
    }

    private String ledgerLabel(PhoneAccessService access,
                               PhoneAccessService.Element e) {
        if (e == null) return "";
        if (!e.unnamed()) return e.displayLabel();
        StringBuilder sb = new StringBuilder();
        for (String lab : rowCandidateLabels(access, e)) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(lab);
            if (sb.length() > 160) break;
        }
        return sb.length() == 0 ? e.displayLabel() : sb.toString();
    }

    /** v3.39: either label contains the other (case-insensitive). */
    private static boolean labelContainsEither(String a, String b) {
        if (a == null || b == null) return false;
        String x = a.trim().toLowerCase(Locale.US);
        String y = b.trim().toLowerCase(Locale.US);
        return !x.isEmpty() && !y.isEmpty()
            && (x.contains(y) || y.contains(x));
    }

    /** v3.39: is this element the switch/row of a ledger toggle
     *  subgoal (pending or completed)? Such taps are owned by the
     *  ledger guards, not the unnamed-tap loop guard. */
    private boolean isLedgerToggleTarget(PhoneAccessService access,
            PhoneAccessService.Element e, TaskLedger ledger) {
        if (e == null || ledger == null) return false;
        List<String> labs = rowCandidateLabels(access, e);
        labs.add(ledgerLabel(access, e));
        for (TaskLedger.Subgoal sg : ledger.subgoals()) {
            if (!sg.isToggle()) continue;
            for (String lab : labs)
                if (TaskLedger.labelMatches(sg, lab)) return true;
        }
        return false;
    }

    /** v3.39: element a coordinate tap would actually land on —
     *  smallest clickable/checkable containing the point, else the
     *  nearest one within snap distance (mirrors snapToElement),
     *  else a named element containing the point (nav-row title). */
    private PhoneAccessService.Element elementAtPoint(
            PhoneAccessService access, int x, int y) {
        if (x <= 0 || y <= 0) return null;
        PhoneAccessService.Element best = null;
        double bestScore = Double.MAX_VALUE;
        for (PhoneAccessService.Element e : access.elements()) {
            if (!(e.clickable || e.editable || e.checkable)
                    || !e.enabled) continue;
            if (e.bounds.width() > access.screenWidth() * 0.85
                    && e.bounds.height() > access.screenHeight() * 0.5)
                continue;
            if (!e.bounds.contains(x, y)) continue;
            double d = Math.hypot(e.bounds.centerX() - x,
                e.bounds.centerY() - y);
            double score = d + Math.sqrt((double) e.bounds.width()
                * e.bounds.height()) * 0.15
                - (e.checkable ? 1000 : 0);
            if (score < bestScore) { bestScore = score; best = e; }
        }
        if (best != null) return best;
        double maxDist = Ui.dp(this, 56);
        for (PhoneAccessService.Element e : access.elements()) {
            if (!(e.clickable || e.editable || e.checkable)
                    || !e.enabled) continue;
            if (e.bounds.width() > access.screenWidth() * 0.85
                    && e.bounds.height() > access.screenHeight() * 0.5)
                continue;
            double d = Math.hypot(e.bounds.centerX() - x,
                e.bounds.centerY() - y);
            if (d < bestScore) { bestScore = d; best = e; }
        }
        if (best != null && bestScore <= maxDist) return best;
        for (PhoneAccessService.Element e : access.elements())
            if (!e.unnamed() && e.bounds.contains(x, y)) return e;
        return null;
    }

    /** Row bounds for an element: smallest ancestor node wider than
     *  the element, height 1x-4x the element's, containing its centre.
     *  Fallback: element bounds expanded vertically by half height. */
    private Rect rowBounds(PhoneAccessService.Element e) {
        int h = Math.max(1, e.bounds.height());
        try {
            AccessibilityNodeInfo cur = e.node == null ? null
                : e.node.getParent();
            Rect best = null;
            for (int i = 0; i < 6 && cur != null; i++) {
                Rect r = new Rect();
                cur.getBoundsInScreen(r);
                if (r.width() > e.bounds.width()
                        && r.height() >= h && r.height() <= h * 4
                        && r.contains(e.bounds.centerX(),
                            e.bounds.centerY())) {
                    if (best == null || r.height() < best.height())
                        best = new Rect(r);
                }
                cur = cur.getParent();
            }
            if (best != null) return best;
        } catch (Exception ignored) {}
        // v3.39: fallback band must span the full width — the old
        // band kept the switch's own x-range, so the row title on
        // the left was never inside it and ledgerLabel fell back
        // to "item" whenever no ancestor row qualified.
        int sw = getResources().getDisplayMetrics().widthPixels;
        return new Rect(0, e.bounds.top - h / 2,
            sw, e.bounds.bottom + h / 2);
    }

    /** Checked state of the switch sharing this element's row, or
     *  null when the row has no checkable element. Lets a row-text
     *  click carry live switch evidence into the repeat guard. */
    private Boolean rowSwitchChecked(PhoneAccessService access,
                                     PhoneAccessService.Element e) {
        if (e == null) return null;
        Rect row = rowBounds(e);
        for (PhoneAccessService.Element o : access.elements()) {
            if (o == e || !o.checkable) continue;
            int cx = o.bounds.centerX(), cy = o.bounds.centerY();
            if (cx >= row.left && cx <= row.right
                    && cy >= row.top && cy <= row.bottom)
                return Boolean.valueOf(o.checked);
        }
        return null;
    }

    private String contextHint(String task, String fg, PhoneAccessService access,
                               TaskLedger ledger) {
        if (isPlayStore(fg)) {
            List<String> words = requestedNameWords(task);
            StringBuilder sponsored = new StringBuilder();
            for (PhoneAccessService.Element e : access.elements()) {
                String l = e.label().toLowerCase(Locale.US);
                if (l.contains("sponsored") || l.startsWith("ad •") || l.startsWith("ad ·"))
                    sponsored.append(" [").append(e.index).append("] \"")
                        .append(clip(e.label())).append('"');
            }
            PhoneAccessService.Element exact = words.isEmpty() ? null
                : playStoreExactTitle(access, words);
            PhoneAccessService.Element inst = exact == null ? null
                : playStoreInstallNear(access, exact);
            String state;
            if (exact != null && inst != null)
                state = "EXACT app \"" + clip(exact.label()) + "\" [" + exact.index
                    + "] AND Install button [" + inst.index + "] BOTH VISIBLE — "
                    + "do NOT scroll_down. Click Install [" + inst.index
                    + "] NOW (short tap, exact centre).";
            else if (exact != null)
                state = "EXACT app \"" + clip(exact.label()) + "\" [" + exact.index
                    + "] ALREADY VISIBLE (not sponsored) — do NOT scroll_down. "
                    + "Open it now, then verify the title and Install.";
            else
                state = "Exact app NOT found anywhere on this visible screen — "
                    + "only now scroll (down/up/right/left as needed), then "
                    + "re-verify the whole next screen before scrolling again; "
                    + "skip sponsored items.";
            return "PLAY STORE STATE: requested app name words = "
                + (words.isEmpty() ? "(not clear from the task — look for the name the user said)"
                                   : String.join(" ", words))
                + ". " + state
                + (sponsored.length() > 0 ? " Sponsored now:" + sponsored : "")
                + " Verify the app-page title again before Install.";
        }
        if (isYouTube(fg)) {
            // v3.38: while a toggle subgoal is ACTIVE (Accessibility
            // player ON), the generic "tap the video, task ends when
            // playing" hint pushed the agent to the song step first.
            TaskLedger.Subgoal actSg = ledger == null ? null : ledger.active();
            if (actSg != null && actSg.isToggle())
                return "YOUTUBE STATE: finish the ACTIVE ledger subgoal "
                    + "first (\"" + clip(actSg.text) + "\") — go to YouTube "
                    + "Settings > Accessibility and set that switch to the "
                    + "wanted state; verify checked/unchecked in the "
                    + "elements. Do NOT search or play a song yet, and if "
                    + "the switch already shows the wanted state do NOT "
                    + "click it again — go back and do the next subgoal.";
            String st = youtubeAdState(access);
            String adHint;
            if ("skip".equals(st))
                adHint = "PRE-ROLL ad, Skip button visible — tap it now. ";
            else if ("preroll".equals(st))
                adHint = "A PRE-ROLL player ad is playing — wait for Skip to appear, "
                    + "do not tap the ad body. ";
            else if ("feed".equals(st))
                adHint = "FEED Sponsored card (NOT a skippable ad, there is no Skip button) — "
                    + "do NOT wait; scroll_down past it and tap the real video. ";
            else adHint = "";
            return "YOUTUBE STATE: " + adHint
                + "The task is finished only when the video is PLAYING. If you are on search results, "
                + "tap the matching video title/thumbnail (scroll_down to look for it "
                + "if needed); once the video opens, verify playback from the pause icon/progress. "
                + "Do not just sit on the search results.";
        }
        return "";
    }

    private static String clip(String v) {
        if (v == null) return "";
        v = v.replace('\n', ' ');
        return v.length() > 80 ? v.substring(0, 80) + "…" : v;
    }
    private static String clip(String v, int max) {
        if (v == null) return "";
        v = v.replace('\n', ' ');
        return v.length() > max ? v.substring(0, max) + "…" : v;
    }
}
