package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;
import java.util.Locale;

/**
 * 기록 위젯(가로 4×1, 세로 1×2~3) + 1×1 걷기 시작 위젯.
 * 평소에는 트레킹·걷기·조깅·자전거 버튼. 기록 중에는 같은 위젯이 기록 상태(종류·시간·거리·걸음)와 일시정지·종료로 바뀐다.
 * 앱을 열지 않고 서비스로 바로 시작·일시정지·종료 (종료한 기록은 앱을 열 때 저장됨).
 */
public class RecWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        update(c);
    }

    static PendingIntent svc(Context c, String action, String type, int req) {
        Intent i = new Intent(c, TrackService.class).setAction(action);
        if (type != null) i.putExtra("type", type);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(c, req, i, fl) : PendingIntent.getService(c, req, i, fl);
    }

    /** 가로·세로 기록 위젯과 1×1 걷기 위젯을 모두 지금 상태로 갱신 */
    static void update(Context c) {
        update(c, RecWidget.class, R.layout.widget_rec, false);
        update(c, RecWidgetV.class, R.layout.widget_rec_v, true);
        WalkWidget.update(c);
    }

    static int typeIcon(String t) {
        if ("run".equals(t)) return R.drawable.ic_w_run_or;
        if ("trek".equals(t)) return R.drawable.ic_w_trek_or;
        if ("bike".equals(t)) return R.drawable.ic_w_bike_or;
        return R.drawable.ic_w_walk_or;
    }

    private static void update(Context c, Class<?> cls, int layout, boolean vertical) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, cls));
            if (ids == null || ids.length == 0) return;
            SharedPreferences sp = Store.p(c);
            boolean rec = sp.getBoolean("recOn", false), run = sp.getBoolean("recRunning", false);
            RemoteViews v = new RemoteViews(c.getPackageName(), layout);
            v.setViewVisibility(R.id.w_idle, rec ? View.GONE : View.VISIBLE);
            v.setViewVisibility(R.id.w_rec, rec ? View.VISIBLE : View.GONE);
            Store.widgetBg(c, v, rec ? R.drawable.w_bg_rec : R.drawable.w_bg,
                new int[] { R.id.w_trek_bg, R.id.w_walk_bg, R.id.w_run_bg, R.id.w_bike_bg, R.id.w_pause_bg },
                new int[] { R.id.w_rstate, R.id.w_rtime, R.id.w_rsteps });
            boolean fine = TrackService.hasFine(c);
            if (rec) {
                String type = sp.getString("recType", "walk");
                long now = System.currentTimeMillis();
                long el = sp.getLong("recAcc", 0) + (run ? now - sp.getLong("recSeg", now) : 0);
                int steps = sp.getInt("recSteps", 0);
                String name = Store.typeName(type);
                v.setImageViewResource(R.id.w_ricon, typeIcon(type));
                if (vertical) v.setTextViewText(R.id.w_pauselab, run ? "멈춤" : "계속");
                else v.setTextViewText(R.id.w_rstate, run ? "● " + name + " 기록 중 · " : "❚❚ " + name + " 일시정지 · ");
                v.setChronometer(R.id.w_rtime, SystemClock.elapsedRealtime() - el, null, run);
                v.setTextViewText(R.id.w_rdist, String.format(Locale.US, "%.2f km", sp.getFloat("recDist", 0) / 1000.0));
                v.setTextViewText(R.id.w_rsteps, steps > 0 && !"bike".equals(type) ? String.format(Locale.US, "%,d걸음", steps) : "");
                v.setImageViewResource(R.id.w_pauseic, run ? R.drawable.ic_w_pause : R.drawable.ic_w_play);
                v.setOnClickPendingIntent(R.id.w_pause, svc(c, run ? TrackService.A_REC_PAUSE : TrackService.A_REC_RESUME, null, run ? 415 : 416));
                v.setOnClickPendingIntent(R.id.w_stop, svc(c, TrackService.A_W_STOP, null, 414));
                v.setOnClickPendingIntent(R.id.w_rbox, Store.openApp(c, "open:rec", 404));
            } else {
                String[] types = { "trek", "walk", "run", "bike" };
                int[] vid = { R.id.w_trek, R.id.w_walk, R.id.w_run, R.id.w_bike };
                for (int i = 0; i < 4; i++) {
                    // 위치 권한이 아직 없으면 앱을 열어 권한부터
                    v.setOnClickPendingIntent(vid[i], fine ? svc(c, TrackService.A_W_START, types[i], 420 + i) : Store.openApp(c, "rec:" + types[i], 430 + i));
                }
            }
            m.updateAppWidget(ids, v);
        } catch (Exception ignored) {}
    }
}
