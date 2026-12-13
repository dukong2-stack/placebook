package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/** 홈 화면 위젯(한 줄): 걷기·조깅 시작, 종료(저장). 기록 중에는 종료 버튼에 거리 표시 */
public class RecWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
    }

    static void update(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, RecWidget.class));
            if (ids == null || ids.length == 0) return;
            SharedPreferences sp = Store.p(c);
            boolean rec = sp.getBoolean("recOn", false), run = sp.getBoolean("recRunning", false);
            // 기록 중이면 종료 버튼에 거리, 일시정지면 '❚❚'
            String stop = rec ? (run ? "■ " : "❚❚ ") + Store.km(sp.getFloat("recDist", 0)) : "■ 종료";
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_rec);
            v.setTextViewText(R.id.w_stop, stop);
            v.setOnClickPendingIntent(R.id.w_walk, Store.openApp(c, "rec:walk", 402));
            v.setOnClickPendingIntent(R.id.w_run, Store.openApp(c, "rec:run", 403));
            v.setOnClickPendingIntent(R.id.w_stop, Store.openApp(c, "rec:stop", 404));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
