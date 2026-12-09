package com.nexa.app;

import androidx.activity.ComponentActivity;
import android.view.View;
import android.view.Gravity;
import android.widget.FrameLayout;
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

public class MainActivity extends ComponentActivity {

    private WebView web;
    private FrameLayout root;
    private View bitChordView;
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
        web.addJavascriptInterface(new NEXABridge(), "Nexa");

        root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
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
    public void openBitChord() {
        runOnUiThread(() -> {
            if (bitChordView == null) {
                bitChordView = com.music.bitchord.BitChordHost.create(MainActivity.this);
                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    1, 1, Gravity.TOP | Gravity.LEFT
                );
                root.addView(bitChordView, params);
            }
            bitChordView.setVisibility(View.VISIBLE);
            bitChordView.bringToFront();
        });
    }

    @JavascriptInterface
    public void positionBitChord(float left, float top, float width, float height) {
        runOnUiThread(() -> {
            if (bitChordView == null || web == null || root == null) return;

            float density = getResources().getDisplayMetrics().density;
            int[] webLocation = new int[2];
            int[] rootLocation = new int[2];
            web.getLocationOnScreen(webLocation);
            root.getLocationOnScreen(rootLocation);

            int x = webLocation[0] - rootLocation[0] + Math.round(left * density);
            int y = webLocation[1] - rootLocation[1] + Math.round(top * density);
            int w = Math.max(1, Math.round(width * density));
            int h = Math.max(1, Math.round(height * density));

            FrameLayout.LayoutParams params =
                (FrameLayout.LayoutParams) bitChordView.getLayoutParams();
            params.width = w;
            params.height = h;
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.setMargins(x, y, 0, 0);
            bitChordView.setLayoutParams(params);
            bitChordView.setVisibility(View.VISIBLE);
            bitChordView.bringToFront();
        });
    }

    @JavascriptInterface
    public void closeBitChord() {
        runOnUiThread(() -> {
            if (bitChordView != null) {
                bitChordView.setVisibility(View.GONE);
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


        @JavascriptInterface
        public String getDeviceInfo() {
            try {
                android.os.StatFs stat = new android.os.StatFs(android.os.Environment.getDataDirectory().getAbsolutePath());
                long total=stat.getTotalBytes(), free=stat.getAvailableBytes();
                File movies=getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                long downloads=directorySize(movies);
                long appBytes=directorySize(getFilesDir())+directorySize(getCacheDir());
                android.content.Intent battery=registerReceiver(null,new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                int temp=battery==null?-1:battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE,-1);
                JSONObject info=new JSONObject();
                info.put("total",total);info.put("free",free);info.put("appMB",appBytes/1048576.0);info.put("downloadsMB",downloads/1048576.0);info.put("batteryTemp",temp);
                return info.toString();
            } catch(Exception e) { return "{\"total\":0,\"free\":0,\"appMB\":0,\"downloadsMB\":0,\"batteryTemp\":-1}"; }
        }

        @JavascriptInterface
        public double clearNexaCache() {
            long before=directorySize(getCacheDir());
            deleteContents(getCacheDir());
            return Math.round(before/1048576.0*10.0)/10.0;
        }

        private long directorySize(File file) {
            if(file==null||!file.exists())return 0;
            if(file.isFile())return file.length();
            long size=0;File[] children=file.listFiles();
            if(children!=null)for(File child:children)size+=directorySize(child);
            return size;
        }

        private void deleteContents(File directory) {
            File[] children=directory.listFiles();
            if(children!=null)for(File child:children){
                if(child.isDirectory()){deleteContents(child);child.delete();}
                else child.delete();
            }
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
        if (bitChordView != null && bitChordView.getVisibility() == View.VISIBLE) {
            bitChordView.setVisibility(View.GONE);
            web.setVisibility(View.VISIBLE);
            return;
        }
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
        super.onDestroy();
    }
}
