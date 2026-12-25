package com.rawafid.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;

/** مولّد حركة مستقل عن روافد. جافا خالصة لأن حزمة الاختبار لا تحمل مكتبات التطبيق. */
public class Traffic extends ContentProvider {
    @Override public Bundle call(String method, String arg, Bundle extras) {
        Bundle b = new Bundle();
        try {
            if (method.equals("dns")) {
                b.putString("r", InetAddress.getByName(arg).getHostAddress());
                return b;
            }
            System.setProperty("http.keepAlive", "false");
            HttpURLConnection c = (HttpURLConnection) new URL(arg).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            long n = 0, t0 = System.nanoTime();
            int rate = extras == null ? 0 : extras.getInt("rate"); // بايت/ث، و0 دون حد
            StringBuilder head = new StringBuilder();
            try (InputStream i = c.getInputStream()) {
                byte[] x = new byte[32768];
                for (int k; (k = i.read(x)) > 0; ) {
                    n += k;
                    if (head.length() < 2000) head.append(new String(x, 0, Math.min(k, 2000)));
                    if (rate > 0) Thread.sleep(Math.max(0, n * 1000 / rate - (System.nanoTime() - t0) / 1000000));
                }
            }
            c.disconnect();
            b.putLong("n", n);
            b.putString("r", head.toString());
        } catch (Exception e) {
            b.putString("e", e.toString());
        }
        return b;
    }
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
