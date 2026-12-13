package io.github.dukong2stack.placebook;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionEvent;
import com.google.android.gms.location.ActivityTransitionResult;
import com.google.android.gms.location.DetectedActivity;
import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingEvent;
import java.util.List;

/** 공항 도착(지오펜스), 차량 이동(활동 인식), 폰 재시작, 알림의 '아니요' 버튼 처리 */
public class GeoReceiver extends BroadcastReceiver {

    static final String A_DISMISS = "pb.DISMISS";

    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (a == null) return;
        switch (a) {
            case Geo.A_GEOFENCE:
                onGeofence(c, intent);
                break;
            case Geo.A_ACTIVITY:
                onActivity(c, intent);
                break;
            case A_DISMISS:
                NotificationManagerCompat.from(c).cancel(intent.getIntExtra("id", Store.N_ASK));
                if (intent.getBooleanExtra("later", false)) Store.p(c).edit().putLong("askAt", System.currentTimeMillis()).apply();
                break;
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_MY_PACKAGE_REPLACED:
                onBoot(c);
                break;
            default:
                break;
        }
    }

    private void onGeofence(Context c, Intent intent) {
        GeofencingEvent ev = GeofencingEvent.fromIntent(intent);
        if (ev == null || ev.hasError()) return;
        int tr = ev.getGeofenceTransition();
        if (tr != Geofence.GEOFENCE_TRANSITION_DWELL && tr != Geofence.GEOFENCE_TRANSITION_ENTER) return;
        List<Geofence> gs = ev.getTriggeringGeofences();
        String name = gs != null && !gs.isEmpty() ? gs.get(0).getRequestId() : "공항";
        SharedPreferences sp = Store.p(c);
        if (!sp.getBoolean("tripAsk", true)) return;
        long now = System.currentTimeMillis();
        if (now - sp.getLong("askAt", 0) < 6 * 3600_000L) return;   // 6시간 안에 다시 묻지 않음
        boolean on = sp.getBoolean("tripOn", false), abroad = sp.getBoolean("tripAbroad", false);
        String title, text, yes, act;
        if (!on) {
            title = "✈️ " + name + "에 계시네요";
            text = "여행 기록을 시작할까요? 시작하면 머문 숙소·관광지·식당을 자동으로 모읍니다.";
            yes = "여행 시작";
            act = "tripstart";
        } else if (abroad) {
            title = "🇰🇷 " + name + " 도착";
            text = "한국에 돌아오셨네요. 여행 기록을 마칠까요?";
            yes = "여행 마치기";
            act = "tripend";
        } else {
            return;   // 출국 전 공항에 있는 중 (여행은 이미 시작됨)
        }
        sp.edit().putLong("askAt", now).apply();
        Intent no = new Intent(c, GeoReceiver.class).setAction(A_DISMISS).putExtra("id", Store.N_ASK).putExtra("later", true);
        android.app.PendingIntent noPi = android.app.PendingIntent.getBroadcast(c, 301, no,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        Store.channels(c);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, Store.CH_ASK)
            .setSmallIcon(R.drawable.ic_stat_pb)
            .setColor(0xFF1F4D3A)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(Store.openApp(c, act, 302))
            .addAction(0, yes, Store.openApp(c, act, 303))
            .addAction(0, on ? "아직 여행 중" : "아니요", noPi);
        try {
            NotificationManagerCompat.from(c).notify(Store.N_ASK, b.build());
        } catch (SecurityException ignored) {}
    }

    private void onActivity(Context c, Intent intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return;
        ActivityTransitionResult r = ActivityTransitionResult.extractResult(intent);
        if (r == null) return;
        Boolean veh = null;
        for (ActivityTransitionEvent e : r.getTransitionEvents()) {
            if (e.getActivityType() != DetectedActivity.IN_VEHICLE) continue;
            veh = e.getTransitionType() == ActivityTransition.ACTIVITY_TRANSITION_ENTER;
        }
        if (veh != null) Store.p(c).edit().putBoolean("veh", veh).putLong("vehAt", System.currentTimeMillis()).apply();
    }

    private void onBoot(Context c) {
        Store.channels(c);
        Geo.register(c);
        SharedPreferences sp = Store.p(c);
        boolean rec = sp.getBoolean("recOn", false), trip = sp.getBoolean("tripSvc", false);
        if (trip) Geo.activity(c, true);
        if (!rec && !trip) return;
        boolean started = false;
        if (TrackService.hasFine(c) && Geo.canGeofence(c)) {
            try {
                TrackService.send(c, TrackService.A_SYNC, null, false);
                started = true;
            } catch (Exception ignored) {}
        }
        if (!started) {
            NotificationCompat.Builder b = new NotificationCompat.Builder(c, rec ? Store.CH_REC : Store.CH_TRIP)
                .setSmallIcon(R.drawable.ic_stat_pb)
                .setContentTitle(rec ? "기록이 멈춰 있습니다" : "여행 기록이 멈춰 있습니다")
                .setContentText("폰이 다시 켜졌습니다. 눌러서 앱을 열면 이어서 기록합니다.")
                .setAutoCancel(true)
                .setContentIntent(Store.openApp(c, "open:rec", 304));
            try {
                NotificationManagerCompat.from(c).notify(Store.N_RESTART, b.build());
            } catch (SecurityException ignored) {}
        }
    }
}
