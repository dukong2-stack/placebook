package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/** 2×1 장소 추가 위젯: 지금 있는 곳의 상호·거리 + ↻ + ＋ 저장 (상호 찾기는 Here, 여행·지금 여기 위젯과 같은 결과를 씀) */
public class AddWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
        Here.refresh(c, false);
    }

    static void update(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, AddWidget.class));
            if (ids == null || ids.length == 0) return;
            SharedPreferences sp = Store.p(c);
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_add);
            Store.widgetBg(c, v, R.drawable.w_bg, null, new int[] { R.id.w_adist });
            String dist = sp.getString("hDist", "");
            v.setTextViewText(R.id.w_adist, dist.isEmpty() ? "지금 여기" : "지금 여기 · " + dist);
            v.setTextViewText(R.id.w_aname, PlaceWidget.hereName(sp).replace("↻를 눌러 찾기", "↻ 눌러 찾기"));
            v.setOnClickPendingIntent(R.id.w_aref, PlaceWidget.refreshIntent(c, 451));
            v.setOnClickPendingIntent(R.id.w_add, PlaceWidget.pickIntent(c, "place", 452));
            v.setOnClickPendingIntent(R.id.w_asave, PlaceWidget.confirmIntent(c, 450));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
