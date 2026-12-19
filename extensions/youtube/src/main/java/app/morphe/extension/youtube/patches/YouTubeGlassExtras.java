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
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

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
import java.util.Map;
import java.util.WeakHashMap;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.shared.ui.Dim;
import app.morphe.extension.shared.ui.glass.GlassBackdrop;
import app.morphe.extension.shared.ui.glass.GlassCapsuleDrawable;
import app.morphe.extension.youtube.settings.Settings;
import app.morphe.extension.youtube.shared.NavigationBar;
import app.morphe.extension.youtube.shared.PlayerType;
import app.morphe.extension.youtube.shared.ShortsPlayerState;

/**
 * BOS extras next to the glass navigation bar, both off by default:
 * <ul>
 * <li>Glass header: the top toolbar and the tabs/chips row sit on a
 * translucent backdrop-blurred glass surface, like the bottom Telegram
 * bar, with the scrolling content moving underneath them and the bottom
 * edge of the glass dissolving into the content. Buttons and tabs stay
 * sharp, readable and clickable on top. Turning the switch off and
 * restarting restores the stock header exactly. (This supersedes the
 * rejected gradient-only header fade, which left the bar solid and
 * washed the chips grey.)</li>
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

    /** The header is a browse header only while its top is near the top of the window. */
    private static final int MAX_HEADER_TOP = Dim.dp(160);
    /** Chips or another sticky header may sit below the toolbar; they join the glass zone. */
    private static final int MAX_STICKY_OFFSET = Dim.dp(140);
    /** Sanity bounds for the glass zone height (toolbar plus chips). */
    private static final int MIN_ZONE_HEIGHT = Dim.dp(40);
    private static final int MAX_ZONE_HEIGHT = Dim.dp(340);

    private static final int STICKY_HEADER = ResourceUtils.getIdentifier(
            ResourceType.ID, "sticky_header_container");
    private static final int YOUTUBE_LOGO = ResourceUtils.getIdentifier(
            ResourceType.ID, "youtube_logo");

    private static WeakReference<View> containerRef = new WeakReference<>(null);
    private static WeakReference<GlassHeaderView> glassRef = new WeakReference<>(null);
    private static WeakReference<View> glassRootRef = new WeakReference<>(null);

    /** Backgrounds cleared for the glass, restored when it hides. */
    private static final Map<View, Drawable> clearedBackgrounds = new WeakHashMap<>();

    // The content view shifted up under the glass, and its original state.
    private static WeakReference<View> shiftedRef = new WeakReference<>(null);
    private static int shiftAmount;
    private static int shiftZoneHeight;
    private static boolean headerFailed;
    private static int shiftedOriginalPaddingTop;
    private static boolean shiftedOriginalClipToPadding;
    private static float shiftedOriginalTranslationY;
    private static int shiftedOriginalLayoutHeight;

    /** Last header state, for the diagnostic dump. No personal content. */
    private static String headerStatus = "not installed";
    private static int lastDrawSignature;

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
            installGlassHeader(bottomBarContainer);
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

    // ------------------------------------------------------------ glass header

    /**
     * The glass surface behind the toolbar and tabs. Never clickable, so
     * touches pass to the buttons and chips drawn on top of it. Draws the
     * scrolling content behind it blurred (the same GlassBackdrop as the
     * bottom Telegram bar), a readable tint over the blur, and a bottom
     * edge that dissolves into the content instead of a hard cut.
     */
    private static final class GlassHeaderView extends View {
        private final Paint tintPaint = new Paint();
        private GlassBackdrop backdrop;
        private boolean backdropFailed;
        private WeakReference<View> sourceRef = new WeakReference<>(null);
        private int gradientColor;
        private int gradientHeight = -1;
        private boolean gradientDark;
        private boolean gradientBackdrop;

        GlassHeaderView(Context context) {
            super(context);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setSource(@Nullable View source) {
            if (sourceRef.get() != source) {
                sourceRef = new WeakReference<>(source);
            }
        }

        boolean isBackdropFailed() {
            return backdropFailed;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final int width = getWidth();
            final int height = getHeight();
            if (width <= 0 || height <= 0) return;
            final int background = ThemeUtils.getAppBackgroundColor();
            final boolean dark = Utils.isDarkModeEnabled();
            final View source = sourceRef.get();

            boolean drewBackdrop = false;
            if (source != null && source.isShown()
                    && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                    && !backdropFailed && canvas.isHardwareAccelerated()
                    && !GlassBackdrop.isRecording()) {
                try {
                    final float blur = Dim.dp(Math.max(1,
                            Settings.NAVIGATION_BAR_GLASS_BLUR.get()));
                    if (backdrop == null) {
                        backdrop = new GlassBackdrop("GlassHeader", blur);
                    } else {
                        backdrop.setBlurRadius(blur);
                    }
                    backdrop.setSaturation(
                            YouTubeGlassNavigationBar.isTelegram() ? 1.9f : 1.5f);
                    backdrop.draw(canvas, this, source, background);
                    drewBackdrop = true;
                } catch (Exception ex) {
                    backdropFailed = true;
                    Logger.printException(
                            () -> "Glass header backdrop failure, tint only", ex);
                }
            }
            if (!drewBackdrop) {
                canvas.drawColor(background);
            }

            // Tint: strong enough at the top for the logo and buttons to
            // stay readable over any thumbnail, dissolving to nothing at
            // the bottom edge so the content continues without a cut.
            if (background != gradientColor || height != gradientHeight
                    || dark != gradientDark || drewBackdrop != gradientBackdrop) {
                gradientColor = background;
                gradientHeight = height;
                gradientDark = dark;
                gradientBackdrop = drewBackdrop;
                final int red = Color.red(background);
                final int green = Color.green(background);
                final int blue = Color.blue(background);
                final int topAlpha = drewBackdrop ? (dark ? 150 : 140) : 255;
                final int midAlpha = drewBackdrop ? (dark ? 125 : 115) : 255;
                tintPaint.setShader(new LinearGradient(0, 0, 0, height,
                        new int[]{
                                Color.argb(topAlpha, red, green, blue),
                                Color.argb(midAlpha, red, green, blue),
                                Color.argb(0, red, green, blue)},
                        new float[]{0f, 0.72f, 1f}, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, width, height, tintPaint);
        }
    }

    private static void installGlassHeader(View container) {
        View root = container.getRootView();
        if (!(root instanceof ViewGroup)) return;
        if (glassRef.get() != null && glassRootRef.get() == root) return;

        final View rootView = root;
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            try {
                updateGlassHeader(rootView);
            } catch (Exception ex) {
                headerFailed = true;
                Logger.printException(() -> "Glass header failure", ex);
                headerStatus = "failure: " + ex.getClass().getSimpleName();
                hideGlassHeader();
            }
            return true;
        });
        glassRootRef = new WeakReference<>(root);
        headerStatus = "installed, waiting for browse header";
        Logger.printDebug(() -> "Glass header installed");
    }

    private static final int[] location = new int[2];
    private static final int[] rootLocation = new int[2];

    private static int topInRoot(View root, View view) {
        root.getLocationInWindow(rootLocation);
        view.getLocationInWindow(location);
        return location[1] - rootLocation[1];
    }

    private static void updateGlassHeader(View root) {
        if (headerFailed) return;
        // Never over the Shorts player or a maximized/fullscreen video:
        // there the top of the screen is the video, not a browse header.
        if (ShortsPlayerState.isOpen()
                || PlayerType.getCurrent().isMaximizedOrFullscreen()) {
            headerStatus = "hidden: shorts/fullscreen";
            hideGlassHeader();
            return;
        }

        View toolbar = NavigationBar.getToolbarLayout();
        if (toolbar == null || !toolbar.isShown() || toolbar.getHeight() <= 0
                || toolbar.getWidth() <= 0) {
            headerStatus = "hidden: no toolbar";
            hideGlassHeader();
            return;
        }
        final int toolbarTop = topInRoot(root, toolbar);
        if (toolbarTop < -Dim.dp(80) || toolbarTop > MAX_HEADER_TOP) {
            headerStatus = "hidden: toolbar top " + toolbarTop;
            hideGlassHeader();
            return;
        }
        final int toolbarBottom = toolbarTop + toolbar.getHeight();

        // The tabs/chips row joins the glass zone when it sits right
        // below the toolbar; the tabs themselves stay sharp on top.
        View sticky = null;
        int zoneBottom = toolbarBottom;
        if (STICKY_HEADER != 0) {
            View candidate = root.findViewById(STICKY_HEADER);
            if (candidate != null && candidate.isShown()
                    && candidate.getHeight() > 0) {
                final int stickyTop = topInRoot(root, candidate);
                final int stickyBottom = stickyTop + candidate.getHeight();
                if (stickyTop >= toolbarBottom - Dim.dp4
                        && stickyTop <= toolbarBottom + MAX_STICKY_OFFSET
                        && stickyBottom > toolbarBottom) {
                    sticky = candidate;
                    zoneBottom = stickyBottom;
                }
            }
        }
        // Browse pages have the logo or the chips; other pages with a
        // toolbar (watch, search) keep the stock header.
        final boolean hasLogo = YOUTUBE_LOGO != 0
                && toolbar.findViewById(YOUTUBE_LOGO) != null
                && toolbar.findViewById(YOUTUBE_LOGO).isShown();
        if (!hasLogo && sticky == null) {
            headerStatus = "hidden: not a browse header";
            hideGlassHeader();
            return;
        }

        final int zoneTop = Math.min(0, toolbarTop);
        final int zoneHeight = zoneBottom - zoneTop;
        if (zoneHeight < MIN_ZONE_HEIGHT || zoneHeight > MAX_ZONE_HEIGHT) {
            headerStatus = "hidden: zone height " + zoneHeight;
            hideGlassHeader();
            return;
        }

        View content = findContent(root, toolbar, sticky);
        GlassHeaderView glass = ensureGlass(root, toolbar, sticky, content,
                zoneTop, zoneHeight);
        if (glass == null) {
            headerStatus = "hidden: no parent for glass";
            hideGlassHeader();
            return;
        }

        // Solid backgrounds of the toolbar, its direct children and the
        // chips container would cover the glass; the chips' own pill
        // backgrounds are left alone so the tabs stay readable.
        clearBackground(toolbar);
        if (toolbar instanceof ViewGroup toolbarGroup) {
            for (int i = 0; i < toolbarGroup.getChildCount(); i++) {
                clearBackground(toolbarGroup.getChildAt(i));
            }
        }
        if (sticky != null) {
            clearBackground(sticky);
        }
        // Ancestors between the glass parent and the header that draw an
        // opaque background over the glass.
        clearAncestorsUpTo(toolbar, glass.getParent());
        if (sticky != null) {
            clearAncestorsUpTo(sticky, glass.getParent());
        }

        // Move the content up under the glass, keeping the first item at
        // its stock place with top padding, so scrolling really passes
        // underneath the toolbar and tabs.
        if (content != null) {
            shiftContentUnderGlass(root, content, zoneTop, zoneBottom, zoneHeight);
            clearBackground(content);
        }
        glass.setSource(content);
        glass.setVisibility(View.VISIBLE);

        headerStatus = "visible zone=[" + zoneTop + "," + zoneBottom + "]"
                + " sticky=" + (sticky != null)
                + " content=" + (content == null ? "none"
                        : content.getClass().getSimpleName())
                + " shift=" + shiftAmount
                + " backdropFailed=" + glass.isBackdropFailed();

        // Redraw the blur when the content under it actually moves.
        final int signature = drawSignature(content, zoneTop, zoneBottom);
        if (signature != lastDrawSignature) {
            lastDrawSignature = signature;
            glass.invalidate();
        }
    }

    private static int drawSignature(@Nullable View content, int zoneTop, int zoneBottom) {
        int signature = zoneTop * 31 + zoneBottom;
        signature = 31 * signature + ThemeUtils.getAppBackgroundColor();
        if (content != null) {
            signature = 31 * signature + content.getScrollY();
            if (content instanceof ViewGroup group && group.getChildCount() > 0) {
                View first = group.getChildAt(0);
                signature = 31 * signature + System.identityHashCode(first);
                signature = 31 * signature + first.getTop();
                signature = 31 * signature + first.getLeft();
            }
        }
        return signature;
    }

    /**
     * The big scrolling list of the browse page: the largest shown
     * RecyclerView/ScrollView that is not inside the toolbar, the chips
     * row or the bottom bar.
     */
    @Nullable
    private static View findContent(View root, View toolbar, @Nullable View sticky) {
        View[] best = {null};
        long[] bestArea = {0};
        findContent(root, root, toolbar, sticky, 0, best, bestArea);
        return best[0];
    }

    private static void findContent(View root, View view, View toolbar,
            @Nullable View sticky, int depth, View[] best, long[] bestArea) {
        if (depth > 9 || view == toolbar || view == sticky
                || view == containerRef.get() || view == glassRef.get()) {
            return;
        }
        if (view.isShown() && view.getWidth() >= root.getWidth() * 4 / 5
                && view.getHeight() >= root.getHeight() * 2 / 5) {
            final String name = view.getClass().getSimpleName();
            if (name.contains("RecyclerView") || name.contains("ScrollView")
                    || name.contains("ListView")) {
                final long area = (long) view.getWidth() * view.getHeight();
                if (area > bestArea[0]) {
                    bestArea[0] = area;
                    best[0] = view;
                }
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                findContent(root, group.getChildAt(i), toolbar, sticky,
                        depth + 1, best, bestArea);
            }
        }
    }

    /**
     * Puts the glass in the common ancestor of content, toolbar and
     * chips, above the content and below the header, sized to the zone.
     */
    @Nullable
    private static GlassHeaderView ensureGlass(View root, View toolbar,
            @Nullable View sticky, @Nullable View content,
            int zoneTop, int zoneHeight) {
        View parent = commonAncestor(toolbar, sticky != null ? sticky : toolbar);
        if (content != null) {
            View withContent = commonAncestor(parent, content);
            if (withContent != null) parent = withContent;
        }
        while (parent == toolbar || parent == sticky || parent == content) {
            parent = parent.getParent() instanceof View next ? next : null;
        }
        if (!(parent instanceof ViewGroup parentGroup)) return null;

        GlassHeaderView glass = glassRef.get();
        if (glass == null) {
            glass = new GlassHeaderView(root.getContext());
            glass.setVisibility(View.GONE);
            glassRef = new WeakReference<>(glass);
        }
        if (glass.getParent() != parentGroup) {
            if (glass.getParent() instanceof ViewGroup oldParent) {
                oldParent.removeView(glass);
            }
            // Above the content, below the header ancestors.
            int index = parentGroup.getChildCount();
            View toolbarChild = childAncestorOf(parentGroup, toolbar);
            if (toolbarChild != null) {
                index = Math.min(index, parentGroup.indexOfChild(toolbarChild));
            }
            if (sticky != null) {
                View stickyChild = childAncestorOf(parentGroup, sticky);
                if (stickyChild != null) {
                    index = Math.min(index, parentGroup.indexOfChild(stickyChild));
                }
            }
            parentGroup.addView(glass, Math.max(0, index),
                    new ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, zoneHeight));
        }
        // Header ancestors must draw (and receive touches) above the glass.
        View toolbarChild = childAncestorOf(parentGroup, toolbar);
        if (toolbarChild != null
                && parentGroup.indexOfChild(toolbarChild)
                        < parentGroup.indexOfChild(glass)) {
            parentGroup.bringChildToFront(toolbarChild);
        }
        if (sticky != null) {
            View stickyChild = childAncestorOf(parentGroup, sticky);
            if (stickyChild != null
                    && parentGroup.indexOfChild(stickyChild)
                            < parentGroup.indexOfChild(glass)) {
                parentGroup.bringChildToFront(stickyChild);
            }
        }

        final int topOffset = zoneTop - topInRoot(root, parentGroup);
        ViewGroup.LayoutParams params = glass.getLayoutParams();
        boolean changed = params == null
                || params.width != ViewGroup.LayoutParams.MATCH_PARENT
                || params.height != zoneHeight;
        if (params instanceof ViewGroup.MarginLayoutParams margin) {
            final int bottomMargin = parentGroup instanceof LinearLayout
                    ? -zoneHeight : 0;
            if (margin.topMargin != topOffset
                    || margin.bottomMargin != bottomMargin) {
                margin.topMargin = topOffset;
                margin.bottomMargin = bottomMargin;
                changed = true;
            }
        }
        if (params instanceof FrameLayout.LayoutParams frame
                && frame.gravity != android.view.Gravity.TOP) {
            frame.gravity = android.view.Gravity.TOP;
            changed = true;
        }
        if (params instanceof RelativeLayout.LayoutParams relative) {
            relative.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        }
        if (changed) {
            if (params == null) {
                params = new ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, zoneHeight);
            } else {
                params.width = ViewGroup.LayoutParams.MATCH_PARENT;
                params.height = zoneHeight;
            }
            glass.setLayoutParams(params);
        }
        return glass;
    }

    @Nullable
    private static View commonAncestor(View a, View b) {
        if (a == b) return a.getParent() instanceof View parent ? parent : a;
        java.util.Set<View> ancestors = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<>());
        for (View view = a; view != null;
                view = view.getParent() instanceof View parent ? parent : null) {
            ancestors.add(view);
        }
        for (View view = b; view != null;
                view = view.getParent() instanceof View parent ? parent : null) {
            if (ancestors.contains(view)) return view;
        }
        return null;
    }

    /** The direct child of {@code parent} that is or contains {@code view}. */
    @Nullable
    private static View childAncestorOf(ViewGroup parent, View view) {
        View child = view;
        while (child != null && child.getParent() != parent) {
            child = child.getParent() instanceof View next ? next : null;
        }
        return child;
    }

    private static void clearBackground(View view) {
        if (!clearedBackgrounds.containsKey(view)) {
            clearedBackgrounds.put(view, view.getBackground());
        }
        if (view.getBackground() != null) {
            view.setBackground(null);
        }
    }

    private static void clearAncestorsUpTo(View view, @Nullable ViewParent stopAt) {
        ViewParent parent = view.getParent();
        while (parent instanceof View parentView && parent != stopAt) {
            // Only clear ancestors that would paint over the whole zone;
            // the content ancestor is handled by the caller order.
            if (parentView.getWidth() > 0 && parentView.getHeight() > 0
                    && parentView.getHeight() <= MAX_ZONE_HEIGHT + Dim.dp(80)
                    && parentView.getBackground() != null) {
                clearBackground(parentView);
            }
            parent = parentView.getParent();
        }
    }

    private static void shiftContentUnderGlass(View root, View content,
            int zoneTop, int zoneBottom, int zoneHeight) {
        View shifted = shiftedRef.get();
        if (shifted == content && shiftZoneHeight == zoneHeight) return;
        restoreShiftedContent();

        final int contentTop = topInRoot(root, content);
        if (contentTop < zoneBottom - Dim.dp(8)) {
            // Already extends under the header; nothing to move.
            headerStatus = "content already under header";
            return;
        }
        final int amount = contentTop - zoneTop;
        if (amount <= 0 || amount > MAX_ZONE_HEIGHT + Dim.dp(80)) return;

        shiftedRef = new WeakReference<>(content);
        shiftAmount = amount;
        shiftZoneHeight = zoneHeight;
        shiftedOriginalPaddingTop = content.getPaddingTop();
        shiftedOriginalClipToPadding = content instanceof ViewGroup group
                && group.getClipToPadding();
        shiftedOriginalTranslationY = content.getTranslationY();
        ViewGroup.LayoutParams params = content.getLayoutParams();
        shiftedOriginalLayoutHeight = params != null ? params.height : -1;

        if (content instanceof ViewGroup group) group.setClipToPadding(false);
        content.setPadding(content.getPaddingLeft(),
                shiftedOriginalPaddingTop + amount,
                content.getPaddingRight(), content.getPaddingBottom());
        content.setTranslationY(shiftedOriginalTranslationY - amount);
        if (params != null && content.getHeight() > 0) {
            // Keep the bottom where it was instead of leaving a gap.
            params.height = content.getHeight() + amount;
            content.setLayoutParams(params);
        }
        content.requestLayout();
    }

    private static void restoreShiftedContent() {
        View content = shiftedRef.get();
        if (content != null && shiftAmount > 0) {
            if (content instanceof ViewGroup group) {
                group.setClipToPadding(shiftedOriginalClipToPadding);
            }
            content.setPadding(content.getPaddingLeft(),
                    shiftedOriginalPaddingTop,
                    content.getPaddingRight(), content.getPaddingBottom());
            content.setTranslationY(shiftedOriginalTranslationY);
            ViewGroup.LayoutParams params = content.getLayoutParams();
            if (params != null && shiftedOriginalLayoutHeight != -1) {
                params.height = shiftedOriginalLayoutHeight;
                content.setLayoutParams(params);
            }
            content.requestLayout();
        }
        shiftedRef = new WeakReference<>(null);
        shiftAmount = 0;
        shiftZoneHeight = 0;
    }

    private static void hideGlassHeader() {
        GlassHeaderView glass = glassRef.get();
        if (glass != null) {
            glass.setVisibility(View.GONE);
            glass.setSource(null);
        }
        restoreShiftedContent();
        for (Map.Entry<View, Drawable> entry : clearedBackgrounds.entrySet()) {
            entry.getKey().setBackground(entry.getValue());
        }
        clearedBackgrounds.clear();
        lastDrawSignature = 0;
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
                .append(" headerGlass=").append(HEADER_FADE)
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

        out.append("\n== glass header ==\n");
        out.append("status=").append(headerStatus).append('\n');
        GlassHeaderView glass = glassRef.get();
        if (glass == null) {
            out.append("not installed\n");
        } else {
            appendView(out, glass, 0);
            out.append("backdropFailed=").append(glass.isBackdropFailed())
                    .append(" shift=").append(shiftAmount).append('\n');
            View shifted = shiftedRef.get();
            out.append("shiftedContent=").append(shifted == null ? "none"
                    : shifted.getClass().getSimpleName()).append('\n');
            if (shifted != null) {
                appendView(out, shifted, 0);
            }
            if (STICKY_HEADER != 0) {
                View sticky = container.getRootView().findViewById(STICKY_HEADER);
                out.append("sticky=").append(sticky == null ? "none"
                        : sticky.getClass().getSimpleName()).append('\n');
                if (sticky != null) {
                    appendHierarchy(out, sticky, 0, new int[]{0});
                }
            }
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
