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
        // 다시 만들어진 화면(앱이 잠시 꺼졌다 켜짐, 최근 앱에서 열기)은 처음 열 때 받은 동작을 되풀이하지 않음
        boolean fromHistory = (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        if (savedInstanceState == null && !fromHistory) Store.stashAction(this, getIntent());
        else getIntent().removeExtra("pb_action");
        super.onCreate(savedInstanceState);
        Store.channels(this);

        // 뒤로 버튼: 웹앱의 pbBack()이 처리(창 닫기 → 이전 탭 → 지도 탭)하고, 더 갈 곳이 없으면 앱을 뒤로 보냄(기록은 계속)
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView wv = getBridge() != null ? getBridge().getWebView() : null;
                if (wv == null) {
                    moveTaskToBack(true);
                    return;
                }
                wv.evaluateJavascript("(window.pbBack?window.pbBack():false)", r -> {
                    if (r == null || "false".equals(r) || "null".equals(r)) moveTaskToBack(true);
                });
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
