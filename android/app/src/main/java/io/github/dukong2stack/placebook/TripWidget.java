package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;
import org.json.JSONObject;

/**
 * 여행 시작 위젯 두 가지 (A안 1×1 버튼, D안 4×1 출발 티켓).
 *  - 평소: ✈·'여행 시작하기'를 누르면 앱을 열지 않고 바로 여행 시작(Store.tripPI, 국내도 수집). 4×1 주황 버튼은 내 장소 저장.
 *  - 여행 중: Day·여행 이름·담긴 곳. ■는 한 번 누르면 확인 상태, 6초 안에 한 번 더 누르면 마침(PlaceWidget.A_END_ASK 공유).
 *  - 4×1 여행 중 '＋ 내 장소': 지금 있는 곳 상호를 채운 장소 추가 창(PlaceWidget.saveIntent). 여행 기간에 저장한 장소는 여행에도 담김.
 *  - 여행 정보는 웹앱이 widgetData로 넘긴 wData.trip, 여행 중인지는 폰의 tripOn이 기준.
 */
public class TripWidget {

    /** 1×1 */
    public static class One extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { update(c); }
    }

    /** 4×1 */
    public static class Ticket extends AppWidgetProvider {
        @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { update(c); }
    }

    static void update(Context c) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] one = m.getAppWidgetIds(new ComponentName(c, One.class));
            int[] four = m.getAppWidgetIds(new ComponentName(c, Ticket.class));
            if ((one == null || one.length == 0) && (four == null || four.length == 0)) return;
            SharedPreferences sp = Store.p(c);
            JSONObject d = new JSONObject();
            try { d = new JSONObject(sp.getString("wData", "{}")); } catch (Exception ignored) {}
            boolean on = sp.getBoolean("tripOn", false);
            JSONObject trip = on ? d.optJSONObject("trip") : null;
            long st = sp.getLong("tripOnAt", System.currentTimeMillis());
            boolean asking = on && System.currentTimeMillis() - sp.getLong("endAskAt", 0) < 6000;
            int day = trip != null ? trip.optInt("day", 1) : (int) ((System.currentTimeMillis() - st) / 86400_000L + 1);
            String title = trip != null ? trip.optString("title", "여행") : "여행 중";
            int tot = trip != null ? trip.optInt("tot", trip.optInt("n", 0)) : 0;
            android.app.PendingIntent stop = asking ? Store.tripPI(c, false, false, 481) : PlaceWidget.bc(c, PlaceWidget.A_END_ASK, 482);
            android.app.PendingIntent start = Store.tripPI(c, true, true, 483);
            android.app.PendingIntent open = Store.openApp(c, "open:trip", 484);

            if (one != null && one.length > 0) {
                RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_trip1);
                Store.widgetBg(c, v, on ? R.drawable.w_bg_trip : R.drawable.w_bg, null, new int[] { R.id.t1_sub });
                v.setViewVisibility(R.id.t1_idle, on ? View.GONE : View.VISIBLE);
                v.setViewVisibility(R.id.t1_on, on ? View.VISIBLE : View.GONE);
                if (on) {
                    v.setTextViewText(R.id.t1_day, asking ? "한 번 더" : "Day " + day);
                    v.setTextViewText(R.id.t1_sub, asking ? "■ 누르면 마침" : shortT(title) + (tot > 0 ? " · " + tot + "곳" : ""));
                    v.setOnClickPendingIntent(R.id.t1_info, open);
                    v.setOnClickPendingIntent(R.id.t1_stop, stop);
                } else {
                    v.setOnClickPendingIntent(R.id.t1_idle, start);
                }
                m.updateAppWidget(one, v);
            }

            if (four != null && four.length > 0) {
                RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_trip4);
                Store.widgetBg(c, v, on ? R.drawable.w_bg_trip : R.drawable.w_bg, null, new int[] { R.id.t4_cap, R.id.t4_sub });
                if (on) {
                    int stp = 0;
                    try { stp = StepLog.sp(c).getInt("d" + StepLog.day(System.currentTimeMillis()), 0); } catch (Exception ignored) {}
                    if (stp > 0 && !asking) {   // B안: 오늘 걸음을 큰 숫자로
                        v.setTextViewText(R.id.t4_cap, "Day " + day + " · " + title);
                        v.setTextViewText(R.id.t4_title, String.format(java.util.Locale.US, "%,d걸음", stp));
                        v.setTextViewTextSize(R.id.t4_title, android.util.TypedValue.COMPLEX_UNIT_SP, 22f);
                    } else {
                        v.setTextViewText(R.id.t4_cap, "✈ 여행 중 · Day " + day);
                        v.setTextViewText(R.id.t4_title, title);
                        v.setTextViewTextSize(R.id.t4_title, android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f);
                    }
                    String sub = asking ? "■ 한 번 더 누르면 여행을 마칩니다"
                        : (tot > 0 ? "담긴 곳 " + tot : "") + (trip != null ? (tot > 0 ? " · " : "") + "오늘 " + trip.optInt("n", 0) + "곳" : "");
                    v.setTextViewText(R.id.t4_sub, sub.isEmpty() ? "■ 두 번 눌러 여행 마치기" : sub);
                    v.setViewVisibility(R.id.t4_btnic, View.VISIBLE);
                    // 여행 중 장소를 내 장소로 저장하면 여행 기간 안이라 그 여행에도 자동으로 담김 → 버튼 하나로 둘 다
                    v.setTextViewText(R.id.t4_btntx, "내 장소");
                    v.setOnClickPendingIntent(R.id.t4_btn, PlaceWidget.confirmIntent(c, 485));
                    v.setViewVisibility(R.id.t4_stop, View.VISIBLE);
                    v.setOnClickPendingIntent(R.id.t4_stop, stop);
                    v.setOnClickPendingIntent(R.id.t4_info, open);
                    v.setOnClickPendingIntent(R.id.t4_icon, open);
                } else {
                    JSONObject last = d.optJSONObject("last");
                    // 평소: ✈와 '여행 시작하기'를 누르면 여행 시작, 주황 버튼은 내 장소 저장(확인 창)
                    v.setTextViewTextSize(R.id.t4_title, android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f);
                    v.setTextViewText(R.id.t4_cap, "MyTripLog · ✈ 누르면 출발");
                    v.setTextViewText(R.id.t4_title, "여행 시작하기");
                    v.setTextViewText(R.id.t4_sub, last != null ? "지난 여행 · " + last.optString("title") : "공항에선 알아서 시작돼요");
                    v.setViewVisibility(R.id.t4_btnic, View.VISIBLE);
                    v.setTextViewText(R.id.t4_btntx, "내 장소");
                    v.setOnClickPendingIntent(R.id.t4_btn, PlaceWidget.confirmIntent(c, 487));
                    v.setOnClickPendingIntent(R.id.t4_icon, start);
                    v.setViewVisibility(R.id.t4_stop, View.GONE);
                    v.setOnClickPendingIntent(R.id.t4_info, start);
                }
                m.updateAppWidget(four, v);
            }
        } catch (Exception ignored) {}
    }

    /** 1×1 칸에 맞게 여행 이름 줄이기 ('뉴욕 여행' → '뉴욕') */
    static String shortT(String t) {
        String s = t.replace(" 여행", "").trim();
        return s.length() > 5 ? s.substring(0, 5) : s;
    }
}
