package com.walid.phoneagent;

import android.content.Context;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Shizuku UserService (official API): runs in a shell-uid (2000) process
 * started by Shizuku. Shizuku instantiates it by reflection, so both a
 * no-arg and a Context constructor are provided.
 */
public class ShellUserService extends IShellService.Stub {
    public ShellUserService() {}
    public ShellUserService(Context context) {}

    private static Thread reader(InputStream in, StringBuilder out) {
        Thread t = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null)
                    synchronized (out) { out.append(line).append('\n'); }
            } catch (Exception ignored) {}
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    @Override public String exec(String script) {
        StringBuilder out = new StringBuilder();
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", script});
            // v3.19 audit: stdout/stderr MUST be drained on side threads.
            // v3.18 read stdout to EOF on this thread before waitFor(20),
            // so a hanging command that kept stdout open blocked in
            // readLine forever and the 20s timeout was unreachable.
            Thread outT = reader(p.getInputStream(), out);
            Thread errT = reader(p.getErrorStream(), out);
            boolean done = p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                outT.join(2000); errT.join(2000);
                synchronized (out) {
                    out.append("[timeout 20s - command killed]\n");
                }
                return out.toString();
            }
            int exit = p.exitValue();
            outT.join(2000); errT.join(2000);
            synchronized (out) {
                out.append("[exit ").append(exit).append("]\n");
            }
        } catch (Exception e) {
            synchronized (out) {
                out.append("FAIL shell exec: ").append(e.getMessage()).append('\n');
            }
        }
        return out.toString();
    }

    @Override public void destroy() {
        System.exit(0);
    }
}
