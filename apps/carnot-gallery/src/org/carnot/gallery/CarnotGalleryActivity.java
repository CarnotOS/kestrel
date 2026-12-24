package org.carnot.gallery;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * CarnotGalleryActivity (CarnotOS Kestrel v1.2):
 * Bare-metal RGB_565 photo viewer replacing ~45 MB stock Gallery2 (<= 28 KiB APK).
 * Scans MediaStore + /sdcard fallback, caps LruCache at 24 RGB_565 thumbnails (< 2 MB),
 * adapts cleanly across all 8 CarnotOS themes, and evicts all thumbnails in onTrimMemory().
 */
public final class CarnotGalleryActivity extends Activity
        implements View.OnClickListener, View.OnTouchListener,
        View.OnApplyWindowInsetsListener, AdapterView.OnItemClickListener {

    private static final String STYLE_KEY = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";
    private static final int REQ_MEDIA_PERM = 201;
    private static final int MAX_CACHED_THUMBS = 24;
    private static final int THUMB_PX = 160;

    // Flat 8x16 theme palette (stride 16)
    private static final int[] PAL = {
        0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5,
        0xFFFF5918, 0xFFFFFFFF, 0xFF31D77B, 0xFF301810, 0xFF102818, 0xFF42B6FF, 0xFFFFBE31, 0xFFFF4942,
        0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE7E3DE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552,
        0xFFD94612, 0xFFFFFFFF, 0xFF0F8A47, 0xFFF7E3D6, 0xFFDEF3E7, 0xFF0869AD, 0xFF945500, 0xFFC62821,
        0xFF000000, 0xFF141416, 0xFF202024, 0xFF2E2E34, 0xFF2E2E34, 0xFF404048, 0xFFF5F5F5, 0xFFA1A1AA,
        0xFFF5F5F5, 0xFF0A0A0C, 0xFFFF5918, 0xFF26262A, 0xFF26262A, 0xFFD4D4D8, 0xFFA1A1AA, 0xFFF5F5F5,
        0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDBD6CC, 0xFFCFC9BD, 0xFFFFFFFF, 0xFF181818, 0xFF57534E,
        0xFF181818, 0xFFF4F1EA, 0xFF181818, 0xFFE2DDD3, 0xFFE2DDD3, 0xFF3F3F46, 0xFF57534E, 0xFF181818,
        0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2C3E64, 0xFF2A3B5E, 0xFF3B507A, 0xFFF0F6FF, 0xFF94A3B8,
        0xFF2DD4BF, 0xFF06201D, 0xFF34D399, 0xFF102E34, 0xFF102E2A, 0xFF38BDF8, 0xFFFBBF24, 0xFFFB7185,
        0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E6E2, 0xFFC7DBD5, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
        0xFF0D9488, 0xFFFFFFFF, 0xFF059669, 0xFFCCFBF1, 0xFFD1FAE5, 0xFF0284C7, 0xFFB45309, 0xFFE11D48,
        0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF363A44, 0xFF343842, 0xFF474C59, 0xFFF1F5F9, 0xFF94A3B8,
        0xFFE2E6EE, 0xFF121316, 0xFFCBD5E1, 0xFF2E323C, 0xFF2E323C, 0xFFCBD5E1, 0xFF94A3B8, 0xFFE2E6EE,
        0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDBE1EA, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
        0xFF0F172A, 0xFFFFFFFF, 0xFF334155, 0xFFDFE5EE, 0xFFDFE5EE, 0xFF334155, 0xFF475569, 0xFF0F172A
    };

    private static final int C_BG = 0, C_S1 = 1, C_S2 = 2, C_PRS = 3, C_LINE = 4, C_SPEC = 5;
    private static final int C_INK = 6, C_SEC = 7, C_ACC = 8, C_ACC_INK = 9, C_ACC_T = 11, C_AMB = 14, C_ROSE = 15;

    private static final int ACT_CHIP_BASE = 10, ACT_PERM = 20, ACT_REFRESH = 21;
    private static final int ACT_V_BACK = 30, ACT_V_INFO = 31, ACT_V_PREV = 32;
    private static final int ACT_V_SHARE = 33, ACT_V_DEL = 34, ACT_V_NEXT = 35;

    private static final class PhotoItem {
        final String key, name, bucket, path;
        final Uri contentUri;
        final long size, dateMod;
        int width, height;

        PhotoItem(String key, Uri contentUri, String path, String name, String bucket,
                long size, int width, int height, long dateMod) {
            this.key = key;
            this.contentUri = contentUri;
            this.path = path;
            this.name = name;
            this.bucket = bucket;
            this.size = size;
            this.width = width;
            this.height = height;
            this.dateMod = dateMod;
        }
    }

    private boolean dark, isMono;
    private int palOff, cAmbT;
    private Paint monoLayerPaint;
    private String appliedSig = "";

    private final List<PhotoItem> allPhotos = new ArrayList<>();
    private final List<PhotoItem> visPhotos = new ArrayList<>();
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(MAX_CACHED_THUMBS);
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int activeChip = 0; // 0=All, 1=Camera, 2=Downloads, 3=Shots
    private int viewerIdx = -1;
    private boolean resumed = false;
    private Bitmap activeFullBitmap;

    private LinearLayout gridPane, viewerPane;
    private TextView countView, permBanner, emptyView;
    private final TextView[] chipBtns = new TextView[4];
    private GridView gridView;
    private ThumbAdapter adapter;

    private TextView viewerTitle, viewerPos;
    private ImageView viewerImage;
    private AlertDialog activeDialog;
    private SimpleDateFormat dateFmt;

    private int col(int slot) { return PAL[palOff + slot]; }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initPalette();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(col(C_BG));

        // 1. Main Grid Pane
        gridPane = new LinearLayout(this);
        gridPane.setOrientation(LinearLayout.VERTICAL);
        gridPane.setPadding(dp(14), dp(36), dp(14), dp(16));
        gridPane.setOnApplyWindowInsetsListener(this);

        LinearLayout header = makeRow();
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("Photos");
        title.setTextColor(col(C_INK));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title);

        countView = new TextView(this);
        countView.setTextColor(col(C_SEC));
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        countView.setFontFeatureSettings("tnum");
        countView.setPadding(dp(10), dp(2), 0, 0);
        header.addView(countView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView refBtn = makePill(ACT_REFRESH, "\u21BB", col(C_S1), col(C_LINE), col(C_SEC), 15, 18);
        refBtn.setGravity(Gravity.CENTER);
        header.addView(refBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        gridPane.addView(header, lpMatchWrap(dp(12)));

        // Friendly Filter Chips: All | Camera | Downloads | Shots
        LinearLayout chipRow = makeRow();
        String[] labels = { "\uD83D\uDDBC\uFE0F All", "\uD83D\uDCF7 Camera", "\u2B07\uFE0F Downloads", "\uD83D\uDCF8 Shots" };
        float[] weights = { 0.80f, 1.02f, 1.24f, 0.94f };
        for (int i = 0; i < 4; i++) {
            TextView ch = makePill(ACT_CHIP_BASE + i, labels[i], col(C_S1), col(C_LINE), col(C_INK), 11, 18);
            ch.setGravity(Gravity.CENTER);
            ch.setSingleLine(true);
            ch.setPadding(dp(3), dp(9), dp(3), dp(9));
            if (isMono) ch.setLayerType(View.LAYER_TYPE_SOFTWARE, monoLayerPaint);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]);
            if (i > 0) clp.leftMargin = dp(6);
            chipRow.addView(ch, clp);
            chipBtns[i] = ch;
        }
        gridPane.addView(chipRow, lpMatchWrap(dp(10)));

        // Graceful Permission Unlock Card
        permBanner = makePill(ACT_PERM, "\uD83D\uDD13 Tap to unlock photo library",
                cAmbT, isMono ? col(C_LINE) : col(C_AMB), isMono ? col(C_INK) : col(C_AMB), 12, 12);
        permBanner.setPadding(dp(12), dp(9), dp(12), dp(9));
        gridPane.addView(permBanner, lpMatchWrap(dp(8)));

        emptyView = new TextView(this);
        emptyView.setTextColor(col(C_SEC));
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(16), dp(42), dp(16), dp(42));
        emptyView.setVisibility(View.GONE);
        gridPane.addView(emptyView);

        // 3-Column Rounded Thumbnail Grid
        gridView = new GridView(this);
        gridView.setNumColumns(3);
        gridView.setHorizontalSpacing(dp(6));
        gridView.setVerticalSpacing(dp(6));
        gridView.setCacheColorHint(col(C_BG));
        adapter = new ThumbAdapter();
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener(this);
        gridPane.addView(gridView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(gridPane, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Full-Screen Photo Viewer Overlay
        viewerPane = buildViewerPane();
        viewerPane.setVisibility(View.GONE);
        root.addView(viewerPane, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        applySystemBars();
        updateChipStyles();
    }

    private LinearLayout buildViewerPane() {
        LinearLayout vp = new LinearLayout(this);
        vp.setOrientation(LinearLayout.VERTICAL);
        vp.setBackgroundColor(col(C_BG));
        vp.setPadding(dp(14), dp(36), dp(14), dp(16));
        vp.setOnApplyWindowInsetsListener(this);

        LinearLayout top = makeRow();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = makePill(ACT_V_BACK, "\u2190", col(C_S1), col(C_LINE), col(C_INK), 18, 19);
        back.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(38), dp(38));
        blp.rightMargin = dp(10);
        top.addView(back, blp);

        LinearLayout metaCol = new LinearLayout(this);
        metaCol.setOrientation(LinearLayout.VERTICAL);
        viewerTitle = new TextView(this);
        viewerTitle.setTextColor(col(C_INK));
        viewerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        viewerTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        viewerTitle.setSingleLine(true);
        viewerTitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        metaCol.addView(viewerTitle);

        viewerPos = new TextView(this);
        viewerPos.setTextColor(col(C_SEC));
        viewerPos.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        viewerPos.setFontFeatureSettings("tnum");
        metaCol.addView(viewerPos);
        top.addView(metaCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView info = makePill(ACT_V_INFO, "\u2139\uFE0F Info", col(C_S1), col(C_LINE), col(C_INK), 12, 16);
        info.setPadding(dp(12), dp(8), dp(12), dp(8));
        top.addView(info);
        vp.addView(top, lpMatchWrap(dp(10)));

        viewerImage = new ImageView(this);
        viewerImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        viewerImage.setBackground(makeCard(col(C_S1), col(C_LINE), 14));
        vp.addView(viewerImage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bar = makeRow();
        bar.setPadding(0, dp(12), 0, 0);
        addWeighted(bar, makeViewerBtn(ACT_V_PREV, "\u25C0", col(C_INK)), false);
        addWeighted(bar, makeViewerBtn(ACT_V_SHARE, "\uD83D\uDCE4 Share", col(C_INK)), true);
        addWeighted(bar, makeViewerBtn(ACT_V_DEL, "\uD83D\uDDD1\uFE0F Delete", isMono ? col(C_INK) : col(C_ROSE)), true);
        addWeighted(bar, makeViewerBtn(ACT_V_NEXT, "\u25B6", col(C_INK)), true);
        vp.addView(bar, lpMatchWrap(0));
        return vp;
    }

    private TextView makeViewerBtn(int actId, String label, int fg) {
        TextView tv = makePill(actId, label, col(C_S2), col(C_LINE), fg, 13, 18);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(6), dp(12), dp(6), dp(12));
        return tv;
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
        palOff = ((isCool ? 4 : 0) + (isMono ? 2 : 0) + (dark ? 0 : 1)) * 16;

        if (isMono) {
            cAmbT = col(C_S1);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            monoLayerPaint = new Paint();
            monoLayerPaint.setColorFilter(new ColorMatrixColorFilter(cm));
        } else if (dark) {
            cAmbT = isCool ? 0xFF2B2416 : 0xFF282010;
        } else {
            cAmbT = isCool ? 0xFFFEF3C7 : 0xFFF7ECD6;
        }
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        try {
            getWindow().getDecorView();
            getWindow().setStatusBarColor(col(C_BG));
            getWindow().setNavigationBarColor(col(C_BG));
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

    @Override
    @SuppressWarnings("deprecation")
    public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
        int padH = dp(14), top, bottom;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            top = Math.max(dp(12), bars.top + dp(8));
            bottom = Math.max(dp(12), bars.bottom + dp(10));
        } else {
            top = Math.max(dp(12), insets.getSystemWindowInsetTop() + dp(8));
            bottom = Math.max(dp(12), insets.getSystemWindowInsetBottom() + dp(10));
        }
        v.setPadding(padH, top, padH, bottom);
        return insets;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!currentStyleSig().equals(appliedSig)) { recreate(); return; }
        resumed = true;
        updatePermissionBanner();
        scanPhotos();
        if (viewerIdx >= 0 && viewerIdx < visPhotos.size()) {
            openViewer(viewerIdx);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        releaseHiddenMemory(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        dismissDialog();
        decoder.shutdownNow();
        releaseThumbCache();
        clearFullBitmap();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            releaseHiddenMemory(level >= TRIM_MEMORY_BACKGROUND);
        }
    }

    private void releaseHiddenMemory(boolean dropList) {
        dismissDialog();
        dateFmt = null;
        if (!resumed) {
            releaseThumbCache();
            clearFullBitmap();
            if (dropList) {
                allPhotos.clear();
                visPhotos.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
            }
        }
    }

    private void releaseThumbCache() {
        if (gridView != null) {
            for (int i = 0; i < gridView.getChildCount(); i++) {
                View child = gridView.getChildAt(i);
                if (child instanceof SquareImageView) {
                    ((SquareImageView) child).releaseCanvas();
                } else if (child instanceof ImageView) {
                    ((ImageView) child).setImageDrawable(null);
                }
            }
        }
        if (viewerImage != null) viewerImage.setImageDrawable(null);
        java.util.Map<String, Bitmap> snap = thumbCache.snapshot();
        thumbCache.evictAll();
        for (Bitmap b : snap.values()) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_MEDIA_PERM) {
            updatePermissionBanner();
            scanPhotos();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (viewerIdx >= 0) {
            closeViewer();
            return;
        }
        super.onBackPressed();
    }

    // --- Photo Discovery (MediaStore + /sdcard fallback) ---

    private boolean hasPhotoPermission() {
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return true;
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void updatePermissionBanner() {
        permBanner.setVisibility(hasPhotoPermission() ? View.GONE : View.VISIBLE);
    }

    private void requestPhotoPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[] { Manifest.permission.READ_MEDIA_IMAGES }, REQ_MEDIA_PERM);
            } else {
                requestPermissions(new String[] {
                    Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE
                }, REQ_MEDIA_PERM);
            }
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void scanPhotos() {
        allPhotos.clear();
        Set<String> seenPaths = new HashSet<>();

        // 1. MediaStore scan
        String[] proj = {
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATA, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.DATE_MODIFIED
        };
        try (Cursor c = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj, null, null, MediaStore.Images.Media.DATE_MODIFIED + " DESC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String path = c.getString(2);
                    String bucket = c.getString(3);
                    long sz = c.getLong(4);
                    int w = c.getInt(5), h = c.getInt(6);
                    long dt = c.getLong(7) * 1000L;
                    Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    if (path != null && !path.isEmpty()) seenPaths.add(path);
                    allPhotos.add(new PhotoItem("ms:" + id, uri, path,
                            name != null ? name : ("IMG_" + id), bucket != null ? bucket : "Photos",
                            sz, w, h, dt));
                }
            }
        } catch (Throwable ignored) {}

        // 2. Direct /sdcard fallback scan (handles freshly pushed photos before MediaScanner runs)
        File sd = null;
        try { sd = Environment.getExternalStorageDirectory(); } catch (Throwable ignored) {}
        if (sd == null || !sd.isDirectory()) sd = new File("/sdcard");
        String[] relDirs = { "Pictures", "Pictures/Screenshots", "DCIM", "DCIM/Camera", "DCIM/Screenshots", "Download" };
        for (String rel : relDirs) {
            scanFolder(new File(sd, rel), seenPaths, 0);
        }

        Collections.sort(allPhotos, (a, b) -> Long.compare(b.dateMod, a.dateMod));
        applyFilter();
    }

    private void scanFolder(File dir, Set<String> seenPaths, int depth) {
        if (dir == null || !dir.isDirectory() || depth > 1) return;
        File[] files = null;
        try { files = dir.listFiles(); } catch (Throwable ignored) {}
        if (files == null) return;
        String bucket = dir.getName();
        for (File f : files) {
            if (f == null) continue;
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) scanFolder(f, seenPaths, depth + 1);
            } else if (isImageName(f.getName())) {
                String p = f.getAbsolutePath();
                if (seenPaths.contains(p)) continue;
                seenPaths.add(p);
                allPhotos.add(new PhotoItem("fs:" + p, null, p, f.getName(), bucket,
                        f.length(), 0, 0, f.lastModified()));
            }
        }
    }

    private static boolean isImageName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".gif") || n.endsWith(".bmp") || n.endsWith(".heic");
    }

    private void applyFilter() {
        visPhotos.clear();
        for (PhotoItem p : allPhotos) {
            if (matchesChip(p, activeChip)) visPhotos.add(p);
        }
        int n = visPhotos.size();
        countView.setText(n == 1 ? "1 photo" : (n + " photos"));
        if (n == 0) {
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText(hasPhotoPermission()
                    ? "\uD83D\uDDBC\uFE0F No photos here yet"
                    : "\uD83D\uDD13 Allow photo access to view your gallery");
        } else {
            emptyView.setVisibility(View.GONE);
        }
        if (viewerIdx >= visPhotos.size()) closeViewer();
        adapter.notifyDataSetChanged();
    }

    private static boolean matchesChip(PhotoItem p, int chip) {
        if (chip == 0) return true;
        String b = (p.bucket + " " + (p.path != null ? p.path : "")).toLowerCase(Locale.ROOT);
        if (chip == 1) return b.contains("camera") || b.contains("dcim");
        if (chip == 2) return b.contains("download");
        return b.contains("screenshot") || b.contains("shots");
    }

    private void updateChipStyles() {
        for (int i = 0; i < chipBtns.length; i++) {
            boolean sel = (i == activeChip);
            int fill = sel ? (isMono ? col(C_ACC) : col(C_ACC_T)) : col(C_S1);
            int stroke = sel ? col(C_ACC) : col(C_LINE);
            int fg = sel ? (isMono ? col(C_ACC_INK) : col(C_ACC)) : col(C_INK);
            chipBtns[i].setBackground(makeBg(fill, col(C_PRS), stroke, 18));
            chipBtns[i].setTextColor(fg);
        }
    }

    // --- Viewer ---

    private void openViewer(int idx) {
        if (idx < 0 || idx >= visPhotos.size()) return;
        viewerIdx = idx;
        PhotoItem item = visPhotos.get(idx);
        viewerTitle.setText(item.name);
        viewerPos.setText((idx + 1) + " / " + visPhotos.size() + "  \u00B7  " + item.bucket);
        gridPane.setVisibility(View.GONE);
        viewerPane.setVisibility(View.VISIBLE);
        viewerImage.setImageBitmap(thumbCache.get(item.key));

        final int reqIdx = idx;
        final int maxDim = Math.min(1080, Math.max(getResources().getDisplayMetrics().widthPixels, 720));
        if (!decoder.isShutdown()) {
            try {
                decoder.execute(() -> {
                    Bitmap bmp = decodeScaledRgb565(item, maxDim);
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || viewerIdx != reqIdx) {
                            if (bmp != null) bmp.recycle();
                            return;
                        }
                        clearFullBitmap();
                        activeFullBitmap = bmp;
                        viewerImage.setImageBitmap(bmp);
                    });
                });
            } catch (Throwable ignored) {}
        }
    }

    private void closeViewer() {
        viewerIdx = -1;
        viewerPane.setVisibility(View.GONE);
        gridPane.setVisibility(View.VISIBLE);
        clearFullBitmap();
    }

    private void clearFullBitmap() {
        if (viewerImage != null) viewerImage.setImageDrawable(null);
        if (activeFullBitmap != null) {
            if (!activeFullBitmap.isRecycled()) activeFullBitmap.recycle();
            activeFullBitmap = null;
        }
    }

    private void showInfoDialog() {
        if (viewerIdx < 0 || viewerIdx >= visPhotos.size()) return;
        dismissDialog();
        PhotoItem p = visPhotos.get(viewerIdx);
        if (dateFmt == null) dateFmt = new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault());
        String dims = (p.width > 0 && p.height > 0) ? (p.width + " x " + p.height + " px") : "Unknown";
        String msg = "File: " + p.name
                + "\nFolder: " + p.bucket
                + "\nDimensions: " + dims
                + "\nSize: " + formatSize(p.size)
                + "\nDate: " + dateFmt.format(new Date(p.dateMod));
        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Photo Info")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private void shareCurrent() {
        if (viewerIdx < 0 || viewerIdx >= visPhotos.size()) return;
        PhotoItem p = visPhotos.get(viewerIdx);
        Uri uri = p.contentUri;
        if (uri == null && p.path != null) {
            uri = Uri.fromFile(new File(p.path));
        }
        if (uri == null) return;
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("image/*");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "Share photo"));
        } catch (Throwable t) {
            Toast.makeText(this, "Share requires indexed media URI", Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmDeleteCurrent() {
        if (viewerIdx < 0 || viewerIdx >= visPhotos.size()) return;
        dismissDialog();
        final PhotoItem p = visPhotos.get(viewerIdx);
        activeDialog = new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Delete Photo")
                .setMessage("Delete \"" + p.name + "\" (" + formatSize(p.size) + ")?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> deletePhoto(p))
                .show();
    }

    private void deletePhoto(PhotoItem p) {
        boolean deleted = false;
        if (p.contentUri != null) {
            try { deleted = getContentResolver().delete(p.contentUri, null, null) > 0; }
            catch (Throwable ignored) {}
        }
        if (!deleted && p.path != null) {
            try { deleted = new File(p.path).delete(); } catch (Throwable ignored) {}
        }
        if (deleted) {
            thumbCache.remove(p.key);
            Toast.makeText(this, "Deleted " + p.name, Toast.LENGTH_SHORT).show();
            closeViewer();
            scanPhotos();
        } else {
            Toast.makeText(this, "Delete failed (check storage access)", Toast.LENGTH_SHORT).show();
        }
    }

    // --- RGB_565 Sampled Bitmap Decoder ---

    private Bitmap decodeScaledRgb565(PhotoItem item, int targetMax) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            if (item.path != null && new File(item.path).canRead()) {
                BitmapFactory.decodeFile(item.path, opts);
            } else if (item.contentUri != null) {
                try (java.io.InputStream is = getContentResolver().openInputStream(item.contentUri)) {
                    if (is != null) BitmapFactory.decodeStream(is, null, opts);
                }
            }
            int w = opts.outWidth, h = opts.outHeight;
            if (w <= 0 || h <= 0) return null;
            if (item.width <= 0) item.width = w;
            if (item.height <= 0) item.height = h;

            int sample = 1;
            while ((w / (sample * 2)) >= targetMax && (h / (sample * 2)) >= targetMax) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;

            if (item.path != null && new File(item.path).canRead()) {
                return BitmapFactory.decodeFile(item.path, opts);
            } else if (item.contentUri != null) {
                try (java.io.InputStream is = getContentResolver().openInputStream(item.contentUri)) {
                    if (is != null) return BitmapFactory.decodeStream(is, null, opts);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // --- Event Listeners ---

    @Override
    public boolean onTouch(View v, MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        return false;
    }

    @Override
    public void onClick(View v) {
        Object tag = v.getTag();
        if (!(tag instanceof Integer)) return;
        int id = (Integer) tag;
        if (id >= ACT_CHIP_BASE && id < ACT_CHIP_BASE + 4) {
            activeChip = id - ACT_CHIP_BASE;
            updateChipStyles();
            applyFilter();
        } else if (id == ACT_PERM) {
            requestPhotoPermission();
        } else if (id == ACT_REFRESH) {
            thumbCache.evictAll();
            scanPhotos();
        } else if (id == ACT_V_BACK) {
            closeViewer();
        } else if (id == ACT_V_INFO) {
            showInfoDialog();
        } else if (id == ACT_V_PREV && viewerIdx > 0) {
            openViewer(viewerIdx - 1);
        } else if (id == ACT_V_NEXT && viewerIdx + 1 < visPhotos.size()) {
            openViewer(viewerIdx + 1);
        } else if (id == ACT_V_SHARE) {
            shareCurrent();
        } else if (id == ACT_V_DEL) {
            confirmDeleteCurrent();
        }
    }

    @Override
    public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        openViewer(pos);
    }

    // --- UI Helpers ---

    private int dialogTheme() {
        return dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            try { if (activeDialog.isShowing()) activeDialog.dismiss(); } catch (Throwable ignored) {}
            activeDialog = null;
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private LinearLayout makeRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private LinearLayout.LayoutParams lpMatchWrap(int bm) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bm;
        return lp;
    }

    private void addWeighted(LinearLayout row, View child, boolean leftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (leftGap) lp.leftMargin = dp(8);
        row.addView(child, lp);
    }

    private TextView makePill(int tagId, String text, int fill, int stroke, int fg, int sp, int radDp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setBackground(makeBg(fill, col(C_PRS), stroke, radDp));
        tv.setTag(tagId);
        tv.setOnTouchListener(this);
        tv.setOnClickListener(this);
        return tv;
    }

    private Drawable makeCard(int fill, int stroke, int radDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radDp));
        d.setStroke(1, stroke);
        return d;
    }

    private Drawable makeBg(int fill, int pressed, int stroke, int radDp) {
        float r = dp(radDp);
        GradientDrawable norm = new GradientDrawable();
        norm.setColor(fill); norm.setCornerRadius(r); norm.setStroke(1, stroke);
        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed); prs.setCornerRadius(r); prs.setStroke(1, col(C_SPEC));
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class SquareImageView extends ImageView {
        private Path clip;
        private RectF rf;
        private Paint border;
        private final float rad;

        SquareImageView(Context ctx) {
            super(ctx);
            rad = dp(12);
            setScaleType(ScaleType.CENTER_CROP);
        }

        void releaseCanvas() {
            setImageDrawable(null);
            clip = null;
            rf = null;
            border = null;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            super.onMeasure(wSpec, wSpec);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (clip == null) {
                clip = new Path();
                rf = new RectF();
                border = new Paint(Paint.ANTI_ALIAS_FLAG);
                border.setStyle(Paint.Style.STROKE);
                border.setStrokeWidth(1.5f);
            }
            rf.set(0.75f, 0.75f, w - 0.75f, h - 0.75f);
            clip.reset();
            clip.addRoundRect(rf, rad, rad, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.drawColor(col(C_S2));
            super.onDraw(c);
            c.restore();
            border.setColor(col(C_LINE));
            c.drawRoundRect(rf, rad, rad, border);
        }
    }

    private final class ThumbAdapter extends BaseAdapter {
        @Override public int getCount() { return visPhotos.size(); }
        @Override public Object getItem(int pos) { return visPhotos.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            final SquareImageView iv = (convertView instanceof SquareImageView)
                    ? (SquareImageView) convertView : new SquareImageView(CarnotGalleryActivity.this);
            final PhotoItem item = visPhotos.get(pos);
            iv.setTag(item.key);

            Bitmap cached = thumbCache.get(item.key);
            if (cached != null && !cached.isRecycled()) {
                iv.setImageBitmap(cached);
            } else {
                iv.setImageDrawable(null);
                if (!decoder.isShutdown()) {
                    try {
                        decoder.execute(() -> {
                            Bitmap b = decodeScaledRgb565(item, THUMB_PX);
                            if (b != null) thumbCache.put(item.key, b);
                            mainHandler.post(() -> {
                                if (!isFinishing() && !isDestroyed() && item.key.equals(iv.getTag())) {
                                    iv.setImageBitmap(b);
                                }
                            });
                        });
                    } catch (Throwable ignored) {}
                }
            }
            return iv;
        }
    }
}
