package cn.makerbot.remote;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

final class AppUpdate {
    private static final String REPOSITORY = "gagapanda/maker-car-remote";
    private static final String LATEST = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    static final String RELEASES_PAGE = "https://github.com/" + REPOSITORY + "/releases/latest";
    private static final int MAX_APK = 20 * 1024 * 1024;

    // Returns the downloaded version name, or null if the published APK is not newer.
    static synchronized String check(Context context) throws Exception {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        URL download;
        String digest = null;
        long expectedSize = MAX_APK;
        try {
            fetch(new URL(LATEST), "application/vnd.github+json", response, 512 * 1024, null);
            JSONObject release = new JSONObject(new String(response.toByteArray(), StandardCharsets.UTF_8));
            JSONObject asset = findAsset(release.getJSONArray("assets"));
            download = new URL(asset.getString("browser_download_url"));
            digest = asset.optString("digest", "").toLowerCase(Locale.ROOT);
            expectedSize = asset.getLong("size");
            if (!"github.com".equalsIgnoreCase(download.getHost()) ||
                    !download.getPath().startsWith("/" + REPOSITORY + "/releases/download/") ||
                    !digest.matches("sha256:[0-9a-f]{64}") || expectedSize < 1 || expectedSize > MAX_APK) {
                throw new IOException("发布文件信息不完整或无效");
            }
        } catch (MetadataBlockedException blocked) {
            // The public release link can still work when the REST API is limited.
            // The downloaded package must still pass signer and version checks.
            download = new URL(RELEASES_PAGE + "/download/" + UpdateFileProvider.FILE_NAME);
        }

        File cache = context.getCacheDir();
        File temp = File.createTempFile("app-update-", ".apk", cache);
        try {
            MessageDigest sha256 = digest == null ? null : MessageDigest.getInstance("SHA-256");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                fetch(download, "application/octet-stream", out, expectedSize, sha256);
            }
            if (digest != null && (temp.length() != expectedSize || !digest.equals("sha256:" + hex(sha256.digest())))) {
                throw new IOException("下载文件校验失败");
            }
            PackageManager pm = context.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo installed = pm.getPackageInfo(context.getPackageName(), flags);
            PackageInfo available = pm.getPackageArchiveInfo(temp.getAbsolutePath(), flags);
            if (available == null || !context.getPackageName().equals(available.packageName) ||
                    !sameSigner(installed, available)) {
                throw new IOException("新版 APK 的包名或签名与当前 App 不一致");
            }
            if (versionCode(available) <= versionCode(installed)) return null;

            File installerFile = new File(cache, UpdateFileProvider.FILE_NAME);
            if (!temp.renameTo(installerFile)) throw new IOException("无法保存更新文件");
            return available.versionName;
        } finally {
            temp.delete();
        }
    }

    private static final class MetadataBlockedException extends IOException {}

    private static JSONObject findAsset(JSONArray assets) throws Exception {
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (UpdateFileProvider.FILE_NAME.equals(asset.optString("name"))) return asset;
        }
        throw new IOException("GitHub Release 未附带安卓安装包");
    }

    private static void fetch(URL url, String accept, OutputStream out, long limit,
                              MessageDigest digest) throws IOException {
        for (int hop = 0; hop < 5; hop++) {
            String host = url.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null ||
                    (url.getPort() != -1 && url.getPort() != 443) ||
                    !(host.equals("api.github.com") || host.equals("github.com") ||
                            host.endsWith(".githubusercontent.com"))) {
                throw new IOException("更新地址无效");
            }
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept", accept);
            connection.setRequestProperty("User-Agent", "MakerCarRemote");
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("GitHub 下载地址无效");
                    url = new URL(url, location);
                    continue;
                }
                boolean metadata = accept.equals("application/vnd.github+json");
                if (metadata && (status == 403 || status == 429)) throw new MetadataBlockedException();
                if (metadata && status == 404) throw new IOException("GitHub 暂无公开版本");
                if (status != 200) throw new IOException("GitHub " + (metadata ? "更新接口" : "APK 下载") + "返回 HTTP " + status);
                byte[] buffer = new byte[8192];
                long total = 0;
                try (InputStream in = connection.getInputStream()) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        total += count;
                        if (total > limit) throw new IOException("更新文件超过预期大小");
                        out.write(buffer, 0, count);
                        if (digest != null) digest.update(buffer, 0, count);
                    }
                }
                return;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("GitHub 下载重定向次数过多");
    }

    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static boolean sameSigner(PackageInfo installed, PackageInfo available) {
        Signature[] current = signers(installed);
        Signature[] next = signers(available);
        return current != null && next != null && current.length == 1 && next.length == 1 && current[0].equals(next[0]);
    }

    private static Signature[] signers(PackageInfo info) {
        if (Build.VERSION.SDK_INT < 28) return info.signatures;
        return info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            out.append(Character.forDigit((value >>> 4) & 15, 16));
            out.append(Character.forDigit(value & 15, 16));
        }
        return out.toString();
    }
}
