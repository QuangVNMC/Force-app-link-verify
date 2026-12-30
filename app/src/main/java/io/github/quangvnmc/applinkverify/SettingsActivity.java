package io.github.quangvnmc.applinkverify;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Rootless, AMOLED-black, Material-2-styled settings screen.
 *
 * No launcher entry; opened from LSPosed Manager "Module settings" or:
 * adb shell am start -n io.github.quangvnmc.applinkverify/.SettingsActivity
 */
public class SettingsActivity extends Activity {

    // Full AMOLED black base; Material 2 styling comes from the outlined field,
    // ripples, typography and tri-state ticks rather than gray surfaces/dividers.
    private static final int COLOR_BG = 0xFF000000;
    private static final int COLOR_HOST_ROW = 0xFF000000;
    private static final int COLOR_SEARCH_OUTLINE = 0xFF2C2C2C;
    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_TEXT_SECONDARY = 0xFFB0B0B0;
    private static final int COLOR_MUTED = 0xFF8A8A8A;

    private static final int TYPE_APP = 0;
    private static final int TYPE_HOST = 1;

    private static final String STATE_QUERY = "state_query";
    private static final String STATE_EXPANDED = "state_expanded";
    private static final String STATE_SEARCH_COLLAPSED = "state_search_collapsed";
    private static final String STATE_PRIORITY_COLLAPSED = "state_priority_collapsed";
    private static final String STATE_SCROLL_POSITION = "state_scroll_position";
    private static final String STATE_SCROLL_TOP = "state_scroll_top";

    private final Set<String> disabledPackages = new HashSet<>();
    private final Set<String> disabledHosts = new LinkedHashSet<>();
    private final Map<String, LinkedHashSet<String>> disabledAppHosts = new LinkedHashMap<>();
    private final Map<String, String> priorityLinks = new LinkedHashMap<>();
    private final Map<String, List<String>> hostOrder = new HashMap<>();
    private final Map<String, List<String>> searchHostOrder = new HashMap<>();
    private final Map<String, List<String>> priorityHostOrder = new HashMap<>();
    private final Set<String> duplicateHosts = new HashSet<>();
    private final Set<String> expandedPackages = new HashSet<>();
    private final Set<String> searchCollapsedPackages = new HashSet<>();
    private final Set<String> priorityCollapsedPackages = new HashSet<>();

    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> visibleApps = new ArrayList<>();
    private final List<RowItem> rows = new ArrayList<>();

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private AppAdapter adapter;
    private EditText appSearch;
    private TriStateCheckBox showSystemCheck;
    private TriStateCheckBox showPriorityCheck;
    private ListView listView;
    private BrowserRefreshIndicator refreshIndicator;
    private final Set<String> expandingPackages = new HashSet<>();
    private int accentColor;
    private String activeQuery = "";
    private boolean showSystemApps = false;
    private boolean showPriorityLinks = false;
    private boolean loaded = false;
    private boolean refreshing = false;
    private boolean refreshTracking = false;
    private boolean refreshArmed = false;
    private float refreshDownY = 0f;
    private int pendingScrollPosition = -1;
    private int pendingScrollTop = 0;

    private static final class AppEntry {
        final String label;
        final String packageName;
        final Drawable icon;
        final List<String> hosts;
        final boolean isSystem;
        final String identityText;
        String searchText;

        AppEntry(String label, String packageName, Drawable icon, List<String> hosts,
                boolean isSystem) {
            this.label = label;
            this.packageName = packageName;
            this.icon = icon;
            this.hosts = hosts;
            this.isSystem = isSystem;
            this.identityText = label.toLowerCase(Locale.US) + "\n"
                    + packageName.toLowerCase(Locale.US);
            updateSearchText(null);
        }

        void updateSearchText(Collection<String> extraHosts) {
            StringBuilder sb = new StringBuilder(identityText);
            for (String host : hosts) {
                sb.append('\n').append(host.toLowerCase(Locale.US));
            }
            if (extraHosts != null) {
                for (String host : extraHosts) {
                    if (host != null && !hosts.contains(host)) {
                        sb.append('\n').append(host.toLowerCase(Locale.US));
                    }
                }
            }
            this.searchText = sb.toString();
        }

        boolean matchesIdentity(String q) {
            return q.isEmpty() || identityText.contains(q);
        }

        List<String> matchingHosts(String q) {
            List<String> result = new ArrayList<>();
            if (q == null || q.isEmpty()) {
                return result;
            }
            for (String host : hosts) {
                if (host.toLowerCase(Locale.US).contains(q)) {
                    result.add(host);
                }
            }
            return result;
        }
    }

    private static final class RowItem {
        final int type;
        final AppEntry app;
        final String packageName;
        final String host;
        final boolean expanded;

        RowItem(int type, AppEntry app, String packageName, String host, boolean expanded) {
            this.type = type;
            this.app = app;
            this.packageName = packageName;
            this.host = host;
            this.expanded = expanded;
        }

        static RowItem app(AppEntry app, boolean expanded) {
            return new RowItem(TYPE_APP, app, null, null, expanded);
        }

        static RowItem host(String packageName, String host) {
            return new RowItem(TYPE_HOST, null, packageName, host, false);
        }

    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window window = getWindow();
        window.setStatusBarColor(COLOR_BG);
        window.setNavigationBarColor(COLOR_BG);
        accentColor = resolveMaterialAccent();

        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setFitsSystemWindows(true);

