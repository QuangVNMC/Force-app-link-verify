package io.github.quangvnmc.applinkverify;

import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.util.Pair;
import android.util.Patterns;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.regex.Pattern;

final class Approver {

    static final String SERVICE_CLASS =
            "com.android.server.pm.verify.domain.DomainVerificationService";

    static final int APPROVAL_LEVEL_NONE = 0;

    static final int APPROVAL_LEVEL_VERIFIED = 4;

    private Approver() {
    }

    static Class<?> findService(ClassLoader classLoader) throws ClassNotFoundException {
        return Class.forName(SERVICE_CLASS, false, classLoader);
    }

    static Integer approvalLevelFor(Object service, List<Object> args) {
        if (service == null || args == null || args.size() < 4) {
            return null;
        }
        Object pkgSetting = args.get(0);
        if (pkgSetting == null) {
            return null;
        }
        int userId = args.get(3) instanceof Integer ? (Integer) args.get(3) : -1;
        Object second = args.get(1);
        if (second instanceof Intent) {
            Intent intent = (Intent) second;
            if (!isDomainVerificationIntent(intent, args.get(2))) {
                return null;
            }
            Uri data = intent.getData();
            String host = data == null ? null : data.getHost();
            if (host == null || host.isEmpty()) {
                return null;
            }
            return approvalLevelFor(service, pkgSetting, host, userId, false);
        }
        if (!(second instanceof String)) {
            return null;
        }
        String host = (String) second;
        if (host.isEmpty()) {
            return null;
        }
        boolean includeNegative = args.get(2) instanceof Boolean
                && (Boolean) args.get(2);
        return approvalLevelFor(service, pkgSetting, host, userId, includeNegative);
    }

