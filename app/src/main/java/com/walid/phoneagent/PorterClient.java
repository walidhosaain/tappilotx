package com.walid.phoneagent;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import kotlin.Result;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.coroutines.intrinsics.IntrinsicsKt;
import eu.darken.porter.sdk.PermissionState;
import eu.darken.porter.sdk.Porter;
import eu.darken.porter.sdk.PorterAvailability;
import eu.darken.porter.sdk.PorterConnection;
import eu.darken.porter.sdk.PorterConnectionState;
import eu.darken.porter.sdk.extras.PorterShell;
import eu.darken.porter.sdk.extras.PorterShellResult;

/**
 * TapPilotX v3.24 — Porter (Shizuku alternative) connection manager.
 *
 * Official Porter SDK 0.9.1 (sdk + sdk-extras). The SDK is Kotlin
 * coroutines; this Java bridge awaits its suspend calls with a
 * Continuation, so the moment the user taps Allow in Porter's
 * permission dialog the call resumes and the state updates instantly
 * — no polling anywhere in the permission path.
 *
 * CONNECTED only after: connection held -> permission granted ->
 * shell verification (id + echo PORTER_CONNECTION_OK, exit 0).
 */
public class PorterClient {
    public static final String MANAGER_PKG = "eu.darken.porter";
    public static final String RELEASE_URL =
        "https://github.com/d4rken-org/porter/releases/tag/v0.8.2-rc0";

    public enum State {
        NOT_INSTALLED, SERVICE_NOT_RUNNING, WAITING_FOR_CONNECTION,
        PERMISSION_REQUIRED, PERMISSION_DENIED, PERMISSION_GRANTED,
        VERIFYING_SHELL, CONNECTED, DISCONNECTED, ERROR
    }

    public interface Listener { void onPorterState(State state); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS =
        new CopyOnWriteArrayList<>();
    private static final ArrayDeque<String> DIAG = new ArrayDeque<>();
    private static final AtomicBoolean CONNECTING = new AtomicBoolean(false);
    private static volatile Context appCtx;
    private static volatile State state = State.DISCONNECTED;
    private static volatile boolean permissionGranted = false;
    private static volatile boolean shellVerified = false;
    private static volatile int executionUid = -1;
    private static volatile long lastSuccessAt = 0;
    private static volatile String lastError = "";

    // ---------------- suspend bridge (instant resume, no polling) ------

    private interface SuspendCall {
        Object invoke(Continuation<Object> cont) throws Exception;
    }

