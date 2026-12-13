package io.github.dukong2stack.placebook;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * 위젯·알림·바로가기 버튼이 거쳐 가는 보이지 않는 화면.
 * 누른 동작(걷기 시작, 장소 추가 등)만 저장하고 본 화면(MainActivity)을 '그냥' 연다.
 * 본 화면의 시작 정보에 동작이 남지 않으므로, 나중에 앱을 다시 열 때 그 동작이 되풀이되지 않는다.
 */
public class ActionActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String act = getIntent() != null ? getIntent().getStringExtra("pb_action") : null;
        if (act != null && act.startsWith("trip")) androidx.core.app.NotificationManagerCompat.from(this).cancel(Store.N_ASK);
        if (savedInstanceState == null) Store.stashAction(this, getIntent());
        Intent m = new Intent(this, MainActivity.class);
        m.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(m);
        PlacebookPlugin.ping("action");
        finish();
        overridePendingTransition(0, 0);
    }
}
