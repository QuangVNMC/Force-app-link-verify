package io.github.quangvnmc.applinkverify;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads an installed app's AndroidManifest.xml (binary XML) directly from its APK to list
 * the http/https hosts declared by VIEW + DEFAULT + BROWSABLE intent filters.
 *
 * This avoids needing root / dumpsys just to populate the per-app host list.
 */
final class ManifestHosts {

    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;
    private static final int RES_XML_END_ELEMENT_TYPE = 0x0103;
    private static final int UTF8_FLAG = 0x100;
    private static final int TYPE_STRING = 0x03;
    private static final int NO_INDEX = 0xFFFFFFFF;
    private static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;
    private static final int MAX_STRING_COUNT = 500_000;
    private static final int MAX_ATTR_COUNT = 10_000;
    private static final int MAX_HOST_CACHE = 1024;
    private static final Map<String, List<String>> HOSTS_CACHE = new HashMap<>();

    private static final String ACTION_VIEW = "android.intent.action.VIEW";
    private static final String CATEGORY_BROWSABLE = "android.intent.category.BROWSABLE";
    private static final String CATEGORY_DEFAULT = "android.intent.category.DEFAULT";

    private ManifestHosts() {
    }

    static List<String> readDeclaredHosts(PackageManager pm, String packageName)
            throws Exception {
        ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
        return readDeclaredHosts(info);
    }

