package com.nexus.lite;

import android.app.Activity;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private WebView web;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.addJavascriptInterface(this, "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    /** Downloads a URL for the page; only the two data sources are allowed. */
    @JavascriptInterface
    public void get(final int id, final String url) {
        pool.execute(() -> {
            boolean ok = false;
            String body = "";
            try {
                if (!url.startsWith("https://query1.finance.yahoo.com/")
                        && !url.startsWith("https://nfs.faireconomy.media/")) {
                    throw new SecurityException("URL not allowed");
                }
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestProperty("User-Agent", "Mozilla/5.0");
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    body = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                }
                ok = true;
            } catch (Exception e) {
                body = Base64.encodeToString(String.valueOf(e.getMessage()).getBytes(), Base64.NO_WRAP);
            }
            final String js = "done(" + id + "," + ok + ",'" + body + "')";
            runOnUiThread(() -> web.evaluateJavascript(js, null));
        });
    }
}
