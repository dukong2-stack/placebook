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
 * 여행·장소 위젯(4×2).
 * 왼쪽: 여행 중이면 여행 이름·Day·오늘 담긴 곳 + [일정에 담기][📝], 아니면 지난 여행·누적 수 + [직접 여행 시작].
 *       여행 정보는 앱을 열 때 웹앱이 widgetData로 넘겨 줌(wData).
 * 오른쪽: 지금 있는 곳의 상호(Here가 찾음) + [내 장소 저장] — 여행과 상관없이 늘.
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
            Store.p(c).edit().putString("hName", "찾는 중…").putString("hSub", "").apply();
            update(c);
            Here.refresh(c, true, pr);
            return;
        }
        super.onReceive(c, i);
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
            int[] chips = { R.id.w_pc1, R.id.w_pc2, R.id.w_pc3 };
            if (trip != null) {
                Store.widgetBg(c, v, R.drawable.w_bg_trip);
                v.setTextViewText(R.id.w_ptitle, trip.optString("title", "여행"));
                int n = trip.optInt("n", 0);
                v.setTextViewText(R.id.w_psub, "Day " + trip.optInt("day", 1) + " · 오늘 " + n + "곳");
                v.setTextViewText(R.id.w_psub2, "");
                v.setViewVisibility(R.id.w_psub2, View.GONE);
                JSONArray ch = trip.optJSONArray("chips");
                int k = ch == null ? 0 : Math.min(3, ch.length());
                v.setViewVisibility(R.id.w_pchips, k > 0 ? View.VISIBLE : View.GONE);
                for (int j = 0; j < 3; j++) {
                    if (j < k) { v.setTextViewText(chips[j], ch.optString(j)); v.setViewVisibility(chips[j], View.VISIBLE); }
                    else v.setViewVisibility(chips[j], View.GONE);
                }
                v.setTextViewText(R.id.w_pmain, "✈ 일정에 담기");
                v.setOnClickPendingIntent(R.id.w_pmain, Store.openApp(c, "trip:here", 460));
                v.setViewVisibility(R.id.w_pep, View.VISIBLE);
                v.setOnClickPendingIntent(R.id.w_pep, Store.openApp(c, "trip:ep", 461));
            } else {
                Store.widgetBg(c, v, R.drawable.w_bg);
                v.setTextViewText(R.id.w_ptitle, "여행 기록");
                JSONObject last = d.optJSONObject("last");
                v.setTextViewText(R.id.w_psub, last != null ? "지난 여행 · " + last.optString("title") + " (" + last.optInt("m") + "월)" : "아직 여행 기록이 없습니다");
                v.setViewVisibility(R.id.w_psub2, View.VISIBLE);
                v.setTextViewText(R.id.w_psub2, d.has("trips") ? "여행 " + d.optInt("trips") + "번 · 저장 장소 " + d.optInt("places") + "곳" : "앱을 한 번 열면 정보가 나옵니다");
                v.setViewVisibility(R.id.w_pchips, View.GONE);
                v.setTextViewText(R.id.w_pmain, "✈ 직접 여행 시작");
                v.setOnClickPendingIntent(R.id.w_pmain, Store.openApp(c, "tripstartlocal", 462));
                v.setViewVisibility(R.id.w_pep, View.GONE);
            }
            v.setOnClickPendingIntent(R.id.w_ptop, Store.openApp(c, "open:trip", 463));

            // 오른쪽: 지금 여기
            String name = sp.getString("hName", "");
            v.setTextViewText(R.id.w_hname, name.isEmpty() ? "↻를 눌러 찾기" : name);
            v.setTextViewText(R.id.w_hsub, sp.getString("hSub", ""));
            Intent ri = new Intent(c, PlaceWidget.class).setAction(A_HERE);
            v.setOnClickPendingIntent(R.id.w_href, PendingIntent.getBroadcast(c, 464, ri, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            // 저장: 찾은 상호가 있으면 이름·주소·좌표를 채운 장소 추가 창, 없으면 지금 위치로 장소 추가
            String act = "add";
            if (sp.getFloat("hLat", 0) != 0 && System.currentTimeMillis() - sp.getLong("hAt", 0) < 3 * 3600_000L) {
                JSONObject a = new JSONObject();
                a.put("n", sp.getString("hIsPlace", "").isEmpty() ? "" : name);
                a.put("a", sp.getString("hAddr", ""));
                a.put("k", sp.getString("hCat", ""));
                a.put("lat", sp.getFloat("hLat", 0));
                a.put("lng", sp.getFloat("hLng", 0));
                act = "addplace:" + a;
            }
            v.setOnClickPendingIntent(R.id.w_hsave, Store.openApp(c, act, 465));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
