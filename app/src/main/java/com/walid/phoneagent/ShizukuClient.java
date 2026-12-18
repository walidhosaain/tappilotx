package com.walid.phoneagent;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import rikka.shizuku.Shizuku;

/**
 * TapPilotX v3.23 — centralized Shizuku connection manager.
 *
 * Official Shizuku API 13.1.5 only: binder received/dead listeners,
 * permission result listener, pingBinder/checkSelfPermission/
 * requestPermission, bindUserService. No guessed transaction codes,
 * no deprecated newProcess, no raw server protocol.
 *
 * CONNECTED is reported only after: binder alive -> permission
 * granted -> UserService bound -> shell verification
 * (id + echo SHIZUKU_CONNECTION_OK, exit 0, uid parsed).
 */
public class ShizukuClient {
    public static final String MANAGER_PKG = "moe.shizuku.privileged.api";
    public static final int PERMISSION_REQUEST_CODE = 1001;

    public enum State {
        NOT_INSTALLED, SERVICE_NOT_RUNNING, WAITING_FOR_BINDER,
        BINDER_CONNECTED, PERMISSION_REQUIRED, PERMISSION_DENIED,
        PERMISSION_GRANTED, USER_SERVICE_BINDING,
        USER_SERVICE_CONNECTED, VERIFYING_SHELL, CONNECTED,
        DISCONNECTED, RECOVERING, ERROR
    }

    public interface Listener { void onShizukuState(State state); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS =
        new CopyOnWriteArrayList<>();
    private static final ArrayDeque<String> DIAG = new ArrayDeque<>();
    private static final AtomicBoolean CONNECTING = new AtomicBoolean(false);
    private static volatile boolean listenersReady = false;
    private static volatile Context appCtx;
    private static volatile State state = State.DISCONNECTED;
    private static volatile IShellService shell;
    private static volatile ServiceConnection shellConn;
    private static volatile Shizuku.UserServiceArgs shellArgs;
    private static volatile boolean binderAlive = false;
    private static volatile boolean permissionGranted = false;
    private static volatile boolean userServiceConnected = false;
    private static volatile boolean shellVerified = false;
    private static volatile int executionUid = -1;
    private static volatile long lastSuccessAt = 0;
    private static volatile String lastError = "";
    private static volatile int recoveryAttempts = 0;

    // ---------------- lifecycle / listeners ----------------

    public static synchronized void init(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (listenersReady) return;
        listenersReady = true;
        try {
            Shizuku.addBinderReceivedListenerSticky(() -> {
                binderAlive = true;
                log("Binder received");
                if (state == State.WAITING_FOR_BINDER
                        || state == State.SERVICE_NOT_RUNNING
                        || state == State.DISCONNECTED
                        || state == State.RECOVERING) {
                    setState(State.BINDER_CONNECTED);
                    // Binder returned: recheck + rebind + reverify.
                    if (appCtx != null) connectAsync(appCtx, false);
                }
            }, MAIN);
        } catch (Throwable t) { log("Binder listener failed: " + t); }
        try {
            Shizuku.addBinderDeadListener(() -> {
                binderAlive = false;
                permissionGranted = false;
                userServiceConnected = false;
                shellVerified = false;
                executionUid = -1;
                shell = null;
                log("Binder dead — stale UserService invalidated");
                setState(State.DISCONNECTED);
                scheduleRecovery();
            }, MAIN);
        } catch (Throwable t) { log("Binder-dead listener failed: " + t); }
        try {
            Shizuku.addRequestPermissionResultListener((requestCode, result) -> {
                if (requestCode != PERMISSION_REQUEST_CODE) return;
                if (result == PackageManager.PERMISSION_GRANTED) {
                    permissionGranted = true;
                    log("Permission result: granted");
                    setState(State.PERMISSION_GRANTED);
                    if (appCtx != null) connectAsync(appCtx, false);
                } else {
                    permissionGranted = false;
                    lastError = "Permission denied in Shizuku. "
                        + "Open Shizuku and allow TapPilotX, then retry.";
                    log("Permission result: denied");
                    setState(State.PERMISSION_DENIED);
                }
            }, MAIN);
        } catch (Throwable t) { log("Permission listener failed: " + t); }
        refreshBasicState();
    }

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }
    public static void removeListener(Listener l) { LISTENERS.remove(l); }

