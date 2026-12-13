package io.github.dukong2stack.placebook;

import android.content.Intent;
import android.os.Bundle;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

/** 웹앱(index.html)을 감싸는 화면. 알림·위젯·바로가기에서 넘어온 동작(pb_action)을 웹앱에 전달한다. */
public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(PlacebookPlugin.class);
        Store.stashAction(this, getIntent());
        super.onCreate(savedInstanceState);
        Store.channels(this);

        // 뒤로 버튼: 웹앱 안에서 뒤로(시트 닫기·탭 이동) → 더 없으면 앱을 뒤로 보냄(기록은 계속)
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView wv = getBridge() != null ? getBridge().getWebView() : null;
                if (wv != null && wv.canGoBack()) {
                    wv.goBack();
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        Store.stashAction(this, intent);
        super.onNewIntent(intent);
        PlacebookPlugin.ping("action");
    }
}
