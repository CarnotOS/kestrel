package org.carnot.phone;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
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
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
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
import java.util.List;
import java.util.Locale;

/**
 * CarnotPhoneActivity (CarnotOS Kestrel v1.3):
 * Unified Dialer + Recents + Contacts (<= 28 KiB APK).
 * Zero AndroidX, zero Compose, RGB_565 software Canvas, full 8-theme A1..B4,
 * machined 14 dp squircle dialpad, emerald Call hero pill, CallLog + Contacts.
 */
public final class CarnotPhoneActivity extends Activity {

    private static final String KEY_STYLE = "carnot_visual_style";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";
    private static final int REQ_LOG = 201;
    private static final int REQ_CONTACTS = 202;

    private static final class CallEntry {
        final String name;
        final String number;
        final long dateMs;
        final long durationSec;
        final int type;

        CallEntry(String name, String number, long dateMs, long durationSec, int type) {
            this.name = name;
            this.number = number;
            this.dateMs = dateMs;
            this.durationSec = durationSec;
            this.type = type;
        }
    }

    private static final class ContactEntry {
        final String name;
        final String nameLower;
        final String number;

        ContactEntry(String name, String number) {
            this.name = name;
            this.nameLower = (name + " " + number).toLowerCase(Locale.ROOT);
            this.number = number;
        }
    }

    // 8-theme palette tokens
    private String activeStyle = "warm:color:waves";
    private boolean darkMode;
    private boolean monoMode;
    private int colBg, colS1, colS2, colPressed, colHairline, colSpecular;
    private int colInk, colSecondary, colAccent, colAccentInk, colOk, colSky, colAmber, colRose;
    private Paint monoPaint;

    private final StringBuilder dialed = new StringBuilder();
    private final List<CallEntry> recents = new ArrayList<>();
    private final List<ContactEntry> allContacts = new ArrayList<>();
    private final List<ContactEntry> visibleContacts = new ArrayList<>();

    private final TextView[] tabBtns = new TextView[3];
    private final View[] panes = new View[3];
    private int activeTab = 0;

