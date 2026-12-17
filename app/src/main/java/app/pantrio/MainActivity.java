package app.pantrio;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private static final int REQ_SAVE_CSV = 42;
    /** Open Food Facts asks every app to identify itself with a custom User-Agent. */
    private static final String UA = "Pantrio/" + BuildConfig.VERSION_NAME + " (Android; https://github.com/guidocordoni)";
    private WebView web;
    private String pendingCsv;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(s.getUserAgentString() + " PantrioApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                String scheme = u.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, u));
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                return false;
            }
        });
        web.addJavascriptInterface(new Bridge(), "PantrioAndroid");
        setContentView(web);
        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl("file:///android_asset/index.html");
        }
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private class Bridge {
        /** CSV export: lets the user choose where to save the file. */
        @JavascriptInterface
        public void saveCsv(String csv) {
            runOnUiThread(() -> {
                pendingCsv = csv;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("text/csv");
                i.putExtra(Intent.EXTRA_TITLE, "pantrio.csv");
                startActivityForResult(i, REQ_SAVE_CSV);
            });
        }

        /** GET request for TheMealDB and Open Food Facts only. Result goes to window.pantrioHttp(id, status, body). */
        @JavascriptInterface
        public void get(String url, String id) {
            new Thread(() -> {
                int code = 0;
                String body = "";
                try {
                    URL u = new URL(url);
                    String host = u.getHost();
                    boolean allowed = "https".equals(u.getProtocol())
                            && (host.equals("www.themealdb.com") || host.equals("themealdb.com")
                            || host.endsWith(".openfoodfacts.org"));
                    if (allowed) {
                        HttpURLConnection c = (HttpURLConnection) u.openConnection();
                        c.setConnectTimeout(10000);
                        c.setReadTimeout(15000);
                        c.setRequestProperty("User-Agent", UA);
                        c.setRequestProperty("Accept", "application/json");
                        code = c.getResponseCode();
                        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                        if (in != null) {
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                            in.close();
                            body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
                        }
                        c.disconnect();
                    }
                } catch (Exception e) {
                    code = 0;
                }
                js("window.pantrioHttp && window.pantrioHttp(" + JSONObject.quote(id) + "," + code + "," + JSONObject.quote(body) + ")");
            }).start();
        }

        /** Barcode scanner from Google Play services: no camera permission needed. */
        @JavascriptInterface
        public void scan() {
            runOnUiThread(() -> {
                GmsBarcodeScannerOptions opts = new GmsBarcodeScannerOptions.Builder()
                        .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8,
                                Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E)
                        .build();
                GmsBarcodeScanner scanner = GmsBarcodeScanning.getClient(MainActivity.this, opts);
                scanner.startScan()
                        .addOnSuccessListener(b -> {
                            String v = b.getRawValue();
                            js("window.pantrioScan && window.pantrioScan(" + JSONObject.quote(v == null ? "" : v) + ")");
                        })
                        .addOnFailureListener(e -> js("window.pantrioScanError && window.pantrioScanError()"));
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SAVE_CSV) return;
        boolean ok = false;
        if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingCsv != null) {
            try (OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                if (os != null) {
                    os.write(pendingCsv.getBytes(StandardCharsets.UTF_8));
                    ok = true;
                }
            } catch (Exception ignored) {
            }
        }
        pendingCsv = null;
        web.evaluateJavascript("window.pantrioSaved && window.pantrioSaved(" + ok + ")", null);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.pantrioBack ? window.pantrioBack() : false", value -> {
            if (!"true".equals(value)) {
                finish();
            }
        });
    }
}
