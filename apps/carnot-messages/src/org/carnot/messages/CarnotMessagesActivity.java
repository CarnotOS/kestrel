package org.carnot.messages;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * CarnotMessagesActivity (CarnotOS Kestrel v1.3):
 * Ultra-lean visual SMS & India Smart OTP inbox (<= 28 KiB APK).
 * Zero AndroidX, zero Compose, RGB_565 software Canvas, full 8-theme A1..B4,
 * 1-tap OTP detection & Clipboard copy, thread list + bubble conversation view.
 */
public final class CarnotMessagesActivity extends Activity {

    private static final String KEY_STYLE = "carnot_visual_style";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";
    private static final int REQ_SMS = 101;
    private static final String[] OTP_WORDS = {
        "otp", "code", "pin", "verif", "upi", "bank", "hdfc", "sbi", "icici",
        "axis", "paytm", "gpay", "phonepe", "aadhaar", "irctc", "passcode", "one time", "one-time"
    };

    private static final class MsgItem {
        final String addr;
        final String body;
        final long dateMs;
        final boolean sent;
        final String otp;

        MsgItem(String addr, String body, long dateMs, boolean sent) {
            this.addr = addr;
            this.body = body;
            this.dateMs = dateMs;
            this.sent = sent;
            this.otp = sent ? null : extractOtp(body);
        }
    }

    private static final class ThreadSummary {
        final String addr;
        final String preview;
        final long dateMs;
        final String latestOtp;
        final boolean isSample;

        ThreadSummary(String addr, String preview, long dateMs, String latestOtp, boolean isSample) {
            this.addr = addr;
            this.preview = preview;
            this.dateMs = dateMs;
            this.latestOtp = latestOtp;
            this.isSample = isSample;
        }
    }

    // 8-theme palette tokens
    private String activeStyle = "warm:color:waves";
    private boolean darkMode;
    private boolean monoMode;
    private int colBg, colS1, colS2, colPressed, colHairline, colSpecular;
    private int colInk, colSecondary, colAccent, colAccentInk, colOk, colSky, colAmber, colRose;
    private Paint monoPaint;

    private final List<ThreadSummary> threads = new ArrayList<>();
    private final List<MsgItem> allMessages = new ArrayList<>();
    private final List<MsgItem> activeThreadMsgs = new ArrayList<>();

    private LinearLayout inboxPane;
    private LinearLayout convPane;
    private LinearLayout permBanner;
    private LinearLayout otpTopBanner;
    private TextView otpTopLabel;
    private TextView otpTopBtn;
    private TextView convTitle;
    private TextView convSub;
    private EditText replyInput;
    private ThreadAdapter threadAdapter;
    private BubbleAdapter bubbleAdapter;
    private ListView bubbleList;
    private SimpleDateFormat timeFmt;
    private SimpleDateFormat dateFmt;

    private String openAddr = null;
    private String topOtpCode = null;
    private boolean showingSamples = false;
    private boolean themeReceiverRegistered = false;