    private TextView dialDisplay;
    private TextView recentsPermBtn;
    private LinearLayout recentsPermCard;
    private TextView recentsEmpty;
    private LinearLayout contactsPermCard;
    private TextView contactsEmpty;
    private EditText contactSearch;
    private RecentsAdapter recentsAdapter;
    private ContactsAdapter contactsAdapter;
    private SimpleDateFormat timeFmt;
    private SimpleDateFormat dateFmt;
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
        root.setPadding(padH, dp(36), padH, dp(14));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                int bot = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                v.setPadding(padH, Math.max(dp(14), top + dp(10)), padH, Math.max(dp(12), bot + dp(8)));
            }
            return insets;
        });

        // 1. Segmented 3-Tab Visual Bar: Dial | Recents | Contacts
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackground(new SurfaceDrawable(colS1, colS1, colHairline, colSpecular, dp(16)));
        tabBar.setPadding(dp(4), dp(4), dp(4), dp(4));

        String[] tabTitles = {"\u2328\uFE0F Dial", "\uD83D\uDD52 Recents", "\uD83D\uDC64 Contacts"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(tabTitles[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(6), dp(10), dp(6), dp(10));
            applyMonoLayer(tv);
            attachTick(tv);
            tv.setOnClickListener(v -> selectTab(idx));
            tabBtns[i] = tv;
            tabBar.addView(tv, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
        }
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(12);
        root.addView(tabBar, tbLp);

        // 2. Three Panes
        panes[0] = buildDialPane();
        panes[1] = buildRecentsPane();
        panes[2] = buildContactsPane();
        for (int i = 0; i < 3; i++) {
            root.addView(panes[i], new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        }

        setContentView(root);
        applySystemBars();

        IntentFilter tf = new IntentFilter(ACTION_THEME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(themeReceiver, tf, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(themeReceiver, tf);
        }
        themeReceiverRegistered = true;

        handleDialIntent(getIntent());
        selectTab(0);
    }

    private void handleDialIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null && "tel".equals(data.getScheme()) && data.getSchemeSpecificPart() != null) {
            dialed.setLength(0);
            dialed.append(data.getSchemeSpecificPart().trim());
            updateDialDisplay();
        }
    }

    private View buildDialPane() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);

        // Crisp tabular number display
        dialDisplay = new TextView(this);
        dialDisplay.setTextColor(colInk);
        dialDisplay.setHint("Enter number");
        dialDisplay.setHintTextColor(colSecondary);
        dialDisplay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 36);
        dialDisplay.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        dialDisplay.setFontFeatureSettings("tnum");
        dialDisplay.setGravity(Gravity.CENTER);
        dialDisplay.setSingleLine(true);
        dialDisplay.setEllipsize(TextUtils.TruncateAt.START);
        dialDisplay.setPadding(dp(8), dp(14), dp(8), dp(14));
        pane.addView(dialDisplay, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // Machined 14 dp squircle keypad
        String[][] digits = {
            {"1", "2", "3"},
            {"4", "5", "6"},
            {"7", "8", "9"},
            {"*", "0", "#"}
        };
        String[][] subs = {
            {"", "ABC", "DEF"},
            {"GHI", "JKL", "MNO"},
            {"PQRS", "TUV", "WXYZ"},
            {"", "+", ""}
        };

        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final String d = digits[r][c];
                final String sub = subs[r][c];
                LinearLayout key = new LinearLayout(this);
                key.setOrientation(LinearLayout.VERTICAL);
                key.setGravity(Gravity.CENTER);
                key.setBackground(new SurfaceDrawable(colS2, colPressed, colHairline, colSpecular, dp(14)));
                key.setPadding(dp(4), dp(6), dp(4), dp(6));

                TextView num = new TextView(this);
                num.setText(d);
                num.setTextColor(colInk);
                num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25);
                num.setFontFeatureSettings("tnum");
                num.setIncludeFontPadding(false);
                num.setGravity(Gravity.CENTER);
                key.addView(num);

                TextView subTv = new TextView(this);
                subTv.setText(sub.isEmpty() ? " " : sub);
                subTv.setTextColor(colSecondary);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                subTv.setIncludeFontPadding(false);
                subTv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.topMargin = dp(2);
                key.addView(subTv, sLp);

                key.setOnTouchListener((v, ev) -> {
                    if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    }
                    return false;
                });
                key.setOnClickListener(v -> appendDigit(d));
                if ("0".equals(d)) {
                    key.setOnLongClickListener(v -> {
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        appendDigit("+");
                        return true;
                    });
                }

                LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(0, dp(68), 1.0f);
                if (c > 0) kLp.leftMargin = dp(8);
                row.addView(key, kLp);
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(8);
            pane.addView(row, rLp);
        }

        // Bottom Hero Action Row: Message | Emerald Call Pill | Backspace
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        TextView msgBtn = new TextView(this);
        msgBtn.setText("\uD83D\uDCAC");
        msgBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        msgBtn.setGravity(Gravity.CENTER);
        msgBtn.setBackground(new SurfaceDrawable(colS1, colPressed, colHairline, colSpecular, dp(16)));
        applyMonoLayer(msgBtn);
        attachTick(msgBtn);
        msgBtn.setOnClickListener(v -> {
            if (dialed.length() > 0) messageNumber(dialed.toString());
        });
        actions.addView(msgBtn, new LinearLayout.LayoutParams(0, dp(56), 1.0f));

        int callBg = monoMode ? colAccent : colOk;
        int callFg = monoMode ? colAccentInk : Color.WHITE;
        TextView callHero = new TextView(this);
        callHero.setText("\uD83D\uDCDE Call");
        callHero.setTextColor(callFg);
        callHero.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        callHero.setTypeface(Typeface.DEFAULT_BOLD);
        callHero.setGravity(Gravity.CENTER);
        callHero.setBackground(new SurfaceDrawable(callBg, colPressed, callBg, colSpecular, dp(28)));
        applyMonoLayer(callHero);
        attachTick(callHero);
        callHero.setOnClickListener(v -> {
            if (dialed.length() > 0) placeCall(dialed.toString());
            else Toast.makeText(this, "Enter a phone number", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(56), 1.8f);
        cLp.leftMargin = dp(10);
        cLp.rightMargin = dp(10);
        actions.addView(callHero, cLp);

        TextView delBtn = new TextView(this);
        delBtn.setText("\u232B");
        delBtn.setTextColor(colInk);
        delBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        delBtn.setGravity(Gravity.CENTER);
        delBtn.setBackground(new SurfaceDrawable(colS1, colPressed, colHairline, colSpecular, dp(16)));
        attachTick(delBtn);
        delBtn.setOnClickListener(v -> {
            if (dialed.length() > 0) {
                dialed.deleteCharAt(dialed.length() - 1);
                updateDialDisplay();
            }
        });
        delBtn.setOnLongClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            dialed.setLength(0);
            updateDialDisplay();
            return true;
        });
        actions.addView(delBtn, new LinearLayout.LayoutParams(0, dp(56), 1.0f));

        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(6);
        pane.addView(actions, aLp);
        return pane;
    }

    private View buildRecentsPane() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);

        recentsPermCard = makePermCard("\uD83D\uDD12 Allow Call Log to view recent calls",
                v -> requestPermissions(new String[]{Manifest.permission.READ_CALL_LOG}, REQ_LOG));
        pane.addView(recentsPermCard, bottomLp(dp(10)));

        recentsEmpty = new TextView(this);
        recentsEmpty.setText("No recent calls yet.");
        recentsEmpty.setTextColor(colSecondary);
        recentsEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        recentsEmpty.setGravity(Gravity.CENTER);
        recentsEmpty.setPadding(dp(16), dp(32), dp(16), dp(32));
        recentsEmpty.setVisibility(View.GONE);
        pane.addView(recentsEmpty);

        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(dp(8));
        lv.setSelector(android.R.color.transparent);
        lv.setCacheColorHint(colBg);
        recentsAdapter = new RecentsAdapter();
        lv.setAdapter(recentsAdapter);
        lv.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < recents.size()) {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                placeCall(recents.get(pos).number);
            }
        });
        pane.addView(lv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        return pane;
    }

    private View buildContactsPane() {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        contactSearch = new EditText(this);
        contactSearch.setHint("\uD83D\uDD0D Search contacts");
        contactSearch.setHintTextColor(colSecondary);
        contactSearch.setTextColor(colInk);
        contactSearch.setBackground(new SurfaceDrawable(colS1, colS1, colHairline, colSpecular, dp(22)));
        contactSearch.setPadding(dp(14), dp(10), dp(14), dp(10));
        contactSearch.setSingleLine(true);
        contactSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        contactSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                filterContacts(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        top.addView(contactSearch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView addBtn = new TextView(this);
        addBtn.setText("\u2795 New");
        addBtn.setTextColor(colAccentInk);
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        addBtn.setTypeface(Typeface.DEFAULT_BOLD);
        addBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        addBtn.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(18)));
        attachTick(addBtn);
        addBtn.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI);
                startActivity(i);
            } catch (Throwable ignored) {}
        });
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.leftMargin = dp(8);
        top.addView(addBtn, abLp);
        pane.addView(top, bottomLp(dp(10)));

        contactsPermCard = makePermCard("\uD83D\uDD12 Allow Contacts to browse people",
                v -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS));
        pane.addView(contactsPermCard, bottomLp(dp(10)));

        contactsEmpty = new TextView(this);
        contactsEmpty.setText("No contacts found.");
        contactsEmpty.setTextColor(colSecondary);
        contactsEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        contactsEmpty.setGravity(Gravity.CENTER);
        contactsEmpty.setPadding(dp(16), dp(32), dp(16), dp(32));
        contactsEmpty.setVisibility(View.GONE);
        pane.addView(contactsEmpty);

        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(dp(8));
        lv.setSelector(android.R.color.transparent);
        lv.setCacheColorHint(colBg);
        contactsAdapter = new ContactsAdapter();
        lv.setAdapter(contactsAdapter);
        pane.addView(lv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));
        return pane;
    }

    private LinearLayout makePermCard(String text, View.OnClickListener onGrant) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(new SurfaceDrawable(colS1, colS1, colHairline, colSpecular, dp(16)));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(colSecondary);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        card.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView btn = new TextView(this);
        btn.setText("Allow");
        btn.setTextColor(colAccentInk);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(dp(12), dp(6), dp(12), dp(6));
        btn.setBackground(new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(14)));
        attachTick(btn);
        btn.setOnClickListener(onGrant);
        recentsPermBtn = btn;
        card.addView(btn);
        return card;
    }

    private void selectTab(int idx) {
        activeTab = idx;
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == idx);
            panes[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            tabBtns[i].setTextColor(sel ? colAccentInk : colSecondary);
            tabBtns[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tabBtns[i].setBackground(sel
                    ? new SurfaceDrawable(colAccent, colPressed, colAccent, colSpecular, dp(12))
                    : null);
        }
        if (idx == 1) loadRecents();
        else if (idx == 2) loadContacts();
    }

    private void appendDigit(String s) {
        if (dialed.length() < 24) {
            dialed.append(s);
            updateDialDisplay();
        }
    }

    private void updateDialDisplay() {
        dialDisplay.setText(dialed.toString());
    }

    private void placeCall(String number) {
        if (number == null || number.trim().isEmpty()) return;
        Uri uri = Uri.parse("tel:" + Uri.encode(number.trim()));
        try {
            if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                startActivity(new Intent(Intent.ACTION_CALL, uri));
            } else {
                startActivity(new Intent(Intent.ACTION_DIAL, uri));
            }
        } catch (Throwable ignored) {
            try { startActivity(new Intent(Intent.ACTION_DIAL, uri)); } catch (Throwable ignored2) {}
        }
    }

    private void messageNumber(String number) {
        if (number == null || number.trim().isEmpty()) return;
        try {
            Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number.trim())));
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void loadRecents() {
        boolean hasPerm = checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        recentsPermCard.setVisibility(hasPerm ? View.GONE : View.VISIBLE);
        recents.clear();
        if (hasPerm) {
            Cursor c = null;
            try {
                c = getContentResolver().query(
                        CallLog.Calls.CONTENT_URI,
                        new String[]{CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER,
                                CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE},
                        null, null, CallLog.Calls.DATE + " DESC");
                if (c != null) {
                    int n = 0;
                    while (c.moveToNext() && n < 60) {
                        String name = c.getString(0);
                        String num = c.getString(1);
                        if (num == null) num = "";
                        if (name == null || name.trim().isEmpty()) name = num;
                        recents.add(new CallEntry(name.trim(), num.trim(), c.getLong(2), c.getLong(3), c.getInt(4)));
                        n++;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        recentsEmpty.setVisibility(hasPerm && recents.isEmpty() ? View.VISIBLE : View.GONE);
        recentsAdapter.notifyDataSetChanged();
    }

    private void loadContacts() {
        boolean hasPerm = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        contactsPermCard.setVisibility(hasPerm ? View.GONE : View.VISIBLE);
        allContacts.clear();
        if (hasPerm) {
            Cursor c = null;
            try {
                c = getContentResolver().query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                ContactsContract.CommonDataKinds.Phone.NUMBER},
                        null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
                if (c != null) {
                    int n = 0;
                    while (c.moveToNext() && n < 250) {
                        String name = c.getString(0);
                        String num = c.getString(1);
                        if (num == null || num.trim().isEmpty()) continue;
                        if (name == null || name.trim().isEmpty()) name = num;
                        allContacts.add(new ContactEntry(name.trim(), num.trim()));
                        n++;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        String q = (contactSearch != null && contactSearch.getText() != null)
                ? contactSearch.getText().toString() : "";
        filterContacts(q);
        contactsEmpty.setVisibility(hasPerm && visibleContacts.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void filterContacts(String raw) {
        String q = raw.trim().toLowerCase(Locale.ROOT);
        visibleContacts.clear();
        for (ContactEntry e : allContacts) {
            if (q.isEmpty() || e.nameLower.contains(q)) visibleContacts.add(e);
        }
        contactsAdapter.notifyDataSetChanged();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!readStyleKey().equals(activeStyle)) {
            recreate();
            return;
        }
        if (activeTab == 1) loadRecents();
        else if (activeTab == 2) loadContacts();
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
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_LOG) loadRecents();
        else if (req == REQ_CONTACTS) loadContacts();
    }

    private String formatTime(long ms) {
        if (timeFmt == null) timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (dateFmt == null) dateFmt = new SimpleDateFormat("d MMM", Locale.getDefault());
        long diff = System.currentTimeMillis() - ms;
        return (diff < 86400000L && diff >= -60000L) ? timeFmt.format(new Date(ms)) : dateFmt.format(new Date(ms));
    }

    private static String formatDuration(long sec) {
        if (sec <= 0) return "";
        if (sec < 60) return " \u00B7 " + sec + "s";
        return " \u00B7 " + (sec / 60) + "m " + (sec % 60) + "s";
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

    private LinearLayout.LayoutParams bottomLp(int mb) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = mb;
        return lp;
    }

    private int tintSurface(int tone) {
        int w = darkMode ? 22 : 14;
        int r = (Color.red(tone) * w + Color.red(colS2) * (100 - w)) / 100;
        int g = (Color.green(tone) * w + Color.green(colS2) * (100 - w)) / 100;
        int b = (Color.blue(tone) * w + Color.blue(colS2) * (100 - w)) / 100;
        return Color.rgb(r & 0xF8, g & 0xFC, b & 0xF8);
    }

    private int avatarBg(String key) {
        if (monoMode) return colS1;
        int[] pal = {colAccent, colSky, colOk, colAmber, colRose};
        return tintSurface(pal[Math.abs(key.hashCode()) % pal.length]);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class RecentsAdapter extends BaseAdapter {
        @Override public int getCount() { return recents.size(); }
        @Override public Object getItem(int pos) { return recents.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            CallEntry e = recents.get(pos);
            LinearLayout row = new LinearLayout(CarnotPhoneActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(new SurfaceDrawable(colS2, colPressed, colHairline, colSpecular, dp(14)));
            row.setPadding(dp(12), dp(10), dp(12), dp(10));

            String icon = (e.type == CallLog.Calls.OUTGOING_TYPE) ? "\u2197\uFE0F"
                    : (e.type == CallLog.Calls.MISSED_TYPE) ? "\u274C" : "\u2199\uFE0F";
            int tone = (e.type == CallLog.Calls.OUTGOING_TYPE) ? colSky
                    : (e.type == CallLog.Calls.MISSED_TYPE) ? colRose : colOk;

            TextView badge = new TextView(CarnotPhoneActivity.this);
            badge.setText(icon);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(new SurfaceDrawable(
                    monoMode ? colS1 : tintSurface(tone), colPressed, colHairline, colSpecular, dp(19)));
            applyMonoLayer(badge);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            bLp.rightMargin = dp(12);
            row.addView(badge, bLp);

            LinearLayout col = new LinearLayout(CarnotPhoneActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView nm = new TextView(CarnotPhoneActivity.this);
            nm.setText(e.name);
            nm.setTextColor(e.type == CallLog.Calls.MISSED_TYPE && !monoMode ? colRose : colInk);
            nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            nm.setTypeface(Typeface.DEFAULT_BOLD);
            nm.setSingleLine(true);
            col.addView(nm);

            TextView sub = new TextView(CarnotPhoneActivity.this);
            sub.setText(formatTime(e.dateMs) + formatDuration(e.durationSec));
            sub.setTextColor(colSecondary);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            sub.setFontFeatureSettings("tnum");
            col.addView(sub);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

            TextView cb = new TextView(CarnotPhoneActivity.this);
            cb.setText("\uD83D\uDCDE");
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            cb.setGravity(Gravity.CENTER);
            cb.setBackground(new SurfaceDrawable(colS1, colPressed, colHairline, colSpecular, dp(19)));
            applyMonoLayer(cb);
            cb.setOnClickListener(v -> placeCall(e.number));
            row.addView(cb, new LinearLayout.LayoutParams(dp(38), dp(38)));
            return row;
        }
    }

    private final class ContactsAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleContacts.size(); }
        @Override public Object getItem(int pos) { return visibleContacts.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            ContactEntry e = visibleContacts.get(pos);
            LinearLayout row = new LinearLayout(CarnotPhoneActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(new SurfaceDrawable(colS2, colPressed, colHairline, colSpecular, dp(14)));
            row.setPadding(dp(12), dp(10), dp(10), dp(10));

            TextView av = new TextView(CarnotPhoneActivity.this);
            av.setText(e.name.substring(0, 1).toUpperCase(Locale.ROOT));
            av.setTextColor(colInk);
            av.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            av.setTypeface(Typeface.DEFAULT_BOLD);
            av.setGravity(Gravity.CENTER);
            av.setBackground(new SurfaceDrawable(avatarBg(e.name), colPressed, colHairline, colSpecular, dp(20)));
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            aLp.rightMargin = dp(12);
            row.addView(av, aLp);

            LinearLayout col = new LinearLayout(CarnotPhoneActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView nm = new TextView(CarnotPhoneActivity.this);
            nm.setText(e.name);
            nm.setTextColor(colInk);
            nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            nm.setTypeface(Typeface.DEFAULT_BOLD);
            nm.setSingleLine(true);
            col.addView(nm);

            TextView num = new TextView(CarnotPhoneActivity.this);
            num.setText(e.number);
            num.setTextColor(colSecondary);
            num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            num.setFontFeatureSettings("tnum");
            num.setSingleLine(true);
            col.addView(num);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

            TextView call = new TextView(CarnotPhoneActivity.this);
            call.setText("\uD83D\uDCDE");
            call.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            call.setGravity(Gravity.CENTER);
            call.setBackground(new SurfaceDrawable(colS1, colPressed, colHairline, colSpecular, dp(19)));
            applyMonoLayer(call);
            attachTick(call);
            call.setOnClickListener(v -> placeCall(e.number));
            row.addView(call, new LinearLayout.LayoutParams(dp(38), dp(38)));

            TextView msg = new TextView(CarnotPhoneActivity.this);
            msg.setText("\uD83D\uDCAC");
            msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            msg.setGravity(Gravity.CENTER);
            msg.setBackground(new SurfaceDrawable(colS1, colPressed, colHairline, colSpecular, dp(19)));
            applyMonoLayer(msg);
            attachTick(msg);
            msg.setOnClickListener(v -> messageNumber(e.number));
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            mLp.leftMargin = dp(6);
            row.addView(msg, mLp);
            return row;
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
