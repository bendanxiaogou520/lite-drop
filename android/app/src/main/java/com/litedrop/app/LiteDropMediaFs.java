package com.litedrop.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.MediaStore;
import android.util.Log;
import android.util.Size;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Helper for LiteDrop 2.0 phone-side media gallery, thumbnails, Range streaming,
 * /sdcard file manager, ZIP streaming, storage audit, and device ring/wake.
 */
final class LiteDropMediaFs {

    private static final String TAG = "LiteDropMediaFs";
    private static final long THUMB_CACHE_MAX_BYTES = 50L * 1024L * 1024L;
    private static final String RING_CHANNEL_ID = "litedrop_ring_channel";
    private static final int RING_NOTIF_ID = 53319;

    private static final Object RING_LOCK = new Object();
    private static Ringtone activeRingtone;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static Runnable stopRingRunnable;

    private LiteDropMediaFs() {}

    static boolean hasAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }

    static File getSdcardRoot() {
        File ext = Environment.getExternalStorageDirectory();
        return ext != null ? ext : new File("/sdcard");
    }

    static File resolveSafeSdcardFile(String rawPath) {
        File root = getSdcardRoot();
        if (rawPath == null || rawPath.trim().isEmpty() || "/sdcard".equals(rawPath.trim()) || "/".equals(rawPath.trim())) {
            return root;
        }
        String p = rawPath.trim();
        if (p.startsWith("/sdcard/")) {
            p = new File(root, p.substring("/sdcard/".length())).getPath();
        }
        File f = new File(p);
        try {
            String rootCanon = root.getCanonicalPath();
            String fileCanon = f.getCanonicalPath();
            if (fileCanon.equals(rootCanon) || fileCanon.startsWith(rootCanon + File.separator)) {
                return new File(fileCanon);
            }
        } catch (IOException ignored) {}
        return null;
    }

    private static boolean isScreenshotPath(String path, String name) {
        String p = path != null ? path.toLowerCase(Locale.ROOT) : "";
        String n = name != null ? name.toLowerCase(Locale.ROOT) : "";
        return p.contains("screenshot") || p.contains("screen_shot") || p.contains("截屏")
                || n.contains("screenshot") || n.contains("screen_shot") || n.contains("截屏");
    }

    // ---- 1. Gallery Query ----
    static JSONObject queryGallery(Context ctx, String filter, int offset, int limit) throws Exception {
        if (filter == null || filter.isEmpty()) filter = "all";
        filter = filter.toLowerCase(Locale.ROOT);
        if (offset < 0) offset = 0;
        if (limit <= 0) limit = 60;
        if (limit > 200) limit = 200;

        ContentResolver resolver = ctx.getContentResolver();
        Uri uri = MediaStore.Files.getContentUri("external");
        String[] projection = new String[]{
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED,
                MediaStore.Files.FileColumns.WIDTH,
                MediaStore.Files.FileColumns.HEIGHT,
                "duration"
        };

        String selection;
        if ("photo".equals(filter) || "screenshot".equals(filter)) {
            selection = MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
        } else if ("video".equals(filter)) {
            selection = MediaStore.Files.FileColumns.MEDIA_TYPE + "=" + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
        } else {
            selection = MediaStore.Files.FileColumns.MEDIA_TYPE + " IN ("
                    + MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE + ","
                    + MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO + ")";
        }

        JSONArray items = new JSONArray();
        int total = 0;
        try (Cursor c = resolver.query(uri, projection, selection, null, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")) {
            if (c != null) {
                int idxId = c.getColumnIndex(MediaStore.Files.FileColumns._ID);
                int idxName = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME);
                int idxData = c.getColumnIndex(MediaStore.Files.FileColumns.DATA);
                int idxType = c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE);
                int idxMime = c.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE);
                int idxSize = c.getColumnIndex(MediaStore.Files.FileColumns.SIZE);
                int idxMtime = c.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED);
                int idxW = c.getColumnIndex(MediaStore.Files.FileColumns.WIDTH);
                int idxH = c.getColumnIndex(MediaStore.Files.FileColumns.HEIGHT);
                int idxDur = c.getColumnIndex("duration");

                while (c.moveToNext()) {
                    long id = idxId >= 0 ? c.getLong(idxId) : 0L;
                    String name = idxName >= 0 ? c.getString(idxName) : "";
                    String path = idxData >= 0 ? c.getString(idxData) : "";
                    int mediaType = idxType >= 0 ? c.getInt(idxType) : 0;
                    String mime = idxMime >= 0 ? c.getString(idxMime) : "";
                    long size = idxSize >= 0 ? c.getLong(idxSize) : 0L;
                    long mtimeSec = idxMtime >= 0 ? c.getLong(idxMtime) : 0L;
                    int width = idxW >= 0 ? c.getInt(idxW) : 0;
                    int height = idxH >= 0 ? c.getInt(idxH) : 0;
                    long duration = idxDur >= 0 ? c.getLong(idxDur) : 0L;

                    if (name == null || name.isEmpty()) {
                        name = path != null ? new File(path).getName() : ("media_" + id);
                    }
                    boolean isShot = isScreenshotPath(path, name);
                    if ("screenshot".equals(filter) && !isShot) {
                        continue;
                    }
                    if (total >= offset && items.length() < limit) {
                        JSONObject item = new JSONObject();
                        item.put("id", id);
                        item.put("name", name);
                        item.put("path", path != null ? path : "");
                        item.put("kind", mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ? "video" : "image");
                        item.put("mime", mime != null ? mime : "");
                        item.put("size", size);
                        item.put("mtime", mtimeSec * 1000L);
                        item.put("width", width);
                        item.put("height", height);
                        item.put("duration", duration);
                        item.put("isScreenshot", isShot);
                        items.put(item);
                    }
                    total++;
                }
            }
        } catch (SecurityException se) {
            Log.w(TAG, "queryGallery SecurityException: " + se.getMessage());
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("filter", filter);
        resp.put("offset", offset);
        resp.put("limit", limit);
        resp.put("total", total);
        resp.put("hasAllFilesPerm", hasAllFilesPermission());
        resp.put("items", items);
        return resp;
    }

    // ---- 2. Thumbnail Generation + 50MB LRU Cache ----
    static File getOrCreateThumb(Context ctx, long mediaId, String fallbackPath) {
        File safeFallback = null;
        if (fallbackPath != null && !fallbackPath.trim().isEmpty()) {
            safeFallback = resolveSafeSdcardFile(fallbackPath);
            if (mediaId <= 0 && safeFallback == null) {
                return null;
            }
        }

        File cacheDir = new File(ctx.getCacheDir(), "thumbs");
        if (!cacheDir.exists()) cacheDir.mkdirs();

        String safeFallbackKey = safeFallback != null ? safeFallback.getAbsolutePath() : "";
        String cacheKey = mediaId > 0
                ? String.valueOf(mediaId)
                : ("p_" + Integer.toHexString(safeFallbackKey.hashCode()));
        File cached = new File(cacheDir, cacheKey + ".jpg");
        if (cached.exists() && cached.length() > 0) {
            //noinspection ResultOfMethodCallIgnored
            cached.setLastModified(System.currentTimeMillis());
            return cached;
        }

        Bitmap bmp = null;
        File resolvedFile = safeFallback;
        boolean isVideo = false;

        if (mediaId > 0) {
            ContentResolver resolver = ctx.getContentResolver();
            Uri filesUri = MediaStore.Files.getContentUri("external");
            try (Cursor c = resolver.query(
                    filesUri,
                    new String[]{MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.Files.FileColumns.DATA},
                    MediaStore.Files.FileColumns._ID + "=?",
                    new String[]{String.valueOf(mediaId)},
                    null)) {
                if (c != null && c.moveToFirst()) {
                    int mt = c.getInt(0);
                    isVideo = (mt == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO);
                    String mediaData = c.getString(1);
                    if (mediaData != null && !mediaData.isEmpty()) {
                        resolvedFile = resolveSafeSdcardFile(mediaData);
                    }
                }
            } catch (Exception ignored) {}

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri contentUri = isVideo
                        ? ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, mediaId)
                        : ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId);
                try {
                    bmp = resolver.loadThumbnail(contentUri, new Size(320, 320), null);
                } catch (Exception ignored) {}
            }
        }

        if (bmp == null && resolvedFile != null && resolvedFile.exists() && resolvedFile.isFile()) {
            String low = resolvedFile.getName().toLowerCase(Locale.ROOT);
            if (!isVideo) {
                isVideo = low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".mkv")
                        || low.endsWith(".avi") || low.endsWith(".webm") || low.endsWith(".3gp");
            }
            if (isVideo) {
                bmp = decodeVideoThumb(resolvedFile);
            } else {
                bmp = decodeSampledImage(resolvedFile, 320, 320);
            }
        }

        if (bmp == null) return null;

        try (FileOutputStream fos = new FileOutputStream(cached)) {
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, fos);
            fos.flush();
        } catch (Exception e) {
            Log.w(TAG, "Failed saving thumb: " + e.getMessage());
            //noinspection ResultOfMethodCallIgnored
            cached.delete();
            return null;
        } finally {
            bmp.recycle();
        }

        evictThumbCacheIfNeeded(cacheDir);
        return cached;
    }

    private static Bitmap decodeVideoThumb(File f) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return ThumbnailUtils.createVideoThumbnail(f, new Size(320, 320), null);
            } catch (Exception ignored) {}
        }
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            Bitmap frame = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (frame == null) frame = mmr.getFrameAtTime();
            if (frame != null) {
                return scaleDownBitmap(frame, 320);
            }
        } catch (Exception ignored) {
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
        return null;
    }

    private static Bitmap decodeSampledImage(File f, int reqW, int reqH) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
            int inSample = 1;
            int halfW = opts.outWidth / 2;
            int halfH = opts.outHeight / 2;
            while ((halfW / inSample) >= reqW && (halfH / inSample) >= reqH) {
                inSample *= 2;
            }
            BitmapFactory.Options dec = new BitmapFactory.Options();
            dec.inSampleSize = inSample;
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), dec);
            if (bmp == null) return null;
            return scaleDownBitmap(bmp, Math.max(reqW, reqH));
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap scaleDownBitmap(Bitmap src, int maxDim) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxDim && h <= maxDim) return src;
        float ratio = Math.min((float) maxDim / w, (float) maxDim / h);
        int nw = Math.max(1, Math.round(w * ratio));
        int nh = Math.max(1, Math.round(h * ratio));
        Bitmap scaled = Bitmap.createScaledBitmap(src, nw, nh, true);
        if (scaled != src) src.recycle();
        return scaled;
    }

    private static void evictThumbCacheIfNeeded(File cacheDir) {
        File[] files = cacheDir.listFiles();
        if (files == null || files.length == 0) return;
        long total = 0L;
        for (File f : files) total += f.length();
        if (total <= THUMB_CACHE_MAX_BYTES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        long target = (long) (THUMB_CACHE_MAX_BYTES * 0.8);
        for (File f : files) {
            if (total <= target) break;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    // ---- 3. HTTP Range Streaming ----
    static void streamFileWithRange(OutputStream out, File file, String mime, String rangeHeader, boolean headOnly, boolean asDownload) throws IOException {
        long fileLen = file.length();
        long start = 0L;
        long end = fileLen > 0 ? fileLen - 1 : 0L;
        boolean isPartial = false;

        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
            String spec = rangeHeader.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String sStr = spec.substring(0, dash).trim();
                String eStr = spec.substring(dash + 1).trim();
                try {
                    if (sStr.isEmpty() && !eStr.isEmpty()) {
                        long suffix = Long.parseLong(eStr);
                        start = Math.max(0L, fileLen - suffix);
                        end = Math.max(start, fileLen - 1);
                    } else {
                        start = Long.parseLong(sStr);
                        end = eStr.isEmpty() ? (fileLen - 1) : Long.parseLong(eStr);
                    }
                    if (start < 0) start = 0;
                    if (end >= fileLen) end = fileLen - 1;
                    if (start > end || start >= fileLen) {
                        String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                + "Content-Range: bytes */" + fileLen + "\r\n"
                                + "Access-Control-Allow-Origin: *\r\n"
                                + "Connection: close\r\n\r\n";
                        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        return;
                    }
                    isPartial = true;
                } catch (NumberFormatException ignored) {}
            }
        }

        long contentLen = fileLen == 0 ? 0L : (end - start + 1L);
        StringBuilder sb = new StringBuilder();
        sb.append(isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        sb.append("Content-Type: ").append(mime).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Content-Length: ").append(contentLen).append("\r\n");
        if (isPartial) {
            sb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileLen).append("\r\n");
        }
        if (asDownload) {
            String encName = URLEncoder.encode(file.getName(), "UTF-8").replace("+", "%20");
            sb.append("Content-Disposition: attachment; filename*=UTF-8''").append(encName).append("\r\n");
        }
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();

        if (headOnly || contentLen == 0L) return;

        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(start);
            byte[] buf = new byte[65536];
            long remaining = contentLen;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int n = raf.read(buf, 0, toRead);
                if (n < 0) break;
                out.write(buf, 0, n);
                remaining -= n;
            }
            out.flush();
        }
    }

    // ---- 4. /sdcard File Manager ----
    static JSONObject listDirectory(String rawPath, String query) throws Exception {
        File root = getSdcardRoot();
        File dir = resolveSafeSdcardFile(rawPath);
        if (dir == null || !dir.exists() || !dir.isDirectory()) {
            dir = root;
        }
        String rootCanon = root.getCanonicalPath();
        String dirCanon = dir.getCanonicalPath();
        String parent = "";
        if (!dirCanon.equals(rootCanon)) {
            File p = dir.getParentFile();
            if (p != null) parent = p.getCanonicalPath();
        }

        List<File> collected = new ArrayList<>();
        if (query != null && !query.trim().isEmpty()) {
            String qLow = query.trim().toLowerCase(Locale.ROOT);
            searchRecursive(dir, qLow, 0, 5, 200, collected);
        } else {
            File[] children = dir.listFiles();
            if (children != null) {
                Collections.addAll(collected, children);
            }
        }

        Collections.sort(collected, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });

        JSONArray items = new JSONArray();
        for (File f : collected) {
            JSONObject obj = new JSONObject();
            boolean isDir = f.isDirectory();
            String name = f.getName();
            obj.put("name", name);
            obj.put("path", f.getAbsolutePath());
            obj.put("isDir", isDir);
            obj.put("size", isDir ? 0L : f.length());
            obj.put("mtime", f.lastModified());
            obj.put("kind", isDir ? "dir" : LiteDropServer.inferKindStatic(name));
            obj.put("mime", isDir ? "" : LiteDropServer.inferMimeStatic(name));
            items.put(obj);
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("path", dirCanon);
        resp.put("parent", parent);
        resp.put("hasAllFilesPerm", hasAllFilesPermission());
        resp.put("items", items);
        return resp;
    }

    private static void searchRecursive(File dir, String qLow, int depth, int maxDepth, int maxResults, List<File> out) {
        if (depth > maxDepth || out.size() >= maxResults) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (out.size() >= maxResults) return;
            String name = f.getName();
            if (depth <= 1 && ("Android".equals(name) || name.startsWith("."))) continue;
            if (name.toLowerCase(Locale.ROOT).contains(qLow)) {
                out.add(f);
            }
            if (f.isDirectory()) {
                searchRecursive(f, qLow, depth + 1, maxDepth, maxResults, out);
            }
        }
    }

    static boolean deletePathAndMediaStore(Context ctx, String rawPath) {
        File target = resolveSafeSdcardFile(rawPath);
        if (target == null) return false;
        File root = getSdcardRoot();
        try {
            if (target.getCanonicalPath().equals(root.getCanonicalPath())) return false;
        } catch (IOException e) {
            return false;
        }

        boolean ok = deleteRecursive(ctx, target);
        try {
            ctx.getContentResolver().delete(
                    MediaStore.Files.getContentUri("external"),
                    MediaStore.Files.FileColumns.DATA + "=?",
                    new String[]{target.getAbsolutePath()}
            );
        } catch (Exception ignored) {}
        return ok || !target.exists();
    }

    private static boolean deleteRecursive(Context ctx, File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(ctx, c);
            }
        }
        boolean deleted = f.delete();
        if (!deleted && !f.isDirectory()) {
            try {
                int rows = ctx.getContentResolver().delete(
                        MediaStore.Files.getContentUri("external"),
                        MediaStore.Files.FileColumns.DATA + "=?",
                        new String[]{f.getAbsolutePath()}
                );
                if (rows > 0) deleted = true;
            } catch (Exception ignored) {}
        }
        return deleted;
    }

    static boolean deleteMediaId(Context ctx, long mediaId) {
        if (mediaId <= 0) return false;
        try {
            Uri uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), mediaId);
            return ctx.getContentResolver().delete(uri, null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- 5. Streaming ZIP over HTTP Chunked Transfer ----
    static void streamZipResponse(OutputStream rawOut, List<File> targets, String zipName) throws IOException {
        if (zipName == null || zipName.trim().isEmpty()) zipName = "litedrop_files.zip";
        if (!zipName.toLowerCase(Locale.ROOT).endsWith(".zip")) zipName += ".zip";
        String encName = URLEncoder.encode(zipName, "UTF-8").replace("+", "%20");

        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/zip\r\n"
                + "Content-Disposition: attachment; filename*=UTF-8''" + encName + "\r\n"
                + "Transfer-Encoding: chunked\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        rawOut.write(hdr.getBytes(StandardCharsets.US_ASCII));
        rawOut.flush();

        ChunkedHttpOutputStream chunkedOut = new ChunkedHttpOutputStream(rawOut);
        try (ZipOutputStream zos = new ZipOutputStream(chunkedOut)) {
            zos.setMethod(ZipOutputStream.DEFLATED);
            zos.setLevel(Deflater.BEST_SPEED);
            byte[] buf = new byte[65536];
            for (File f : targets) {
                if (f == null || !f.exists()) continue;
                addFileToZip(zos, f, f.getName(), buf);
            }
            zos.finish();
        }
        chunkedOut.finish();
        rawOut.flush();
    }

    private static void addFileToZip(ZipOutputStream zos, File file, String entryPath, byte[] buf) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null || children.length == 0) {
                ZipEntry ze = new ZipEntry(entryPath + "/");
                zos.putNextEntry(ze);
                zos.closeEntry();
                return;
            }
            for (File c : children) {
                addFileToZip(zos, c, entryPath + "/" + c.getName(), buf);
            }
        } else if (file.isFile() && file.canRead()) {
            ZipEntry ze = new ZipEntry(entryPath);
            ze.setTime(file.lastModified());
            zos.putNextEntry(ze);
            try (FileInputStream fis = new FileInputStream(file)) {
                int n;
                while ((n = fis.read(buf)) >= 0) {
                    if (n > 0) zos.write(buf, 0, n);
                }
            }
            zos.closeEntry();
        }
    }

    private static final class ChunkedHttpOutputStream extends OutputStream {
        private final OutputStream out;
        private final byte[] buffer = new byte[32768];
        private int count = 0;
        private boolean finished = false;

        ChunkedHttpOutputStream(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            if (count >= buffer.length) flushBuffer();
            buffer[count++] = (byte) b;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                int space = buffer.length - count;
                int take = Math.min(space, len);
                System.arraycopy(b, off, buffer, count, take);
                count += take;
                off += take;
                len -= take;
                if (count >= buffer.length) flushBuffer();
            }
        }

        private void flushBuffer() throws IOException {
            if (count <= 0) return;
            String hex = Integer.toHexString(count) + "\r\n";
            out.write(hex.getBytes(StandardCharsets.US_ASCII));
            out.write(buffer, 0, count);
            out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            count = 0;
        }

        @Override
        public void flush() throws IOException {
            flushBuffer();
            out.flush();
        }

        void finish() throws IOException {
            if (finished) return;
            finished = true;
            flushBuffer();
            out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
    }

    // ---- 6. Storage Audit ----
    private static final class AuditItem {
        final String name;
        final String path;
        final long size;
        final long mtime;
        final String kind;
        final String category;

        AuditItem(String name, String path, long size, long mtime, String kind, String category) {
            this.name = name;
            this.path = path;
            this.size = size;
            this.mtime = mtime;
            this.kind = kind;
            this.category = category;
        }
    }

    private static final class CatStats {
        int count = 0;
        long bytes = 0L;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("count", count);
            o.put("bytes", bytes);
            return o;
        }
    }

    static JSONObject runStorageAudit() throws Exception {
        File root = getSdcardRoot();
        StatFs sf = new StatFs(root.getAbsolutePath());
        long totalBytes = sf.getTotalBytes();
        long freeBytes = sf.getAvailableBytes();
        long usedBytes = Math.max(0L, totalBytes - freeBytes);

        CatStats videos = new CatStats();
        CatStats photos = new CatStats();
        CatStats screenshots = new CatStats();
        CatStats apks = new CatStats();
        CatStats downloads = new CatStats();

        PriorityQueue<AuditItem> top50 = new PriorityQueue<>(51, Comparator.comparingLong(a -> a.size));
        String downloadRoot = new File(root, Environment.DIRECTORY_DOWNLOADS).getAbsolutePath().toLowerCase(Locale.ROOT);

        walkForAudit(root, 0, downloadRoot, videos, photos, screenshots, apks, downloads, top50);

        List<AuditItem> sorted = new ArrayList<>(top50);
        sorted.sort((a, b) -> Long.compare(b.size, a.size));

        JSONArray topArr = new JSONArray();
        for (AuditItem it : sorted) {
            JSONObject o = new JSONObject();
            o.put("name", it.name);
            o.put("path", it.path);
            o.put("size", it.size);
            o.put("mtime", it.mtime);
            o.put("kind", it.kind);
            o.put("category", it.category);
            topArr.put(o);
        }

        JSONObject cats = new JSONObject();
        cats.put("videos", videos.toJson());
        cats.put("photos", photos.toJson());
        cats.put("screenshots", screenshots.toJson());
        cats.put("apks", apks.toJson());
        cats.put("downloads", downloads.toJson());

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("hasAllFilesPerm", hasAllFilesPermission());
        resp.put("totalBytes", totalBytes);
        resp.put("freeBytes", freeBytes);
        resp.put("usedBytes", usedBytes);
        resp.put("categories", cats);
        resp.put("topFiles", topArr);
        return resp;
    }

    private static void walkForAudit(
            File dir, int depth, String downloadRoot,
            CatStats videos, CatStats photos, CatStats screenshots, CatStats apks, CatStats downloads,
            PriorityQueue<AuditItem> top50
    ) {
        if (depth > 9 || dir == null || !dir.canRead()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String name = f.getName();
            if (f.isDirectory()) {
                if (depth == 0 && "Android".equals(name)) continue;
                if (name.startsWith(".")) continue;
                walkForAudit(f, depth + 1, downloadRoot, videos, photos, screenshots, apks, downloads, top50);
            } else if (f.isFile()) {
                long sz = f.length();
                if (sz <= 0) continue;
                String path = f.getAbsolutePath();
                String lowPath = path.toLowerCase(Locale.ROOT);
                String lowName = name.toLowerCase(Locale.ROOT);
                String kind = LiteDropServer.inferKindStatic(name);
                String cat = "other";

                if (lowName.endsWith(".apk")) {
                    apks.count++;
                    apks.bytes += sz;
                    cat = "apks";
                } else if ("video".equals(kind)) {
                    videos.count++;
                    videos.bytes += sz;
                    cat = "videos";
                } else if ("image".equals(kind)) {
                    if (isScreenshotPath(lowPath, lowName)) {
                        screenshots.count++;
                        screenshots.bytes += sz;
                        cat = "screenshots";
                    } else {
                        photos.count++;
                        photos.bytes += sz;
                        cat = "photos";
                    }
                }
                if (lowPath.startsWith(downloadRoot)) {
                    downloads.count++;
                    downloads.bytes += sz;
                    if ("other".equals(cat)) cat = "downloads";
                }

                if (top50.size() < 50) {
                    top50.offer(new AuditItem(name, path, sz, f.lastModified(), kind, cat));
                } else if (top50.peek() != null && sz > top50.peek().size) {
                    top50.poll();
                    top50.offer(new AuditItem(name, path, sz, f.lastModified(), kind, cat));
                }
            }
        }
    }

    // ---- 7. Device Ring & Wake ----
    static void handleRing(Context ctx, boolean stop) {
        synchronized (RING_LOCK) {
            if (stopRingRunnable != null) {
                MAIN_HANDLER.removeCallbacks(stopRingRunnable);
                stopRingRunnable = null;
            }
            if (activeRingtone != null) {
                try { activeRingtone.stop(); } catch (Exception ignored) {}
                activeRingtone = null;
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (stop) {
                if (nm != null) nm.cancel(RING_NOTIF_ID);
                return;
            }

            try {
                Uri ringUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                if (ringUri == null) ringUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
                if (ringUri == null) ringUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                Ringtone rt = RingtoneManager.getRingtone(ctx, ringUri);
                if (rt != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        rt.setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
                    }
                    rt.play();
                    activeRingtone = rt;
                }
            } catch (Exception e) {
                Log.w(TAG, "Ringtone play failed: " + e.getMessage());
            }

            try {
                if (nm != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(RING_CHANNEL_ID) == null) {
                        NotificationChannel ch = new NotificationChannel(RING_CHANNEL_ID, "查找手机响铃", NotificationManager.IMPORTANCE_HIGH);
                        nm.createNotificationChannel(ch);
                    }
                    Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                            ? new Notification.Builder(ctx, RING_CHANNEL_ID)
                            : new Notification.Builder(ctx);
                    b.setContentTitle("轻传 · 正在查找手机")
                            .setContentText("电脑端触发了响铃查找（8 秒后自动停止）")
                            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                            .setAutoCancel(true);
                    nm.notify(RING_NOTIF_ID, b.build());
                }
            } catch (Exception ignored) {}

            stopRingRunnable = () -> handleRing(ctx, true);
            MAIN_HANDLER.postDelayed(stopRingRunnable, 8000L);
        }
    }

    @SuppressWarnings("deprecation")
    static void wakeScreen(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE,
                        "litedrop:wake"
                );
                wl.acquire(3000L);
            }
        } catch (Exception ignored) {}
    }
}
