package io.github.dukong2stack.placebook;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import com.google.android.gms.location.LocationServices;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * 국내 여행 자동 기록을 위한 '집' 위치와 시작·종료 묻기.
 *  - 약 1시간마다(StepLog 알람) 폰이 이미 알고 있는 마지막 위치만 읽음 (GPS를 새로 켜지 않아 배터리 거의 안 씀).
 *  - 새벽 1~5시 위치를 모아, 서로 1.5km 안에 가장 많이 모인 곳을 '집 후보'로 둠. 사용자가 앱에서 확인해야 집으로 확정됨.
 *  - 여행 중이 아닐 때, 집에서 30km 넘게 떨어진 곳이면서 서울·경기가 아니고 도심(동)이 아닌 곳(읍·면)에
 *    두 번 연속(약 1시간 이상) 있으면 여행 기록을 시작할지 물음 (12시간에 한 번까지). 출퇴근·출장으로 묻지 않게 하려는 것.
 *  - 국내 여행 중 집 3km 안으로 돌아오면 마칠지 물음 (TrackService가 부름).
 */
public class Home {
    static final double AWAY_M = 30000, BACK_M = 3000;

    /** 확정된 집 (사용자가 확인한 것만) */
    static double[] get(Context c) {
        SharedPreferences s = Store.p(c);
        if (!s.contains("homeLat") || !s.getBoolean("homeOK", false)) return null;
        return new double[] { s.getFloat("homeLat", 0), s.getFloat("homeLng", 0) };
    }

    static float dist(double a1, double o1, double a2, double o2) {
        float[] d = new float[1];
        Location.distanceBetween(a1, o1, a2, o2, d);
        return d[0];
    }

    /** 1시간마다: 마지막 위치를 읽어 집 학습 + 여행 시작 묻기 */
    static void check(Context c, Runnable done) {
        try {
            LocationServices.getFusedLocationProviderClient(c).getLastLocation()
                .addOnSuccessListener(l -> { try { if (l != null) onLoc(c, l); } catch (Exception ignored) {} if (done != null) done.run(); })
                .addOnFailureListener(e -> { if (done != null) done.run(); });
        } catch (Exception e) {
            if (done != null) done.run();
        }
    }

    static void onLoc(Context c, Location l) {
        long now = System.currentTimeMillis();
        if (now - l.getTime() > 2 * 3600_000L) return;          // 너무 오래된 위치는 안 씀
        SharedPreferences s = Store.p(c);
        double lat = l.getLatitude(), lng = l.getLongitude();
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (h >= 1 && h <= 5 && l.getAccuracy() < 300) learn(c, lat, lng, now);
        if (s.getBoolean("tripOn", false)) { s.edit().putInt("awayN", 0).apply(); return; }
        double[] hm = get(c);
        if (hm == null || !Diag.inKorea(lat, lng)) return;
        float d = dist(hm[0], hm[1], lat, lng);
        String[] ar = d > AWAY_M ? area(c, lat, lng) : null;     // [시·도, 시·군, 주소 전체]
        boolean far = ar != null && !ar[0].isEmpty() && !ar[0].startsWith("서울") && !ar[0].startsWith("경기") && rural(ar[2]);
        int n = far ? s.getInt("awayN", 0) + 1 : 0;
        s.edit().putInt("awayN", n).apply();
        if (n < 2 || !s.getBoolean("tripAsk", true) || now - s.getLong("askLocalAt", 0) < 12 * 3600_000L) return;
        s.edit().putLong("askLocalAt", now).apply();
        String where = ar[1].isEmpty() ? ar[0] : ar[1];
        Diag.log(c, "집에서 " + Math.round(d / 1000) + "km 떨어진 곳에 1시간 넘게 머묾 → 국내 여행 시작 물음");
        GeoReceiver.askTrip(c, "🧭 " + (where.isEmpty() ? "집에서 먼 곳" : where) + "에 계시네요",
            "집에서 " + Math.round(d / 1000) + "km 떨어진 곳이에요. 여행 기록을 시작할까요? 시작하면 머문 숙소·관광지·식당을 자동으로 모으고, 집 근처로 돌아오면 마칠지 물어봅니다.",
            "여행 시작", "tripstartlocal", "아니요");
    }

