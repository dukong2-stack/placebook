package io.github.dukong2stack.placebook;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 여행·지금 여기 위젯(4×1).
 * 왼쪽 파랑 ✈: 여행 중이면 일정에 담기, 아니면 직접 여행 시작. 옆에 여행 요약(여행 정보는 웹앱이 widgetData로 넘김), 여행 중이면 📝 에피소드.
 * 오른쪽: 지금 있는 곳의 상호·거리(Here가 찾음)·↻ + 주황 ＋(내 장소 저장) — 여행과 상관없이 늘.
 */
public class PlaceWidget extends AppWidgetProvider {
    static final String A_HERE = "pb.W_HERE";

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
        Here.refresh(c, false);   // 30분마다: 100m 넘게 옮겼을 때만 새로 찾음
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (i != null && A_HERE.equals(i.getAction())) {
            PendingResult pr = goAsync();
            Store.p(c).edit().putString("hName", "찾는 중…").putString("hSub", "").putString("hDist", "").apply();
            update(c);
            AddWidget.update(c);
            Here.refresh(c, true, pr);
            return;
        }
        super.onReceive(c, i);
    }

    /** ↻ 버튼 (4×1·1×1 함께 씀) */
    static PendingIntent refreshIntent(Context c, int req) {
        Intent ri = new Intent(c, PlaceWidget.class).setAction(A_HERE);
        return PendingIntent.getBroadcast(c, req, ri, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 저장 버튼: 찾은 상호가 있으면 이름·주소·좌표를 채운 장소 추가 창, 없으면 지금 위치로 장소 추가 */
    static PendingIntent saveIntent(Context c, int req) {
        SharedPreferences sp = Store.p(c);
        String act = "add";
        try {
            if (sp.getFloat("hLat", 0) != 0 && System.currentTimeMillis() - sp.getLong("hAt", 0) < 3 * 3600_000L) {
                JSONObject a = new JSONObject();
                a.put("n", sp.getString("hIsPlace", "").isEmpty() ? "" : sp.getString("hName", ""));
                a.put("a", sp.getString("hAddr", ""));
                a.put("k", sp.getString("hCat", ""));
                a.put("lat", sp.getFloat("hLat", 0));
                a.put("lng", sp.getFloat("hLng", 0));
                act = "addplace:" + a;
            }
        } catch (Exception ignored) {}
        return Store.openApp(c, act, req);
    }

    static String hereName(SharedPreferences sp) {
        String n = sp.getString("hName", "");
        return n.isEmpty() ? "↻를 눌러 찾기" : n;
    }

    static void update(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, PlaceWidget.class));
            if (ids == null || ids.length == 0) return;
            SharedPreferences sp = Store.p(c);
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_place);

            JSONObject d = new JSONObject();
            try { d = new JSONObject(sp.getString("wData", "{}")); } catch (Exception ignored) {}
            JSONObject trip = d.optJSONObject("trip");
            Store.widgetBg(c, v, trip != null ? R.drawable.w_bg_trip : R.drawable.w_bg,
                new int[] { R.id.w_pep_bg }, new int[] { R.id.w_psub, R.id.w_psub2, R.id.w_hcap });
            if (trip != null) {
                v.setTextViewText(R.id.w_ptitle, trip.optString("title", "여행"));
                v.setTextViewText(R.id.w_pday, "Day " + trip.optInt("day", 1));
                v.setViewVisibility(R.id.w_pday, View.VISIBLE);
                StringBuilder sb = new StringBuilder("오늘 " + trip.optInt("n", 0) + "곳");
                JSONArray ch = trip.optJSONArray("chips");
                if (ch != null) for (int j = 0; j < Math.min(2, ch.length()); j++) sb.append(" · ").append(ch.optString(ch.length() - 1 - j));
                v.setTextViewText(R.id.w_psub, sb.toString());
                v.setTextViewText(R.id.w_psub2, "✈ 눌러서 일정에 담기");
                v.setOnClickPendingIntent(R.id.w_pmain, Store.openApp(c, "trip:here", 460));
                v.setViewVisibility(R.id.w_pep, View.VISIBLE);
                v.setOnClickPendingIntent(R.id.w_pep, Store.openApp(c, "trip:ep", 461));
            } else {
                v.setTextViewText(R.id.w_ptitle, "여행 시작");
                v.setViewVisibility(R.id.w_pday, View.GONE);
                JSONObject last = d.optJSONObject("last");
                v.setTextViewText(R.id.w_psub, last != null ? "지난 여행 · " + last.optString("title") + " (" + last.optInt("m") + "월)" : "아직 여행 기록 없음");
                v.setTextViewText(R.id.w_psub2, d.has("trips") ? "여행 " + d.optInt("trips") + "번 · 장소 " + d.optInt("places") + "곳" : "앱을 열면 정보가 나옵니다");
                v.setOnClickPendingIntent(R.id.w_pmain, Store.openApp(c, "tripstartlocal", 462));
                v.setViewVisibility(R.id.w_pep, View.GONE);
            }
            v.setOnClickPendingIntent(R.id.w_pleft, Store.openApp(c, "open:trip", 463));

            // 오른쪽: 지금 여기
            String dist = sp.getString("hDist", ""), sub = sp.getString("hSub", "");
            v.setTextViewText(R.id.w_hcap, !dist.isEmpty() ? "지금 여기 · " + dist : sub.isEmpty() ? "지금 여기" : sub);
            v.setTextViewText(R.id.w_hname, hereName(sp));
            v.setOnClickPendingIntent(R.id.w_href, refreshIntent(c, 464));
            v.setOnClickPendingIntent(R.id.w_hbox, saveIntent(c, 466));
            v.setOnClickPendingIntent(R.id.w_hsave, saveIntent(c, 465));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
