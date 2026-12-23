package com.walid.phoneagent;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** App-private settings. API keys live ONLY here (MODE_PRIVATE, no backup,
 *  never baked into the APK). v3.8: keys are encrypted with Android
 *  Keystore AES-GCM; an old plaintext key is verified and migrated, and
 *  if encryption fails the plaintext stays (the key is never lost). */
public class Prefs {
    public static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";
    public static final String[] GEMINI_MODELS = {
        "gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-2.5-flash-lite"};

    // ---- multi-AI providers (v3.22) ----
    // Storage per provider id: "<id>_key" (+ "_enc" when Keystore-encrypted,
    // same mechanism as before), "<id>_model", and "<id>_base" for the
    // OpenAI-compatible providers. This keeps the legacy keys untouched:
    // gemini_key/gemini_model and openai_key/openai_model/openai_base are
    // exactly the gemini/openai entries of this scheme, so existing saved
    // keys and models carry over with no migration.
    public static final String[] PROVIDERS = {
        "gemini", "openai", "claude", "grok", "groq", "deepseek", "openrouter", "custom"};
    public static final String[] PROVIDER_LABELS = {
        "Gemini", "ChatGPT", "Claude", "Grok", "Groq", "DeepSeek", "OpenRouter", "Custom"};
    // v3.40 Groq free-plan models (verified 2026-12-22): fast text default,
    // stronger text fallback, multimodal model for screenshot vision.
    public static final String[] GROQ_MODELS = {
        "openai/gpt-oss-20b", "openai/gpt-oss-120b", "qwen/qwen3.8-27b"};
    public static final String GROQ_VISION_MODEL = "qwen/qwen3.8-27b";

    /** Unknown/legacy values fall back to Gemini (the previous default). */
    public static String normalizeProvider(String v) {
        if (v != null) {
            String t = v.trim().toLowerCase();
            for (String id : PROVIDERS) if (id.equals(t)) return id;
        }
        return "gemini";
    }
    public static String providerLabel(String provider) {
        String id = normalizeProvider(provider);
        for (int i = 0; i < PROVIDERS.length; i++)
            if (PROVIDERS[i].equals(id)) return PROVIDER_LABELS[i];
        return "Gemini";
    }
    /** Editable default model per provider. Custom has no universal default,
     *  so it starts empty and the user enters their endpoint's model id. */
    public static String defaultModel(String provider) {
        switch (normalizeProvider(provider)) {
            case "openai": return "gpt-4o-mini";
            case "claude": return "claude-sonnet-4-5";
            case "grok": return "grok-4";
            case "groq": return "openai/gpt-oss-20b";
            case "deepseek": return "deepseek-chat";
            case "openrouter": return "openai/gpt-4o-mini";
            case "custom": return "";
            default: return DEFAULT_MODEL;
        }
    }
    /** Default base URL. Gemini/Claude use fixed native endpoints (shown for
     *  reference, not editable); Custom starts empty on purpose so a key is
     *  never sent to a guessed endpoint. */
    public static String defaultBase(String provider) {
        switch (normalizeProvider(provider)) {
            case "openai": return "https://api.openai.com/v1";
            case "claude": return "https://api.anthropic.com/v1";
            case "grok": return "https://api.x.ai/v1";
            case "groq": return "https://api.groq.com/openai/v1";
            case "deepseek": return "https://api.deepseek.com/v1";
            case "openrouter": return "https://openrouter.ai/api/v1";
            case "custom": return "";
            default: return "https://generativelanguage.googleapis.com/v1beta";
        }
    }
    /** True for providers spoken to via OpenAI-compatible /chat/completions. */
    public static boolean isOpenAiCompatible(String provider) {
        String id = normalizeProvider(provider);
        return !"gemini".equals(id) && !"claude".equals(id);
    }
    private final SharedPreferences sp;
    public Prefs(Context c) {
        sp = c.getSharedPreferences("phone_agent", Context.MODE_PRIVATE);
        migrateKeyEncryption();
        // Migrate retired default (404 for new users) to current model.
        if ("gemini-2.5-flash".equals(sp.getString("gemini_model", "")))
            sp.edit().putString("gemini_model", DEFAULT_MODEL).apply();
    }
    public void setGeminiModel(String v) { sp.edit().putString("gemini_model", v).apply(); }
    // ---- user name onboarding (v3.0) ----
    /** True if this install already had data before v3.0 (existing user). */
    public boolean hasExistingData() {
        for (String id : PROVIDERS) if (!providerKey(id).isEmpty()) return true;
        return sp.contains("history") || sp.contains("records")
            || sp.contains("chat_threads") || sp.contains("flows");
    }
    public String userName() {
        String n = sp.getString("user_name", "");
        if (n != null && !n.trim().isEmpty()) return n.trim();
        return hasExistingData() ? "Walid" : "";
    }
    public boolean nameOnboarded() {
        return sp.getBoolean("name_onboarded", false) || hasExistingData();
    }
    public void setUserName(String v) {
        String n = v == null ? "" : v.trim();
        if (n.isEmpty()) n = "Walid";
        if (n.length() > 40) n = n.substring(0, 40).trim();
        sp.edit().putString("user_name", n).putBoolean("name_onboarded", true).apply();
    }