    /** 국내 여행 중 위치: 집 근처로 돌아왔으면 마칠지 묻기 */
    static void onTripPoint(Context c, double lat, double lng, long t) {
        SharedPreferences s = Store.p(c);
        if (s.getBoolean("tripAbroad", false) || !s.getBoolean("tripAsk", true)) return;
        double[] hm = get(c);
        if (hm == null || dist(hm[0], hm[1], lat, lng) > BACK_M) return;
        if (t - s.getLong("tripOnAt", t) < 3 * 3600_000L) return;          // 막 시작한 여행은 묻지 않음
        if (t - s.getLong("askEndLocalAt", 0) < 6 * 3600_000L) return;
        s.edit().putLong("askEndLocalAt", t).apply();
        Diag.log(c, "국내 여행 중 집 근처로 돌아옴 → 여행 마치기 물음");
        GeoReceiver.askTrip(c, "🏠 집 근처로 돌아오셨네요", "여행 기록을 마칠까요? 마치면 기록 탭 ‘여행 기록’에서 날짜별로 다시 볼 수 있습니다.",
            "여행 마치기", "tripend", "아직 여행 중");
    }

    static void learn(Context c, double lat, double lng, long now) {
        SharedPreferences s = Store.p(c);
        if (s.getBoolean("homeOK", false)) return;                       // 이미 확정됨
        if (s.contains("homeNoLat") && dist(s.getFloat("homeNoLat", 0), s.getFloat("homeNoLng", 0), lat, lng) < 1500) return;   // 집이 아니라고 한 곳
        List<double[]> pts = new ArrayList<>();
        for (String p : s.getString("nightPts", "").split(";")) {
            String[] a = p.split(",");
            if (a.length == 3) try { pts.add(new double[] { Double.parseDouble(a[0]), Double.parseDouble(a[1]), Double.parseDouble(a[2]) }); } catch (Exception ignored) {}
        }
        pts.add(new double[] { lat, lng, now });
        while (pts.size() > 20) pts.remove(0);
        StringBuilder sb = new StringBuilder();
        for (double[] p : pts) sb.append(String.format(Locale.US, "%.5f,%.5f,%.0f;", p[0], p[1], p[2]));
        double[] best = null; int bn = 0;
        for (double[] p : pts) {
            int n = 0;
            for (double[] q : pts) if (dist(p[0], p[1], q[0], q[1]) < 1500) n++;
            if (n > bn) { bn = n; best = p; }
        }
        SharedPreferences.Editor e = s.edit().putString("nightPts", sb.toString());
        if (best != null && bn >= 2) e.putFloat("homeLat", (float) best[0]).putFloat("homeLng", (float) best[1]);
        e.apply();
    }

    /** [시·도, 시·군, 주소 한 줄] (못 읽으면 null) */
    static String[] area(Context c, double lat, double lng) {
        try {
            List<Address> a = new Geocoder(c, Locale.KOREA).getFromLocation(lat, lng, 1);
            if (a != null && !a.isEmpty()) {
                Address x = a.get(0);
                String sd = x.getAdminArea() == null ? "" : x.getAdminArea();
                String sg = x.getLocality() != null ? x.getLocality() : x.getSubAdminArea() != null ? x.getSubAdminArea() : "";
                String line = x.getAddressLine(0) == null ? "" : x.getAddressLine(0);
                return new String[] { sd, sg, line };
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** 도심(동)이 아닌 곳: 주소에 읍·면이 있음 */
    static boolean rural(String line) {
        return line != null && java.util.regex.Pattern.compile("\\S+[읍면](\\s|$)").matcher(line).find();
    }
}