        // Material 2 app bar on AMOLED black.
        LinearLayout appBar = new LinearLayout(this);
        appBar.setOrientation(LinearLayout.VERTICAL);
        appBar.setBackgroundColor(COLOR_BG);
        appBar.setElevation(dp(4));
        appBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.addView(appBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText(getString(R.string.settings_title));
        title.setTextColor(COLOR_TEXT);
        title.setTextSize(20);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        appBar.addView(title);

        // Material 2 filled/outlined text field style.
        appSearch = new EditText(this);
        appSearch.setHint(getString(R.string.search_hint));
        appSearch.setHintTextColor(COLOR_MUTED);
        appSearch.setTextColor(COLOR_TEXT);
        appSearch.setTextSize(14);
        appSearch.setSingleLine(true);
        appSearch.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        appSearch.setBackground(searchFieldBackground(false));
        appSearch.setPadding(dp(14), dp(10), dp(14), dp(10));
        appSearch.setFocusable(true);
        appSearch.setFocusableInTouchMode(true);
        appSearch.setOnFocusChangeListener((v, hasFocus) ->
                v.setBackground(searchFieldBackground(hasFocus)));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        searchParams.setMargins(pad, dp(12), pad, dp(8));
        root.addView(appSearch, searchParams);
        appSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                filterApps(s == null ? "" : s.toString());
            }
        });

        showSystemApps = ConfigProvider.prefs(this).getBoolean("show_system", false);
        showSystemCheck = new TriStateCheckBox(this, accentColor);
        showSystemCheck.setText(getString(R.string.show_system_apps));
        showSystemCheck.setTextColor(COLOR_TEXT_SECONDARY);
        showSystemCheck.setTextSize(13);
        showSystemCheck.setChecked(showSystemApps);
        showSystemCheck.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams systemParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        systemParams.setMargins(dp(16), 0, dp(16), dp(4));
        root.addView(showSystemCheck, systemParams);
        showSystemCheck.setOnCheckedChangeListener((buttonView, isChecked) -> {
            showSystemApps = isChecked;
            ConfigProvider.prefs(getApplicationContext())
                    .edit().putBoolean("show_system", isChecked).apply();
            filterApps(appSearch.getText() == null ? "" : appSearch.getText().toString());
        });

        showPriorityLinks = ConfigProvider.prefs(this).getBoolean("show_priority_links", false);
        showPriorityCheck = new TriStateCheckBox(this, accentColor);
        showPriorityCheck.setText(getString(R.string.show_priority_links));
        showPriorityCheck.setTextColor(COLOR_TEXT_SECONDARY);
        showPriorityCheck.setTextSize(13);
        showPriorityCheck.setChecked(showPriorityLinks);
        showPriorityCheck.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams priorityModeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        priorityModeParams.setMargins(dp(16), 0, dp(16), dp(4));
        root.addView(showPriorityCheck, priorityModeParams);
        showPriorityCheck.setOnCheckedChangeListener((buttonView, isChecked) -> {
            showPriorityLinks = isChecked;
            ConfigProvider.prefs(getApplicationContext())
                    .edit().putBoolean("show_priority_links", isChecked).apply();
            priorityCollapsedPackages.clear();
            priorityHostOrder.clear();
            filterApps(appSearch.getText() == null ? "" : appSearch.getText().toString());
        });

        listView = new RefreshListView(this);
        listView.setBackgroundColor(COLOR_BG);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        listView.setVerticalScrollBarEnabled(false);
        adapter = new AppAdapter();
        listView.setAdapter(adapter);
        listView.setAlpha(0f);

        FrameLayout listContainer = new FrameLayout(this);
        listContainer.setBackgroundColor(COLOR_BG);
        listContainer.addView(listView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        refreshIndicator = new BrowserRefreshIndicator(this, accentColor);
        FrameLayout.LayoutParams indicatorParams = new FrameLayout.LayoutParams(
                dp(44), dp(44), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        listContainer.addView(refreshIndicator, indicatorParams);
        root.addView(listContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (savedInstanceState != null) {
            String savedQuery = savedInstanceState.getString(STATE_QUERY, "");
            if (!savedQuery.contentEquals(appSearch.getText())) {
                appSearch.setText(savedQuery);
            }
            ArrayList<String> savedExpanded =
                    savedInstanceState.getStringArrayList(STATE_EXPANDED);
            if (savedExpanded != null) {
                expandedPackages.addAll(savedExpanded);
            }
            ArrayList<String> savedSearchCollapsed =
                    savedInstanceState.getStringArrayList(STATE_SEARCH_COLLAPSED);
            if (savedSearchCollapsed != null) {
                searchCollapsedPackages.addAll(savedSearchCollapsed);
            }
            ArrayList<String> savedPriorityCollapsed =
                    savedInstanceState.getStringArrayList(STATE_PRIORITY_COLLAPSED);
            if (savedPriorityCollapsed != null) {
                priorityCollapsedPackages.addAll(savedPriorityCollapsed);
            }
            pendingScrollPosition = savedInstanceState.getInt(STATE_SCROLL_POSITION, -1);
            pendingScrollTop = savedInstanceState.getInt(STATE_SCROLL_TOP, 0);
        }

        setContentView(root);
        loadState();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_QUERY, appSearch == null || appSearch.getText() == null
                ? "" : appSearch.getText().toString());
        outState.putStringArrayList(STATE_EXPANDED, new ArrayList<>(expandedPackages));
        outState.putStringArrayList(STATE_SEARCH_COLLAPSED,
                new ArrayList<>(searchCollapsedPackages));
        outState.putStringArrayList(STATE_PRIORITY_COLLAPSED,
                new ArrayList<>(priorityCollapsedPackages));
        if (listView != null) {
            outState.putInt(STATE_SCROLL_POSITION, listView.getFirstVisiblePosition());
            View first = listView.getChildAt(0);
            outState.putInt(STATE_SCROLL_TOP, first == null ? 0 : first.getTop());
        }
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (refreshIndicator != null) {
            refreshIndicator.cancelAnimations();
        }
        if (listView != null) {
            listView.animate().cancel();
        }
        super.onDestroy();
        io.shutdown();
    }

    private int resolveMaterialAccent() {
        TypedValue value = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.colorAccent, value, true)) {
            if (value.resourceId != 0) {
                return getResources().getColor(value.resourceId, getTheme());
            }
            return value.data;
        }
        return Color.WHITE;
    }

    private GradientDrawable searchFieldBackground(boolean focused) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(COLOR_BG);
        drawable.setCornerRadius(dp(4));
        drawable.setStroke(dp(focused ? 2 : 1), focused ? accentColor : COLOR_SEARCH_OUTLINE);
        return drawable;
    }

    private Drawable ripple(int baseColor) {
        int rippleColor = (accentColor & 0x00FFFFFF) | 0x33000000;
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                new ColorDrawable(baseColor), null);
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private void animateListIn(boolean isRefresh) {
        if (listView == null) {
            return;
        }
        listView.animate().cancel();
        if (isRefresh) {
            listView.setTranslationY(0f);
            listView.setAlpha(0.6f);
            listView.animate()
                    .alpha(1f)
                    .setDuration(180)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } else {
            listView.setTranslationY(dp(4));
            listView.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    /**
     * Browser-style pull-to-refresh indicator: a circular refresh arrow that slides down
     * from the top of the list, rotates with the pull, and spins while refreshing.
     */
    private static final class BrowserRefreshIndicator extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();
        private final Path arrowPath = new Path();
        private final float density;
        private final float finalY;
        private final float hiddenY;
        private boolean spinning;
        private ObjectAnimator spinAnimator;

        BrowserRefreshIndicator(Context context, int accentColor) {
            super(context);
            density = context.getResources().getDisplayMetrics().density;
            finalY = 8f * density;
            hiddenY = -52f * density;
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(COLOR_BG);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(1.2f * density);
            ringPaint.setColor(COLOR_SEARCH_OUTLINE);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(2.4f * density);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            arcPaint.setColor(accentColor);
            arrowPaint.setStyle(Paint.Style.FILL);
            arrowPaint.setColor(accentColor);
            setVisibility(INVISIBLE);
            setTranslationY(hiddenY);
            setAlpha(0f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) {
                return;
            }
            float cx = w / 2f;
            float cy = h / 2f;
            float radius = Math.min(w, h) / 2f - density;
            canvas.drawCircle(cx, cy, radius, bgPaint);
            canvas.drawCircle(cx, cy, radius, ringPaint);

            float r = 9f * density;
            arcRect.set(cx - r, cy - r, cx + r, cy + r);
            float startAngle = 35f;
            float sweep = 275f;
            canvas.drawArc(arcRect, startAngle, sweep, false, arcPaint);

            double endRad = Math.toRadians(startAngle + sweep);
            float px = cx + (float) (r * Math.cos(endRad));
            float py = cy + (float) (r * Math.sin(endRad));
            double tangent = endRad + Math.PI / 2.0;
            float tx = (float) Math.cos(tangent);
            float ty = (float) Math.sin(tangent);
            float rx = (float) Math.cos(endRad);
            float ry = (float) Math.sin(endRad);
            float arrowLen = 4.2f * density;
            float arrowHalfWidth = 2.2f * density;
            float tipX = px + tx * arrowLen;
            float tipY = py + ty * arrowLen;
            float baseX = px - tx * arrowLen * 0.35f;
            float baseY = py - ty * arrowLen * 0.35f;
            arrowPath.reset();
            arrowPath.moveTo(tipX, tipY);
            arrowPath.lineTo(baseX + rx * arrowHalfWidth, baseY + ry * arrowHalfWidth);
            arrowPath.lineTo(baseX - rx * arrowHalfWidth, baseY - ry * arrowHalfWidth);
            arrowPath.close();
            canvas.drawPath(arrowPath, arrowPaint);
        }

        void showPull(float progress) {
            if (spinning) {
                return;
            }
            animate().cancel();
            if (progress <= 0f) {
                setVisibility(INVISIBLE);
                setTranslationY(hiddenY);
                setAlpha(0f);
                setScaleX(1f);
                setScaleY(1f);
                setRotation(0f);
                return;
            }
            float p = Math.min(1f, progress);
            setVisibility(VISIBLE);
            setAlpha(Math.min(1f, 0.15f + p * 0.85f));
            setTranslationY(hiddenY + (finalY - hiddenY) * p);
            float scale = 0.72f + 0.28f * p;
            setScaleX(scale);
            setScaleY(scale);
            setRotation(p * 270f);
        }

        void cancelPull() {
            if (spinning) {
                return;
            }
            animate().cancel();
            animate()
                    .translationY(hiddenY)
                    .alpha(0f)
                    .setDuration(160)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        if (!spinning) {
                            setVisibility(INVISIBLE);
                            setScaleX(1f);
                            setScaleY(1f);
                            setRotation(0f);
                        }
                    })
                    .start();
        }

        void startRefreshing() {
            if (spinning) {
                return;
            }
            spinning = true;
            animate().cancel();
            setVisibility(VISIBLE);
            animate()
                    .translationY(finalY)
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(140)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            float startRotation = getRotation();
            spinAnimator = ObjectAnimator.ofFloat(this, View.ROTATION,
                    startRotation, startRotation + 360f);
            spinAnimator.setDuration(750);
            spinAnimator.setInterpolator(new LinearInterpolator());
            spinAnimator.setRepeatCount(ValueAnimator.INFINITE);
            spinAnimator.start();
        }

        void stopRefreshing() {
            if (!spinning) {
                return;
            }
            spinning = false;
            if (spinAnimator != null) {
                spinAnimator.cancel();
                spinAnimator = null;
            }
            animate().cancel();
            animate()
                    .translationY(hiddenY)
                    .alpha(0f)
                    .scaleX(0.8f)
                    .scaleY(0.8f)
                    .setDuration(220)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> {
                        setVisibility(INVISIBLE);
                        setRotation(0f);
                    })
                    .start();
        }

        void cancelAnimations() {
            spinning = false;
            if (spinAnimator != null) {
                spinAnimator.cancel();
                spinAnimator = null;
            }
            animate().cancel();
            setVisibility(INVISIBLE);
            setRotation(0f);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (spinAnimator != null) {
                spinAnimator.cancel();
                spinAnimator = null;
            }
        }
    }

    /** ListView that observes raw touch events so pull-down-to-refresh works from child rows. */
    private final class RefreshListView extends ListView {
        RefreshListView(Context context) {
            super(context);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    refreshTracking = loaded && !refreshing && isListAtTop(this);
                    refreshArmed = false;
                    refreshDownY = event.getY();
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (refreshTracking && !refreshing && isListAtTop(this)) {
                        float dy = event.getY() - refreshDownY;
                        if (dy > 0f) {
                            float threshold = dp(96);
                            float progress = Math.min(1f, dy / threshold);
                            refreshArmed = dy >= threshold;
                            if (refreshIndicator != null) {
                                refreshIndicator.showPull(progress);
                            }
                        } else {
                            refreshArmed = false;
                            if (refreshIndicator != null) {
                                refreshIndicator.showPull(0f);
                            }
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (refreshTracking && refreshArmed && !refreshing) {
                        refreshTracking = false;
                        refreshArmed = false;
                        if (refreshIndicator != null) {
                            refreshIndicator.startRefreshing();
                        }
                        refreshApps();
                    } else {
                        if (refreshTracking && !refreshing && refreshIndicator != null) {
                            refreshIndicator.cancelPull();
                        }
                        refreshTracking = false;
                        refreshArmed = false;
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    if (refreshTracking && !refreshing && refreshIndicator != null) {
                        refreshIndicator.cancelPull();
                    }
                    refreshTracking = false;
                    refreshArmed = false;
                    break;
                default:
                    break;
            }
            return super.dispatchTouchEvent(event);
        }
    }

    private boolean isListAtTop(ListView listView) {
        if (listView == null) {
            return false;
        }
        if (listView.getFirstVisiblePosition() != 0) {
            return false;
        }
        if (listView.getChildCount() == 0) {
            return true;
        }
        return listView.getChildAt(0).getTop() >= listView.getPaddingTop();
    }

    private void loadState() {
        loadData(false);
    }

    private void refreshApps() {
        if (refreshing || !loaded) {
            return;
        }
        loadData(true);
    }

    private void loadData(final boolean isRefresh) {
        if (isRefresh) {
            refreshing = true;
            refreshTracking = false;
        }
        if (refreshIndicator != null) {
            refreshIndicator.startRefreshing();
        }
        io.execute(() -> {
            AppLinkConfig.Snapshot snapshot = AppLinkConfig.parse("");
            List<AppEntry> apps = new ArrayList<>();
            try {
                SharedPreferences prefs = ConfigProvider.prefs(getApplicationContext());
                String json = prefs.getString(ConfigProvider.KEY_JSON, "");
                snapshot = AppLinkConfig.parse(json);
                apps = loadInstalledApps();
            } catch (Throwable ignored) {
                // Fall through with the last fallback snapshot so the UI never gets stuck.
            }
            final AppLinkConfig.Snapshot resultSnapshot = snapshot;
            final List<AppEntry> resultApps = apps;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (isRefresh) {
                        refreshing = false;
                    }
                    return;
                }
                disabledPackages.clear();
                disabledPackages.addAll(resultSnapshot.disabledPackages);
                disabledHosts.clear();
                disabledHosts.addAll(resultSnapshot.disabledHosts);
                priorityLinks.clear();
                priorityLinks.putAll(resultSnapshot.priorityLinks);
                disabledAppHosts.clear();
                for (Map.Entry<String, Set<String>> entry
                        : resultSnapshot.disabledAppHosts.entrySet()) {
                    disabledAppHosts.put(entry.getKey(), new LinkedHashSet<>(entry.getValue()));
                }
                allApps.clear();
                allApps.addAll(resultApps);
                loaded = true;
                Map<String, Integer> hostAppCounts = new HashMap<>();
                Map<String, Set<String>> hostPackages = new HashMap<>();
                for (AppEntry app : allApps) {
                    for (String host : app.hosts) {
                        Integer count = hostAppCounts.get(host);
                        hostAppCounts.put(host, count == null ? 1 : count + 1);
                        Set<String> packages = hostPackages.get(host);
                        if (packages == null) {
                            packages = new HashSet<>();
                            hostPackages.put(host, packages);
                        }
                        packages.add(app.packageName);
                    }
                }
                duplicateHosts.clear();
                for (Map.Entry<String, Integer> entry : hostAppCounts.entrySet()) {
                    if (entry.getValue() > 1) {
                        duplicateHosts.add(entry.getKey());
                    }
                }
                if (!priorityLinks.isEmpty()) {
                    boolean priorityChanged = false;
                    Iterator<Map.Entry<String, String>> iterator =
                            priorityLinks.entrySet().iterator();
                    while (iterator.hasNext()) {
                        Map.Entry<String, String> entry = iterator.next();
                        Set<String> packages = hostPackages.get(entry.getKey());
                        if (!duplicateHosts.contains(entry.getKey())
                                || packages == null
                                || !packages.contains(entry.getValue())) {
                            iterator.remove();
                            priorityChanged = true;
                        }
                    }
                    if (priorityChanged) {
                        saveConfig();
                    }
                }
                for (AppEntry app : allApps) {
                    app.updateSearchText(disabledAppHosts.get(app.packageName));
                }
                // Sorting only happens on initial load and explicit pull-to-refresh.
                hostOrder.clear();
                searchHostOrder.clear();
                priorityHostOrder.clear();
                sortAllApps();
                filterApps(appSearch.getText() == null
                        ? "" : appSearch.getText().toString(), false);
                if (pendingScrollPosition >= 0) {
                    final int position = Math.min(pendingScrollPosition,
                            Math.max(0, rows.size() - 1));
                    final int top = pendingScrollTop;
                    pendingScrollPosition = -1;
                    listView.post(() -> listView.setSelectionFromTop(position, top));
                }
                if (refreshIndicator != null) {
                    refreshIndicator.stopRefreshing();
                }
                animateListIn(isRefresh);
                if (isRefresh) {
                    refreshing = false;
                }
            });
        });
    }

    /**
     * Loads every installed app whose manifest declares at least one http/https App Link
     * host (VIEW + DEFAULT + BROWSABLE). Apps without declared web hosts are omitted.
     */
    private List<AppEntry> loadInstalledApps() {
        PackageManager pm = getPackageManager();
        List<AppEntry> entries = new ArrayList<>();
        try {
            List<ApplicationInfo> installed = pm.getInstalledApplications(0);
            String self = getPackageName();
            for (ApplicationInfo info : installed) {
                if (info == null || info.packageName == null
                        || self.equals(info.packageName)) {
                    continue;
                }
                List<String> hosts;
                try {
                    hosts = ManifestHosts.readDeclaredHosts(info);
                } catch (Throwable t) {
                    continue;
                }
                if (hosts == null || hosts.isEmpty()) {
                    continue;
                }
                CharSequence rawLabel = info.loadLabel(pm);
                String label = rawLabel == null ? info.packageName : rawLabel.toString().trim();
                if (label.isEmpty()) {
                    label = info.packageName;
                }
                Drawable icon = null;
                try {
                    icon = info.loadIcon(pm);
                } catch (Throwable ignored) {
                }
                if (icon == null) {
                    try {
                        icon = pm.getDefaultActivityIcon();
                    } catch (Throwable ignored) {
                    }
                }
                boolean isSystem = (info.flags & (ApplicationInfo.FLAG_SYSTEM
                        | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                entries.add(new AppEntry(label, info.packageName, icon, hosts, isSystem));
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(entries, (a, b) -> a.label.compareToIgnoreCase(b.label));
        return entries;
    }

    private static String normalizeQuery(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        if (q.startsWith("http://")) {
            q = q.substring("http://".length());
        } else if (q.startsWith("https://")) {
            q = q.substring("https://".length());
        }
        // Drop path, query, fragment and port if a URL/authority was pasted.
        int cut = q.length();
        for (int i = 0; i < q.length(); i++) {
            char c = q.charAt(i);
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                cut = i;
                break;
            }
        }
        q = q.substring(0, cut);
        if (q.endsWith(".")) {
            q = q.substring(0, q.length() - 1);
        }
        return q;
    }

    private void filterApps(String query) {
        filterApps(query, true);
    }

    private void filterApps(String query, boolean clearSearchCollapsed) {
        String q = normalizeQuery(query);
        activeQuery = q;
        if (clearSearchCollapsed) {
            searchCollapsedPackages.clear();
            priorityCollapsedPackages.clear();
        }
        searchHostOrder.clear();
        priorityHostOrder.clear();
        visibleApps.clear();
        for (AppEntry entry : allApps) {
            if (!showSystemApps && entry.isSystem) {
                continue;
            }
            if (showPriorityLinks && !hasDuplicateHost(entry)) {
                continue;
            }
            if (q.isEmpty() || matchesFilterQuery(entry, q)) {
                visibleApps.add(entry);
            }
        }
        rebuildRows();
    }

    private boolean hasDuplicateHost(AppEntry entry) {
        for (String host : entry.hosts) {
            if (duplicateHosts.contains(host)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesFilterQuery(AppEntry entry, String q) {
        if (!showPriorityLinks) {
            return entry.searchText.contains(q);
        }
        if (entry.identityText.contains(q)) {
            return true;
        }
        for (String host : entry.hosts) {
            if (duplicateHosts.contains(host)
                    && host.toLowerCase(Locale.US).contains(q)) {
                return true;
            }
        }
        return false;
    }

    private boolean isHostSearchOnly(AppEntry app) {
        return !activeQuery.isEmpty()
                && !app.matchesIdentity(activeQuery)
                && !app.matchingHosts(activeQuery).isEmpty();
    }

    private AppEntry findApp(String packageName) {
        for (AppEntry entry : allApps) {
            if (entry.packageName.equals(packageName)) {
                return entry;
            }
        }
        return null;
    }

    private LinkedHashSet<String> knownHosts(String packageName) {
        LinkedHashSet<String> hosts = new LinkedHashSet<>();
        AppEntry app = findApp(packageName);
        if (app != null) {
            hosts.addAll(app.hosts);
        }
        LinkedHashSet<String> configured = disabledAppHosts.get(packageName);
        if (configured != null) {
            hosts.addAll(configured);
        }
        return hosts;
    }

    private boolean isHostDisabled(String packageName, String host) {
        if (disabledPackages.contains(packageName)) {
            return true;
        }
        LinkedHashSet<String> rules = disabledAppHosts.get(packageName);
        return rules != null && rules.contains(host);
    }

    /**
     * Checked = all links enabled, unchecked = all links disabled,
     * partial = some links enabled and some disabled.
     */
    private int appToggleState(String packageName) {
        if (disabledPackages.contains(packageName)) {
            return TriStateCheckBox.UNCHECKED;
        }
        LinkedHashSet<String> known = knownHosts(packageName);
        if (known.isEmpty()) {
            return TriStateCheckBox.CHECKED;
        }
        LinkedHashSet<String> rules = disabledAppHosts.get(packageName);
        if (rules == null || rules.isEmpty()) {
            return TriStateCheckBox.CHECKED;
        }
        int disabled = 0;
        for (String host : known) {
            if (rules.contains(host)) {
                disabled++;
            }
        }
        if (disabled == 0) {
            return TriStateCheckBox.CHECKED;
        }
        if (disabled >= known.size()) {
            return TriStateCheckBox.UNCHECKED;
        }
        return TriStateCheckBox.PARTIAL;
    }

    private boolean isAppSelected(String packageName) {
        return disabledPackages.contains(packageName)
                || (disabledAppHosts.get(packageName) != null
                && !disabledAppHosts.get(packageName).isEmpty());
    }

    private void sortAllApps() {
        Collections.sort(allApps, (a, b) -> {
            boolean sa = isAppSelected(a.packageName);
            boolean sb = isAppSelected(b.packageName);
            if (sa != sb) {
                return sa ? -1 : 1;
            }
            return a.label.compareToIgnoreCase(b.label);
        });
    }

    private List<String> sortHosts(String packageName, List<String> input) {
        List<String> sorted = new ArrayList<>(input);
        Collections.sort(sorted, (a, b) -> {
            boolean da = isHostDisabled(packageName, a);
            boolean db = isHostDisabled(packageName, b);
            if (da != db) {
                return da ? -1 : 1;
            }
            return a.compareToIgnoreCase(b);
        });
        return sorted;
    }

    private boolean isAppExpanded(AppEntry app) {
        if (showPriorityLinks) {
            return !priorityCollapsedPackages.contains(app.packageName);
        }
        if (isHostSearchOnly(app)) {
            return !searchCollapsedPackages.contains(app.packageName);
        }
        return expandedPackages.contains(app.packageName);
    }

    /**
     * Keeps host order stable for edits and submenu collapse. Order resets (disabled
     * first, then alphabetical) only on initial load and pull-to-refresh.
     */
    private List<String> orderedHostsFor(AppEntry app) {
        boolean hostSearch = isHostSearchOnly(app);
        LinkedHashSet<String> base = new LinkedHashSet<>();
        if (showPriorityLinks) {
            if (!activeQuery.isEmpty() && !app.matchesIdentity(activeQuery)) {
                for (String host : app.matchingHosts(activeQuery)) {
                    if (duplicateHosts.contains(host)) {
                        base.add(host);
                    }
                }
            } else {
                for (String host : app.hosts) {
                    if (duplicateHosts.contains(host)) {
                        base.add(host);
                    }
                }
            }
        } else if (hostSearch) {
            base.addAll(app.matchingHosts(activeQuery));
        } else {
            base.addAll(knownHosts(app.packageName));
        }
        Map<String, List<String>> orderMap = showPriorityLinks
                ? priorityHostOrder
                : (hostSearch ? searchHostOrder : hostOrder);
        List<String> ordered = new ArrayList<>();
        List<String> stored = orderMap.get(app.packageName);
        if (stored != null) {
            for (String host : stored) {
                if (base.remove(host)) {
                    ordered.add(host);
                }
            }
        }
        if (!base.isEmpty()) {
            ordered.addAll(sortHosts(app.packageName, new ArrayList<>(base)));
        }
        orderMap.put(app.packageName, new ArrayList<>(ordered));
        return ordered;
    }

    private void rebuildRows() {
        rows.clear();
        for (AppEntry app : visibleApps) {
            boolean expanded = isAppExpanded(app);
            rows.add(RowItem.app(app, expanded));
            if (!expanded) {
                continue;
            }
            for (String host : orderedHostsFor(app)) {
                rows.add(RowItem.host(app.packageName, host));
            }
        }
        if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    private void toggleRow(AppEntry app) {
        boolean wasExpanded = isAppExpanded(app);
        if (showPriorityLinks) {
            if (wasExpanded) {
                priorityCollapsedPackages.add(app.packageName);
            } else {
                priorityCollapsedPackages.remove(app.packageName);
            }
        } else if (isHostSearchOnly(app)) {
            if (wasExpanded) {
                searchCollapsedPackages.add(app.packageName);
            } else {
                searchCollapsedPackages.remove(app.packageName);
            }
        } else {
            if (wasExpanded) {
                expandedPackages.remove(app.packageName);
            } else {
                expandedPackages.add(app.packageName);
            }
        }
        if (wasExpanded) {
            expandingPackages.remove(app.packageName);
        } else {
            expandingPackages.add(app.packageName);
            final String pkg = app.packageName;
            ui.postDelayed(() -> expandingPackages.remove(pkg), 420);
        }
        rebuildRows();
    }

    private void setPackageEnabled(String packageName, boolean enabled) {
        if (!loaded) {
            return;
        }
        if (enabled) {
            disabledPackages.remove(packageName);
            disabledAppHosts.remove(packageName);
        } else {
            disabledPackages.add(packageName);
            disabledAppHosts.remove(packageName);
        }
        saveConfig();
        // Edits stay in place until the user refreshes the list.
        adapter.notifyDataSetChanged();
    }

    private boolean isPriority(String packageName, String host) {
        String normalized = AppLinkConfig.normalizeHost(host);
        String key = normalized != null ? normalized : host;
        return packageName != null && packageName.equals(priorityLinks.get(key));
    }

    private void setHostPriority(String packageName, String host, boolean priority) {
        if (!loaded) {
            return;
        }
        String normalized = AppLinkConfig.normalizeHost(host);
        String key = normalized != null ? normalized : host;
        if (priority) {
            priorityLinks.put(key, packageName);
        } else if (packageName != null && packageName.equals(priorityLinks.get(key))) {
            priorityLinks.remove(key);
        }
        saveConfig();
        adapter.notifyDataSetChanged();
    }

    private void setAppHostEnabled(String packageName, String host, boolean enabled) {
        if (!loaded) {
            return;
        }
        if (!enabled) {
            if (!disabledPackages.contains(packageName)) {
                LinkedHashSet<String> hosts = disabledAppHosts.get(packageName);
                if (hosts == null) {
                    hosts = new LinkedHashSet<>();
                    disabledAppHosts.put(packageName, hosts);
                }
                hosts.add(host);
                LinkedHashSet<String> known = knownHosts(packageName);
                if (!known.isEmpty() && hosts.containsAll(known)) {
                    disabledPackages.add(packageName);
                    disabledAppHosts.remove(packageName);
                }
            }
        } else {
            if (disabledPackages.remove(packageName)) {
                // Enabling one host in a fully disabled app leaves all other hosts disabled.
                LinkedHashSet<String> materialized = new LinkedHashSet<>(knownHosts(packageName));
                materialized.remove(host);
                if (materialized.isEmpty()) {
                    disabledAppHosts.remove(packageName);
                } else {
                    disabledAppHosts.put(packageName, materialized);
                }
            } else {
                LinkedHashSet<String> hosts = disabledAppHosts.get(packageName);
                if (hosts != null) {
                    hosts.remove(host);
                    if (hosts.isEmpty()) {
                        disabledAppHosts.remove(packageName);
                    }
                }
            }
        }
        saveConfig();
        // Submenu is open: update ticks in place without reordering rows.
        adapter.notifyDataSetChanged();
    }

    private void saveConfig() {
        if (!loaded) {
            return;
        }
        Set<String> packages = new HashSet<>(disabledPackages);
        Set<String> globalHosts = new LinkedHashSet<>(disabledHosts);
        Map<String, Set<String>> appHosts = new LinkedHashMap<>();
        for (Map.Entry<String, LinkedHashSet<String>> entry : disabledAppHosts.entrySet()) {
            if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                appHosts.put(entry.getKey(), new LinkedHashSet<>(entry.getValue()));
            }
        }
        String json = AppLinkConfig.toJson(packages, globalHosts, appHosts, priorityLinks);
        ConfigProvider.prefs(getApplicationContext())
                .edit().putString(ConfigProvider.KEY_JSON, json).apply();
    }

    private final class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).type;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowItem row = rows.get(position);
            if (row.type == TYPE_APP) {
                return getAppView(row.app, row.expanded, convertView);
            }
            return getHostView(row.packageName, row.host, convertView);
        }
    }

    private static final class AppRowHolder {
        final TextView label;
        final TextView pkg;
        final ImageView icon;
        final TriStateCheckBox enable;
        final TextView arrow;
        String boundPackage;
        int lastToggleState = -1;

        AppRowHolder(TextView label, TextView pkg, ImageView icon,
                TriStateCheckBox enable, TextView arrow) {
            this.label = label;
            this.pkg = pkg;
            this.icon = icon;
            this.enable = enable;
            this.arrow = arrow;
        }
    }

    private View getAppView(final AppEntry entry, final boolean expanded, View convertView) {
        LinearLayout row;
        AppRowHolder holder;
        if (convertView instanceof LinearLayout && convertView.getTag() instanceof AppRowHolder) {
            row = (LinearLayout) convertView;
            holder = (AppRowHolder) convertView.getTag();
        } else {
            row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(8), dp(8), dp(8));
            row.setBackground(ripple(COLOR_BG));

            // Left: app icon, Material 2 list item sizing (40dp).
            ImageView icon = new ImageView(this);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                    dp(40), dp(40));
            iconParams.setMargins(0, 0, dp(16), 0);
            row.addView(icon, iconParams);

            LinearLayout textColumn = new LinearLayout(this);
            textColumn.setOrientation(LinearLayout.VERTICAL);
            TextView label = new TextView(this);
            label.setTextColor(COLOR_TEXT);
            label.setTextSize(16);
            label.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            TextView pkg = new TextView(this);
            pkg.setTextColor(COLOR_TEXT_SECONDARY);
            pkg.setTextSize(13);
            pkg.setSingleLine(true);
            pkg.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            textColumn.addView(label);
            textColumn.addView(pkg);
            row.addView(textColumn, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TriStateCheckBox enable = new TriStateCheckBox(this, accentColor);
            enable.setText(getString(R.string.enable));
            enable.setTextColor(COLOR_TEXT_SECONDARY);
            enable.setTextSize(12);
            enable.setPadding(0, 0, dp(4), 0);
            row.addView(enable, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView arrow = new TextView(this);
            arrow.setTextSize(18);
            arrow.setGravity(Gravity.CENTER);
            arrow.setWidth(dp(40));
            arrow.setHeight(dp(48));
            arrow.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(arrow, new LinearLayout.LayoutParams(dp(40), dp(48)));

            holder = new AppRowHolder(label, pkg, icon, enable, arrow);
            row.setTag(holder);
        }
        holder.label.setText(entry.label);
        holder.pkg.setText(entry.packageName);
        holder.icon.setImageDrawable(entry.icon);
        boolean sameRow = entry.packageName.equals(holder.boundPackage);
        int previousState = holder.lastToggleState;
        int toggleState = appToggleState(entry.packageName);
        holder.boundPackage = entry.packageName;
        holder.enable.setOnCheckedChangeListener(null);
        holder.enable.setTriState(toggleState);
        if (sameRow && previousState != -1 && previousState != toggleState) {
            holder.enable.popTick();
        }
        holder.lastToggleState = toggleState;
        holder.enable.setOnCheckedChangeListener((buttonView, isChecked) ->
                setPackageEnabled(entry.packageName, isChecked));

        holder.arrow.setText("▸");
        float targetRotation = expanded ? 90f : 0f;
        holder.arrow.animate().cancel();
        if (Math.abs(holder.arrow.getRotation() - targetRotation) > 0.5f) {
            holder.arrow.animate()
                    .rotation(targetRotation)
                    .setDuration(200)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } else {
            holder.arrow.setRotation(targetRotation);
        }
        holder.arrow.setTextColor(expanded ? accentColor : COLOR_TEXT_SECONDARY);
        holder.arrow.setContentDescription(getString(
                expanded ? R.string.collapse_hosts : R.string.expand_hosts));
        holder.arrow.setOnClickListener(v -> toggleRow(entry));
        row.setOnClickListener(v -> toggleRow(entry));
        return row;
    }

    private static final class HostRowHolder {
        final TextView host;
        final TriStateCheckBox priority;
        final TriStateCheckBox enable;
        String boundKey;
        int lastPriorityChecked = -1;
        int lastChecked = -1;

        HostRowHolder(TextView host, TriStateCheckBox priority, TriStateCheckBox enable) {
            this.host = host;
            this.priority = priority;
            this.enable = enable;
        }
    }

    private View getHostView(final String packageName, final String host, View convertView) {
        LinearLayout row;
        HostRowHolder holder;
        if (convertView instanceof LinearLayout && convertView.getTag() instanceof HostRowHolder) {
            row = (LinearLayout) convertView;
            holder = (HostRowHolder) convertView.getTag();
        } else {
            row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(72), dp(4), dp(12), dp(4));
            row.setBackground(ripple(COLOR_HOST_ROW));

            TextView hostView = new TextView(this);
            hostView.setTextColor(COLOR_TEXT_SECONDARY);
            hostView.setTextSize(14);
            hostView.setTypeface(Typeface.MONOSPACE);
            hostView.setSingleLine(true);
            hostView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(hostView, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TriStateCheckBox priority = new TriStateCheckBox(this, accentColor);
            priority.setText(getString(R.string.priority));
            priority.setTextColor(COLOR_TEXT_SECONDARY);
            priority.setTextSize(12);
            LinearLayout.LayoutParams priorityParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            priorityParams.setMargins(0, 0, dp(8), 0);
            row.addView(priority, priorityParams);

            TriStateCheckBox enable = new TriStateCheckBox(this, accentColor);
            enable.setText(getString(R.string.enable));
            enable.setTextColor(COLOR_TEXT_SECONDARY);
            enable.setTextSize(12);
            row.addView(enable, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            holder = new HostRowHolder(hostView, priority, enable);
            row.setTag(holder);
        }
        holder.host.setText(host);
        holder.priority.setVisibility(
                duplicateHosts.contains(host) ? View.VISIBLE : View.GONE);
        String key = packageName + "\n" + host;
        boolean sameRow = key.equals(holder.boundKey);
        int previousPriorityChecked = holder.lastPriorityChecked;
        int previousChecked = holder.lastChecked;
        boolean priorityChecked = isPriority(packageName, host);
        boolean checked = !isHostDisabled(packageName, host);
        holder.boundKey = key;
        holder.priority.setOnCheckedChangeListener(null);
        holder.priority.setChecked(priorityChecked);
        if (sameRow && previousPriorityChecked != -1
                && previousPriorityChecked != (priorityChecked ? 1 : 0)) {
            holder.priority.popTick();
        }
        holder.lastPriorityChecked = priorityChecked ? 1 : 0;
        holder.priority.setOnCheckedChangeListener((buttonView, isChecked) ->
                setHostPriority(packageName, host, isChecked));

        holder.enable.setOnCheckedChangeListener(null);
        holder.enable.setChecked(checked);
        if (sameRow && previousChecked != -1
                && previousChecked != (checked ? 1 : 0)) {
            holder.enable.popTick();
        }
        holder.lastChecked = checked ? 1 : 0;
        holder.enable.setOnCheckedChangeListener((buttonView, isChecked) ->
                setAppHostEnabled(packageName, host, isChecked));

        if (expandingPackages.contains(packageName)) {
            row.animate().cancel();
            row.setAlpha(0f);
            row.setTranslationY(-dp(10));
            row.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } else {
            row.animate().cancel();
            row.setAlpha(1f);
            row.setTranslationY(0f);
        }
        return row;
    }

}
