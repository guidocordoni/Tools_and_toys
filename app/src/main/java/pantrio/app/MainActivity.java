package pantrio.app;

import android.Manifest;
import android.app.Activity;
import android.provider.MediaStore;
import android.speech.RecognizerIntent;
import androidx.core.content.FileProvider;
import com.google.android.gms.tasks.Task;
import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.io.File;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.location.LocationManager;
import com.google.android.gms.common.api.ApiException;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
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

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import com.google.android.gms.nearby.Nearby;
import com.google.android.gms.nearby.connection.AdvertisingOptions;
import com.google.android.gms.nearby.connection.ConnectionInfo;
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback;
import com.google.android.gms.nearby.connection.ConnectionResolution;
import com.google.android.gms.nearby.connection.ConnectionsClient;
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo;
import com.google.android.gms.nearby.connection.DiscoveryOptions;
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback;
import com.google.android.gms.nearby.connection.Payload;
import com.google.android.gms.nearby.connection.PayloadCallback;
import com.google.android.gms.nearby.connection.PayloadTransferUpdate;
import com.google.android.gms.nearby.connection.Strategy;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Random;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_SAVE_CSV = 42;
    /** Open Food Facts asks every app to identify itself with a custom User-Agent. */
    private static final String UA = "Pantrio/" + BuildConfig.VERSION_NAME + " (Android; https://github.com/guidocordoni)";
    private WebView web;
    private String pendingCsv;
    private static final int REQ_OPEN_FILE = 43;
    private static final int REQ_NEARBY_PERMS = 9;
    private static final int REQ_OCR = 44;
    private static final int REQ_VOICE = 45;
    private String ocrMode = "";
    private Uri ocrUri = null;

    /* ---------- Google Play Billing ----------
     * Play Console setup: one subscription with product id "pantrio_pro",
     * base plans "monthly" and "yearly", each with a 14-day free-trial offer.
     */
    static final String PRODUCT_ID = "pantrio_pro";
    /** One-time in-app product for lifetime Pro. */
    static final String PRODUCT_LIFE = "pantrio_lifetime";
    private BillingClient billing;
    private ProductDetails proDetails;
    private ProductDetails lifeDetails;
    private JSONArray subOffers = new JSONArray();
    private JSONObject lifeOffer = null;
    private int pendingQueries = 0;
    private boolean subActive = false, lifeActive = false;
    private boolean pageReady = false;
    private String lastBillingJs = null;
    private String lastEntitlementJs = null;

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
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                if (lastBillingJs != null) web.evaluateJavascript(lastBillingJs, null);
                if (lastEntitlementJs != null) web.evaluateJavascript(lastEntitlementJs, null);
            }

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
        setupBilling();
        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl("file:///android_asset/index.html");
        }
    }

    private void setupBilling() {
        billing = BillingClient.newBuilder(this)
                .setListener(this::onPurchasesUpdated)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .build();
        connectBilling();
    }

    private void connectBilling() {
        billing.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(BillingResult r) {
                if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    queryProduct();
                    refreshPurchases();
                } else {
                    sendBilling(false, new JSONArray());
                }
            }

            @Override
            public void onBillingServiceDisconnected() {
                // reconnect on next resume
            }
        });
    }

    private void queryProduct() {
        pendingQueries = 2;
        subOffers = new JSONArray();
        lifeOffer = null;
        billing.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_ID).setProductType(BillingClient.ProductType.SUBS).build()))
                .build(), (r, list) -> {
            if (r.getResponseCode() == BillingClient.BillingResponseCode.OK && list != null && !list.isEmpty()) {
                proDetails = list.get(0);
                for (String plan : new String[]{"monthly", "yearly"}) {
                    ProductDetails.SubscriptionOfferDetails o = pickOffer(plan);
                    if (o == null) continue;
                    try {
                        List<ProductDetails.PricingPhase> phases = o.getPricingPhases().getPricingPhaseList();
                        ProductDetails.PricingPhase last = phases.get(phases.size() - 1);
                        int trialDays = 0;
                        for (ProductDetails.PricingPhase ph : phases) {
                            if (ph.getPriceAmountMicros() == 0) trialDays = periodDays(ph.getBillingPeriod());
                        }
                        subOffers.put(new JSONObject().put("plan", plan).put("price", last.getFormattedPrice())
                                .put("micros", last.getPriceAmountMicros()).put("trialDays", trialDays));
                    } catch (Exception ignored) {
                    }
                }
            }
            productQueryDone();
        });
        billing.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT_LIFE).setProductType(BillingClient.ProductType.INAPP).build()))
                .build(), (r, list) -> {
            if (r.getResponseCode() == BillingClient.BillingResponseCode.OK && list != null && !list.isEmpty()) {
                lifeDetails = list.get(0);
                ProductDetails.OneTimePurchaseOfferDetails od = lifeDetails.getOneTimePurchaseOfferDetails();
                if (od != null) {
                    try {
                        lifeOffer = new JSONObject().put("plan", "lifetime").put("price", od.getFormattedPrice())
                                .put("micros", od.getPriceAmountMicros()).put("trialDays", 0);
                    } catch (Exception ignored) {
                    }
                }
            }
            productQueryDone();
        });
    }

    /** An offer tagged "winback" in Play Console (developer-determined eligibility): shown only to former subscribers. */
    private ProductDetails.SubscriptionOfferDetails winbackOffer() {
        if (proDetails == null || proDetails.getSubscriptionOfferDetails() == null) return null;
        for (ProductDetails.SubscriptionOfferDetails o : proDetails.getSubscriptionOfferDetails()) {
            if (o.getOfferTags() != null && o.getOfferTags().contains("winback")) return o;
        }
        return null;
    }

    private synchronized void productQueryDone() {
        if (--pendingQueries > 0) return;
        JSONArray all = new JSONArray();
        for (int i = 0; i < subOffers.length(); i++) all.put(subOffers.opt(i));
        if (lifeOffer != null) all.put(lifeOffer);
        ProductDetails.SubscriptionOfferDetails wb = winbackOffer();
        if (wb != null) {
            try {
                List<ProductDetails.PricingPhase> ph = wb.getPricingPhases().getPricingPhaseList();
                all.put(new JSONObject().put("plan", "winback").put("base", wb.getBasePlanId())
                        .put("price", ph.get(0).getFormattedPrice()).put("micros", ph.get(0).getPriceAmountMicros())
                        .put("after", ph.get(ph.size() - 1).getFormattedPrice()).put("trialDays", 0));
            } catch (Exception ignored) {
            }
        }
        sendBilling(all.length() > 0, all);
    }

    /** Prefer the offer with a free trial (Play only returns it if the user is eligible), else the base plan. */
    private ProductDetails.SubscriptionOfferDetails pickOffer(String basePlan) {
        if (proDetails == null || proDetails.getSubscriptionOfferDetails() == null) return null;
        ProductDetails.SubscriptionOfferDetails base = null, withOffer = null;
        for (ProductDetails.SubscriptionOfferDetails o : proDetails.getSubscriptionOfferDetails()) {
            if (!basePlan.equals(o.getBasePlanId())) continue;
            if (o.getOfferTags() != null && o.getOfferTags().contains("winback")) continue;
            if (o.getOfferId() == null) base = o; else if (withOffer == null) withOffer = o;
        }
        return withOffer != null ? withOffer : base;
    }

    private static int periodDays(String iso) {
        // ISO 8601 like P14D, P1W, P1M
        try {
            int n = Integer.parseInt(iso.replaceAll("[^0-9]", ""));
            if (iso.endsWith("D")) return n;
            if (iso.endsWith("W")) return n * 7;
            if (iso.endsWith("M")) return n * 30;
            if (iso.endsWith("Y")) return n * 365;
        } catch (Exception ignored) {
        }
        return 0;
    }

    private void sendBilling(boolean available, JSONArray offers) {
        String state;
        try {
            state = new JSONObject().put("available", available).put("offers", offers).toString();
        } catch (Exception e) {
            state = "{\"available\":false,\"offers\":[]}";
        }
        lastBillingJs = "window.pantrioBilling && window.pantrioBilling(" + state + ")";
        if (pageReady) js(lastBillingJs);
    }

    private void refreshPurchases() {
        if (billing == null || !billing.isReady()) return;
        billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS).build(), (r, list) -> {
            if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) subActive = scan(list, PRODUCT_ID);
            sendEntitlement();
        });
        billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.INAPP).build(), (r, list) -> {
            if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) lifeActive = scan(list, PRODUCT_LIFE);
            sendEntitlement();
        });
    }

    /** True if the product is purchased; acknowledges it if needed (unacknowledged purchases are refunded by Google). */
    private boolean scan(List<Purchase> purchases, String productId) {
        boolean active = false;
        if (purchases != null) {
            for (Purchase p : purchases) {
                if (!p.getProducts().contains(productId)) continue;
                if (p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) continue;
                active = true;
                if (!p.isAcknowledged()) {
                    billing.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder()
                            .setPurchaseToken(p.getPurchaseToken()).build(), ar -> { });
                }
            }
        }
        return active;
    }

    private synchronized void sendEntitlement() {
        boolean active = subActive || lifeActive;
        lastEntitlementJs = "window.pantrioEntitlement && window.pantrioEntitlement(" + active + ",'" + (lifeActive ? "life" : "sub") + "')";
        if (pageReady) js(lastEntitlementJs);
    }

    private void onPurchasesUpdated(BillingResult r, List<Purchase> purchases) {
        int code = r.getResponseCode();
        if (code == BillingClient.BillingResponseCode.OK && purchases != null) {
            if (scan(purchases, PRODUCT_ID)) subActive = true;
            if (scan(purchases, PRODUCT_LIFE)) lifeActive = true;
            sendEntitlement();
        } else if (code == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            refreshPurchases();
        } else if (code != BillingClient.BillingResponseCode.USER_CANCELED) {
            js("window.pantrioBuyError && window.pantrioBuyError()");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (billing != null) {
            if (billing.isReady()) refreshPurchases(); else connectBilling();
        }
    }

    @Override
    protected void onDestroy() {
        if (billing != null) billing.endConnection();
        super.onDestroy();
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private class Bridge {
        /** CSV export: lets the user choose where to save the file. */
        @JavascriptInterface
        public void saveCsv(String csv) {
            saveFile("pantrio.csv", "text/csv", csv);
        }

        /** Lets the user choose where to save a file (CSV export, JSON backup). */
        @JavascriptInterface
        public void saveFile(String name, String mime, String content) {
            runOnUiThread(() -> {
                pendingCsv = content;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType(mime);
                i.putExtra(Intent.EXTRA_TITLE, name);
                startActivityForResult(i, REQ_SAVE_CSV);
            });
        }

        /** Opens a file chosen by the user (backup restore); text goes to window.pantrioOpened. */
        @JavascriptInterface
        public void openFile() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_OPEN_FILE);
            });
        }

        /** Android share sheet, e.g. to send a gift code. */
        @JavascriptInterface
        public void share(String text) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(i, null));
            });
        }

        /** Sends the recipe to the Gemini app (or Google Translate, or the share sheet). The text is also copied. */
        @JavascriptInterface
        public void askGemini(String text) {
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Pantrio", text));
                String gemini = "com.google.android.apps.bard";
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
                try {
                    Intent g = new Intent(send).setPackage(gemini);
                    if (g.resolveActivity(getPackageManager()) != null) { startActivity(g); return; }
                    Intent open = getPackageManager().getLaunchIntentForPackage(gemini);
                    if (open != null) { startActivity(open); return; }
                    Intent t = new Intent(send).setPackage("com.google.android.apps.translate");
                    if (t.resolveActivity(getPackageManager()) != null) { startActivity(t); return; }
                    startActivity(Intent.createChooser(send, null));
                } catch (Exception ignored) {
                }
            });
        }

        /** Data for the home-screen widget. */
        @JavascriptInterface
        public void setWidget(String json) {
            getSharedPreferences(ReminderReceiver.PREFS, MODE_PRIVATE).edit().putString(PantrioWidget.KEY, json).apply();
            runOnUiThread(() -> PantrioWidget.refresh(MainActivity.this));
        }

        /** Google Play in-app review (Google decides whether to show it). */
        @JavascriptInterface
        public void askReview() {
            runOnUiThread(() -> {
                ReviewManager rm = ReviewManagerFactory.create(MainActivity.this);
                rm.requestReviewFlow().addOnCompleteListener(task -> {
                    if (task.isSuccessful()) rm.launchReviewFlow(MainActivity.this, task.getResult());
                });
            });
        }

        /** Takes a photo and reads the text on it (mode "exp" = expiry date, "receipt"). Result: window.pantrioOcr(mode, text). */
        @JavascriptInterface
        public void ocr(String mode) {
            runOnUiThread(() -> {
                try {
                    File dir = new File(getCacheDir(), "photos");
                    dir.mkdirs();
                    File f = new File(dir, "ocr.jpg");
                    ocrUri = FileProvider.getUriForFile(MainActivity.this, "pantrio.app.files", f);
                    ocrMode = mode;
                    Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                    i.putExtra(MediaStore.EXTRA_OUTPUT, ocrUri);
                    i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivityForResult(i, REQ_OCR);
                } catch (Exception e) {
                    js("window.pantrioOcr && window.pantrioOcr(" + JSONObject.quote(mode) + ",'')");
                }
            });
        }

        /** Speech to text in the app language. Result: window.pantrioVoice(text). */
        @JavascriptInterface
        public void voice(String lang) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                    i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
                    startActivityForResult(i, REQ_VOICE);
                } catch (Exception e) {
                    js("window.pantrioVoice && window.pantrioVoice('')");
                }
            });
        }

        /** Opens the user's email app with a ready message (gift requests). */
        @JavascriptInterface
        public void email(String to, String subject, String body) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"));
                i.putExtra(Intent.EXTRA_EMAIL, new String[]{to});
                i.putExtra(Intent.EXTRA_SUBJECT, subject);
                i.putExtra(Intent.EXTRA_TEXT, body);
                try {
                    startActivity(i);
                } catch (Exception e) {
                    js("window.pantrioBuyError && window.pantrioBuyError()");
                }
            });
        }

        /** Google Play promo code redemption page. */
        @JavascriptInterface
        public void redeem(String code) {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                            "https://play.google.com/redeem?code=" + URLEncoder.encode(code, "UTF-8"))));
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void syncStart(String json) {
            runOnUiThread(() -> startSync(json, "both"));
        }

        /** mode "receive": wait for the other phone; mode "send": look for the phone that is waiting. */
        @JavascriptInterface
        public void syncStartMode(String json, String mode) {
            runOnUiThread(() -> startSync(json, mode));
        }

        @JavascriptInterface
        public void syncStop() {
            runOnUiThread(() -> stopSync());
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

        /** Starts the Google Play purchase for base plan "monthly" or "yearly". */
        @JavascriptInterface
        public void buy(String plan) {
            runOnUiThread(() -> {
                if ("lifetime".equals(plan)) {
                    if (lifeDetails == null) {
                        js("window.pantrioBuyError && window.pantrioBuyError()");
                        return;
                    }
                    billing.launchBillingFlow(MainActivity.this, BillingFlowParams.newBuilder()
                            .setProductDetailsParamsList(Collections.singletonList(
                                    BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(lifeDetails).build()))
                            .build());
                    return;
                }
                ProductDetails.SubscriptionOfferDetails o = "winback".equals(plan) ? winbackOffer() : pickOffer(plan);
                if (proDetails == null || o == null) {
                    js("window.pantrioBuyError && window.pantrioBuyError()");
                    return;
                }
                BillingFlowParams params = BillingFlowParams.newBuilder()
                        .setProductDetailsParamsList(Collections.singletonList(
                                BillingFlowParams.ProductDetailsParams.newBuilder()
                                        .setProductDetails(proDetails)
                                        .setOfferToken(o.getOfferToken())
                                        .build()))
                        .build();
                billing.launchBillingFlow(MainActivity.this, params);
            });
        }

        /** Opens the Play Store page where the user manages or cancels the subscription. */
        @JavascriptInterface
        public void manage() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                            "https://play.google.com/store/account/subscriptions?sku=" + PRODUCT_ID + "&package=" + getPackageName())));
                } catch (Exception ignored) {
                }
            });
        }

        /** Daily alerts: expiring food (Pro, if turned on) and free-trial end. */
        @JavascriptInterface
        public void setReminders(String json) {
            try {
                JSONObject o = new JSONObject(json);
                getSharedPreferences(ReminderReceiver.PREFS, MODE_PRIVATE).edit().putString(ReminderReceiver.KEY, json).apply();
                if (ReminderReceiver.hasWork(o)) {
                    ReminderReceiver.schedule(MainActivity.this);
                    SharedPreferences sp = getSharedPreferences(ReminderReceiver.PREFS, MODE_PRIVATE);
                    if (!sp.getBoolean("askedNotif", false)) {
                        sp.edit().putBoolean("askedNotif", true).apply();
                        askNotif();
                    }
                } else {
                    ReminderReceiver.cancel(MainActivity.this);
                }
            } catch (Exception ignored) {
            }
        }

        /** Android 13+ needs the user's permission to show notifications. */
        @JavascriptInterface
        public void askNotif() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
                }
            });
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

    /* ---------- Nearby sync (Bluetooth / Wi-Fi Direct via Google Play services) ---------- */
    private static final String SERVICE_ID = "pantrio.app.sync";
    private ConnectionsClient nearby;
    private String syncData, peer, peerName, pendingSyncData, syncMode = "both", pendingMode = "both";
    private boolean sent, received;
    private long sentId = 0;
    private final int myToken = new Random().nextInt(1000000);

    /** Nearby still checks location on every Android version (error 8034 without it), so it is always requested. */
    private String[] nearbyPerms() {
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
        if (Build.VERSION.SDK_INT >= 31) return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION};
    }

    private boolean hasNearbyPerms() {
        for (String p : nearbyPerms()) {
            if (Manifest.permission.ACCESS_FINE_LOCATION.equals(p)) continue; // approximate location is enough
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void syncState(String state, String info) {
        js("window.pantrioSync && window.pantrioSync(" + JSONObject.quote(state) + "," + JSONObject.quote(info == null ? "" : info) + ")");
    }

    private void startSync(String json, String mode) {
        if (!hasNearbyPerms()) {
            pendingSyncData = json;
            pendingMode = mode;
            requestPermissions(nearbyPerms(), REQ_NEARBY_PERMS);
            return;
        }
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
        if (ba == null || !ba.isEnabled()) {
            syncState("bt", "");
            return;
        }
        LocationManager lm = getSystemService(LocationManager.class);
        if (lm != null && !lm.isLocationEnabled()) {
            syncState("loc", "");
            return;
        }
        stopSync();
        syncData = json;
        syncMode = mode == null ? "both" : mode;
        sent = received = false;
        peer = null;
        nearby = Nearby.getConnectionsClient(this);
        String me = Build.MODEL + "|" + myToken;
        if (!"send".equals(syncMode)) nearby.startAdvertising(me, SERVICE_ID, lifecycle,
                        new AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
                .addOnFailureListener(e -> syncState("error", errText(e)));
        if (!"receive".equals(syncMode)) nearby.startDiscovery(SERVICE_ID, new EndpointDiscoveryCallback() {
                    @Override
                    public void onEndpointFound(String id, DiscoveredEndpointInfo info) {
                        // only one side asks to connect: the one with the larger token
                        int other = tokenOf(info.getEndpointName());
                        boolean iCall = "send".equals(syncMode) || myToken > other;
                        if (peer == null && iCall) nearby.requestConnection(me, id, lifecycle)
                                .addOnFailureListener(e -> syncState("error", errText(e)));
                    }

                    @Override
                    public void onEndpointLost(String id) {
                    }
                }, new DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
                .addOnFailureListener(e -> syncState("error", errText(e)));
        syncState("receive".equals(syncMode) ? "waiting" : "searching", "");
    }

    private static String errText(Exception e) {
        if (e instanceof ApiException) {
            int c = ((ApiException) e).getStatusCode();
            // 8001 already active, 8002 already advertising/discovering: not real errors
            return "codice " + c;
        }
        return e.getMessage() == null ? "" : e.getMessage();
    }

    private static int tokenOf(String name) {
        try {
            return Integer.parseInt(name.substring(name.lastIndexOf('|') + 1));
        } catch (Exception e) {
            return 0;
        }
    }

    private static String nameOf(String name) {
        int i = name.lastIndexOf('|');
        return i > 0 ? name.substring(0, i) : name;
    }

    private void stopSync() {
        if (nearby == null) return;
        nearby.stopAdvertising();
        nearby.stopDiscovery();
        nearby.stopAllEndpoints();
    }

    private final ConnectionLifecycleCallback lifecycle = new ConnectionLifecycleCallback() {
        @Override
        public void onConnectionInitiated(String id, ConnectionInfo info) {
            if (peer != null && !peer.equals(id)) {
                nearby.rejectConnection(id);
                return;
            }
            peer = id;
            peerName = nameOf(info.getEndpointName());
            nearby.acceptConnection(id, payloadCallback);
        }

        @Override
        public void onConnectionResult(String id, ConnectionResolution result) {
            if (!result.getStatus().isSuccess()) {
                if (id.equals(peer)) peer = null;
                syncState("error", "connessione rifiutata, codice " + result.getStatus().getStatusCode());
                return;
            }
            nearby.stopAdvertising();
            nearby.stopDiscovery();
            syncState("connected", peerName);
            Payload p = Payload.fromStream(new ByteArrayInputStream(syncData.getBytes(StandardCharsets.UTF_8)));
            sentId = p.getId();
            nearby.sendPayload(id, p);
        }

        @Override
        public void onDisconnected(String id) {
            if (!(sent && received)) syncState("error", "");
            peer = null;
        }
    };

    private final PayloadCallback payloadCallback = new PayloadCallback() {
        @Override
        public void onPayloadReceived(String id, Payload payload) {
            if (payload.getType() != Payload.Type.STREAM || payload.asStream() == null) return;
            InputStream in = payload.asStream().asInputStream();
            new Thread(() -> {
                try {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    in.close();
                    syncState("data", new String(bo.toByteArray(), StandardCharsets.UTF_8));
                    received = true;
                    runOnUiThread(() -> finishSyncIfDone());
                } catch (Exception e) {
                    syncState("error", "");
                }
            }).start();
        }

        @Override
        public void onPayloadTransferUpdate(String id, PayloadTransferUpdate update) {
            if (update.getPayloadId() == sentId && update.getStatus() == PayloadTransferUpdate.Status.SUCCESS) {
                sent = true;
                finishSyncIfDone();
            } else if (update.getPayloadId() == sentId && update.getStatus() == PayloadTransferUpdate.Status.FAILURE) {
                syncState("error", "");
            }
        }
    };

    private void finishSyncIfDone() {
        if (!(sent && received)) return;
        syncState("done", "");
        // give the other phone a moment to finish reading before closing the link
        web.postDelayed(this::stopSync, 3000);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_NEARBY_PERMS) return;
        if (hasNearbyPerms() && pendingSyncData != null) {
            String d = pendingSyncData;
            pendingSyncData = null;
            startSync(d, pendingMode);
        } else {
            pendingSyncData = null;
            syncState("perm", "");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OCR) {
            String mode = ocrMode;
            if (resultCode != RESULT_OK || ocrUri == null) return;
            try {
                InputImage img = InputImage.fromFilePath(this, ocrUri);
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(img)
                        .addOnSuccessListener(t -> js("window.pantrioOcr && window.pantrioOcr(" + JSONObject.quote(mode) + "," + JSONObject.quote(t.getText()) + ")"))
                        .addOnFailureListener(e -> js("window.pantrioOcr && window.pantrioOcr(" + JSONObject.quote(mode) + ",'')"));
            } catch (Exception e) {
                js("window.pantrioOcr && window.pantrioOcr(" + JSONObject.quote(mode) + ",'')");
            }
            return;
        }
        if (requestCode == REQ_VOICE) {
            String text = "";
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (r != null && !r.isEmpty()) text = r.get(0);
            }
            js("window.pantrioVoice && window.pantrioVoice(" + JSONObject.quote(text) + ")");
            return;
        }
        if (requestCode == REQ_OPEN_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                try (InputStream in = getContentResolver().openInputStream(data.getData())) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    String text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
                    web.evaluateJavascript("window.pantrioOpened && window.pantrioOpened(" + JSONObject.quote(text) + ")", null);
                } catch (Exception ignored) {
                }
            }
            return;
        }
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
