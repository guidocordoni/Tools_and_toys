package app.pantrio;

import android.Manifest;
import android.app.Activity;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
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

    private synchronized void productQueryDone() {
        if (--pendingQueries > 0) return;
        JSONArray all = new JSONArray();
        for (int i = 0; i < subOffers.length(); i++) all.put(subOffers.opt(i));
        if (lifeOffer != null) all.put(lifeOffer);
        sendBilling(all.length() > 0, all);
    }

    /** Prefer the offer with a free trial (Play only returns it if the user is eligible), else the base plan. */
    private ProductDetails.SubscriptionOfferDetails pickOffer(String basePlan) {
        if (proDetails == null || proDetails.getSubscriptionOfferDetails() == null) return null;
        ProductDetails.SubscriptionOfferDetails base = null, withOffer = null;
        for (ProductDetails.SubscriptionOfferDetails o : proDetails.getSubscriptionOfferDetails()) {
            if (!basePlan.equals(o.getBasePlanId())) continue;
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
                ProductDetails.SubscriptionOfferDetails o = pickOffer(plan);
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
