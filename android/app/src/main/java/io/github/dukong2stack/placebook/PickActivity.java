package io.github.dukong2stack.placebook;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 위젯 '머문 곳 담기'(mode=stop)·'내 장소 추가'(mode=place): 앱을 열지 않고
 * 누른 순간의 위치로 주변을 찾아 후보 목록을 작은 창으로 보여 줌. 고르면 바로 저장.
 *  - stop: tripQ 에 {a:pick} → 앱을 열 때(또는 열려 있으면 바로) 여행 일정에 담김
 *  - place: placeQ 에 넣음 → 내 장소 목록에 들어감
 *  - [더 넓게] 300m 로 다시 찾기, [직접 입력] 앱의 화면으로
 */
public class PickActivity extends Activity {

    static final class Cand { String name, kind, gid, addr; double lat, lng; int d; }

    private final Handler h = new Handler(Looper.getMainLooper());
    private AlertDialog dlg;
    private String mode;
    private boolean quick;
    private double lat, lng;
    private boolean got;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mode = getIntent() != null && "place".equals(getIntent().getStringExtra("mode")) ? "place" : "stop";
        quick = "place".equals(mode) && getIntent().getBooleanExtra("quick", false);
        SharedPreferences sp = Store.p(this);
        if ("stop".equals(mode) && !sp.getBoolean("tripOn", false)) {
            Toast.makeText(this, "여행 기록 중이 아닙니다", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "위치 권한이 필요합니다. 앱에서 위치를 허용하세요", Toast.LENGTH_LONG).show();
            direct();
            return;
        }
        showWait("지금 위치를 확인하는 중…");
        try {
            LocationServices.getFusedLocationProviderClient(this)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                .addOnSuccessListener(l -> { if (l != null) onLoc(l); else last(); })
                .addOnFailureListener(e -> last());
        } catch (SecurityException e) { last(); }
        h.postDelayed(() -> { if (!got) last(); }, 12_000);
    }

    @SuppressWarnings("MissingPermission")
    private void last() {
        if (got || isFinishing()) return;
        try {
            LocationServices.getFusedLocationProviderClient(this).getLastLocation()
                .addOnSuccessListener(l -> { if (l != null) onLoc(l); else fail(); })
                .addOnFailureListener(e -> fail());
        } catch (SecurityException e) { fail(); }
    }

    private void fail() {
        if (got || isFinishing()) return;
        got = true;
        Toast.makeText(this, "위치를 읽지 못했습니다", Toast.LENGTH_SHORT).show();
        direct();
    }

    private void onLoc(Location l) {
        if (got || isFinishing()) return;
        got = true;
        lat = l.getLatitude();
        lng = l.getLongitude();
        search(150);
    }

    private void search(int r) {
        showWait("주변 장소를 찾는 중…");
        new Thread(() -> {
            List<Cand> L = find(r);
            h.post(() -> { if (isFinishing()) return; if (quick && !L.isEmpty()) showQuick(L, r); else showList(L, r); });
        }).start();
    }

    // ---------- 찾기: 국내는 카카오, 그 밖은 구글 (키는 앱이 위젯 데이터로 넘겨 둔 것) ----------
    private List<Cand> find(int r) {
        List<Cand> out = new ArrayList<>();
        SharedPreferences sp = Store.p(this);
        JSONObject d = new JSONObject();
        try { d = new JSONObject(sp.getString("wData", "{}")); } catch (Exception ignored) {}
        String kr = d.optString("kr", ""), g = d.optString("g", "");
        boolean kor = Diag.inKorea(lat, lng);
        if (kor && !kr.isEmpty()) kakao(kr, r, out);
        if (out.isEmpty() && !g.isEmpty()) google(g, r, out);
        // 겹친 이름 빼기
        List<Cand> u = new ArrayList<>();
        for (Cand c : out) {
            boolean dup = false;
            for (Cand x : u) if (x.name.equals(c.name) || (c.gid != null && c.gid.equals(x.gid))) { dup = true; break; }
            if (!dup) u.add(c);
        }
        final boolean stop = "stop".equals(mode);
        Collections.sort(u, (a, b2) -> a.d - b2.d);   // 가까운 순 (넓은 곳 안에 있으면 0m)
        return u.size() > 20 ? new ArrayList<>(u.subList(0, 20)) : u;
    }

    private static int ord(String k) {
        switch (k) { case "air": return 0; case "tr": return 1; case "sight": return 2; case "hotel": return 3; case "food": return 4; case "cafe": return 5; default: return 6; }
    }

    private void kakao(String key, int r, List<Cand> out) {
        String[][] cg = { { "AT4", "sight" }, { "CT1", "sight" }, { "AD5", "hotel" }, { "FD6", "food" }, { "CE7", "cafe" } };
        for (String[] c : cg) {
            try {
                String u = "https://dapi.kakao.com/v2/local/search/category.json?category_group_code=" + c[0]
                    + "&x=" + lng + "&y=" + lat + "&radius=" + r + "&sort=distance&size=6";
                JSONArray a = new JSONObject(http(u, "GET", null, new String[] { "Authorization", "KakaoAK " + key })).optJSONArray("documents");
                if (a == null) continue;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Cand x = new Cand();
                    x.name = o.optString("place_name");
                    x.kind = c[1];
                    x.gid = "k" + o.optString("id");
                    x.lat = Double.parseDouble(o.optString("y"));
                    x.lng = Double.parseDouble(o.optString("x"));
                    x.addr = o.optString("road_address_name", "");
                    if (x.addr.isEmpty()) x.addr = o.optString("address_name", "");
                    x.d = parseInt(o.optString("distance", "9999"));
                    if (!x.name.isEmpty()) out.add(x);
                }
            } catch (Exception ignored) {}
        }
    }

    private void google(String key, int r, List<Cand> out) {
        try {
            JSONObject body = new JSONObject();
            body.put("maxResultCount", 20);
            body.put("rankPreference", "DISTANCE");
            body.put("languageCode", "ko");
            JSONArray inc = new JSONArray();
            for (String t : new String[] { "airport", "bus_station", "train_station", "ferry_terminal", "lodging", "restaurant", "cafe", "bakery", "bar",
                "tourist_attraction", "museum", "park", "art_gallery", "shopping_mall", "zoo", "aquarium", "amusement_park", "library",
                "historical_landmark", "church", "performing_arts_theater", "stadium", "observation_deck", "plaza", "visitor_center",
                "national_park", "hiking_area", "book_store", "market", "food_court", "department_store" }) inc.put(t);
            body.put("includedTypes", inc);
            JSONObject center = new JSONObject().put("latitude", lat).put("longitude", lng);
            body.put("locationRestriction", new JSONObject().put("circle", new JSONObject().put("center", center).put("radius", (double) r)));
            String res = http("https://places.googleapis.com/v1/places:searchNearby", "POST", body.toString(), new String[] {
                "X-Goog-Api-Key", key,
                "X-Goog-FieldMask", "places.id,places.displayName,places.types,places.location,places.formattedAddress,places.viewport",
                "Referer", "https://dukong2-stack.github.io/placebook/",
                "Content-Type", "application/json" });
            JSONArray a = new JSONObject(res).optJSONArray("places");
            if (a == null) return;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                JSONObject loc = o.optJSONObject("location"), dn = o.optJSONObject("displayName");
                if (loc == null || dn == null) continue;
                Cand x = new Cand();
                x.name = dn.optString("text");
                x.kind = kindOf(o.optJSONArray("types"));
                if (x.kind == null || x.name.isEmpty()) continue;
                x.gid = o.optString("id");
                x.lat = loc.optDouble("latitude");
                x.lng = loc.optDouble("longitude");
                x.addr = o.optString("formattedAddress", "");
                float[] dd = new float[1];
                Location.distanceBetween(lat, lng, x.lat, x.lng, dd);
                x.d = Math.round(dd[0]);
                JSONObject vp = o.optJSONObject("viewport");   // 시장·공원처럼 넓은 곳 안에 서 있으면 0m
                if (vp != null) {
                    JSONObject lo = vp.optJSONObject("low"), hi = vp.optJSONObject("high");
                    if (lo != null && hi != null) {
                        double s0 = lo.optDouble("latitude"), w0 = lo.optDouble("longitude"), n0 = hi.optDouble("latitude"), e0 = hi.optDouble("longitude");
                        double area = Math.abs(n0 - s0) * Math.abs(e0 - w0) * 1e8;
                        if (area > 200 && lat >= s0 && lat <= n0 && lng >= w0 && lng <= e0) x.d = 0;
                    }
                }
                out.add(x);
            }
        } catch (Exception ignored) {}
    }

    /** 앱의 kindOf 와 같은 규칙 (주유소·휴게소는 뺌) */
    static String kindOf(JSONArray types) {
        StringBuilder b = new StringBuilder();
        if (types != null) for (int i = 0; i < types.length(); i++) b.append(types.optString(i)).append(' ');
        String s = b.toString();
        if (s.contains("airport")) return "air";
        if (s.matches("(?s).*(bus_station|train_station|ferry_terminal).*") && !s.matches("(?s).*(tourist_attraction|historical_landmark).*")) return "tr";
        if (s.matches("(?s).*(gas_station|rest_stop).*")) return null;
        if (s.matches("(?s).*(lodging|hotel|motel|hostel|guest_house|resort).*")) return "hotel";
        if (s.matches("(?s)(.* )?(market|food_court|department_store) .*")) return "sight";
        if (s.matches("(?s).*(cafe|bakery|coffee|ice_cream|dessert).*")) return "cafe";
        if (s.matches("(?s).*(restaurant|food|bar |pub|meal).*")) return "food";
        if (s.matches("(?s).*(tourist|museum|park|gallery|attraction|zoo|aquarium|monument|church|place_of_worship|landmark|theater|stadium|observation|plaza|visitor_center|hiking|book_store|library|shopping|mall|amusement).*")) return "sight";
        return "etc";
    }

    private static int parseInt(String s) { try { return Integer.parseInt(s); } catch (Exception e) { return 9999; } }

    // ---------- 화면 ----------
    private static String icon(String k) {
        switch (k) { case "air": return "✈️"; case "tr": return "🚉"; case "sight": return "🏛️"; case "hotel": return "🏨"; case "food": return "🍽️"; case "cafe": return "☕"; default: return "📍"; }
    }

    private static String label(String k) {
        switch (k) { case "air": return "공항"; case "tr": return "역·터미널"; case "sight": return "관광지"; case "hotel": return "숙소"; case "food": return "식당"; case "cafe": return "카페"; default: return "장소"; }
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout box() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF13223A);
        bg.setCornerRadius(dp(22));
        box.setBackground(bg);
        return box;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button btn(String t, boolean main) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(14.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable g = new GradientDrawable();
        g.setColor(main ? 0xFFE8862F : 0xFF24364F);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setTextColor(main ? 0xFFFFFFFF : 0xFFDCE8F6);
        return b;
    }

    private void show(View v) {
        if (dlg != null) { try { dlg.dismiss(); } catch (Exception ignored) {} }
        dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setView(v).setOnCancelListener(x -> finish()).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawable(new ColorDrawable(0));
        dlg.show();
    }

    private void showWait(String msg) {
        LinearLayout b = box();
        b.addView(text(msg, 16, 0xFFFFFFFF, true));
        TextView s = text("잠시만 기다려 주세요", 13, 0xFF9FB2C8, false);
        s.setPadding(0, dp(6), 0, dp(10));
        b.addView(s);
        Button no = btn("취소", false);
        no.setOnClickListener(x -> finish());
        b.addView(no, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));
        show(b);
    }

    private void showList(List<Cand> L, int r) {
        final boolean stop = "stop".equals(mode);
        LinearLayout b = box();
        b.addView(text(stop ? "어디에 머물렀나요?" : "어디를 저장할까요?", 18, 0xFFFFFFFF, true));
        TextView s = text(L.isEmpty() ? "주변 " + r + "m 안에서 장소를 찾지 못했습니다." : (stop ? "누르면 여행 일정에 바로 담깁니다." : "누르면 내 장소에 바로 저장됩니다."), 13, 0xFF9FB2C8, false);
        s.setPadding(0, dp(4), 0, dp(8));
        b.addView(s);
        if (!L.isEmpty()) {
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            for (Cand c : L) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(6), dp(10), dp(6), dp(10));
                GradientDrawable rb = new GradientDrawable();
                rb.setColor(0xFF1A2D48);
                rb.setCornerRadius(dp(10));
                row.setBackground(rb);
                TextView ic = text(icon(c.kind), 20, 0xFFFFFFFF, false);
                ic.setGravity(Gravity.CENTER);
                row.addView(ic, new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT));
                LinearLayout mid = new LinearLayout(this);
                mid.setOrientation(LinearLayout.VERTICAL);
                TextView nm = text(c.name, 15, 0xFFFFFFFF, true);
                nm.setSingleLine(true);
                nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
                mid.addView(nm);
                mid.addView(text(label(c.kind), 12, 0xFF9FB2C8, false));
                row.addView(mid, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(text(c.d < 1000 ? c.d + "m" : String.format(Locale.US, "%.1fkm", c.d / 1000f), 13, 0xFF9FB2C8, false));
                row.setOnClickListener(x -> pick(c, L));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(6);
                list.addView(row, lp);
            }
            ScrollView sv = new ScrollView(this);
            sv.addView(list);
            int maxH = Math.round(getResources().getDisplayMetrics().heightPixels * 0.55f);
            b.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.min(maxH, dp(64) * L.size() + dp(8))));
        }
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(12), 0, 0);
        Button no = btn("취소", false), wide = btn("더 넓게", false), dir = btn("직접 입력", false);
        no.setOnClickListener(x -> finish());
        wide.setOnClickListener(x -> search(300));
        dir.setOnClickListener(x -> direct());
        bar.addView(no, new LinearLayout.LayoutParams(0, dp(44), 1f));
        if (r < 300) {
            LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
            l2.setMarginStart(dp(8));
            bar.addView(wide, l2);
        }
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, dp(44), 1.2f);
        l3.setMarginStart(dp(8));
        bar.addView(dir, l3);
        b.addView(bar);
        show(b);
    }

    /** 여기 저장: 가장 가까운 한 곳 + [저장] (다른 곳 고르기는 목록으로) */
    private void showQuick(List<Cand> L, int r) {
        quick = false;   // '다른 곳'을 누르면 목록
        Cand c = L.get(0);
        LinearLayout b = box();
        b.addView(text("여기를 내 장소로 저장할까요?", 18, 0xFFFFFFFF, true));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(14), dp(10), dp(14));
        GradientDrawable rb = new GradientDrawable();
        rb.setColor(0xFF1A2D48);
        rb.setCornerRadius(dp(12));
        row.setBackground(rb);
        TextView ic = text(icon(c.kind), 24, 0xFFFFFFFF, false);
        ic.setGravity(Gravity.CENTER);
        row.addView(ic, new LinearLayout.LayoutParams(dp(40), LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView nm = text(c.name, 16, 0xFFFFFFFF, true);
        nm.setMaxLines(2);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(nm);
        mid.addView(text(label(c.kind) + " · " + (c.d < 1000 ? c.d + "m" : String.format(Locale.US, "%.1fkm", c.d / 1000f)), 12, 0xFF9FB2C8, false));
        row.addView(mid, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(12);
        b.addView(row, rp);
        TextView hint = text("이름은 나중에 앱에서 고칠 수 있어요", 12, 0xFF9FB2C8, false);
        hint.setPadding(0, dp(8), 0, 0);
        b.addView(hint);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(14), 0, 0);
        Button no = btn("취소", false), other = btn("다른 곳", false), ok = btn("저장", true);
        no.setOnClickListener(x -> finish());
        other.setOnClickListener(x -> showList(L, r));
        ok.setOnClickListener(x -> pick(c, L));
        bar.addView(no, new LinearLayout.LayoutParams(0, dp(46), 1f));
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(46), 1f);
        l2.setMarginStart(dp(8));
        bar.addView(other, l2);
        LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, dp(46), 1.3f);
        l3.setMarginStart(dp(8));
        bar.addView(ok, l3);
        b.addView(bar);
        show(b);
    }

    private void pick(Cand c, List<Cand> L) {
        SharedPreferences sp = Store.p(this);
        long now = System.currentTimeMillis();
        try {
            if ("stop".equals(mode)) {
                JSONArray alts = new JSONArray();
                for (Cand x : L) alts.put(new JSONObject().put("name", x.name).put("kind", x.kind).put("gid", x.gid == null ? "" : x.gid).put("lat", x.lat).put("lng", x.lng));
                synchronized (Store.class) {
                    JSONArray q = new JSONArray(sp.getString("tripQ", "[]"));
                    q.put(new JSONObject().put("a", "pick").put("t", now).put("n", c.name).put("k", c.kind).put("g", c.gid == null ? "" : c.gid)
                        .put("lat", c.lat).put("lng", c.lng).put("alts", alts));
                    sp.edit().putString("tripQ", q.toString()).commit();
                }
                Toast.makeText(this, "‘" + c.name + "’을(를) 일정에 담았습니다", Toast.LENGTH_SHORT).show();
            } else {
                String[] cat = catFor(sp, c.kind);
                JSONArray q = new JSONArray(sp.getString("placeQ", "[]"));
                q.put(new JSONObject().put("n", c.name).put("a", c.addr == null ? "" : c.addr).put("k", cat[0]).put("s", "")
                    .put("lat", c.lat).put("lng", c.lng).put("t", now));
                sp.edit().putString("placeQ", q.toString()).apply();
                Toast.makeText(this, "‘" + c.name + "’을(를) 내 장소에 저장했어요 (" + cat[2] + ")", Toast.LENGTH_SHORT).show();
            }
            PlacebookPlugin.ping("changed");   // 앱이 열려 있으면 바로 반영
        } catch (Exception e) {
            Toast.makeText(this, "저장하지 못했습니다", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    /** 앱의 분류(wData.cats: [[id, emoji, 이름]])에서 종류에 맞는 분류를 찾음 */
    static String[] catFor(SharedPreferences sp, String kind) {
        String re;
        switch (kind) {
            case "hotel": re = ".*(숙소|호텔|숙박).*"; break;
            case "food": re = ".*(식당|맛집|음식).*"; break;
            case "cafe": re = ".*(카페|커피).*"; break;
            case "sight": re = ".*(관광|명소|여행지|볼거리).*"; break;
            case "air": case "tr": re = ".*(교통|공항|역|터미널).*"; break;
            default: re = null;
        }
        try {
            JSONArray cs = new JSONObject(sp.getString("wData", "{}")).optJSONArray("cats");
            if (cs != null) {
                for (int i = 0; i < cs.length(); i++) {
                    JSONArray c = cs.getJSONArray(i);
                    if (c.optString(0).equals(kind) || (re != null && c.optString(2).matches(re)))
                        return new String[] { c.optString(0), c.optString(1), c.optString(2) };
                }
            }
        } catch (Exception ignored) {}
        return SaveHereActivity.catOf(sp, "etc");
    }

    /** 직접 입력: 머문 곳은 앱의 후보 화면, 내 장소는 지금 위치를 채운 장소 추가 창 */
    private void direct() {
        try {
            if ("stop".equals(mode)) Store.openApp(this, "trip:pick", 471).send();
            else if (lat != 0) Store.openApp(this, "addplace:" + new JSONObject().put("n", "").put("lat", lat).put("lng", lng), 472).send();
            else Store.openApp(this, "add", 472).send();
        } catch (Exception ignored) {}
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        if (dlg != null) { try { dlg.dismiss(); } catch (Exception ignored) {} }
        super.onDestroy();
    }

    private static String http(String u, String method, String body, String[] headers) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestMethod(method);
        for (int i = 0; i + 1 < headers.length; i += 2) c.setRequestProperty(headers[i], headers[i + 1]);
        if (body != null) {
            c.setDoOutput(true);
            try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
        if (code >= 400) throw new Exception("HTTP " + code);
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
