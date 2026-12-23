package com.walid.phoneagent;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.File;
import java.nio.file.Files;

/** Multi-provider LLM client (v3.22):
 *  - gemini: native generateContent (JSON mode, vision, search grounding,
 *    audio transcription). Model 404/quota 429 -> auto-fallback through
 *    known models (quotas are per model).
 *  - claude: native Anthropic Messages API (text + vision; JSON via prompt).
 *  - openai (ChatGPT), grok, groq, deepseek, openrouter, custom: OpenAI-compatible
 *    /chat/completions (text + image_url vision where the model supports it).
 *  Transient 429/500/502/503/529 and network errors retry with backoff.
 *  Plain HttpURLConnection, no dependencies. Keys come from Prefs only. */
public class LlmClient {
    public interface Logger { void log(String msg); }
    private final Prefs prefs;
    private Logger logger;
    private String preferredModel; // v3.8 dynamic routing (for this call)
    public void setPreferredModel(String m) { preferredModel = m; }
    public String preferredModel() { return preferredModel; }
    // v3.34 hard deadline: a timed-out call must actually stop (model
    // fallback x retries kept running in parallel with the retry).
    private volatile long deadlineAtMs = 0;
    public void setDeadlineMs(long ms) {
        deadlineAtMs = ms > 0 ? System.currentTimeMillis() + ms : 0;
    }
    private void checkDeadline() throws Exception {
        if (deadlineAtMs > 0 && System.currentTimeMillis() > deadlineAtMs)
            throw new Exception("\u23f1\ufe0f The AI reply is taking too long — deadline reached.");
    }
    private long remainingMs() {
        return deadlineAtMs > 0 ? deadlineAtMs - System.currentTimeMillis() : Long.MAX_VALUE;
    }
    // v3.41: alternate Groq agent steps between the two free gpt-oss
    // models so the 8K tokens/min/model free limit is spread over both.
    private static final AtomicInteger GROQ_ROUND_ROBIN = new AtomicInteger();

    public LlmClient(Prefs prefs) { this.prefs = prefs; }
    public void setLogger(Logger l) { logger = l; }
    private void log(String m) { if (logger != null) logger.log(m); }

    /** JSON-mode completion on the selected provider. */
    public String complete(String system, String user) throws Exception {
        String provider = prefs.provider();
        if ("gemini".equals(provider)) return gemini(system, user, true);
        if ("claude".equals(provider)) return withRetry(() -> claude(system, user, true, null));
        if ("groq".equals(provider)) return groq(system, user, true, null);
        return withRetry(() -> openAiCompat(provider, system, user, true, null));
    }

    /**
     * Vision completion (v2.6 screenshot grounding): same JSON action reply,
     * but the model also sees a JPEG screenshot. Gemini inline_data, Claude
     * base64 image block, OpenAI-compatible image_url data URI (vision
     * models only — caller falls back to text on failure, e.g. a text-only
     * DeepSeek/Custom model rejecting the image).
     */
    public String completeVision(String system, String user, String jpegBase64) throws Exception {
        String provider = prefs.provider();
        if ("claude".equals(provider))
            return withRetry(() -> claude(system, user, true, jpegBase64));
        if ("groq".equals(provider)) return groq(system, user, true, jpegBase64);
        if (Prefs.isOpenAiCompatible(provider))
            return withRetry(() -> openAiCompat(provider, system, user, false, jpegBase64));
        Exception last = null;
        for (String model : modelOrder()) {
            checkDeadline();
            try {
                String out = withRetry(() -> geminiVisionOnce(model, system, user, jpegBase64), false);
                if (preferredModel == null && !model.equals(prefs.geminiModel()))
                    prefs.setGeminiModel(model);
                return out;
            } catch (HttpError e) {
                last = e;
                if (e.code == 404 || e.code == 429) { logQuotaSwitch(model, e); continue; }
                throw e;
            }
        }
        throw last != null ? last : new Exception("The vision model did not work.");
    }

    private String geminiVisionOnce(String model, String system, String user, String b64)
            throws Exception {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
            + model + ":generateContent";
        JSONObject body = new JSONObject();
        body.put("systemInstruction", new JSONObject()
            .put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        body.put("contents", new JSONArray().put(new JSONObject()
            .put("role", "user")
            .put("parts", new JSONArray()
                .put(new JSONObject().put("text", user))
                .put(new JSONObject().put("inline_data", new JSONObject()
                    .put("mime_type", "image/jpeg").put("data", b64))))));
        body.put("generationConfig", new JSONObject()
            .put("temperature", 0.2).put("responseMimeType", "application/json"));
        String resp = post(url, body.toString(),
            new String[][]{{"x-goog-api-key", prefs.geminiKey()}});
        JSONObject j = new JSONObject(resp);
        JSONArray candidates = j.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0)
            throw new Exception("Gemini gave no vision reply: " + clip(resp));
        JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (parts != null) for (int i = 0; i < parts.length(); i++)
            sb.append(parts.getJSONObject(i).optString("text"));
        return sb.toString();
    }