    private static boolean isDomainVerificationIntent(Intent intent, Object rawFlags) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return false;
        }
        Uri data = intent.getData();
        if (data == null || !isWebScheme(data.getScheme())) {
            return false;
        }
        String host = data.getHost();
        if (host == null || host.isEmpty() || !host.equals(host.trim())) {
            return false;
        }
        if (!isPlatformDomain(host)) {
            return false;
        }
        Set<String> categories;
        try {
            categories = intent.getCategories();
        } catch (Throwable t) {
            categories = null;
        }
        int size = categories == null ? 0 : categories.size();
        if (size > 2) {
            return false;
        }
        if (size == 2) {
            return categories.contains(Intent.CATEGORY_DEFAULT)
                    && categories.contains(Intent.CATEGORY_BROWSABLE);
        }
        boolean matchDefault = false;
        if (rawFlags instanceof Long) {
            matchDefault = ((Long) rawFlags & android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                    != 0;
        } else if (rawFlags instanceof Integer) {
            matchDefault = (((Integer) rawFlags)
                    & android.content.pm.PackageManager.MATCH_DEFAULT_ONLY) != 0;
        }
        if (size == 0) {
            return matchDefault;
        }
        if (categories.contains(Intent.CATEGORY_BROWSABLE)) {
            return matchDefault;
        }
        return categories.contains(Intent.CATEGORY_DEFAULT);
    }

    private static Integer approvalLevelFor(Object service, Object pkgSetting, String host,
            int userId, boolean includeNegative) {
        Integer undeclared = includeNegative ? null : Integer.valueOf(APPROVAL_LEVEL_NONE);
        try {
            String packageName = packageNameOf(pkgSetting);
            if (packageName == null) {
                return undeclared;
            }
            if (AppLinkConfig.isDisabled(packageName, host)) {
                // Fall through to Android's normal verification result.
                return null;
            }
            DeclaredHosts declared = declaredHostsFor(service, pkgSetting);
            if (declared == null || declared.size() == 0) {
                return undeclared;
            }
            if (!declared.matches(host)) {
                return undeclared;
            }
            if (!isInstalledForUser(pkgSetting, userId)) {
                return undeclared;
            }
            if (!isLinkHandlingAllowed(service, packageName, userId)) {
                return undeclared;
            }
            return APPROVAL_LEVEL_VERIFIED;
        } catch (Throwable t) {
            return null;
        }
    }

    static Object forceApprovedList(Object service, Object original, List<Object> args) {
        try {
            if (args == null || args.size() < 4) {
                return null;
            }
            if (!(args.get(0) instanceof Intent) || !(args.get(1) instanceof List)) {
                return null;
            }
            Intent intent = (Intent) args.get(0);
            Uri data = intent.getData();
            if (data == null || !isWebScheme(data.getScheme())) {
                return null;
            }
            String host = data.getHost();
            if (host == null || host.isEmpty() || !host.equals(host.trim())
                    || !isPlatformDomain(host)) {
                return null;
            }
            if (AppLinkConfig.isDisabledHost(host)) {
                // Host-level exception: leave the original resolver result untouched.
                return null;
            }
            int userId = args.get(2) instanceof Integer ? (Integer) args.get(2) : -1;
            Object pkgLookup = args.get(3);
            List<ResolveInfo> candidates = new ArrayList<>();
            for (Object item : (List<?>) args.get(1)) {
                if (!(item instanceof ResolveInfo)) {
                    continue;
                }
                ResolveInfo info = (ResolveInfo) item;
                if (!isAutoResolutionAllowed(info)) {
                    continue;
                }
                String packageName = info.activityInfo != null
                        ? info.activityInfo.packageName : null;
                if (packageName == null) {
                    continue;
                }
                if (AppLinkConfig.isDisabled(packageName, host)) {
                    // Per-app exception: this package keeps Android's normal verification state.
                    continue;
                }
                if (!declaresHost(service, pkgLookup, packageName, host)) {
                    if (info.filter == null
                            || !filterDeclaresHost(info.filter, data.getScheme(), host)) {
                        continue;
                    }
                }
                if (!isLinkHandlingAllowed(service, packageName, userId)) {
                    continue;
                }
                if (!containsComponent(candidates, info)) {
                    candidates.add(info);
                }
            }
            if (candidates.isEmpty()) {
                return null;
            }
            List<ResolveInfo> originalList = null;
            if (original instanceof Pair) {
                Object first = ((Pair<?, ?>) original).first;
                if (first instanceof List) {
                    originalList = new ArrayList<>();
                    for (Object item : (List<?>) first) {
                        if (item instanceof ResolveInfo) {
                            originalList.add((ResolveInfo) item);
                        }
                    }
                }
            }
            String priorityPackage = AppLinkConfig.priorityPackageForHost(host);
            List<ResolveInfo> result = mergeApprovedCandidates(originalList, candidates,
                    info -> info.activityInfo != null ? info.activityInfo.packageName : null,
                    Approver::sameComponent, priorityPackage);
            if (result.isEmpty()) {
                return null;
            }
            return new Pair<>(result, APPROVAL_LEVEL_VERIFIED);
        } catch (Throwable t) {
            return null;
        }
    }

    static final class DeclaredHosts {
        private final Set<String> exact;
        private final String[] wildcardSuffixes;

        DeclaredHosts(Set<String> exact, List<String> patterns) {
            this.exact = exact;
            this.wildcardSuffixes = new String[patterns.size()];
            for (int index = 0; index < patterns.size(); index++) {
                wildcardSuffixes[index] = patterns.get(index).substring(1);
            }
        }

        int size() {
            return exact.size() + wildcardSuffixes.length;
        }

        boolean matches(String host) {
            if (host == null || host.isEmpty()) {
                return false;
            }
            String lower = host.toLowerCase(Locale.US);
            if (exact.contains(lower)) {
                return true;
            }
            for (String suffix : wildcardSuffixes) {
                if ((lower.length() == suffix.length() - 1
                            && lower.regionMatches(0, suffix, 1, lower.length()))
                        || (lower.length() > suffix.length()
                            && lower.regionMatches(false, lower.length() - suffix.length(),
                                    suffix, 0, suffix.length()))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class HostCacheEntry {
        final DeclaredHosts hosts;
        final long versionCode;

        HostCacheEntry(DeclaredHosts hosts, long versionCode) {
            this.hosts = hosts;
            this.versionCode = versionCode;
        }
    }

    private static final Map<Object, HostCacheEntry> HOST_CACHE = new IdentityHashMap<>();
    private static final Object HOST_CACHE_LOCK = new Object();
    private static final int MAX_HOST_CACHE = 1024;
    private static volatile Method versionCodeMethod;
    private static volatile Class<?> versionCodeType;
    private static final Object VERSION_METHOD_LOCK = new Object();

    private static final Map<Object, String> NAME_CACHE = new IdentityHashMap<>();
    private static final Object NAME_CACHE_LOCK = new Object();
    private static final int MAX_NAME_CACHE = 2048;

    private static final Object COLLECTOR_LOCK = new Object();
    private static Object collectorService;
    private static Object collectorObject;

    private static final class PkgGetter {
        final Class<?> type;
        final Method method;

        PkgGetter(Class<?> type, Method method) {
            this.type = type;
            this.method = method;
        }
    }

    private static volatile PkgGetter pkgGetter;
    private static final Object GET_PKG_LOCK = new Object();

    static String packageNameOf(Object pkgSetting) {
        if (pkgSetting == null) {
            return null;
        }
        synchronized (NAME_CACHE_LOCK) {
            String cached = NAME_CACHE.get(pkgSetting);
            if (cached != null) {
                return cached;
            }
        }
        Object name = call(pkgSetting, "getPackageName");
        if (name == null) {
            name = call(pkgSetting, "getName");
        }
        if (!(name instanceof String)) {
            return null;
        }
        String value = (String) name;
        synchronized (NAME_CACHE_LOCK) {
            if (NAME_CACHE.size() >= MAX_NAME_CACHE) {
                NAME_CACHE.clear();
            }
            NAME_CACHE.put(pkgSetting, value);
        }
        return value;
    }

    private static Object getPkg(Object pkgSetting) {
        if (pkgSetting == null) {
            return null;
        }
        Class<?> type = pkgSetting.getClass();
        PkgGetter getter = pkgGetter;
        if (getter == null || getter.type != type) {
            synchronized (GET_PKG_LOCK) {
                getter = pkgGetter;
                if (getter == null || getter.type != type) {
                    Method method = findMethod(type, "getPkg");
                    if (method != null) {
                        try {
                            method.setAccessible(true);
                        } catch (Throwable ignored) {
                        }
                    }
                    getter = new PkgGetter(type, method);
                    pkgGetter = getter;
                }
            }
        }
        if (getter.method == null) {
            return null;
        }
        try {
            return getter.method.invoke(pkgSetting);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long packageVersionCode(Object pkg) {
        if (pkg == null) {
            return -1L;
        }
        try {
            Class<?> type = pkg.getClass();
            Method method = versionCodeMethod;
            if (method == null || versionCodeType != type) {
                synchronized (VERSION_METHOD_LOCK) {
                    method = versionCodeMethod;
                    if (method == null || versionCodeType != type) {
                        method = findMethod(type, "getLongVersionCode");
                        if (method == null) {
                            method = findMethod(type, "getVersionCode");
                        }
                        if (method != null) {
                            try {
                                method.setAccessible(true);
                            } catch (Throwable ignored) {
                            }
                        }
                        versionCodeMethod = method;
                        versionCodeType = type;
                    }
                }
            }
            if (method == null) {
                return -1L;
            }
            Object value = method.invoke(pkg);
            return value instanceof Number ? ((Number) value).longValue() : -1L;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    static DeclaredHosts declaredHostsFor(Object service, Object pkgSetting) {
        Object pkg = getPkg(pkgSetting);
        if (pkg == null) {
            return null;
        }
        long versionCode = packageVersionCode(pkg);
        synchronized (HOST_CACHE_LOCK) {
            HostCacheEntry cached = HOST_CACHE.get(pkg);
            if (cached != null && cached.versionCode == versionCode) {
                return cached.hosts;
            }
        }
        DeclaredHosts built = buildDeclaredHosts(service, pkg);
        synchronized (HOST_CACHE_LOCK) {
            if (HOST_CACHE.size() >= MAX_HOST_CACHE) {
                HOST_CACHE.clear();
            }
            HOST_CACHE.put(pkg, new HostCacheEntry(built, versionCode));
        }
        return built;
    }

    private static boolean declaresHost(Object service, Object pkgLookup, String packageName,
            String host) {
        if (pkgLookup == null || packageName == null) {
            return false;
        }
        Object pkgSetting = call(pkgLookup, "apply", packageName);
        if (pkgSetting == null) {
            return false;
        }
        DeclaredHosts declared = declaredHostsFor(service, pkgSetting);
        return declared != null && declared.matches(host);
    }

    private static DeclaredHosts buildDeclaredHosts(Object service, Object pkg) {
        Set<String> exact = new HashSet<>();
        List<String> patterns = new ArrayList<>();
        Object collector = collector(service);
        Object all = null;
        if (collector != null) {
            synchronized (COLLECTOR_LOCK) {
                all = call(collector, "collectAllWebDomains", pkg);
            }
        }
        if (all instanceof Iterable) {
            for (Object item : (Iterable<?>) all) {
                if (item instanceof String) {
                    addDomain((String) item, exact, patterns);
                }
            }
        } else {
            scanDeclaredHosts(pkg, exact, patterns);
        }
        return new DeclaredHosts(exact, patterns);
    }

    private static Object collector(Object service) {
        synchronized (COLLECTOR_LOCK) {
            if (collectorObject != null && collectorService == service) {
                return collectorObject;
            }
            Object found = getField(service, "mCollector");
            if (found != null) {
                collectorService = service;
                collectorObject = found;
            }
            return found;
        }
    }

    private static void scanDeclaredHosts(Object pkg, Set<String> exact, List<String> patterns) {
        Object activities = call(pkg, "getActivities");
        if (!(activities instanceof Iterable)) {
            return;
        }
        for (Object activity : (Iterable<?>) activities) {
            Object intents = call(activity, "getIntents");
            if (!(intents instanceof Iterable)) {
                continue;
            }
            for (Object intentInfo : (Iterable<?>) intents) {
                Object filterObject = call(intentInfo, "getIntentFilter");
                if (!(filterObject instanceof IntentFilter)) {
                    continue;
                }
                IntentFilter filter = (IntentFilter) filterObject;
                if (!isBrowsableWebFilter(filter)) {
                    continue;
                }
                int count = filter.countDataAuthorities();
                for (int index = 0; index < count; index++) {
                    IntentFilter.AuthorityEntry authority = filter.getDataAuthority(index);
                    if (authority != null) {
                        addDomain(authority.getHost(), exact, patterns);
                    }
                }
            }
        }
    }

    private static void addDomain(String domain, Set<String> exact, List<String> patterns) {
        if (!isDeclaredWebHost(domain)) {
            return;
        }
        String normalized = domain.trim().toLowerCase(Locale.US);
        if (normalized.startsWith("*")) {
            if (!patterns.contains(normalized)) {
                patterns.add(normalized);
            }
        } else {
            exact.add(normalized);
        }
    }

    static boolean isDeclaredWebHost(String host) {
        if (host == null) {
            return false;
        }
        String value = host.trim();
        if (value.isEmpty() || !value.equals(host)) {
            return false;
        }
        String candidate;
        if (value.startsWith("*.")) {
            candidate = value.substring(2);
            if (candidate.isEmpty() || candidate.indexOf('*') >= 0) {
                return false;
            }
        } else {
            if (value.indexOf('*') >= 0) {
                return false;
            }
            candidate = value;
        }
        return isPlatformDomain(candidate);
    }

    private static boolean isPlatformDomain(String host) {
        Pattern pattern = domainPattern();
        if (pattern != null) {
            try {
                return pattern.matcher(host).matches();
            } catch (Throwable ignored) {
            }
        }
        return looksLikeDomain(host);
    }

    private static volatile Pattern domainPatternCache;
    private static volatile boolean domainPatternResolved;

    private static Pattern domainPattern() {
        if (!domainPatternResolved) {
            synchronized (Approver.class) {
                if (!domainPatternResolved) {
                    Pattern resolved = null;
                    try {
                        resolved = Patterns.DOMAIN_NAME;
                    } catch (Throwable ignored) {
                    }
                    domainPatternCache = resolved;
                    domainPatternResolved = true;
                }
            }
        }
        return domainPatternCache;
    }

    private static boolean looksLikeDomain(String value) {
        int lastDot = value.lastIndexOf('.');
        return lastDot > 0
                && lastDot < value.length() - 1
                && value.length() - lastDot - 1 >= 2
                && value.charAt(0) != '.'
                && value.indexOf("..") < 0
                && value.indexOf(' ') < 0
                && value.indexOf('/') < 0
                && value.indexOf(':') < 0;
    }

    private static boolean isBrowsableWebFilter(IntentFilter filter) {
        return filter != null
                && filter.hasAction(Intent.ACTION_VIEW)
                && filter.hasCategory(Intent.CATEGORY_DEFAULT)
                && filter.hasCategory(Intent.CATEGORY_BROWSABLE)
                && (filter.hasDataScheme("http") || filter.hasDataScheme("https"));
    }

    private static volatile Method autoResolutionMethod;
    private static volatile boolean autoResolutionChecked;

    private static boolean isAutoResolutionAllowed(ResolveInfo info) {
        Method method = autoResolutionMethod;
        if (!autoResolutionChecked) {
            synchronized (Approver.class) {
                if (!autoResolutionChecked) {
                    try {
                        method = ResolveInfo.class.getMethod("isAutoResolutionAllowed");
                    } catch (Throwable ignored) {
                        method = null;
                    }
                    autoResolutionMethod = method;
                    autoResolutionChecked = true;
                } else {
                    method = autoResolutionMethod;
                }
            }
        }
        if (method == null) {
            return true;
        }
        try {
            Object value = method.invoke(info);
            return !(value instanceof Boolean) || (Boolean) value;
        } catch (Throwable ignored) {
            return true;
        }
    }

    static boolean filterDeclaresHost(IntentFilter filter, String scheme, String host) {
        try {
            if (filter == null || host == null || host.isEmpty()) {
                return false;
            }
            if (filter.countDataAuthorities() == 0) {
                return false;
            }
            if (scheme != null) {
                if (!filter.hasDataScheme(scheme)) {
                    return false;
                }
            } else if (!filter.hasDataScheme("https") && !filter.hasDataScheme("http")) {
                return false;
            }
            int count = filter.countDataAuthorities();
            for (int index = 0; index < count; index++) {
                IntentFilter.AuthorityEntry authority = filter.getDataAuthority(index);
                if (authority != null && hostMatches(host, authority.getHost())) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean hostMatches(String host, String declared) {
        if (host == null || declared == null || host.isEmpty()
                || !isDeclaredWebHost(declared)) {
            return false;
        }
        String declaredLower = declared.trim().toLowerCase(Locale.US);
        if (!declaredLower.startsWith("*")) {
            return host.equalsIgnoreCase(declaredLower);
        }
        String suffix = declaredLower.substring(1);
        return (host.length() == suffix.length() - 1
                    && host.regionMatches(true, 0, suffix, 1, host.length()))
                || (host.length() > suffix.length()
                    && host.regionMatches(true, host.length() - suffix.length(),
                            suffix, 0, suffix.length()));
    }

    static boolean isWebScheme(String scheme) {
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    static boolean isLinkHandlingAllowed(Object service, String packageName, int userId) {
        if (userId < 0 || packageName == null) {
            return true;
        }
        try {
            Object states = getField(service, "mAttachedPkgStates");
            if (states == null) {
                return true;
            }
            Object lock = getField(service, "mLock");
            if (lock != null) {
                synchronized (lock) {
                    return isLinkHandlingAllowedLocked(states, packageName, userId);
                }
            }
            return isLinkHandlingAllowedLocked(states, packageName, userId);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isLinkHandlingAllowedLocked(
            Object states, String packageName, int userId) {
        Object pkgState = call(states, "get", packageName);
        if (pkgState == null) {
            return true;
        }
        Object userState = call(pkgState, "getUserState", userId);
        if (userState == null) {
            return true;
        }
        Object allowed = call(userState, "isLinkHandlingAllowed");
        return !(allowed instanceof Boolean) || (Boolean) allowed;
    }

    static boolean isInstalledForUser(Object pkgSetting, int userId) {
        if (userId < 0) {
            return true;
        }
        try {
            Object userState = call(pkgSetting, "getUserStateOrDefault", userId);
            if (userState == null) {
                userState = call(pkgSetting, "readUserState", userId);
            }
            if (userState == null) {
                return true;
            }
            Object installed = call(userState, "isInstalled");
            if (installed instanceof Boolean) {
                return (Boolean) installed;
            }
            Object field = getField(userState, "installed");
            return !(field instanceof Boolean) || (Boolean) field;
        } catch (Throwable ignored) {
            return true;
        }
    }

    static Object getField(Object obj, String name) {
        if (obj == null) {
            return null;
        }
        for (Class<?> type = obj.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(obj);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    static Object call(Object obj, String name, Object... args) {
        if (obj == null) {
            return null;
        }
        Method method = findMethod(obj.getClass(), name, args);
        if (method == null) {
            return null;
        }
        try {
            method.setAccessible(true);
            return method.invoke(obj, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Method findMethod(Class<?> type, String name, Object... args) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (matches(method, name, args)) {
                    return method;
                }
            }
        }
        try {
            for (Method method : type.getMethods()) {
                if (matches(method, name, args)) {
                    return method;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean matches(Method method, String name, Object... args) {
        if (!method.getName().equals(name)) {
            return false;
        }
        Class<?>[] parameterTypes = method.getParameterTypes();
        if (parameterTypes.length != args.length) {
            return false;
        }
        for (int i = 0; i < parameterTypes.length; i++) {
            if (args[i] == null) {
                if (parameterTypes[i].isPrimitive()) {
                    return false;
                }
            } else if (!wrap(parameterTypes[i]).isInstance(args[i])) {
                return false;
            }
        }
        return true;
    }

    static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) return Integer.class;
        if (type == boolean.class) return Boolean.class;
        if (type == long.class) return Long.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        return type;
    }

    /**
     * Merges original approved entries and all valid declaring candidates, keeping Android's
     * existing order first, then appending remaining candidates; the priority package (if any)
     * is moved to the front while preserving relative order within each group.
     */
    static <T> List<T> mergeApprovedCandidates(List<T> originalList, List<T> candidates,
            Function<T, String> packageOf, BiPredicate<T, T> sameItem,
            String priorityPackage) {
        List<T> result = new ArrayList<>();
        if (originalList != null) {
            for (T item : originalList) {
                if (containsItem(candidates, item, sameItem)
                        && !containsItem(result, item, sameItem)) {
                    result.add(item);
                }
            }
        }
        for (T item : candidates) {
            if (!containsItem(result, item, sameItem)) {
                result.add(item);
            }
        }
        if (priorityPackage != null && !result.isEmpty()) {
            List<T> prioritized = new ArrayList<>(result.size());
            for (T item : result) {
                if (priorityPackage.equals(packageOf.apply(item))) {
                    prioritized.add(item);
                }
            }
            for (T item : result) {
                if (!priorityPackage.equals(packageOf.apply(item))) {
                    prioritized.add(item);
                }
            }
            result = prioritized;
        }
        return result;
    }

    private static <T> boolean containsItem(List<T> list, T target,
            BiPredicate<T, T> sameItem) {
        for (T item : list) {
            if (sameItem.test(item, target)) {
                return true;
            }
        }
        return false;
    }

    static boolean containsComponent(List<ResolveInfo> list, ResolveInfo info) {
        for (ResolveInfo current : list) {
            if (sameComponent(current, info)) {
                return true;
            }
        }
        return false;
    }

    static boolean sameComponent(ResolveInfo first, ResolveInfo second) {
        if (first == second) {
            return true;
        }
        if (first == null || second == null
                || first.activityInfo == null || second.activityInfo == null) {
            return false;
        }
        return first.activityInfo.packageName.equals(second.activityInfo.packageName)
                && first.activityInfo.name.equals(second.activityInfo.name);
    }
}
