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
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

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
 * <li>Glass header: the top toolbar sits on a
 * translucent backdrop-blurred glass surface (its own background), like the bottom Telegram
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
    private static final int TOOLBAR_ID = ResourceUtils.getIdentifier(
            ResourceType.ID, "toolbar");
    private static final int LEADING_ACCESSORIES = ResourceUtils.getIdentifier(
            ResourceType.ID, "leading_accessories_container");

    private static WeakReference<View> containerRef = new WeakReference<>(null);
    private static WeakReference<View> glassRootRef = new WeakReference<>(null);
    /** The toolbar container whose background is our glass drawable. */
    private static WeakReference<View> glassTargetRef = new WeakReference<>(null);
    private static GlassHeaderDrawable glassDrawable;
    private static Drawable glassOriginalBackground;
    private static WeakReference<View> chipsTargetRef = new WeakReference<>(null);
    private static GlassHeaderDrawable chipsDrawable;
    private static Drawable chipsOriginalBackground;
    private static String chipsNote = "none";
    private static String contentSearchNote = "not searched";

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
     * The glass surface, installed as the BACKGROUND of the toolbar
     * container. A background always draws behind the view's children,
     * so the logo and buttons can never be covered by it (the 1.0.1
     * separate glass view rendered as an opaque slab over them when no
     * content was found to blur). With no source to blur it paints the
     * plain app background, which is exactly the stock header look.
     */
    private static final class GlassHeaderDrawable extends Drawable {
        private final Paint tintPaint = new Paint();
        private RenderNode node;
        private float nodeBlur = -1;
        private boolean backdropFailed;
        private boolean recording;
        private WeakReference<View> targetRef = new WeakReference<>(null);
        private WeakReference<View> sourceRef = new WeakReference<>(null);
        private int gradientColor;
        private int gradientHeight = -1;
        private boolean gradientDark;
        private boolean gradientBackdrop;

        void setTarget(@Nullable View target) {
            targetRef = new WeakReference<>(target);
        }

        void setSource(@Nullable View source) {
            if (sourceRef.get() != source) {
                sourceRef = new WeakReference<>(source);
            }
        }

        boolean isBackdropFailed() {
            return backdropFailed;
        }

        boolean hasSource() {
            return sourceRef.get() != null;
        }

        @Override
        public void draw(Canvas canvas) {
            final Rect bounds = getBounds();
            final int width = bounds.width();
            final int height = bounds.height();
            final View target = targetRef.get();
            if (width <= 0 || height <= 0 || target == null) return;
            final int background = ThemeUtils.getAppBackgroundColor();
            final boolean dark = Utils.isDarkModeEnabled();
            final View source = sourceRef.get();

            final int save = canvas.save();
            canvas.clipRect(bounds);
            boolean drewBackdrop = false;
            if (source != null && source.isShown() && !recording
                    && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && !backdropFailed && canvas.isHardwareAccelerated()
                    && !GlassBackdrop.isRecording()) {
                try {
                    drewBackdrop = drawOffsetBackdrop(canvas, target, source,
                            background, width, height);
                } catch (Exception ex) {
                    backdropFailed = true;
                    Logger.printException(
                            () -> "Glass header backdrop failure, tint only", ex);
                }
            }
            if (!drewBackdrop) {
                canvas.drawColor(background);
            }
            if (drewBackdrop) {
                if (background != gradientColor || height != gradientHeight
                        || dark != gradientDark || !gradientBackdrop) {
                    gradientColor = background;
                    gradientHeight = height;
                    gradientDark = dark;
                    gradientBackdrop = true;
                    final int red = Color.red(background);
                    final int green = Color.green(background);
                    final int blue = Color.blue(background);
                    // Light tint: the blurred feed must be obvious, not stock.
                    final int topAlpha = dark ? 95 : 72;
                    final int midAlpha = dark ? 72 : 48;
                    tintPaint.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom,
                            new int[]{
                                    Color.argb(topAlpha, red, green, blue),
                                    Color.argb(midAlpha, red, green, blue),
                                    Color.argb(0, red, green, blue)},
                            new float[]{0f, 0.8f, 1f}, Shader.TileMode.CLAMP));
                }
                canvas.drawRect(bounds, tintPaint);
            } else {
                gradientBackdrop = false;
            }
            canvas.restoreToCount(save);
        }

        /**
         * Records the feed list blurred, aligned so the top of the feed
         * sits behind this target. The real layout is never shifted:
         * shifting the feed up created ghost text under the sticky tabs
         * and the list often was not found at all. As the feed scrolls,
         * its children move inside the recording, so the blur behind the
         * toolbar/tabs moves with the content like real glass.
         */
        private boolean drawOffsetBackdrop(Canvas canvas, View target, View source,
                int background, int width, int height) {
            final float blur = Dim.dp(Math.max(18,
                    Settings.NAVIGATION_BAR_GLASS_BLUR.get()));
            if (node == null) {
                node = new RenderNode("GlassHeader");
            }
            if (blur != nodeBlur) {
                nodeBlur = blur;
                ColorMatrix colors = new ColorMatrix();
                colors.setSaturation(
                        YouTubeGlassNavigationBar.isTelegram() ? 1.9f : 1.5f);
                colors.postConcat(new ColorMatrix(new float[]{
                        1, 0, 0, 0, 15,
                        0, 1, 0, 0, 15,
                        0, 0, 1, 0, 15,
                        0, 0, 0, 1, 0}));
                node.setRenderEffect(RenderEffect.createChainEffect(
                        RenderEffect.createColorFilterEffect(
                                new ColorMatrixColorFilter(colors)),
                        RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)));
            }
            final int[] targetLoc = new int[2];
            final int[] sourceLoc = new int[2];
            target.getLocationInWindow(targetLoc);
            source.getLocationInWindow(sourceLoc);
            node.setPosition(0, 0, width, height);
            RecordingCanvas recordingCanvas = node.beginRecording(width, height);
            recording = true;
            try {
                recordingCanvas.drawColor(background);
                // Feed top aligned to target top, plus the real
                // horizontal offset. Children scroll inside the source.
                recordingCanvas.translate(sourceLoc[0] - targetLoc[0], 0);
                drawSkipping(recordingCanvas, source, target);
            } finally {
                recording = false;
                node.endRecording();
            }
            canvas.drawRenderNode(node);
            return true;
        }

        /** Draws a view tree, skipping surface views and the glass target itself. */
        private static void drawSkipping(Canvas canvas, View view, View skip) {
            if (view == skip || view.getVisibility() != View.VISIBLE
                    || view.getAlpha() <= 0) {
                return;
            }
            final String name = view.getClass().getName();
            if (name.equals("android.view.SurfaceView")
                    || name.equals("android.view.TextureView")) {
                return;
            }
            if (!(view instanceof ViewGroup group)) {
                view.draw(canvas);
                return;
            }
            final int saveCount = canvas.save();
            Drawable bg = group.getBackground();
            if (bg != null && !(bg instanceof GlassHeaderDrawable)) {
                final int bgSave = canvas.save();
                canvas.translate(group.getScrollX(), group.getScrollY());
                bg.draw(canvas);
                canvas.restoreToCount(bgSave);
            }
            if (group.getClipToPadding()) {
                canvas.clipRect(group.getScrollX() + group.getPaddingLeft(),
                        group.getScrollY() + group.getPaddingTop(),
                        group.getScrollX() + group.getWidth() - group.getPaddingRight(),
                        group.getScrollY() + group.getHeight() - group.getPaddingBottom());
            }
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child == skip || child.getVisibility() != View.VISIBLE
                        || child.getAlpha() <= 0) {
                    continue;
                }
                final int childSave = canvas.save();
                canvas.translate(child.getLeft(), child.getTop());
                canvas.concat(child.getMatrix());
                if (group.getClipChildren()) {
                    canvas.clipRect(0, 0, child.getWidth(), child.getHeight());
                }
                canvas.translate(-child.getScrollX(), -child.getScrollY());
                drawSkipping(canvas, child, skip);
                canvas.restoreToCount(childSave);
            }
            canvas.restoreToCount(saveCount);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(@Nullable android.graphics.ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static void installGlassHeader(View container) {
        View root = container.getRootView();
        if (!(root instanceof ViewGroup)) return;
        if (glassRootRef.get() == root) return;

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
        if (ShortsPlayerState.isOpen()
                || PlayerType.getCurrent().isMaximizedOrFullscreen()) {
            headerStatus = "hidden: shorts/fullscreen";
            hideGlassHeader();
            return;
        }

        // getToolbarLayout() returns the collapsing container, whose
        // height is 600px+ on profile pages and which has no
        // youtube_logo child on the home feed (Premium logo is a Litho
        // component in leading_accessories_container). That made every
        // earlier version bail out as "not a browse header" / height
        // sanity on home, so the glass never activated there at all.
        // Target the real inner Toolbar instead.
        View container = NavigationBar.getToolbarLayout();
        if (container == null) {
            headerStatus = "hidden: no toolbar container";
            hideGlassHeader();
            return;
        }
        View toolbar = TOOLBAR_ID != 0 ? container.findViewById(TOOLBAR_ID) : null;
        if (toolbar == null) toolbar = container;
        if (!toolbar.isShown() || toolbar.getHeight() <= 0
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

        final View logo = YOUTUBE_LOGO != 0 ? toolbar.findViewById(YOUTUBE_LOGO) : null;
        final View leading = LEADING_ACCESSORIES != 0
                ? toolbar.findViewById(LEADING_ACCESSORIES) : null;
        final boolean browse = (logo != null && logo.isShown())
                || (leading != null && leading.isShown()
                        && leading.getWidth() > Dim.dp(60));
        if (!browse) {
            headerStatus = "hidden: not a browse header logo="
                    + (logo != null) + " leading=" + (leading != null);
            hideGlassHeader();
            return;
        }
        if (toolbar.getHeight() < MIN_ZONE_HEIGHT
                || toolbar.getHeight() > Dim.dp(120)) {
            headerStatus = "hidden: toolbar height " + toolbar.getHeight();
            hideGlassHeader();
            return;
        }

        View content = findContent(root, toolbar);
        // No layout shift anymore: it caused ghost text under the
        // sticky tabs. The backdrop samples the feed with an offset.
        restoreShiftedContent();

        if (glassDrawable == null) {
            glassDrawable = new GlassHeaderDrawable();
        }
        View previousTarget = glassTargetRef.get();
        if (previousTarget != toolbar) {
            if (previousTarget != null
                    && previousTarget.getBackground() == glassDrawable) {
                previousTarget.setBackground(glassOriginalBackground);
            }
            glassOriginalBackground = toolbar.getBackground() == glassDrawable
                    ? null : toolbar.getBackground();
            glassTargetRef = new WeakReference<>(toolbar);
        }
        glassDrawable.setTarget(toolbar);
        glassDrawable.setSource(content);
        if (toolbar.getBackground() != glassDrawable) {
            toolbar.setBackground(glassDrawable);
        }
        // Opaque backgrounds around/inside the toolbar would cover the
        // glass: collapsing container, appbar ancestors, direct children.
        clearAncestorBackgrounds(toolbar, root);
        if (toolbar instanceof ViewGroup toolbarGroup) {
            for (int i = 0; i < toolbarGroup.getChildCount(); i++) {
                clearBackground(toolbarGroup.getChildAt(i));
            }
        }

        // Tabs/chips row directly below the toolbar: same glass.
        View chips = findChips(root, toolbar, content);
        if (chips != null) {
            if (chipsDrawable == null) {
                chipsDrawable = new GlassHeaderDrawable();
            }
            View previousChips = chipsTargetRef.get();
            if (previousChips != chips) {
                if (previousChips != null
                        && previousChips.getBackground() == chipsDrawable) {
                    previousChips.setBackground(chipsOriginalBackground);
                }
                chipsOriginalBackground = chips.getBackground() == chipsDrawable
                        ? null : chips.getBackground();
                chipsTargetRef = new WeakReference<>(chips);
            }
            chipsDrawable.setTarget(chips);
            chipsDrawable.setSource(content);
            if (chips.getBackground() != chipsDrawable) {
                chips.setBackground(chipsDrawable);
            }
            chipsNote = chips.getClass().getSimpleName()
                    + " top=" + topInRoot(root, chips)
                    + " h=" + chips.getHeight();
        } else {
            chipsNote = "none";
            View previousChips = chipsTargetRef.get();
            if (previousChips != null && chipsDrawable != null
                    && previousChips.getBackground() == chipsDrawable) {
                previousChips.setBackground(chipsOriginalBackground);
            }
            chipsTargetRef = new WeakReference<>(null);
        }

        headerStatus = "visible toolbar=[" + toolbarTop + "," + toolbarBottom + "]"
                + " content=" + (content == null ? "none"
                        : content.getClass().getName())
                + " chips=" + chipsNote
                + " backdropFailed=" + glassDrawable.isBackdropFailed()
                + " search=" + contentSearchNote;

        final int signature = drawSignature(content, toolbarTop, toolbarBottom);
        if (signature != lastDrawSignature) {
            lastDrawSignature = signature;
            toolbar.invalidate();
            View chipsView = chipsTargetRef.get();
            if (chipsView != null) chipsView.invalidate();
        }
    }

    /** Clears opaque backgrounds of ancestors up to (not incl.) root/content. */
    private static void clearAncestorBackgrounds(View view, View root) {
        View child = view;
        for (ViewParent parent = view.getParent();
                parent instanceof View parentView && parentView != root;
                parent = parentView.getParent()) {
            // Only the appbar chain near the top, never the whole tree.
            if (topInRoot(root, parentView) > Dim.dp(40)) break;
            clearBackground(parentView);
            child = parentView;
            if (parentView.getClass().getSimpleName().contains("AppBar")) break;
        }
    }

    /**
     * The sticky tabs/chips row: full-width, short, directly below the
     * toolbar, with several clickable children (the chips).
     */
    @Nullable
    private static View findChips(View root, View toolbar, @Nullable View content) {
        final int toolbarBottom = topInRoot(root, toolbar) + toolbar.getHeight();
        View[] best = {null};
        int[] bestScore = {0};
        findChips(root, root, toolbar, content, toolbarBottom, 0, best, bestScore);
        return best[0];
    }

    private static void findChips(View root, View view, View toolbar,
            @Nullable View content, int toolbarBottom, int depth,
            View[] best, int[] bestScore) {
        if (depth > 16 || view == toolbar || view == containerRef.get()) return;
        if (view.isShown() && view.getWidth() >= root.getWidth() * 9 / 10) {
            final int top = topInRoot(root, view);
            final int height = view.getHeight();
            if (top >= toolbarBottom - Dim.dp(12)
                    && top <= toolbarBottom + Dim.dp(90)
                    && height >= Dim.dp(34) && height <= Dim.dp(84)
                    && view instanceof ViewGroup group) {
                int clickable = 0;
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (group.getChildAt(i).isClickable()) clickable++;
                }
                // Prefer rows with real chips; a plain container scores low.
                final int score = clickable * 10
                        - Math.abs(top - toolbarBottom) / Math.max(1, Dim.dp(10));
                if (clickable >= 2 && score > bestScore[0]) {
                    bestScore[0] = score;
                    best[0] = view;
                }
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                findChips(root, group.getChildAt(i), toolbar, content,
                        toolbarBottom, depth + 1, best, bestScore);
            }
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
     * The big scrolling list of the browse page. YouTube's list class
     * is obfuscated, so match by superclass name, not simple name
     * (matching the simple name found nothing on device in 1.0.1).
     */
    @Nullable
    private static View findContent(View root, View toolbar) {
        View[] best = {null};
        long[] bestArea = {0};
        int[] candidates = {0};
        findContent(root, root, toolbar, 0, best, bestArea, candidates);
        contentSearchNote = "candidates=" + candidates[0]
                + (best[0] == null ? " none"
                        : " best=" + best[0].getClass().getName());
        return best[0];
    }

    private static boolean isScrollingList(View view) {
        for (Class<?> type = view.getClass(); type != null; type = type.getSuperclass()) {
            final String name = type.getName();
            if (name.equals("androidx.recyclerview.widget.RecyclerView")
                    || name.endsWith("ScrollView")
                    || name.endsWith("ListView")) {
                return true;
            }
            if (name.equals("android.view.View")) return false;
        }
        return false;
    }

    private static void findContent(View root, View view, View toolbar,
            int depth, View[] best, long[] bestArea, int[] candidates) {
        if (depth > 20 || view == toolbar || view == containerRef.get()) {
            return;
        }
        if (view.isShown() && view.getWidth() >= root.getWidth() * 4 / 5
                && view.getHeight() >= root.getHeight() / 4
                && isScrollingList(view)) {
            candidates[0]++;
            final long area = (long) view.getWidth() * view.getHeight();
            if (area > bestArea[0]) {
                bestArea[0] = area;
                best[0] = view;
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                findContent(root, group.getChildAt(i), toolbar,
                        depth + 1, best, bestArea, candidates);
            }
        }
    }

    private static void clearBackground(View view) {
        if (!clearedBackgrounds.containsKey(view)) {
            clearedBackgrounds.put(view, view.getBackground());
        }
        if (view.getBackground() != null) {
            view.setBackground(null);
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
        View target = glassTargetRef.get();
        if (target != null && glassDrawable != null
                && target.getBackground() == glassDrawable) {
            target.setBackground(glassOriginalBackground);
        }
        if (glassDrawable != null) {
            glassDrawable.setSource(null);
        }
        View chipsTarget = chipsTargetRef.get();
        if (chipsTarget != null && chipsDrawable != null
                && chipsTarget.getBackground() == chipsDrawable) {
            chipsTarget.setBackground(chipsOriginalBackground);
        }
        if (chipsDrawable != null) {
            chipsDrawable.setSource(null);
        }
        chipsTargetRef = new WeakReference<>(null);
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
        out.append("contentSearch=").append(contentSearchNote).append('\n');
        View glassTarget = glassTargetRef.get();
        out.append("glassTarget=").append(glassTarget == null ? "none"
                : glassTarget.getClass().getSimpleName())
                .append(" background=").append(glassTarget == null
                        || glassTarget.getBackground() == null ? "null"
                        : glassTarget.getBackground().getClass().getSimpleName())
                .append(" isGlassDrawable=").append(glassTarget != null
                        && glassTarget.getBackground() == glassDrawable)
                .append('\n');
        if (glassDrawable != null) {
            out.append("backdropFailed=").append(glassDrawable.isBackdropFailed())
                    .append(" hasSource=").append(glassDrawable.hasSource())
                    .append(" shift=").append(shiftAmount).append('\n');
        }
        // Parent chain of the toolbar, with child index and elevation,
        // so z-order questions are answerable from the dump alone.
        if (toolbar != null) {
            out.append("toolbar parents:\n");
            View child = toolbar;
            for (ViewParent parent = toolbar.getParent(); parent instanceof View parentView;
                    parent = parentView.getParent()) {
                out.append("  ").append(parentView.getClass().getName())
                        .append(" childIndex=")
                        .append(parentView instanceof ViewGroup group
                                ? group.indexOfChild(child) + "/" + group.getChildCount()
                                : "?")
                        .append(" elevation=").append(parentView.getElevation())
                        .append(" bg=").append(parentView.getBackground() == null
                                ? "null"
                                : parentView.getBackground().getClass().getSimpleName())
                        .append('\n');
                child = parentView;
            }
        }
        out.append("chips=").append(chipsNote)
                .append(" tintAlphaLight=72/48 tintAlphaDark=95/72")
                .append(" blurFloorDp=18 offsetBackdrop=true\n");
        out.append("chips=").append(chipsNote)
                .append(" tintAlphaLight=72/48 tintAlphaDark=95/72")
                .append(" blurFloorDp=18 offsetBackdrop=true\n");
        View shifted = shiftedRef.get();
        out.append("shiftedContent=").append(shifted == null ? "none"
                : shifted.getClass().getName()).append('\n');
        if (shifted != null) {
            appendView(out, shifted, 0);
        }
        if (STICKY_HEADER != 0) {
            View sticky = container.getRootView().findViewById(STICKY_HEADER);
            out.append("sticky=").append(sticky == null ? "none"
                    : sticky.getClass().getSimpleName()).append('\n');
        }

        out.append("\n== root hierarchy (shallow) ==\n");
        nodes[0] = 0;
        appendHierarchy(out, container.getRootView(), 0, nodes);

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
