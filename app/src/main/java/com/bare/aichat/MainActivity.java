package com.bare.aichat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Простой чат с ИИ (OpenAI-совместимый API) с отправкой фото. */
public class MainActivity extends Activity {

    private static final int BG = 0xFF0F1115;
    private static final int BAR = 0xFF161920;
    private static final int USER = 0xFF2F6BFF;
    private static final int AI = 0xFF1C1F27;
    private static final int ACCENT = 0xFF4F8CFF;
    private static final int TEXT = 0xFFE8EAF0;
    private static final int HINT = 0xFF7D8494;
    private static final int ERR = 0xFFFF6B6B;

    private static final int REQ_PICK = 1;
    private static final int REQ_CAM = 2;
    private static final int MAX_SIDE = 1600;
    private static final String PHOTO_PROMPT = "Реши задание на фото.";
    static final String DEFAULT_SYSTEM = "Ты помощник для учёбы. Отвечай кратко и по делу: сначала ответ, "
            + "потом короткое решение по шагам. Не используй LaTeX и markdown — пиши формулы обычным текстом "
            + "(x^2, √, ·, /). Если на фото несколько заданий — реши все по порядку.";

    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService imgExec = Executors.newSingleThreadExecutor();
    private final ExecutorService netExec = Executors.newSingleThreadExecutor();

    private ScrollView scroll;
    private LinearLayout list;
    private TextView empty;
    private LinearLayout attachBar;
    private ImageView attachThumb;
    private EditText input;
    private ImageButton btnSend;

    private final List<JSONObject> history = new ArrayList<>();
    private String pendingB64;
    private Bitmap pendingThumb;
    private boolean preparing;
    private boolean sendAfterPrepare;
    private ApiClient client;
    private boolean busy;
    private int generation;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private void ripple(View v) {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        v.setBackgroundResource(tv.resourceId);
    }

