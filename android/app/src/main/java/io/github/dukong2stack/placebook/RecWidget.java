package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Build;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/** 홈 화면 위젯: 걷기·조깅 시작, 종료 — 앱을 열지 않고 바로. 기록 중에는 종료 버튼에 거리 표시 */
public class RecWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
    }

    private static PendingIntent svc(Context c, String action, String type, int req) {
        Intent i = new Intent(c, TrackService.class).setAction(action);
        if (type != null) i.putExtra("type", type);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(c, req, i, fl) : PendingIntent.getService(c, req, i, fl);
    }

    /** 가로·세로 위젯을 모두 지금 상태로 갱신 */
    static void update(Context c) {
        update(c, RecWidget.class, R.layout.widget_rec);
        update(c, RecWidgetV.class, R.layout.widget_rec_v);
    }

    private static void update(Context c, Class<?> cls, int layout) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, cls));
            if (ids == null || ids.length == 0) return;
            SharedPreferences sp = Store.p(c);
            boolean rec = sp.getBoolean("recOn", false), run = sp.getBoolean("recRunning", false);
            // 기록 중이면 종료 버튼에 거리, 일시정지면 '❚❚'
            String stop = rec ? (run ? "■ " : "❚❚ ") + Store.km(sp.getFloat("recDist", 0)) : "■ 종료";
            RemoteViews v = new RemoteViews(c.getPackageName(), layout);
            v.setTextViewText(R.id.w_stop, stop);
            if (TrackService.hasFine(c)) {
                // 앱을 열지 않고 바로 시작·종료 (종료한 기록은 앱을 열 때 저장됨)
                v.setOnClickPendingIntent(R.id.w_walk, svc(c, TrackService.A_W_START, "walk", 412));
                v.setOnClickPendingIntent(R.id.w_run, svc(c, TrackService.A_W_START, "run", 413));
                v.setOnClickPendingIntent(R.id.w_stop, rec ? svc(c, TrackService.A_W_STOP, null, 414) : Store.openApp(c, "open:rec", 404));
            } else {
                // 위치 권한이 아직 없으면 앱을 열어 권한부터
                v.setOnClickPendingIntent(R.id.w_walk, Store.openApp(c, "rec:walk", 402));
                v.setOnClickPendingIntent(R.id.w_run, Store.openApp(c, "rec:run", 403));
                v.setOnClickPendingIntent(R.id.w_stop, Store.openApp(c, "rec:stop", 404));
            }
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
