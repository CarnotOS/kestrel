package org.carnot.files;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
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
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * CarnotFilesActivity (CarnotOS Kestrel v1.2):
 * Visual-first bare-metal file manager (<= 28 KB APK) adapting across all 8 CarnotOS themes.
 * Colorful category squircle badges in Color mode; refined monochrome hairline squircles in Mono mode.
 */
public final class CarnotFilesActivity extends Activity {

    private static final String STYLE_KEY = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";
    private static final int REQ_STORAGE_PERM = 101;
    private static final int MAX_PREVIEW_BYTES = 65536;

    // 8 exact themes: idx = (cool ? 4 : 0) + (mono ? 2 : 0) + (dark ? 0 : 1)
    // 0:bg, 1:s1, 2:s2, 3:pressed, 4:hairline, 5:specular, 6:ink, 7:sec,
    // 8:accent, 9:accentInk, 10:ok, 11:accentTint, 12:okTint, 13:sky, 14:amber, 15:rose
    private static final int[][] THEMES = {
        { 0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5,
          0xFFFF5918, 0xFFFFFFFF, 0xFF31D77B, 0xFF301810, 0xFF102818, 0xFF42B6FF, 0xFFFFBE31, 0xFFFF4942 },
        { 0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE7E3DE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552,
          0xFFD94612, 0xFFFFFFFF, 0xFF0F8A47, 0xFFF7E3D6, 0xFFDEF3E7, 0xFF0869AD, 0xFF945500, 0xFFC62821 },
        { 0xFF000000, 0xFF141416, 0xFF202024, 0xFF2E2E34, 0xFF2E2E34, 0xFF404048, 0xFFF5F5F5, 0xFFA1A1AA,
          0xFFF5F5F5, 0xFF0A0A0C, 0xFFFF5918, 0xFF26262A, 0xFF26262A, 0xFFD4D4D8, 0xFFA1A1AA, 0xFFF5F5F5 },
        { 0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDBD6CC, 0xFFCFC9BD, 0xFFFFFFFF, 0xFF181818, 0xFF57534E,
          0xFF181818, 0xFFF4F1EA, 0xFF181818, 0xFFE2DDD3, 0xFFE2DDD3, 0xFF3F3F46, 0xFF57534E, 0xFF181818 },
        { 0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2C3E64, 0xFF2A3B5E, 0xFF3B507A, 0xFFF0F6FF, 0xFF94A3B8,
          0xFF2DD4BF, 0xFF06201D, 0xFF34D399, 0xFF102E34, 0xFF102E2A, 0xFF38BDF8, 0xFFFBBF24, 0xFFFB7185 },
        { 0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E6E2, 0xFFC7DBD5, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
          0xFF0D9488, 0xFFFFFFFF, 0xFF059669, 0xFFCCFBF1, 0xFFD1FAE5, 0xFF0284C7, 0xFFB45309, 0xFFE11D48 },
        { 0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF363A44, 0xFF343842, 0xFF474C59, 0xFFF1F5F9, 0xFF94A3B8,
          0xFFE2E6EE, 0xFF121316, 0xFFCBD5E1, 0xFF2E323C, 0xFF2E323C, 0xFFCBD5E1, 0xFF94A3B8, 0xFFE2E6EE },
        { 0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDBE1EA, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
          0xFF0F172A, 0xFFFFFFFF, 0xFF334155, 0xFFDFE5EE, 0xFFDFE5EE, 0xFF334155, 0xFF475569, 0xFF0F172A }
    };

    private boolean dark, isMono;
    private String appliedSig = "";
    private int cCanvas, cSurf1, cSurf2, cPressed, cHairline, cSpecular;
    private int cInk, cSec, cAccent, cAccentInk, cOk, cAccentTint, cOkTint;
    private int cSky, cAmber, cRose, cSkyTint, cAmberTint, cRoseTint;
    private ColorMatrixColorFilter monoFilter;