    private ImageButton iconButton(int res) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setScaleType(ImageView.ScaleType.CENTER);
        ripple(b);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        return b;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        getWindow().setStatusBarColor(BAR);
        getWindow().setNavigationBarColor(BAR);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // ---------- верхняя панель
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(BAR);
        top.setPadding(dp(16), 0, dp(6), 0);
        TextView title = new TextView(this);
        title.setText("AI Чат");
        title.setTextColor(TEXT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView btnNew = new TextView(this);
        btnNew.setText("Новый");
        btnNew.setTextColor(ACCENT);
        btnNew.setTextSize(15);
        btnNew.setGravity(Gravity.CENTER);
        btnNew.setPadding(dp(12), 0, dp(12), 0);
        ripple(btnNew);
        btnNew.setOnClickListener(v -> newChat());
        top.addView(btnNew, new LinearLayout.LayoutParams(-2, dp(44)));
        TextView btnSet = new TextView(this);
        btnSet.setText("⚙");
        btnSet.setTextColor(TEXT);
        btnSet.setTextSize(22);
        btnSet.setGravity(Gravity.CENTER);
        ripple(btnSet);
        btnSet.setOnClickListener(v -> showSettings());
        top.addView(btnSet, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(top, new LinearLayout.LayoutParams(-1, dp(52)));

        // ---------- сообщения
        FrameLayout middle = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(10), dp(8), dp(10), dp(8));
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        middle.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        empty = new TextView(this);
        empty.setText("Напиши вопрос или нажми 📷,\nчтобы сфоткать задание");
        empty.setTextColor(HINT);
        empty.setTextSize(15);
        empty.setGravity(Gravity.CENTER);
        middle.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        root.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t < ob - ot) scrollToBottom(); // открылась клавиатура
        });

        // ---------- прикреплённое фото
        attachBar = new LinearLayout(this);
        attachBar.setOrientation(LinearLayout.HORIZONTAL);
        attachBar.setGravity(Gravity.CENTER_VERTICAL);
        attachBar.setBackgroundColor(BAR);
        attachBar.setPadding(dp(12), dp(8), dp(12), 0);
        attachThumb = new ImageView(this);
        attachThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        attachThumb.setBackground(round(AI, dp(8)));
        attachThumb.setClipToOutline(true);
        attachBar.addView(attachThumb, new LinearLayout.LayoutParams(dp(56), dp(56)));
        TextView attachText = new TextView(this);
        attachText.setText("  Фото прикреплено");
        attachText.setTextColor(HINT);
        attachBar.addView(attachText, new LinearLayout.LayoutParams(0, -2, 1));
        TextView attachX = new TextView(this);
        attachX.setText("✕");
        attachX.setTextColor(TEXT);
        attachX.setTextSize(18);
        attachX.setGravity(Gravity.CENTER);
        ripple(attachX);
        attachX.setOnClickListener(v -> clearAttachment());
        attachBar.addView(attachX, new LinearLayout.LayoutParams(dp(40), dp(40)));
        attachBar.setVisibility(View.GONE);
        root.addView(attachBar, new LinearLayout.LayoutParams(-1, -2));

        // ---------- поле ввода + кнопки справа
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.BOTTOM);
        row.setBackgroundColor(BAR);
        row.setPadding(dp(8), dp(8), dp(6), dp(8));
        input = new EditText(this);
        input.setHint("Сообщение");
        input.setHintTextColor(HINT);
        input.setTextColor(TEXT);
        input.setTextSize(16);
        input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setBackground(round(AI, dp(20)));
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        input.setMinHeight(dp(44));
        row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton btnAttach = iconButton(R.drawable.ic_attach);
        btnAttach.setOnClickListener(v -> pickImage());
        row.addView(btnAttach);
        ImageButton btnCam = iconButton(R.drawable.ic_camera);
        btnCam.setOnClickListener(v -> startActivityForResult(new Intent(this, CameraActivity.class), REQ_CAM));
        row.addView(btnCam);
        btnSend = iconButton(R.drawable.ic_send);
        GradientDrawable sb = new GradientDrawable();
        sb.setShape(GradientDrawable.OVAL);
        sb.setColor(ACCENT);
        btnSend.setBackground(sb);
        btnSend.setOnClickListener(v -> {
            if (busy) stopGeneration();
            else send();
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(44), dp(44));
        sp.leftMargin = dp(2);
        row.addView(btnSend, sp);
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);
        if (prefs.getString("base", "").isEmpty() || prefs.getString("model", "").isEmpty()) {
            ui.postDelayed(this::showSettings, 300);
        }
    }

    @Override
    protected void onDestroy() {
        if (client != null) client.cancel();
        imgExec.shutdownNow();
        netExec.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ фото
    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "Выбери фото"), REQ_PICK);
        } catch (Exception e) {
            toast("Нет приложения галереи");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK && data.getData() != null) {
            prepareImage(data.getData(), null, false);
        } else if (requestCode == REQ_CAM) {
            String path = data.getStringExtra(CameraActivity.EXTRA_PATH);
            if (path != null) {
                File f = new File(path);
                prepareImage(Uri.fromFile(f), f, prefs.getBoolean("auto", true));
            }
        }
    }

    private void prepareImage(Uri uri, File tmp, boolean autoSend) {
        preparing = true;
        sendAfterPrepare = autoSend;
        final int gen = generation;
        attachThumb.setImageBitmap(null);
        attachBar.setVisibility(View.VISIBLE);
        imgExec.execute(() -> {
            ImageUtil.Result r = null;
            String err = null;
            try {
                r = ImageUtil.prepare(this, uri, MAX_SIDE);
            } catch (Throwable e) {
                err = e.getMessage();
            }
            if (tmp != null) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            final ImageUtil.Result res = r;
            final String error = err;
            ui.post(() -> {
                if (isFinishing() || gen != generation) return;
                preparing = false;
                if (res == null) {
                    clearAttachment();
                    toast("Не удалось открыть фото" + (error != null ? ": " + error : ""));
                    return;
                }
                pendingB64 = res.base64;
                pendingThumb = res.thumb;
                attachThumb.setImageBitmap(res.thumb);
                if (sendAfterPrepare) {
                    sendAfterPrepare = false;
                    send();
                }
            });
        });
    }

    private void clearAttachment() {
        pendingB64 = null;
        pendingThumb = null;
        preparing = false;
        sendAfterPrepare = false;
        attachThumb.setImageBitmap(null);
        attachBar.setVisibility(View.GONE);
    }

    private void newChat() {
        stopGeneration();
        generation++;
        history.clear();
        list.removeAllViews();
        clearAttachment();
        input.setText("");
        empty.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ пузыри
    private TextView addBubble(boolean user, String text, Bitmap img) {
        empty.setVisibility(View.GONE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(user ? USER : AI, dp(16)));
        box.setPadding(dp(12), dp(9), dp(12), dp(9));
        int maxW = (int) (getResources().getDisplayMetrics().widthPixels * (user ? 0.80f : 0.92f));
        if (img != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(img);
            iv.setAdjustViewBounds(true);
            iv.setMaxWidth(dp(220));
            iv.setMaxHeight(dp(220));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-2, -2);
            if (text != null && !text.isEmpty()) ip.bottomMargin = dp(6);
            box.addView(iv, ip);
        }
        TextView tv = new TextView(this);
        tv.setTextColor(user ? Color.WHITE : TEXT);
        tv.setTextSize(16);
        tv.setLineSpacing(0, 1.12f);
        tv.setMaxWidth(maxW - dp(24));
        tv.setTextIsSelectable(true);
        tv.setText(text == null ? "" : text);
        if (text == null || text.isEmpty()) tv.setVisibility(img != null ? View.GONE : View.VISIBLE);
        box.addView(tv, new LinearLayout.LayoutParams(-2, -2));
        box.setOnLongClickListener(v -> {
            copy(tv.getText().toString());
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.gravity = user ? Gravity.END : Gravity.START;
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        list.addView(box, lp);
        scrollToBottom();
        return tv;
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("answer", s));
            toast("Скопировано");
        }
    }

    private boolean nearBottom() {
        View child = scroll.getChildAt(0);
        if (child == null) return true;
        return child.getBottom() - (scroll.getHeight() + scroll.getScrollY()) < dp(120);
    }

    private void scrollToBottom() {
        scroll.post(() -> scroll.scrollTo(0, list.getHeight())); // без кражи фокуса у поля ввода
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ отправка
    private void send() {
        if (busy) return;
        String text = input.getText().toString().trim();
        if (preparing) {               // фото ещё сжимается — отправим, как только будет готово
            sendAfterPrepare = true;
            return;
        }
        if (text.isEmpty() && pendingB64 == null) return;
        String base = prefs.getString("base", "").trim();
        String model = prefs.getString("model", "").trim();
        if (base.isEmpty() || model.isEmpty()) {
            toast("Заполни настройки");
            showSettings();
            return;
        }
        JSONObject userMsg = new JSONObject();
        try {
            userMsg.put("role", "user");
            if (pendingB64 != null) {
                JSONArray parts = new JSONArray();
                parts.put(new JSONObject().put("type", "text").put("text", text.isEmpty() ? PHOTO_PROMPT : text));
                parts.put(new JSONObject().put("type", "image_url").put("image_url",
                        new JSONObject().put("url", "data:image/jpeg;base64," + pendingB64)));
                userMsg.put("content", parts);
            } else {
                userMsg.put("content", text);
            }
        } catch (JSONException e) {
            toast("Ошибка: " + e.getMessage());
            return;
        }
        addBubble(true, text, pendingThumb);
        history.add(userMsg);
        input.setText("");
        clearAttachment();

        JSONObject body;
        try {
            body = buildBody(model);
        } catch (JSONException e) {
            toast("Ошибка: " + e.getMessage());
            return;
        }
        final TextView answer = addBubble(false, "…", null);
        final ApiClient c = new ApiClient();
        final int gen = generation;
        client = c;
        setBusy(true);
        final String url = ApiClient.endpoint(base);
        final String key = prefs.getString("key", "").trim();
        final AtomicBoolean scheduled = new AtomicBoolean(false);
        final String[] latest = {""};

        netExec.execute(() -> c.run(url, key, body, new ApiClient.Listener() {
            @Override
            public void onDelta(String full) {
                synchronized (latest) {
                    latest[0] = full;
                }
                if (scheduled.compareAndSet(false, true)) {
                    ui.postDelayed(() -> {
                        scheduled.set(false);
                        if (gen != generation) return;
                        String t;
                        synchronized (latest) {
                            t = latest[0];
                        }
                        boolean stick = nearBottom();
                        answer.setText(clean(t));
                        if (stick) scrollToBottom();
                    }, 40);
                }
            }

            @Override
            public void onDone(String full) {
                ui.post(() -> {
                    if (gen != generation) return;
                    boolean stick = nearBottom();
                    if (full == null || full.trim().isEmpty()) {
                        answer.setText(c.isCancelled() ? "(остановлено)" : "(пустой ответ)");
                    } else {
                        answer.setText(clean(full));
                        try {
                            history.add(new JSONObject().put("role", "assistant").put("content", full));
                        } catch (JSONException ignored) {
                        }
                    }
                    if (stick) scrollToBottom();
                    finishRequest(c);
                });
            }

            @Override
            public void onError(String msg) {
                ui.post(() -> {
                    if (gen != generation) return;
                    answer.setTextColor(ERR);
                    answer.setText("⚠ " + msg);
                    // Убираем неотвеченный вопрос из истории, чтобы можно было спросить заново.
                    if (!history.isEmpty() && history.get(history.size() - 1) == userMsg) {
                        history.remove(history.size() - 1);
                    }
                    scrollToBottom();
                    finishRequest(c);
                });
            }
        }));
    }

    private void finishRequest(ApiClient c) {
        if (client == c) {
            client = null;
            setBusy(false);
        }
    }

    private void stopGeneration() {
        if (client != null) client.cancel();
        client = null;
        setBusy(false);
    }

    private void setBusy(boolean b) {
        busy = b;
        btnSend.setImageResource(b ? R.drawable.ic_stop : R.drawable.ic_send);
    }

    /** Фото оставляем только в последних 2 сообщениях с фото — запрос меньше и быстрее. */
    private JSONObject buildBody(String model) throws JSONException {
        JSONArray msgs = new JSONArray();
        String sys = prefs.getString("system", DEFAULT_SYSTEM).trim();
        if (!sys.isEmpty()) msgs.put(new JSONObject().put("role", "system").put("content", sys));
        int photosLeft = 2;
        JSONObject[] out = new JSONObject[history.size()];
        for (int i = history.size() - 1; i >= 0; i--) {
            JSONObject m = history.get(i);
            Object content = m.opt("content");
            if (content instanceof JSONArray) {
                if (photosLeft > 0) {
                    photosLeft--;
                    out[i] = m;
                } else {
                    String t = ((JSONArray) content).optJSONObject(0) != null
                            ? ((JSONArray) content).optJSONObject(0).optString("text", "") : "";
                    out[i] = new JSONObject().put("role", m.optString("role"))
                            .put("content", "[фото] " + t);
                }
            } else {
                out[i] = m;
            }
        }
        for (JSONObject m : out) msgs.put(m);
        return new JSONObject().put("model", model).put("stream", true).put("messages", msgs);
    }

    // ------------------------------------------------------------------ чистка markdown/LaTeX
    static String clean(String s) {
        if (s == null) return "";
        String t = s;
        t = t.replaceAll("(?s)<think>.*?</think>\\s*", "");          // reasoning-модели
        t = t.replaceAll("(?s)<think>.*$", "");
        t = t.replace("\\[", "").replace("\\]", "").replace("\\(", "").replace("\\)", "");
        t = t.replace("$$", "");
        t = t.replaceAll("\\$([^$\\n]{1,200})\\$", "$1");
        for (int i = 0; i < 3; i++) {
            t = t.replaceAll("\\\\[dt]?frac\\{([^{}]*)\\}\\{([^{}]*)\\}", "($1)/($2)");
            t = t.replaceAll("\\\\sqrt\\[([^\\]]*)\\]\\{([^{}]*)\\}", "$1√($2)");
            t = t.replaceAll("\\\\sqrt\\{([^{}]*)\\}", "√($1)");
            t = t.replaceAll("\\\\(?:text|mathrm|mathbf|textbf|operatorname|boxed)\\{([^{}]*)\\}", "$1");
        }
        String[][] sym = {
                {"\\left", ""}, {"\\right", ""}, {"\\int", "∫"},
                {"\\cdot", "·"}, {"\\times", "×"}, {"\\div", "÷"}, {"\\pm", "±"}, {"\\mp", "∓"},
                {"\\leq", "≤"}, {"\\geq", "≥"}, {"\\le", "≤"}, {"\\ge", "≥"}, {"\\neq", "≠"}, {"\\ne", "≠"},
                {"\\approx", "≈"}, {"\\infty", "∞"}, {"\\pi", "π"}, {"\\alpha", "α"}, {"\\beta", "β"},
                {"\\gamma", "γ"}, {"\\Delta", "Δ"}, {"\\delta", "δ"}, {"\\lambda", "λ"}, {"\\mu", "μ"},
                {"\\varphi", "φ"}, {"\\phi", "φ"}, {"\\omega", "ω"}, {"\\Omega", "Ω"}, {"\\theta", "θ"},
                {"\\sigma", "σ"}, {"\\rho", "ρ"}, {"\\degree", "°"}, {"^\\circ", "°"}, {"\\circ", "°"},
                {"\\Rightarrow", "⇒"}, {"\\rightarrow", "→"}, {"\\to", "→"}, {"\\Leftrightarrow", "⇔"},
                {"\\in", "∈"}, {"\\cup", "∪"}, {"\\cap", "∩"}, {"\\angle", "∠"}, {"\\perp", "⊥"},
                {"\\parallel", "∥"}, {"\\sum", "Σ"},
                {"\\quad", " "}, {"\\,", " "}, {"\\;", " "}, {"\\!", ""}, {"\\{", "{"}, {"\\}", "}"},
                {"\\sin", "sin"}, {"\\cos", "cos"}, {"\\tan", "tg"}, {"\\cot", "ctg"}, {"\\log", "log"},
                {"\\ln", "ln"}, {"\\lg", "lg"},
        };
        for (String[] p : sym) t = t.replace(p[0], p[1]);
        t = t.replaceAll("\\^\\{([^{}]*)\\}", "^$1");
        t = t.replaceAll("_\\{([^{}]*)\\}", "_$1");
        t = t.replaceAll("(?m)^\\s{0,3}#{1,6}\\s+", "");               // заголовки
        t = t.replaceAll("\\*\\*([^*\\n]+)\\*\\*", "$1");             // жирный
        t = t.replaceAll("__([^_\\n]+)__", "$1");
        t = t.replaceAll("(?m)^(\\s*)[*-]\\s+", "$1• ");               // списки
        t = t.replaceAll("(?<![\\w*])\\*([^*\\n]+)\\*(?![\\w*])", "$1"); // курсив
        t = t.replaceAll("(?m)^```\\w*\\s*$", "");                     // ограды кода
        t = t.replaceAll("`([^`\\n]+)`", "$1");
        t = t.replaceAll("(?m)^\\s*-{3,}\\s*$", "");
        t = t.replaceAll("\\n{3,}", "\n\n");
        return t.trim();
    }

    // ------------------------------------------------------------------ настройки
    private EditText field(LinearLayout box, String label, String value, String hint, int type) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(HINT);
        l.setTextSize(13);
        l.setPadding(0, dp(10), 0, dp(2));
        box.addView(l);
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xFF555B69);
        e.setTextSize(15);
        e.setInputType(type);
        e.setSingleLine((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        if ((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) e.setMaxLines(5);
        box.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private void showSettings() {
        if (isFinishing()) return;
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), dp(8));
        sv.addView(box);
        int uri = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
        int pass = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        EditText eBase = field(box, "Base URL", prefs.getString("base", ""),
                "https://api.openai.com/v1", uri);
        EditText eKey = field(box, "API key", prefs.getString("key", ""), "sk-...", pass);
        EditText eModel = field(box, "Модель", prefs.getString("model", ""),
                "gpt-4o-mini", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText eSys = field(box, "Системный промпт", prefs.getString("system", DEFAULT_SYSTEM), "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        CheckBox auto = new CheckBox(this);
        auto.setText("Отправлять сразу после снимка");
        auto.setTextColor(TEXT);
        auto.setChecked(prefs.getBoolean("auto", true));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-2, -2);
        ap.topMargin = dp(10);
        box.addView(auto, ap);
        TextView note = new TextView(this);
        note.setText("Модель должна понимать картинки (vision), иначе фото не прочитает.");
        note.setTextColor(HINT);
        note.setTextSize(12);
        note.setPadding(0, dp(6), 0, 0);
        box.addView(note);

        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Настройки")
                .setView(sv)
                .setNegativeButton("Отмена", null)
                .setNeutralButton("Промпт по умолч.", null)
                .setPositiveButton("Сохранить", (dlg, w) -> {
                    prefs.edit()
                            .putString("base", eBase.getText().toString().trim())
                            .putString("key", eKey.getText().toString().trim())
                            .putString("model", eModel.getText().toString().trim())
                            .putString("system", eSys.getText().toString().trim())
                            .putBoolean("auto", auto.isChecked())
                            .apply();
                    toast("Сохранено");
                })
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(v -> eSys.setText(DEFAULT_SYSTEM)));
        d.show();
    }
}
