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
import java.io.File;
import java.nio.file.Files;

/** Multi-provider LLM client (v3.22):
 *  - gemini: native generateContent (JSON mode, vision, search grounding,
 *    audio transcription). Model 404/quota 429 -> auto-fallback through
 *    known models (quotas are per model).
 *  - claude: native Anthropic Messages API (text + vision; JSON via prompt).
 *  - openai (ChatGPT), grok, deepseek, openrouter, custom: OpenAI-compatible
 *    /chat/completions (text + image_url vision where the model supports it).
 *  Transient 429/500/502/503/529 and network errors retry with backoff.
 *  Plain HttpURLConnection, no dependencies. Keys come from Prefs only. */
public class LlmClient {
    public interface Logger { void log(String msg); }
    private final Prefs prefs;
    private Logger logger;
    private String preferredModel; // v3.8 dynamic routing (for this call)
    public void setPreferredModel(String m) { preferredModel = m; }
    public LlmClient(Prefs prefs) { this.prefs = prefs; }
    public void setLogger(Logger l) { logger = l; }
    private void log(String m) { if (logger != null) logger.log(m); }

    /** JSON-mode completion on the selected provider. */
    public String complete(String system, String user) throws Exception {
        String provider = prefs.provider();
        if ("gemini".equals(provider)) return gemini(system, user, true);
        if ("claude".equals(provider)) return withRetry(() -> claude(system, user, true, null));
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
        if (Prefs.isOpenAiCompatible(provider))
            return withRetry(() -> openAiCompat(provider, system, user, false, jpegBase64));
        Exception last = null;
        for (String model : modelOrder()) {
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
            return Prefs.providerLabel(provider) + " model " + prefs.providerModel(provider)
                + " — reply: " + out.trim();
        }
        if (Prefs.isOpenAiCompatible(provider)) {
            String out = withRetry(() -> openAiCompat(provider,
                "Reply with exactly: OK", "ping", false, null));
            return Prefs.providerLabel(provider) + " model " + prefs.providerModel(provider)
                + " — reply: " + out.trim();
        }
        Exception last = null;
        for (String model : modelOrder()) {
            try {
                String out = withRetry(() -> geminiOnce(model, "Reply with exactly: OK", "ping", false), false);
                if (!model.equals(prefs.geminiModel())) {
                    prefs.setGeminiModel(model);
                    log("ℹ️ Switched to model " + model + " and saved it (the previous one did not work).");
                }
                return "model " + model + " — reply: " + out.trim();
            } catch (HttpError e) {
                last = e;
                if (e.code == 404 || e.code == 429) { logQuotaSwitch(model, e); continue; }
                throw e;
            }
        }
        throw last != null ? last : new Exception("No Gemini model worked.");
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

    // ---- OpenAI-compatible providers (openai/grok/deepseek/openrouter/custom) ----

    private String openAiCompat(String provider, String system, String user,
                                boolean jsonMode, String jpegBase64) throws Exception {
        String label = Prefs.providerLabel(provider);
        String key = prefs.providerKey(provider).trim();
        if (key.isEmpty())
            throw new Exception("No API key saved for " + label
                + ". Add it in Settings \u2192 AI Provider.");
        String model = prefs.providerModel(provider).trim();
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
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            return msg == null ? "" : contentText(msg.opt("content"));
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
        HttpError(int code, String body) { super(friendly(code, body)); this.code = code; }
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
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(60000);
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
        if (code < 200 || code >= 300) throw new HttpError(code, s.toString());
        return s.toString();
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
