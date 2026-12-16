package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.widget.RemoteViews;

/** 1×1 여기 저장 위젯: 지금 위치로 장소 추가 창을 바로 연다 */
public class AddWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
    }

    static void update(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, AddWidget.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_add);
            Store.widgetBg(c, v, R.drawable.w_bg);
            v.setOnClickPendingIntent(R.id.w_add, Store.openApp(c, "add", 450));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