    /** Plain-text chat completion (no JSON mode) for Chat mode. */
    public String completePlain(String system, String user) throws Exception {
        String provider = prefs.provider();
        if ("gemini".equals(provider)) return gemini(system, user, false);
        if ("claude".equals(provider)) return withRetry(() -> claude(system, user, false, null));
        if ("groq".equals(provider)) return groq(system, user, false, null);
        return withRetry(() -> openAiCompat(provider, system, user, false, null));
    }

    /** v3.0 Deep Research: Gemini with Google Search grounding + thinking
     *  budget when available; appends grounding sources. Falls back to a
     *  plain completion if grounding/thinking is rejected (400). Every
     *  non-Gemini provider has no grounding here, so it runs plain. */
    public String completeDeep(String system, String user) throws Exception {
        if (!"gemini".equals(prefs.provider())) return completePlain(system, user);
        Exception last = null;
        for (String model : modelOrder()) {
            checkDeadline();
            try {
                return withRetry(() -> geminiDeepOnce(model, system, user), false);
            } catch (HttpError e) {
                last = e;
                if (e.code == 400) {
                    log("🔎 Search grounding/thinking is not available on this model — "
                        + "continuing with deep reasoning without grounding.");
                    return gemini(system, user, false);
                }
                if (e.code == 404 || e.code == 429) { logQuotaSwitch(model, e); continue; }
                throw e;
            }
        }
        throw last != null ? last : new Exception("Deep research failed.");
    }

