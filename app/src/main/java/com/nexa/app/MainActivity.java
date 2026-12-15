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
import java.io.BufferedReader;
import java.io.InputStreamReader;
import android.os.Bundle;
import android.os.Build;
import android.os.StatFs;
import android.os.PowerManager;
import android.util.LruCache;
import android.content.IntentFilter;
import android.os.BatteryManager;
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
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService statsExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService historyExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService videoExecutor = Executors.newSingleThreadExecutor();
    private MediaController musicController;
    private ListenableFuture<MediaController> controllerFuture;
    private boolean musicPageLoaded = false;
    private boolean musicControllerReady = false;
    private boolean musicConnectRequested = false;
    private boolean ytdlpInitialized = false;
    private final Object ytdlpLock = new Object();
    private final LruCache<String, String> thumbnailCache = new LruCache<>(24);
    private PowerManager thermalPowerManager;
    private PowerManager.OnThermalStatusChangedListener thermalStatusListener;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        web.setBackgroundColor(0xFF101722);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);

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
                sendJS("window.onNexaThermalStatus && window.onNexaThermalStatus(" + currentThermalStatus() + ")");
            }
        });
        web.addJavascriptInterface(new NEXABridge(), "Nexa");

        root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        registerThermalListener();
        web.loadUrl("file:///android_asset/index.html");
    }

    private void registerThermalListener() {
        if (Build.VERSION.SDK_INT < 29) return;
        thermalPowerManager = (PowerManager) getSystemService(POWER_SERVICE);
        if (thermalPowerManager == null) return;
        thermalStatusListener = status -> sendJS("window.onNexaThermalStatus && window.onNexaThermalStatus(" + status + ")");
        thermalPowerManager.addThermalStatusListener(getMainExecutor(), thermalStatusListener);
    }

    private int currentThermalStatus() {
        if (Build.VERSION.SDK_INT < 29 || thermalPowerManager == null) return 0;
        return thermalPowerManager.getCurrentThermalStatus();
    }

    private void ensureYtDlpInitialized() throws Exception {
        synchronized (ytdlpLock) {
            if (ytdlpInitialized) return;
            YtDlp.init(getApplicationContext());
            ytdlpInitialized = true;
        }
    }

    private void connectMusicController() {
        if (musicControllerReady || musicConnectRequested) return;
        musicConnectRequested = true;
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
                musicConnectRequested = false;
                controllerFuture = null;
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

        private static final String AI_PREFS = "nexa_ai_secure";
        private static final String AI_KEY = "gemini_key";
        private static final String AI_ALIAS = "NEXA_Gemini_Key";

        private SecretKey getAISecretKey() throws Exception {
            KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
            if(ks.containsAlias(AI_ALIAS)) return ((KeyStore.SecretKeyEntry)ks.getEntry(AI_ALIAS,null)).getSecretKey();
            KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(AI_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
            return gen.generateKey();
        }
        private String readGeminiKey() throws Exception {
            String packed=getSharedPreferences(AI_PREFS,MODE_PRIVATE).getString(AI_KEY,"");
            if(packed==null||packed.isEmpty())return "";
            byte[] data=Base64.decode(packed,Base64.NO_WRAP),iv=java.util.Arrays.copyOfRange(data,0,12),enc=java.util.Arrays.copyOfRange(data,12,data.length);
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,getAISecretKey(),new GCMParameterSpec(128,iv));
            return new String(c.doFinal(enc),StandardCharsets.UTF_8);
        }
        @JavascriptInterface public boolean hasGeminiKey(){try{return !readGeminiKey().isEmpty();}catch(Exception e){return false;}}
        @JavascriptInterface public boolean saveGeminiKey(String key){
            try{
                String clean=key==null?"":key.trim();if(clean.length()<20||clean.contains(" "))return false;
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,getAISecretKey());
                byte[] enc=c.doFinal(clean.getBytes(StandardCharsets.UTF_8)),iv=c.getIV(),packed=new byte[iv.length+enc.length];
                System.arraycopy(iv,0,packed,0,iv.length);System.arraycopy(enc,0,packed,iv.length,enc.length);
                getSharedPreferences(AI_PREFS,MODE_PRIVATE).edit().putString(AI_KEY,Base64.encodeToString(packed,Base64.NO_WRAP)).apply();return true;
            }catch(Exception e){return false;}
        }
        @JavascriptInterface public void clearGeminiKey(){getSharedPreferences(AI_PREFS,MODE_PRIVATE).edit().remove(AI_KEY).apply();}
        @JavascriptInterface public void chatWithGemini(String messagesJson){
            aiExecutor.execute(()->{
                HttpURLConnection c=null;
                try{
                    String key=readGeminiKey();if(key.isEmpty())throw new Exception("Configura tu clave de Gemini API.");
                    JSONArray messages=new JSONArray(messagesJson),contents=new JSONArray();
                    // Contexto corto: reduce tokens de entrada y acelera cada turno.
                    int start=Math.max(0,messages.length()-8);
                    for(int i=start;i<messages.length();i++){
                        JSONObject msg=messages.getJSONObject(i);String role=msg.optString("role","user");
                        if(!role.equals("user")&&!role.equals("assistant"))continue;
                        String content=msg.optString("content","");
                        if(content.length()>5000)content=content.substring(0,5000);
                        JSONObject part=new JSONObject().put("text",content);
                        contents.put(new JSONObject().put("role",role.equals("assistant")?"model":"user").put("parts",new JSONArray().put(part)));
                    }
                    JSONObject generation=new JSONObject().put("maxOutputTokens",600).put("temperature",0.65);
                    JSONObject body=new JSONObject().put("systemInstruction",new JSONObject().put("parts",new JSONArray().put(new JSONObject().put("text","Eres NEXA IA, asistente inteligente integrado en NEXA. Responde en español con estilo técnico, preciso y avanzado. Prioriza respuestas claras y directas; amplía cuando el usuario lo pida. Si no sabes algo, dilo.")))).put("contents",contents).put("generationConfig",generation);
                    URL url=new URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:streamGenerateContent?alt=sse&key="+java.net.URLEncoder.encode(key,"UTF-8"));
                    c=(HttpURLConnection)url.openConnection();c.setRequestMethod("POST");c.setConnectTimeout(12000);c.setReadTimeout(45000);c.setDoOutput(true);c.setUseCaches(false);c.setRequestProperty("Content-Type","application/json; charset=utf-8");
                    try(OutputStream out=c.getOutputStream()){out.write(body.toString().getBytes(StandardCharsets.UTF_8));}
                    int status=c.getResponseCode();
                    if(status<200||status>=300){
                        java.io.InputStream err=c.getErrorStream();ByteArrayOutputStream errorBuf=new ByteArrayOutputStream();
                        if(err!=null){byte[] chunk=new byte[2048];int count;while((count=err.read(chunk))!=-1)errorBuf.write(chunk,0,count);err.close();}
                        JSONObject response=new JSONObject(new String(errorBuf.toByteArray(),StandardCharsets.UTF_8));
                        JSONObject error=response.optJSONObject("error");
                        throw new Exception(error==null?"Error de Gemini ("+status+").":error.optString("message","Error de Gemini."));
                    }
                    StringBuilder answer=new StringBuilder();
                    try(BufferedReader reader=new BufferedReader(new InputStreamReader(c.getInputStream(),StandardCharsets.UTF_8))){
                        String line;
                        while((line=reader.readLine())!=null){
                            if(!line.startsWith("data:"))continue;
                            String data=line.substring(5).trim();if(data.isEmpty()||data.equals("[DONE]"))continue;
                            JSONObject event=new JSONObject(data);JSONArray candidates=event.optJSONArray("candidates");
                            if(candidates==null||candidates.length()==0)continue;
                            JSONObject content= candidates.getJSONObject(0).optJSONObject("content");
                            if(content==null)continue;JSONArray parts=content.optJSONArray("parts");if(parts==null)continue;
                            for(int i=0;i<parts.length();i++){
                                String piece=parts.getJSONObject(i).optString("text","");
                                if(!piece.isEmpty()){answer.append(piece);sendJS("window.onNexaAIChunk&&window.onNexaAIChunk("+JSONObject.quote(piece)+")");}
                            }
                        }
                    }
                    if(answer.toString().trim().isEmpty())throw new Exception("Gemini no devolvió texto. Inténtalo otra vez.");
                    sendJS("window.onNexaAIResponse&&window.onNexaAIResponse("+JSONObject.quote(answer.toString())+")");
                }catch(Exception e){String msg=e.getMessage()==null?"No se pudo conectar con Gemini.":e.getMessage();sendJS("window.onNexaAIError&&window.onNexaAIError("+JSONObject.quote(msg)+")");}
                finally{if(c!=null)c.disconnect();}
            });
        }

        private JSONObject fetchHistoryJson(String address) throws Exception {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(address).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(18000);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("User-Agent", "NEXA-Android/1.0 (documentary research app)");
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("El servicio respondió con HTTP " + code + ".");
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                try (java.io.InputStream in = connection.getInputStream()) {
                    byte[] chunk = new byte[8192]; int count;
                    while ((count = in.read(chunk)) != -1) buffer.write(chunk, 0, count);
                }
                return new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                if (connection != null) connection.disconnect();
            }
        }

        @JavascriptInterface public void openYouTubeSearch(String rawQuery) {
            String query = rawQuery == null ? "" : rawQuery.trim();
            if (query.isEmpty()) return;
            try {
                String encoded = java.net.URLEncoder.encode(query + " documental", "UTF-8");
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + encoded));
                startActivity(intent);
            } catch (Exception error) {
                sendJS("window.onNexaHistoryError&&window.onNexaHistoryError(" + JSONObject.quote("No se pudo abrir YouTube.") + ")");
            }
        }

        @JavascriptInterface public void searchNexaVideos(String rawQuery) {
            videoExecutor.execute(() -> {
                try {
                    String query = rawQuery == null ? "" : rawQuery.trim();
                    if (query.isEmpty()) throw new Exception("Escribe un tema para buscar videos.");
                    String encoded = java.net.URLEncoder.encode(query, "UTF-8");

                    // Consultar primero la lista viva de instancias públicas y conservar
                    // servidores oficiales conocidos como respaldo si la lista falla.
                    java.util.LinkedHashSet<String> instances = new java.util.LinkedHashSet<>();
                    try {
                        JSONArray live = fetchHistoryArray("https://api.invidious.io/instances.json?pretty=1&sort_by=health");
                        for (int i = 0; i < live.length() && instances.size() < 4; i++) {
                            JSONArray entry = live.optJSONArray(i);
                            if (entry == null || entry.length() < 2) continue;
                            JSONObject meta = entry.optJSONObject(1);
                            String uri = meta == null ? "" : meta.optString("uri", "");
                            if (uri.startsWith("https://") && (meta.optBoolean("api", true))) {
                                instances.add(uri.replaceAll("/+$", ""));
                            }
                        }
                    } catch (Exception ignored) { }

                    instances.add("https://inv.nadeko.net");
                    instances.add("https://invidious.nerdvpn.de");
                    instances.add("https://yt.chocolatemoo53.com");
                    instances.add("https://invidious.tiekoetter.com");

                    JSONArray videos = new JSONArray();
                    java.util.ArrayList<String> failures = new java.util.ArrayList<>();
                    for (String instance : instances) {
                        if (videos.length() >= 12) break;
                        try {
                            JSONArray found = fetchHistoryArray(instance + "/api/v1/search?q=" + encoded + "&type=video");
                            for (int i = 0; i < found.length() && videos.length() < 12; i++) {
                                JSONObject source = found.optJSONObject(i);
                                if (source == null || !"video".equals(source.optString("type", "video"))) continue;
                                String id = source.optString("videoId", "");
                                if (!id.matches("[A-Za-z0-9_-]{11}")) continue;
                                JSONObject item = new JSONObject();
                                item.put("id", id);
                                item.put("title", source.optString("title", "Video relacionado"));
                                item.put("author", source.optString("author", "Canal"));
                                long seconds = source.optLong("lengthSeconds", 0);
                                item.put("duration", seconds > 0 ? String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60) : "");
                                long views = source.optLong("viewCount", 0);
                                item.put("views", views > 0 ? String.format(java.util.Locale.US, "%,d vistas", views) : "");
                                JSONArray thumbs = source.optJSONArray("videoThumbnails");
                                String image = "";
                                if (thumbs != null && thumbs.length() > 0) {
                                    JSONObject thumb = thumbs.optJSONObject(thumbs.length() - 1);
                                    if (thumb != null) image = thumb.optString("url", "");
                                }
                                if (!image.startsWith("https://")) image = "https://i.ytimg.com/vi/" + id + "/hqdefault.jpg";
                                item.put("image", image);
                                item.put("instance", instance);
                                videos.put(item);
                            }
                            if (videos.length() > 0) break;
                        } catch (Exception error) {
                            String detail = error.getMessage();
                            failures.add(instance + (detail == null ? "" : ": " + detail));
                        }
                    }

                    if (videos.length() == 0) {
                        String detail = failures.isEmpty()
                            ? "Los buscadores públicos no devolvieron videos para esta búsqueda."
                            : "No respondieron los servidores de búsqueda disponibles. Intenta de nuevo en unos minutos.";
                        throw new Exception(detail);
                    }
                    JSONObject result = new JSONObject().put("videos", videos).put("query", query);
                    sendJS("window.onNexaVideosResults&&window.onNexaVideosResults(" + JSONObject.quote(result.toString()) + ")");
                } catch (Exception error) {
                    String message = error.getMessage() == null ? "No se pudo consultar la búsqueda de videos." : error.getMessage();
                    sendJS("window.onNexaVideosError&&window.onNexaVideosError(" + JSONObject.quote(message) + ")");
                }
            });
        }

        @JavascriptInterface public void playNexaVideo(String rawId, String rawInstance) {
            videoExecutor.execute(() -> {
                String videoId = rawId == null ? "" : rawId.trim();
                String instance = rawInstance == null ? "" : rawInstance.trim().replaceAll("/+$", "");
                try {
                    if (!videoId.matches("[A-Za-z0-9_-]{11}") ||
                        !instance.matches("https://[A-Za-z0-9.-]+(?::[0-9]+)?")) {
                        throw new Exception("Enlace de video no válido.");
                    }
                    JSONObject details = fetchHistoryJson(instance + "/api/v1/videos/" +
                        java.net.URLEncoder.encode(videoId, "UTF-8"));
                    JSONArray formats = details.optJSONArray("formatStreams");
                    String streamUrl = "";
                    int bestHeight = -1;
                    if (formats != null) {
                        for (int i = 0; i < formats.length(); i++) {
                            JSONObject format = formats.optJSONObject(i);
                            if (format == null) continue;
                            String type = format.optString("type", "");
                            String container = format.optString("container", "");
                            String url = format.optString("url", "");
                            int height = format.optInt("height", 0);
                            if (url.startsWith("https://") &&
                                (type.startsWith("video/mp4") || "mp4".equalsIgnoreCase(container)) &&
                                height > bestHeight) {
                                streamUrl = url;
                                bestHeight = height;
                            }
                        }
                    }
                    if (streamUrl.isEmpty()) {
                        throw new Exception("El servidor no ofreció un formato MP4 reproducible para este video.");
                    }
                    JSONObject payload = new JSONObject()
                        .put("id", videoId)
                        .put("url", streamUrl)
                        .put("title", details.optString("title", "Video NEXA"));
                    sendJS("window.onNexaVideoReady&&window.onNexaVideoReady(" +
                        JSONObject.quote(payload.toString()) + ")");
                } catch (Exception error) {
                    String message = error.getMessage() == null
                        ? "No se pudo preparar el video." : error.getMessage();
                    sendJS("window.onNexaVideoError&&window.onNexaVideoError(" +
                        JSONObject.quote(videoId) + "," + JSONObject.quote(message) + ")");
                }
            });
        }

        private JSONArray fetchHistoryArray(String address) throws Exception {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(address).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(6000);
                connection.setReadTimeout(8000);
                connection.setRequestProperty("Accept", "application/json");
                connection.setRequestProperty("User-Agent", "NEXA-Android/1.0");
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("Servicio de videos HTTP " + code);
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                try (java.io.InputStream in = connection.getInputStream()) {
                    byte[] chunk = new byte[8192]; int count;
                    while ((count = in.read(chunk)) != -1) buffer.write(chunk, 0, count);
                }
                return new JSONArray(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                if (connection != null) connection.disconnect();
            }
        }

        @JavascriptInterface public void searchNexaHistory(String rawQuery) {
            historyExecutor.execute(() -> {
                try {
                    String query = rawQuery == null ? "" : rawQuery.trim();
                    if (query.isEmpty()) throw new Exception("Escribe un tema para investigar.");
                    String encoded = java.net.URLEncoder.encode(query, "UTF-8");
                    String wikiUrl = "https://es.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=" + encoded +
                        "&gsrlimit=8&prop=extracts%7Cpageimages%7Cinfo&explaintext=1&exchars=16000&exsectionformat=plain" +
                        "&piprop=thumbnail%7Coriginal&pithumbsize=1100&inprop=url&format=json&formatversion=2";
                    JSONObject wiki = fetchHistoryJson(wikiUrl);
                    JSONObject queryData = wiki.optJSONObject("query");
                    JSONArray pages = queryData == null ? new JSONArray() : queryData.optJSONArray("pages");
                    JSONArray docs = new JSONArray();
                    if (pages != null) {
                        for (int i = 0; i < pages.length(); i++) {
                            JSONObject page = pages.optJSONObject(i);
                            if (page == null) continue;
                            String extract = page.optString("extract", "").trim();
                            if (extract.isEmpty()) continue;
                            JSONObject doc = new JSONObject();
                            doc.put("title", page.optString("title", "Documento relacionado"));
                            doc.put("role", i == 0 ? "principal" : "contexto");
                            doc.put("extract", extract);
                            doc.put("url", page.optString("fullurl", "https://es.wikipedia.org/wiki/" +
                                java.net.URLEncoder.encode(page.optString("title", "").replace(' ', '_'), "UTF-8")));
                            JSONObject thumb = page.optJSONObject("thumbnail");
                            JSONObject original = page.optJSONObject("original");
                            String image = thumb != null ? thumb.optString("source", "") :
                                (original != null ? original.optString("source", "") : "");
                            doc.put("image", image);
                            docs.put(doc);
                        }
                    }

                    JSONArray news = new JSONArray();
                    try {
                        String newsQuery = query.equalsIgnoreCase("Noticias mundiales") ? "world news OR noticias internacionales" : query;
                        String newsEncoded = java.net.URLEncoder.encode(newsQuery, "UTF-8");
                        String newsUrl = "https://api.gdeltproject.org/api/v2/doc/doc?query=" + newsEncoded +
                            "&mode=ArtList&format=json&maxrecords=10&sort=HybridRel";
                        JSONObject newsPayload = fetchHistoryJson(newsUrl);
                        JSONArray articles = newsPayload.optJSONArray("articles");
                        if (articles != null) {
                            for (int i = 0; i < articles.length(); i++) {
                                JSONObject article = articles.optJSONObject(i);
                                if (article == null) continue;
                                String url = article.optString("url", "");
                                if (!url.startsWith("https://")) continue;
                                JSONObject item = new JSONObject();
                                item.put("title", article.optString("title", "Noticia relacionada"));
                                item.put("url", url);
                                item.put("source", article.optString("domain", article.optString("sourcecountry", "Medio informativo")));
                                item.put("date", article.optString("seendate", ""));
                                item.put("image", article.optString("socialimage", ""));
                                news.put(item);
                            }
                        }
                    } catch (Exception newsError) {
                        // La investigación enciclopédica sigue funcionando aunque el agregador de noticias no responda.
                    }

                    JSONObject result = new JSONObject();
                    result.put("docs", docs);
                    result.put("news", news);
                    result.put("query", query);
                    sendJS("window.onNexaHistoryResults&&window.onNexaHistoryResults(" +
                        JSONObject.quote(result.toString()) + ")");
                } catch (Exception error) {
                    String message = error.getMessage() == null ? "No se pudo conectar con las fuentes de investigación." : error.getMessage();
                    sendJS("window.onNexaHistoryError&&window.onNexaHistoryError(" + JSONObject.quote(message) + ")");
                }
            });
        }

        private long directoryBytes(File f){if(f==null||!f.exists())return 0L;if(f.isFile())return f.length();long n=0;File[] children=f.listFiles();if(children!=null)for(File x:children)n+=directoryBytes(x);return n;}
        @JavascriptInterface public void refreshDeviceStats(){
            // El cálculo del tamaño de la app puede recorrer muchos archivos: no bloquear el WebView.
            statsExecutor.execute(()->{
                JSONObject d=new JSONObject();
                try{
                    StatFs st=new StatFs(Environment.getDataDirectory().getPath());
                    long total=st.getTotalBytes(),free=st.getAvailableBytes();
                    long app=directoryBytes(getFilesDir())+directoryBytes(getCacheDir())+directoryBytes(getNoBackupFilesDir())+directoryBytes(new File(getApplicationInfo().dataDir,"code_cache"));
                    try{app+=new File(getApplicationInfo().sourceDir).length();String[] splits=getApplicationInfo().splitSourceDirs;if(splits!=null)for(String path:splits)app+=new File(path).length();}catch(Exception ignored){}
                    File[] ext=getExternalFilesDirs(null);if(ext!=null)for(File f:ext)app+=directoryBytes(f);
                    long downloads=0;String path=Environment.DIRECTORY_MOVIES+"/NEXA/";
                    try(Cursor cur=getContentResolver().query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,new String[]{MediaStore.Video.Media.SIZE},MediaStore.MediaColumns.RELATIVE_PATH+"=?",new String[]{path},null)){if(cur!=null)while(cur.moveToNext())downloads+=Math.max(0,cur.getLong(0));}
                    d.put("totalBytes",total);d.put("availableBytes",free);d.put("usedBytes",Math.max(0,total-free));d.put("appBytes",app);d.put("downloadsBytes",downloads);d.put("thermalStatus",thermalLabel());d.put("batteryTempC",batteryTemp());d.put("batteryLevel",batteryLevel());
                }catch(Exception e){try{d.put("error",e.getMessage()==null?"No se pudieron leer los datos.":e.getMessage());}catch(Exception ignored){}}
                sendJS("window.onNexaDeviceStats&&window.onNexaDeviceStats("+JSONObject.quote(d.toString())+")");
            });
        }
        private String thermalLabel(){
            if(Build.VERSION.SDK_INT<29)return "No disponible en esta versión de Android";
            PowerManager p=(PowerManager)getSystemService(POWER_SERVICE);if(p==null)return "No disponible";
            switch(p.getCurrentThermalStatus()){case PowerManager.THERMAL_STATUS_NONE:return "Normal";case PowerManager.THERMAL_STATUS_LIGHT:return "Leve";case PowerManager.THERMAL_STATUS_MODERATE:return "Moderada";case PowerManager.THERMAL_STATUS_SEVERE:return "Alta";case PowerManager.THERMAL_STATUS_CRITICAL:return "Crítica";case PowerManager.THERMAL_STATUS_EMERGENCY:return "Emergencia";case PowerManager.THERMAL_STATUS_SHUTDOWN:return "Apagado térmico";default:return "Desconocida";}
        }
        private double batteryTemp(){Intent b=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(b==null)return -1;int t=b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1);return t<0?-1:t/10.0;}
        private int batteryLevel(){Intent b=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(b==null)return -1;int l=b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),s=b.getIntExtra(BatteryManager.EXTRA_SCALE,-1);return l<0||s<=0?-1:Math.round(l*100f/s);}
        @JavascriptInterface public boolean clearNexaCache(){
            try{clearCacheContents(getCacheDir());clearCacheContents(new File(getApplicationInfo().dataDir,"code_cache"));File e=getExternalCacheDir();if(e!=null)clearCacheContents(e);runOnUiThread(()->{if(web!=null)web.clearCache(true);});return true;}catch(Exception e){return false;}
        }
        private void clearCacheContents(File d){if(d==null||!d.exists())return;File[] a=d.listFiles();if(a!=null)for(File f:a)deleteCache(f);}
        private void deleteCache(File f){if(f.isDirectory()){File[] a=f.listFiles();if(a!=null)for(File x:a)deleteCache(x);}try{f.delete();}catch(Exception ignored){}}


        @JavascriptInterface
        public void downloadVideo(String platform, String url) {
            executor.execute(() -> {
                final long start = System.currentTimeMillis();
                final File folder = new File(getCacheDir(), "nexa-downloads");
                try {
                    ensureYtDlpInitialized();
                    if (!folder.exists() && !folder.mkdirs()) {
                        throw new Exception("No se pudo preparar el espacio temporal.");
                    }
                    deleteNewFiles(folder, 0L);

                    YtDlpRequest request = new YtDlpRequest(url)
                        .setOutputTemplate(
                            new File(folder, "%(title).80s-%(id)s.%(ext)s").getAbsolutePath()
                        )
                        .addOption("-f", "bv*+ba/b")
                        .addOption("--merge-output-format", "mp4")
                        .addOption("--no-playlist")
                        .addOption("--restrict-filenames")
                        .addOption("--retries", "3")
                        .addOption("--extractor-retries", "3")
                        .addOption("--fragment-retries", "5")
                        .addOption("--socket-timeout", "25")
                        .addOption("--force-ipv4");

                    if ("tiktok".equalsIgnoreCase(platform)) {
                        // Current Android browser fingerprint avoids a stale hard-coded desktop UA.
                        request.addOption("--user-agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Safari/537.36");
                        request.addOption("--referer", "https://www.tiktok.com/");
                    } else if ("instagram".equalsIgnoreCase(platform)) {
                        request.addOption("--add-header", "Referer: https://www.instagram.com/");
                    } else if ("facebook".equalsIgnoreCase(platform)) {
                        request.addOption("--add-header", "Referer: https://www.facebook.com/");
                    }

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
                        throw new Exception("La plataforma no entregó el video (código " + response.getExitCode() +
                            "). Comprueba que el enlace sea público y que no requiera iniciar sesión.");
                    }

                    File video = latestVideo(folder, start);

                    if (video == null) {
                        throw new Exception("No se encontró el video descargado.");
                    }

                    String savedUri = saveToGallery(video);
                    // MediaStore has the final copy; remove the temporary cache file.
                    if (!video.delete()) video.deleteOnExit();

                    sendJS(
                        "window.onNativeComplete && window.onNativeComplete(" +
                        JSONObject.quote(platform) + ",true," +
                        JSONObject.quote(savedUri) + ")"
                    );

                } catch (Exception error) {
                    deleteNewFiles(folder, start);
                    Throwable cause = error;
                    while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
                    String message = cause.getMessage();
                    if (message == null || message.trim().isEmpty()) message = "Error durante la descarga.";
                    if (message.length() > 420) message = message.substring(0, 420) + "…";
                    String lower = message.toLowerCase(java.util.Locale.ROOT);
                    if (("instagram".equalsIgnoreCase(platform) || "facebook".equalsIgnoreCase(platform)) &&
                        (lower.contains("login") || lower.contains("cookie") || lower.contains("private") ||
                         lower.contains("403") || lower.contains("401") || lower.contains("sign in"))) {
                        message = "La publicación exige sesión o no es pública. Usa un enlace público de Instagram/Facebook. Detalle: " + message;
                    }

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
        public void prepareMusic() {
            runOnUiThread(() -> connectMusicController());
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
                        String thumbnail = thumbnailCache.get(uri.toString());
                        if (thumbnail == null) {
                            thumbnail = "";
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
                            thumbnailCache.put(uri.toString(), thumbnail);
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

    private void deleteNewFiles(File folder, long since) {
        if (folder == null || !folder.exists()) return;
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                deleteNewFiles(file, since);
                File[] remaining = file.listFiles();
                if (remaining != null && remaining.length == 0) file.delete();
            } else if (since <= 0L || file.lastModified() >= since - 3000L) {
                try { file.delete(); } catch (Exception ignored) {}
            }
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
        if (Build.VERSION.SDK_INT >= 29 && thermalPowerManager != null && thermalStatusListener != null) {
            thermalPowerManager.removeThermalStatusListener(thermalStatusListener);
            thermalStatusListener = null;
        }
        if (controllerFuture != null) {
            MediaController.releaseFuture(controllerFuture);
            controllerFuture = null;
            musicController = null;
        }
        executor.shutdown();
        aiExecutor.shutdownNow();
        statsExecutor.shutdownNow();
        historyExecutor.shutdownNow();
        videoExecutor.shutdownNow();
        super.onDestroy();
    }
}