    private final BroadcastReceiver themeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!readStyleKey().equals(activeStyle) && !isFinishing() && !isDestroyed()) {
                recreate();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initTheme();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(colBg);
        final int padH = dp(16);
        root.setPadding(padH, dp(36), padH, dp(12));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                int bot = Math.max(
                        insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
                        insets.getInsets(WindowInsets.Type.ime()).bottom);
                v.setPadding(padH, Math.max(dp(14), top + dp(10)), padH, Math.max(dp(10), bot + dp(8)));
            }
            return insets;
        });

        // === PANE 1: INBOX ===
        inboxPane = new LinearLayout(this);
        inboxPane.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("\uD83D\uDCAC Messages");
        title.setTextColor(colInk);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        applyMonoLayer(title);
        topBar.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView newBtn = new TextView(this);
        newBtn.setText("\u2795 New");
        newBtn.setTextColor(colAccentInk);
        newBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        newBtn.setTypeface(Typeface.DEFAULT_BOLD);
        newBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        newBtn.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(18)));
        attachTick(newBtn);
        newBtn.setOnClickListener(v -> showComposeDialog());
        topBar.addView(newBtn);

        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(12);
        inboxPane.addView(topBar, tbLp);

        // Permission prompt card (shown only when READ_SMS not granted)
        permBanner = new LinearLayout(this);
        permBanner.setOrientation(LinearLayout.HORIZONTAL);
        permBanner.setGravity(Gravity.CENTER_VERTICAL);
        permBanner.setBackground(new SurfaceDrawable(colS1, colS1, colHairline, colSpecular, dp(16)));
        permBanner.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView permTxt = new TextView(this);
        permTxt.setText("\uD83D\uDD12 Allow SMS to read inbox & auto-detect OTPs");
        permTxt.setTextColor(colSecondary);
        permTxt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        permBanner.addView(permTxt, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        TextView permBtn = new TextView(this);
        permBtn.setText("Allow");
        permBtn.setTextColor(colAccentInk);
        permBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        permBtn.setTypeface(Typeface.DEFAULT_BOLD);
        permBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        permBtn.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(14)));
        attachTick(permBtn);
        permBtn.setOnClickListener(v -> requestPermissions(new String[]{Manifest.permission.READ_SMS}, REQ_SMS));
        permBanner.addView(permBtn);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.bottomMargin = dp(10);
        inboxPane.addView(permBanner, pbLp);

        // Prominent India Smart OTP Quick Copy Bar
        otpTopBanner = new LinearLayout(this);
        otpTopBanner.setOrientation(LinearLayout.HORIZONTAL);
        otpTopBanner.setGravity(Gravity.CENTER_VERTICAL);
        otpTopBanner.setBackground(new SurfaceDrawable(
                monoMode ? colS2 : tintSurface(colAccent), colPressed,
                monoMode ? colAccent : colAccent, colSpecular, dp(16)));
        otpTopBanner.setPadding(dp(12), dp(10), dp(10), dp(10));
        otpTopBanner.setVisibility(View.GONE);

        otpTopLabel = new TextView(this);
        otpTopLabel.setTextColor(colInk);
        otpTopLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        otpTopLabel.setFontFeatureSettings("tnum");
        otpTopLabel.setSingleLine(true);
        otpTopLabel.setEllipsize(TextUtils.TruncateAt.END);
        otpTopBanner.addView(otpTopLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        otpTopBtn = new TextView(this);
        otpTopBtn.setTextColor(colAccentInk);
        otpTopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        otpTopBtn.setTypeface(Typeface.DEFAULT_BOLD);
        otpTopBtn.setFontFeatureSettings("tnum");
        otpTopBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        otpTopBtn.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(14)));
        attachTick(otpTopBtn);
        otpTopBtn.setOnClickListener(v -> {
            if (topOtpCode != null) copyOtp(v, topOtpCode);
        });
        otpTopBanner.addView(otpTopBtn);
        LinearLayout.LayoutParams otLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        otLp.bottomMargin = dp(10);
        inboxPane.addView(otpTopBanner, otLp);

        ListView threadList = new ListView(this);
        threadList.setDivider(null);
        threadList.setDividerHeight(dp(8));
        threadList.setSelector(android.R.color.transparent);
        threadList.setCacheColorHint(colBg);
        threadAdapter = new ThreadAdapter();
        threadList.setAdapter(threadAdapter);
        threadList.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < threads.size()) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                openConversation(threads.get(pos).addr);
            }
        });
        inboxPane.addView(threadList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        root.addView(inboxPane, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // === PANE 2: CONVERSATION BUBBLE VIEW ===
        convPane = new LinearLayout(this);
        convPane.setOrientation(LinearLayout.VERTICAL);
        convPane.setVisibility(View.GONE);

        LinearLayout convBar = new LinearLayout(this);
        convBar.setOrientation(LinearLayout.HORIZONTAL);
        convBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView backBtn = new TextView(this);
        backBtn.setText("\u2190");
        backBtn.setTextColor(colInk);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setBackground(new SurfaceDrawable(colS2, colPressed, colHairline, colSpecular, dp(20)));
        attachTick(backBtn);
        backBtn.setOnClickListener(v -> closeConversation());
        LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        bkLp.rightMargin = dp(10);
        convBar.addView(backBtn, bkLp);

        LinearLayout convTitleCol = new LinearLayout(this);
        convTitleCol.setOrientation(LinearLayout.VERTICAL);
        convTitle = new TextView(this);
        convTitle.setTextColor(colInk);
        convTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        convTitle.setTypeface(Typeface.DEFAULT_BOLD);
        convTitle.setSingleLine(true);
        convTitleCol.addView(convTitle);
        convSub = new TextView(this);
        convSub.setTextColor(colSecondary);
        convSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        convTitleCol.addView(convSub);
        convBar.addView(convTitleCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView callBtn = new TextView(this);
        callBtn.setText("\uD83D\uDCDE");
        callBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        callBtn.setGravity(Gravity.CENTER);
        callBtn.setBackground(new SurfaceDrawable(colS2, colPressed, colHairline, colSpecular, dp(20)));
        applyMonoLayer(callBtn);
        attachTick(callBtn);
        callBtn.setOnClickListener(v -> dialCurrentSender());
        convBar.addView(callBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.bottomMargin = dp(10);
        convPane.addView(convBar, cbLp);

        bubbleList = new ListView(this);
        bubbleList.setDivider(null);
        bubbleList.setDividerHeight(dp(8));
        bubbleList.setSelector(android.R.color.transparent);
        bubbleList.setCacheColorHint(colBg);
        bubbleList.setStackFromBottom(true);
        bubbleAdapter = new BubbleAdapter();
        bubbleList.setAdapter(bubbleAdapter);
        convPane.addView(bubbleList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        LinearLayout replyBar = new LinearLayout(this);
        replyBar.setOrientation(LinearLayout.HORIZONTAL);
        replyBar.setGravity(Gravity.CENTER_VERTICAL);
        replyBar.setBackground(new SurfaceDrawable(colS1, colS1, colHairline, colSpecular, dp(24)));
        replyBar.setPadding(dp(14), dp(4), dp(6), dp(4));

        replyInput = new EditText(this);
        replyInput.setHint("Type message...");
        replyInput.setHintTextColor(colSecondary);
        replyInput.setTextColor(colInk);
        replyInput.setBackground(null);
        replyInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        replyInput.setMaxLines(3);
        replyBar.addView(replyInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView sendBtn = new TextView(this);
        sendBtn.setText("\u27A4");
        sendBtn.setTextColor(colAccentInk);
        sendBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        sendBtn.setGravity(Gravity.CENTER);
        sendBtn.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(20)));
        attachTick(sendBtn);
        sendBtn.setOnClickListener(v -> sendReply());
        replyBar.addView(sendBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rbLp.topMargin = dp(8);
        convPane.addView(replyBar, rbLp);

        root.addView(convPane, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        applySystemBars();

        IntentFilter tf = new IntentFilter(ACTION_THEME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(themeReceiver, tf, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(themeReceiver, tf);
        }
        themeReceiverRegistered = true;

        loadSmsData();
        handleIncomingIntent(getIntent());
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null && data.getSchemeSpecificPart() != null) {
            String target = data.getSchemeSpecificPart().trim();
            if (!target.isEmpty()) {
                openConversation(target);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!readStyleKey().equals(activeStyle)) {
            recreate();
            return;
        }
        loadSmsData();
        if (openAddr != null) refreshActiveThread();
    }

    @Override
    protected void onDestroy() {
        if (themeReceiverRegistered) {
            themeReceiverRegistered = false;
            try { unregisterReceiver(themeReceiver); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            timeFmt = null;
            dateFmt = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] perms, int[] results) {
        super.onRequestPermissionsResult(requestCode, perms, results);
        loadSmsData();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (openAddr != null) {
            closeConversation();
        } else {
            super.onBackPressed();
        }
    }

    private void loadSmsData() {
        boolean hasPerm = checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
        permBanner.setVisibility(hasPerm ? View.GONE : View.VISIBLE);

        allMessages.clear();
        showingSamples = false;

        if (hasPerm) {
            Cursor c = null;
            try {
                c = getContentResolver().query(
                        Telephony.Sms.CONTENT_URI,
                        new String[]{"address", "body", "date", "type"},
                        null, null, "date DESC");
                if (c != null) {
                    int count = 0;
                    while (c.moveToNext() && count < 120) {
                        String addr = c.getString(0);
                        String body = c.getString(1);
                        long dt = c.getLong(2);
                        int type = c.getInt(3);
                        if (addr == null || addr.trim().isEmpty()) addr = "Unknown";
                        if (body == null) body = "";
                        allMessages.add(new MsgItem(addr.trim(), body.trim(), dt, type == 2));
                        count++;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        }

        // Clean India OTP preview cards when emulator/device has zero SIM SMS
        if (allMessages.isEmpty()) {
            showingSamples = true;
            long now = System.currentTimeMillis();
            allMessages.add(new MsgItem("HDFC Bank",
                    "Your UPI verification OTP is 482910. Do not share this code with anyone. Valid 5 mins.",
                    now - 120000L, false));
            allMessages.add(new MsgItem("IRCTC",
                    "Booking confirmed PNR 4512890312. Login verification code: 739145.",
                    now - 3600000L, false));
            allMessages.add(new MsgItem("Airtel",
                    "Recharge of Rs 299 successful. Unlimited calls + 1.5 GB/day active for 28 days.",
                    now - 14400000L, false));
        }

        Map<String, ThreadSummary> map = new LinkedHashMap<>();
        topOtpCode = null;
        String topOtpSender = null;
        for (MsgItem m : allMessages) {
            if (topOtpCode == null && m.otp != null) {
                topOtpCode = m.otp;
                topOtpSender = m.addr;
            }
            if (!map.containsKey(m.addr)) {
                map.put(m.addr, new ThreadSummary(m.addr, m.body, m.dateMs, m.otp, showingSamples));
            }
        }
        threads.clear();
        threads.addAll(map.values());
        threadAdapter.notifyDataSetChanged();

        if (topOtpCode != null) {
            otpTopBanner.setVisibility(View.VISIBLE);
            otpTopLabel.setText("\u26A1 OTP from " + topOtpSender);
            otpTopBtn.setText("\uD83D\uDCCB Copy " + topOtpCode);
        } else {
            otpTopBanner.setVisibility(View.GONE);
        }
    }

    private void openConversation(String addr) {
        openAddr = addr;
        convTitle.setText(addr);
        convSub.setText(showingSamples ? "Sample OTP preview" : "SMS conversation");
        inboxPane.setVisibility(View.GONE);
        convPane.setVisibility(View.VISIBLE);
        refreshActiveThread();
    }

    private void closeConversation() {
        openAddr = null;
        convPane.setVisibility(View.GONE);
        inboxPane.setVisibility(View.VISIBLE);
    }

    private void refreshActiveThread() {
        activeThreadMsgs.clear();
        for (int i = allMessages.size() - 1; i >= 0; i--) {
            MsgItem m = allMessages.get(i);
            if (m.addr.equalsIgnoreCase(openAddr)) {
                activeThreadMsgs.add(m);
            }
        }
        bubbleAdapter.notifyDataSetChanged();
        if (!activeThreadMsgs.isEmpty()) {
            bubbleList.setSelection(activeThreadMsgs.size() - 1);
        }
    }

    private void sendReply() {
        if (openAddr == null) return;
        String txt = replyInput.getText().toString().trim();
        if (txt.isEmpty()) return;

        boolean sentDirect = false;
        if (!showingSamples && checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            try {
                SmsManager sm = getSystemService(SmsManager.class);
                if (sm != null) {
                    sm.sendTextMessage(openAddr, null, txt, null, null);
                    sentDirect = true;
                }
            } catch (Throwable ignored) {}
        }

        if (sentDirect) {
            allMessages.add(0, new MsgItem(openAddr, txt, System.currentTimeMillis(), true));
            replyInput.setText("");
            refreshActiveThread();
            hapticConfirm(replyInput);
            Toast.makeText(this, "Sent", Toast.LENGTH_SHORT).show();
        } else if (showingSamples) {
            allMessages.add(0, new MsgItem(openAddr, txt, System.currentTimeMillis(), true));
            replyInput.setText("");
            refreshActiveThread();
            hapticConfirm(replyInput);
        } else {
            // Safe fallback without default-SMS role
            try {
                Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(openAddr)));
                i.putExtra("sms_body", txt);
                startActivity(i);
                replyInput.setText("");
            } catch (Throwable ignored) {
                Toast.makeText(this, "No SMS handler available", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void showComposeDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        EditText numInput = new EditText(this);
        numInput.setHint("Phone number (e.g. +91...)");
        numInput.setSingleLine(true);
        box.addView(numInput);

        new AlertDialog.Builder(this)
                .setTitle("New Message")
                .setView(box)
                .setPositiveButton("Open", (d, w) -> {
                    String num = numInput.getText().toString().trim();
                    if (!num.isEmpty()) openConversation(num);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void dialCurrentSender() {
        if (openAddr == null) return;
        try {
            Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(openAddr)));
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void copyOtp(View v, String otp) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("OTP", otp));
                hapticConfirm(v);
                Toast.makeText(this, "Copied OTP: " + otp, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {}
    }

    private void hapticConfirm(View v) {
        int code = (Build.VERSION.SDK_INT >= 30)
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.CLOCK_TICK;
        v.performHapticFeedback(code);
    }

    /** Fast zero-regex India Smart OTP extractor (4-to-8 digit code with keyword context). */
    static String extractOtp(String body) {
        if (body == null || body.length() < 4) return null;
        String lower = body.toLowerCase(Locale.ROOT);
        boolean hasKeyword = false;
        for (String kw : OTP_WORDS) {
            if (lower.contains(kw)) {
                hasKeyword = true;
                break;
            }
        }
        if (!hasKeyword) return null;

        int n = body.length();
        int i = 0;
        String best = null;
        while (i < n) {
            char ch = body.charAt(i);
            if (ch >= '0' && ch <= '9') {
                int start = i;
                while (i < n && body.charAt(i) >= '0' && body.charAt(i) <= '9') i++;
                int len = i - start;
                if (len >= 4 && len <= 8) {
                    char prev = (start > 0) ? body.charAt(start - 1) : ' ';
                    char next = (i < n) ? body.charAt(i) : ' ';
                    boolean decimalBefore = (prev == '.' && start >= 2 && Character.isDigit(body.charAt(start - 2)));
                    boolean decimalAfter = (next == '.' && i + 1 < n && Character.isDigit(body.charAt(i + 1)));
                    // Skip decimals (299.50) and hyphen/slash dates or phone chunks, allow sentence periods (482910.)
                    if (!decimalBefore && !decimalAfter && prev != '-' && next != '-' && prev != '/' && next != '/') {
                        String tok = body.substring(start, i);
                        if (!(len == 4 && (tok.startsWith("202") || tok.startsWith("199")))) {
                            if (len == 6) return tok; // Prefer standard 6-digit India OTP
                            if (best == null) best = tok;
                        }
                    }
                }
            } else {
                i++;
            }
        }
        return best;
    }

    private String formatTime(long ms) {
        if (timeFmt == null) timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (dateFmt == null) dateFmt = new SimpleDateFormat("d MMM", Locale.getDefault());
        long diff = System.currentTimeMillis() - ms;
        return (diff < 86400000L && diff >= -60000L) ? timeFmt.format(new Date(ms)) : dateFmt.format(new Date(ms));
    }

    private String readStyleKey() {
        String s = null;
        try { s = Settings.System.getString(getContentResolver(), KEY_STYLE); } catch (Throwable ignored) {}
        return (s == null || s.trim().isEmpty()) ? "warm:color:waves" : s.trim().toLowerCase(Locale.ROOT);
    }

    private void initTheme() {
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        darkMode = (night != Configuration.UI_MODE_NIGHT_NO);
        activeStyle = readStyleKey();
        String[] p = activeStyle.split(":");
        boolean cool = p.length > 0 && "cool".equals(p[0]);
        monoMode = p.length > 1 && "mono".equals(p[1]);

        if (monoMode) {
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            monoPaint = new Paint();
            monoPaint.setColorFilter(new ColorMatrixColorFilter(cm));
        }

        if (!cool && !monoMode && darkMode) {
            colBg = 0xFF06070A; colS1 = 0xFF101418; colS2 = 0xFF181C20; colPressed = 0xFF282C30;
            colHairline = 0xFF282C30; colSpecular = 0xFF383C40; colInk = 0xFFF7F7F7; colSecondary = 0xFFA5A6A5;
            colAccent = 0xFFFF5918; colAccentInk = 0xFFFFFFFF; colOk = 0xFF31D77B;
            colSky = 0xFF42B6FF; colAmber = 0xFFFFBE31; colRose = 0xFFFF4942;
        } else if (!cool && !monoMode) {
            colBg = 0xFFF7F3EC; colS1 = 0xFFEFEBE7; colS2 = 0xFFFFFFFF; colPressed = 0xFFE5DFD7;
            colHairline = 0xFFD6D3CE; colSpecular = 0xFFFFFFFF; colInk = 0xFF181818; colSecondary = 0xFF525552;
            colAccent = 0xFFD94612; colAccentInk = 0xFFFFFFFF; colOk = 0xFF0F8A47;
            colSky = 0xFF0869AD; colAmber = 0xFF945500; colRose = 0xFFC62821;
        } else if (!cool && darkMode) {
            colBg = 0xFF000000; colS1 = 0xFF141416; colS2 = 0xFF202024; colPressed = 0xFF2C2C32;
            colHairline = 0xFF2C2C30; colSpecular = 0xFF3E3E44; colInk = 0xFFF5F5F5; colSecondary = 0xFFA1A1AA;
            colAccent = 0xFFF5F5F5; colAccentInk = 0xFF0A0A0C; colOk = 0xFFFF5918;
            colSky = 0xFFA1A1AA; colAmber = 0xFFD4D4D8; colRose = 0xFFA1A1AA;
        } else if (!cool) {
            colBg = 0xFFF4F1EA; colS1 = 0xFFE8E4DC; colS2 = 0xFFFFFEFA; colPressed = 0xFFDDD8CE;
            colHairline = 0xFFCCC7BC; colSpecular = 0xFFFFFFFF; colInk = 0xFF181818; colSecondary = 0xFF57534E;
            colAccent = 0xFF181818; colAccentInk = 0xFFF4F1EA; colOk = 0xFF181818;
            colSky = 0xFF57534E; colAmber = 0xFF57534E; colRose = 0xFF57534E;
        } else if (!monoMode && darkMode) {
            colBg = 0xFF0B1020; colS1 = 0xFF141E34; colS2 = 0xFF202E4C; colPressed = 0xFF2B3D63;
            colHairline = 0xFF2A3B5E; colSpecular = 0xFF3C5280; colInk = 0xFFF1F5F9; colSecondary = 0xFF94A3B8;
            colAccent = 0xFF2DD4BF; colAccentInk = 0xFF06201D; colOk = 0xFF34D399;
            colSky = 0xFF38BDF8; colAmber = 0xFF818CF8; colRose = 0xFFFB7185;
        } else if (!monoMode) {
            colBg = 0xFFF3F7F6; colS1 = 0xFFE5EFEC; colS2 = 0xFFFFFFFF; colPressed = 0xFFD7E5E1;
            colHairline = 0xFFC8DCD6; colSpecular = 0xFFFFFFFF; colInk = 0xFF0F172A; colSecondary = 0xFF475569;
            colAccent = 0xFF0D9488; colAccentInk = 0xFFFFFFFF; colOk = 0xFF059669;
            colSky = 0xFF0284C7; colAmber = 0xFF7C3AED; colRose = 0xFFE11D48;
        } else if (darkMode) {
            colBg = 0xFF121316; colS1 = 0xFF1C1E23; colS2 = 0xFF282B33; colPressed = 0xFF343842;
            colHairline = 0xFF323640; colSpecular = 0xFF454A57; colInk = 0xFFF1F5F9; colSecondary = 0xFF94A3B8;
            colAccent = 0xFFE2E6EE; colAccentInk = 0xFF121316; colOk = 0xFFCBD5E1;
            colSky = 0xFF94A3B8; colAmber = 0xFFCBD5E1; colRose = 0xFF94A3B8;
        } else {
            colBg = 0xFFF2F4F7; colS1 = 0xFFE8ECF2; colS2 = 0xFFFFFFFF; colPressed = 0xFFDCE2EC;
            colHairline = 0xFFCBD5E1; colSpecular = 0xFFFFFFFF; colInk = 0xFF0F172A; colSecondary = 0xFF475569;
            colAccent = 0xFF0F172A; colAccentInk = 0xFFFFFFFF; colOk = 0xFF334155;
            colSky = 0xFF475569; colAmber = 0xFF475569; colRose = 0xFF475569;
        }
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        Window w = getWindow();
        if (w == null) return;
        try {
            w.getDecorView();
            w.setStatusBarColor(colBg);
            w.setNavigationBarColor(colBg);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(darkMode ? 0 : mask, mask);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void applyMonoLayer(View v) {
        if (monoMode && monoPaint != null) {
            v.setLayerType(View.LAYER_TYPE_SOFTWARE, monoPaint);
        }
    }

    private void attachTick(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            return false;
        });
    }

    private int avatarColor(String addr) {
        if (monoMode) return colS1;
        int[] pal = {colAccent, colSky, colOk, colAmber, colRose};
        int h = Math.abs(addr.hashCode()) % pal.length;
        return tintSurface(pal[h]);
    }

    private int tintSurface(int tone) {
        int w = darkMode ? 22 : 14;
        int r = (Color.red(tone) * w + Color.red(colS2) * (100 - w)) / 100;
        int g = (Color.green(tone) * w + Color.green(colS2) * (100 - w)) / 100;
        int b = (Color.blue(tone) * w + Color.blue(colS2) * (100 - w)) / 100;
        return Color.rgb(r & 0xF8, g & 0xFC, b & 0xF8);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class ThreadAdapter extends BaseAdapter {
        @Override public int getCount() { return threads.size(); }
        @Override public Object getItem(int pos) { return threads.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            ThreadSummary t = threads.get(pos);
            LinearLayout card = new LinearLayout(CarnotMessagesActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(new SurfaceDrawable(colS2, colPressed, colHairline, colSpecular, dp(16)));
            card.setPadding(dp(12), dp(12), dp(12), dp(12));

            LinearLayout row = new LinearLayout(CarnotMessagesActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            TextView av = new TextView(CarnotMessagesActivity.this);
            String badgeTxt = (t.latestOtp != null) ? "\uD83D\uDD10"
                    : t.addr.substring(0, 1).toUpperCase(Locale.ROOT);
            av.setText(badgeTxt);
            av.setTextColor(colInk);
            av.setTextSize(TypedValue.COMPLEX_UNIT_SP, t.latestOtp != null ? 18 : 16);
            av.setTypeface(Typeface.DEFAULT_BOLD);
            av.setGravity(Gravity.CENTER);
            av.setBackground(new SurfaceDrawable(avatarColor(t.addr), colPressed, colHairline, colSpecular, dp(21)));
            applyMonoLayer(av);
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(42), dp(42));
            avLp.rightMargin = dp(12);
            row.addView(av, avLp);

            LinearLayout col = new LinearLayout(CarnotMessagesActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);

            LinearLayout hdr = new LinearLayout(CarnotMessagesActivity.this);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            TextView sender = new TextView(CarnotMessagesActivity.this);
            sender.setText(t.isSample ? (t.addr + " \u00B7 Preview") : t.addr);
            sender.setTextColor(colInk);
            sender.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            sender.setTypeface(Typeface.DEFAULT_BOLD);
            sender.setSingleLine(true);
            sender.setEllipsize(TextUtils.TruncateAt.END);
            hdr.addView(sender, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

            TextView ts = new TextView(CarnotMessagesActivity.this);
            ts.setText(formatTime(t.dateMs));
            ts.setTextColor(colSecondary);
            ts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            ts.setFontFeatureSettings("tnum");
            hdr.addView(ts);
            col.addView(hdr);

            TextView prev = new TextView(CarnotMessagesActivity.this);
            prev.setText(t.preview);
            prev.setTextColor(colSecondary);
            prev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            prev.setMaxLines(2);
            prev.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.topMargin = dp(2);
            col.addView(prev, pLp);

            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
            card.addView(row);

            if (t.latestOtp != null) {
                TextView otpPill = new TextView(CarnotMessagesActivity.this);
                otpPill.setText("\uD83D\uDCCB Copy OTP: " + t.latestOtp);
                otpPill.setTextColor(colAccentInk);
                otpPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                otpPill.setTypeface(Typeface.DEFAULT_BOLD);
                otpPill.setFontFeatureSettings("tnum");
                otpPill.setPadding(dp(12), dp(6), dp(12), dp(6));
                otpPill.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(14)));
                otpPill.setOnClickListener(v -> copyOtp(v, t.latestOtp));
                LinearLayout.LayoutParams opLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                opLp.topMargin = dp(8);
                opLp.leftMargin = dp(54);
                card.addView(otpPill, opLp);
            }
            return card;
        }
    }

    private final class BubbleAdapter extends BaseAdapter {
        @Override public int getCount() { return activeThreadMsgs.size(); }
        @Override public Object getItem(int pos) { return activeThreadMsgs.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            MsgItem m = activeThreadMsgs.get(pos);
            LinearLayout wrap = new LinearLayout(CarnotMessagesActivity.this);
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setGravity(m.sent ? Gravity.END : Gravity.START);

            LinearLayout bubble = new LinearLayout(CarnotMessagesActivity.this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(dp(13), dp(10), dp(13), dp(10));
            bubble.setBackground(new SurfaceDrawable(
                    m.sent ? colAccent : colS2, colPressed,
                    m.sent ? colAccent : colHairline, colSpecular, dp(16)));

            TextView body = new TextView(CarnotMessagesActivity.this);
            body.setText(m.body);
            body.setTextColor(m.sent ? colAccentInk : colInk);
            body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            bubble.addView(body);

            if (m.otp != null) {
                TextView pill = new TextView(CarnotMessagesActivity.this);
                pill.setText("\uD83D\uDCCB Copy OTP: " + m.otp);
                pill.setTextColor(colAccentInk);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                pill.setTypeface(Typeface.DEFAULT_BOLD);
                pill.setFontFeatureSettings("tnum");
                pill.setPadding(dp(12), dp(6), dp(12), dp(6));
                pill.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(14)));
                pill.setOnClickListener(v -> copyOtp(v, m.otp));
                LinearLayout.LayoutParams opLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                opLp.topMargin = dp(8);
                bubble.addView(pill, opLp);
            }

            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (m.sent) bLp.leftMargin = dp(48);
            else bLp.rightMargin = dp(48);
            wrap.addView(bubble, bLp);

            TextView ts = new TextView(CarnotMessagesActivity.this);
            ts.setText(formatTime(m.dateMs));
            ts.setTextColor(colSecondary);
            ts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            ts.setFontFeatureSettings("tnum");
            ts.setPadding(dp(6), dp(2), dp(6), 0);
            wrap.addView(ts);
            return wrap;
        }
    }

    private static final class SurfaceDrawable extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint spec = new Paint();
        private final RectF rf = new RectF();
        private final int normalCol, pressedCol;
        private final float radius;
        private boolean pressed = false;

        SurfaceDrawable(int normalCol, int pressedCol, int hairlineCol, int specCol, float radius) {
            this.normalCol = normalCol;
            this.pressedCol = pressedCol;
            this.radius = radius;
            fill.setColor(normalCol);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(1f);
            stroke.setColor(hairlineCol);
            spec.setStrokeWidth(1f);
            spec.setColor(specCol);
        }

        @Override public boolean isStateful() { return normalCol != pressedCol; }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean p = false;
            for (int s : state) if (s == android.R.attr.state_pressed) { p = true; break; }
            if (p != pressed) {
                pressed = p;
                fill.setColor(pressed ? pressedCol : normalCol);
                invalidateSelf();
                return true;
            }
            return false;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            rf.set(b.left + 0.5f, b.top + 0.5f, b.right - 0.5f, b.bottom - 0.5f);
            float r = Math.min(radius, Math.min(rf.width(), rf.height()) * 0.5f);
            c.drawRoundRect(rf, r, r, fill);
            c.drawRoundRect(rf, r, r, stroke);
            if (rf.right - r > rf.left + r + 2f) {
                c.drawLine(rf.left + r, rf.top + 1f, rf.right - r, rf.top + 1f, spec);
            }
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
