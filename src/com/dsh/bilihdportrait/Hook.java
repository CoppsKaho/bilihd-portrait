package com.dsh.bilihdportrait;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.ViewStub;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.Window;
import android.view.WindowManager;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.WeakHashMap;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * "Phone-like" orientation for Bilibili HD (tv.danmaku.bilibilihd):
 * every screen is locked to portrait; only a fullscreen video is allowed to
 * rotate to landscape.
 *
 * The app has three independent player implementations in 2.0.1:
 *   - UGC video : com.bilibili.ship.theseus...screenstate.TheseusScreenStateService
 *                 -> d$ScreenState.a() returns the requested orientation
 *   - Bangumi   : com.bilibili.bangumi...playerV2.screenstate
 *                 -> c$b.a() returns the requested orientation
 *   - Live/Mall : RoomOrientationViewModel / MallVDScreenStateService
 *
 * UGC and Bangumi expose an explicit isFullscreen flag on their ScreenState
 * object, so we rewrite ScreenState.a() to PORTRAIT normally and
 * SENSOR_LANDSCAPE in fullscreen. The global Activity hook then enforces
 * portrait for everything else (main page, search, dynamic, web, dialogs...).
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TARGET_PACKAGE = "tv.danmaku.bilibilihd";
    private static final String TAG = "BiliHD-Portrait: ";

    private static final int PORTRAIT = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
    private static final int SENSOR_LANDSCAPE =
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;

    private static final String UGC_ACTIVITY =
            "com.bilibili.ship.theseus.hd.detail.HDUnitedBizDetailsActivity";
    private static final String UGC_PLAYLIST_ACTIVITY =
            "com.bilibili.ship.theseus.playlist.HDUnitedPlaylistActivity";
    private static final String BANGUMI_ACTIVITY =
            "com.bilibili.bangumi.ui.page.detail.BangumiDetailActivityV3";
    private static final String LIVE_ACTIVITY =
            "com.bilibili.bililive.room.ui.roomv3.LiveRoomActivityV3";
    private static final String LIVE_TRANSLUCENT_ACTIVITY =
            "com.bilibili.bililive.room.ui.roomv3.LiveRoomTranslucentActivity";
    private static final String MALL_VIDEO_ACTIVITY =
            "com.mall.videodetail.vd.all.MallVideoDetailActivity";
    private static final String UGC_VIDEO_ACTIVITY =
            "com.bilibili.ship.theseus.hd.detail.HDUnitedBizDetailsActivity";

    /* IDs from theseus_hd_united_video_details (Bilibili HD 2.0.1). */
    private static final int VIDEO_PLAYER_PANE_ID = 0x7f090978;
    private static final int VIDEO_CONTENT_PANE_ID = 0x7f090931;
    private static final int VIDEO_FULLSCREEN_BACK_ID = 0x7f090348;

    /* IDs from bili_app_fragment_hd_mine (Bilibili HD 2.0.1). */
    private static final int MINE_LEFT_PANE_ID = 0x7f09143c;
    private static final int MINE_DIVIDER_ID = 0x7f091444;
    private static final int MINE_RIGHT_PANE_ID = 0x7f09143b;

    /* Live room right-side "more live" recommendation panel. */
    private static final String LIVE_ROOM_ACTIVITY =
            "com.bilibili.bililive.room.ui.roomv3.LiveRoomActivityV3";
    private static final String LIVE_ROOM_TRANSLUCENT_ACTIVITY =
            "com.bilibili.bililive.room.ui.roomv3.LiveRoomTranslucentActivity";
    private static final int LIVE_RECOMMEND_ID = 0x7f091426;

    /* Dynamic tab: fixed left live-avatar rail + over-padded feed. */
    private static final int DYNAMIC_RAIL_ID = 0x7f093d4d;
    private static final int DYNAMIC_FEED_ID = 0x7f090dbd;
    private static final int DYNAMIC_DIVIDER_ID = 0x7f092e25;

    /* BiliMainSearchActivity input bar. */
    private static final String SEARCH_ACTIVITY =
            "com.bilibili.search.main.BiliMainSearchActivity";
    private static final String SEARCH_ROUTER_ACTIVITY =
            "com.bilibili.search.BiliMainSearchActivityForRouter";
    private static final int SEARCH_INPUT_OUTER_ID = 0x7f092ff5;
    private static final int SEARCH_INPUT_BAR_ID = 0x7f092fd5;
    private static final int SEARCH_INPUT_TEXT_ID = 0x7f092fd2;
    private static final int SEARCH_DISCOVER_LIST_ID = 0x7f092fe5;
    private static final int LIVE_RECOMMEND_LAYOUT = 0x7f0c097f;
    private static final String LIVE_RECOMMEND_TAG = "bilihd_hide_live_recommend";

    private static volatile boolean sUgcFullscreen = false;
    private static volatile WeakReference<Activity> sVideoActivity =
            new WeakReference<>(null);
    private static volatile boolean sVideoFullscreenUi = false;
    private static final WeakHashMap<View, Boolean> sMineExpanded = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> sTopIconsMoved = new WeakHashMap<>();
    private static volatile boolean sBangumiFullscreen = false;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || !TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }

        hookPegasusSpan(lpparam.classLoader);
        hookLiveRecommendStub();
        hookOrientationSetter();
        hookActivityLifecycle();
        hookScreenState(lpparam.classLoader,
                "com.bilibili.ship.theseus.united.page.screenstate.d$ScreenState", 1);
        hookScreenState(lpparam.classLoader,
                "com.bilibili.bangumi.ui.page.detail.playerV2.screenstate.c$b", 2);

        XposedBridge.log(TAG + "hooks installed");
    }


    /**
     * The HD APK hard-codes isHDApp=true, which makes the shared phone/tablet
     * UI pick its 4-column tablet layout. Force the phone branch (2 columns)
     * and keep a span-count fallback in case a page caches it early.
     */
    private static void hookHdLayoutFlag(ClassLoader loader) {
        try {
            Class<?> companion = XposedHelpers.findClass(
                    "tv.danmaku.android.util.AppBuildConfig$Companion", loader);
            XC_MethodHook falseHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            };
            XposedHelpers.findAndHookMethod(companion, "isHDApp", Context.class, falseHook);
            XposedHelpers.findAndHookMethod(companion, "isHDApp", falseHook);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "isHDApp hook failed");
            XposedBridge.log(t);
        }

        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.bilibili.app.comm.list.common.utils.ListDeviceInfoKt", loader);
            XposedHelpers.findAndHookMethod(clazz, "a", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.FALSE);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "ListDeviceInfoKt hook failed");
        }

        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.bilibili.pegasus.ext.PegasusExtKt", loader);
            XposedHelpers.findAndHookMethod(clazz, "b", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    param.setResult(2);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "PegasusExtKt hook failed");
        }
    }


    /** Keep the home feed at the phone 2-column span without touching isHDApp. */
    private static void hookPegasusSpan(ClassLoader loader) {
        try {
            Class<?> clazz = XposedHelpers.findClass(
                    "com.bilibili.pegasus.ext.PegasusExtKt", loader);
            XposedHelpers.findAndHookMethod(clazz, "b", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    param.setResult(2);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "PegasusExtKt hook failed");
        }
    }

    private static void hookOrientationSetter() {
        try {
            XposedHelpers.findAndHookMethod(
                    Activity.class,
                    "setRequestedOrientation",
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (activity == null) {
                                return;
                            }
                            int requested = (Integer) param.args[0];
                            String name = activity.getClass().getName();

                            // HD 的视频详情默认是左右分栏（右侧固定宽），
                            // 竖屏时把播放器铺满上方，由 applyVideoPortraitLayout
                            // 把内容面板移到下方；全屏时仍允许横屏。
                            if (UGC_VIDEO_ACTIVITY.equals(name)) {
                                if (isPortraitRequest(requested)) {
                                    param.args[0] = PORTRAIT;
                                } else if (requested == 2 || requested == 4
                                        || requested == 6) {
                                    // 全屏按钮通常显式请求横屏，直接放行；
                                    // 详情页启动不会用这些值。
                                    param.args[0] = requested;
                                } else {
                                    boolean full = sUgcFullscreen
                                            || isWindowFullscreen(activity);
                                    param.args[0] = full
                                            ? SENSOR_LANDSCAPE : PORTRAIT;
                                }
                                return;
                            }

                            boolean fullscreen = isStateFullscreen(activity, name)
                                    || isLiveFullscreen(activity, name, requested);

                            if (!fullscreen) {
                                param.args[0] = PORTRAIT;
                            } else {
                                // Leave explicit portrait requests alone (used when
                                // leaving fullscreen), force landscape otherwise.
                                param.args[0] = isPortraitRequest(requested)
                                        ? PORTRAIT : SENSOR_LANDSCAPE;
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "setRequestedOrientation hook failed");
            XposedBridge.log(t);
        }
    }

    private static void hookActivityLifecycle() {
        XC_MethodHook readyHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                onActivityReady((Activity) param.thisObject);
            }
        };
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onCreate",
                    Bundle.class, readyHook);
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", readyHook);
            XposedHelpers.findAndHookMethod(Activity.class, "onConfigurationChanged",
                    Configuration.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Activity activity = (Activity) param.thisObject;
                            if (activity != null
                                    && UGC_VIDEO_ACTIVITY.equals(
                                            activity.getClass().getName())
                                    && !sUgcFullscreen
                                    && !sVideoFullscreenUi
                                    && !isWindowFullscreen(activity)) {
                                applyVideoPortraitLayout(activity);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "lifecycle hooks failed");
            XposedBridge.log(t);
        }
    }

    private static void onActivityReady(Activity activity) {
        if (activity == null) {
            return;
        }
        String name = activity.getClass().getName();

        if ("tv.danmaku.bili.MainActivityV2".equals(name)) {
            installMineLayoutListener(activity);
        }
        if (SEARCH_ACTIVITY.equals(name) || SEARCH_ROUTER_ACTIVITY.equals(name)
                || name.contains("Search")) {
            showSearchInputBar(activity);
        }
        if (LIVE_ROOM_ACTIVITY.equals(name)
                || LIVE_ROOM_TRANSLUCENT_ACTIVITY.equals(name)) {
            installLiveRecommendHider(activity);
            try {
                activity.setRequestedOrientation(PORTRAIT);
            } catch (Throwable ignored) {
            }
            applyLiveVideoScale(activity);
            return;
        }

        if (UGC_VIDEO_ACTIVITY.equals(name)) {
            sVideoActivity = new WeakReference<>(activity);
            installVideoFullscreenListener(activity);
            if (!sUgcFullscreen && !sVideoFullscreenUi
                    && !isWindowFullscreen(activity)) {
                applyVideoPortraitLayout(activity);
            }
            return;
        }

        if (isStateFullscreen(activity, name)) {
            return; // player is already fullscreen; its own code sets landscape
        }
        if (isLiveFullscreen(activity, name, -1)) {
            return; // live/mall already immersive
        }
        try {
            activity.setRequestedOrientation(PORTRAIT);
        } catch (Throwable ignored) {
        }
    }




    private static void hookLiveRecommendStub() {
        try {
            XposedHelpers.findAndHookMethod(ViewStub.class, "inflate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                ViewStub stub = (ViewStub) param.thisObject;
                                if (stub.getLayoutResource() != LIVE_RECOMMEND_LAYOUT) {
                                    return;
                                }
                                Object result = param.getResult();
                                if (result instanceof View) {
                                    View view = (View) result;
                                    view.setTag(LIVE_RECOMMEND_TAG);
                                    view.setVisibility(View.GONE);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "live recommend stub hook failed");
        }
    }

    private static void installLiveRecommendHider(final Activity activity) {
        final View decor = activity.getWindow().getDecorView();
        if (decor == null || decor.getTag() != null) {
            return;
        }
        decor.setTag("bilihd_live_hider");
        decor.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        hideLiveRecommend(decor);
                    }
                });
    }

    private static void hideLiveRecommend(View decor) {
        View stub = decor.findViewById(LIVE_RECOMMEND_ID);
        if (stub != null && stub.getVisibility() != View.GONE) {
            stub.setVisibility(View.GONE);
        }
        View inflated = decor.findViewWithTag(LIVE_RECOMMEND_TAG);
        if (inflated != null && inflated.getVisibility() != View.GONE) {
            inflated.setVisibility(View.GONE);
        }
    }


    /** Shrink only the live video layer, keeping chat/buttons at normal size. */
    private static void applyLiveVideoScale(final Activity activity) {
        try {
            View content = activity.findViewById(android.R.id.content);
            if (!(content instanceof ViewGroup)) {
                return;
            }
            final View root = content;
            root.post(new Runnable() {
                @Override
                public void run() {
                    View video = findLiveVideoView(root);
                    if (video == null) {
                        return;
                    }
                    View target = video;
                    if (video.getParent() instanceof ViewGroup) {
                        ViewGroup parent = (ViewGroup) video.getParent();
                        String name = parent.getClass().getName();
                        if (name.contains("Player") || name.contains("Render")
                                || name.contains("Container")
                                || parent.getChildCount() == 1) {
                            target = parent;
                        }
                    }
                    if (!(target.getParent() instanceof View)) {
                        return;
                    }
                    View parent = (View) target.getParent();
                    int parentWidth = parent.getWidth();
                    int parentHeight = parent.getHeight();
                    if (parentWidth <= 0 || parentHeight <= 0) {
                        return;
                    }
                    int width = Math.round(parentWidth * 0.82f);
                    int height = Math.round(width * 9f / 16f);
                    if (height > Math.round(parentHeight * 0.82f)) {
                        height = Math.round(parentHeight * 0.82f);
                    }
                    ViewGroup.LayoutParams params = target.getLayoutParams();
                    params.width = width;
                    params.height = height;
                    if (params instanceof FrameLayout.LayoutParams) {
                        ((FrameLayout.LayoutParams) params).gravity = Gravity.CENTER;
                    }
                    target.setLayoutParams(params);
                    target.setTranslationX(0f);
                    target.setTranslationY(0f);
                    if (!(params instanceof FrameLayout.LayoutParams)) {
                        target.setX((parentWidth - width) / 2f);
                        target.setY((parentHeight - height) / 2f);
                    }
                    target.requestLayout();
                    final View centerTarget = target;
                    final View centerRoot = root;
                    target.post(new Runnable() {
                        @Override
                        public void run() {
                            int[] targetLoc = new int[2];
                            int[] rootLoc = new int[2];
                            centerTarget.getLocationOnScreen(targetLoc);
                            centerRoot.getLocationOnScreen(rootLoc);
                            int desired = rootLoc[1]
                                    + (centerRoot.getHeight()
                                    - centerTarget.getHeight()) / 2;
                            centerTarget.setTranslationY(centerTarget.getTranslationY()
                                    + desired - targetLoc[1]);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "live container resize failed");
        }
    }

    private static View findLiveVideoView(View root) {
        View surface = findLargestVideoSurface(root);
        if (surface != null) {
            return surface;
        }
        return findLargestByClassName(root, "PlayerContainer");
    }

    private static View findLargestVideoSurface(View view) {
        View best = null;
        long bestArea = 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findLargestVideoSurface(group.getChildAt(i));
                if (found != null) {
                    long area = (long) found.getWidth() * found.getHeight();
                    if (area > bestArea) {
                        bestArea = area;
                        best = found;
                    }
                }
            }
        }
        if (view.isShown() && view.getWidth() > 0 && view.getHeight() > 0
                && (view instanceof SurfaceView || view instanceof TextureView)) {
            long area = (long) view.getWidth() * view.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = view;
            }
        }
        return best;
    }

    private static View findLargestByClassName(View view, String classNamePart) {
        View best = null;
        long bestArea = 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findLargestByClassName(group.getChildAt(i), classNamePart);
                if (found != null) {
                    long area = (long) found.getWidth() * found.getHeight();
                    if (area > bestArea) {
                        bestArea = area;
                        best = found;
                    }
                }
            }
        }
        if (view.isShown() && view.getWidth() > 0 && view.getHeight() > 0
                && view.getClass().getName().contains(classNamePart)) {
            long area = (long) view.getWidth() * view.getHeight();
            if (area > bestArea) {
                bestArea = area;
                best = view;
            }
        }
        return best;
    }


    private static void showSearchInputBar(final Activity activity) {
        fixSearchInputBar(activity);
        fixSearchDiscoverList(activity);
        final View decor = activity.getWindow().getDecorView();
        if (decor != null) {
            Runnable again = new Runnable() {
                @Override
                public void run() {
                    fixSearchInputBar(activity);
                    fixSearchDiscoverList(activity);
                    View outer = activity.findViewById(SEARCH_INPUT_OUTER_ID);
                    if (outer != null) {
                        outer.bringToFront();
                    }
                }
            };
            decor.postDelayed(again, 350);
            decor.postDelayed(again, 900);
        }
        if (decor != null && decor.getTag() == null) {
            decor.setTag("bilihd_search_listener");
            decor.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override
                        public void onGlobalLayout() {
                            fixSearchInputBar(activity);
                            fixSearchDiscoverList(activity);
                        }
                    });
        }
    }

    private static void fixSearchInputBar(Activity activity) {
        try {
            View outer = activity.findViewById(SEARCH_INPUT_OUTER_ID);
            if (outer != null) {
                outer.setVisibility(View.VISIBLE);
                outer.setAlpha(1f);
                outer.setTranslationY(0f);
                ViewGroup.LayoutParams params = outer.getLayoutParams();
                int height = (int) (50 * activity.getResources()
                        .getDisplayMetrics().density);
                if (params.height != height) {
                    params.height = height;
                    outer.setLayoutParams(params);
                }
                outer.setBackgroundColor(0xFFFFFFFF);
            }
            View bar = activity.findViewById(SEARCH_INPUT_BAR_ID);
            if (bar != null) {
                bar.setVisibility(View.VISIBLE);
                bar.setAlpha(1f);
                bar.setTranslationY(0f);
                ViewGroup.LayoutParams params = bar.getLayoutParams();
                int height = (int) (38 * activity.getResources()
                        .getDisplayMetrics().density);
                if (params.height != height) {
                    params.height = height;
                    bar.setLayoutParams(params);
                }
                bar.setBackgroundColor(0xFFF2F2F2);
            }
            View input = activity.findViewById(SEARCH_INPUT_TEXT_ID);
            if (input == null) {
                input = findViewByClass(activity.getWindow().getDecorView(),
                        "OgvSearchView", 0, 2000);
            }
            if (input != null) {
                revealViewAndParents(input);
                input.setAlpha(1f);
                input.setFocusable(true);
                input.setFocusableInTouchMode(true);
                input.setClickable(true);
                input.setEnabled(true);
                promoteSearchInput(activity, input);
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + "search input fix failed");
        }
    }


    private static void revealViewAndParents(View view) {
        View current = view;
        while (current != null) {
            current.setVisibility(View.VISIBLE);
            current.setAlpha(1f);
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
    }


    private static void promoteSearchInput(Activity activity, View input) {
        try {
            if (input.isShown() && input.getHeight() > 0) {
                return;
            }
            View decor = activity.getWindow().getDecorView();
            if (!(decor instanceof ViewGroup)
                    || decor.findViewWithTag("bilihd_search_promoted") != null) {
                return;
            }
            android.view.ViewParent parent = input.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(input);
            }
            FrameLayout box = new FrameLayout(activity);
            box.setTag("bilihd_search_promoted");
            GradientDrawable background = new GradientDrawable();
            background.setColor(0xFFF2F2F2);
            background.setCornerRadius(24 * activity.getResources()
                    .getDisplayMetrics().density);
            box.setBackground(background);
            box.setElevation(8f);

            int density = (int) activity.getResources().getDisplayMetrics().density;
            int statusBar = 0;
            int resId = activity.getResources().getIdentifier(
                    "status_bar_height", "dimen", "android");
            if (resId > 0) {
                statusBar = activity.getResources().getDimensionPixelSize(resId);
            }
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    48 * density);
            params.gravity = Gravity.TOP | Gravity.START;
            params.leftMargin = 12 * density;
            params.rightMargin = 84 * density;
            params.topMargin = statusBar + 8 * density;
            ((ViewGroup) decor).addView(box, params);
            box.addView(input, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            input.setPadding(12 * density, 0, 12 * density, 0);
            input.setBackgroundColor(0x00000000);
            if (input instanceof TextView) {
                ((TextView) input).setHintTextColor(0xFF666666);
                ((TextView) input).setTextColor(0xFF222222);
            }
            input.setVisibility(View.VISIBLE);
            input.setAlpha(1f);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "promote search input failed");
        }
    }

    private static void fixSearchDiscoverList(Activity activity) {
        try {
            View view = activity.findViewById(SEARCH_DISCOVER_LIST_ID);
            if (view == null) {
                return;
            }
            ClassLoader loader = view.getClass().getClassLoader();
            Class<?> rv = Class.forName("androidx.recyclerview.widget.RecyclerView",
                    false, loader);
            Class<?> lm = Class.forName("androidx.recyclerview.widget.RecyclerView$LayoutManager",
                    false, loader);
            if (!rv.isInstance(view)) {
                return;
            }
            Object current = rv.getMethod("getLayoutManager").invoke(view);
            if (current != null
                    && current.getClass().getName().contains("LinearLayoutManager")) {
                return;
            }
            Class<?> linear = Class.forName(
                    "androidx.recyclerview.widget.LinearLayoutManager", false, loader);
            Object manager = linear.getConstructor(android.content.Context.class)
                    .newInstance(activity);
            rv.getMethod("setLayoutManager", lm).invoke(view, manager);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "search discover layout fix failed");
        }
    }
    private static void installMineLayoutListener(final Activity activity) {
        final View decor = activity.getWindow().getDecorView();
        if (decor == null || decor.getTag() != null) {
            return;
        }
        decor.setTag("bilihd_mine_listener");
        decor.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        applyMineFullWidth(decor);
                        applyDynamicFullWidth(decor);
                        applyHomeTopBar(decor);
                    }
                });
    }



    private static void applyHomeTopBar(View decor) {
        hideTabChildren(decor, "HomePagerSlidingTabStrip");
        hideTabChildren(decor, "SecondaryPagerSlidingTabStrip");
        View search = findTopSearchBox(decor, 0, 500);
        if (search != null && search.getParent() instanceof View) {
            ((View) search.getParent()).setTranslationY(0f);
        }
        tightenTopRightIcons(decor);
    }

    private static void hideTabChildren(View view, String classPart) {
        if (view.getClass().getName().contains(classPart)) {
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    group.getChildAt(i).setVisibility(View.GONE);
                }
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                hideTabChildren(group.getChildAt(i), classPart);
            }
        }
    }

    private static void tightenTopRightIcons(View decor) {
        java.util.ArrayList<View> icons = new java.util.ArrayList<>();
        collectTopRightIcons(decor, icons);
        if (icons.size() < 2) {
            return;
        }
        java.util.Collections.sort(icons, new java.util.Comparator<View>() {
            @Override
            public int compare(View a, View b) {
                int[] la = new int[2];
                int[] lb = new int[2];
                a.getLocationOnScreen(la);
                b.getLocationOnScreen(lb);
                return Integer.compare(la[0], lb[0]);
            }
        });
        int density = (int) decor.getResources().getDisplayMetrics().density;
        for (int i = 0; i < icons.size() - 1; i++) {
            View icon = icons.get(i);
            if (sTopIconsMoved.containsKey(icon)) {
                continue;
            }
            sTopIconsMoved.put(icon, Boolean.TRUE);
            icon.setTranslationX(icon.getTranslationX()
                    + (i == 0 ? 24 * density : 12 * density));
        }
    }

    private static void collectTopRightIcons(View view, java.util.List<View> out) {
        if (view.getVisibility() != View.VISIBLE) {
            return;
        }
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        int screenWidth = view.getResources().getDisplayMetrics().widthPixels;
        if (loc[1] < 400 && loc[0] > screenWidth * 0.65
                && view.isClickable() && view.getContentDescription() != null
                && view.getWidth() > 0
                && view.getWidth() < screenWidth / 4) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectTopRightIcons(group.getChildAt(i), out);
            }
        }
    }

    private static View findViewByClass(View view, String classPart,
                                        int minTop, int maxTop) {
        if (view.getVisibility() == View.VISIBLE
                && view.getTop() >= minTop && view.getTop() <= maxTop
                && view.getClass().getName().contains(classPart)) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findViewByClass(group.getChildAt(i), classPart,
                        minTop, maxTop);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static View findTopSearchBox(View view, int minTop, int maxTop) {
        if (view.getVisibility() != View.VISIBLE || view.getTop() < minTop
                || view.getTop() > maxTop) {
            return null;
        }
        String name = view.getClass().getName();
        if ((name.contains("EditText") || name.contains("Search"))
                && view.getWidth() > view.getResources()
                .getDisplayMetrics().widthPixels / 3) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findTopSearchBox(group.getChildAt(i), minTop, maxTop);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void applyDynamicFullWidth(View decor) {
        View rail = decor.findViewById(DYNAMIC_RAIL_ID);
        View feed = decor.findViewById(DYNAMIC_FEED_ID);
        if (rail == null || feed == null) {
            return;
        }
        int density = (int) rail.getResources().getDisplayMetrics().density;
        int railWidth = 220 * density;
        ViewGroup.LayoutParams railParams = rail.getLayoutParams();
        if (railParams.width != railWidth) {
            railParams.width = railWidth;
            rail.setLayoutParams(railParams);
        }
        // Pull the rail to the physical left edge.
        rail.setTranslationX(-rail.getLeft());
        int pad = 12 * density;
        int left = railWidth + pad;
        if (feed.getPaddingStart() != left || feed.getPaddingEnd() != pad) {
            feed.setPaddingRelative(left, feed.getPaddingTop(),
                    pad, feed.getPaddingBottom());
        }
    }

    private static void applyMineFullWidth(View decor) {
        View left = decor.findViewById(MINE_LEFT_PANE_ID);
        View divider = decor.findViewById(MINE_DIVIDER_ID);
        View right = decor.findViewById(MINE_RIGHT_PANE_ID);
        if (left == null || right == null) {
            return;
        }
        TextView toggle = (TextView) right.findViewWithTag("bilihd_mine_toggle");
        if (toggle == null) {
            toggle = createMineToggle((ViewGroup) right);
            if (toggle == null) {
                return;
            }
            sMineExpanded.put(right, Boolean.FALSE);
        }
        toggle.setVisibility(View.VISIBLE);

        Boolean expanded = sMineExpanded.get(right);
        boolean wantExpanded = expanded != null && expanded.booleanValue();
        String state = wantExpanded ? "bilihd_open" : "bilihd_closed";
        if (state.equals(left.getTag())) {
            return;
        }
        left.setTag(state);
        applyMineState(left, divider, right, wantExpanded);
        toggle.setText(wantExpanded ? "收起" : "侧栏");
    }

    private static TextView createMineToggle(final ViewGroup parent) {
        final TextView toggle = new TextView(parent.getContext());
        toggle.setTag("bilihd_mine_toggle");
        toggle.setText("侧栏");
        toggle.setTextColor(0xFFFFFFFF);
        toggle.setTextSize(12);
        toggle.setGravity(Gravity.CENTER);
        int pad = (int) (8 * parent.getResources().getDisplayMetrics().density);
        toggle.setPadding(pad, pad * 2, pad, pad * 2);
        toggle.setBackgroundColor(0xCC202020);
        toggle.setElevation(8f);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.TOP | Gravity.START;
        int margin = (int) (8 * parent.getResources().getDisplayMetrics().density);
        params.leftMargin = margin;
        params.topMargin = margin;
        try {
            parent.addView(toggle, params);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "mine toggle add failed");
            return null;
        }
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                View root = parent.getRootView();
                View left = root.findViewById(MINE_LEFT_PANE_ID);
                View divider = root.findViewById(MINE_DIVIDER_ID);
                View right = root.findViewById(MINE_RIGHT_PANE_ID);
                if (left == null || right == null) {
                    return;
                }
                Boolean old = sMineExpanded.get(right);
                boolean next = old == null || !old.booleanValue();
                sMineExpanded.put(right, Boolean.valueOf(next));
                left.setTag(next ? "bilihd_open" : "bilihd_closed");
                applyMineState(left, divider, right, next);
                toggle.setText(next ? "收起" : "侧栏");
            }
        });
        return toggle;
    }

    private static void applyMineState(View left, View divider, View right,
                                       boolean expanded) {
        int paneWidth = (int) (210 * left.getResources()
                .getDisplayMetrics().density);
        ViewGroup.LayoutParams leftParams = left.getLayoutParams();
        ViewGroup.LayoutParams rightParams = right.getLayoutParams();
        if (expanded) {
            left.setVisibility(View.VISIBLE);
            if (divider != null) {
                divider.setVisibility(View.VISIBLE);
            }
            leftParams.width = paneWidth;
            leftParams.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (leftParams instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) leftParams).weight = 0f;
            }
            rightParams.width = 0;
            rightParams.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (rightParams instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) rightParams).weight = 1f;
            }
        } else {
            left.setVisibility(View.GONE);
            if (divider != null) {
                divider.setVisibility(View.GONE);
            }
            rightParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
            rightParams.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (rightParams instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) rightParams).weight = 0f;
            }
        }
        left.setLayoutParams(leftParams);
        right.setLayoutParams(rightParams);
        right.requestLayout();
    }


    private static void installVideoFullscreenListener(final Activity activity) {
        final View decor = activity.getWindow().getDecorView();
        if (decor == null || decor.getTag() != null) {
            return;
        }
        decor.setTag("bilihd_video_listener");
        decor.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        // 控件隐藏时 back 仍留在全屏布局里；用“是否存在”
                        // 判断全屏，不能用 isShown()。
                        View back = decor.findViewById(VIDEO_FULLSCREEN_BACK_ID);
                        boolean full = back != null;
                        if (full == sVideoFullscreenUi) {
                            return;
                        }
                        sVideoFullscreenUi = full;
                        try {
                            activity.setRequestedOrientation(full
                                    ? SENSOR_LANDSCAPE : PORTRAIT);
                        } catch (Throwable ignored) {
                        }
                        if (full) {
                            applyVideoFullscreenLayout(activity);
                        } else {
                            applyVideoPortraitLayout(activity);
                        }
                    }
                });
    }

    /**
     * Turn the HD split layout (player | content) into a portrait
     * player-on-top layout by rewriting the two ConstraintLayout children.
     *
     * player pane: full width, 16:9 height, pinned to top
     * content pane: full width, below player, fills the rest
     */

    private static void applyVideoFullscreenLayout(Activity activity) {
        try {
            View player = activity.findViewById(VIDEO_PLAYER_PANE_ID);
            if (player == null) {
                return;
            }
            ViewGroup.LayoutParams params = player.getLayoutParams();
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            setConstraint(params, "startToStart", 0);
            setConstraint(params, "endToEnd", 0);
            setConstraint(params, "topToTop", 0);
            setConstraint(params, "bottomToBottom", 0);
            setConstraint(params, "leftToRight", -1);
            setConstraint(params, "rightToLeft", -1);
            setConstraint(params, "horizontalWeight", 0f);
            player.setLayoutParams(params);
            player.requestLayout();
        } catch (Throwable t) {
            XposedBridge.log(TAG + "video fullscreen layout failed");
        }
    }

    private static void applyVideoPortraitLayout(Activity activity) {
        try {
        if (activity == null) {
            return;
        }
        final View player = activity.findViewById(VIDEO_PLAYER_PANE_ID);
        final View content = activity.findViewById(VIDEO_CONTENT_PANE_ID);
        if (player == null || content == null) {
            return;
        }

        DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int playerHeight = Math.round(metrics.widthPixels * 9f / 16f);

        ViewGroup.LayoutParams playerParams = player.getLayoutParams();
        playerParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
        playerParams.height = playerHeight;
        setConstraint(playerParams, "startToStart", 0);
        setConstraint(playerParams, "endToEnd", 0);
        setConstraint(playerParams, "topToTop", 0);
        setConstraint(playerParams, "bottomToBottom", -1);
        setConstraint(playerParams, "rightToLeft", -1);
        setConstraint(playerParams, "leftToRight", -1);
        setConstraint(playerParams, "horizontalWeight", 0f);
        player.setLayoutParams(playerParams);

        ViewGroup.LayoutParams contentParams = content.getLayoutParams();
        contentParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
        contentParams.height = 0; // ConstraintLayout MATCH_CONSTRAINT
        setConstraint(contentParams, "startToStart", 0);
        setConstraint(contentParams, "endToEnd", 0);
        setConstraint(contentParams, "topToTop", -1);
        setConstraint(contentParams, "topToBottom", VIDEO_PLAYER_PANE_ID);
        setConstraint(contentParams, "bottomToBottom", 0);
        setConstraint(contentParams, "leftToRight", -1);
        setConstraint(contentParams, "rightToLeft", -1);
        setConstraint(contentParams, "horizontalWeight", 0f);
        content.setLayoutParams(contentParams);

        View root = player.getParent() instanceof View ? (View) player.getParent() : null;
        if (root != null) {
            root.requestLayout();
        }
        player.requestLayout();
        content.requestLayout();
            } catch (Throwable t) {
            XposedBridge.log(TAG + "video portrait layout failed");
            XposedBridge.log(t);
        }
    }

    private static void setConstraint(ViewGroup.LayoutParams params,
                                      String name, int value) {
        try {
            Field field = params.getClass().getField(name);
            field.setInt(params, value);
        } catch (Throwable ignored) {
        }
    }

    private static void setConstraint(ViewGroup.LayoutParams params,
                                      String name, float value) {
        try {
            Field field = params.getClass().getField(name);
            field.setFloat(params, value);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Rewrites ScreenState.a() (the int passed to setRequestedOrientation).
     * owner: 1 = UGC, 2 = Bangumi.
     */
    private static void hookScreenState(ClassLoader loader, String className,
                                        final int owner) {
        try {
            Class<?> clazz = XposedHelpers.findClass(className, loader);
            XposedHelpers.findAndHookMethod(clazz, "a", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    boolean fullscreen = false;
                    try {
                        // ScreenState fields: a=isPortrait, b=isFullscreen, c=isReversed.
                        // The class is obfuscated; rely on the field, not the
                        // Kotlin getter name.
                        fullscreen = XposedHelpers.getBooleanField(param.thisObject, "b");
                    } catch (Throwable ignored) {
                    }
                    if (owner == 1) {
                        sUgcFullscreen = fullscreen;
                        final Activity video = sVideoActivity.get();
                        final boolean fs = fullscreen;
                        if (video != null) {
                            video.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        video.setRequestedOrientation(fs
                                                ? SENSOR_LANDSCAPE : PORTRAIT);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            });
                        }
                    } else {
                        sBangumiFullscreen = fullscreen;
                    }
                    param.setResult(fullscreen ? SENSOR_LANDSCAPE : PORTRAIT);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "could not hook " + className);
            XposedBridge.log(t);
        }
    }

    private static boolean isStateFullscreen(Activity activity, String name) {
        if (UGC_ACTIVITY.equals(name) || UGC_PLAYLIST_ACTIVITY.equals(name)) {
            return sUgcFullscreen;
        }
        if (BANGUMI_ACTIVITY.equals(name)) {
            return sBangumiFullscreen;
        }
        return false;
    }

    private static boolean isLiveFullscreen(Activity activity, String name, int requested) {
        if (!isLiveOrMall(name)) {
            return false;
        }
        if (requested >= 0 && isPortraitRequest(requested)) {
            return false;
        }
        return isWindowFullscreen(activity);
    }

    private static boolean isLiveOrMall(String name) {
        return LIVE_ACTIVITY.equals(name)
                || LIVE_TRANSLUCENT_ACTIVITY.equals(name)
                || MALL_VIDEO_ACTIVITY.equals(name);
    }

    private static boolean isPortraitRequest(int orientation) {
        return orientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                || orientation == ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
    }

    private static boolean isWindowFullscreen(Activity activity) {
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return false;
            }
            if ((window.getAttributes().flags
                    & WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0) {
                return true;
            }
            View decor = window.getDecorView();
            if (decor == null) {
                return false;
            }
            int flags = decor.getSystemUiVisibility();
            int mask = View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            return (flags & mask) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
