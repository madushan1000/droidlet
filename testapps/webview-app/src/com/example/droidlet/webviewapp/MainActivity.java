/*
 * droidlet WebView probe: reports whether the host exposes a usable WebView
 * provider, then tries to create one and load a data: URL.
 */

package com.example.droidlet.webviewapp;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class MainActivity extends Activity {
    private static final String TAG = "WebViewApp";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean feature = getPackageManager()
                .hasSystemFeature(PackageManager.FEATURE_WEBVIEW);
        Log.i(TAG, "hasSystemFeature(webview)=" + feature);
        try {
            Object pkg = WebView.getCurrentWebViewPackage();
            Log.i(TAG, "current provider=" + pkg);
        } catch (Throwable t) {
            Log.i(TAG, "getCurrentWebViewPackage failed: " + t);
        }

        WebView webView;
        try {
            webView = new WebView(this);
            Log.i(TAG, "WebView created");
        } catch (Throwable t) {
            Log.e(TAG, "WebView creation failed: " + t);
            Log.e(TAG, Log.getStackTraceString(t));
            finishDelayed(1500);
            return;
        }

        webView.getSettings().setJavaScriptEnabled(true);
        setContentView(webView);
        Log.i(TAG, "WebView size=" + webView.getWidth() + "x" + webView.getHeight());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                Log.i(TAG, "onPageStarted url=" + url);
            }
            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                    String failingUrl) {
                Log.e(TAG, "onReceivedError code=" + errorCode + " desc=" + description
                        + " url=" + failingUrl);
            }
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
                Log.i(TAG, "doUpdateVisitedHistory url=" + url + " reload=" + reload);
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                Log.i(TAG, "onPageFinished url=" + url);
                view.evaluateJavascript("document.body.innerText",
                        new android.webkit.ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                Log.i(TAG, "page text=" + value);
                            }
                        });
            }
        });
        webView.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView view, String title) {
                Log.i(TAG, "onReceivedTitle title=" + title);
            }
        });
        webView.loadDataWithBaseURL("https://example.com/",
                "<html><body style='background:#eef'>"
                        + "<h1 style='font-size:48px;color:#c00'>droidlet webview</h1>"
                        + "<div style='background:#0a0;width:220px;height:120px'></div>"
                        + "<script>document.body.appendChild("
                        + "document.createTextNode(' js-ok'));</script></body></html>",
                // The history URL is what getUrl() reports; with null, Chromium
                // reports about:blank for every loadDataWithBaseURL() page.
                "text/html", "utf-8", "https://example.com/");
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                Log.i(TAG, "url after 2s=" + webView.getUrl()
                        + " progress=" + webView.getProgress());
                webView.invalidate();
                webView.evaluateJavascript("1+1",
                        new android.webkit.ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                Log.i(TAG, "delayed js 1+1=" + value);
                            }
                        });
                webView.evaluateJavascript("document.body ? document.body.innerText : 'nobody'",
                        new android.webkit.ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                Log.i(TAG, "delayed page text=" + value
                                        + " size=" + webView.getWidth() + "x"
                                        + webView.getHeight()
                                        + " url=" + webView.getUrl()
                                        + " title=" + webView.getTitle());
                            }
                        });
            }
        }, 2000);
        finishDelayed(8000);
    }

    private void finishDelayed(long millis) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }, millis);
    }
}
