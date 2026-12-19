package io.github.dukong2stack.placebook;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import androidx.core.content.ContextCompat;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 위젯 '지금 여기': 지금 위치에서 가장 가까운 상호를 찾음.
 * 국내 + 카카오 REST 키 → 카카오 카테고리 검색(무료). 그 밖에 구글 키 → 구글 주변 검색(요금, 하루 30번까지).
 * 키가 없거나 못 찾으면 주소만(폰 기능, 무료).
 * 자동(30분마다·앱 열 때)은 지난번보다 100m 넘게 옮겼고 30분이 지났을 때만. ↻는 바로.
 */
class Here {
    private static final String[] KK = { "FD6", "CE7", "AT4", "AD5", "CT1" };
    private static volatile boolean busy;

    static void refresh(Context c, boolean manual) {
        refresh(c, manual, null);
    }

    static void refresh(Context ctx, boolean manual, BroadcastReceiver.PendingResult pr) {
        final Context c = ctx.getApplicationContext();
        if (busy || ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            if (manual && !busy) done(c, pr, "위치 권한 필요", "앱에서 위치를 허용하세요", null);
            else finish(pr);
            return;
        }
        if (!manual && System.currentTimeMillis() - Store.p(c).getLong("hAt", 0) < 30 * 60_000L) { finish(pr); return; }
        busy = true;
        try {
            FusedLocationProviderClient f = LocationServices.getFusedLocationProviderClient(c);
            if (manual) {
                f.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                    .addOnSuccessListener(l -> work(c, l, true, pr))
                    .addOnFailureListener(e -> work(c, null, true, pr));
            } else {
                f.getLastLocation()
                    .addOnSuccessListener(l -> work(c, l, false, pr))
                    .addOnFailureListener(e -> work(c, null, false, pr));
            }
        } catch (Exception e) {
            busy = false;
            done(c, pr, "위치를 읽지 못함", "↻로 다시 찾기", null);
        }
    }

    private static void work(Context c, Location l, boolean manual, BroadcastReceiver.PendingResult pr) {
        new Thread(() -> {
            try {
                if (l == null) {
                    if (manual) done(c, pr, "위치를 읽지 못함", "위치 ‘항상 허용’이 필요해요", null);
                    else finish(pr);
                    return;
                }
                SharedPreferences sp = Store.p(c);
                float[] dd = new float[1];
                Location.distanceBetween(sp.getFloat("hFromLat", 0), sp.getFloat("hFromLng", 0), l.getLatitude(), l.getLongitude(), dd);
                if (!manual && dd[0] < 100 && sp.getLong("hAt", 0) > 0) { finish(pr); return; }
                JSONObject d = new JSONObject();
                try { d = new JSONObject(sp.getString("wData", "{}")); } catch (Exception ignored) {}
                String kr = d.optString("kr", ""), g = d.optString("g", "");
                boolean kor = Diag.inKorea(l.getLatitude(), l.getLongitude());
                String[] hit = null;
                if (kor && !kr.isEmpty()) hit = kakao(l, kr);
                if (hit == null && !g.isEmpty() && googleOk(sp)) hit = google(c, l, g);
                SharedPreferences.Editor ed = sp.edit();
                ed.putFloat("hFromLat", (float) l.getLatitude()).putFloat("hFromLng", (float) l.getLongitude());
                if (hit != null) {
                    ed.putString("hIsPlace", "1").putString("hCat", hit[1]).putString("hAddr", hit[3]).putString("hKind", kindOf(hit))
                        .putFloat("hLat", Float.parseFloat(hit[4])).putFloat("hLng", Float.parseFloat(hit[5]));
                    ed.apply();
                    done(c, pr, hit[0], hit[1], hit[2]);
                } else {
                    String addr = address(c, l);
                    ed.putString("hIsPlace", "").putString("hCat", "").putString("hKind", "").putString("hAddr", addr)
                        .putFloat("hLat", (float) l.getLatitude()).putFloat("hLng", (float) l.getLongitude());
                    ed.apply();
                    done(c, pr, addr.isEmpty() ? "주변 상호 없음" : shortAddr(addr), kr.isEmpty() && g.isEmpty() ? "주소 기준 · 키 없음" : "주변 상호를 못 찾음", "");
                }
            } catch (Exception e) {
                done(c, pr, "찾지 못함", "↻로 다시 찾기", null);
            } finally {
                busy = false;
            }
        }).start();
    }

    private static void done(Context c, BroadcastReceiver.PendingResult pr, String name, String sub, String dist) {
        Store.p(c).edit().putString("hName", name).putString("hSub", sub).putString("hDist", dist == null ? "" : dist)
            .putLong("hAt", System.currentTimeMillis()).apply();
        PlaceWidget.update(c);
        AddWidget.update(c);
        finish(pr);
    }

    private static void finish(BroadcastReceiver.PendingResult pr) {
        if (pr != null) try { pr.finish(); } catch (Exception ignored) {}
    }

