package ru.vmeste.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.*;

/** Вход на странице самого Яндекса. Приложение получает только токен, не пароль. */
public final class LoginActivity extends Activity {
    // идентификатор официального приложения, так входят сторонние клиенты
    private static final String URL = "https://oauth.yandex.ru/authorize?response_type=token"
            + "&client_id=23cabbbdc6cd418abb4b39c32c41195d";
    private WebView web;
    private boolean done;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (take(u.toString())) return true;
                return !"https".equals(u.getScheme());
            }

            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                take(url);
            }
        });
        setContentView(web);
        web.loadUrl(URL);
    }

    private boolean take(String url) {
        if (done) return true;
        Uri u = Uri.parse(url);
        String fragment = u.getEncodedFragment();
        String host = u.getHost();
        if (fragment == null || host == null
                || !(host.equals("yandex.ru") || host.endsWith(".yandex.ru"))) return false;
        for (String part : fragment.split("&")) {
            if (part.startsWith("access_token=")) {
                done = true;
                setResult(RESULT_OK, new Intent().putExtra("token",
                        Uri.decode(part.substring("access_token=".length()))));
                finish();
                return true;
            }
        }
        return false;
    }

    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }
}
