package org.carnot.files;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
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
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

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
 * CarnotFilesActivity (CarnotOS Kestrel):
 * Bare-metal OLED file manager replacing heavy DocumentsUI / Google Files.
 * Zero AndroidX, zero Compose, zero cached bitmaps, RGB_565 CPU rendering.
 */
public final class CarnotFilesActivity extends Activity {

    private static final int REQ_STORAGE_PERM = 101;
    private static final int MAX_PREVIEW_BYTES = 65536;

    private static final int BG_SURFACE = Color.rgb(18, 22, 26);
    private static final int BG_BTN = Color.rgb(26, 31, 37);
    private static final int BG_MINT_DARK = Color.rgb(16, 38, 30);
    private static final int BG_AMBER_DARK = Color.rgb(44, 30, 14);
    private static final int TXT_PRIMARY = Color.rgb(238, 242, 246);
    private static final int TXT_MUTED = Color.rgb(142, 154, 166);
    private static final int TXT_MINT = Color.rgb(120, 224, 172);
    private static final int TXT_AMBER = Color.rgb(245, 198, 110);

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

    private File currentDir;
    private boolean resumed = false;
    private boolean usingFallback = false;

    private TextView countView;
    private TextView pathView;
    private TextView permBanner;
    private TextView upBtn;
    private TextView emptyView;
    private EditText filterInput;
    private ListView listView;
    private FileAdapter adapter;
    private AlertDialog activeDialog;
    private SimpleDateFormat dateFmt;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        try {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        } catch (Throwable ignored) {}

