package com.github.xfalcon.vhosts;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;

import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryProductDetailsResult;
import com.github.xfalcon.vhosts.util.LogUtils;
import com.github.xfalcon.vhosts.util.UiUtils;

import java.util.Collections;
import java.util.List;

public class DonationActivity extends AppCompatActivity {
    private static final String TAG = DonationActivity.class.getSimpleName();
    private static final boolean IS_GOOGLE_PLAY = BuildConfig.IS_GOOGLE_PLAY;
    private static final String STORE_URI = "market://details?id=com.github.xfalcon.vhosts";
    private static final String STORE_URI_WEB = "https://play.google.com/store/apps/details?id=com.github.xfalcon.vhosts";
    private static final String PAYPAL_ADDRESS = "https://www.paypal.com/cgi-bin/webscr?cmd=_donations&business=X2SCFSHBXUMUC&lc=GB&item_name=Donate&no_note=0&currency_code=USD";
    private static final String BITCOIN_ADDRESS = "1JwQYRiGm7JBuWSaxuVrFvatHTwJ5mzAdm";
    private static final String ALIPAY_QR_ADDRESS = "https://raw.githubusercontent.com/x-falcon/tools/master/a.png";
    private static final String ALIPAY_INTENT_URI = "intent://platformapi/startapp?saId=10000007&clientVersion=3.7.0.0718&qrcode=https%3A%2F%2Fqr.alipay.com%2Faex00155nkzbj7tuxj3vw38#Intent;scheme=alipayqr;package=com.eg.android.AlipayGphone;end";
    private static final String WECHAT_PAY_QR_ADDRESS = "https://raw.githubusercontent.com/x-falcon/tools/master/w.png";

    private static final String[] PRODUCT_IDS = {
            "donate", "donate2", "donate4", "donate6", "donate8", "donate10"
    };
    private static final int[] PRODUCT_BUTTON_IDS = {
            R.id.bt_google, R.id.bt_google2, R.id.bt_google4,
            R.id.bt_google6, R.id.bt_google8, R.id.bt_google10
    };

