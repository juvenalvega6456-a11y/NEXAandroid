package com.nexa.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import android.os.Bundle;
import android.os.Environment;
import android.webkit.WebView;
import android.webkit.WebSettings;
import android.webkit.WebViewClient;
import android.webkit.JavascriptInterface;
import android.content.ContentValues;
import android.provider.MediaStore;
import android.database.Cursor;
import android.net.Uri;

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
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        web.setBackgroundColor(0xFF101722);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);

        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new NEXABridge(), "Nexa");

        setContentView(web);

        try {
            YtDlp.init(getApplicationContext());
        } catch (Exception e) {
            e.printStackTrace();
        }

        web.loadUrl("file:///android_asset/index.html");
    }

    private void sendJS(String script) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(script, null);
        });
    }

    private class NEXABridge {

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
        executor.shutdown();
        super.onDestroy();
    }
}
