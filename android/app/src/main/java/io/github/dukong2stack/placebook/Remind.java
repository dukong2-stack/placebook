package io.github.dukong2stack.placebook;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import org.json.JSONArray;
import org.json.JSONObject;

/** 여행 준비 알림: 웹앱이 정한 시각(출발 7일·1일 전, 여행 중 밤 9시 등)에 한 번씩 알림 */
public class Remind {

    static final int BASE = 7400, MAX = 8;

    static PendingIntent pi(Context c, int id, JSONObject o) {
        Intent i = new Intent(c, Fire.class);
        if (o != null) {
            i.putExtra("title", o.optString("title", "마이트립로그"));
            i.putExtra("text", o.optString("text", ""));
            i.putExtra("act", o.optString("act", "open:trip"));
            i.putExtra("nid", id);
        }
        return PendingIntent.getBroadcast(c, BASE + id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 이전 예약은 모두 지우고 새 목록으로 다시 예약 (정확한 시각은 필요 없어 배터리 절약형) */
    static void set(Context c, String json) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            for (int k = 1; k <= MAX; k++) am.cancel(pi(c, k, null));
            JSONArray a = new JSONArray(json == null ? "[]" : json);
            long now = System.currentTimeMillis();
            for (int k = 0; k < a.length(); k++) {
                JSONObject o = a.getJSONObject(k);
                int id = o.optInt("id", k + 1);
                long at = o.optLong("at", 0);
                if (id < 1 || id > MAX || at <= now) continue;
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id, o));
            }
        } catch (Exception ignored) {}
    }

    public static class Fire extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            if (i == null) return;
            Store.channels(c);
            String text = i.getStringExtra("text");
            int nid = i.getIntExtra("nid", 1);
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, Store.CH_PLAN)
                .setSmallIcon(R.drawable.ic_stat_pb)
                .setColor(0xFF1E63B8)
                .setContentTitle(i.getStringExtra("title"))
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(Store.openApp(c, i.getStringExtra("act"), BASE + 20 + nid));
            try {
                NotificationManagerCompat.from(c).notify(40 + nid, b.build());
            } catch (SecurityException ignored) {}
        }
    }
}
