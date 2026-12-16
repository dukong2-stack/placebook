package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.widget.RemoteViews;

/** 1×1 걷기 시작 위젯: 앱을 열지 않고 걷기 기록 시작. 기록 중이면 '기록 중'으로 바뀌고 누르면 앱의 기록 화면 */
public class WalkWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
    }

    static void update(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, WalkWidget.class));
            if (ids == null || ids.length == 0) return;
            boolean rec = Store.p(c).getBoolean("recOn", false);
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_walk);
            Store.widgetBg(c, v, R.drawable.w_bg_blue);
            v.setTextViewText(R.id.w_wklab, rec ? "기록 중" : "걷기 시작");
            v.setOnClickPendingIntent(R.id.w_wk, rec ? Store.openApp(c, "open:rec", 440)
                : TrackService.hasFine(c) ? RecWidget.svc(c, TrackService.A_W_START, "walk", 441) : Store.openApp(c, "rec:walk", 442));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
