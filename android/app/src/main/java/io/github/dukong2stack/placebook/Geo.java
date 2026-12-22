package io.github.dukong2stack.placebook;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import com.google.android.gms.location.ActivityRecognition;
import com.google.android.gms.location.ActivityTransition;
import com.google.android.gms.location.ActivityTransitionRequest;
import com.google.android.gms.location.DetectedActivity;
import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingClient;
import com.google.android.gms.location.GeofencingRequest;
import com.google.android.gms.location.LocationServices;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

/** 한국 공항 지오펜스와 활동 인식(차량 이동) 등록 */
final class Geo {

    static final String A_GEOFENCE = "pb.GEOFENCE";
    static final String A_ACTIVITY = "pb.ACTIVITY";

    private Geo() {}

    private static int mutable() {
        return Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
    }

    static PendingIntent geoPi(Context c) {
        Intent i = new Intent(c, GeoReceiver.class).setAction(A_GEOFENCE);
        return PendingIntent.getBroadcast(c, 201, i, PendingIntent.FLAG_UPDATE_CURRENT | mutable());
    }

    static PendingIntent actPi(Context c) {
        Intent i = new Intent(c, GeoReceiver.class).setAction(A_ACTIVITY);
        return PendingIntent.getBroadcast(c, 202, i, PendingIntent.FLAG_UPDATE_CURRENT | mutable());
    }

    static boolean canGeofence(Context c) {
        boolean fine = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean bg = Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
        return fine && bg;
    }

    /** 저장된 공항 목록으로 지오펜스를 다시 검. 묻기가 꺼졌거나 권한이 없으면 지움. */
    static boolean register(Context c) {
        GeofencingClient gc = LocationServices.getGeofencingClient(c);
        SharedPreferences sp = Store.p(c);
        try {
            gc.removeGeofences(geoPi(c));
        } catch (Exception ignored) {}
        if (!sp.getBoolean("tripAsk", true) || !canGeofence(c)) {
            sp.edit().putBoolean("geoOK", false).putString("geoErr", !sp.getBoolean("tripAsk", true) ? "묻기 꺼짐" : "위치 '항상 허용' 필요").apply();
            return false;
        }
        List<Geofence> list = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("airports", "[]"));
            for (int i = 0; i < a.length() && i < 90; i++) {
                JSONArray x = a.getJSONArray(i);
                float r = (float) Math.max(800, Math.min(5000, x.getDouble(3)));
                list.add(new Geofence.Builder()
                    .setRequestId(x.getString(0))
                    .setCircularRegion(x.getDouble(1), x.getDouble(2), r)
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_DWELL)
                    .setLoiteringDelay(15 * 60_000)          // 공항은 보통 2시간 넘게 머묾 → 지나가는 차·공항철도는 거름
                    .setNotificationResponsiveness(10 * 60_000)   // 늦어도 공항 안에서 알게 됨, 배터리 절약
                    .build());
            }
        } catch (Exception e) {
            return false;
        }
        if (list.isEmpty()) return false;
        GeofencingRequest req = new GeofencingRequest.Builder()
            .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_DWELL)
            .addGeofences(list)
            .build();
        final Context app = c.getApplicationContext();
        final int n = list.size();
        try {
            gc.addGeofences(req, geoPi(c))
                .addOnSuccessListener(v -> {
                    Store.p(app).edit().putBoolean("geoOK", true).putString("geoErr", "").putLong("geoAt", System.currentTimeMillis()).apply();
                })
                .addOnFailureListener(e -> {
                    Store.p(app).edit().putBoolean("geoOK", false).putString("geoErr", String.valueOf(e.getMessage())).apply();
                    Diag.log(app, "공항 지오펜스 등록 실패: " + e.getMessage() + " (Google 위치 정확도가 꺼져 있으면 실패할 수 있음)");
                });
            return true;
        } catch (SecurityException e) {
            Diag.log(app, "공항 지오펜스 등록 실패: 권한 없음");
            return false;
        }
    }

    /** 여행 중에만: 차를 타고 있는지(IN_VEHICLE) 알림 받기 */
    static void activity(Context c, boolean on) {
        try {
            if (!on) {
                ActivityRecognition.getClient(c).removeActivityTransitionUpdates(actPi(c));
                Store.p(c).edit().putBoolean("veh", false).apply();
                return;
            }
            if (!TrackService.hasActivity(c)) return;
            List<ActivityTransition> t = new ArrayList<>();
            t.add(new ActivityTransition.Builder()
                .setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                .build());
            t.add(new ActivityTransition.Builder()
                .setActivityType(DetectedActivity.IN_VEHICLE)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT)
                .build());
            ActivityRecognition.getClient(c).requestActivityTransitionUpdates(new ActivityTransitionRequest(t), actPi(c));
        } catch (SecurityException ignored) {
        } catch (Exception ignored) {}
    }
}