    private static final class FileEntry {
        final File file;
        final String name;
        final String nameLower;
        final boolean isDir;
        final long size;
        final long lastModified;

        FileEntry(File f) {
            this.file = f;
            this.name = f.getName();
            this.nameLower = this.name.toLowerCase(Locale.ROOT);
            this.isDir = f.isDirectory();
            this.size = this.isDir ? 0L : f.length();
            this.lastModified = f.lastModified();
        }
    }

    private final List<FileEntry> allEntries = new ArrayList<>();
    private final List<FileEntry> visibleEntries = new ArrayList<>();

    private File rootStorageDir;
    private File currentDir;
    private boolean resumed = false;
    private boolean usingFallback = false;

    private TextView countView, upPill, crumbView, permBanner, emptyView;
    private EditText filterInput;
    private ListView listView;
    private FileAdapter adapter;
    private AlertDialog activeDialog;
    private SimpleDateFormat dateFmt;

    private final TextView[] chipBtns = new TextView[4];
    private int activeChip = 0;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initPalette();

        final int padH = dp(14);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cCanvas);
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = dp(36);
            int bottom = dp(16);
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                top = Math.max(dp(12), bars.top + dp(8));
                bottom = Math.max(dp(12), bars.bottom + dp(8));
            } else {
                top = Math.max(dp(12), insets.getSystemWindowInsetTop() + dp(8));
                bottom = Math.max(dp(12), insets.getSystemWindowInsetBottom() + dp(8));
            }
            v.setPadding(padH, top, padH, bottom);
            return insets;
        });

        // 1. Clean Top Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Files");
        title.setTextColor(cInk);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title);

        countView = new TextView(this);
        countView.setTextColor(cSec);
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        countView.setFontFeatureSettings("tnum");
        countView.setPadding(dp(10), dp(2), 0, 0);
        header.addView(countView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        upPill = new TextView(this);
        upPill.setText("\u2B06\uFE0F");
        upPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        upPill.setGravity(Gravity.CENTER);
        upPill.setBackground(makePillBg(cSurf1, cPressed, cHairline, 18));
        attachHaptic(upPill, HapticFeedbackConstants.CLOCK_TICK);
        upPill.setOnClickListener(v -> navigateUp());
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(dp(38), dp(36));
        upLp.rightMargin = dp(8);
        header.addView(upPill, upLp);

        TextView newPill = new TextView(this);
        newPill.setText("\u2795 New");
        newPill.setTextColor(isMono ? cAccentInk : cAccent);
        newPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        newPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        newPill.setBackground(makePillBg(isMono ? cAccent : cAccentTint, cPressed, cAccent, 18));
        newPill.setPadding(dp(13), dp(8), dp(13), dp(8));
        attachHaptic(newPill, HapticFeedbackConstants.CLOCK_TICK);
        newPill.setOnClickListener(v -> showCreateDialog());
        header.addView(newPill);

        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = dp(12);
        root.addView(header, hLp);

        // 2. Friendly Quick-Jump Chips
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] chipLabels = {
            "\uD83C\uDFE0 Home", "\u2B07\uFE0F Downloads", "\uD83D\uDCF7 Photos", "\uD83D\uDCC4 Docs"
        };
        float[] chipWeights = { 0.88f, 1.24f, 1.00f, 0.88f };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(chipLabels[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(dp(3), dp(9), dp(3), dp(9));
            if (isMono) chip.getPaint().setColorFilter(monoFilter);
            attachHaptic(chip, HapticFeedbackConstants.CLOCK_TICK);
            chip.setOnClickListener(v -> openQuickChip(idx));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, chipWeights[i]);
            if (i > 0) clp.leftMargin = dp(6);
            chipRow.addView(chip, clp);
            chipBtns[i] = chip;
        }
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crLp.bottomMargin = dp(10);
        root.addView(chipRow, crLp);

        // 3. Human Breadcrumb
        crumbView = new TextView(this);
        crumbView.setTextColor(cSec);
        crumbView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        crumbView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        crumbView.setSingleLine(true);
        crumbView.setEllipsize(TextUtils.TruncateAt.START);
        crumbView.setBackground(makePillBg(cSurf1, cPressed, cHairline, 12));
        crumbView.setPadding(dp(12), dp(7), dp(12), dp(7));
        attachHaptic(crumbView, HapticFeedbackConstants.CLOCK_TICK);
        crumbView.setOnClickListener(v -> { if (canNavigateUp()) navigateUp(); });
        crumbView.setOnLongClickListener(v -> { openStorageRoot(); return true; });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.bottomMargin = dp(8);
        root.addView(crumbView, bLp);

        // 4. Friendly Permission Banner
        permBanner = new TextView(this);
        permBanner.setText("\uD83D\uDD13 Tap to unlock all device folders");
        permBanner.setTextColor(isMono ? cInk : cAmber);
        permBanner.setBackground(makePillBg(cAmberTint, cPressed, isMono ? cHairline : cAmber, 12));
        permBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        permBanner.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        permBanner.setPadding(dp(12), dp(9), dp(12), dp(9));
        attachHaptic(permBanner, HapticFeedbackConstants.CLOCK_TICK);
        permBanner.setOnClickListener(v -> requestStorageAccess());
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.bottomMargin = dp(8);
        root.addView(permBanner, pLp);

        // 5. Rounded Search Pill
        filterInput = new EditText(this);
        filterInput.setHint("\uD83D\uDD0D Search files...");
        filterInput.setHintTextColor(cSec);
        filterInput.setTextColor(cInk);
        filterInput.setBackground(makeCard(cSurf1, cHairline, 22));
        filterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        filterInput.setSingleLine(true);
        filterInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.bottomMargin = dp(10);
        root.addView(filterInput, fLp);

        emptyView = new TextView(this);
        emptyView.setTextColor(cSec);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(16), dp(32), dp(16), dp(32));
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setCacheColorHint(cCanvas);
        adapter = new FileAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleEntries.size()) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                onEntryClicked(visibleEntries.get(pos));
            }
        });
        listView.setOnItemLongClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleEntries.size()) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                showEntryMenu(visibleEntries.get(pos));
                return true;
            }
            return false;
        });
        root.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        applySystemBars();

        String savedPath = (savedInstanceState != null) ? savedInstanceState.getString("dir", null) : null;
        if (savedPath != null && canList(new File(savedPath))) {
            rootStorageDir = getExternalRootCandidate();
            openDirectory(new File(savedPath), false);
        } else {
            openStorageRoot();
        }
    }

    private String readStyleRaw() {
        try {
            String raw = Settings.System.getString(getContentResolver(), STYLE_KEY);
            if (raw != null && !raw.trim().isEmpty()) return raw.trim();
        } catch (Throwable ignored) {}
        return DEFAULT_STYLE;
    }

    private String currentStyleSig() {
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return ((night != Configuration.UI_MODE_NIGHT_NO) ? "d:" : "l:") + readStyleRaw();
    }

    private void initPalette() {
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        dark = (night != Configuration.UI_MODE_NIGHT_NO);
        String raw = readStyleRaw();
        appliedSig = (dark ? "d:" : "l:") + raw;
        String[] parts = raw.split(":");
        boolean isCool = parts.length > 0 && "cool".equalsIgnoreCase(parts[0].trim());
        isMono = parts.length > 1 && "mono".equalsIgnoreCase(parts[1].trim());

        int[] t = THEMES[(isCool ? 4 : 0) + (isMono ? 2 : 0) + (dark ? 0 : 1)];
        cCanvas = t[0]; cSurf1 = t[1]; cSurf2 = t[2]; cPressed = t[3];
        cHairline = t[4]; cSpecular = t[5]; cInk = t[6]; cSec = t[7];
        cAccent = t[8]; cAccentInk = t[9]; cOk = t[10]; cAccentTint = t[11];
        cOkTint = t[12]; cSky = t[13]; cAmber = t[14]; cRose = t[15];

        if (isMono) {
            cSkyTint = cSurf1;
            cAmberTint = cSurf1;
            cRoseTint = cSurf1;
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            monoFilter = new ColorMatrixColorFilter(cm);
        } else if (dark) {
            cSkyTint = isCool ? 0xFF10263C : 0xFF102030;
            cAmberTint = isCool ? 0xFF2B2416 : 0xFF282010;
            cRoseTint = isCool ? 0xFF321828 : 0xFF301418;
        } else {
            cSkyTint = isCool ? 0xFFE0F2FE : 0xFFDCEEF7;
            cAmberTint = isCool ? 0xFFFEF3C7 : 0xFFF7ECD6;
            cRoseTint = isCool ? 0xFFFFE4E6 : 0xFFF7DFDE;
        }
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        try {
            getWindow().getDecorView();
            getWindow().setStatusBarColor(cCanvas);
            getWindow().setNavigationBarColor(cCanvas);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ic = getWindow().getInsetsController();
                if (ic != null) {
                    int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ic.setSystemBarsAppearance(dark ? 0 : flags, flags);
                }
            }
        } catch (Throwable ignored) {}
    }

    private int dialogTheme() {
        return dark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (currentDir != null) out.putString("dir", currentDir.getAbsolutePath());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!currentStyleSig().equals(appliedSig)) {
            recreate();
            return;
        }
        resumed = true;
        updatePermissionBanner();
        if (usingFallback && hasFullStorageAccess()) openStorageRoot();
        else if (currentDir != null) reloadCurrentDir(false);
        else openStorageRoot();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        releaseHiddenMemory();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        releaseHiddenMemory();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            releaseHiddenMemory();
        }
    }

    private void releaseHiddenMemory() {
        dismissDialog();
        dateFmt = null;
        if (!resumed) {
            if (!visibleEntries.isEmpty() || !allEntries.isEmpty()) {
                visibleEntries.clear();
                allEntries.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE_PERM) {
            updatePermissionBanner();
            openStorageRoot();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (filterInput != null && filterInput.getText().length() > 0) {
            filterInput.setText("");
            return;
        }
        if (canNavigateUp()) {
            navigateUp();
            return;
        }
        super.onBackPressed();
    }

    private boolean hasFullStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void updatePermissionBanner() {
        if (permBanner != null) permBanner.setVisibility(hasFullStorageAccess() ? View.GONE : View.VISIBLE);
    }

    private void requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            } catch (Throwable ignored) {}
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Throwable ignored) {}
        }
        try {
            requestPermissions(new String[] {
                Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE_PERM);
        } catch (Throwable t) { toast("Grant storage access in Settings"); }
    }

    private File getExternalRootCandidate() {
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null && canList(ext)) return ext;
        } catch (Throwable ignored) {}
        File sd = new File("/sdcard");
        return canList(sd) ? sd : null;
    }

    private File getAppStorageDir() {
        try {
            File extApp = getExternalFilesDir(null);
            if (extApp != null && (extApp.exists() || extApp.mkdirs()) && canList(extApp)) return extApp;
        } catch (Throwable ignored) {}
        File internal = getFilesDir();
        if (internal != null && !internal.exists()) internal.mkdirs();
        return internal;
    }

    private void openStorageRoot() {
        File root = getExternalRootCandidate();
        if (root != null) {
            rootStorageDir = root;
            usingFallback = false;
            openDirectory(root, true);
        } else {
            usingFallback = true;
            rootStorageDir = getAppStorageDir();
            if (rootStorageDir != null) openDirectory(rootStorageDir, true);
            else toast("Storage unavailable");
        }
    }

    private void openQuickChip(int idx) {
        if (idx == 0) { openStorageRoot(); return; }
        File base = getExternalRootCandidate();
        if (base == null) {
            File appDir = getAppStorageDir();
            if (appDir != null) openDirectory(appDir, true);
            return;
        }
        rootStorageDir = base;
        File target = null;
        if (idx == 1) target = firstListable(new File(base, "Download"), new File(base, "Downloads"));
        else if (idx == 2) target = firstListable(new File(base, "DCIM"), new File(base, "Pictures"));
        else if (idx == 3) target = firstListable(new File(base, "Documents"), getAppStorageDir());
        if (target != null) openDirectory(target, true);
        else { openDirectory(base, true); toast("Folder empty or unavailable"); }
    }

    private File firstListable(File... candidates) {
        for (File f : candidates) if (f != null && canList(f)) return f;
        return null;
    }

    private boolean canList(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        try { return dir.list() != null; } catch (Throwable t) { return false; }
    }

    private boolean canNavigateUp() {
        if (currentDir == null) return false;
        if (rootStorageDir != null && currentDir.equals(rootStorageDir)) return false;
        File parent = currentDir.getParentFile();
        return parent != null && canList(parent);
    }

    private void navigateUp() {
        if (!canNavigateUp()) return;
        File parent = currentDir.getParentFile();
        if (parent != null && canList(parent)) openDirectory(parent, true);
    }

    private void openDirectory(File dir, boolean clearFilter) {
        if (dir == null || !dir.isDirectory()) return;
        File[] children = null;
        try { children = dir.listFiles(); } catch (Throwable ignored) {}
        if (children == null) { toast("Cannot open folder"); return; }
        currentDir = dir;
        if (clearFilter && filterInput != null && filterInput.getText().length() > 0) filterInput.setText("");
        populateEntries(children);
        if (listView != null) listView.setSelection(0);
    }

    private void reloadCurrentDir(boolean resetScroll) {
        if (currentDir == null) return;
        File[] children = null;
        try { children = currentDir.listFiles(); } catch (Throwable ignored) {}
        if (children == null) { openStorageRoot(); return; }
        populateEntries(children);
        if (resetScroll && listView != null) listView.setSelection(0);
    }

    private void populateEntries(File[] children) {
        allEntries.clear();
        for (File f : children) if (f != null) allEntries.add(new FileEntry(f));
        Collections.sort(allEntries, (a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.nameLower.compareTo(b.nameLower);
        });

        int total = allEntries.size();
        countView.setText(total == 1 ? "1 item" : (total + " items"));
        crumbView.setText(buildHumanBreadcrumb(currentDir));
        updateChipsForDir(currentDir);
        upPill.setVisibility(canNavigateUp() ? View.VISIBLE : View.GONE);

        String q = (filterInput != null && filterInput.getText() != null)
                ? filterInput.getText().toString() : "";
        applyFilter(q);
    }

    private String buildHumanBreadcrumb(File dir) {
        if (dir == null) return "Home";
        String abs = dir.getAbsolutePath();
        String rootAbs = (rootStorageDir != null) ? rootStorageDir.getAbsolutePath() : "/storage/emulated/0";
        if (usingFallback) {
            if (abs.equals(rootAbs)) return "App Storage";
            if (abs.startsWith(rootAbs + "/")) {
                return "App Storage \u203A " + abs.substring(rootAbs.length() + 1).replace("/", " \u203A ");
            }
            return "App Storage";
        }
        String rel = null;
        if (abs.equals(rootAbs) || abs.equals("/sdcard")) return "Home";
        else if (abs.startsWith(rootAbs + "/")) rel = abs.substring(rootAbs.length() + 1);
        else if (abs.startsWith("/sdcard/")) rel = abs.substring(8);
        if (rel != null) {
            StringBuilder sb = new StringBuilder("Home");
            for (String s : rel.split("/")) {
                if (!s.isEmpty()) sb.append(" \u203A ").append(friendlyFolderName(s));
            }
            return sb.toString();
        }
        return dir.getName().isEmpty() ? "Home" : dir.getName();
    }

    private static String friendlyFolderName(String name) {
        if ("Download".equals(name)) return "Downloads";
        if ("DCIM".equals(name)) return "Photos";
        if ("Documents".equals(name)) return "Docs";
        return name;
    }

    private void updateChipsForDir(File dir) {
        activeChip = 0;
        if (dir != null && !usingFallback) {
            String abs = dir.getAbsolutePath();
            if (abs.contains("/Download")) activeChip = 1;
            else if (abs.contains("/DCIM") || abs.contains("/Pictures")) activeChip = 2;
            else if (abs.contains("/Documents")) activeChip = 3;
        }
        for (int i = 0; i < chipBtns.length; i++) {
            boolean sel = (i == activeChip);
            int fill = sel ? (isMono ? cAccent : cAccentTint) : cSurf1;
            int stroke = sel ? cAccent : cHairline;
            int fg = sel ? (isMono ? cAccentInk : cAccent) : cInk;
            chipBtns[i].setBackground(makePillBg(fill, cPressed, stroke, 18));
            chipBtns[i].setTextColor(fg);
        }
    }

    private void applyFilter(String raw) {
        String q = raw.trim().toLowerCase(Locale.ROOT);
        visibleEntries.clear();
        for (FileEntry e : allEntries) {
            if (q.isEmpty() || e.nameLower.contains(q)) visibleEntries.add(e);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (emptyView != null) {
            if (visibleEntries.isEmpty()) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText(q.isEmpty() ? "\uD83D\uDCC2 This folder is empty" : "No matching files");
            } else {
                emptyView.setVisibility(View.GONE);
            }
        }
    }

    private void onEntryClicked(FileEntry entry) {
        if (entry.isDir) openDirectory(entry.file, true);
        else previewFile(entry);
    }

    private void previewFile(FileEntry entry) {
        if (!entry.file.canRead()) { toast("Cannot open file"); return; }
        long len = entry.file.length();
        if (len > MAX_PREVIEW_BYTES) { showDetailsDialog(entry, "Preview is for text files up to 64 KB."); return; }
        ByteArrayOutputStream baos = new ByteArrayOutputStream((int) Math.min(Math.max(len, 256L), MAX_PREVIEW_BYTES));
        byte[] chunk = new byte[4096];
        int readTotal = 0;
        try (FileInputStream fis = new FileInputStream(entry.file)) {
            int n;
            while ((n = fis.read(chunk)) > 0) {
                readTotal += n;
                if (readTotal > MAX_PREVIEW_BYTES) {
                    showDetailsDialog(entry, "Preview is for text files up to 64 KB.");
                    return;
                }
                baos.write(chunk, 0, n);
            }
        } catch (Throwable t) { toast("Could not read file"); return; }

        byte[] buf = baos.toByteArray();
        int inspectLen = Math.min(buf.length, 1024);
        for (int i = 0; i < inspectLen; i++) {
            if (buf[i] == 0) { showDetailsDialog(entry, "Binary file (text preview unavailable)."); return; }
        }

        String text = (buf.length == 0) ? "(empty file)" : new String(buf, StandardCharsets.UTF_8);
        dismissDialog();
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(cSurf1);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(cInk);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(14), dp(12), dp(14), dp(12));
        sv.addView(tv);

        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle(entry.name + "  (" + formatSize(len) + ")")
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }

    private void showEntryMenu(FileEntry entry) {
        dismissDialog();
        String[] actions = { "Rename", "Delete", "Details" };
        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle(entry.name)
                .setItems(actions, (d, which) -> {
                    activeDialog = null;
                    if (which == 0) showRenameDialog(entry);
                    else if (which == 1) showDeleteDialog(entry);
                    else if (which == 2) showDetailsDialog(entry, null);
                })
                .show();
    }

    private void showRenameDialog(FileEntry entry) {
        dismissDialog();
        final EditText input = new EditText(this);
        input.setText(entry.name);
        input.setSelectAllOnFocus(true);
        input.setSingleLine(true);
        input.setTextColor(cInk);
        input.setHintTextColor(cSec);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));

        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Rename")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Rename", (d, w) -> {
                    String next = input.getText().toString().trim();
                    if (next.isEmpty() || next.contains("/") || ".".equals(next) || "..".equals(next)) {
                        toast("Invalid filename");
                        return;
                    }
                    File target = new File(entry.file.getParentFile(), next);
                    if (target.exists()) { toast("Already exists"); return; }
                    if (entry.file.renameTo(target)) { reloadCurrentDir(false); toast("Renamed to " + next); }
                    else toast("Rename failed");
                })
                .show();
    }

    private void showDeleteDialog(FileEntry entry) {
        dismissDialog();
        String msg = entry.isDir
                ? ("Delete folder \"" + entry.name + "\" and all contents?")
                : ("Delete \"" + entry.name + "\" (" + formatSize(entry.size) + ")?");
        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Delete")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    if (deleteRecursive(entry.file)) { reloadCurrentDir(false); toast("Deleted " + entry.name); }
                    else toast("Delete failed");
                })
                .show();
    }

    private void showDetailsDialog(FileEntry entry, String note) {
        dismissDialog();
        if (dateFmt == null) dateFmt = new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault());
        StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(entry.name).append('\n');
        sb.append("Location: ").append(buildHumanBreadcrumb(entry.file.getParentFile())).append('\n');
        sb.append("Type: ").append(entry.isDir ? "Folder" : "File").append('\n');
        if (!entry.isDir) {
            sb.append("Size: ").append(formatSize(entry.size)).append(" (").append(entry.size).append(" B)\n");
        }
        sb.append("Updated: ").append(dateFmt.format(new Date(entry.lastModified)));
        if (note != null) sb.append("\n\n").append(note);

        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextColor(cInk);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setPadding(dp(18), dp(14), dp(18), dp(14));

        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Details")
                .setView(tv)
                .setPositiveButton("OK", null)
                .show();
    }

    private void showCreateDialog() {
        if (currentDir == null) return;
        dismissDialog();
        String[] opts = { "\uD83D\uDCC1 New Folder", "\uD83D\uDCC4 New Note" };
        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Create")
                .setItems(opts, (d, which) -> {
                    activeDialog = null;
                    showCreateNameDialog(which == 0);
                })
                .show();
    }

    private void showCreateNameDialog(final boolean createDir) {
        dismissDialog();
        final EditText input = new EditText(this);
        input.setHint(createDir ? "Folder name" : "note.txt");
        input.setHintTextColor(cSec);
        input.setSingleLine(true);
        input.setTextColor(cInk);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));

        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle(createDir ? "New Folder" : "New Note")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || ".".equals(name) || "..".equals(name)) {
                        toast("Invalid name");
                        return;
                    }
                    File target = new File(currentDir, name);
                    if (target.exists()) { toast("Already exists"); return; }
                    boolean ok = false;
                    if (createDir) ok = target.mkdir();
                    else {
                        try (FileOutputStream fos = new FileOutputStream(target)) {
                            fos.write(("Carnot Files - " + name + "\n").getBytes(StandardCharsets.UTF_8));
                            ok = true;
                        } catch (IOException ignored) {}
                    }
                    if (ok) { reloadCurrentDir(false); toast("Created " + name); }
                    else toast("Cannot write here");
                })
                .show();
    }

    private static boolean deleteRecursive(File target) {
        if (target == null) return false;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File c : children) if (!deleteRecursive(c)) return false;
            }
        }
        return target.delete();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static int categoryFor(FileEntry e) {
        if (e.isDir) return 0;
        String n = e.nameLower;
        int dot = n.lastIndexOf('.');
        if (dot < 0 || dot == n.length() - 1) return 5;
        switch (n.substring(dot + 1)) {
            case "jpg": case "jpeg": case "png": case "webp":
            case "gif": case "heic": case "bmp": case "svg": return 1;
            case "mp3": case "wav": case "ogg": case "m4a":
            case "flac": case "aac": case "opus": return 2;
            case "mp4": case "mkv": case "webm": case "mov":
            case "avi": case "3gp": return 3;
            case "apk": case "zip": case "tar": case "gz":
            case "xz": case "7z": case "rar": return 4;
            default: return 5;
        }
    }

    private void attachHaptic(View v, final int feedback) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) view.performHapticFeedback(feedback);
            return false;
        });
    }

    private Drawable makeCard(int fill, int stroke, int radDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radDp));
        d.setStroke(1, stroke);
        return d;
    }

    private Drawable makePillBg(int fill, int pressed, int stroke, int radDp) {
        float r = dp(radDp);
        GradientDrawable norm = new GradientDrawable();
        norm.setColor(fill); norm.setCornerRadius(r); norm.setStroke(1, stroke);
        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed); prs.setCornerRadius(r); prs.setStroke(1, cSpecular);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            try { if (activeDialog.isShowing()) activeDialog.dismiss(); } catch (Throwable ignored) {}
            activeDialog = null;
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class FileAdapter extends BaseAdapter {
        private final String[] CAT_EMOJI = {
            "\uD83D\uDCC1", "\uD83D\uDDBC\uFE0F", "\uD83C\uDFB5",
            "\uD83C\uDFAC", "\uD83D\uDCE6", "\uD83D\uDCC4"
        };

        @Override public int getCount() { return visibleEntries.size(); }
        @Override public Object getItem(int pos) { return visibleEntries.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout outer;
            TextView badgeTv, nameTv, metaTv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                outer = (LinearLayout) convertView;
                TextView[] h = (TextView[]) convertView.getTag();
                badgeTv = h[0]; nameTv = h[1]; metaTv = h[2];
            } else {
                outer = new LinearLayout(CarnotFilesActivity.this);
                outer.setPadding(0, 0, 0, dp(6));

                LinearLayout row = new LinearLayout(CarnotFilesActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(makePillBg(cSurf2, cPressed, cHairline, 14));
                row.setPadding(dp(10), dp(9), dp(12), dp(9));

                badgeTv = new TextView(CarnotFilesActivity.this);
                badgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                badgeTv.setGravity(Gravity.CENTER);
                if (isMono) badgeTv.getPaint().setColorFilter(monoFilter);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(40), dp(40));
                blp.rightMargin = dp(12);
                row.addView(badgeTv, blp);

                nameTv = new TextView(CarnotFilesActivity.this);
                nameTv.setTextColor(cInk);
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                metaTv = new TextView(CarnotFilesActivity.this);
                metaTv.setTextColor(cSec);
                metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                metaTv.setFontFeatureSettings("tnum");
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mlp.leftMargin = dp(10);
                row.addView(metaTv, mlp);

                outer.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                outer.setTag(new TextView[] { badgeTv, nameTv, metaTv });
            }

            FileEntry e = visibleEntries.get(pos);
            int cat = categoryFor(e);
            badgeTv.setText(CAT_EMOJI[cat]);
            if (isMono) {
                badgeTv.setBackground(makeCard(cSurf1, cHairline, 12));
            } else {
                int[] tints = { cSkyTint, cAccentTint, cAmberTint, cRoseTint, cOkTint, cSurf1 };
                int[] strokes = { cSky, cAccent, cAmber, cRose, cOk, cHairline };
                badgeTv.setBackground(makeCard(tints[cat], strokes[cat], 12));
            }
            nameTv.setText(e.isDir ? friendlyFolderName(e.name) : e.name);
            metaTv.setText(e.isDir ? "\u203A" : formatSize(e.size));
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, e.isDir ? 18 : 12);
            return outer;
        }
    }
}
