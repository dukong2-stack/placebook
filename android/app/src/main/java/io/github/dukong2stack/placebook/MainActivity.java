package io.github.dukong2stack.placebook;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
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
        takeFile(getIntent());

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
        if (takeFile(intent)) PlacebookPlugin.ping("import");
    }

    /** 카톡·메일·파일 앱에서 백업 파일(.json)을 '마이트립로그로 열기' 하거나 공유하면 앱 안 임시 파일로 옮겨 두고, 웹앱이 importRead 로 읽어 되살림 */
    private boolean takeFile(Intent in) {
        if (in == null) return false;
        String act = in.getAction();
        Uri u = null;
        if (Intent.ACTION_VIEW.equals(act)) u = in.getData();
        else if (Intent.ACTION_SEND.equals(act)) u = in.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u == null) return false;
        File dst = new File(getCacheDir(), "import.json");
        try (InputStream is = getContentResolver().openInputStream(u); OutputStream os = new FileOutputStream(dst)) {
            if (is == null) return false;
            byte[] b = new byte[65536];
            long tot = 0;
            int n;
            while ((n = is.read(b)) > 0) { os.write(b, 0, n); tot += n; if (tot > 300L * 1024 * 1024) throw new Exception("too big"); }
        } catch (Exception e) {
            dst.delete();
            Diag.log(this, "가져온 파일을 읽지 못함: " + e.getMessage());
            return false;
        }
        in.setAction(Intent.ACTION_MAIN);
        in.setData(null);
        in.removeExtra(Intent.EXTRA_STREAM);
        return true;
    }
}
