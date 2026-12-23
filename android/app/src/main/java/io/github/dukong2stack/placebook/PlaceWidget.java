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
    static final String A_END_ASK = "pb.W_END_ASK";   // 여행 마치기: 한 번 누르면 확인 상태, 6초 안에 한 번 더 누르면 마침
    static final String A_ADD_HERE = "pb.W_ADD_HERE"; // 일정에 담기: 지금 여기 상호를 여행 일정에 (앱을 열 때 정리)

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
        if (i != null && A_END_ASK.equals(i.getAction())) {
            PendingResult pr = goAsync();
            Store.p(c).edit().putLong("endAskAt", System.currentTimeMillis()).apply();
            update(c);
            new Thread(() -> {
                try { Thread.sleep(6500); } catch (InterruptedException ignored) {}
                update(c);
                pr.finish();
            }).start();
            return;
        }
        if (i != null && A_ADD_HERE.equals(i.getAction())) {
            // 머문 곳 담기: 앱을 열어 지금 위치 주변 후보 목록에서 고르게 함
            try { pickIntent(c, "stop", 470).send(); } catch (Exception ignored) {}
            return;
        }
        super.onReceive(c, i);
    }

    static PendingIntent bc(Context c, String action, int req) {
        return PendingIntent.getBroadcast(c, req, new Intent(c, PlaceWidget.class).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** ↻ 버튼 (4×1·1×1 함께 씀) */
    static PendingIntent refreshIntent(Context c, int req) {
        return bc(c, A_HERE, req);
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

    /** ＋ 버튼: 지금 위치 주변 후보 목록 창에서 골라 저장 (앱을 열지 않음) */
    static PendingIntent confirmIntent(Context c, int req) {
        // 내 장소 추가: 앱을 열지 않고 지금 위치 주변 후보 목록 창
        return pickIntent(c, "place", req);
    }

    /** 후보 목록 창(PickActivity): mode = stop(머문 곳 담기) / place(내 장소 추가) */
    static PendingIntent pickIntent(Context c, String mode, int req) {
        Intent i = new Intent(c, PickActivity.class).putExtra("mode", mode)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static String hereName(SharedPreferences sp) {
        String n = sp.getString("hName", "");
        return n.isEmpty() ? "↻를 눌러 찾기" : n;
    }

    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, android.os.Bundle o) {
        update(c);   // 크기를 바꾸면 버튼 글자 길이를 다시 맞춤
    }

    static void update(Context c) {
        TripWidget.update(c);   // 여행 시작 위젯(1×1·4×1)도 같은 때 갱신
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, PlaceWidget.class));
            if (ids == null || ids.length == 0) return;
            SharedPreferences sp = Store.p(c);
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_place);

            JSONObject d = new JSONObject();
            try { d = new JSONObject(sp.getString("wData", "{}")); } catch (Exception ignored) {}
            // 여행 중인지는 폰(서비스)이 기준: 위젯·알림으로 앱 없이 시작·마칠 수 있어서
            boolean on = sp.getBoolean("tripOn", false);
            JSONObject trip = on ? d.optJSONObject("trip") : null;
            Store.widgetBg(c, v, on ? R.drawable.w_bg_trip : R.drawable.w_bg,
                new int[] {}, new int[] { R.id.w_psub, R.id.w_psub2, R.id.w_hcap });
            if (on) {
                long st = sp.getLong("tripOnAt", System.currentTimeMillis());
                boolean asking = System.currentTimeMillis() - sp.getLong("endAskAt", 0) < 6000;
                v.setInt(R.id.w_pmain, "setBackgroundResource", R.drawable.w_circle_red);
                v.setImageViewResource(R.id.w_pmainic, R.drawable.ic_w_stop);
                v.setOnClickPendingIntent(R.id.w_pmain, asking ? Store.tripPI(c, false, false, 467) : bc(c, A_END_ASK, 468));
                if (trip != null) {
                    v.setTextViewText(R.id.w_ptitle, trip.optString("title", "여행"));
                    v.setTextViewText(R.id.w_pday, "Day " + trip.optInt("day", 1));
                    StringBuilder sb = new StringBuilder("오늘 " + trip.optInt("n", 0) + "곳");
                    JSONArray ch = trip.optJSONArray("chips");
                    if (ch != null) for (int j = 0; j < Math.min(2, ch.length()); j++) sb.append(" · ").append(ch.optString(ch.length() - 1 - j));
                    v.setTextViewText(R.id.w_psub, sb.toString());
                } else {
                    v.setTextViewText(R.id.w_ptitle, "여행 중");
                    long day = (System.currentTimeMillis() - st) / 86400_000L + 1;
                    v.setTextViewText(R.id.w_pday, "Day " + day);
                    v.setTextViewText(R.id.w_psub, new java.text.SimpleDateFormat("M.d HH:mm 시작", java.util.Locale.KOREA).format(new java.util.Date(st)));
                }
                v.setViewVisibility(R.id.w_pday, View.VISIBLE);
                v.setTextViewText(R.id.w_psub2, asking ? "■ 한 번 더 누르면 여행을 마칩니다" : "■ 두 번 눌러 여행 마치기");
                v.setViewVisibility(R.id.w_pstack, View.VISIBLE);
                v.setOnClickPendingIntent(R.id.w_padd, pickIntent(c, "stop", 461));
                // 🛤 동선 기록 켜기·끄기 (켜면 지난번에 고른 보통·정밀로)
                boolean rt = sp.getBoolean("routeOn", false);
                int mw = 0;
                try { mw = m.getAppWidgetOptions(ids[0]).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH); } catch (Exception ignored) {}
                boolean narrow = mw > 0 && mw < 300;   // 4칸 이하로 줄이면 버튼 글자를 짧게
                v.setInt(R.id.w_proute, "setBackgroundResource", rt ? R.drawable.w_pill_red : R.drawable.w_pill_blue);
                v.setTextViewText(R.id.w_proute, rt ? "■ 동선 끄기" : (narrow ? "🛤 동선" : "🛤 동선 기록"));
                v.setTextViewText(R.id.w_padd, narrow ? "📍 머문 곳" : "📍 머문 곳 기록");
                v.setOnClickPendingIntent(R.id.w_proute, Store.routePI(c, !rt, rt ? 469 : 470));
                if (rt && !asking) v.setTextViewText(R.id.w_psub2, "🛤 " + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(new java.util.Date(sp.getLong("routeAt", System.currentTimeMillis()))) + "부터 동선 기록 중");
            } else {
                v.setInt(R.id.w_pmain, "setBackgroundResource", R.drawable.w_circle_blue);
                v.setImageViewResource(R.id.w_pmainic, R.drawable.ic_w_plane_wh);
                v.setOnClickPendingIntent(R.id.w_pmain, Store.tripPI(c, true, true, 462));
                v.setTextViewText(R.id.w_ptitle, "여행 시작");
                v.setViewVisibility(R.id.w_pday, View.GONE);
                JSONObject last = d.optJSONObject("last");
                v.setTextViewText(R.id.w_psub, last != null ? "지난 여행 · " + last.optString("title") + " (" + last.optInt("m") + "월)" : "아직 여행 기록 없음");
                v.setTextViewText(R.id.w_psub2, "✈ 누르면 바로 기록 시작");
                v.setViewVisibility(R.id.w_pstack, View.GONE);
            }
            v.setOnClickPendingIntent(R.id.w_pleft, Store.openApp(c, "open:trip", 463));

            // 오른쪽: 지금 여기
            String dist = sp.getString("hDist", ""), sub = sp.getString("hSub", "");
            v.setTextViewText(R.id.w_hcap, !dist.isEmpty() ? "지금 여기 · " + dist : sub.isEmpty() ? "지금 여기" : sub);
            v.setTextViewText(R.id.w_hname, hereName(sp));
            v.setOnClickPendingIntent(R.id.w_href, refreshIntent(c, 464));
            v.setOnClickPendingIntent(R.id.w_hbox, pickIntent(c, "place", 466));
            v.setOnClickPendingIntent(R.id.w_hsave, confirmIntent(c, 465));
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
