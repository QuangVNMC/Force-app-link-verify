package io.github.quangvnmc.applinkverify;

import android.content.Context;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Shared config between the settings Activity and the system_server hook.
 *
 * The Activity stores JSON in its own SharedPreferences and exposes it through the exported
 * ConfigProvider. The system_server hook queries that provider with a short-lived cache
 * (stale config is retained if a provider query fails).
 */
final class AppLinkConfig {

    private static final long REFRESH_INTERVAL_MS = 1200L;

    private AppLinkConfig() {
    }

    static final class Snapshot {
        final Set<String> disabledPackages;
        final Set<String> disabledHosts;
        final Map<String, Set<String>> disabledAppHosts;
        final Map<String, String> priorityLinks;

        Snapshot(Set<String> disabledPackages, Set<String> disabledHosts,
                Map<String, Set<String>> disabledAppHosts,
                Map<String, String> priorityLinks) {
            this.disabledPackages = Collections.unmodifiableSet(
                    new HashSet<>(disabledPackages));
            this.disabledHosts = Collections.unmodifiableSet(
                    new HashSet<>(disabledHosts));
            Map<String, Set<String>> copy = new HashMap<>();
            if (disabledAppHosts != null) {
                for (Map.Entry<String, Set<String>> entry : disabledAppHosts.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        copy.put(entry.getKey(),
                                Collections.unmodifiableSet(new HashSet<>(entry.getValue())));
                    }
                }
            }
            this.disabledAppHosts = Collections.unmodifiableMap(copy);
            Map<String, String> priorityCopy = new HashMap<>();
            if (priorityLinks != null) {
                for (Map.Entry<String, String> entry : priorityLinks.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null
                            && !entry.getKey().isEmpty() && !entry.getValue().isEmpty()) {
                        priorityCopy.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            this.priorityLinks = Collections.unmodifiableMap(priorityCopy);
        }
    }