    private String geminiDeepOnce(String model, String system, String user)
            throws Exception {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
            + model + ":generateContent";
        JSONObject body = new JSONObject();
        body.put("systemInstruction", new JSONObject()
            .put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        body.put("contents", new JSONArray().put(new JSONObject()
            .put("role", "user")
            .put("parts", new JSONArray().put(new JSONObject().put("text", user)))));
        body.put("tools", new JSONArray().put(new JSONObject()
            .put("google_search", new JSONObject())));
        JSONObject gen = new JSONObject().put("temperature", 0.4);
        gen.put("thinkingConfig", new JSONObject().put("thinkingBudget", 8192));
        body.put("generationConfig", gen);
        String resp = post(url, body.toString(),
            new String[][]{{"x-goog-api-key", prefs.geminiKey()}});
        JSONObject j = new JSONObject(resp);
        JSONArray candidates = j.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0)
            throw new Exception("Gemini gave no reply: " + clip(resp));
        JSONObject cand = candidates.getJSONObject(0);
        JSONObject content = cand.optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        StringBuilder out = new StringBuilder();
        if (parts != null) for (int i = 0; i < parts.length(); i++)
            out.append(parts.getJSONObject(i).optString("text"));
        // Grounding sources, when web search was actually used.
        JSONObject gm = cand.optJSONObject("groundingMetadata");
        JSONArray chunks = gm == null ? null : gm.optJSONArray("groundingChunks");
        if (chunks != null && chunks.length() > 0) {
            out.append("\n\nSources:\n");
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < chunks.length(); i++) {
                JSONObject web = chunks.optJSONObject(i) == null ? null
                    : chunks.optJSONObject(i).optJSONObject("web");
                if (web == null) continue;
                String uri = web.optString("uri", "");
                if (uri.isEmpty() || !seen.add(uri)) continue;
                out.append("- ").append(web.optString("title", uri))
                   .append(" — ").append(uri).append("\n");
            }
        }
        return out.toString();
    }

    /** Real ping on the selected provider; reports which model answered. */
    public String testKey() throws Exception {
        String provider = prefs.provider();
        if ("claude".equals(provider)) {
            String out = withRetry(() -> claude("Reply with exactly: OK", "ping", false, null));
            return cleanTestReply(Prefs.providerLabel(provider),
                prefs.providerModel(provider), out);
        }
        if ("groq".equals(provider)) {
            String[] used = new String[1];
            String out = groq("Reply with exactly: OK", "ping", false, null, used);
            return cleanTestReply("Groq", used[0], out);
        }
        if (Prefs.isOpenAiCompatible(provider)) {
            String out = withRetry(() -> openAiCompat(provider,
                "Reply with exactly: OK", "ping", false, null));
            return cleanTestReply(Prefs.providerLabel(provider),
                prefs.providerModel(provider), out);
        }
        Exception last = null;
        for (String model : modelOrder()) {
            try {
                String out = withRetry(() -> geminiOnce(model, "Reply with exactly: OK", "ping", false), false);
                if (!model.equals(prefs.geminiModel())) {
                    prefs.setGeminiModel(model);
                    log("ℹ️ Switched to model " + model + " and saved it (the previous one did not work).");
                }
                return cleanTestReply("Gemini", model, out);
            } catch (HttpError e) {
                last = e;
                if (e.code == 404 || e.code == 429) { logQuotaSwitch(model, e); continue; }
                throw e;
            }
        }
        throw last != null ? last : new Exception("No Gemini model worked.");
    }


    /** v3.42: short clean Test Key result — OK + model name only,
     *  never a long raw model reply. */
    static String cleanTestReply(String label, String model, String out) {
        String t = out == null ? "" : out.trim().replaceAll("\\s+", " ");
        String m = model == null || model.trim().isEmpty() ? "?" : model.trim();
        if (t.toUpperCase(Locale.US).contains("OK"))
            return "\u2705 " + label + " OK \u2014 " + m;
        if (t.length() > 40) t = t.substring(0, 40) + "\u2026";
        return "\u2705 " + label + " reply dilo \u2014 " + m
            + (t.isEmpty() ? "" : " (" + t + ")");
    }

    private List<String> modelOrder() {
        List<String> out = new ArrayList<>();
        if (preferredModel != null && !preferredModel.trim().isEmpty())
            out.add(preferredModel.trim());
        String sel = prefs.geminiModel().trim();
        if (!sel.isEmpty()) out.add(sel);
        for (String m : Prefs.GEMINI_MODELS) if (!out.contains(m)) out.add(m);
        return out;
    }

    private String gemini(String system, String user, boolean json) throws Exception {
        Exception last = null;
        for (String model : modelOrder()) {
            checkDeadline();
            try {
                String out = withRetry(() -> geminiOnce(model, system, user, json), false);
                if (preferredModel == null && !model.equals(prefs.geminiModel())) {
                    prefs.setGeminiModel(model);
                    log("✅ Model " + model + " worked — it has been saved.");
                }
                return out;
            } catch (HttpError e) {
                last = e;
                if (e.code == 404 || e.code == 429) {
                    logQuotaSwitch(model, e);
                    continue;
                }
                throw e;
            }
        }
        throw last != null ? last : new Exception("No Gemini model worked.");
    }

    private interface Call { String run() throws Exception; }

    private void logQuotaSwitch(String model, HttpError e) {
        if (e.code == 429)
            log("⚠️ Model " + model + " is out of quota — trying another model…");
        else
            log("⚠️ Model " + model + " is missing/discontinued (404) — trying another model…");
    }

    private String withRetry(Call call) throws Exception {
        return withRetry(call, true);
    }

    /** Retry transient failures max 2 extra times, backoff. Gemini calls pass
     *  retry429=false: a quota 429 switches model immediately instead of
     *  wasting retries on an exhausted model. */
    private String withRetry(Call call, boolean retry429) throws Exception {
        Exception last = null;
        long[] waits = {1200, 3000};
        for (int attempt = 0; attempt <= waits.length; attempt++) {
            checkDeadline();
            try {
                return call.run();
            } catch (HttpError e) {
                last = e;
                if (!((retry429 && e.code == 429) || e.code == 500 || e.code == 502
                        || e.code == 503 || e.code == 529)
                        || attempt == waits.length) throw e;
                log("⏳ Server busy (" + e.code + ") — retrying in " + (waits[attempt] / 1000) + "s…");
            } catch (IOException e) {
                last = e;
                if (attempt == waits.length)
                    throw new Exception("🌐 Could not connect to the internet/server. Check your connection and try again. ("
                        + e.getMessage() + ")");
                log("⏳ Network problem — retrying…");
            }
            Thread.sleep(waits[attempt]);
        }
        throw last;
    }

    private String geminiOnce(String model, String system, String user, boolean json) throws Exception {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
            + model + ":generateContent";
        JSONObject body = new JSONObject();
        body.put("systemInstruction", new JSONObject()
            .put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        body.put("contents", new JSONArray().put(new JSONObject()
            .put("role", "user")
            .put("parts", new JSONArray().put(new JSONObject().put("text", user)))));
        JSONObject gen = new JSONObject().put("temperature", json ? 0.2 : 0.7);
        if (json) gen.put("responseMimeType", "application/json");
        body.put("generationConfig", gen);
        String resp = post(url, body.toString(),
            new String[][]{{"x-goog-api-key", prefs.geminiKey()}});
        JSONObject j = new JSONObject(resp);
        JSONArray candidates = j.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0)
            throw new Exception("Gemini gave no reply: " + clip(resp));
        JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
        if (content == null) throw new Exception("The Gemini reply seems to have been blocked: " + clip(resp));
        JSONArray parts = content.optJSONArray("parts");
        StringBuilder s = new StringBuilder();
        if (parts != null) for (int i = 0; i < parts.length(); i++)
            s.append(parts.getJSONObject(i).optString("text"));
        return s.toString();
    }


    /**
     * Transcribe a short recording with Gemini generateContent (inline audio).
     * Bangla speech comes back as Roman Bangla (Banglish); English words,
     * names and numbers are preserved. Uses the existing Gemini key and the
     * same model-fallback order as chat/agent calls, regardless of the
     * selected text provider (OpenAI-compatible endpoints get no audio here).
     * Returns "" for silence. Throws with a message on failure.
     */
    public String transcribeAudio(File audio) throws Exception {
        if (prefs.geminiKey().trim().isEmpty())
            throw new Exception("No Gemini API key is set — add a key in Settings, "
                + "or it will try the phone's speech recognition.");
        byte[] bytes = Files.readAllBytes(audio.toPath());
        if (bytes.length == 0) throw new Exception("The recording file was empty.");
        String b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        String prompt =
            "Transcribe this audio exactly as spoken. The speaker mixes Bangla "
            + "and English. Write Bangla words in Roman Bangla (Banglish) using "
            + "Latin letters only — never Bangla script. Keep English words, "
            + "app names, person names and numbers exactly as spoken. "
            + "Output ONLY the transcript, no quotes, no explanation, no "
            + "translation. If there is no speech, output exactly: [silence]";
        Exception last = null;
        for (String model : modelOrder()) {
            // .m4a (MPEG-4/AAC): try audio/mp4 first, audio/aac if the
            // endpoint rejects the container mime type (HTTP 400).
            for (String mime : new String[]{"audio/mp4", "audio/aac"}) {
                try {
                    String out = withRetry(() -> geminiAudioOnce(model, mime, prompt, b64), false);
                    if (preferredModel == null && !model.equals(prefs.geminiModel()))
                    prefs.setGeminiModel(model);
                    String t = out.trim().replaceAll("^\"|\"$", "").trim();
                    return "[silence]".equalsIgnoreCase(t) ? "" : t;
                } catch (HttpError e) {
                    last = e;
                    if (e.code == 400 && "audio/mp4".equals(mime)) continue;
                    if (e.code == 404 || e.code == 429) { logQuotaSwitch(model, e); break; } // next model
                    throw e;
                }
            }
        }
        throw last != null ? last : new Exception("Transcription failed.");
    }

    private String geminiAudioOnce(String model, String mime, String prompt, String b64)
            throws Exception {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
            + model + ":generateContent";
        JSONObject body = new JSONObject();
        body.put("contents", new JSONArray().put(new JSONObject()
            .put("role", "user")
            .put("parts", new JSONArray()
                .put(new JSONObject().put("text", prompt))
                .put(new JSONObject().put("inline_data", new JSONObject()
                    .put("mime_type", mime).put("data", b64))))));
        body.put("generationConfig", new JSONObject().put("temperature", 0.0));
        String resp = post(url, body.toString(),
            new String[][]{{"x-goog-api-key", prefs.geminiKey()}});
        JSONObject j = new JSONObject(resp);
        JSONArray candidates = j.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0)
            throw new Exception("Gemini gave no transcript: " + clip(resp));
        JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
        JSONArray parts = content == null ? null : content.optJSONArray("parts");
        StringBuilder s = new StringBuilder();
        if (parts != null) for (int i = 0; i < parts.length(); i++)
            s.append(parts.getJSONObject(i).optString("text"));
        return s.toString();
    }


    /**
     * v3.40 Groq preset + v3.41 free-limit fixes. OpenAI-compatible
     * endpoint, free-plan models. Text: selected model first (agent
     * steps on the default gpt-oss-20b alternate 20b/120b round-robin
     * so the 8K tokens/min/model free limit spreads over both models).
     * Vision: screenshot goes to multimodal qwen/qwen3.8-27b.
     * 429 handling reads retry-after / x-ratelimit headers: a
     * minute-limit (TPM/RPM) switches model at once, and if every
     * model is minute-limited it waits (v3.42: scaled to the step's
     * remaining time, up to ~45s) and retries BOTH models
     * — it never reports "daily quota sesh" for a minute limit. Only
     * a real daily limit (RPD/TPD) gets the daily message. Empty or
     * truncated (finish_reason=length) replies fall to the next model.
     * All errors plain Bangla, no raw JSON.
     */
    private String groq(String system, String user, boolean jsonMode,
                        String jpegBase64) throws Exception {
        return groq(system, user, jsonMode, jpegBase64, null);
    }

    /** Groq reply was empty or cut off at the output cap. */
    static class EmptyReply extends Exception {
        EmptyReply(String m) { super(m); }
    }

    private String groq(String system, String user, boolean jsonMode,
                        String jpegBase64, String[] usedModel) throws Exception {
        List<String> queue = new ArrayList<>();
        if (jpegBase64 != null) {
            queue.add(Prefs.GROQ_VISION_MODEL);
        } else {
            String sel = prefs.providerModel("groq").trim();
            if (jsonMode && "openai/gpt-oss-20b".equals(sel)
                    && (GROQ_ROUND_ROBIN.getAndIncrement() & 1) == 1) {
                queue.add("openai/gpt-oss-120b");
                queue.add("openai/gpt-oss-20b");
            } else {
                if (!sel.isEmpty()) queue.add(sel);
                for (String m : new String[]{"openai/gpt-oss-20b", "openai/gpt-oss-120b"})
                    if (!queue.contains(m)) queue.add(m);
            }
        }
        // v3.42: remember every model in this round so after a
        // minute-limit wait BOTH text models are retried, not just
        // the last one that failed.
        List<String> roundModels = new ArrayList<>(queue);
        HttpError last = null;
        boolean sawDailyLimit = false;
        boolean sawMinuteLimit = false;
        int minuteWaits = 0;
        int emptyRetries = 0;
        int guard = 0;
        while (!queue.isEmpty() && guard++ < 14) {
            checkDeadline();
            String model = queue.remove(0);
            try {
                String out = withRetry(
                    () -> openAiCompat("groq", model, system, user, jsonMode, jpegBase64),
                    false);
                if (jsonMode) {
                    try { parseAction(out); }
                    catch (Exception bad) { throw new EmptyReply("invalid JSON"); }
                }
                if (usedModel != null) usedModel[0] = model;
                if (jpegBase64 != null)
                    log("\uD83D\uDC41 Groq screenshot check via " + model + ".");
                else if (!model.equals(prefs.providerModel("groq").trim()))
                    log("\u2705 Groq model " + model + " worked.");
                return out;
            } catch (EmptyReply e) {
                // Reasoning ate the output budget / reply cut off:
                // next model, or one retry when it is the only model.
                if (!queue.isEmpty()) {
                    log("\u26A0\uFE0F Groq model " + model
                        + " faka/ordhek reply dilo \u2014 onno model try korchi\u2026");
                    continue;
                }
                if (emptyRetries++ < 1) { queue.add(model); continue; }
                throw new Exception("\u274C Groq faka ba ordhek reply dichhe. "
                    + "Abar try koro, ba Gemini select koro.");
            } catch (HttpError e) {
                last = e;
                if (e.code == 401 || e.code == 403)
                    throw new Exception("\u274C Groq API key ta thik nai ba permission nai "
                        + "\u2014 Settings \u2192 AI Provider-e key ta abar check koro.");
                if (e.code == 404) {
                    if (!queue.isEmpty()) {
                        log("\u26A0\uFE0F Groq model " + model
                            + " pawa jachhe na \u2014 onno model try korchi\u2026");
                        continue;
                    }
                    throw new Exception("\u274C Groq model pawa jachhe na \u2014 Settings "
                        + "\u2192 AI Provider-e model id check koro "
                        + "(openai/gpt-oss-20b).");
                }
                // v3.42: single request bigger than the model's
                // per-minute token limit can never fit by waiting
                // or switching between the two 8K-TPM free models.
                // Plain Bangla, no retry loop.
                if (isGroqOversized(e))
                    throw new Exception("\u274C Groq free limit-er jonno "
                        + "ei request ta beshi boro (minute-e token limit "
                        + "kom). Chhoto task dao, ba Gemini select koro.");
                if (e.code != 429) throw e;
                boolean daily = isGroqDailyLimit(e);
                boolean minute = !daily && isGroqMinuteLimit(e);
                if (daily) sawDailyLimit = true;
                if (minute) sawMinuteLimit = true;
                if (!queue.isEmpty()) {
                    log(daily
                        ? "\u26A0\uFE0F Groq model " + model
                            + "-er daily quota sesh \u2014 onno model try korchi\u2026"
                        : "\u26A0\uFE0F Groq model " + model
                            + " minute-limit-e atke geche \u2014 onno model try korchi\u2026");
                    continue;
                }
                // Every model limited. A minute limit resets soon:
                // wait retry-after (bounded) and retry the same model
                // instead of falsely reporting the daily quota.
                long waitMs = groqRetryWaitMs(e, remainingMs());
                if (!daily && minuteWaits < 2 && waitMs > 0) {
                    minuteWaits++;
                    log("\u23F3 Groq minute-limit \u2014 " + Math.max(1, waitMs / 1000)
                        + "s wait kore duita model-ei nijei abar try korchi\u2026");
                    Thread.sleep(waitMs);
                    queue.addAll(roundModels);
                    continue;
                }
                if (sawDailyLimit && !sawMinuteLimit)
                    throw new Exception(jpegBase64 != null
                        ? "\u274C Groq screenshot model-er daily free quota sesh. "
                            + "Kal abar try koro, ba screenshot check-er jonno Gemini select koro."
                        : "\u274C Groq daily free quota sesh (dine 100 request/model). "
                            + "Kal abar try koro, ba Gemini select koro.");
                throw new Exception("\u274C Groq free limit-e atke ache "
                    + "(minute-e token limit kom). "
                    + "1 minute pore abar try koro, ba Gemini select koro.");
            }
        }
        throw last != null ? last : new Exception("Groq reply dilo na.");
    }

    /** Daily (RPD/TPD) limit: remaining-requests header hits 0, or the
     *  error body names a per-day limit. */
    private static boolean isGroqDailyLimit(HttpError e) {
        if (e.remainingRequests == 0) return true;
        String b = e.body == null ? "" : e.body.toLowerCase(Locale.US);
        return b.contains("per day") || b.contains("daily")
            || b.contains("requests per day") || b.contains("tokens per day");
    }

    /** Minute (TPM/RPM) limit: remaining-tokens header hits 0, the body
     *  names a per-minute limit, or retry-after is short. */
    private static boolean isGroqMinuteLimit(HttpError e) {
        if (e.remainingTokens == 0) return true;
        String b = e.body == null ? "" : e.body.toLowerCase(Locale.US);
        if (b.contains("per minute")) return true;
        return e.retryAfterSec >= 0 && e.retryAfterSec <= 120;
    }

    /** v3.42: one request larger than the per-minute token limit
     *  (Groq says "Request too large ... Limit 8000, Requested N",
     *  sometimes HTTP 413). Waiting/switching cannot fix it. */
    static boolean isGroqOversized(HttpError e) {
        if (e.code == 413) return true;
        String b = e.body == null ? "" : e.body.toLowerCase(Locale.US);
        return b.contains("request too large") || b.contains("too large for model")
            || b.contains("exceeds the") && b.contains("token")
            || b.contains("maximum context") || b.contains("context length");
    }

    /** v3.42 bounded wait from retry-after / reset-tokens, scaled
     *  to the time left in this step: up to ~45s (v3.41 capped at
     *  20s, so a 25-40s TPM reset killed the step), always leaving
     *  ~12s for the retry call itself. -1 = no useful wait fits. */
    static long groqRetryWaitMs(HttpError e, long remainingMs) {
        double sec = e.retryAfterSec;
        if (sec < 0) sec = e.resetTokensSec;
        if (sec < 0) sec = 5; // minute limit, no header: short default
        long want = (long) (sec * 1000) + 500;
        long cap = Math.min(45000L, remainingMs - 12000L);
        long wait = Math.min(want, cap);
        return wait >= 1000 ? wait : -1;
    }

    // ---- OpenAI-compatible providers (openai/grok/groq/deepseek/openrouter/custom) ----

    private String openAiCompat(String provider, String system, String user,
                                boolean jsonMode, String jpegBase64) throws Exception {
        return openAiCompat(provider, null, system, user, jsonMode, jpegBase64);
    }

    private String openAiCompat(String provider, String modelOverride, String system,
                                String user, boolean jsonMode, String jpegBase64)
            throws Exception {
        String label = Prefs.providerLabel(provider);
        String key = prefs.providerKey(provider).trim();
        if (key.isEmpty())
            throw new Exception("No API key saved for " + label
                + ". Add it in Settings \u2192 AI Provider.");
        String model = modelOverride != null && !modelOverride.trim().isEmpty()
            ? modelOverride.trim() : prefs.providerModel(provider).trim();
        if (model.isEmpty())
            throw new Exception("No model set for " + label
                + ". Enter the exact model id in Settings \u2192 AI Provider.");
        String base = prefs.providerBase(provider).trim();
        if (base.isEmpty())
            throw new Exception("No base URL set for " + label
                + ". Enter it in Settings \u2192 AI Provider (usually ending in /v1).");
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String url = base.endsWith("/chat/completions") ? base : base + "/chat/completions";

        Object userContent;
        if (jpegBase64 == null) {
            userContent = user;
        } else {
            userContent = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", user))
                .put(new JSONObject().put("type", "image_url").put("image_url",
                    new JSONObject().put("url", "data:image/jpeg;base64," + jpegBase64)));
        }
        JSONArray messages = new JSONArray()
            .put(new JSONObject().put("role", "system").put("content", system))
            .put(new JSONObject().put("role", "user").put("content", userContent));

        // Some endpoints/models reject response_format or a non-default
        // temperature with 400/422. Degrade step by step instead of failing:
        // (json+temperature) -> (json only) -> (plain). The system prompt
        // already demands JSON, so the last step still works for actions.
        boolean[][] attempts = jsonMode
            ? new boolean[][]{{true, true}, {true, false}, {false, false}}
            : new boolean[][]{{false, true}, {false, false}};
        HttpError last = null;
        for (int i = 0; i < attempts.length; i++) {
            JSONObject body = new JSONObject();
            body.put("model", model);
            if (attempts[i][1]) body.put("temperature", jsonMode ? 0.2 : 0.7);
            if ("groq".equals(provider)) {
                // v3.41: Groq default output cap is only 1024 and the
                // gpt-oss models reason at medium effort by default, so
                // reasoning can eat the whole budget and return empty /
                // truncated JSON. Raise the cap and ask for low-effort
                // reasoning (supported by gpt-oss-20b/120b and
                // qwen3.8-27b per Groq docs). Groq path only — other
                // providers never see these parameters.
                body.put("max_completion_tokens", 4096);
                if (model.startsWith("openai/gpt-oss")
                        || model.equals(Prefs.GROQ_VISION_MODEL))
                    body.put("reasoning_effort", "low");
            }
            body.put("messages", messages);
            if (attempts[i][0])
                body.put("response_format", new JSONObject().put("type", "json_object"));
            String resp;
            try {
                resp = post(url, body.toString(),
                    new String[][]{{"Authorization", "Bearer " + key}});
            } catch (HttpError e) {
                last = e;
                if ((e.code == 400 || e.code == 422) && i < attempts.length - 1) continue;
                throw e;
            }
            JSONObject j = new JSONObject(resp);
            JSONArray choices = j.optJSONArray("choices");
            if (choices == null || choices.length() == 0)
                throw new Exception(label + " returned no reply: " + clip(resp));
            JSONObject choice = choices.getJSONObject(0);
            JSONObject msg = choice.optJSONObject("message");
            String text = msg == null ? "" : contentText(msg.opt("content"));
            if ("groq".equals(provider)
                    && (text.trim().isEmpty()
                        || "length".equals(choice.optString("finish_reason"))))
                throw new EmptyReply("Groq reply empty/truncated (finish_reason="
                    + choice.optString("finish_reason") + ")");
            return text;
        }
        throw last != null ? last : new Exception(label + " request failed.");
    }

    /** Message content is normally a string; some endpoints return parts. */
    private static String contentText(Object content) {
        if (content == null) return "";
        if (content instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            JSONArray parts = (JSONArray) content;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) sb.append(part.optString("text"));
            }
            return sb.toString();
        }
        return String.valueOf(content);
    }

    // ---- Claude (native Anthropic Messages API) ----

    private String claude(String system, String user, boolean jsonMode,
                          String jpegBase64) throws Exception {
        String key = prefs.providerKey("claude").trim();
        if (key.isEmpty())
            throw new Exception("No API key saved for Claude. "
                + "Add it in Settings \u2192 AI Provider.");
        String model = prefs.providerModel("claude").trim();
        if (model.isEmpty())
            throw new Exception("No model set for Claude. "
                + "Enter the exact model id in Settings \u2192 AI Provider.");
        // Messages API has no JSON mode: ask for it in the system prompt
        // (parseAction also strips fences/prose, so this is reliable enough).
        String sys = jsonMode
            ? system + "\n\nRespond with a single valid JSON object only. "
                + "No markdown fences, no explanation outside the JSON."
            : system;
        Object userContent;
        if (jpegBase64 == null) {
            userContent = user;
        } else {
            userContent = new JSONArray()
                .put(new JSONObject().put("type", "image").put("source", new JSONObject()
                    .put("type", "base64").put("media_type", "image/jpeg")
                    .put("data", jpegBase64)))
                .put(new JSONObject().put("type", "text").put("text", user));
        }
        // Some newer Claude models reject a non-default temperature (400);
        // retry once without it instead of failing the task.
        String resp = null;
        for (boolean withTemp : new boolean[]{true, false}) {
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("max_tokens", jsonMode ? 4096 : 8192);
            if (withTemp) body.put("temperature", jsonMode ? 0.2 : 0.7);
            body.put("system", sys);
            body.put("messages", new JSONArray().put(new JSONObject()
                .put("role", "user").put("content", userContent)));
            try {
                resp = post("https://api.anthropic.com/v1/messages", body.toString(),
                    new String[][]{{"x-api-key", key}, {"anthropic-version", "2023-06-01"}});
                break;
            } catch (HttpError e) {
                if (!withTemp || e.code != 400) throw e;
            }
        }
        JSONObject j = new JSONObject(resp);
        JSONArray content = j.optJSONArray("content");
        StringBuilder sb = new StringBuilder();
        if (content != null) for (int i = 0; i < content.length(); i++) {
            JSONObject block = content.optJSONObject(i);
            if (block != null && "text".equals(block.optString("type")))
                sb.append(block.optString("text"));
        }
        if (sb.length() == 0)
            throw new Exception("Claude returned no text reply: " + clip(resp));
        return sb.toString();
    }

    static class HttpError extends Exception {
        final int code;
        final String body;
        // v3.41 Groq rate-limit headers (docs: retry-after only on 429;
        // x-ratelimit-*-requests = daily RPD, *-tokens = per-minute TPM).
        double retryAfterSec = -1;
        long remainingRequests = -1;
        long remainingTokens = -1;
        double resetTokensSec = -1;
        HttpError(int code, String body) {
            super(friendly(code, body));
            this.code = code;
            this.body = body;
        }
        static String friendly(int code, String body) {
            String hint;
            if (code == 400) hint = "Problem with the request — check the API key or model name.";
            else if (code == 401 || code == 403) hint = "Wrong API key or no permission — check the key again in Settings.";
            else if (code == 404) hint = "That model was not found / has been discontinued.";
            else if (code == 429) {
                String b = body == null ? "" : body;
                if (b.contains("PerDay") || b.contains("per day") || b.contains("Per day"))
                    hint = "Today's quota is used up — it resets around 2 pm, or add a key from another Google account.";
                else if (b.contains("PerMinute") || b.contains("per minute"))
                    hint = "Per-minute limit reached — try again in 1 minute.";
                else
                    hint = "Quota used up — try again in a little while, or add a key from another Google account.";
                return "❌ " + hint + " (HTTP 429)";
            }
            else if (code >= 500) hint = "Server problem — try again in a little while.";
            else hint = "Server error.";
            return "❌ " + hint + " (HTTP " + code + ": " + clip(body) + ")";
        }
    }

    private String post(String urlStr, String json, String[][] headers) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        checkDeadline();
        long rem = remainingMs();
        conn.setConnectTimeout((int) Math.max(1000, Math.min(20000, rem)));
        conn.setReadTimeout((int) Math.max(1000, Math.min(60000, rem)));
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        for (String[] h : headers) conn.setRequestProperty(h[0], h[1]);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder s = new StringBuilder();
        if (in != null) try (BufferedReader r = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line; while ((line = r.readLine()) != null) s.append(line);
        }
        if (code < 200 || code >= 300) {
            HttpError err = new HttpError(code, s.toString());
            err.retryAfterSec = parseSeconds(conn.getHeaderField("retry-after"));
            err.remainingRequests = parseLong(conn.getHeaderField("x-ratelimit-remaining-requests"));
            err.remainingTokens = parseLong(conn.getHeaderField("x-ratelimit-remaining-tokens"));
            err.resetTokensSec = parseDuration(conn.getHeaderField("x-ratelimit-reset-tokens"));
            throw err;
        }
        return s.toString();
    }

    private static double parseSeconds(String v) {
        if (v == null) return -1;
        try { return Double.parseDouble(v.trim()); } catch (Exception e) { return -1; }
    }

    private static long parseLong(String v) {
        if (v == null) return -1;
        try { return Long.parseLong(v.trim()); } catch (Exception e) { return -1; }
    }

    /** Groq reset headers are Go durations like "7.66s" or "2m59.56s". */
    static double parseDuration(String v) {
        if (v == null) return -1;
        String t = v.trim().toLowerCase(Locale.US);
        try {
            double total = 0;
            java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+(?:\\.\\d+)?)(ms|s|m|h)").matcher(t);
            boolean any = false;
            while (m.find()) {
                any = true;
                double n = Double.parseDouble(m.group(1));
                String unit = m.group(2);
                total += "ms".equals(unit) ? n / 1000
                    : "s".equals(unit) ? n
                    : "m".equals(unit) ? n * 60 : n * 3600;
            }
            return any ? total : -1;
        } catch (Exception e) { return -1; }
    }

    private static String clip(String v) {
        if (v == null) return "";
        return v.length() > 400 ? v.substring(0, 400) + "…" : v;
    }

    /** Robust JSON extraction/repair: strips fences/prose, fixes trailing commas. */
    public static JSONObject parseAction(String raw) throws Exception {
        if (raw == null) throw new Exception("Empty LLM reply");
        String t = raw.replaceAll("(?s)```(?:json)?", "").trim();
        int start = t.indexOf('{');
        int end = t.lastIndexOf('}');
        if (start < 0 || end <= start) throw new Exception("No JSON object in reply: " + clip(raw));
        String json = t.substring(start, end + 1);
        try {
            return new JSONObject(json);
        } catch (Exception e) {
            String fixed = json.replaceAll(",\\s*([}\\]])", "$1")
                               .replaceAll("(?m)^\\s*//.*$", "");
            return new JSONObject(fixed);
        }
    }
}