    public String provider() { return normalizeProvider(sp.getString("provider", "gemini")); }
    public void setProvider(String v) {
        sp.edit().putString("provider", normalizeProvider(v)).apply();
    }
    /** Saved API key for one provider ("" if none). Encrypted at rest. */
    public String providerKey(String provider) {
        return readKey(normalizeProvider(provider) + "_key");
    }
    /** Saved model for one provider, or its editable default. */
    public String providerModel(String provider) {
        String id = normalizeProvider(provider);
        String m = sp.getString(id + "_model", "");
        if (m == null || m.trim().isEmpty()) return defaultModel(id);
        m = m.trim();
        if ("gemini".equals(id) && "gemini-2.5-flash".equals(m)) return DEFAULT_MODEL;
        return m;
    }
    /** Saved base URL for one provider, or its default ("" only for Custom). */
    public String providerBase(String provider) {
        String id = normalizeProvider(provider);
        String b = sp.getString(id + "_base", "");
        return b == null || b.trim().isEmpty() ? defaultBase(id) : b.trim();
    }
    public void setProviderKey(String provider, String key) {
        writeKey(normalizeProvider(provider) + "_key", key == null ? "" : key.trim());
    }
    public void setProviderModel(String provider, String model) {
        String id = normalizeProvider(provider);
        String m = model == null ? "" : model.trim();
        if ("gemini".equals(id) && "gemini-2.5-flash".equals(m)) m = DEFAULT_MODEL;
        sp.edit().putString(id + "_model", m).apply();
    }
    public void setProviderBase(String provider, String base) {
        sp.edit().putString(normalizeProvider(provider) + "_base",
            base == null ? "" : base.trim()).apply();
    }
    /** Save one provider's key + model (+ base when non-null) in one go;
     *  other providers' saved values are left untouched. */
    public void saveProviderSettings(String provider, String key,
                                     String model, String base) {
        setProviderKey(provider, key);
        setProviderModel(provider, model);
        if (base != null) setProviderBase(provider, base);
    }
    public boolean hasKey(String provider) { return !providerKey(provider).trim().isEmpty(); }
    // Legacy accessors (existing callers + saved prefs keys unchanged).
    public String geminiKey() { return providerKey("gemini"); }
    public String geminiModel() { return providerModel("gemini"); }
    public String openaiBase() { return providerBase("openai"); }
    public String openaiKey() { return providerKey("openai"); }
    public String openaiModel() { return providerModel("openai"); }
    /** Important confirmations (password/sign-in/payment) — default ON.
     *  Migrates the old blanket "confirmations" value. */
    public boolean confirmations() {
        return sp.getBoolean("confirm_important", sp.getBoolean("confirmations", true));
    }
    // Optional per-category confirmations — default OFF (v2.2 policy:
    // small explicitly-tasked actions do not ask approval).
    public boolean confirmSend() { return sp.getBoolean("confirm_send", false); }
    public void setConfirmSend(boolean v) { sp.edit().putBoolean("confirm_send", v).apply(); }
    public boolean confirmSubmitOrder() { return sp.getBoolean("confirm_submit_order", false); }
    public void setConfirmSubmitOrder(boolean v) { sp.edit().putBoolean("confirm_submit_order", v).apply(); }
    public boolean confirmDownloadInstall() { return sp.getBoolean("confirm_download_install", false); }
    public void setConfirmDownloadInstall(boolean v) { sp.edit().putBoolean("confirm_download_install", v).apply(); }
    public boolean confirmDelete() { return sp.getBoolean("confirm_delete", false); }
    public void setConfirmDelete(boolean v) { sp.edit().putBoolean("confirm_delete", v).apply(); }
    // ---- voice (v2.3: listen-only; agent does NOT talk back) ----
    /** Optional spoken confirmation prompt only. Default OFF (v2.3). */
    public boolean spokenConfirm() { return sp.getBoolean("spoken_confirm", false); }
    public void setSpokenConfirm(boolean v) { sp.edit().putBoolean("spoken_confirm", v).apply(); }
    // ---- wake word "Hey CCC" (v2.3) ----
    public boolean wakeEnabled() { return sp.getBoolean("wake_enabled", false); }
    public void setWakeEnabled(boolean v) { sp.edit().putBoolean("wake_enabled", v).apply(); }
    /** strict | normal | loose */
    public String wakeSensitivity() { return sp.getString("wake_sensitivity", "normal"); }
    public void setWakeSensitivity(String v) { sp.edit().putString("wake_sensitivity", v).apply(); }
    public String wakeCustom() { return sp.getString("wake_custom", "hey ccc"); }
    public void setWakeCustom(String v) {
        sp.edit().putString("wake_custom",
            v == null || v.trim().isEmpty() ? "hey ccc" : v.trim().toLowerCase()).apply();
    }
    /** Max agent steps per task. 0 = unlimited (default, v2.2). */
    public int stepLimit() { return Math.max(0, sp.getInt("step_limit", 0)); }
    public void setStepLimit(int v) { sp.edit().putInt("step_limit", Math.max(0, v)).apply(); }
    public boolean bankingAsk() { return sp.getBoolean("banking_ask", true); }

