package com.epicfree.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 轻量游戏封面加载：内存 LruCache（16MB）+ 磁盘缓存 + 3 线程下载，解码时缩到 ~480px 以内省内存。 */
public final class ImageLoader {
    private static final int MAX_KB = 16 * 1024;
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(MAX_KB) {
        @Override protected int sizeOf(String key, Bitmap b) {
            return Math.max(1, b.getByteCount() / 1024);
        }
    };
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final int MAX_SIDE = 480;
    private static final long MAX_DISK_BYTES = 24L * 1024 * 1024;   // 磁盘封面缓存最多约 24MB
    private static final int MAX_DISK_FILES = 300;                  // 或最多 300 张，超出按最久未使用清理

    private ImageLoader() {}

    /** 给 ImageView 加载 url 指向的封面；列表复用/重复调用时用 tag 防串图。 */
    public static void load(Context ctx, ImageView iv, String url) {
        if (url == null || url.length() == 0) {
            iv.setTag(null);
            iv.setImageDrawable(null);
            return;
        }
        iv.setTag(url);
        Bitmap cached = MEM.get(url);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(null);
        final Context app = ctx.getApplicationContext();
        POOL.execute(() -> {
            final Bitmap bm = loadBitmap(app, url);
            if (bm == null) return;
            MEM.put(url, bm);
            H.post(() -> {
                if (url.equals(iv.getTag())) iv.setImageBitmap(bm);
            });
        });
    }

    private static Bitmap loadBitmap(Context app, String url) {
        try {
            File dir = new File(app.getCacheDir(), "img");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "g_" + Integer.toHexString(url.hashCode()) + ".img");
            byte[] data = null;
            if (f.exists() && f.length() > 0) data = readAll(f);
            if (data == null) {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", Web.DESKTOP_UA);
                c.setRequestProperty("Accept", "image/*,*/*;q=0.8");
                int code = c.getResponseCode();
                if (code != 200) { c.disconnect(); return null; }
                InputStream in = c.getInputStream();
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                c.disconnect();
                data = bo.toByteArray();
                if (data.length == 0) return null;
                try {
                    FileOutputStream fo = new FileOutputStream(f);
                    fo.write(data);
                    fo.close();
                    trimDiskCache(dir, f);
                } catch (Exception e) { Util.warn("ImageLoader", e); }
            }
            if (data == null || data.length == 0) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int sample = 1;
            while (o.outWidth / sample > MAX_SIDE || o.outHeight / sample > MAX_SIDE) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            o2.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized void trimDiskCache(File dir, File keep) {
        try {
            File[] files = dir.listFiles();
            if (files == null) return;
            long total = 0;
            int count = 0;
            for (File x : files) {
                if (x != null && x.isFile()) { total += x.length(); count++; }
            }
            if (count <= MAX_DISK_FILES && total <= MAX_DISK_BYTES) return;
            java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File x : files) {
                if (x == null || !x.isFile() || x.equals(keep)) continue;
                if (count <= MAX_DISK_FILES && total <= MAX_DISK_BYTES) break;
                long len = x.length();
                if (x.delete()) { total -= len; count--; }
            }
        } catch (Throwable e) { Util.warn("ImageLoader", e); }
    }

    private static byte[] readAll(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return bo.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }
}