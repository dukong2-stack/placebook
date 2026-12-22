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
 *  - 여행 중이 아닐 때, 집에서 30km 넘게 떨어진 곳이면서 집의 생활권(수도권=서울·경기·인천, 부울경=부산·울산·경남,
 *    그 밖은 집이 있는 시·도) 밖이고 도심(동)이 아닌 곳(읍·면)에 두 번 연속(약 1시간 이상) 있으면 여행 기록을 시작할지 물음.
 *  - 새벽(1~5시)에 집에서 30km 넘게 떨어져 있었으면(집이 아닌 곳에서 잠) 아침에 지역과 상관없이 물음.
 *  - 묻기는 12시간에 한 번까지. 출퇴근·출장으로 자꾸 묻지 않게 하려는 것.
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

    /** 확정된 집 모두 (첫 집 + 주말부부·본가 같은 추가 집, 최대 3곳) */
    static List<double[]> homes(Context c) {
        List<double[]> L = new ArrayList<>();
        double[] h = get(c);
        if (h == null) return L;
        L.add(h);
        L.addAll(pts(Store.p(c).getString("homes2", "")));
        return L;
    }

    static List<double[]> pts(String str) {
        List<double[]> L = new ArrayList<>();
        for (String p : str.split(";")) {
            String[] a = p.split(",");
            if (a.length >= 2) try { L.add(new double[] { Double.parseDouble(a[0]), Double.parseDouble(a[1]), a.length > 2 ? Double.parseDouble(a[2]) : 0 }); } catch (Exception ignored) {}
        }
        return L;
    }

    /** 가장 가까운 집까지 거리 (집이 없으면 -1) */
    static float nearest(Context c, double lat, double lng) {
        float best = -1;
        for (double[] h : homes(c)) { float d = dist(h[0], h[1], lat, lng); if (best < 0 || d < best) best = d; }
        return best;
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
        if (s.getBoolean("tripOn", false)) { s.edit().putInt("awayN", 0).apply(); return; }
        if (h >= 1 && h <= 5 && l.getAccuracy() < 300) learn(c, lat, lng, now);
        double[] hm = get(c);
        if (hm == null || !Diag.inKorea(lat, lng)) return;
        float d = nearest(c, lat, lng);                         // 집이 여러 곳이면 가장 가까운 집 기준
        String today = StepLog.day(now);
        // 집이 아닌 곳에서 잠: 새벽에 멀리 있었으면 표시해 두고, 아침(6시~)에 물음
        if (h >= 1 && h <= 5 && d > AWAY_M) s.edit().putString("nightAway", today).apply();
        if (h >= 6 && today.equals(s.getString("nightAway", "")) && !today.equals(s.getString("nightAsked", ""))
                && s.getBoolean("tripAskLocal", true) && now - s.getLong("askLocalAt", 0) >= 12 * 3600_000L) {
            s.edit().putString("nightAsked", today).putLong("askLocalAt", now).apply();
            Diag.log(c, "집이 아닌 곳에서 잠 → 국내 여행 시작 물음");
            GeoReceiver.askTrip(c, "🧳 어젯밤 집이 아닌 곳에서 주무셨네요",
                "여행 중이신가요? 여행 기록을 시작하면 머문 숙소·관광지·식당을 자동으로 모으고, 집 근처로 돌아오면 마칠지 물어봅니다.",
                "여행 시작", "tripstartlocal", "아니요");
            return;
        }
        String[] ar = d > AWAY_M ? area(c, lat, lng) : null;     // [시·도, 시·군, 주소 전체]
        boolean far = ar != null && !ar[0].isEmpty() && !homeGroups(c).contains(group(ar[0])) && rural(ar[2]);
        int n = far ? s.getInt("awayN", 0) + 1 : 0;
        s.edit().putInt("awayN", n).apply();
        if (n < 2 || !s.getBoolean("tripAskLocal", true) || now - s.getLong("askLocalAt", 0) < 12 * 3600_000L) return;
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
        if (s.getBoolean("tripAbroad", false) || !s.getBoolean("tripAskLocal", true)) return;
        float d = nearest(c, lat, lng);
        if (d < 0 || d > BACK_M) return;
        if (t - s.getLong("tripOnAt", t) < 3 * 3600_000L) return;          // 막 시작한 여행은 묻지 않음
        if (t - s.getLong("askEndLocalAt", 0) < 6 * 3600_000L) return;
        s.edit().putLong("askEndLocalAt", t).apply();
        Diag.log(c, "국내 여행 중 집 근처로 돌아옴 → 여행 마치기 물음");
        GeoReceiver.askTrip(c, "🏠 집 근처로 돌아오셨네요", "여행 기록을 마칠까요? 마치면 기록 탭 ‘여행 기록’에서 날짜별로 다시 볼 수 있습니다.",
            "여행 마치기", "tripend", "아직 여행 중");
    }

    static void learn(Context c, double lat, double lng, long now) {
        SharedPreferences s = Store.p(c);
        if (s.getBoolean("homeLock", false)) return;                                   // 집을 확정함
        if (s.getBoolean("tripOn", false) || s.getBoolean("tripSvc", false)) return;   // 여행 중인 밤(공항 새벽 포함)은 빼고
        try {                                                                           // 공항 근처 새벽은 빼고
            org.json.JSONArray ap = new org.json.JSONArray(s.getString("airports", "[]"));
            for (int i = 0; i < ap.length(); i++) {
                org.json.JSONArray x = ap.getJSONArray(i);
                if (dist(x.getDouble(1), x.getDouble(2), lat, lng) < Math.max(2000, x.getDouble(3))) return;
            }
        } catch (Exception ignored) {}
        // 한 밤에 한 번만 셈 (같은 밤 여러 위치가 '3밤'으로 세지던 것)
        String nk = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date(now - 6 * 3600_000L));
        if (nk.equals(s.getString("nightKey", ""))) return;
        s.edit().putString("nightKey", nk).apply();
        if (s.contains("homeNoLat") && dist(s.getFloat("homeNoLat", 0), s.getFloat("homeNoLng", 0), lat, lng) < 1500) return;   // 집이 아니라고 한 곳
        for (double[] q : pts(s.getString("homeNos", ""))) if (dist(q[0], q[1], lat, lng) < 1500) return;
        boolean ok = s.getBoolean("homeOK", false);
        if (ok && nearest(c, lat, lng) < 1500) return;                    // 이미 아는 집에서 잔 밤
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
        if (!ok) { if (best != null && bn >= 2) e.putFloat("homeLat", (float) best[0]).putFloat("homeLng", (float) best[1]); }
        // 집이 정해진 뒤에도 다른 곳에서 3밤 넘게 자면(주말부부·본가) 두 번째 집 후보로 (여행 중인 밤은 빼고)
        else if (best != null && bn >= 3 && homes(c).size() < 3) e.putFloat("home2CandLat", (float) best[0]).putFloat("home2CandLng", (float) best[1]);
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

    /** 시·도 짧은 이름 (서울특별시→서울, 전북특별자치도→전북 …) */
    static String sido(String n) {
        if (n == null) return "";
        String[][] m = { {"서울","서울"},{"부산","부산"},{"대구","대구"},{"인천","인천"},{"광주","광주"},{"대전","대전"},{"울산","울산"},{"세종","세종"},
            {"경기","경기"},{"강원","강원"},{"충청북","충북"},{"충북","충북"},{"충청남","충남"},{"충남","충남"},{"전라북","전북"},{"전북","전북"},
            {"전라남","전남"},{"전남","전남"},{"경상북","경북"},{"경북","경북"},{"경상남","경남"},{"경남","경남"},{"제주","제주"} };
        for (String[] x : m) if (n.startsWith(x[0])) return x[1];
        return n;
    }

    /** 생활권: 수도권(서울·경기·인천), 부울경(부산·울산·경남), 그 밖은 시·도 그대로 */
    static String group(String n) {
        String k = sido(n);
        if (k.equals("서울") || k.equals("경기") || k.equals("인천")) return "수도권";
        if (k.equals("부산") || k.equals("울산") || k.equals("경남")) return "부울경";
        return k;
    }

    /** 집들의 생활권 모음 (한 번 알아내면 저장) */
    static java.util.Set<String> homeGroups(Context c) {
        SharedPreferences s = Store.p(c);
        java.util.Set<String> G = new java.util.HashSet<>();
        String g = s.getString("homeGroups", "");
        if (!g.isEmpty()) { G.addAll(java.util.Arrays.asList(g.split(","))); return G; }
        for (double[] h : homes(c)) {
            String[] a = area(c, h[0], h[1]);
            if (a == null || a[0].isEmpty()) return G;          // 못 읽으면 저장하지 않고 다음에 다시
            G.add(group(a[0]));
        }
        if (!G.isEmpty()) s.edit().putString("homeGroups", android.text.TextUtils.join(",", G)).apply();
        return G;
    }

    /** 집의 생활권 (한 번 알아내면 저장) */
    static String homeGroup(Context c, double[] hm) {
        SharedPreferences s = Store.p(c);
        String g = s.getString("homeGroup", "");
        if (!g.isEmpty()) return g;
        String[] a = area(c, hm[0], hm[1]);
        if (a == null || a[0].isEmpty()) return "?";
        g = group(a[0]);
        s.edit().putString("homeGroup", g).apply();
        return g;
    }

    /** 도심(동)이 아닌 곳: 주소에 읍·면이 있음 */
    static boolean rural(String line) {
        return line != null && java.util.regex.Pattern.compile("\\S+[읍면](\\s|$)").matcher(line).find();
    }
}