    /** Await a Kotlin suspend call on the current (worker) thread. */
    private static Object await(SuspendCall call, long timeoutMs)
            throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final Object[] box = new Object[1];
        Continuation<Object> cont = new Continuation<Object>() {
            @Override public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }
            @Override public void resumeWith(Object result) {
                box[0] = result;
                latch.countDown();
            }
        };
        Object immediate = call.invoke(cont);
        if (immediate != IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
            if (immediate instanceof Result.Failure)
                throw asException(((Result.Failure) immediate).exception);
            return immediate;
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS))
            throw new Exception("timed out after " + (timeoutMs / 1000) + "s");
        Object r = box[0];
        if (r instanceof Result.Failure)
            throw asException(((Result.Failure) r).exception);
        return r;
    }

    private static Exception asException(Throwable t) {
        return t instanceof Exception ? (Exception) t : new Exception(t);
    }

    // ---------------- lifecycle / state ----------------

    public static void init(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
    }

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }
    public static void removeListener(Listener l) { LISTENERS.remove(l); }

    private static void setState(State s) {
        if (state != s) log("State " + state + " -> " + s);
        state = s;
        MAIN.post(() -> { for (Listener l : LISTENERS) {
            try { l.onPorterState(s); } catch (Throwable ignored) {}
        }});
    }

    private static synchronized void log(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US)
            .format(new Date()) + " " + msg;
        DIAG.addLast(line);
        while (DIAG.size() > 40) DIAG.removeFirst();
    }

    public static boolean isInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(MANAGER_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Live connection held by the SDK right now, or null. Instant. */
    public static PorterConnection connection() {
        try {
            PorterConnectionState s =
                Porter.INSTANCE.getState().getValue();
            if (s instanceof PorterConnectionState.Connected)
                return ((PorterConnectionState.Connected) s).getConnection();
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isConnected() {
        return state == State.CONNECTED && shellVerified
            && connection() != null;
    }

    // ---------------- connect + verify ----------------

    public static void connectAsync(Context ctx, boolean requestPermission) {
        init(ctx);
        if (!CONNECTING.compareAndSet(false, true)) return;
        new Thread(() -> {
            try { connectBlocking(ctx, requestPermission); }
            finally { CONNECTING.set(false); }
        }, "tappilotx-porter").start();
    }

    /**
     * Full sequence on a worker thread. Permission dialog Allow resumes
     * requestPermission() immediately — state flips to granted and shell
     * verification runs in the same instant, no polling delay.
     */
    public static boolean connectBlocking(Context ctx,
                                          boolean requestPermission) {
        init(ctx);
        try {
            PorterConnection conn = connection();
            if (conn == null) {
                Object avail = await(c ->
                    Porter.INSTANCE.availability(ctx, c), 15000);
                if (avail instanceof PorterAvailability.NotInstalled) {
                    lastError = "Porter is not installed. Install Porter, "
                        + "start it, then turn this toggle on.";
                    setState(State.NOT_INSTALLED);
                    return false;
                }
                if (avail instanceof PorterAvailability.Incompatible) {
                    lastError = "Porter version is incompatible. "
                        + "Update Porter, then retry.";
                    setState(State.ERROR);
                    return false;
                }
                // Installed but service not running (or unrecognized).
                lastError = "Porter is installed but its service is not "
                    + "running. Open Porter and start it (after a "
                    + "reboot it must be started again), then retry.";
                setState(State.SERVICE_NOT_RUNNING);
                return false;
            }

            PermissionState perm = (PermissionState) await(
                conn::checkPermission, 15000);
            if (!(perm instanceof PermissionState.Granted)) {
                permissionGranted = false;
                setState(State.PERMISSION_REQUIRED);
                if (!requestPermission) {
                    lastError = "Permission has not been granted. "
                        + "Turn the toggle on and tap Allow in Porter.";
                    return false;
                }
                // Suspends until the user answers Porter's dialog;
                // Allow resumes here instantly.
                perm = (PermissionState) await(
                    conn::requestPermission, 120000);
                if (!(perm instanceof PermissionState.Granted)) {
                    boolean permanent = perm instanceof PermissionState.Denied
                        && ((PermissionState.Denied) perm)
                            .getPermanentlyDenied();
                    lastError = permanent
                        ? "Permission denied permanently. Open Porter "
                            + "and allow TapPilotX there, then retry."
                        : "Permission denied in Porter. Turn the "
                            + "toggle on and tap Allow.";
                    setState(State.PERMISSION_DENIED);
                    return false;
                }
            }
            permissionGranted = true;
            setState(State.PERMISSION_GRANTED);
            log("Permission granted (instant callback)");

            setState(State.VERIFYING_SHELL);
            PorterShellResult result = exec(conn,
                "id; echo PORTER_CONNECTION_OK", 20000);
            if (result.getExitCode() != 0
                    || !result.getOutput().contains("PORTER_CONNECTION_OK")) {
                shellVerified = false;
                lastError = "Shell verification failed (exit "
                    + result.getExitCode() + "). Restart Porter and "
                    + "retry; if it repeats, send this log.";
                setState(State.ERROR);
                return false;
            }
            shellVerified = true;
            executionUid = conn.getUid();
            lastSuccessAt = System.currentTimeMillis();
            lastError = "";
            setState(State.CONNECTED);
            log("CONNECTED uid=" + executionUid);
            return true;
        } catch (Exception e) {
            shellVerified = false;
            lastError = "Porter connection failed: " + e.getMessage()
                + " — check Porter is running, allow TapPilotX, "
                + "then retry.";
            log("Connect error: " + e);
            setState(State.ERROR);
            return false;
        }
    }

    private static PorterShellResult exec(PorterConnection conn,
                                          String script, long timeoutMs)
            throws Exception {
        Object r = await(c -> PorterShell.exec(conn,
            new String[]{"sh", "-c", script}, null, c), timeoutMs);
        return (PorterShellResult) r;
    }

    /**
     * Verify Porter fully, then switch Accessibility on via its shell
     * and wait for the service to bind. Worker thread only.
     */
    public static boolean enableAccessibility(Context ctx) {
        try {
            if (PhoneAccessService.instance != null) return true;
            if (!connectBlocking(ctx, false)) return false;
            PorterConnection conn = connection();
            if (conn == null) return false;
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
            PorterShellResult out = exec(conn, script, 20000);
            if (out.getExitCode() != 0
                    || !out.getOutput().contains("ACCESSIBILITY_ENABLE_DONE")) {
                lastError = "Accessibility enable command failed (exit "
                    + out.getExitCode() + ").";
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
    public static boolean isPermissionGranted() { return permissionGranted; }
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
