package com.duck.gallery;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Lets the video player inside the app read an encrypted video as if it were a normal file, decrypting only the
 * parts being played, in memory. Not exported: no other app can reach it, and it answers nothing while the vault is locked.
 */
public class VaultProvider extends ContentProvider {
    static final String AUTH = "com.duck.gallery.vault";
    private HandlerThread thread;
    private Handler handler;

    static Uri uri(File f) {
        String n = f.getName();
        return new Uri.Builder().scheme("content").authority(AUTH).appendPath(n.substring(0, n.length() - 4)).build();
    }

    @Override public boolean onCreate() {
        Vault.init(getContext());
        thread = new HandlerThread("vault-io");
        thread.start();
        handler = new Handler(thread.getLooper());
        return true;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String id = uri.getLastPathSegment();
        if (id == null || !id.matches("[0-9a-f]{32}") || !mode.equals("r")) throw new FileNotFoundException();
        final VaultCrypto.Reader reader;
        try {
            reader = Vault.reader(new File(Vault.DIR, id + ".avt"));
        } catch (IOException e) {
            throw new FileNotFoundException("bloqueada");
        }
        try {
            StorageManager sm = getContext().getSystemService(StorageManager.class);
            return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
                @Override public long onGetSize() { return reader.getSize(); }
                @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
                    try {
                        int got = 0;
                        while (got < size) {
                            int n = reader.readAt(offset + got, data, got, size - got);
                            if (n <= 0) break;
                            got += n;
                        }
                        return got;
                    } catch (IOException e) {
                        throw new ErrnoException("read", OsConstants.EIO);
                    }
                }
                @Override public void onRelease() { try { reader.close(); } catch (IOException ignored) { } }
            }, handler);
        } catch (IOException e) {
            try { reader.close(); } catch (IOException ignored) { }
            throw new FileNotFoundException();
        }
    }

    @Override public String getType(Uri uri) { return "video/*"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
