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
        Diag.install(c);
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
                StepLog.schedule(c);
                onBoot(c);
                Store.allWidgets(c);   // 새 버전 설치 직후 위젯 버튼을 새 동작으로
                break;
            default:
                break;
        }
    }

    private void onGeofence(Context c, Intent intent) {
        GeofencingEvent ev = GeofencingEvent.fromIntent(intent);
        if (ev == null || ev.hasError()) {
            Diag.log(c, "지오펜스 오류: " + (ev == null ? "없음" : ev.getErrorCode()));
            return;
        }
        int tr = ev.getGeofenceTransition();
        if (tr != Geofence.GEOFENCE_TRANSITION_DWELL && tr != Geofence.GEOFENCE_TRANSITION_ENTER) return;
        List<Geofence> gs = ev.getTriggeringGeofences();
        String name = gs != null && !gs.isEmpty() ? gs.get(0).getRequestId() : "공항";
        SharedPreferences sp = Store.p(c);
        boolean on = sp.getBoolean("tripOn", false), abroad = sp.getBoolean("tripAbroad", false);
        long now = System.currentTimeMillis();
        boolean auto = sp.getBoolean("tripAuto", true) && TrackService.hasFine(c);
        // 공항에서 자동으로 시작했는데 하루가 넘도록 해외에 안 간 여행(국내선·배웅 등)은 조용히 정리하고 새로 판단
        if (on && !abroad && sp.getBoolean("tripAutoOn", false) && now - sp.getLong("tripOnAt", now) > 24 * 3600_000L) {
            Store.tripQ(c, "end", now);
            sp.edit().putBoolean("tripOn", false).putBoolean("tripAbroad", false).putBoolean("tripAutoOn", false).commit();
            Diag.log(c, "공항 자동 시작 후 하루 넘게 국내 → 그 여행 정리");
            on = false;
        }
        String why = !sp.getBoolean("tripAsk", true) ? "묻기 꺼짐" : now - sp.getLong("askAt", 0) < 6 * 3600_000L ? "6시간 안에 이미 물음" : on && !abroad ? "출국 전(여행 이미 시작)" : "";
        Diag.log(c, "공항 도착 감지: " + name + (tr == Geofence.GEOFENCE_TRANSITION_DWELL ? " (15분 머묾)" : "") + " · 여행 " + (on ? (abroad ? "중(해외 다녀옴)" : "중") : "아님") + (why.isEmpty() ? " → 알림 보냄" : " → 안 물음: " + why));
        if (!why.isEmpty()) return;
        // 한국에서 여행을 마친 지 3시간이 안 됐으면 (입국 심사·짐 찾기로 공항에 2~3시간 머묾) 새 여행을 시작하지 않음
        if (!on && now - sp.getLong("tripEndAt", 0) < 3 * 3600_000L) {
            android.location.Location tl0 = ev.getTriggeringLocation();
            if (tl0 == null || Diag.inKorea(tl0.getLatitude(), tl0.getLongitude())) { Diag.log(c, "여행을 마친 지 3시간 안 → 공항 자동 시작 안 함"); return; }
        }
        sp.edit().putLong("askAt", now).apply();
        if (!on && auto) {
            android.location.Location tl = ev.getTriggeringLocation();
            if (tl != null) sp.edit().putFloat("tripAirLat", (float) tl.getLatitude()).putFloat("tripAirLng", (float) tl.getLongitude()).putBoolean("tripSeeAsked", false).apply();
            autoStart(c, name);
            return;
        }
        if (on && abroad && TrackService.hasFine(c)) { autoEnd(c, name); return; }   // 해외 다녀와 한국 공항 도착 → 묻지 않고 마침
        ask(c, name, on);
    }

    /** 해외여행: 묻지 않고 바로 시작 (설정 '해외여행 시작 방식 = 바로 기록') */
    static void autoStart(Context c, String name) {
        Intent i = new Intent(c, TrackService.class).setAction(TrackService.A_TRIP_START)
            .putExtra("w", true).putExtra("auto", true).putExtra("name", name)
            .putExtra("at", System.currentTimeMillis() - 15 * 60_000L);   // 15분 머문 뒤 알게 되므로 공항에 들어온 때로
        try {
            androidx.core.content.ContextCompat.startForegroundService(c, i);
            Diag.log(c, "공항 도착 → 여행 기록 바로 시작");
        } catch (Exception e) {
            Diag.log(c, "바로 시작 실패 → 묻기 알림: " + e.getClass().getSimpleName());
            ask(c, name, false);
        }
    }

    /** 귀국: 묻지 않고 마침 */
    static void autoEnd(Context c, String name) {
        Intent i = new Intent(c, TrackService.class).setAction(TrackService.A_TRIP_STOP)
            .putExtra("w", true).putExtra("auto", true).putExtra("name", name);
        try {
            androidx.core.content.ContextCompat.startForegroundService(c, i);
            Diag.log(c, "귀국 공항 도착 → 여행 기록 바로 마침");
        } catch (Exception e) {
            Diag.log(c, "바로 마치기 실패 → 묻기 알림: " + e.getClass().getSimpleName());
            ask(c, name, true);
        }
    }

    /** 마쳤다는 알림 */
    static void endNotice(Context c, String name) {
        if (!Store.ntf(c, "trip")) return;   // 알림만 끔 (여행은 그대로 마침)
        Store.channels(c);
        String text = "여행 기록을 마쳤어요. 눌러서 여행 리포트를 보고 공유해 보세요.";
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, Store.CH_TRIP)
            .setSmallIcon(R.drawable.ic_stat_pb)
            .setColor(0xFF1E63B8)
            .setContentTitle("🇰🇷 " + (name == null ? "한국" : name) + " 도착")
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(Store.openApp(c, "open:rep", 310));
        try {
            NotificationManagerCompat.from(c).notify(Store.N_ASK, b.build());
        } catch (SecurityException ignored) {}
    }

    /** 바로 시작했다는 조용한 알림 + 취소 버튼 */
    static void autoNotice(Context c, String name) {
        if (!Store.ntf(c, "trip")) return;   // 알림만 끔 (여행은 그대로 시작, 위젯에 보임)
        Store.channels(c);
        String text = "여행 기록을 바로 시작했어요. 여행이 아니면 '취소'를 누르세요.";
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, Store.CH_TRIP)
            .setSmallIcon(R.drawable.ic_stat_pb)
            .setColor(0xFF1E63B8)
            .setContentTitle("✈️ " + (name == null ? "공항" : name))
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(Store.openApp(c, "open:trip", 309))
            .addAction(0, "취소", Store.tripPI(c, false, false, 308));
        try {
            NotificationManagerCompat.from(c).notify(Store.N_ASK, b.build());
        } catch (SecurityException ignored) {}
    }

    /** 국내 여행 시작·종료 묻기 알림 (집 위치 기준) */
    static void askTrip(Context c, String title, String text, String yes, String act, String noLabel) {
        Intent no = new Intent(c, GeoReceiver.class).setAction(A_DISMISS).putExtra("id", Store.N_ASK).putExtra("later", true);
        android.app.PendingIntent noPi = android.app.PendingIntent.getBroadcast(c, 305, no,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        Store.channels(c);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, Store.CH_ASK)
            .setSmallIcon(R.drawable.ic_stat_pb)
            .setColor(0xFF1E63B8)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)   // 묻기 알림은 소리·진동으로 (폰이 무음이면 무음)
            .setAutoCancel(true)
            .setContentIntent(Store.tripPI(c, !"tripend".equals(act), "tripstartlocal".equals(act), 306))
            .addAction(0, yes, Store.tripPI(c, !"tripend".equals(act), "tripstartlocal".equals(act), 307))
            .addAction(0, noLabel, noPi);
        try {
            NotificationManagerCompat.from(c).notify(Store.N_ASK, b.build());
        } catch (SecurityException ignored) {}
    }

    /** 공항 알림 보내기 (설정 → 진단 정보의 '공항 알림 시험'도 이것을 씀) */
    static void ask(Context c, String name, boolean on) {
        String title, text, yes, act;
        if (!on) {
            title = "✈️ " + name + "에 계시네요";
            text = "여행 기록을 시작할까요? 시작하면 머문 숙소·관광지·식당을 자동으로 모읍니다.";
            yes = "여행 시작";
            act = "tripstart";
        } else {
            title = "🇰🇷 " + name + " 도착";
            text = "한국에 돌아오셨네요. 여행 기록을 마칠까요?";
            yes = "여행 마치기";
            act = "tripend";
        }
        Intent no = new Intent(c, GeoReceiver.class).setAction(A_DISMISS).putExtra("id", Store.N_ASK).putExtra("later", true);
        android.app.PendingIntent noPi = android.app.PendingIntent.getBroadcast(c, 301, no,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        Store.channels(c);
        NotificationCompat.Builder b = new NotificationCompat.Builder(c, Store.CH_ASK)
            .setSmallIcon(R.drawable.ic_stat_pb)
            .setColor(0xFF1E63B8)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)   // 묻기 알림은 소리·진동으로 (폰이 무음이면 무음)
            .setAutoCancel(true)
            .setContentIntent(Store.tripPI(c, !on, false, 302))
            .addAction(0, yes, Store.tripPI(c, !on, false, 303))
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
        Diag.log(c, "폰 재시작/앱 업데이트 → 공항 알림·기록 다시 설정");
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
                .setContentTitle(rec ? "기록이 멈춰 있어요" : "여행 기록이 멈춰 있어요")
                .setContentText("폰이 다시 켜졌어요. 눌러서 앱을 열면 이어서 기록해요.")
                .setAutoCancel(true)
                .setContentIntent(Store.openApp(c, "open:rec", 304));
            try {
                NotificationManagerCompat.from(c).notify(Store.N_RESTART, b.build());
            } catch (SecurityException ignored) {}
        }
    }
}
