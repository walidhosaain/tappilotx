package com.walid.phoneagent;
import android.app.Application;
/** v3.18: register Shizuku binder listeners at process start (official
 *  sample does this in Application), so binder/permission state is
 *  correct even when AgentService starts without MainActivity. */
public class PhoneAgentApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        try { ShizukuClient.init(this); } catch (Throwable ignored) {}
    }
}