    private BillingClient billingClient;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_donation);
        UiUtils.applySystemBarInsets(this, findViewById(R.id.donation_root));
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
        }

        setPaymentChannelVisibility();
        findViewById(R.id.bt_rate).setOnClickListener(view -> rateOnStore());
        findViewById(R.id.bt_alipay).setOnClickListener(view -> donateAlipay());
        findViewById(R.id.bt_weixin).setOnClickListener(view -> openBrowser(WECHAT_PAY_QR_ADDRESS));
        findViewById(R.id.bt_paypal).setOnClickListener(view -> openBrowser(PAYPAL_ADDRESS));
        findViewById(R.id.bt_bit).setOnClickListener(this::donateBitcoin);
        findViewById(R.id.bt_bit).setOnLongClickListener(this::copyBitcoinAddress);
        for (int i = 0; i < PRODUCT_BUTTON_IDS.length; i++) {
            String productId = PRODUCT_IDS[i];
            findViewById(PRODUCT_BUTTON_IDS[i]).setOnClickListener(view -> startGooglePlayPurchase(productId));
        }
        if (IS_GOOGLE_PLAY) {
            initializeBillingClient();
        }
    }

    private void setPaymentChannelVisibility() {
        int nonPlayVisibility = IS_GOOGLE_PLAY ? View.GONE : View.VISIBLE;
        findViewById(R.id.cv_alipay).setVisibility(nonPlayVisibility);
        findViewById(R.id.cv_wexin).setVisibility(nonPlayVisibility);
        findViewById(R.id.cv_paypal).setVisibility(nonPlayVisibility);
        findViewById(R.id.cv_bit).setVisibility(nonPlayVisibility);
        findViewById(R.id.cv_google).setVisibility(nonPlayVisibility);
        int playVisibility = IS_GOOGLE_PLAY ? View.VISIBLE : View.GONE;
        findViewById(R.id.cv_google2).setVisibility(playVisibility);
        findViewById(R.id.cv_google4).setVisibility(playVisibility);
        findViewById(R.id.cv_google6).setVisibility(playVisibility);
        findViewById(R.id.cv_google8).setVisibility(playVisibility);
        findViewById(R.id.cv_google10).setVisibility(playVisibility);
    }

    private void initializeBillingClient() {
        PendingPurchasesParams pendingParams = PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build();
        billingClient = BillingClient.newBuilder(this)
                .enablePendingPurchases(pendingParams)
                .enableAutoServiceReconnection()
                .setListener((billingResult, purchases) -> {
                    if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK
                            && purchases != null) {
                        consumeDonations(purchases);
                    } else {
                        LogUtils.e(TAG, "Purchase update failed: " + billingResult.getDebugMessage());
                    }
                })
                .build();
        billingClient.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(@NonNull BillingResult billingResult) {
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    for (int buttonId : PRODUCT_BUTTON_IDS) {
                        findViewById(buttonId).setEnabled(true);
                    }
                } else {
                    LogUtils.e(TAG, "Billing setup failed: " + billingResult.getDebugMessage());
                }
            }

            @Override
            public void onBillingServiceDisconnected() {
                LogUtils.w(TAG, "Billing service disconnected; automatic reconnection is enabled");
            }
        });
    }

    private void startGooglePlayPurchase(String productId) {
        if (billingClient == null || !billingClient.isReady()) {
            Toast.makeText(this, R.string.billing_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        QueryProductDetailsParams.Product product = QueryProductDetailsParams.Product.newBuilder()
                .setProductId(productId)
                .setProductType(BillingClient.ProductType.INAPP)
                .build();
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(product))
                .build();
        billingClient.queryProductDetailsAsync(params, this::onProductDetailsResponse);
    }

    private void onProductDetailsResponse(@NonNull BillingResult billingResult,
                                          @NonNull QueryProductDetailsResult result) {
        List<ProductDetails> products = result.getProductDetailsList();
        if (billingResult.getResponseCode() != BillingClient.BillingResponseCode.OK
                || products.isEmpty()) {
            LogUtils.e(TAG, "Product query failed: " + billingResult.getDebugMessage());
            Toast.makeText(this, R.string.billing_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        BillingFlowParams.ProductDetailsParams productParams =
                BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(products.get(0))
                        .build();
        BillingFlowParams flowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(productParams))
                .build();
        BillingResult launchResult = billingClient.launchBillingFlow(this, flowParams);
        if (launchResult.getResponseCode() != BillingClient.BillingResponseCode.OK) {
            LogUtils.e(TAG, "Unable to launch billing flow: " + launchResult.getDebugMessage());
        }
    }

    private void consumeDonations(List<Purchase> purchases) {
        for (Purchase purchase : purchases) {
            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                continue;
            }
            ConsumeParams params = ConsumeParams.newBuilder()
                    .setPurchaseToken(purchase.getPurchaseToken())
                    .build();
            billingClient.consumeAsync(params, (result, token) -> {
                if (result.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                    LogUtils.e(TAG, "Unable to consume donation: " + result.getDebugMessage());
                }
            });
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void rateOnStore() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(STORE_URI)));
        } catch (ActivityNotFoundException e) {
            openBrowser(STORE_URI_WEB);
        }
    }

    private void donateAlipay() {
        try {
            startActivity(Intent.parseUri(ALIPAY_INTENT_URI, Intent.URI_INTENT_SCHEME));
        } catch (Exception e) {
            openBrowser(ALIPAY_QR_ADDRESS);
        }
    }

    private void donateBitcoin(View view) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("bitcoin:" + BITCOIN_ADDRESS)));
        } catch (ActivityNotFoundException e) {
            view.performLongClick();
        }
    }

    private boolean copyBitcoinAddress(View view) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Bitcoin address", BITCOIN_ADDRESS));
        Toast.makeText(this, R.string.tip_bitcoin, Toast.LENGTH_SHORT).show();
        return true;
    }

    private void openBrowser(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            LogUtils.e(TAG, "No application can open " + url, e);
        }
    }

    @Override
    protected void onDestroy() {
        if (billingClient != null) {
            billingClient.endConnection();
        }
        super.onDestroy();
    }
}