    private static void setState(State s) {
        if (state == s) { notifyListeners(); return; }
        log("State " + state + " -> " + s);
        state = s;
        notifyListeners();
    }
    private static void notifyListeners() {
        State s = state;
        MAIN.post(() -> { for (Listener l : LISTENERS) {
            try { l.onShizukuState(s); } catch (Throwable ignored) {}
        }});
    }
    private static synchronized void log(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US)
            .format(new Date()) + " " + msg;
        DIAG.addLast(line);
        while (DIAG.size() > 40) DIAG.removeFirst();
    }

    // ---------------- basic queries (kept API) ----------------

    public static boolean isInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(MANAGER_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    public static boolean pingBinder() {
        try {
            boolean alive = Shizuku.pingBinder();
            binderAlive = alive;
            return alive;
        } catch (Throwable t) { binderAlive = false; return false; }
    }

    public static boolean checkSelfPermission() {
        try {
            boolean granted = pingBinder()
                && Shizuku.checkSelfPermission()
                    == PackageManager.PERMISSION_GRANTED;
            permissionGranted = granted;
            return granted;
        } catch (Throwable t) { permissionGranted = false; return false; }
    }

    public static void requestBinder(Context ctx) { init(ctx); }

    public static boolean awaitBinder(Context ctx, long timeoutMs) {
        init(ctx);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (pingBinder()) return true;
            try { Thread.sleep(200); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return pingBinder();
            }
        }
        return pingBinder();
    }

    /** Request only when binder alive and not already granted. */
    public static void requestPermission(int requestCode) throws Exception {
        if (!pingBinder())
            throw new Exception("Shizuku server is not running. "
                + "Start Shizuku first, then retry.");
        if (checkSelfPermission()) return;
        setState(State.PERMISSION_REQUIRED);
        Shizuku.requestPermission(requestCode);
    }

    private static void refreshBasicState() {
        if (appCtx != null && !isInstalled(appCtx)) {
            setState(State.NOT_INSTALLED);
            lastError = "Shizuku application not installed. "
                + "Install Shizuku, start it, then retry.";
            return;
        }
        if (!pingBinder()) {
            if (state != State.RECOVERING)
                setState(State.SERVICE_NOT_RUNNING);
            lastError = "Shizuku server is not running. Open Shizuku "
                + "and start it (after a reboot it must be started "
                + "again), then retry.";
            return;
        }
        binderAlive = true;
        if (!checkSelfPermission()) setState(State.PERMISSION_REQUIRED);
    }

    // ---------------- connect + verify ----------------

    public static void connectAsync(Context ctx, boolean requestPermission) {
        init(ctx);
        if (!CONNECTING.compareAndSet(false, true)) {
            log("Connect already in progress — duplicate ignored");
            return;
        }
        new Thread(() -> {
            try { connectBlocking(ctx, requestPermission); }
            finally { CONNECTING.set(false); }
        }, "tappilotx-shizuku").start();
    }

    /**
     * Full sequence. Worker thread only. Returns true only when
     * CONNECTED (binder + permission + UserService + shell verified).
     */
    public static boolean connectBlocking(Context ctx,
                                          boolean requestPermission) {
        init(ctx);
        try {
            if (!isInstalled(ctx)) {
                lastError = "Shizuku application not installed. "
                    + "Install Shizuku from shizuku.rikka.app, start "
                    + "it, then retry.";
                setState(State.NOT_INSTALLED);
                return false;
            }
            if (!pingBinder()) {
                setState(State.WAITING_FOR_BINDER);
                if (!awaitBinder(ctx, 5000)) {
                    lastError = "Shizuku server is not running / "
                        + "waiting for Binder timed out. Open Shizuku, "
                        + "start it, check HyperOS battery settings "
                        + "allow it to run, then retry.";
                    setState(State.SERVICE_NOT_RUNNING);
                    return false;
                }
            }
            binderAlive = true;
            setState(State.BINDER_CONNECTED);
            try {
                if (Shizuku.isPreV11()) {
                    lastError = "Shizuku server is pre-v11 and "
                        + "unsupported. Update Shizuku, then retry.";
                    setState(State.ERROR);
                    return false;
                }
                log("Shizuku server version " + Shizuku.getVersion()
                    + ", uid " + Shizuku.getUid());
            } catch (Throwable ignored) {}

            if (!checkSelfPermission()) {
                setState(State.PERMISSION_REQUIRED);
                if (!requestPermission) {
                    lastError = "Permission has not been granted. "
                        + "Turn the toggle on and tap Allow in "
                        + "Shizuku.";
                    return false;
                }
                Shizuku.requestPermission(PERMISSION_REQUEST_CODE);
                // Permission-result listener also fires; poll as a
                // bounded fallback for HyperOS callback loss.
                long deadline = System.currentTimeMillis() + 60000;
                while (System.currentTimeMillis() < deadline) {
                    if (checkSelfPermission()) break;
                    if (state == State.PERMISSION_DENIED) return false;
                    Thread.sleep(400);
                }
                if (!checkSelfPermission()) {
                    lastError = "Permission has not been granted "
                        + "(no Allow within 60s). Open Shizuku, allow "
                        + "TapPilotX under Application management, "
                        + "then retry.";
                    setState(State.PERMISSION_REQUIRED);
                    return false;
                }
            }
            permissionGranted = true;
            setState(State.PERMISSION_GRANTED);

            setState(State.USER_SERVICE_BINDING);
            IShellService svc = bindShell(ctx);
            userServiceConnected = true;
            setState(State.USER_SERVICE_CONNECTED);

            setState(State.VERIFYING_SHELL);
            String out = execWithTimeout(svc,
                "id; echo SHIZUKU_CONNECTION_OK", 15000);
            if (!verifyShellOutput(out)) {
                shellVerified = false;
                lastError = "Shell command execution failed. Output: "
                    + trimForError(out) + " — restart Shizuku and "
                    + "retry; if it repeats, send this log.";
                setState(State.ERROR);
                return false;
            }
            shellVerified = true;
            lastSuccessAt = System.currentTimeMillis();
            recoveryAttempts = 0;
            lastError = "";
            setState(State.CONNECTED);
            log("CONNECTED uid=" + executionUid);
            return true;
        } catch (Exception e) {
            shellVerified = false;
            lastError = "Connection failed: " + e.getMessage()
                + " — check Shizuku is running, allow TapPilotX, "
                + "then retry.";
            log("Connect error: " + e);
            setState(State.ERROR);
            return false;
        }
    }

    static boolean verifyShellOutput(String out) {
        if (out == null) return false;
        if (!out.contains("SHIZUKU_CONNECTION_OK")) return false;
        if (!out.contains("[exit 0]")) return false;
        Matcher m = Pattern.compile("uid=(\\d+)").matcher(out);
        if (!m.find()) return false;
        try { executionUid = Integer.parseInt(m.group(1)); }
        catch (NumberFormatException e) { return false; }
        return true;
    }

    private static String trimForError(String out) {
        if (out == null) return "(no output)";
        String t = out.trim().replace('\n', ' ');
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }

    private static void scheduleRecovery() {
        if (recoveryAttempts >= 3 || appCtx == null) {
            log("Recovery stopped (bounded retries exhausted)");
            return;
        }
        recoveryAttempts++;
        setState(State.RECOVERING);
        long delay = 2000L * recoveryAttempts;
        MAIN.postDelayed(() -> {
            if (pingBinder()) connectAsync(appCtx, false);
            else {
                setState(State.SERVICE_NOT_RUNNING);
                scheduleRecovery();
            }
        }, delay);
    }

    // ---------------- UserService / shell ----------------

    private static synchronized IShellService bindShell(Context ctx)
            throws Exception {
        if (shell != null && shell.asBinder().pingBinder()) return shell;
        shell = null;
        userServiceConnected = false;
        CountDownLatch latch = new CountDownLatch(1);
        final IShellService[] holder = new IShellService[1];
        ServiceConnection conn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n,
                                                     IBinder b) {
                holder[0] = IShellService.Stub.asInterface(b);
                latch.countDown();
            }
            @Override public void onServiceDisconnected(ComponentName n) {
                shell = null;
                userServiceConnected = false;
                shellVerified = false;
                log("UserService disconnected");
                latch.countDown();
            }
            @Override public void onBindingDied(ComponentName n) {
                shell = null;
                userServiceConnected = false;
                shellVerified = false;
                log("UserService binding died");
                latch.countDown();
            }
            @Override public void onNullBinding(ComponentName n) {
                log("UserService null binding");
                latch.countDown();
            }
        };
        shellConn = conn;
        int svcVersion = 23;
        try {
            svcVersion = ctx.getPackageManager()
                .getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (Exception ignored) {}
        shellArgs = new Shizuku.UserServiceArgs(
                new ComponentName(ctx.getPackageName(),
                    ShellUserService.class.getName()))
            .daemon(false)
            .processNameSuffix("shell")
            .debuggable(false)
            .version(svcVersion);
        Shizuku.bindUserService(shellArgs, conn);
        if (!latch.await(15, TimeUnit.SECONDS) || holder[0] == null)
            throw new Exception("UserService binding failed "
                + "(no service within 15s)");
        shell = holder[0];
        return shell;
    }

    private static String execWithTimeout(IShellService svc, String script,
                                          long timeoutMs) throws Exception {
        final String[] result = new String[1];
        final Exception[] err = new Exception[1];
        Thread t = new Thread(() -> {
            try { result[0] = svc.exec(script); }
            catch (Exception e) { err[0] = e; }
        });
        t.setDaemon(true);
        t.start();
        t.join(timeoutMs);
        if (t.isAlive())
            throw new Exception("Shell execution timed out after "
                + (timeoutMs / 1000) + "s");
        if (err[0] != null) throw err[0];
        return result[0];
    }

    // ---------------- accessibility enable (kept behaviour) ----------------

    public static boolean isAccessibilityEnabled(Context ctx) {
        if (PhoneAccessService.instance != null) return true;
        try {
            String enabled = Settings.Secure.getString(
                ctx.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                String e = enabled.toLowerCase(Locale.US);
                String pkg = ctx.getPackageName().toLowerCase(Locale.US);
                if (e.contains(pkg + "/.phoneaccessservice")
                        || e.contains(pkg + "/" + pkg + ".phoneaccessservice"))
                    return true;
            }
        } catch (Exception ignored) {}
        try {
            AccessibilityManager am = (AccessibilityManager)
                ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(
                        AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                for (AccessibilityServiceInfo info : list) {
                    ComponentName cn =
                        ComponentName.unflattenFromString(info.getId());
                    if (cn != null
                            && ctx.getPackageName().equals(cn.getPackageName()))
                        return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Verify Shizuku fully, then switch Accessibility on via the
     * verified shell and wait for the service to bind.
     * Worker thread only.
     */
    public static boolean enableAccessibility(Context ctx) {
        try {
            if (PhoneAccessService.instance != null) return true;
            if (!connectBlocking(ctx, false)) return false;
            String pkg = ctx.getPackageName();
            String svc = pkg + "/" + pkg + ".PhoneAccessService";
            String script =
                "appops set --uid " + pkg
                + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null; "
                + "cur=$(settings get secure enabled_accessibility_services); "
                + "case \"$cur\" in *\"" + svc + "\"*) ;; "
                + "null|\"\") settings put secure"
                + " enabled_accessibility_services \"" + svc + "\" ;; "
                + "*) settings put secure enabled_accessibility_services"
                + " \"$cur:" + svc + "\" ;; esac; "
                + "settings put secure accessibility_enabled 1; "
                + "echo ACCESSIBILITY_ENABLE_DONE";
            String out = execWithTimeout(shell, script, 20000);
            if (out == null || !out.contains("ACCESSIBILITY_ENABLE_DONE")) {
                lastError = "Accessibility enable command failed. "
                    + "Output: " + trimForError(out);
                log(lastError);
                return PhoneAccessService.instance != null;
            }
            long deadline = System.currentTimeMillis() + 10000;
            while (System.currentTimeMillis() < deadline) {
                if (PhoneAccessService.instance != null) return true;
                Thread.sleep(250);
            }
            lastError = "Accessibility was switched on but the service "
                + "did not bind within 10s (HyperOS may restrict "
                + "it). Set TapPilotX battery to Unrestricted, "
                + "allow autostart, then retry — or enable "
                + "Accessibility manually.";
            log(lastError);
            return PhoneAccessService.instance != null;
        } catch (Exception e) {
            lastError = "Accessibility enable failed: " + e.getMessage();
            log(lastError);
            return PhoneAccessService.instance != null;
        }
    }

    // ---------------- snapshot for UI ----------------

    public static State state() { return state; }
    public static boolean isConnected() {
        return state == State.CONNECTED && shellVerified;
    }
    public static boolean isBinderAlive() { return pingBinder(); }
    public static boolean isPermissionGranted() {
        return checkSelfPermission();
    }
    public static boolean isUserServiceConnected() {
        return userServiceConnected && shell != null
            && shell.asBinder().pingBinder();
    }
    public static boolean isShellVerified() { return shellVerified; }
    public static int executionUid() { return executionUid; }
    public static long lastSuccessAt() { return lastSuccessAt; }
    public static String lastError() { return lastError; }
    public static synchronized String diagnosticLog() {
        StringBuilder sb = new StringBuilder();
        for (String line : DIAG) sb.append(line).append('\n');
        return sb.toString().trim();
    }
}
