package com.bare.aichat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** OpenAI-совместимый клиент /chat/completions со стримингом ответа (SSE). */
public final class ApiClient {

    public interface Listener {
        void onDelta(String fullText);
        void onDone(String fullText);
        void onError(String message);
    }

    private volatile HttpURLConnection conn;
    private volatile boolean cancelled;

    public static String endpoint(String base) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (!b.startsWith("http://") && !b.startsWith("https://")) b = "https://" + b;
        if (b.endsWith("/chat/completions")) return b;
        return b + "/chat/completions";
    }

    public void cancel() {
        cancelled = true;
        final HttpURLConnection c = conn;
        if (c != null) new Thread(c::disconnect).start();
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /** Блокирующий вызов — запускать в фоновом потоке. */
    public void run(String url, String apiKey, JSONObject body, Listener l) {
        StringBuilder full = new StringBuilder();
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            conn = c;
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(180000);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Accept", "text/event-stream, application/json");
            if (apiKey != null && !apiKey.trim().isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            }
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(payload);
            }
            int code = c.getResponseCode();
            if (code >= 400) {
                l.onError("HTTP " + code + ": " + extractError(readAll(c.getErrorStream())));
                return;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder raw = new StringBuilder();
            boolean stream = false;
            String line;
            while (!cancelled && (line = r.readLine()) != null) {
                if (line.startsWith("data:")) {
                    stream = true;
                    String d = line.substring(5).trim();
                    if (d.equals("[DONE]")) break;
                    if (d.isEmpty()) continue;
                    try {
                        JSONObject j = new JSONObject(d);
                        if (j.has("error")) {
                            l.onError(extractError(d));
                            return;
                        }
                        String piece = deltaText(j);
                        if (!piece.isEmpty()) {
                            full.append(piece);
                            l.onDelta(full.toString());
                        }
                    } catch (JSONException ignored) {
                        // служебные/битые строки пропускаем
                    }
                } else if (!stream) {
                    raw.append(line).append('\n');
                }
            }
            if (!cancelled && !stream) {
                String text = messageText(raw.toString());
                if (text == null) {
                    l.onError(extractError(raw.toString()));
                    return;
                }
                full.append(text);
            }
            l.onDone(full.toString());
        } catch (IOException e) {
            if (cancelled) {
                l.onDone(full.toString());
            } else {
                String m = e.getMessage();
                l.onError(e.getClass().getSimpleName() + (m != null ? ": " + m : ""));
            }
        } catch (Exception e) {
            l.onError(String.valueOf(e));
        } finally {
            HttpURLConnection c = conn;
            if (c != null) c.disconnect();
        }
    }

    private static String deltaText(JSONObject j) {
        JSONArray ch = j.optJSONArray("choices");
        if (ch == null || ch.length() == 0) return "";
        JSONObject c0 = ch.optJSONObject(0);
        if (c0 == null) return "";
        JSONObject delta = c0.optJSONObject("delta");
        if (delta == null) delta = c0.optJSONObject("message");
        if (delta == null) return "";
        Object o = delta.opt("content");
        return o instanceof String ? (String) o : "";
    }

    private static String messageText(String raw) {
        try {
            JSONObject j = new JSONObject(raw);
            JSONArray ch = j.optJSONArray("choices");
            if (ch == null || ch.length() == 0) return null;
            JSONObject msg = ch.getJSONObject(0).optJSONObject("message");
            if (msg == null) return null;
            Object o = msg.opt("content");
            return o instanceof String ? (String) o : "";
        } catch (JSONException e) {
            return null;
        }
    }

    private static String extractError(String raw) {
        if (raw == null || raw.isEmpty()) return "пустой ответ сервера";
        try {
            JSONObject j = new JSONObject(raw.trim());
            Object e = j.opt("error");
            if (e instanceof JSONObject) {
                String m = ((JSONObject) e).optString("message", "");
                if (!m.isEmpty()) return m;
            } else if (e instanceof String) {
                return (String) e;
            }
            String m = j.optString("message", "");
            if (!m.isEmpty()) return m;
        } catch (JSONException ignored) {
            // не JSON
        }
        String t = raw.trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (IOException e) {
            return "";
        }
    }
}