        final int padH = dp(14);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = dp(36);
            int bottom = dp(16);
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                top = Math.max(dp(10), bars.top + dp(8));
                bottom = Math.max(dp(10), bars.bottom + dp(8));
            } else {
                top = Math.max(dp(10), insets.getSystemWindowInsetTop() + dp(8));
                bottom = Math.max(dp(10), insets.getSystemWindowInsetBottom() + dp(8));
            }
            v.setPadding(padH, top, padH, bottom);
            return insets;
        });

        // 1. Header bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Carnot Files");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        countView = new TextView(this);
        countView.setTextColor(TXT_MINT);
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        countView.setTypeface(Typeface.MONOSPACE);
        header.addView(countView);

        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(8);
        root.addView(header, headerLp);

        // 2. Current path bar
        pathView = new TextView(this);
        pathView.setTextColor(TXT_MINT);
        pathView.setBackgroundColor(BG_SURFACE);
        pathView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        pathView.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams pathLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pathLp.bottomMargin = dp(8);
        root.addView(pathView, pathLp);

        // 3. Permission banner (hidden automatically once full storage access is granted)
        permBanner = new TextView(this);
        permBanner.setText("Limited storage access  |  Tap to grant All Files Access");
        permBanner.setTextColor(TXT_AMBER);
        permBanner.setBackgroundColor(BG_AMBER_DARK);
        permBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        permBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
        permBanner.setOnClickListener(v -> requestStorageAccess());
        LinearLayout.LayoutParams permLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        permLp.bottomMargin = dp(8);
        root.addView(permBanner, permLp);

        // 4. Action / navigation buttons
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        upBtn = makeBarButton(".. Up", BG_BTN, TXT_PRIMARY, v -> navigateUp());
        TextView sdBtn = makeBarButton("/sdcard", BG_MINT_DARK, TXT_MINT, v -> openStorageRoot());
        TextView appBtn = makeBarButton("App Dir", BG_BTN, TXT_PRIMARY, v -> openAppStorage());
        TextView newBtn = makeBarButton("+ New", BG_BTN, TXT_MINT, v -> showCreateDialog());

        addRowChild(actions, upBtn, false);
        addRowChild(actions, sdBtn, true);
        addRowChild(actions, appBtn, true);
        addRowChild(actions, newBtn, true);

        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.bottomMargin = dp(8);
        root.addView(actions, actLp);

        // 5. Instant search filter
        filterInput = new EditText(this);
        filterInput.setHint("Filter folder...");
        filterInput.setHintTextColor(Color.rgb(100, 110, 120));
        filterInput.setTextColor(Color.WHITE);
        filterInput.setBackgroundColor(BG_SURFACE);
        filterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        filterInput.setSingleLine(true);
        filterInput.setPadding(dp(10), dp(9), dp(10), dp(9));
        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        filterLp.bottomMargin = dp(8);
        root.addView(filterInput, filterLp);

        // 6. Empty / status state
        emptyView = new TextView(this);
        emptyView.setTextColor(TXT_MUTED);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(16), dp(28), dp(16), dp(28));
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        // 7. Flat zero-bitmap file list
        listView = new ListView(this);
        listView.setDividerHeight(1);
        listView.setCacheColorHint(Color.BLACK);
        adapter = new FileAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleEntries.size()) {
                onEntryClicked(visibleEntries.get(pos));
            }
        });
        listView.setOnItemLongClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleEntries.size()) {
                showEntryMenu(visibleEntries.get(pos));
                return true;
            }
            return false;
        });
        root.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        openStorageRoot();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        updatePermissionBanner();
        if (usingFallback && hasFullStorageAccess()) {
            openStorageRoot();
        } else if (currentDir != null) {
            reloadCurrentDir(false);
        } else {
            openStorageRoot();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        dismissDialog();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            dismissDialog();
            dateFmt = null;
            if (!resumed && !visibleEntries.isEmpty()) {
                visibleEntries.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
            }
        }
        if (level >= TRIM_MEMORY_BACKGROUND && !resumed) {
            allEntries.clear();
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
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void updatePermissionBanner() {
        if (permBanner != null) {
            permBanner.setVisibility(hasFullStorageAccess() ? View.GONE : View.VISIBLE);
        }
    }

    private void requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            } catch (Throwable ignored) {}
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                return;
            } catch (Throwable ignored) {}
        }
        try {
            requestPermissions(new String[] {
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE_PERM);
        } catch (Throwable t) {
            toast("Grant storage permission in Settings");
        }
    }

    private File getExternalRootCandidate() {
        File ext = null;
        try {
            ext = Environment.getExternalStorageDirectory();
        } catch (Throwable ignored) {}
        if (ext != null && canList(ext)) return ext;
        File sd = new File("/sdcard");
        if (canList(sd)) return sd;
        return null;
    }

    private File getAppStorageDir() {
        File extApp = null;
        try {
            extApp = getExternalFilesDir(null);
        } catch (Throwable ignored) {}
        if (extApp != null && (extApp.exists() || extApp.mkdirs()) && canList(extApp)) {
            return extApp;
        }
        File internal = getFilesDir();
        if (internal != null && !internal.exists()) {
            internal.mkdirs();
        }
        return internal;
    }

    private void openStorageRoot() {
        File root = getExternalRootCandidate();
        if (root != null) {
            usingFallback = false;
            openDirectory(root, true);
        } else {
            usingFallback = true;
            File appDir = getAppStorageDir();
            if (appDir != null) {
                openDirectory(appDir, true);
                toast("/sdcard restricted; showing app storage");
            } else {
                toast("Storage unavailable");
            }
        }
    }

    private void openAppStorage() {
        File appDir = getAppStorageDir();
        if (appDir != null) {
            usingFallback = false;
            openDirectory(appDir, true);
        } else {
            toast("App storage unavailable");
        }
    }

    private boolean canList(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        try {
            return dir.list() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean canNavigateUp() {
        if (currentDir == null) return false;
        File parent = currentDir.getParentFile();
        return parent != null && canList(parent);
    }

    private void navigateUp() {
        if (currentDir == null) return;
        File parent = currentDir.getParentFile();
        if (parent != null && canList(parent)) {
            openDirectory(parent, true);
        } else {
            toast("At top accessible folder");
        }
    }

    private void openDirectory(File dir, boolean clearFilter) {
        if (dir == null || !dir.isDirectory()) {
            toast("Not a folder");
            return;
        }
        File[] children;
        try {
            children = dir.listFiles();
        } catch (Throwable t) {
            children = null;
        }
        if (children == null) {
            toast("Cannot open folder (permission denied)");
            return;
        }
        currentDir = dir;
        if (clearFilter && filterInput != null && filterInput.getText().length() > 0) {
            filterInput.setText("");
        }
        populateEntries(children);
        if (listView != null) listView.setSelection(0);
    }

    private void reloadCurrentDir(boolean resetScroll) {
        if (currentDir == null) return;
        File[] children = null;
        try {
            children = currentDir.listFiles();
        } catch (Throwable ignored) {}
        if (children == null) {
            openStorageRoot();
            return;
        }
        populateEntries(children);
        if (resetScroll && listView != null) listView.setSelection(0);
    }

    private void populateEntries(File[] children) {
        allEntries.clear();
        int dirs = 0, files = 0;
        for (File f : children) {
            if (f == null) continue;
            FileEntry entry = new FileEntry(f);
            allEntries.add(entry);
            if (entry.isDir) dirs++; else files++;
        }
        Collections.sort(allEntries, (a, b) -> {
            if (a.isDir != b.isDir) return a.isDir ? -1 : 1;
            return a.nameLower.compareTo(b.nameLower);
        });
        if (pathView != null && currentDir != null) {
            pathView.setText(currentDir.getAbsolutePath());
        }
        if (countView != null) {
            countView.setText(dirs + "d  " + files + "f");
        }
        if (upBtn != null) {
            boolean up = canNavigateUp();
            upBtn.setTextColor(up ? TXT_PRIMARY : Color.rgb(80, 88, 96));
        }
        String q = (filterInput != null && filterInput.getText() != null)
                ? filterInput.getText().toString() : "";
        applyFilter(q);
    }

    private void applyFilter(String raw) {
        String q = raw.trim().toLowerCase(Locale.ROOT);
        visibleEntries.clear();
        for (FileEntry e : allEntries) {
            if (q.isEmpty() || e.nameLower.contains(q)) {
                visibleEntries.add(e);
            }
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (emptyView != null) {
            if (visibleEntries.isEmpty()) {
                emptyView.setVisibility(View.VISIBLE);
                emptyView.setText(q.isEmpty() ? "Empty folder" : "No matching files");
            } else {
                emptyView.setVisibility(View.GONE);
            }
        }
    }

    private void onEntryClicked(FileEntry entry) {
        if (entry.isDir) {
            openDirectory(entry.file, true);
        } else {
            previewFile(entry);
        }
    }

    private void previewFile(FileEntry entry) {
        if (!entry.file.canRead()) {
            toast("Cannot read file (permission denied)");
            return;
        }
        long len = entry.file.length();
        if (len > MAX_PREVIEW_BYTES) {
            showDetailsDialog(entry, "Preview limited to text files <= 64 KB.");
            return;
        }
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream(
                (int) Math.min(Math.max(len, 256L), MAX_PREVIEW_BYTES));
        byte[] chunk = new byte[4096];
        int readTotal = 0;
        try (FileInputStream fis = new FileInputStream(entry.file)) {
            int n;
            while ((n = fis.read(chunk)) > 0) {
                readTotal += n;
                if (readTotal > MAX_PREVIEW_BYTES) {
                    showDetailsDialog(entry, "Preview limited to text files <= 64 KB.");
                    return;
                }
                baos.write(chunk, 0, n);
            }
        } catch (Throwable t) {
            toast("Read failed: " + t.getMessage());
            return;
        }

        byte[] buf = baos.toByteArray();
        int inspectLen = Math.min(buf.length, 1024);
        for (int i = 0; i < inspectLen; i++) {
            if (buf[i] == 0) {
                showDetailsDialog(entry, "Binary file detected (text preview disabled).");
                return;
            }
        }

        String text = (buf.length == 0)
                ? "(empty file)"
                : new String(buf, StandardCharsets.UTF_8);

        dismissDialog();
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.rgb(12, 15, 18));
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(14), dp(12), dp(14), dp(12));
        sv.addView(tv);

        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(entry.name + "  (" + formatSize(len) + ")")
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }

    private void showEntryMenu(FileEntry entry) {
        dismissDialog();
        String[] actions = new String[] { "Rename", "Delete", "Details" };
        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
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
        input.setTextColor(Color.WHITE);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));

        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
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
                    if (target.exists()) {
                        toast("Target already exists");
                        return;
                    }
                    if (entry.file.renameTo(target)) {
                        reloadCurrentDir(false);
                        toast("Renamed to " + next);
                    } else {
                        toast("Rename failed (check permissions)");
                    }
                })
                .show();
    }

    private void showDeleteDialog(FileEntry entry) {
        dismissDialog();
        String msg = entry.isDir
                ? ("Delete folder \"" + entry.name + "\" and all contents?")
                : ("Delete file \"" + entry.name + "\" (" + formatSize(entry.size) + ")?");
        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Delete")
                .setMessage(msg)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    if (deleteRecursive(entry.file)) {
                        reloadCurrentDir(false);
                        toast("Deleted " + entry.name);
                    } else {
                        toast("Delete failed (check permissions)");
                    }
                })
                .show();
    }

    private void showDetailsDialog(FileEntry entry, String note) {
        dismissDialog();
        if (dateFmt == null) {
            dateFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        }
        String perms = (entry.file.canRead() ? "r" : "-")
                + (entry.file.canWrite() ? "w" : "-")
                + (entry.file.canExecute() ? "x" : "-");
        StringBuilder sb = new StringBuilder();
        sb.append("Name: ").append(entry.name).append('\n');
        sb.append("Path: ").append(entry.file.getAbsolutePath()).append('\n');
        sb.append("Type: ").append(entry.isDir ? "Directory" : "File").append('\n');
        if (!entry.isDir) {
            sb.append("Size: ").append(formatSize(entry.size))
              .append(" (").append(entry.size).append(" B)\n");
        }
        sb.append("Modified: ").append(dateFmt.format(new Date(entry.lastModified))).append('\n');
        sb.append("Access: ").append(perms);
        if (note != null) {
            sb.append("\n\n").append(note);
        }

        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextColor(TXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(18), dp(14), dp(18), dp(14));

        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Details")
                .setView(tv)
                .setPositiveButton("OK", null)
                .show();
    }

    private void showCreateDialog() {
        if (currentDir == null) return;
        dismissDialog();
        String[] opts = new String[] { "New Folder", "New Text File" };
        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Create in " + currentDir.getName())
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
        input.setHintTextColor(TXT_MUTED);
        input.setSingleLine(true);
        input.setTextColor(Color.WHITE);
        input.setPadding(dp(16), dp(12), dp(16), dp(12));

        activeDialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(createDir ? "New Folder" : "New Text File")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || ".".equals(name) || "..".equals(name)) {
                        toast("Invalid name");
                        return;
                    }
                    File target = new File(currentDir, name);
                    if (target.exists()) {
                        toast("Already exists");
                        return;
                    }
                    boolean ok = false;
                    if (createDir) {
                        ok = target.mkdir();
                    } else {
                        try (FileOutputStream fos = new FileOutputStream(target)) {
                            fos.write(("Carnot Files - " + name + "\n").getBytes(StandardCharsets.UTF_8));
                            ok = true;
                        } catch (IOException ignored) {}
                    }
                    if (ok) {
                        reloadCurrentDir(false);
                        toast("Created " + name);
                    } else {
                        toast("Create failed (read-only folder)");
                    }
                })
                .show();
    }

    private static boolean deleteRecursive(File target) {
        if (target == null) return false;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!deleteRecursive(c)) return false;
                }
            }
        }
        return target.delete();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private TextView makeBarButton(String label, int bg, int fg, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setBackgroundColor(bg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(4), dp(10), dp(4), dp(10));
        tv.setOnClickListener(l);
        return tv;
    }

    private void addRowChild(LinearLayout row, View child, boolean marginLeft) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (marginLeft) lp.leftMargin = dp(6);
        row.addView(child, lp);
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) activeDialog.dismiss();
            } catch (Throwable ignored) {}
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
        @Override public int getCount() { return visibleEntries.size(); }
        @Override public Object getItem(int pos) { return visibleEntries.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView nameTv;
            TextView metaTv;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() == 2) {
                row = (LinearLayout) convertView;
                nameTv = (TextView) row.getChildAt(0);
                metaTv = (TextView) row.getChildAt(1);
            } else {
                row = new LinearLayout(CarnotFilesActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(6), dp(12), dp(6), dp(12));

                nameTv = new TextView(CarnotFilesActivity.this);
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(nameTv, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                metaTv = new TextView(CarnotFilesActivity.this);
                metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                metaTv.setTypeface(Typeface.MONOSPACE);
                metaTv.setTextColor(TXT_MUTED);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                mlp.leftMargin = dp(10);
                row.addView(metaTv, mlp);
            }

            FileEntry e = visibleEntries.get(pos);
            if (e.isDir) {
                nameTv.setText(e.name + "/");
                nameTv.setTextColor(TXT_MINT);
                metaTv.setText("DIR");
            } else {
                nameTv.setText(e.name);
                nameTv.setTextColor(TXT_PRIMARY);
                metaTv.setText(formatSize(e.size));
            }
            return row;
        }
    }
}
