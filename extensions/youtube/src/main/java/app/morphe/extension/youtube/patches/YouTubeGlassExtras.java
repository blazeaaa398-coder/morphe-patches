/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-patches
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.youtube.patches;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.glass.GlassCapsuleDrawable;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.NavigationBar;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * BOS extras next to the glass navigation bar, both off by default:
 * <ul>
 * <li>Header fade away: an Apple-style scroll edge under the top header.
 * The header itself is left stock (logo, search and buttons untouched);
 * a non-touchable gradient strip below it dissolves the scrolling content
 * into the header color instead of a sharp edge. Turning the switch off
 * and restarting restores the stock header exactly.</li>
 * <li>Diagnostic dump: a plain text file in Downloads with the layout of
 * the bottom bar and the header (view classes, ids, bounds, alphas,
 * paddings, backgrounds), the glass and Telegram-style state, the theme
 * and the app version. No video titles, history, account or any other
 * personal content is read or written: text of views is never touched.
 * At most five dump files are kept.</li>
 * </ul>
 * Local only: no network, no identifiers, no permissions. The dump uses
 * MediaStore Downloads on Android 10 and later, which needs no permission
 * for files the app itself creates.
 */
@SuppressWarnings("unused")
public final class YouTubeGlassExtras {

    private static final boolean HEADER_FADE = Settings.HEADER_FADE.get();
    private static final boolean DUMP = Settings.GLASS_BAR_DUMP.get();

    /** Height of the fade strip below the header. */
    private static final int FADE_HEIGHT = Dim.dp48;
    /** The header is a browse header only while its top is near the top of the window. */
    private static final int MAX_HEADER_TOP = Dim.dp(160);
    /** Chips or another sticky header may sit below the toolbar; the fade starts under it. */
    private static final int MAX_STICKY_OFFSET = Dim.dp(140);

    private static final int STICKY_HEADER = ResourceUtils.getIdentifier(
            ResourceType.ID, "sticky_header_container");

    private static WeakReference<View> containerRef = new WeakReference<>(null);
    private static WeakReference<FadeView> fadeRef = new WeakReference<>(null);
    private static WeakReference<View> fadeRootRef = new WeakReference<>(null);

    private static long lastDumpAt;
    private static final long DUMP_THROTTLE_MILLISECONDS = 30_000;
    private static final int MAX_DUMP_FILES = 5;

    /**
     * Called from the bottom bar container hook, with or without the glass
     * navigation bar. Idempotent; both features check their own switch.
     */
    static void apply(View bottomBarContainer) {
        if (!HEADER_FADE && !DUMP) return;
        containerRef = new WeakReference<>(bottomBarContainer);
        if (HEADER_FADE) {
            installHeaderFade(bottomBarContainer);
        }
        if (DUMP) {
            scheduleDump("apply");
        }
    }

    static void onTabChanged() {
        if (DUMP) {
            scheduleDump("tab");
        }
    }

    // ------------------------------------------------------------ header fade

    /** The gradient strip. Never clickable, so touches pass to the content below. */
    private static final class FadeView extends View {
        private final Paint paint = new Paint();
        private int gradientColor;
        private int gradientHeight = -1;