    /** 구글은 하루 30번까지 */
    private static boolean googleOk(SharedPreferences sp) {
        String day = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date());
        int n = day.equals(sp.getString("hgDay", "")) ? sp.getInt("hgN", 0) : 0;
        if (n >= 30) return false;
        sp.edit().putString("hgDay", day).putInt("hgN", n + 1).apply();
        return true;
    }

    /** 앱 기본 분류(food·cafe·sight·etc)로 짐작: 카카오는 분류 코드, 구글은 종류 이름으로 */
    static String kindOf(String[] hit) {
        if (hit.length > 6) {
            switch (hit[6]) {
                case "FD6": return "food";
                case "CE7": return "cafe";
                case "AT4": case "CT1": return "sight";
                default: return "etc";
            }
        }
        String t = hit[1] == null ? "" : hit[1].toLowerCase();
        if (t.matches(".*(카페|커피|베이커리|빵|디저트|cafe|coffee|bakery).*")) return "cafe";
        if (t.matches(".*(식당|음식|레스토랑|요리|맛집|바|펍|주점|restaurant|food|bar|pub|grill|diner).*")) return "food";
        if (t.matches(".*(관광|명소|박물관|미술관|공원|궁|사찰|성당|전망|museum|gallery|park|landmark|attraction).*")) return "sight";
        return "etc";
    }

    /** 결과: {이름, 종류, 거리, 주소, 위도, 경도[, 카카오 분류 코드]} */
    private static String[] kakao(Location l, String key) {
        String[] best = null;
        int bestD = 1 << 30;
        for (String cg : KK) {
            try {
                String u = "https://dapi.kakao.com/v2/local/search/category.json?category_group_code=" + cg
                    + "&x=" + l.getLongitude() + "&y=" + l.getLatitude() + "&radius=80&sort=distance&size=3";
                JSONObject j = new JSONObject(http(u, "GET", null, new String[] { "Authorization", "KakaoAK " + key }));
                JSONArray a = j.optJSONArray("documents");
                if (a == null || a.length() == 0) continue;
                JSONObject o = a.getJSONObject(0);
                int dist = Integer.parseInt(o.optString("distance", "9999"));
                if (dist < bestD) {
                    bestD = dist;
                    String cat = o.optString("category_name", "");
                    int k = cat.lastIndexOf('>');
                    String addr = o.optString("road_address_name", "");
                    if (addr.isEmpty()) addr = o.optString("address_name", "");
                    best = new String[] { o.optString("place_name"), (k >= 0 ? cat.substring(k + 1) : cat).trim(), dist + "m", addr, o.optString("y"), o.optString("x"), cg };
                }
            } catch (Exception ignored) {}
        }
        return best;
    }

    private static String[] google(Context c, Location l, String key) {
        try {
            JSONObject body = new JSONObject();
            body.put("maxResultCount", 5);
            body.put("rankPreference", "DISTANCE");
            body.put("languageCode", "ko");
            JSONObject center = new JSONObject().put("latitude", l.getLatitude()).put("longitude", l.getLongitude());
            body.put("locationRestriction", new JSONObject().put("circle", new JSONObject().put("center", center).put("radius", 80.0)));
            String r = http("https://places.googleapis.com/v1/places:searchNearby", "POST", body.toString(), new String[] {
                "X-Goog-Api-Key", key,
                "X-Goog-FieldMask", "places.displayName,places.primaryTypeDisplayName,places.location,places.shortFormattedAddress,places.formattedAddress",
                "Referer", "https://dukong2-stack.github.io/placebook/",
                "Content-Type", "application/json" });
            JSONArray a = new JSONObject(r).optJSONArray("places");
            if (a == null || a.length() == 0) return null;
            JSONObject o = a.getJSONObject(0);
            JSONObject loc = o.optJSONObject("location");
            double la = loc != null ? loc.optDouble("latitude") : l.getLatitude(), lo = loc != null ? loc.optDouble("longitude") : l.getLongitude();
            float[] dd = new float[1];
            Location.distanceBetween(l.getLatitude(), l.getLongitude(), la, lo, dd);
            JSONObject dn = o.optJSONObject("displayName"), pt = o.optJSONObject("primaryTypeDisplayName");
            String addr = o.optString("formattedAddress", o.optString("shortFormattedAddress", ""));
            return new String[] { dn != null ? dn.optString("text") : "", pt != null ? pt.optString("text") : "", Math.round(dd[0]) + "m", addr, String.valueOf(la), String.valueOf(lo) };
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static String address(Context c, Location l) {
        try {
            if (!Geocoder.isPresent()) return "";
            List<Address> a = new Geocoder(c, Locale.KOREA).getFromLocation(l.getLatitude(), l.getLongitude(), 1);
            if (a == null || a.isEmpty()) return "";
            String s = a.get(0).getAddressLine(0);
            return s == null ? "" : s.replace("대한민국 ", "");
        } catch (Exception e) {
            return "";
        }
    }

    private static String shortAddr(String a) {
        String[] p = a.split(" ");
        return p.length > 2 ? p[p.length - 2] + " " + p[p.length - 1] : a;
    }

    private static String http(String u, String method, String body, String[] headers) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(8000);
        h.setReadTimeout(8000);
        h.setRequestMethod(method);
        for (int i = 0; i + 1 < headers.length; i += 2) h.setRequestProperty(headers[i], headers[i + 1]);
        if (body != null) {
            h.setDoOutput(true);
            try (OutputStream os = h.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = h.getResponseCode();
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
        if (code >= 400) throw new Exception("HTTP " + code);
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
