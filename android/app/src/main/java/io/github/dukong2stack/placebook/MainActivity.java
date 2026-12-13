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
        Diag.install(this);
        registerPlugin(PlacebookPlugin.class);
        // 동작(걷기 시작·장소 추가 등)은 ActionActivity만 받음. 이 화면의 시작 정보에 남은 것은 무시하고 지움
        // (앱 아이콘으로 그냥 열면 남아 있던 동작도 버림)
        Store.forgetIfLauncher(this, getIntent());
        getIntent().removeExtra("pb_action");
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
        Store.forgetIfLauncher(this, intent);
        intent.removeExtra("pb_action");
        super.onNewIntent(intent);
        PlacebookPlugin.ping("action");
    }
}