    static List<String> readDeclaredHosts(ApplicationInfo info) throws Exception {
        if (info == null || info.packageName == null) {
            return new ArrayList<>();
        }
        String apkPath = info.sourceDir;
        if (apkPath == null || apkPath.isEmpty()) {
            return new ArrayList<>();
        }
        File apkFile = new File(apkPath);
        String cacheKey = info.packageName + "\n" + apkPath + "\n"
                + apkFile.length() + "\n" + apkFile.lastModified();
        synchronized (HOSTS_CACHE) {
            List<String> cached = HOSTS_CACHE.get(cacheKey);
            if (cached != null) {
                return new ArrayList<>(cached);
            }
        }
        byte[] xml;
        try (ZipFile zip = new ZipFile(apkPath)) {
            ZipEntry entry = zip.getEntry("AndroidManifest.xml");
            if (entry == null) {
                return new ArrayList<>();
            }
            try (InputStream in = zip.getInputStream(entry)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                long total = 0;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_MANIFEST_BYTES) {
                        return new ArrayList<>();
                    }
                    out.write(buffer, 0, read);
                }
                xml = out.toByteArray();
            }
        }
        List<String> hosts = parse(xml);
        Collections.sort(hosts);
        synchronized (HOSTS_CACHE) {
            if (HOSTS_CACHE.size() >= MAX_HOST_CACHE) {
                HOSTS_CACHE.clear();
            }
            HOSTS_CACHE.put(cacheKey, new ArrayList<>(hosts));
        }
        return hosts;
    }

    private static List<String> parse(byte[] data) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (data == null || data.length < 8) {
            return new ArrayList<>();
        }
        try {
            int fileType = u16(data, 0);
            int headerSize = u16(data, 2);
            int fileSize = (int) u32(data, 4);
            if (fileType != RES_XML_TYPE) {
                return new ArrayList<>();
            }
            int end = fileSize > 0 && fileSize <= data.length ? fileSize : data.length;
            int pos = Math.max(8, headerSize);
            StringPool pool = null;

            boolean inFilter = false;
            boolean hasView = false;
            boolean hasBrowsable = false;
            boolean hasDefault = false;
            Set<String> schemes = new HashSet<>();
            Set<String> hosts = new LinkedHashSet<>();

            while (pos + 8 <= end) {
                int type = u16(data, pos);
                int chunkHeaderSize = u16(data, pos + 2);
                int chunkSize = (int) u32(data, pos + 4);
                if (chunkSize < 8 || pos + chunkSize > end) {
                    break;
                }
                if (type == RES_STRING_POOL_TYPE) {
                    try {
                        StringPool parsed = StringPool.parse(data, pos);
                        if (parsed != null) {
                            pool = parsed;
                        }
                    } catch (Throwable ignored) {
                    }
                } else if (type == RES_XML_START_ELEMENT_TYPE && pool != null) {
                    int ext = pos + Math.max(16, chunkHeaderSize);
                    if (ext + 20 <= pos + chunkSize) {
                        String tag = pool.get((int) u32(data, ext + 4));
                        if ("intent-filter".equals(tag)) {
                            inFilter = true;
                            hasView = false;
                            hasBrowsable = false;
                            hasDefault = false;
                            schemes.clear();
                            hosts.clear();
                        } else if (inFilter) {
                            int attrStart = u16(data, ext + 8);
                            int attrSize = u16(data, ext + 10);
                            int attrCount = u16(data, ext + 12);
                            Map<String, String> attrs = readAttributes(data, pos, chunkSize,
                                    ext + attrStart, attrSize, attrCount, pool);
                            if ("action".equals(tag)) {
                                if (ACTION_VIEW.equals(attrs.get("name"))) {
                                    hasView = true;
                                }
                            } else if ("category".equals(tag)) {
                                String name = attrs.get("name");
                                if (CATEGORY_BROWSABLE.equals(name)) {
                                    hasBrowsable = true;
                                } else if (CATEGORY_DEFAULT.equals(name)) {
                                    hasDefault = true;
                                }
                            } else if ("data".equals(tag)) {
                                String scheme = attrs.get("scheme");
                                if (scheme != null) {
                                    schemes.add(scheme.toLowerCase(Locale.US));
                                }
                                String host = attrs.get("host");
                                if (host != null && !host.isEmpty()) {
                                    hosts.add(host);
                                }
                            }
                        }
                    }
                } else if (type == RES_XML_END_ELEMENT_TYPE && pool != null) {
                    int ext = pos + Math.max(16, chunkHeaderSize);
                    if (ext + 8 <= pos + chunkSize) {
                        String tag = pool.get((int) u32(data, ext + 4));
                        if ("intent-filter".equals(tag) && inFilter) {
                            inFilter = false;
                            boolean webScheme = schemes.contains("http")
                                    || schemes.contains("https");
                            if (hasView && hasBrowsable && hasDefault && webScheme) {
                                for (String host : hosts) {
                                    String normalized = AppLinkConfig.normalizeHost(host);
                                    if (normalized != null) {
                                        result.add(normalized);
                                    }
                                }
                            }
                        }
                    }
                }
                pos += chunkSize;
            }
        } catch (Throwable ignored) {
        }
        List<String> list = new ArrayList<>(result);
        Collections.sort(list);
        return list;
    }

    private static Map<String, String> readAttributes(byte[] data, int chunkStart,
            int chunkSize, int attrOff, int attrSize, int attrCount, StringPool pool) {
        Map<String, String> attrs = new HashMap<>();
        if (attrSize < 20 || attrCount < 0 || attrCount > MAX_ATTR_COUNT) {
            return attrs;
        }
        int limit = chunkStart + chunkSize;
        for (int i = 0; i < attrCount; i++) {
            int off = attrOff + i * attrSize;
            if (off < 0 || off + 20 > limit) {
                break;
            }
            int nameIdx = (int) u32(data, off + 4);
            int rawIdx = (int) u32(data, off + 8);
            int dataType = data[off + 15] & 0xFF;
            int dataValue = (int) u32(data, off + 16);
            String name = pool.get(nameIdx);
            String value = null;
            if (rawIdx != NO_INDEX) {
                value = pool.get(rawIdx);
            } else if (dataType == TYPE_STRING && dataValue != NO_INDEX) {
                value = pool.get(dataValue);
            }
            if (name != null && value != null) {
                attrs.put(name, value);
            }
        }
        return attrs;
    }

    private static int u16(byte[] data, int off) {
        return (data[off] & 0xFF) | ((data[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] data, int off) {
        return (data[off] & 0xFFL)
                | ((data[off + 1] & 0xFFL) << 8)
                | ((data[off + 2] & 0xFFL) << 16)
                | ((data[off + 3] & 0xFFL) << 24);
    }

    private static final class StringPool {
        private final byte[] data;
        private final int chunkStart;
        private final int[] offsets;
        private final int stringsBase;
        private final boolean utf8;

        private StringPool(byte[] data, int chunkStart, int[] offsets, int stringsBase,
                boolean utf8) {
            this.data = data;
            this.chunkStart = chunkStart;
            this.offsets = offsets;
            this.stringsBase = stringsBase;
            this.utf8 = utf8;
        }

        static StringPool parse(byte[] data, int pos) {
            if (pos < 0 || pos + 28 > data.length) {
                return null;
            }
            int headerSize = u16(data, pos + 2);
            int stringCount = (int) u32(data, pos + 8);
            if (headerSize < 28 || stringCount < 0 || stringCount > MAX_STRING_COUNT) {
                return null;
            }
            int offsetsBase = pos + headerSize;
            long offsetsEnd = (long) offsetsBase + (long) stringCount * 4L;
            if (offsetsBase < pos || offsetsEnd > data.length) {
                return null;
            }
            long stringsStartLong = u32(data, pos + 20);
            if (stringsStartLong <= 0 || (long) pos + stringsStartLong > data.length) {
                return null;
            }
            int flags = (int) u32(data, pos + 16);
            int[] offsets = new int[stringCount];
            for (int i = 0; i < stringCount; i++) {
                offsets[i] = (int) u32(data, offsetsBase + i * 4);
            }
            return new StringPool(data, pos, offsets, pos + (int) stringsStartLong,
                    (flags & UTF8_FLAG) != 0);
        }

        String get(int index) {
            if (index < 0 || index >= offsets.length) {
                return null;
            }
            int off = stringsBase + offsets[index];
            if (off < 0 || off >= data.length) {
                return null;
            }
            try {
                if (utf8) {
                    int len = data[off] & 0xFF;
                    int p = off + 1;
                    if ((len & 0x80) != 0) {
                        len = ((len & 0x7F) << 8) | (data[p] & 0xFF);
                        p++;
                    }
                    int byteLen = data[p] & 0xFF;
                    p++;
                    if ((byteLen & 0x80) != 0) {
                        byteLen = ((byteLen & 0x7F) << 8) | (data[p] & 0xFF);
                        p++;
                    }
                    if (byteLen < 0 || (long) p + byteLen > data.length) {
                        return null;
                    }
                    return new String(data, p, byteLen, StandardCharsets.UTF_8);
                }
                int len = u16(data, off);
                int p = off + 2;
                if ((len & 0x8000) != 0) {
                    len = ((len & 0x7FFF) << 16) | u16(data, p);
                    p += 2;
                }
                if (len < 0 || (long) p + (long) len * 2L > data.length) {
                    return null;
                }
                return new String(data, p, len * 2, StandardCharsets.UTF_16LE);
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
