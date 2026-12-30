package io.github.nixnaug.flow;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;

/** 热点助手通过它把自己的 Binder 送进来。只认 shell 和 root，别的应用调用一律拒绝。 */
public final class ShellProvider extends ContentProvider {
    @Override public boolean onCreate() {
        return true;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (uid != 2000 && uid != 0) throw new SecurityException("uid " + uid);
        IBinder binder = extras == null ? null : extras.getBinder("shell");
        if ("attach".equals(method) && binder != null) {
            Helper.attach(getContext(), binder, extras.getInt("version"), extras.getInt("port"));
        }
        return null;
    }

    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
}