    private static final ScheduledExecutorService REFRESH_EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "ForceAppLinkConfig");
                thread.setDaemon(true);
                return thread;
            });
    private static volatile Snapshot cached = new Snapshot(
            Collections.emptySet(), Collections.emptySet(), Collections.emptyMap(),
            Collections.emptyMap());
    private static long lastRefreshAt = -100000L;
    private static boolean refreshInFlight = false;
    private static boolean providerLoaded = false;
    private static boolean retryScheduled = false;
    private static int retryAttempts = 0;
    private static Context systemContext;
    private static volatile Method allowBlockingMethod;
    private static volatile boolean allowBlockingResolved = false;

    static Snapshot parse(String json) {
        Set<String> packages = new HashSet<>();
        Set<String> hosts = new HashSet<>();
        Map<String, Set<String>> appHosts = new HashMap<>();
        Map<String, String> priorityLinks = new HashMap<>();
        if (json != null && !json.trim().isEmpty()) {
            try {
                JSONObject object = new JSONObject(json);
                JSONArray pkgArray = object.optJSONArray("disabledPackages");
                if (pkgArray != null) {
                    for (int i = 0; i < pkgArray.length(); i++) {
                        String value = pkgArray.optString(i, "").trim();
                        if (!value.isEmpty()) {
                            packages.add(value);
                        }
                    }
                }
                JSONArray hostArray = object.optJSONArray("disabledHosts");
                if (hostArray != null) {
                    for (int i = 0; i < hostArray.length(); i++) {
                        String value = normalizeHost(hostArray.optString(i, ""));
                        if (value != null) {
                            hosts.add(value);
                        }
                    }
                }
                JSONObject appHostsObject = object.optJSONObject("disabledAppHosts");
                if (appHostsObject != null) {
                    Iterator<String> keys = appHostsObject.keys();
                    while (keys.hasNext()) {
                        String pkg = keys.next();
                        if (pkg == null || pkg.trim().isEmpty()) {
                            continue;
                        }
                        JSONArray values = appHostsObject.optJSONArray(pkg);
                        if (values == null) {
                            continue;
                        }
                        Set<String> set = new HashSet<>();
                        for (int i = 0; i < values.length(); i++) {
                            String value = normalizeHost(values.optString(i, ""));
                            if (value != null) {
                                set.add(value);
                            }
                        }
                        if (!set.isEmpty()) {
                            appHosts.put(pkg.trim(), set);
                        }
                    }
                }
                JSONObject priorityObject = object.optJSONObject("priorityLinks");
                if (priorityObject != null) {
                    Iterator<String> keys = priorityObject.keys();
                    while (keys.hasNext()) {
                        String rawHost = keys.next();
                        String rule = normalizeHost(rawHost);
                        String pkg = priorityObject.optString(rawHost, "").trim();
                        if (rule != null && !pkg.isEmpty()) {
                            priorityLinks.put(rule, pkg);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return new Snapshot(packages, hosts, appHosts, priorityLinks);
    }

    static String toJson(Set<String> disabledPackages, Set<String> disabledHosts,
            Map<String, Set<String>> disabledAppHosts) {
        return toJson(disabledPackages, disabledHosts, disabledAppHosts, null);
    }

    static String toJson(Set<String> disabledPackages, Set<String> disabledHosts,
            Map<String, Set<String>> disabledAppHosts,
            Map<String, String> priorityLinks) {
        try {
            JSONObject object = new JSONObject();
            JSONArray pkgArray = new JSONArray();
            if (disabledPackages != null) {
                for (String pkg : disabledPackages) {
                    if (pkg != null && !pkg.trim().isEmpty()) {
                        pkgArray.put(pkg.trim());
                    }
                }
            }
            JSONArray hostArray = new JSONArray();
            if (disabledHosts != null) {
                for (String host : disabledHosts) {
                    String normalized = normalizeHost(host);
                    if (normalized != null) {
                        hostArray.put(normalized);
                    }
                }
            }
            JSONObject appHostsObject = new JSONObject();
            if (disabledAppHosts != null) {
                for (Map.Entry<String, Set<String>> entry : disabledAppHosts.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null
                            || entry.getValue().isEmpty()) {
                        continue;
                    }
                    JSONArray values = new JSONArray();
                    for (String host : entry.getValue()) {
                        String normalized = normalizeHost(host);
                        if (normalized != null) {
                            values.put(normalized);
                        }
                    }
                    if (values.length() > 0) {
                        appHostsObject.put(entry.getKey(), values);
                    }
                }
            }
            JSONObject priorityObject = new JSONObject();
            if (priorityLinks != null) {
                for (Map.Entry<String, String> entry : priorityLinks.entrySet()) {
                    String rule = normalizeHost(entry.getKey());
                    String pkg = entry.getValue() == null ? "" : entry.getValue().trim();
                    if (rule != null && !pkg.isEmpty()) {
                        priorityObject.put(rule, pkg);
                    }
                }
            }
            object.put("disabledPackages", pkgArray);
            object.put("disabledHosts", hostArray);
            object.put("disabledAppHosts", appHostsObject);
            object.put("priorityLinks", priorityObject);
            return object.toString(2);
        } catch (Throwable ignored) {
            return "{\"disabledPackages\":[],\"disabledHosts\":[],\"disabledAppHosts\":{},\"priorityLinks\":{}}";
        }
    }

    /**
     * Accepts a bare host, *.wildcard host, or an http(s) URL pasted from a browser.
     */
    static String normalizeHost(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim().toLowerCase(Locale.US);
        if (value.isEmpty()) {
            return null;
        }
        if (value.startsWith("http://")) {
            value = value.substring("http://".length());
        } else if (value.startsWith("https://")) {
            value = value.substring("https://".length());
        }
        int slash = value.indexOf('/');
        if (slash >= 0) {
            value = value.substring(0, slash);
        }
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        int fragment = value.indexOf('#');
        if (fragment >= 0) {
            value = value.substring(0, fragment);
        }
        int colon = value.indexOf(':');
        if (colon >= 0) {
            value = value.substring(0, colon);
        }
        if (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty() || value.contains(" ") || value.contains("//")) {
            return null;
        }
        String candidate = value;
        if (candidate.startsWith("*.")) {
            candidate = candidate.substring(2);
            if (candidate.isEmpty() || candidate.indexOf('*') >= 0) {
                return null;
            }
        } else if (candidate.indexOf('*') >= 0) {
            return null;
        }
        int dot = candidate.indexOf('.');
        if (dot <= 0 || dot >= candidate.length() - 1) {
            return null;
        }
        return value;
    }

    static boolean hostMatches(String host, String rule) {
        if (host == null || rule == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.US);
        String r = rule.toLowerCase(Locale.US);
        if (!r.startsWith("*.")) {
            return h.equals(r);
        }
        String suffix = r.substring(1);
        if (suffix.isEmpty()) {
            return false;
        }
        String bare = r.substring(2);
        return h.equals(bare)
                || (h.length() > suffix.length()
                && h.regionMatches(false, h.length() - suffix.length(), suffix, 0,
                suffix.length()));
    }

    static boolean isDisabled(String packageName, String host) {
        Snapshot snapshot = loadCached();
        if (packageName != null && snapshot.disabledPackages.contains(packageName)) {
            return true;
        }
        if (host == null || host.isEmpty()) {
            return false;
        }
        for (String rule : snapshot.disabledHosts) {
            if (hostMatches(host, rule)) {
                return true;
            }
        }
        if (packageName != null) {
            Set<String> rules = snapshot.disabledAppHosts.get(packageName);
            if (rules != null) {
                for (String rule : rules) {
                    if (hostMatches(host, rule)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean isDisabledPackage(String packageName) {
        return packageName != null && loadCached().disabledPackages.contains(packageName);
    }

    static boolean isDisabledHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        for (String rule : loadCached().disabledHosts) {
            if (hostMatches(host, rule)) {
                return true;
            }
        }
        return false;
    }

    /** Returns the preferred package for a host, if a priority tick is configured. */
    static String priorityPackageForHost(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        return priorityPackageForHost(loadCached().priorityLinks, host);
    }

    /** Pure lookup helper (exposed package-private for logic tests). */
    static String priorityPackageForHost(Map<String, String> priorityLinks, String host) {
        if (priorityLinks == null || priorityLinks.isEmpty()
                || host == null || host.isEmpty()) {
            return null;
        }
        String lowerHost = host.toLowerCase(Locale.US);
        String exact = priorityLinks.get(lowerHost);
        if (exact != null) {
            return exact;
        }
        String bestPackage = null;
        int bestScore = -1;
        int bestLength = -1;
        for (Map.Entry<String, String> entry : priorityLinks.entrySet()) {
            String rule = entry.getKey();
            if (!hostMatches(lowerHost, rule)) {
                continue;
            }
            int score = rule.startsWith("*.") ? 0 : 1;
            if (score > bestScore || (score == bestScore && rule.length() > bestLength)) {
                bestScore = score;
                bestLength = rule.length();
                bestPackage = entry.getValue();
            }
        }
        return bestPackage;
    }

    /**
     * system_server forbids blocking Binder transactions on threads it owns by default.
     * ContentProvider.call() is synchronous, so opt this dedicated background thread in.
     * The hidden helper may be unavailable on some ROMs; failure is harmless.
     */
    private static void allowBlockingForCurrentThread() {
        Method method = allowBlockingMethod;
        if (!allowBlockingResolved) {
            synchronized (AppLinkConfig.class) {
                if (!allowBlockingResolved) {
                    try {
                        method = Binder.class.getDeclaredMethod(
                                "allowBlockingForCurrentThread");
                        method.setAccessible(true);
                    } catch (Throwable ignored) {
                        method = null;
                    }
                    allowBlockingMethod = method;
                    allowBlockingResolved = true;
                } else {
                    method = allowBlockingMethod;
                }
            }
        }
        if (method != null) {
            try {
                method.invoke(null);
            } catch (Throwable ignored) {
            }
        }
    }

    static void warmUp() {
        loadCached();
    }

    private static Snapshot loadCached() {
        synchronized (AppLinkConfig.class) {
            long now = SystemClock.uptimeMillis();
            if (now - lastRefreshAt >= REFRESH_INTERVAL_MS && !refreshInFlight) {
                lastRefreshAt = now;
                refreshInFlight = true;
                REFRESH_EXECUTOR.execute(() -> {
                    try {
                        refreshFromProvider();
                    } catch (Throwable ignored) {
                    } finally {
                        synchronized (AppLinkConfig.class) {
                            refreshInFlight = false;
                        }
                    }
                });
            }
            return cached;
        }
    }

    private static void refreshFromProvider() {
        try {
            allowBlockingForCurrentThread();
            Context context = getSystemContext();
            if (context == null) {
                scheduleWarmupRetry();
                return;
            }
            Bundle reply = context.getContentResolver().call(
                    Uri.parse("content://" + ConfigProvider.AUTHORITY),
                    "getConfig", null, null);
            if (reply == null) {
                scheduleWarmupRetry();
                return;
            }
            String json = reply.getString(ConfigProvider.KEY_JSON);
            if (json != null) {
                cached = parse(json);
                synchronized (AppLinkConfig.class) {
                    providerLoaded = true;
                    retryScheduled = false;
                    retryAttempts = 0;
                }
            } else {
                scheduleWarmupRetry();
            }
        } catch (Throwable ignored) {
            scheduleWarmupRetry();
        }
    }

    /** Retries early-boot provider queries until the system context/provider is ready. */
    private static void scheduleWarmupRetry() {
        final int attempt;
        synchronized (AppLinkConfig.class) {
            if (providerLoaded || retryScheduled || retryAttempts >= 12) {
                return;
            }
            retryScheduled = true;
            retryAttempts++;
            attempt = retryAttempts;
        }
        long delayMs = Math.min(1000L, 250L * attempt);
        REFRESH_EXECUTOR.schedule(() -> {
            synchronized (AppLinkConfig.class) {
                retryScheduled = false;
                if (providerLoaded) {
                    return;
                }
                lastRefreshAt = -100000L;
            }
            loadCached();
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private static Context getSystemContext() {
        if (systemContext != null) {
            return systemContext;
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method currentMethod = activityThread.getDeclaredMethod("currentActivityThread");
            currentMethod.setAccessible(true);
            Object thread = currentMethod.invoke(null);
            if (thread != null) {
                Method getSystemContext = activityThread.getDeclaredMethod("getSystemContext");
                getSystemContext.setAccessible(true);
                Object context = getSystemContext.invoke(thread);
                if (context instanceof Context) {
                    systemContext = (Context) context;
                    return systemContext;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> appGlobals = Class.forName("android.app.AppGlobals");
            Method getInitialApplication = appGlobals.getDeclaredMethod("getInitialApplication");
            getInitialApplication.setAccessible(true);
            Object app = getInitialApplication.invoke(null);
            if (app instanceof Context) {
                systemContext = (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return systemContext;
    }
}