        FadeView(Context context) {
            super(context);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final int background = ThemeUtils.getAppBackgroundColor();
            final int height = getHeight();
            if (height <= 0) return;
            if (background != gradientColor || height != gradientHeight) {
                gradientColor = background;
                gradientHeight = height;
                final int solid = Color.argb(235, Color.red(background),
                        Color.green(background), Color.blue(background));
                final int middle = Color.argb(140, Color.red(background),
                        Color.green(background), Color.blue(background));
                final int clear = Color.argb(0, Color.red(background),
                        Color.green(background), Color.blue(background));
                paint.setShader(new LinearGradient(0, 0, 0, height,
                        new int[]{solid, middle, clear},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, getWidth(), height, paint);
        }
    }

    private static void installHeaderFade(View container) {
        View root = container.getRootView();
        if (!(root instanceof ViewGroup rootGroup)) return;

        FadeView fade = fadeRef.get();
        if (fade != null && fadeRootRef.get() == root && fade.getParent() == root) {
            return;
        }
        if (fade != null && fade.getParent() instanceof ViewGroup oldParent) {
            oldParent.removeView(fade);
        }

        fade = new FadeView(container.getContext());
        fade.setVisibility(View.GONE);
        rootGroup.addView(fade, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, FADE_HEIGHT));
        fadeRef = new WeakReference<>(fade);
        fadeRootRef = new WeakReference<>(root);

        final FadeView fadeView = fade;
        final View rootView = root;
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            try {
                updateHeaderFade(rootView, fadeView);
            } catch (Exception ex) {
                Logger.printException(() -> "Header fade failure", ex);
                fadeView.setVisibility(View.GONE);
            }
            return true;
        });
        Logger.printDebug(() -> "Header fade installed");
    }

    private static final int[] fadeLocation = new int[2];
    private static final int[] fadeRootLocation = new int[2];

    private static void updateHeaderFade(View root, FadeView fade) {
        // Never over the Shorts player or a maximized/fullscreen video:
        // there the top of the screen is the video, not a browse header.
        if (ShortsPlayerState.isOpen()
                || PlayerType.getCurrent().isMaximizedOrFullscreen()) {
            fade.setVisibility(View.GONE);
            return;
        }

        View toolbar = NavigationBar.getToolbarLayout();
        if (toolbar == null || !toolbar.isShown() || toolbar.getHeight() <= 0
                || toolbar.getWidth() <= 0) {
            fade.setVisibility(View.GONE);
            return;
        }

        root.getLocationInWindow(fadeRootLocation);
        toolbar.getLocationInWindow(fadeLocation);
        final int toolbarTop = fadeLocation[1] - fadeRootLocation[1];
        if (toolbarTop < 0 || toolbarTop > MAX_HEADER_TOP) {
            fade.setVisibility(View.GONE);
            return;
        }
        int fadeTop = toolbarTop + toolbar.getHeight();

        // Filter chips and similar sticky headers sit right below the
        // toolbar; the fade belongs under them, not over them.
        if (STICKY_HEADER != 0) {
            View sticky = root.findViewById(STICKY_HEADER);
            if (sticky != null && sticky.isShown() && sticky.getHeight() > 0) {
                sticky.getLocationInWindow(fadeLocation);
                final int stickyTop = fadeLocation[1] - fadeRootLocation[1];
                final int stickyBottom = stickyTop + sticky.getHeight();
                if (stickyTop >= fadeTop - Dim.dp4
                        && stickyTop <= fadeTop + MAX_STICKY_OFFSET
                        && stickyBottom > fadeTop) {
                    fadeTop = stickyBottom;
                }
            }
        }

        if (fade.getLayoutParams() == null
                || fade.getLayoutParams().height != FADE_HEIGHT) {
            fade.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, FADE_HEIGHT));
        }
        if (fade.getTranslationY() != fadeTop) {
            fade.setTranslationY(fadeTop);
        }
        fade.setTranslationX(0);
        fade.setVisibility(View.VISIBLE);

        // Pages added after the fade would cover it. Keep it in front while
        // a browse header is shown; the player and Shorts hide it above.
        if (root instanceof ViewGroup rootGroup
                && rootGroup.indexOfChild(fade) != rootGroup.getChildCount() - 1) {
            rootGroup.bringChildToFront(fade);
        }
    }

    // ------------------------------------------------------------------- dump

    private static void scheduleDump(String reason) {
        final long now = System.currentTimeMillis();
        if (now - lastDumpAt < DUMP_THROTTLE_MILLISECONDS) return;
        lastDumpAt = now;

        View container = containerRef.get();
        if (container == null) return;
        // Let the bar and header settle first, then read the layout.
        container.postDelayed(() -> {
            try {
                writeDump(reason);
            } catch (Exception ex) {
                Logger.printException(() -> "Glass bar dump failure", ex);
            }
        }, 1500);
    }

    private static void writeDump(String reason) {
        View container = containerRef.get();
        if (container == null || !container.isAttachedToWindow()) return;
        Context context = container.getContext();

        StringBuilder out = new StringBuilder(16_384);
        out.append("youtube-bar-dump reason=").append(reason).append('\n');
        out.append("time=").append(new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            out.append("app=").append(context.getPackageName())
                    .append(" version=").append(info.versionName)
                    .append(" code=").append(info.versionCode).append('\n');
        } catch (Exception ex) {
            out.append("app version unknown\n");
        }
        out.append("android sdk=").append(Build.VERSION.SDK_INT)
                .append(" density=").append(context.getResources()
                        .getDisplayMetrics().density).append('\n');
        out.append("darkTheme=").append(Utils.isDarkModeEnabled())
                .append(" appBackground=#")
                .append(Integer.toHexString(ThemeUtils.getAppBackgroundColor()))
                .append('\n');
        out.append("glass enabled=").append(YouTubeGlassNavigationBar.isEnabled())
                .append(" telegram=").append(YouTubeGlassNavigationBar.isTelegram())
                .append(" telegramBlurDp=").append(
                        Settings.NAVIGATION_BAR_GLASS_BLUR.get())
                .append(" opacity=").append(Settings.NAVIGATION_BAR_GLASS_OPACITY.get())
                .append(" round=").append(Settings.NAVIGATION_BAR_GLASS_ROUND.get())
                .append(" edge=").append(Settings.NAVIGATION_BAR_GLASS_EDGE.get())
                .append(" style=").append(Settings.NAVIGATION_BAR_STYLE.get())
                .append(" headerFade=").append(HEADER_FADE)
                .append('\n');
        out.append("telegramBackdrop created=")
                .append(YouTubeGlassNavigationBar.hasTelegramBackdrop())
                .append(" failed=")
                .append(YouTubeGlassNavigationBar.isTelegramBackdropFailed())
                .append(" shortsOpen=").append(ShortsPlayerState.isOpen())
                .append(" player=").append(PlayerType.getCurrent())
                .append('\n');

        out.append("\n== bottom bar container ==\n");
        int[] nodes = {0};
        appendHierarchy(out, container, 0, nodes);

        View toolbar = NavigationBar.getToolbarLayout();
        out.append("\n== toolbar layout ==\n");
        if (toolbar == null) {
            out.append("null\n");
        } else {
            nodes[0] = 0;
            appendHierarchy(out, toolbar, 0, nodes);
        }

        FadeView fade = fadeRef.get();
        out.append("\n== header fade ==\n");
        if (fade == null) {
            out.append("not installed\n");
        } else {
            appendView(out, fade, 0);
        }

        final String text = out.toString();
        final String name = "youtube-bar-dump-" + new SimpleDateFormat(
                "yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        new Thread(() -> {
            try {
                saveDump(context, name, text);
                Logger.printDebug(() -> "Glass bar dump written: " + name);
            } catch (Exception ex) {
                Logger.printException(() -> "Glass bar dump save failure", ex);
            }
        }, "BosGlassDump").start();
    }

    /**
     * One view per line: class, id name, window bounds, size, visibility,
     * alpha, scale, translation, padding, background class, clickable.
     * View text and content descriptions are never read.
     */
    private static void appendHierarchy(StringBuilder out, View view, int depth, int[] nodes) {
        if (depth > 6 || nodes[0]++ > 400) return;
        appendView(out, view, depth);
        if (view instanceof ViewGroup group) {
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                appendHierarchy(out, group.getChildAt(i), depth + 1, nodes);
            }
        }
    }

    private static void appendView(StringBuilder out, View view, int depth) {
        int[] location = new int[2];
        view.getLocationInWindow(location);
        for (int i = 0; i < depth; i++) out.append("  ");
        out.append(view.getClass().getSimpleName());
        final int id = view.getId();
        if (id != View.NO_ID) {
            try {
                out.append(" id=").append(view.getResources().getResourceEntryName(id));
            } catch (Exception ignored) {
                out.append(" id=#").append(Integer.toHexString(id));
            }
        }
        out.append(" bounds=[").append(location[0]).append(',').append(location[1])
                .append(',').append(location[0] + view.getWidth())
                .append(',').append(location[1] + view.getHeight()).append(']');
        out.append(" vis=").append(view.getVisibility() == View.VISIBLE ? "VISIBLE"
                : view.getVisibility() == View.INVISIBLE ? "INVISIBLE" : "GONE");
        out.append(" alpha=").append(view.getAlpha());
        if (view.getScaleX() != 1f || view.getScaleY() != 1f) {
            out.append(" scale=").append(view.getScaleX()).append('x').append(view.getScaleY());
        }
        if (view.getTranslationX() != 0 || view.getTranslationY() != 0) {
            out.append(" trans=").append(view.getTranslationX())
                    .append(',').append(view.getTranslationY());
        }
        out.append(" pad=[").append(view.getPaddingLeft()).append(',')
                .append(view.getPaddingTop()).append(',')
                .append(view.getPaddingRight()).append(',')
                .append(view.getPaddingBottom()).append(']');
        Object background = view.getBackground();
        out.append(" bg=").append(background == null ? "null"
                : background.getClass().getSimpleName());
        if (background instanceof GlassCapsuleDrawable glass) {
            out.append(" glass[telegram=").append(glass.isTelegramStyle())
                    .append(" appBg=").append(glass.hasAppBackground())
                    .append(" dark=").append(glass.isDark())
                    .append(" refractionFailed=").append(glass.isRefractionFailed())
                    .append(']');
        }
        out.append(" clickable=").append(view.isClickable());
        out.append('\n');
    }

    private static void saveDump(Context context, String name, String text) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS);
            Uri uri = context.getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("MediaStore insert returned null");
            try (OutputStream stream = context.getContentResolver().openOutputStream(uri)) {
                if (stream == null) throw new IllegalStateException("No output stream");
                stream.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            pruneDumps(context);
        } else {
            // Android 9 and older: app folder, no storage permission asked.
            File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = context.getFilesDir();
            try (OutputStream stream = new FileOutputStream(new File(dir, name))) {
                stream.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
    }

    /** Keeps only the newest {@link #MAX_DUMP_FILES} dump files in Downloads. */
    private static void pruneDumps(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
        List<Uri> dumps = new ArrayList<>();
        String[] projection = {MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME};
        try (Cursor cursor = context.getContentResolver().query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection,
                MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                new String[]{"youtube-bar-dump-%"},
                MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String displayName = cursor.getString(1);
                if (displayName != null
                        && displayName.matches("youtube-bar-dump-\\d{8}-\\d{6}\\.txt")) {
                    dumps.add(ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)));
                }
            }
        } catch (Exception ex) {
            Logger.printException(() -> "Glass bar dump prune query failure", ex);
            return;
        }
        for (int i = MAX_DUMP_FILES; i < dumps.size(); i++) {
            try {
                context.getContentResolver().delete(dumps.get(i), null, null);
            } catch (Exception ignored) {
                // Not our file or already gone; leave it.
            }
        }
    }

    private YouTubeGlassExtras() {
    }
}
