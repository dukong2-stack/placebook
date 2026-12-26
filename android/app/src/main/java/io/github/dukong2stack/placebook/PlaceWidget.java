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

    /** 여기 저장: 가장 가까운 곳 하나를 보여 주고 [저장] 한 번 (다른 곳은 그 창에서 고름) */
    static PendingIntent quickIntent(Context c, int req) {
        Intent i = new Intent(c, PickActivity.class).putExtra("mode", "place").putExtra("quick", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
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
                new int[] {}, new int[] { R.id.w_psub, R.id.w_isub, R.id.w_ssub, R.id.w_b1t, R.id.w_b2t, R.id.w_b3t, R.id.w_b4t });
            v.setViewVisibility(R.id.w_idle, on ? View.GONE : View.VISIBLE);
            v.setViewVisibility(R.id.w_on, on ? View.VISIBLE : View.GONE);
            if (on) {
                long st = sp.getLong("tripOnAt", System.currentTimeMillis());
                boolean asking = System.currentTimeMillis() - sp.getLong("endAskAt", 0) < 6000;
                boolean rt = sp.getBoolean("routeOn", false);
                String title = "여행 중", sub;
                if (trip != null) {
                    title = trip.optString("title", "여행");
                    sub = "오늘 " + trip.optInt("n", 0) + "곳 · 모두 " + trip.optInt("tot", trip.optInt("n", 0)) + "곳";
                } else {
                    sub = "Day " + ((System.currentTimeMillis() - st) / 86400_000L + 1);
                }
                if (rt) sub = "● 동선 기록 중 · " + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).format(new java.util.Date(sp.getLong("routeAt", System.currentTimeMillis()))) + "~";
                if (asking) sub = "■ 한 번 더 누르면 여행을 마쳐요";
                int dy = trip != null ? trip.optInt("day", 1) : (int) ((System.currentTimeMillis() - st) / 86400_000L + 1);
                v.setTextViewText(R.id.w_pday, "Day " + dy);
                v.setTextViewText(R.id.w_ptitle, title);
                v.setTextViewText(R.id.w_psub, sub);
                if (rt || asking) v.setTextColor(R.id.w_psub, c.getResources().getColor(R.color.w2_stop, null));
                // ① 중지 (두 번 눌러 마침)
                v.setInt(R.id.w_b1c, "setBackgroundResource", R.drawable.w2_red);   // B안: 중지는 늘 빨간 원
                v.setImageViewResource(R.id.w_b1i, R.drawable.ic_w2_stop_wh);
                v.setTextViewText(R.id.w_b1t, asking ? "한 번 더" : "중지");
                v.setOnClickPendingIntent(R.id.w_b1, asking ? Store.tripPI(c, false, false, 467) : bc(c, A_END_ASK, 468));
                // ② 동선: 기록 중이면 빨간 원 + ■ '동선 끄기'
                v.setInt(R.id.w_b2c, "setBackgroundResource", rt ? R.drawable.w2_red : R.drawable.w_circle);
                v.setImageViewResource(R.id.w_b2i, rt ? R.drawable.ic_w2_stop_wh : R.drawable.ic_w2_route);
                v.setTextViewText(R.id.w_b2t, rt ? "동선 끄기" : "동선");
                if (rt) v.setTextColor(R.id.w_b2t, c.getResources().getColor(R.color.w2_stop, null));
                v.setOnClickPendingIntent(R.id.w_b2, Store.routePI(c, !rt, rt ? 469 : 470));
                // ③ 머문 곳 (이번 여행 기록에) · ④ 내 장소 (바로 저장 확인 창)
                v.setOnClickPendingIntent(R.id.w_b3, pickIntent(c, "stop", 461));
                v.setOnClickPendingIntent(R.id.w_b4, quickIntent(c, 465));
                v.setOnClickPendingIntent(R.id.w_pleft, Store.openApp(c, "open:trip", 463));
                // 위젯 폭에 맞춰 버튼 사이를 정함 (안드로이드 12+)
                int mw = 0;
                try { mw = m.getAppWidgetOptions(ids[0]).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH); } catch (Exception ignored) {}
                if (android.os.Build.VERSION.SDK_INT >= 31 && mw > 0) {
                    float gap = Math.max(12f, Math.min(40f, (mw - 30 - 110 - 4 * 46) / 3f));   // 여행 이름 칸 110dp를 남기고 나머지를 버튼 사이로 (최대 40dp)
                    for (int id : new int[] { R.id.w_b2, R.id.w_b3, R.id.w_b4 })
                        v.setViewLayoutMargin(id, RemoteViews.MARGIN_START, gap, android.util.TypedValue.COMPLEX_UNIT_DIP);
                }
            } else {
                JSONObject last = d.optJSONObject("last");
                v.setTextViewText(R.id.w_isub, "누르면 바로 기록");
                v.setOnClickPendingIntent(R.id.w_istart, Store.tripPI(c, true, true, 462));
                v.setOnClickPendingIntent(R.id.w_isave, quickIntent(c, 466));
            }
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
