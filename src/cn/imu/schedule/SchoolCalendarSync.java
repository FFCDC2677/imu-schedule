package cn.imu.schedule;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches official school calendars strictly from Inner Mongolia University (*.imu.edu.cn)
 * and caches them offline in app-private storage.
 */
public final class SchoolCalendarSync {
    private static final String INDEX_URL = "https://uaa.imu.edu.cn/index/xl.htm";
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
    private static final int MAX_OFFICIAL_ITEMS = 4;
    private static final int MAX_DOWNLOAD_BYTES = 16 * 1024 * 1024;
    private static final int MAX_INDEX_BYTES = 512 * 1024;

    private SchoolCalendarSync() {}

    private static File getDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "school_calendars");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static File getIndexFile(Context ctx) {
        return new File(getDir(ctx), "index.json");
    }

    private static boolean isSafeFileName(String fn) {
        return fn != null && !fn.isEmpty() && !fn.contains("/") && !fn.contains("\\") && !fn.contains("..");
    }

    /**
     * 仅允许访问内蒙古大学官方域名：
     * - 防范反斜杠与 userinfo (@) 造成的 URL 解析绕过；
     * - 仅允许 HTTPS，除教务处官网 uaa.imu.edu.cn 兼容旧附件链接外禁止明文 HTTP。
     */
    private static boolean isAllowedImuUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        if (url.indexOf('\\') >= 0 || url.indexOf('\r') >= 0 || url.indexOf('\n') >= 0) return false;
        try {
            Uri u = Uri.parse(url);
            String scheme = u.getScheme();
            String host = u.getHost();
            if (scheme == null || host == null) return false;
            if (u.getUserInfo() != null) return false;
            URI jUri = new URI(url);
            if (jUri.getUserInfo() != null) return false;
            String jHost = jUri.getHost();
            if (jHost == null || !host.equalsIgnoreCase(jHost)) return false;

            String sl = scheme.toLowerCase(Locale.ROOT);
            String hl = host.toLowerCase(Locale.ROOT);
            if (!hl.matches("^[a-z0-9.-]+$")) return false;
            boolean isImu = "imu.edu.cn".equals(hl) || hl.endsWith(".imu.edu.cn");
            if (!isImu) return false;
            if ("https".equals(sl)) return true;
            return "http".equals(sl) && "uaa.imu.edu.cn".equals(hl);
        } catch (Exception e) {
            return false;
        }
    }

    private static String resolveUrl(String baseUrl, String rel) {
        if (rel == null) return null;
        String r = rel.trim().replace("&amp;", "&");
        if (r.isEmpty()) return null;
        try {
            return new URL(new URL(baseUrl), r).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] httpGetBytes(String urlStr, String referer) throws Exception {
        String current = urlStr;
        for (int hops = 0; hops < 4; hops++) {
            if (!isAllowedImuUrl(current)) {
                throw new SecurityException("Blocked non-IMU host: " + current);
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("User-Agent", UA);
            if (referer != null) conn.setRequestProperty("Referer", referer);
            try {
                int code = conn.getResponseCode();
                if (conn.getURL() != null && !isAllowedImuUrl(conn.getURL().toString())) {
                    throw new SecurityException("Blocked non-IMU host");
                }
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    current = resolveUrl(current, loc);
                    if (current == null) throw new Exception("Invalid redirect");
                    continue;
                }
                if (code != 200) {
                    throw new Exception("HTTP " + code);
                }
                long expected = conn.getContentLengthLong();
                if (expected > MAX_DOWNLOAD_BYTES) {
                    throw new Exception("File too large");
                }
                try (InputStream is = conn.getInputStream();
                     ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[16384];
                    int n;
                    int total = 0;
                    while ((n = is.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_DOWNLOAD_BYTES) throw new Exception("File too large");
                        bos.write(buf, 0, n);
                    }
                    if (expected > 0 && total != expected) {
                        throw new Exception("Incomplete download (" + total + "/" + expected + ")");
                    }
                    return bos.toByteArray();
                }
            } finally {
                conn.disconnect();
            }
        }
        throw new Exception("Too many redirects");
    }

    private static String detectImageExt(byte[] data) {
        if (data == null || data.length < 12) return null;
        if ((data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47) return "png";
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8) return "jpg";
        if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') return "webp";
        return null;
    }

    private static boolean isPdf(byte[] data) {
        return data != null && data.length > 8
                && data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F';
    }

    private static byte[] renderPdfFirstPageToPng(Context ctx, byte[] pdfBytes) throws Exception {
        File tmpPdf = new File(ctx.getCacheDir(), "tmp_imu_cal.pdf");
        try (FileOutputStream fos = new FileOutputStream(tmpPdf)) {
            fos.write(pdfBytes);
        }
        try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer renderer = new PdfRenderer(pfd)) {
            if (renderer.getPageCount() <= 0) throw new Exception("Empty PDF");
            try (PdfRenderer.Page page = renderer.openPage(0)) {
                int pw = Math.max(1, page.getWidth());
                int ph = Math.max(1, page.getHeight());
                float scale = Math.min(2.5f, 2000f / Math.max(pw, ph));
                int w = Math.max(1, Math.round(pw * scale));
                int h = Math.max(1, Math.round(ph * scale));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                try {
                    Canvas c = new Canvas(bmp);
                    c.drawColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.PNG, 95, out);
                    return out.toByteArray();
                } finally {
                    bmp.recycle();
                }
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmpPdf.delete();
        }
    }

    private static void writeAtomic(File target, byte[] data) throws Exception {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.flush();
        }
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static JSONArray loadIndexArray(Context ctx) {
        File f = getIndexFile(ctx);
        if (!f.exists() || f.length() > MAX_INDEX_BYTES) return new JSONArray();
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = fis.read(buf)) != -1) {
                total += n;
                if (total > MAX_INDEX_BYTES) return new JSONArray();
                bos.write(buf, 0, n);
            }
            return new JSONArray(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static void saveIndexArray(Context ctx, JSONArray arr) throws Exception {
        writeAtomic(getIndexFile(ctx), arr.toString().getBytes(StandardCharsets.UTF_8));
    }

    public static String getCachedListJson(Context ctx) {
        JSONArray arr = loadIndexArray(ctx);
        File dir = getDir(ctx);
        JSONArray valid = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String fn = obj.optString("file", "");
            if (!isSafeFileName(fn)) continue;
            File f = new File(dir, fn);
            if (f.exists() && f.length() > 64 && f.length() <= MAX_DOWNLOAD_BYTES) {
                valid.put(obj);
            }
        }
        return valid.toString();
    }

    public static String getCalendarDataUrl(Context ctx, String id) {
        if (id == null || id.isEmpty()) return "";
        JSONArray arr = loadIndexArray(ctx);
        File dir = getDir(ctx);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj != null && id.equals(obj.optString("id"))) {
                String fn = obj.optString("file", "");
                if (!isSafeFileName(fn)) return "";
                File f = new File(dir, fn);
                if (!f.exists() || f.length() <= 64 || f.length() > MAX_DOWNLOAD_BYTES) return "";
                try (FileInputStream fis = new FileInputStream(f);
                     ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[16384];
                    int n;
                    int total = 0;
                    while ((n = fis.read(buf)) != -1) {
                        total += n;
                        if (total > MAX_DOWNLOAD_BYTES) return "";
                        bos.write(buf, 0, n);
                    }
                    byte[] bytes = bos.toByteArray();
                    String ext = detectImageExt(bytes);
                    String mime = "png".equals(ext) ? "image/png"
                            : ("webp".equals(ext) ? "image/webp" : "image/jpeg");
                    return "data:" + mime + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
                } catch (Exception e) {
                    return "";
                }
            }
        }
        return "";
    }

    public static synchronized boolean deleteCalendar(Context ctx, String id) {
        if (ctx == null || id == null || id.isEmpty()) return false;
        try {
            JSONArray arr = loadIndexArray(ctx);
            JSONArray next = new JSONArray();
            File dir = getDir(ctx);
            boolean removed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("id"))) {
                    removed = true;
                    String fn = o.optString("file", "");
                    if (isSafeFileName(fn)) {
                        //noinspection ResultOfMethodCallIgnored
                        new File(dir, fn).delete();
                    }
                } else {
                    next.put(o);
                }
            }
            if (removed) {
                saveIndexArray(ctx, next);
            }
            return removed;
        } catch (Exception e) {
            return false;
        }
    }

    private static String extractMediaUrl(String articleHtml, String articleUrl) {
        // 1. VSB PDF.js pre-rendered image array (e.g., 2026校历)
        Matcher m1 = Pattern.compile("vsb_pdf_image_data\\s*=\\s*\\[\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
                .matcher(articleHtml);
        if (m1.find()) return resolveUrl(articleUrl, m1.group(1));

        // 2. Direct image inside vsb_content / v_news_content (e.g., 2027年校历)
        int cIdx = articleHtml.indexOf("vsb_content");
        String body = cIdx >= 0 ? articleHtml.substring(cIdx) : articleHtml;
        Matcher m2 = Pattern.compile("<img[^>]+src=[\"']([^\"']+(?:virtual_attach_file\\.vsb|__local)[^\"']*)[\"']", Pattern.CASE_INSENSITIVE)
                .matcher(body);
        if (m2.find()) return resolveUrl(articleUrl, m2.group(1));

        // 3. Fallback: embedded PDF iframe (rendered via PdfRenderer)
        Matcher m3 = Pattern.compile("showVsbpdfIframe\\(\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
                .matcher(body);
        if (m3.find()) return resolveUrl(articleUrl, m3.group(1));

        return null;
    }

    public static synchronized String syncOfficial(Context ctx) {
        JSONObject res = new JSONObject();
        try {
            byte[] idxBytes = httpGetBytes(INDEX_URL, null);
            String idxHtml = new String(idxBytes, StandardCharsets.UTF_8);

            Pattern pLink = Pattern.compile(
                    "<a[^>]+href=[\"']([^\"']*info/[^\"']+\\.htm)[\"'][^>]*>([\\s\\S]*?)</a>",
                    Pattern.CASE_INSENSITIVE);
            Matcher m = pLink.matcher(idxHtml);

            List<String[]> found = new ArrayList<>();
            List<String> seenIds = new ArrayList<>();
            while (m.find() && found.size() < MAX_OFFICIAL_ITEMS) {
                String href = m.group(1);
                String rawText = m.group(2).replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
                Matcher idM = Pattern.compile("(\\d+)\\.htm$").matcher(href);
                if (!idM.find()) continue;
                String id = idM.group(1);
                if (seenIds.contains(id)) continue;

                // Clean title: remove leading "MM-DD YYYY" date and trailing "详情"
                String dateStr = "";
                Matcher dm = Pattern.compile("^(\\d{2}-\\d{2})\\s+(20\\d{2})\\s+").matcher(rawText);
                String title = rawText;
                if (dm.find()) {
                    dateStr = dm.group(2) + "-" + dm.group(1);
                    title = rawText.substring(dm.end()).trim();
                }
                title = title.replaceAll("\\s*详情$", "").trim();
                if (title.isEmpty()) title = "内大校历 " + id;
                if (!title.contains("校历")) continue;

                String artUrl = resolveUrl(INDEX_URL, href);
                if (artUrl == null || !isAllowedImuUrl(artUrl)) continue;
                seenIds.add(id);
                found.add(new String[]{id, title, dateStr, artUrl});
            }

            if (found.isEmpty()) {
                res.put("ok", false);
                res.put("error", "未在教务处校历页找到校历条目");
                return res.toString();
            }

            File dir = getDir(ctx);
            JSONArray oldArr = loadIndexArray(ctx);
            JSONArray newArr = new JSONArray();
            int newlyDownloaded = 0;

            for (String[] item : found) {
                String id = item[0];
                String title = item[1];
                String dateStr = item[2];
                String artUrl = item[3];

                // Check if already cached
                String existingFile = null;
                for (int i = 0; i < oldArr.length(); i++) {
                    JSONObject o = oldArr.optJSONObject(i);
                    if (o != null && id.equals(o.optString("id"))) {
                        String fn = o.optString("file", "");
                        if (isSafeFileName(fn)) {
                            File cached = new File(dir, fn);
                            if (cached.exists() && cached.length() > 64) {
                                existingFile = fn;
                                break;
                            }
                        }
                    }
                }

                String savedFile = existingFile;
                if (savedFile == null) {
                    try {
                        byte[] artBytes = httpGetBytes(artUrl, INDEX_URL);
                        String artHtml = new String(artBytes, StandardCharsets.UTF_8);
                        String mediaUrl = extractMediaUrl(artHtml, artUrl);
                        if (mediaUrl != null && isAllowedImuUrl(mediaUrl)) {
                            byte[] media = null;
                            for (int attempt = 0; attempt < 2; attempt++) {
                                try {
                                    media = httpGetBytes(mediaUrl, artUrl);
                                    break;
                                } catch (Exception ignored) {
                                }
                            }
                            if (media != null) {
                                String ext = detectImageExt(media);
                                if (ext != null) {
                                    savedFile = "cal_" + id + "." + ext;
                                    writeAtomic(new File(dir, savedFile), media);
                                    newlyDownloaded++;
                                } else if (isPdf(media)) {
                                    byte[] png = renderPdfFirstPageToPng(ctx, media);
                                    savedFile = "cal_" + id + ".png";
                                    writeAtomic(new File(dir, savedFile), png);
                                    newlyDownloaded++;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }

                if (savedFile != null) {
                    JSONObject entry = new JSONObject();
                    entry.put("id", id);
                    entry.put("title", title);
                    entry.put("date", dateStr);
                    entry.put("source", "教务处官网");
                    entry.put("file", savedFile);
                    newArr.put(entry);
                }
            }

            // 保留历史已缓存但本次未抓到的旧校历（不删除旧缓存文件）
            HashSet<String> addedIds = new HashSet<>();
            for (int i = 0; i < newArr.length(); i++) {
                JSONObject o = newArr.optJSONObject(i);
                if (o != null) addedIds.add(o.optString("id", ""));
            }
            for (int i = 0; i < oldArr.length(); i++) {
                JSONObject o = oldArr.optJSONObject(i);
                if (o == null) continue;
                String oid = o.optString("id", "");
                String fn = o.optString("file", "");
                if (!oid.isEmpty() && !addedIds.contains(oid) && isSafeFileName(fn)) {
                    File oldFile = new File(dir, fn);
                    if (oldFile.exists() && oldFile.length() > 64) {
                        newArr.put(o);
                        addedIds.add(oid);
                    }
                }
            }

            if (newArr.length() == 0) {
                res.put("ok", false);
                res.put("error", "校历图片下载失败，请检查网络连接后重试");
                return res.toString();
            }

            saveIndexArray(ctx, newArr);
            res.put("ok", true);
            res.put("downloaded", newlyDownloaded);
            res.put("items", newArr);
            return res.toString();
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", "连接教务处官网失败：" + (e.getMessage() != null ? e.getMessage() : "网络异常"));
            } catch (Exception ignored) {}
            return res.toString();
        }
    }
}
