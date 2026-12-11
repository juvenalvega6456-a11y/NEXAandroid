package com.nexa.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import android.os.Bundle;
import android.os.Build;
import android.os.StatFs;
import android.os.PowerManager;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Environment;
import android.webkit.WebView;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebViewClient;
import android.webkit.JavascriptInterface;
import android.content.ContentValues;
import android.provider.MediaStore;
import android.database.Cursor;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.security.KeyStore;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import dev.ffmpegkit_maintained.ytdlp.YtDlp;
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest;
import dev.ffmpegkit_maintained.ytdlp.YtDlpResponse;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {

    private WebView web;
    private NexaLocalAIManager localAI;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private MediaController musicController;
    private ListenableFuture<MediaController> controllerFuture;
    private boolean musicPageLoaded = false;
    private boolean musicControllerReady = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        web.setBackgroundColor(0xFF101722);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(web, true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                musicPageLoaded = true;
                notifyMusicReady();
            }
        });
        localAI = new NexaLocalAIManager(this, new NexaLocalAIManager.Listener() {
            @Override public void onStatus(String status) {
                sendJS("window.onNexaAIStatus && window.onNexaAIStatus(" + JSONObject.quote(status) + ")");
            }
            @Override public void onDownloadProgress(int percent, long downloadedBytes, long totalBytes) {
                sendJS("window.onNexaAIDownloadProgress && window.onNexaAIDownloadProgress(" +
                    percent + "," + downloadedBytes + "," + totalBytes + ")");
            }
            @Override public void onReady() {
                sendJS("window.onNexaAIReady && window.onNexaAIReady()");
            }
            @Override public void onChunk(String fullText) {
                sendJS("window.onNexaAIChunk && window.onNexaAIChunk(" + JSONObject.quote(fullText) + ")");
            }
            @Override public void onComplete(String fullText) {
                sendJS("window.onNexaAIResponse && window.onNexaAIResponse(" + JSONObject.quote(fullText) + ")");
            }
            @Override public void onError(String message) {
                sendJS("window.onNexaAIError && window.onNexaAIError(" + JSONObject.quote(message) + ")");
            }
        });

        web.addJavascriptInterface(new NEXABridge(), "Nexa");

        setContentView(web);
        connectMusicController();

        try {
            YtDlp.init(getApplicationContext());
        } catch (Exception e) {
            e.printStackTrace();
        }

        web.loadUrl("file:///android_asset/index.html");
    }

    private void connectMusicController() {
        SessionToken token = new SessionToken(
            this,
            new ComponentName(this, MusicService.class)
        );

        controllerFuture = new MediaController.Builder(this, token).buildAsync();
        controllerFuture.addListener(() -> {
            try {
                musicController = controllerFuture.get();
                musicControllerReady = true;
                notifyMusicReady();
            } catch (Exception error) {
                error.printStackTrace();
            }
        }, Runnable::run);
    }

    private void notifyMusicReady() {
        if (musicPageLoaded && musicControllerReady) {
            sendJS("window.onNativeMusicReady && window.onNativeMusicReady()");
        }
    }

    private void sendJS(String script) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(script, null);
        });
    }

    private class NEXABridge {


        @JavascriptInterface
        public boolean hasLocalAIModel() {
            return localAI != null && localAI.hasModel();
        }

        @JavascriptInterface
        public void prepareLocalAI() {
            if (localAI != null) localAI.prepare();
        }

        @JavascriptInterface
        public void downloadLocalAI() {
            if (localAI != null) localAI.downloadModel();
        }

        @JavascriptInterface
        public void chatWithLocalAI(String messagesJson) {
            if (localAI != null) localAI.chat(messagesJson);
        }

        @JavascriptInterface
        public void releaseLocalAI() {
            if (localAI != null) localAI.release();
        }

        @JavascriptInterface
        public void downloadVideo(String platform, String url) {
            executor.execute(() -> {
                try {
                    File folder = new File(
                        getExternalFilesDir(Environment.DIRECTORY_MOVIES),
                        "NEXA"
                    );

                    if (!folder.exists() && !folder.mkdirs()) {
                        throw new Exception("No se pudo crear la carpeta.");
                    }

                    long start = System.currentTimeMillis();

                    YtDlpRequest request = new YtDlpRequest(url)
                        .setOutputTemplate(
                            new File(folder, "%(title).80s.%(ext)s").getAbsolutePath()
                        )
                        .addOption("-f", "bv*+ba/b")
                        .addOption("--merge-output-format", "mp4")
                        .addOption("--no-playlist")
                        .addOption("--restrict-filenames");

                    Future<YtDlpResponse> task = YtDlp.executeAsync(
                        request,
                        (progress, eta, line) -> {
                            float value = Math.max(0, Math.min(100, progress));
                            sendJS(
                                "window.onNativeProgress && window.onNativeProgress(" +
                                JSONObject.quote(platform) + "," + value + ")"
                            );
                        }
                    );

                    YtDlpResponse response = task.get();

                    if (!response.isSuccess()) {
                        throw new Exception("La descarga falló. Comprueba el enlace.");
                    }

                    File video = latestVideo(folder, start);

                    if (video == null) {
                        throw new Exception("No se encontró el video descargado.");
                    }

                    String savedUri = saveToGallery(video);

                    sendJS(
                        "window.onNativeComplete && window.onNativeComplete(" +
                        JSONObject.quote(platform) + ",true," +
                        JSONObject.quote(savedUri) + ")"
                    );

                } catch (Exception error) {
                    String message = error.getMessage();
                    if (message == null) message = "Error durante la descarga.";

                    sendJS(
                        "window.onNativeComplete && window.onNativeComplete(" +
                        JSONObject.quote(platform) + ",false," +
                        JSONObject.quote(message) + ")"
                    );
                }
            });
        }

        @JavascriptInterface
    public void startLyraBackground() {
        Intent intent = new Intent(MainActivity.this, LyraKeepAliveService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
        else startService(intent);
    }

    @JavascriptInterface
        public void playMusic(String streamUrl, String title, String artist, String artwork) {
            runOnUiThread(() -> {
                if (musicController == null) {
                    sendJS("window.onNativeMusicError && window.onNativeMusicError('El reproductor todavía está conectando. Intenta de nuevo.')");
                    return;
                }
                try {
                    MediaMetadata metadata = new MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(artist)
                        .setArtworkUri(artwork == null || artwork.isEmpty() ? null : Uri.parse(artwork))
                        .build();

                    MediaItem item = new MediaItem.Builder()
                        .setUri(streamUrl)
                        .setMediaMetadata(metadata)
                        .build();

                    musicController.setMediaItem(item);
                    musicController.prepare();
                    musicController.play();
                } catch (Exception error) {
                    sendJS("window.onNativeMusicError && window.onNativeMusicError('No se pudo iniciar la reproducción.')");
                }
            });
        }

        @JavascriptInterface
        public void setMusicQueue(String queueJson, int startIndex) {
            runOnUiThread(() -> {
                if (musicController == null) {
                    sendJS("window.onNativeMusicError && window.onNativeMusicError('El reproductor todavía está conectando.')");
                    return;
                }
                try {
                    JSONArray tracks = new JSONArray(queueJson);
                    java.util.ArrayList<MediaItem> items = new java.util.ArrayList<>();

                    for (int i = 0; i < tracks.length(); i++) {
                        JSONObject track = tracks.getJSONObject(i);
                        MediaMetadata metadata = new MediaMetadata.Builder()
                            .setTitle(track.optString("title", "Sin título"))
                            .setArtist(track.optString("artist", "Artista"))
                            .setArtworkUri(track.optString("artwork", "").isEmpty()
                                ? null : Uri.parse(track.optString("artwork")))
                            .build();

                        items.add(new MediaItem.Builder()
                            .setUri(track.getString("url"))
                            .setMediaMetadata(metadata)
                            .build());
                    }

                    if (items.isEmpty()) return;

                    int index = Math.max(0, Math.min(startIndex, items.size() - 1));
                    musicController.setMediaItems(items, index, 0);
                    musicController.prepare();
                    musicController.play();
                } catch (Exception error) {
                    sendJS("window.onNativeMusicError && window.onNativeMusicError('No se pudo cargar la cola de música.')");
                }
            });
        }

        @JavascriptInterface
        public void pauseMusic() {
            runOnUiThread(() -> {
                if (musicController != null) musicController.pause();
            });
        }

        @JavascriptInterface
        public void resumeMusic() {
            runOnUiThread(() -> {
                if (musicController != null) musicController.play();
            });
        }

        @JavascriptInterface
        public void nextMusic() {
            runOnUiThread(() -> {
                if (musicController != null && musicController.hasNextMediaItem()) {
                    musicController.seekToNextMediaItem();
                }
            });
        }

        @JavascriptInterface
        public void previousMusic() {
            runOnUiThread(() -> {
                if (musicController != null && musicController.hasPreviousMediaItem()) {
                    musicController.seekToPreviousMediaItem();
                }
            });
        }

        @JavascriptInterface
        public String getMusicState() {
            JSONObject state = new JSONObject();
            try {
                if (musicController != null) {
                    state.put("position", musicController.getCurrentPosition());
                    state.put("duration", musicController.getDuration());
                    state.put("playing", musicController.isPlaying());
                }
                return state.toString();
            } catch (Exception error) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void seekMusic(long positionMs) {
            runOnUiThread(() -> {
                if (musicController != null) {
                    musicController.seekTo(positionMs);
                }
            });
        }


        private long directoryBytes(File file) {
            if (file == null || !file.exists()) return 0L;
            if (file.isFile()) return file.length();
            long total = 0L;
            File[] children = file.listFiles();
            if (children != null) for (File child : children) total += directoryBytes(child);
            return total;
        }

        @JavascriptInterface
        public String getDeviceStats() {
            JSONObject data = new JSONObject();
            try {
                StatFs stat = new StatFs(Environment.getDataDirectory().getPath());
                long total = stat.getTotalBytes();
                long available = stat.getAvailableBytes();
                long appBytes = directoryBytes(getFilesDir())
                    + directoryBytes(getCacheDir())
                    + directoryBytes(getNoBackupFilesDir())
                    + directoryBytes(new File(getApplicationInfo().dataDir, "code_cache"));
                try {
                    appBytes += new File(getApplicationInfo().sourceDir).length();
                    String[] splits = getApplicationInfo().splitSourceDirs;
                    if (splits != null) for (String split : splits) appBytes += new File(split).length();
                } catch (Exception ignored) {}
                File[] externalDirs = getExternalFilesDirs(null);
                if (externalDirs != null) for (File dir : externalDirs) appBytes += directoryBytes(dir);
                long downloadsBytes = 0L;
                String relativePath = Environment.DIRECTORY_MOVIES + "/NEXA/";
                try (Cursor cursor = getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    new String[] {MediaStore.Video.Media.SIZE},
                    MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    new String[] {relativePath}, null)) {
                    if (cursor != null) while (cursor.moveToNext()) downloadsBytes += Math.max(0L, cursor.getLong(0));
                }
                data.put("totalBytes", total);
                data.put("availableBytes", available);
                data.put("usedBytes", Math.max(0L, total - available));
                data.put("appBytes", appBytes);
                data.put("downloadsBytes", downloadsBytes);
                data.put("thermalStatus", getThermalStatusLabel());
                data.put("batteryTempC", getBatteryTemperatureC());
                data.put("batteryLevel", getBatteryLevel());
                data.put("supportedThermalApi", Build.VERSION.SDK_INT >= 29);
            } catch (Exception error) {
                try { data.put("error", error.getMessage() == null ? "No se pudieron leer los datos." : error.getMessage()); }
                catch (Exception ignored) {}
            }
            return data.toString();
        }

        private String getThermalStatusLabel() {
            if (Build.VERSION.SDK_INT < 29) return "No disponible en esta versión de Android";
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power == null) return "No disponible";
            switch (power.getCurrentThermalStatus()) {
                case PowerManager.THERMAL_STATUS_NONE: return "Normal";
                case PowerManager.THERMAL_STATUS_LIGHT: return "Leve";
                case PowerManager.THERMAL_STATUS_MODERATE: return "Moderada";
                case PowerManager.THERMAL_STATUS_SEVERE: return "Alta";
                case PowerManager.THERMAL_STATUS_CRITICAL: return "Crítica";
                case PowerManager.THERMAL_STATUS_EMERGENCY: return "Emergencia";
                case PowerManager.THERMAL_STATUS_SHUTDOWN: return "Apagado térmico";
                default: return "Desconocida";
            }
        }

        private double getBatteryTemperatureC() {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return -1;
            int value = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
            return value < 0 ? -1 : value / 10.0;
        }

        private int getBatteryLevel() {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return -1;
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            return level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
        }

        @JavascriptInterface
        public boolean clearNexaCache() {
            try {
                clearDirectoryContents(getCacheDir());
                clearDirectoryContents(new File(getApplicationInfo().dataDir, "code_cache"));
                File externalCache = getExternalCacheDir();
                if (externalCache != null) clearDirectoryContents(externalCache);
                runOnUiThread(() -> { if (web != null) web.clearCache(true); });
                return true;
            } catch (Exception error) {
                return false;
            }
        }

        private void clearDirectoryContents(File directory) {
            if (directory == null || !directory.exists()) return;
            File[] children = directory.listFiles();
            if (children == null) return;
            for (File child : children) deleteCacheEntry(child);
        }

        private void deleteCacheEntry(File file) {
            if (file.isDirectory()) {
                File[] children = file.listFiles();
                if (children != null) for (File child : children) deleteCacheEntry(child);
            }
            try { file.delete(); } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public String getDownloads() {
            JSONArray result = new JSONArray();

            String relativePath = Environment.DIRECTORY_MOVIES + "/NEXA/";

            try (Cursor cursor = getContentResolver().query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                new String[] {
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME
                },
                MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                new String[] {relativePath},
                MediaStore.Video.Media.DATE_ADDED + " DESC"
            )) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        long id = cursor.getLong(0);
                        String name = cursor.getString(1);

                        Uri uri = Uri.withAppendedPath(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            String.valueOf(id)
                        );

                        JSONObject item = new JSONObject();
                        item.put("name", name);
                        item.put("uri", uri.toString());
                        String thumbnail = "";
                        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                        try {
                            retriever.setDataSource(MainActivity.this, uri);
                            Bitmap frame = retriever.getFrameAtTime(1000000);
                            if (frame != null) {
                                Bitmap small = Bitmap.createScaledBitmap(frame, 160, 90, true);
                                ByteArrayOutputStream output = new ByteArrayOutputStream();
                                small.compress(Bitmap.CompressFormat.JPEG, 65, output);
                                thumbnail = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP);
                                small.recycle();
                                frame.recycle();
                            }
                        } catch (Exception ignored) {
                        } finally {
                            try { retriever.release(); } catch (Exception ignored) {}
                        }
                        item.put("thumbnail", thumbnail);
                        result.put(item);
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }

            return result.toString();
        }
    }

    private File latestVideo(File folder, long start) {
        File[] files = folder.listFiles();
        if (files == null) return null;

        File latest = null;

        for (File file : files) {
            String name = file.getName().toLowerCase();

            if (file.isFile() &&
                file.lastModified() >= start - 3000 &&
                (name.endsWith(".mp4") || name.endsWith(".webm") ||
                 name.endsWith(".mkv") || name.endsWith(".mov"))) {

                if (latest == null ||
                    file.lastModified() > latest.lastModified()) {
                    latest = file;
                }
            }
        }

        return latest;
    }

    private String saveToGallery(File source) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, source.getName());
        values.put(
            MediaStore.Video.Media.MIME_TYPE,
            source.getName().toLowerCase().endsWith(".webm")
                ? "video/webm" : "video/mp4"
        );
        values.put(
            MediaStore.MediaColumns.RELATIVE_PATH,
            Environment.DIRECTORY_MOVIES + "/NEXA"
        );
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri = getContentResolver().insert(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            values
        );

        if (uri == null) {
            throw new Exception("No se pudo guardar en la galería.");
        }

        try (
            FileInputStream input = new FileInputStream(source);
            OutputStream output = getContentResolver().openOutputStream(uri)
        ) {
            if (output == null) {
                throw new Exception("No se pudo escribir el video.");
            }

            byte[] buffer = new byte[65536];
            int count;

            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }

        } catch (Exception error) {
            getContentResolver().delete(uri, null, null);
            throw error;
        }

        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        getContentResolver().update(uri, done, null, null);

        return uri.toString();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (controllerFuture != null) {
            MediaController.releaseFuture(controllerFuture);
            controllerFuture = null;
            musicController = null;
        }
        executor.shutdown();
        if (localAI != null) {
            localAI.shutdown();
            localAI = null;
        }
        super.onDestroy();
    }
}
