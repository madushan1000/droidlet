/*
 * droidlet WebView network probe: loads a remote page and reports lifecycle
 * callbacks and the resulting document title.
 */

package com.example.droidlet.gmsprobe;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class WebProbeActivity extends Activity {
    private static final String TAG = "GmsProbe";
    private static final String URL = "https://example.com/";

    private WebView mWebView;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        mWebView = new WebView(this);
        mWebView.getSettings().setJavaScriptEnabled(true);
        setContentView(mWebView);
        mWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                Log.i(TAG, "web page finished: " + url);
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                    String failingUrl) {
                Log.e(TAG, "web page error " + errorCode + " " + description
                        + " " + failingUrl);
            }
        });
        mWebView.loadUrl(URL);
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                mWebView.evaluateJavascript("document.title",
                        new android.webkit.ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                Log.i(TAG, "web title=" + value
                                        + " url=" + mWebView.getUrl());
                            }
                        });
            }
        }, 12000);
    }
}