    public void saveSettings(String geminiKey, String geminiModel, String base,
                             String openaiKey, String openaiModel,
                             boolean confirmations, boolean bankingAsk) {
        writeKey("gemini_key", geminiKey.trim());
        writeKey("openai_key", openaiKey.trim());
        sp.edit()
            .putString("gemini_model", geminiModel.trim().isEmpty() || "gemini-2.5-flash".equals(geminiModel.trim()) ? DEFAULT_MODEL : geminiModel.trim())
            .putString("openai_base", base.trim())
            .putString("openai_model", openaiModel.trim())
            .putBoolean("confirm_important", confirmations)
            .putBoolean("banking_ask", bankingAsk)
            .apply();
    }

    /** True when the currently selected provider has a saved key. */
    public boolean hasKey() { return hasKey(provider()); }

    public List<String> history() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("history", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } catch (Exception ignored) {}
        return out;
    }

    public void addHistory(String task) {
        List<String> h = history();
        h.remove(task);
        h.add(0, task);
        while (h.size() > 20) h.remove(h.size() - 1);
        sp.edit().putString("history", new JSONArray(h).toString()).apply();
    }

    public void clearHistory() { sp.edit().remove("history").remove("records").apply(); }
    public void clearChat() { sp.edit().remove("chat_threads").apply(); }
    public void clearFlows() { sp.edit().remove("flows").apply(); }
    public void setConfirmations(boolean v) { sp.edit().putBoolean("confirm_important", v).apply(); }
    public void setBankingAsk(boolean v) { sp.edit().putBoolean("banking_ask", v).apply(); }

    // ---- appearance ----
    public String themeMode(){return sp.getString("theme_mode","dark");}
    public void setThemeMode(String v){sp.edit().putString("theme_mode",v).apply();}
    public int accent(){int v=sp.getInt("accent",0xFF6366F1); return v==0xFF38BDF8?0xFF6366F1:v;} // v2.1: indigo default
    public void setAccent(int v){sp.edit().putInt("accent",v).apply();}
    public float fontScale(){return sp.getFloat("font_scale",1f);}
    public void setFontScale(float v){sp.edit().putFloat("font_scale",v).apply();}
    public String transition(){return sp.getString("transition","slide");}
    public void setTransition(String v){sp.edit().putString("transition",v).apply();}
    public float animSpeed(){return sp.getFloat("anim_speed",1f);}
    public void setAnimSpeed(float v){sp.edit().putFloat("anim_speed",v).apply();}

    // ---- task records: [{id,task,time,status,steps:[{text,status}]}] ----
    public JSONArray records(){
        try{String r=sp.getString("records",null); if(r!=null) return new JSONArray(r);}catch(Exception ignored){}
        JSONArray out=new JSONArray();
        try{for(String t:history()){JSONObject o=new JSONObject();o.put("id",System.nanoTime()+out.length());o.put("task",t);o.put("time",System.currentTimeMillis());o.put("status","done");o.put("steps",new JSONArray());out.put(o);}}catch(Exception ignored){}
        return out;
    }
    public void saveRecords(JSONArray a){sp.edit().putString("records",a.toString()).apply();}
    public long addRecord(String task,String status){
        JSONArray a=records(); long id=System.currentTimeMillis();
        try{JSONObject o=new JSONObject();o.put("id",id);o.put("task",task);o.put("time",id);o.put("status",status);o.put("steps",new JSONArray());
        JSONArray n=new JSONArray();n.put(o);for(int i=0;i<a.length()&&i<49;i++)n.put(a.get(i));saveRecords(n);}catch(Exception ignored){}
        addHistory(task); return id;
    }
    public void updateRecord(long id,String status,String stepText,String stepStatus){
        JSONArray a=records();
        try{for(int i=0;i<a.length();i++){JSONObject o=a.getJSONObject(i);if(o.optLong("id")==id){
            if(status!=null)o.put("status",status);
            if(stepText!=null){JSONArray st=o.optJSONArray("steps");if(st==null){st=new JSONArray();o.put("steps",st);}
                boolean found=false;
                for(int j=st.length()-1;j>=0;j--){JSONObject so=st.getJSONObject(j);if(stepText.equals(so.optString("text"))&&!"done".equals(so.optString("status"))){so.put("status",stepStatus);found=true;break;}}
                if(!found){JSONObject so=new JSONObject();so.put("text",stepText);so.put("status",stepStatus);st.put(so);}}
            break;}}}catch(Exception ignored){}
        saveRecords(a);
    }

    // ---- chat threads (v2.2): [{id,title,time,messages:[{role,text,time}]}] ----
    public JSONArray chatThreads() {
        try { return new JSONArray(sp.getString("chat_threads", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public void saveChatThreads(JSONArray a) {
        sp.edit().putString("chat_threads", a.toString()).apply();
    }
    /** v3.2: active chat session survives restart. */
    public long activeChatId() { return sp.getLong("active_chat_id", -1); }
    public void setActiveChatId(long id) { sp.edit().putLong("active_chat_id", id).apply(); }
    /** Quick API-key setup: paste + save for one provider and select it;
     *  nothing else (model/base/other providers) is touched. */
    public void setProviderKeyOnly(String provider, String key) {
        String id = normalizeProvider(provider);
        writeKey(id + "_key", key == null ? "" : key.trim());
        sp.edit().putString("provider", id).apply();
    }
    /** v3.2 quick API-key setup (legacy): Gemini key only. */
    public void setGeminiKeyOnly(String key) { setProviderKeyOnly("gemini", key); }
    public boolean chatSpeak() { return sp.getBoolean("chat_speak", false); } // v2.3 default OFF, unused
    public void setChatSpeak(boolean v) { sp.edit().putBoolean("chat_speak", v).apply(); }

    // ---- running overlay position / collapsed orb (v2.4) ----
    public int overlayX() { return sp.getInt("overlay_x", -1); }
    public int overlayY() { return sp.getInt("overlay_y", -1); }
    public boolean overlayCollapsed() { return sp.getBoolean("overlay_collapsed", false); }
    public void setOverlayPos(int x, int y, boolean collapsed) {
        sp.edit().putInt("overlay_x", x).putInt("overlay_y", y)
            .putBoolean("overlay_collapsed", collapsed).apply();
    }

    // ---- test scoreboard (v2.6): [{id,title,task,version,result,time}] ----
    public JSONArray scoreboard() {
        try { return new JSONArray(sp.getString("scoreboard", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public void saveScoreboard(JSONArray a) {
        sp.edit().putString("scoreboard", a.toString()).apply();
    }
    /** Record/replace the result for one test id on one app version. */
    public void recordScore(String id, String title, String task,
                            String version, String result) {
        JSONArray a = scoreboard();
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("id")) && version.equals(o.optString("version")))
                    continue; // replaced below
                out.put(o);
            }
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("title", title); o.put("task", task);
            o.put("version", version); o.put("result", result);
            o.put("time", System.currentTimeMillis());
            out.put(o);
        } catch (Exception ignored) {}
        saveScoreboard(out);
    }

    // ---- scheduled tasks (v3.0): [{id,task,time,repeat,enabled}] ----
    public JSONArray schedules() {
        try { return new JSONArray(sp.getString("schedules", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    public void saveSchedules(JSONArray a) {
        sp.edit().putString("schedules", a.toString()).apply();
    }

    // ---- automation flows: [{name,steps:[{type,value}]}] ----
    public JSONArray flows(){try{return new JSONArray(sp.getString("flows","[]"));}catch(Exception e){return new JSONArray();}}
    public void saveFlows(JSONArray a){sp.edit().putString("flows",a.toString()).apply();}

    // ---- v3.7 handbook layer storage (queue/memory JSON) ----
    public String raw(String key, String def) { return sp.getString(key, def); }
    public void putRaw(String key, String v) { sp.edit().putString(key, v).apply(); }

    // ---- v3.8 Keystore encryption for API keys ----
    private String readKey(String name) {
        String enc = sp.getString(name + "_enc", "");
        if (enc != null && !enc.isEmpty()) {
            String dec = SecureKeys.decrypt(enc);
            if (dec != null) return dec;
            // decrypt failed -> plaintext fallback (if kept during migration)
        }
        String plain = sp.getString(name, "");
        return plain == null ? "" : plain;
    }
    private void writeKey(String name, String value) {
        if (value == null || value.isEmpty()) {
            sp.edit().remove(name).remove(name + "_enc").apply();
            return;
        }
        String enc = SecureKeys.encrypt(value);
        if (enc != null && value.equals(SecureKeys.decrypt(enc))) {
            sp.edit().putString(name + "_enc", enc).remove(name).apply();
        } else {
            // If encryption does not work, keep plaintext — the key must not be lost.
            sp.edit().putString(name, value).remove(name + "_enc").apply();
        }
    }
    private void migrateKeyEncryption() {
        for (String id : PROVIDERS) {
            String name = id + "_key";
            String plain = sp.getString(name, "");
            String enc = sp.getString(name + "_enc", "");
            if (plain != null && !plain.isEmpty()
                    && (enc == null || enc.isEmpty()))
                writeKey(name, plain);
        }
    }
    public boolean keysEncrypted() {
        for (String id : PROVIDERS)
            if (!sp.getString(id + "_key_enc", "").isEmpty()) return true;
        return false;
    }
}
