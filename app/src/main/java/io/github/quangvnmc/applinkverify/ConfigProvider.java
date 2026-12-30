package io.github.quangvnmc.applinkverify;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

/**
 * Read-only bridge for the system_server hook. The hook runs as system_server and cannot
 * directly read this app's private SharedPreferences, so it queries this provider through
 * ContentResolver. The app writes the same SharedPreferences directly (no root needed).
 */
public class ConfigProvider extends ContentProvider {

    static final String AUTHORITY = "io.github.quangvnmc.applinkverify.config";
    static final String PREFS_NAME = "force_app_link_config";
    static final String KEY_JSON = "json";

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        int callingUid = Binder.getCallingUid();
        int myUid = Process.myUid();
        // Only this app and system_server (the hook) may read the config.
        if (callingUid != myUid && callingUid != Process.SYSTEM_UID) {
            return null;
        }
        if ("getConfig".equals(method)) {
            Context context = getContext();
            if (context == null) {
                return null;
            }
            String json = prefs(context).getString(KEY_JSON, "");
            Bundle result = new Bundle();
            result.putString(KEY_JSON, json == null ? "" : json);
            return result;
        }
        return null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
