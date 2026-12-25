package io.github.dukong2stack.placebook;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.location.Location;
import android.util.Base64;
import android.util.Size;
import java.io.ByteArrayOutputStream;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;

/** 웹앱(index.html)에서 Capacitor.nativePromise('Placebook', ...)로 부르는 안드로이드 기능 */
@CapacitorPlugin(
    name = "Placebook",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "background", strings = { Manifest.permission.ACCESS_BACKGROUND_LOCATION }),
        @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS }),
        @Permission(alias = "activity", strings = { Manifest.permission.ACTIVITY_RECOGNITION }),
        @Permission(alias = "photos", strings = { Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION }),
        @Permission(alias = "photosOld", strings = { Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION }),
        @Permission(alias = "calendar", strings = { Manifest.permission.READ_CALENDAR })
    }
)
public class PlacebookPlugin extends Plugin {

    private static WeakReference<PlacebookPlugin> inst = new WeakReference<>(null);
    private static long lastPing = 0;

    @Override
    public void load() {
        inst = new WeakReference<>(this);
        StepLog.schedule(getContext());
    }

    /** 서비스·알림 쪽에서 웹앱에 "새 내용 있음"을 알림 (0.8초에 한 번까지) */
    static void ping(String what) {
        PlacebookPlugin p = inst.get();
        if (p == null) return;
        long now = System.currentTimeMillis();
        if ("changed".equals(what) && now - lastPing < 800) return;
        lastPing = now;
        try {
            JSObject o = new JSObject();
            o.put("what", what);
            p.notifyListeners(what, o);
        } catch (Exception ignored) {}
    }

    /** 앱 화면이 보이는지: 안 보일 때는 서비스가 웹앱을 자주 깨우지 않음 (배터리) */
    static volatile boolean fg = false;

    @Override
    protected void handleOnPause() {
        super.handleOnPause();
        fg = false;
    }

    @Override
    protected void handleOnResume() {
        super.handleOnResume();
        fg = true;
        RecWidget.update(getContext());   // 권한이 바뀌었을 수 있으므로 위젯 버튼도 새로
        ping("resume");
    }

    /** JS 숫자는 크기에 따라 Integer·Long·Double 로 오므로 모두 받음 */
    private static long num(PluginCall call, String name, long def) {
        Object v = call.getData().opt(name);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    /* ---------- 권한 ---------- */

    private boolean granted(String perm) {
        return ContextCompat.checkSelfPermission(getContext(), perm) == PackageManager.PERMISSION_GRANTED;
    }

    private JSObject permState() {
        Context c = getContext();
        JSObject o = new JSObject();
        boolean fine = granted(Manifest.permission.ACCESS_FINE_LOCATION);
        o.put("location", fine);
        o.put("coarseOnly", !fine && granted(Manifest.permission.ACCESS_COARSE_LOCATION));
        o.put("background", Build.VERSION.SDK_INT < 29 ? fine : granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION));
        o.put("notifications", NotificationManagerCompat.from(c).areNotificationsEnabled());
        o.put("activity", Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACTIVITY_RECOGNITION));
        boolean photos = Build.VERSION.SDK_INT >= 33
            ? (granted(Manifest.permission.READ_MEDIA_IMAGES) || (Build.VERSION.SDK_INT >= 34 && granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")))
            : granted(Manifest.permission.READ_EXTERNAL_STORAGE);
        o.put("photos", photos);
        o.put("calendar", granted(Manifest.permission.READ_CALENDAR));
        o.put("photosAll", Build.VERSION.SDK_INT >= 33 ? granted(Manifest.permission.READ_MEDIA_IMAGES) : photos);
        o.put("mediaLocation", Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_MEDIA_LOCATION));
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        o.put("battery", pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName()));
        o.put("sdk", Build.VERSION.SDK_INT);
        o.put("maker", Build.MANUFACTURER);
        return o;
    }

    @PluginMethod
    public void perms(PluginCall call) {
        call.resolve(permState());
    }

    @PluginMethod
    public void askPerm(PluginCall call) {
        String w = call.getString("which", "location");
        String alias = w;
        if ("background".equals(w)) {
            if (Build.VERSION.SDK_INT < 29 || !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                call.resolve(permState());
                return;
            }
        } else if ("notifications".equals(w)) {
            if (Build.VERSION.SDK_INT < 33) {
                openAppSettings();
                call.resolve(permState());
                return;
            }
        } else if ("activity".equals(w)) {
            if (Build.VERSION.SDK_INT < 29) {
                call.resolve(permState());
                return;
            }
        } else if ("photos".equals(w)) {
            if (Build.VERSION.SDK_INT < 33) alias = "photosOld";
        }
        requestPermissionForAlias(alias, call, "permCb");
    }

    @PermissionCallback
    private void permCb(PluginCall call) {
        call.resolve(permState());
    }

    private void openAppSettings() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getContext().getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
    }

    @PluginMethod
    public void openSettings(PluginCall call) {
        try {
            openAppSettings();
            call.resolve();
        } catch (Exception e) {
            call.reject("설정 화면을 열지 못했습니다.");
        }
    }

    /* ---------- 이동 기록 ---------- */

    @PluginMethod
    public void recStart(PluginCall call) {
        if (!TrackService.hasFine(getContext())) {
            call.reject("위치 권한이 없습니다.", "perm");
            return;
        }
        TrackService.send(getContext(), TrackService.A_REC_START, call.getString("type", "walk"), true);
        call.resolve();
    }

    @PluginMethod
    public void recPause(PluginCall call) {
        if (TrackService.hasFine(getContext())) TrackService.send(getContext(), TrackService.A_REC_PAUSE, null, true);
        call.resolve();
    }

    @PluginMethod
    public void recResume(PluginCall call) {
        if (TrackService.hasFine(getContext())) TrackService.send(getContext(), TrackService.A_REC_RESUME, null, true);
        call.resolve();
    }

    @PluginMethod
    public void recStop(PluginCall call) {
        SharedPreferences sp = Store.p(getContext());
        if (TrackService.hasFine(getContext())) TrackService.send(getContext(), TrackService.A_REC_STOP, null, true);
        else sp.edit().putBoolean("recOn", false).putBoolean("recRunning", false).apply();
        call.resolve();
    }

    @PluginMethod
    public void recState(PluginCall call) {
        SharedPreferences sp = Store.p(getContext());
        JSObject o = new JSObject();
        o.put("on", sp.getBoolean("recOn", false));
        o.put("running", sp.getBoolean("recRunning", false));
        o.put("type", sp.getString("recType", "walk"));
        o.put("start", sp.getLong("recStart", 0));
        o.put("steps", sp.getInt("recSteps", 0));
        o.put("stepsOK", sp.getBoolean("stepsOK", false) && TrackService.hasActivity(getContext()));
        o.put("trip", sp.getBoolean("tripSvc", false));
        o.put("size", Store.size(getContext(), Store.REC_LOG));
        call.resolve(o);
    }

    /** 쌓인 점 가져가기: from(바이트 위치)부터 줄 단위 JSON 문자열 */
    @PluginMethod
    public void recDrain(PluginCall call) {
        String name = call.getString("name", "");
        drain(call, Store.isParked(name) ? name : Store.REC_LOG);
    }

    /** 위젯으로 끝낸(아직 저장 안 된) 기록 파일 목록 */
    @PluginMethod
    public void parked(PluginCall call) {
        JSArray a = new JSArray();
        for (String n : Store.parked(getContext())) a.put(n);
        JSObject o = new JSObject();
        o.put("list", a);
        call.resolve(o);
    }

    @PluginMethod
    public void parkedDone(PluginCall call) {
        String name = call.getString("name", "");
        if (Store.isParked(name)) Store.clear(getContext(), name);
        call.resolve();
    }

    @PluginMethod
    public void tripDrain(PluginCall call) {
        drain(call, Store.TRIP_LOG);
    }

    private void drain(PluginCall call, String name) {
        long from = num(call, "from", 0L);
        Object[] r = Store.read(getContext(), name, from, 400_000);
        JSObject o = new JSObject();
        o.put("next", (long) r[0]);
        o.put("lines", (String) r[1]);
        o.put("size", Store.size(getContext(), name));
        call.resolve(o);
    }

    /* ---------- 여행 기록 ---------- */

    @PluginMethod
    public void tripStart(PluginCall call) {
        SharedPreferences tp = Store.p(getContext());
        if (!tp.getBoolean("tripOn", false)) tp.edit().putLong("tripOnAt", System.currentTimeMillis()).apply();
        tp.edit().putBoolean("tripOn", true).apply();
        if (!TrackService.hasFine(getContext())) {
            call.reject("위치 권한이 없습니다.", "perm");
            return;
        }
        TrackService.send(getContext(), TrackService.A_TRIP_START, null, true);
        Geo.activity(getContext(), true);
        call.resolve();
    }

    /* 동선 기록 켜기·끄기: on, fine(정밀), hotels = "[[lat,lng],...]" (숙소에 오면 자동으로 끔) */
    @PluginMethod
    public void routeSet(PluginCall call) {
        Context c = getContext();
        SharedPreferences sp = Store.p(c);
        if (call.getBoolean("morning") != null) sp.edit().putBoolean("rtMorning", Boolean.TRUE.equals(call.getBoolean("morning"))).apply();
        if (call.getBoolean("on") == null) {   // 숙소 목록만 새로 (켜짐 상태는 그대로)
            sp.edit().putString("routeHotels", call.getString("hotels", "[]")).apply();
            call.resolve();
            return;
        }
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        SharedPreferences.Editor e = sp.edit().putBoolean("routeOn", on)
            .putBoolean("routeFine", Boolean.TRUE.equals(call.getBoolean("fine", false)))
            .putString("routeHotels", call.getString("hotels", "[]"));
        if (on && !sp.getBoolean("routeOn", false)) e.putLong("routeAt", System.currentTimeMillis());
        if (on) e.putBoolean("routeEcoTold", false).putBoolean("rtUsed", true);
        if (on && !sp.getBoolean("routeOn", false)) e.putBoolean("rtAway", false);
        e.commit();
        PlaceWidget.update(c);
        if (sp.getBoolean("tripSvc", false) && TrackService.hasFine(c)) TrackService.send(c, TrackService.A_ROUTE, null, true);
        JSObject o = new JSObject();
        o.put("on", on);
        call.resolve(o);
    }

    @PluginMethod
    public void tripStop(PluginCall call) {
        Store.p(getContext()).edit().putBoolean("tripOn", false).putBoolean("tripAbroad", false).apply();
        if (Store.p(getContext()).getBoolean("tripSvc", false) && TrackService.hasFine(getContext())) {
            TrackService.send(getContext(), TrackService.A_TRIP_STOP, null, true);
        } else {
            Store.p(getContext()).edit().putBoolean("tripSvc", false).apply();
            Store.clear(getContext(), Store.TRIP_LOG);
        }
        Geo.activity(getContext(), false);
        call.resolve();
    }

    /** 공항 목록·여행 상태를 알려 주고 지오펜스를 다시 걸기 */
    @PluginMethod
    public void setAirports(PluginCall call) {
        JSArray list = call.getArray("list", new JSArray());
        SharedPreferences.Editor ed = Store.p(getContext()).edit();
        ed.putString("airports", list.toString());
        ed.putBoolean("tripAsk", call.getBoolean("ask", true));
        ed.putBoolean("tripAskLocal", call.getBoolean("askLocal", true));
        ed.putBoolean("tripAuto", call.getBoolean("autoStart", true));
        ed.putBoolean("tripLocal", call.getBoolean("local", false));   // 국내 여행: 국내에서도 머문 곳을 모아야 함
        boolean on = call.getBoolean("tripOn", false);
        // 해외 다녀옴: 웹앱이 아는 것 + 서비스가 앱 없이 알아낸 것 (여행이 끝나면 지움)
        boolean abroad = on && (call.getBoolean("abroad", false) || Store.p(getContext()).getBoolean("tripAbroad", false));
        if (on && !Store.p(getContext()).getBoolean("tripOn", false)) ed.putLong("tripOnAt", System.currentTimeMillis());
        ed.putBoolean("tripOn", on);
        ed.putBoolean("tripAbroad", abroad);
        ed.apply();
        boolean ok = Geo.register(getContext());
        JSObject o = new JSObject();
        o.put("geofence", ok);
        call.resolve(o);
    }

    @PluginMethod
    public void here(PluginCall call) {
        // 지금 위치: 폰의 위치 서비스(Fused)로 바로 읽음 — 웹뷰 위치보다 빠르고 실내에서도 잘 잡힘. 못 잡으면 마지막 위치
        Context c = getContext();
        if (!TrackService.hasFine(c) && ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            call.reject("denied", "1");
            return;
        }
        // fast: 기지국·와이파이 위치(GPS가 약한 KTX·실내에서도 몇 초), 아니면 GPS 정확한 위치
        boolean fast = Boolean.TRUE.equals(call.getBoolean("fast", false));
        int pr = fast ? com.google.android.gms.location.Priority.PRIORITY_BALANCED_POWER_ACCURACY
                      : com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY;
        try {
            com.google.android.gms.location.FusedLocationProviderClient f = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(c);
            f.getCurrentLocation(pr, null)
                .addOnSuccessListener(l -> {
                    if (l != null) { call.resolve(locObj(l)); return; }
                    f.getLastLocation().addOnSuccessListener(l2 -> {
                        if (l2 != null) call.resolve(locObj(l2)); else call.reject("none");
                    }).addOnFailureListener(e -> call.reject("none"));
                })
                .addOnFailureListener(e -> f.getLastLocation().addOnSuccessListener(l2 -> {
                    if (l2 != null) call.resolve(locObj(l2)); else call.reject("none");
                }).addOnFailureListener(e2 -> call.reject("none")));
        } catch (Exception e) {
            call.reject("none");
        }
    }

    private static JSObject locObj(Location l) {
        JSObject o = new JSObject();
        o.put("lat", l.getLatitude());
        o.put("lng", l.getLongitude());
        o.put("acc", l.getAccuracy());
        o.put("t", l.getTime());
        return o;
    }

    @PluginMethod
    public void tripQueue(PluginCall call) {
        // 위젯·알림으로 앱 없이 한 여행 시작·마침 (웹앱이 순서대로 여행을 만들고 마침)
        JSObject o = new JSObject();
        o.put("q", Store.tripQTake(getContext()));
        o.put("tripOn", Store.p(getContext()).getBoolean("tripOn", false));
        call.resolve(o);
    }

    @PluginMethod
    public void widgetData(PluginCall call) {
        // 웹앱이 위젯에 넘기는 여행·키 정보 (여행 이름·Day·오늘 담긴 곳, 지난 여행, 카카오 REST·구글 키)
        Context c = getContext();
        Store.p(c).edit().putString("wData", call.getString("json", "{}")).apply();
        Store.allWidgets(c);   // 버튼이 옛 동작(앱 열기)으로 남지 않게 모든 위젯을 새로 그림
        Here.refresh(c, false);
        call.resolve();
    }

    /** 폰 캘린더에서 앞으로 일정 읽기 (구글 캘린더가 Gmail 예약 메일로 자동으로 넣은 항공·숙소 일정을 찾으려고) */
    @PluginMethod
    public void calEvents(PluginCall call) {
        JSObject o = new JSObject();
        JSArray a = new JSArray();
        if (!granted(Manifest.permission.READ_CALENDAR)) { o.put("noPerm", true); o.put("ev", a); call.resolve(o); return; }
        long now = System.currentTimeMillis();
        long from = call.getLong("from", now - 86400000L);
        long to = call.getLong("to", now + 120L * 86400000L);
        android.net.Uri.Builder b = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon();
        ContentUris.appendId(b, from);
        ContentUris.appendId(b, to);
        String[] cols = { android.provider.CalendarContract.Instances.TITLE, android.provider.CalendarContract.Instances.EVENT_LOCATION,
            android.provider.CalendarContract.Instances.BEGIN, android.provider.CalendarContract.Instances.END,
            android.provider.CalendarContract.Instances.ALL_DAY, android.provider.CalendarContract.Instances.EVENT_ID,
            android.provider.CalendarContract.Instances.DESCRIPTION, android.provider.CalendarContract.Instances.EVENT_TIMEZONE };
        try (Cursor cu = getContext().getContentResolver().query(b.build(), cols, null, null,
                android.provider.CalendarContract.Instances.BEGIN + " ASC")) {
            int n = 0;
            while (cu != null && cu.moveToNext() && n < 400) {
                JSObject e = new JSObject();
                e.put("t", cu.getString(0));
                e.put("loc", cu.getString(1));
                e.put("b", cu.getLong(2));
                e.put("e", cu.getLong(3));
                e.put("ad", cu.getInt(4) == 1);
                e.put("id", cu.getLong(5));
                String desc = cu.getString(6);
                e.put("d", desc == null ? "" : desc.substring(0, Math.min(300, desc.length())));
                e.put("tz", cu.getString(7));
                a.put(e);
                n++;
            }
        } catch (Exception ex) { o.put("err", String.valueOf(ex.getMessage())); }
        o.put("ev", a);
        call.resolve(o);
    }

    @PluginMethod
    public void ntfSet(PluginCall call) {
        SharedPreferences.Editor ed = Store.p(getContext()).edit();
        for (String k : new String[]{"trip", "route", "ex"}) ed.putBoolean("ntf_" + k, call.getBoolean(k, true));
        ed.apply();
        call.resolve();
    }

    @PluginMethod
    public void remindSet(PluginCall call) {
        Remind.set(getContext(), call.getString("json", "[]"));
        call.resolve();
    }

    @PluginMethod
    public void takeAction(PluginCall call) {
        JSObject o = new JSObject();
        o.put("action", Store.takeAction(getContext()));
        call.resolve(o);
    }

    /* ---------- 진단 정보 ---------- */

    @PluginMethod
    public void diag(PluginCall call) {
        Context c = getContext();
        SharedPreferences sp = Store.p(c);
        JSObject o = new JSObject();
        o.put("perms", permState());
        String ver = "";
        try {
            ver = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        o.put("app", ver);
        o.put("model", Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE);
        JSObject st = new JSObject();
        for (String k : new String[] { "recOn", "recRunning", "tripOn", "tripSvc", "tripAbroad", "tripAsk", "geoOK", "veh", "stepsOK" }) st.put(k, sp.getBoolean(k, false));
        st.put("geoErr", sp.getString("geoErr", ""));
        st.put("geoAt", sp.getLong("geoAt", 0));
        st.put("askAt", sp.getLong("askAt", 0));
        st.put("tripLastT", sp.getLong("tripLastT", 0));
        st.put("recLog", Store.size(c, Store.REC_LOG));
        st.put("tripLog", Store.size(c, Store.TRIP_LOG));
        st.put("parked", Store.parked(c).length);
        o.put("state", st);
        o.put("log", Diag.read(c, Diag.LOG));
        o.put("crash", Diag.read(c, Diag.CRASH));
        call.resolve(o);
    }

    /** 공항 알림 시험: 지오펜스 없이 같은 알림을 바로 띄움 */
    @PluginMethod
    public void testAsk(PluginCall call) {
        Diag.log(getContext(), "공항 알림 시험");
        GeoReceiver.ask(getContext(), "김포공항(시험)", call.getBoolean("on", false));
        call.resolve();
    }

    @PluginMethod
    public void diagClear(PluginCall call) {
        Diag.clear(getContext());
        call.resolve();
    }

    /* ---------- 공유·파일 저장 ---------- */

    @PluginMethod
    public void share(PluginCall call) {
        String title = call.getString("title", "");
        String text = call.getString("text", "");
        String url = call.getString("url", "");
        Intent s = new Intent(Intent.ACTION_SEND);
        s.setType("text/plain");
        s.putExtra(Intent.EXTRA_SUBJECT, title);
        s.putExtra(Intent.EXTRA_TEXT, url.isEmpty() ? text : text + "\n" + url);
        Intent ch = Intent.createChooser(s, title.isEmpty() ? "공유" : title);
        ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(ch);
        call.resolve();
    }

    /** 결산 카드 이미지 공유: base64 PNG를 캐시에 저장해 FileProvider로 보냄 (카톡 등에서 이미지 + 글) */
    @PluginMethod
    public void shareImage(PluginCall call) {
        try {
            java.io.File dir = new java.io.File(getContext().getCacheDir(), "share");
            dir.mkdirs();
            com.getcapacitor.JSArray ds = call.getArray("datas"), ns = call.getArray("names");
            java.util.ArrayList<android.net.Uri> us = new java.util.ArrayList<>();
            int n = ds != null ? ds.length() : 0;
            for (int i = 0; i < Math.max(n, 1); i++) {
                String d = n > 0 ? ds.getString(i) : call.getString("data", "");
                String nm = (ns != null && i < ns.length()) ? ns.getString(i) : call.getString("name", "mytriplog-" + (i + 1) + ".png");
                byte[] png = android.util.Base64.decode(d, android.util.Base64.DEFAULT);
                java.io.File f = new java.io.File(dir, nm);
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(png); }
                us.add(androidx.core.content.FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", f));
            }
            Intent s;
            if (us.size() > 1) {
                s = new Intent(Intent.ACTION_SEND_MULTIPLE);
                s.putParcelableArrayListExtra(Intent.EXTRA_STREAM, us);
            } else {
                s = new Intent(Intent.ACTION_SEND);
                s.putExtra(Intent.EXTRA_STREAM, us.get(0));
            }
            s.setType("image/png");
            String text = call.getString("text", "");
            if (!text.isEmpty()) s.putExtra(Intent.EXTRA_TEXT, text);
            s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent ch = Intent.createChooser(s, call.getString("title", "공유"));
            ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getContext().startActivity(ch);
            call.resolve();
        } catch (Exception e) {
            call.reject("share fail: " + e.getMessage());
        }
    }

    /** 결산 카드 이미지 저장: 사진첩 Pictures/마이트립로그 */
    @PluginMethod
    public void saveImage(PluginCall call) {
        try {
            byte[] png = android.util.Base64.decode(call.getString("data", ""), android.util.Base64.DEFAULT);
            String name = call.getString("name", "mytriplog.png");
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/마이트립로그");
                android.net.Uri u = getContext().getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                try (OutputStream o = getContext().getContentResolver().openOutputStream(u)) { o.write(png); }
            } else {
                java.io.File dir = new java.io.File(getContext().getExternalFilesDir(Environment.DIRECTORY_PICTURES), "마이트립로그");
                dir.mkdirs();
                try (java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(dir, name))) { o.write(png); }
            }
            JSObject r = new JSObject();
            r.put("ok", true);
            r.put("where", "사진 › Pictures › 마이트립로그");
            call.resolve(r);
        } catch (Exception e) {
            call.reject("save fail: " + e.getMessage());
        }
    }

    private OutputStream fileOut;
    private String fileWhere = "";
    private Uri fileUri;
    private File fileLocal;
    private String importText;

    /** 다른 앱에서 연 백업 파일: 있으면 {has,size}, 글자를 나눠 읽음 {from} → {data,next,end} */
    @PluginMethod
    public void importRead(PluginCall call) {
        JSObject o = new JSObject();
        File f = new File(getContext().getCacheDir(), "import.json");
        try {
            if (importText == null) {
                if (!f.exists()) { o.put("has", false); call.resolve(o); return; }
                byte[] b = new byte[(int) f.length()];
                try (java.io.FileInputStream is = new java.io.FileInputStream(f)) { int off = 0, n; while (off < b.length && (n = is.read(b, off, b.length - off)) > 0) off += n; }
                importText = new String(b, StandardCharsets.UTF_8);
            }
            int from = call.getInt("from", 0), len = 512 * 1024, end = Math.min(importText.length(), from + len);
            if (end < importText.length() && Character.isHighSurrogate(importText.charAt(end - 1))) end--;
            o.put("has", true);
            o.put("size", importText.length());
            o.put("data", importText.substring(Math.min(from, importText.length()), end));
            o.put("next", end);
            boolean done = end >= importText.length();
            o.put("end", done);
            if (done || call.getBoolean("drop", false)) { importText = null; f.delete(); }
            call.resolve(o);
        } catch (Throwable e) {
            importText = null;
            f.delete();
            call.reject("가져온 파일을 읽지 못했습니다: " + e.getMessage());
        }
    }

    /** 방금 저장한 백업 파일을 안드로이드 공유 창으로 보냄 (카톡·메일·드라이브 등 사용자가 고름) */
    @PluginMethod
    public void fileShare(PluginCall call) {
        try {
            Uri u = fileUri;
            if (u == null && fileLocal != null) u = androidx.core.content.FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", fileLocal);
            if (u == null) throw new Exception("no file");
            Intent i = new Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, u)
                .putExtra(Intent.EXTRA_SUBJECT, call.getString("subject", "마이트립로그 백업"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent ch = Intent.createChooser(i, call.getString("title", "백업 파일 보내기"));
            ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getContext().startActivity(ch);
            call.resolve();
        } catch (Exception e) {
            call.reject("보내기 창을 열지 못했습니다: " + e.getMessage());
        }
    }

    @PluginMethod
    public void fileBegin(PluginCall call) {
        String name = call.getString("name", "placebook.json");
        String mime = call.getString("mime", "application/json");
        try {
            if (fileOut != null) fileOut.close();
        } catch (Exception ignored) {}
        fileOut = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, mime);
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/마이트립로그");
                ContentResolver cr = getContext().getContentResolver();
                Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) throw new Exception("insert");
                fileOut = cr.openOutputStream(u);
                fileUri = u;
                fileLocal = null;
                fileWhere = "다운로드 › 마이트립로그 › " + name;
            } else {
                File dir = new File(getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "");
                dir.mkdirs();
                File f = new File(dir, name);
                fileOut = new FileOutputStream(f);
                fileUri = null;
                fileLocal = f;
                fileWhere = f.getAbsolutePath();
            }
            call.resolve();
        } catch (Exception e) {
            call.reject("파일을 만들지 못했습니다: " + e.getMessage());
        }
    }

    @PluginMethod
    public void fileAppend(PluginCall call) {
        try {
            if (fileOut == null) throw new Exception("not open");
            fileOut.write(call.getString("data", "").getBytes(StandardCharsets.UTF_8));
            call.resolve();
        } catch (Exception e) {
            call.reject("파일에 쓰지 못했습니다: " + e.getMessage());
        }
    }

    @PluginMethod
    public void fileEnd(PluginCall call) {
        try {
            if (fileOut != null) fileOut.close();
            fileOut = null;
            JSObject o = new JSObject();
            o.put("where", fileWhere);
            call.resolve(o);
        } catch (Exception e) {
            call.reject("파일을 마치지 못했습니다: " + e.getMessage());
        }
    }

    /** 자동 백업 파일은 최근 keep 개만 남기고 지움 (이 앱이 만든 다운로드 › 마이트립로그 안의 prefix 로 시작하는 파일만) */
    @PluginMethod
    public void fileKeep(PluginCall call) {
        String prefix = call.getString("prefix", "마이트립로그-자동-");
        int keep = call.getInt("keep", 5);
        int del = 0;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = getContext().getContentResolver();
                Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                String[] proj = { MediaStore.Downloads._ID };
                String sel = MediaStore.Downloads.DISPLAY_NAME + " LIKE ? AND " + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
                String[] args = { prefix + "%", "%마이트립로그%" };
                try (android.database.Cursor cur = cr.query(base, proj, sel, args, MediaStore.Downloads.DATE_ADDED + " DESC")) {
                    int i = 0;
                    while (cur != null && cur.moveToNext()) {
                        if (i++ < keep) continue;
                        try { del += cr.delete(android.content.ContentUris.withAppendedId(base, cur.getLong(0)), null, null); } catch (Exception ignored) {}
                    }
                }
            } else {
                File dir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                File[] fs = dir == null ? null : dir.listFiles((d, n) -> n.startsWith(prefix));
                if (fs != null && fs.length > keep) {
                    java.util.Arrays.sort(fs, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
                    for (int i = keep; i < fs.length; i++) if (fs[i].delete()) del++;
                }
            }
        } catch (Exception ignored) {}
        JSObject o = new JSObject();
        o.put("deleted", del);
        call.resolve(o);
    }

    /* ---------- 사진 위치 (여행 기간에 찍은 폰 사진) ---------- */

    @PluginMethod
    public void photos(PluginCall call) {
        final long from = num(call, "from", 0L);
        final long to = num(call, "to", System.currentTimeMillis());
        execute(() -> {
            JSArray out = new JSArray();
            int total = 0, noLoc = 0;
            try {
                ContentResolver cr = getContext().getContentResolver();
                Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                String[] proj = { MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED };
                String sel = "(" + MediaStore.Images.Media.DATE_TAKEN + " BETWEEN ? AND ?) OR (" +
                    MediaStore.Images.Media.DATE_TAKEN + " IS NULL AND " + MediaStore.Images.Media.DATE_ADDED + " BETWEEN ? AND ?)";
                String[] args = { String.valueOf(from), String.valueOf(to), String.valueOf(from / 1000), String.valueOf(to / 1000) };
                boolean mediaLoc = Build.VERSION.SDK_INT >= 29 && granted(Manifest.permission.ACCESS_MEDIA_LOCATION);
                try (Cursor cur = cr.query(base, proj, sel, args, MediaStore.Images.Media.DATE_TAKEN + " ASC")) {
                    if (cur != null) {
                        while (cur.moveToNext() && total < 3000) {
                            total++;
                            long id = cur.getLong(0);
                            long at = cur.isNull(1) ? cur.getLong(2) * 1000 : cur.getLong(1);
                            Uri u = ContentUris.withAppendedId(base, id);
                            if (mediaLoc) u = MediaStore.setRequireOriginal(u);
                            float[] ll = new float[2];
                            boolean has = false;
                            try (InputStream in = cr.openInputStream(u)) {
                                if (in != null) {
                                    ExifInterface ex = new ExifInterface(in);
                                    has = ex.getLatLong(ll);
                                }
                            } catch (Exception ignored) {}
                            if (!has || (ll[0] == 0 && ll[1] == 0)) {
                                noLoc++;
                                continue;
                            }
                            JSObject g = new JSObject();
                            g.put("id", String.valueOf(id));
                            g.put("lat", (double) ll[0]);
                            g.put("lng", (double) ll[1]);
                            g.put("at", at);
                            out.put(g);
                        }
                    }
                }
                JSObject o = new JSObject();
                o.put("list", out);
                o.put("total", total);
                o.put("noLoc", noLoc);
                o.put("mediaLocation", mediaLoc || Build.VERSION.SDK_INT < 29);
                call.resolve(o);
            } catch (Exception e) {
                call.reject("사진을 읽지 못했습니다: " + e.getMessage());
            }
        });
    }




    /* 집 위치: 확정된 집 + 새벽 위치로 알아낸 후보 (후보는 사용자가 확인해야 확정) */
    @PluginMethod
    public void home(PluginCall call) {
        SharedPreferences s = Store.p(getContext());
        JSObject o = new JSObject();
        boolean has = s.contains("homeLat"), ok = has && s.getBoolean("homeOK", false);
        o.put("known", ok);
        if (has) { o.put("lat", (double) s.getFloat("homeLat", 0)); o.put("lng", (double) s.getFloat("homeLng", 0)); }
        o.put("cand", has && !ok);
        JSArray h2 = new JSArray();
        for (double[] h : Home.pts(s.getString("homes2", ""))) { JSObject x = new JSObject(); x.put("lat", h[0]); x.put("lng", h[1]); h2.put(x); }
        o.put("homes2", h2);
        if (s.contains("home2CandLat")) { JSObject x = new JSObject(); x.put("lat", (double) s.getFloat("home2CandLat", 0)); x.put("lng", (double) s.getFloat("home2CandLng", 0)); o.put("cand2", x); }
        call.resolve(o);
    }

    /** 위젯에서 앱을 열지 않고 저장한 내 장소 대기열을 꺼내고 비움 */
    @PluginMethod
    public void placeQueue(PluginCall call) {
        SharedPreferences s = Store.p(getContext());
        String q = s.getString("placeQ", "[]");
        s.edit().putString("placeQ", "[]").apply();
        JSObject o = new JSObject();
        try { o.put("list", new JSArray(q)); } catch (Exception e) { o.put("list", new JSArray()); }
        call.resolve(o);
    }

    /** 집 여러 곳 (첫 집 + 추가 집, 최대 3곳). 빈 목록이면 집 지움 */
    @PluginMethod
    public void setHomes(PluginCall call) {
        SharedPreferences.Editor e = Store.p(getContext()).edit().remove("homeGroup").remove("homeGroups").remove("home2CandLat").remove("home2CandLng");
        JSArray L = call.getArray("list");
        StringBuilder sb = new StringBuilder();
        int n = L == null ? 0 : Math.min(3, L.length());
        try {
            for (int i = 0; i < n; i++) {
                org.json.JSONObject x = L.getJSONObject(i);
                double la = x.getDouble("lat"), lo = x.getDouble("lng");
                if (i == 0) e.putFloat("homeLat", (float) la).putFloat("homeLng", (float) lo).putBoolean("homeOK", true);
                else sb.append(String.format(java.util.Locale.US, "%.5f,%.5f;", la, lo));
            }
        } catch (Exception ex) { call.reject("bad list"); return; }
        if (n == 0) e.remove("homeLat").remove("homeLng").putBoolean("homeOK", false);
        e.putString("homes2", sb.toString()).putBoolean("homeLock", call.getBoolean("lock", false)).apply();   // 집 확정: 새 집 후보를 배우지 않음
        call.resolve();
    }

    /** 두 번째 집 후보가 아님(여행·출장): 그 근처는 다시 후보로 삼지 않음 */
    @PluginMethod
    public void home2Reject(PluginCall call) {
        SharedPreferences s = Store.p(getContext());
        String no = s.getString("homeNos", "");
        if (s.contains("home2CandLat")) no += String.format(java.util.Locale.US, "%.5f,%.5f;", s.getFloat("home2CandLat", 0), s.getFloat("home2CandLng", 0));
        s.edit().putString("homeNos", no).remove("home2CandLat").remove("home2CandLng").putString("nightPts", "").apply();
        call.resolve();
    }

    @PluginMethod
    public void setHome(PluginCall call) {
        Store.p(getContext()).edit().putFloat("homeLat", call.getDouble("lat", 0.0).floatValue())
            .putFloat("homeLng", call.getDouble("lng", 0.0).floatValue()).putBoolean("homeOK", true).remove("homeGroup").remove("homeGroups").apply();
        call.resolve();
    }

    /** 후보가 집이 아님: 후보를 지우고 그 근처는 다시 후보로 삼지 않음 */
    @PluginMethod
    public void homeReject(PluginCall call) {
        SharedPreferences s = Store.p(getContext());
        SharedPreferences.Editor e = s.edit();
        if (s.contains("homeLat") && !s.getBoolean("homeOK", false))
            e.putFloat("homeNoLat", s.getFloat("homeLat", 0)).putFloat("homeNoLng", s.getFloat("homeLng", 0)).remove("homeLat").remove("homeLng");
        e.putString("nightPts", "").apply();
        call.resolve();
    }

    /* ---------- 최근 7일 걸음 (오늘부터 거꾸로) ---------- */
    @PluginMethod
    public void stepsWeek(PluginCall call) {
        final Context c = getContext();
        StepLog.schedule(c);
        StepLog.sample(c, () -> {
            SharedPreferences s = StepLog.sp(c);
            JSArray a = new JSArray();
            long now = System.currentTimeMillis();
            for (int i = 0; i < 7; i++) {
                long t = StepLog.dayStart(now) - i * 86400000L + 3600000L;
                String d = StepLog.day(t);
                JSObject o = new JSObject();
                o.put("d", d);
                o.put("t", t);
                o.put("n", s.getInt("d" + d, 0));
                o.put("has", s.contains("d" + d) || (s.contains("since") && d.compareTo(s.getString("since", "9")) >= 0));
                a.put(o);
            }
            JSObject r = new JSObject();
            r.put("days", a);
            r.put("ok", StepLog.allowed(c));
            r.put("since", s.getString("since", ""));
            call.resolve(r);
        });
    }

    /* ---------- 머문 곳에서 찍은 사진: 그 시간대·그 위치(반경 r m) 사진의 작은 그림 ---------- */
    @PluginMethod
    public void photosNear(PluginCall call) {
        final long from = num(call, "from", 0L);
        final long to = num(call, "to", System.currentTimeMillis());
        final double lat = call.getDouble("lat", 0.0), lng = call.getDouble("lng", 0.0);
        final double r = call.getDouble("r", 200.0);
        final int max = call.getInt("max", 24);
        execute(() -> {
            JSArray out = new JSArray();
            int found = 0, total = 0, noLoc = 0;
            try {
                ContentResolver cr = getContext().getContentResolver();
                Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                String[] proj = { MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED };
                String sel = "(" + MediaStore.Images.Media.DATE_TAKEN + " BETWEEN ? AND ?) OR (" +
                    MediaStore.Images.Media.DATE_TAKEN + " IS NULL AND " + MediaStore.Images.Media.DATE_ADDED + " BETWEEN ? AND ?)";
                String[] args = { String.valueOf(from), String.valueOf(to), String.valueOf(from / 1000), String.valueOf(to / 1000) };
                boolean mediaLoc = Build.VERSION.SDK_INT >= 29 && granted(Manifest.permission.ACCESS_MEDIA_LOCATION);
                float[] d = new float[1];
                try (Cursor cur = cr.query(base, proj, sel, args, MediaStore.Images.Media.DATE_TAKEN + " ASC")) {
                    if (cur != null) {
                        while (cur.moveToNext() && total < 2000 && found < max) {
                            total++;
                            long id = cur.getLong(0);
                            long at = cur.isNull(1) ? cur.getLong(2) * 1000 : cur.getLong(1);
                            Uri u = ContentUris.withAppendedId(base, id);
                            Uri uo = mediaLoc ? MediaStore.setRequireOriginal(u) : u;
                            float[] ll = new float[2];
                            boolean has = false;
                            try (InputStream in = cr.openInputStream(uo)) {
                                if (in != null) has = new ExifInterface(in).getLatLong(ll);
                            } catch (Exception ignored) {}
                            if (!has || (ll[0] == 0 && ll[1] == 0)) { noLoc++; continue; }
                            Location.distanceBetween(lat, lng, ll[0], ll[1], d);
                            if (d[0] > r) continue;
                            String th = jpeg64(loadSized(cr, u, id, 360), 72);
                            if (th == null) continue;
                            JSObject g = new JSObject();
                            g.put("id", String.valueOf(id));
                            g.put("at", at);
                            g.put("m", Math.round(d[0]));
                            g.put("thumb", th);
                            out.put(g);
                            found++;
                        }
                    }
                }
                JSObject o = new JSObject();
                o.put("list", out);
                o.put("total", total);
                o.put("noLoc", noLoc);
                o.put("mediaLocation", mediaLoc || Build.VERSION.SDK_INT < 29);
                call.resolve(o);
            } catch (Exception e) {
                call.reject("사진을 읽지 못했습니다: " + e.getMessage());
            }
        });
    }

    /* 공유창 사진: 일기 사진(imgs, base64) → 여행 기간 폰 사진 순으로, 얼굴이 없는 첫 사진 */
    @PluginMethod
    public void photoCover(PluginCall call) {
        final long from = num(call, "from", 0L);
        final long to = num(call, "to", System.currentTimeMillis());
        final JSArray imgs = call.getArray("imgs", new JSArray());
        execute(() -> {
            JSObject o = new JSObject();
            try {
                for (int i = 0; i < imgs.length() && i < 6; i++) {
                    try {
                        byte[] by = Base64.decode(imgs.getString(i), Base64.DEFAULT);
                        Bitmap b = BitmapFactory.decodeByteArray(by, 0, by.length);
                        if (b != null && !hasFace(b)) { o.put("src", "ep"); o.put("idx", i); call.resolve(o); return; }
                    } catch (Exception ignored) {}
                }
                if (Build.VERSION.SDK_INT >= 33 ? granted(Manifest.permission.READ_MEDIA_IMAGES) : granted(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    ContentResolver cr = getContext().getContentResolver();
                    Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                    java.util.ArrayList<Long> ids = new java.util.ArrayList<>();
                    String sel = MediaStore.Images.Media.DATE_TAKEN + " BETWEEN ? AND ?";
                    try (Cursor cur = cr.query(base, new String[]{ MediaStore.Images.Media._ID }, sel,
                            new String[]{ String.valueOf(from), String.valueOf(to) }, MediaStore.Images.Media.DATE_TAKEN + " ASC")) {
                        if (cur != null) while (cur.moveToNext() && ids.size() < 5000) ids.add(cur.getLong(0));
                    }
                    int n = ids.size(), k = Math.min(30, n);
                    for (int j = 0; j < k; j++) {
                        long id = ids.get((int) ((j + 0.5) * n / k));
                        Bitmap b = loadSized(cr, ContentUris.withAppendedId(base, id), id, 480);
                        if (b == null || b.getHeight() > b.getWidth() * 1.4f) continue;   // 아주 긴 세로 사진(화면 캡처 등)은 건너뜀
                        if (hasFace(b)) continue;
                        o.put("src", "phone"); o.put("id", String.valueOf(id)); o.put("thumb", jpeg64(b, 75));
                        call.resolve(o); return;
                    }
                }
            } catch (Exception ignored) {}
            call.resolve(o);
        });
    }

    /** 사진에 사람 얼굴이 있는지 (안드로이드 기본 얼굴 찾기) */
    private static boolean hasFace(Bitmap src) {
        try {
            int w = src.getWidth(), h = src.getHeight();
            float sc = Math.min(1f, 480f / Math.max(w, h));
            int W = Math.max(2, Math.round(w * sc)) & ~1, H = Math.max(2, Math.round(h * sc));
            Bitmap b = Bitmap.createScaledBitmap(src, W, H, true).copy(Bitmap.Config.RGB_565, false);
            android.media.FaceDetector fd = new android.media.FaceDetector(W, H, 4);
            android.media.FaceDetector.Face[] f = new android.media.FaceDetector.Face[4];
            int n = fd.findFaces(b, f);
            for (int i = 0; i < n; i++) if (f[i] != null && f[i].confidence() >= 0.3f) return true;
            return false;
        } catch (Exception e) {
            return true;   // 판단을 못 하면 쓰지 않음
        }
    }

    /* 여러 사진의 작은 그림 (여행 지도의 사진 보기): ids = "1,2,3", size = 긴 변 px */
    @PluginMethod
    public void photoThumbs(PluginCall call) {
        final String ids = call.getString("ids", "");
        final int size = call.getInt("size", 200);
        execute(() -> {
            JSArray out = new JSArray();
            ContentResolver cr = getContext().getContentResolver();
            int n = 0;
            for (String sid : ids.split(",")) {
                if (sid.isEmpty() || ++n > 40) continue;
                try {
                    long id = Long.parseLong(sid.trim());
                    Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    String th = jpeg64(loadSized(cr, u, id, size), 70);
                    if (th == null) continue;
                    JSObject g = new JSObject();
                    g.put("id", String.valueOf(id));
                    g.put("thumb", th);
                    out.put(g);
                } catch (Exception ignored) {}
            }
            JSObject o = new JSObject();
            o.put("list", out);
            call.resolve(o);
        });
    }

    /* 날짜별 걸음 수 (여행 하루 요약): ts = 그날 안의 시각들 "ms,ms,..." */
    @PluginMethod
    public void stepsAt(PluginCall call) {
        final String ts = call.getString("ts", "");
        SharedPreferences s = StepLog.sp(getContext());
        JSArray a = new JSArray();
        for (String x : ts.split(",")) {
            try {
                long t = Long.parseLong(x.trim());
                String d = StepLog.day(t);
                JSObject o = new JSObject();
                o.put("t", t);
                o.put("n", s.getInt("d" + d, 0));
                o.put("has", s.contains("d" + d));
                a.put(o);
            } catch (Exception ignored) {}
        }
        JSObject r = new JSObject();
        r.put("list", a);
        call.resolve(r);
    }

    /* 사진 한 장을 크게 (앱 안에서 보기) */
    @PluginMethod
    public void photoBig(PluginCall call) {
        final String sid = call.getString("id");
        execute(() -> {
            try {
                long id = Long.parseLong(sid);
                Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                String b = jpeg64(loadSized(getContext().getContentResolver(), u, id, 1600), 85);
                if (b == null) { call.reject("사진을 열지 못했습니다."); return; }
                JSObject o = new JSObject();
                o.put("img", b);
                call.resolve(o);
            } catch (Exception e) {
                call.reject("사진을 열지 못했습니다: " + e.getMessage());
            }
        });
    }

    /* 폰의 갤러리 앱에서 열기 */
    @PluginMethod
    public void photoOpen(PluginCall call) {
        try {
            Uri u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Long.parseLong(call.getString("id")));
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(u, "image/*");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(it);
            call.resolve();
        } catch (Exception e) {
            call.reject("갤러리를 열지 못했습니다.");
        }
    }

    private static Bitmap loadSized(ContentResolver cr, Uri u, long id, int px) {
        try {
            if (Build.VERSION.SDK_INT >= 29) return cr.loadThumbnail(u, new Size(px, px), null);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(u)) { BitmapFactory.decodeStream(in, null, o); }
            int s = 1;
            while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= px) s *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = s;
            try (InputStream in = cr.openInputStream(u)) { return BitmapFactory.decodeStream(in, null, o2); }
        } catch (Exception e) {
            return null;
        }
    }

    private static String jpeg64(Bitmap b, int q) {
        if (b == null) return null;
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, q, bo);
        return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
    }

    /* ---------- 티맵·네이버 지도 앱이 없으면 플레이스토어로 ---------- */

    @Override
    public Boolean shouldOverrideLoad(Uri url) {
        String s = url.getScheme();
        if (s == null) return null;
        String pkg = null;
        if (s.equals("tmap")) pkg = "com.skt.tmap.ku";
        else if (s.equals("nmap")) pkg = "com.nhn.android.nmap";
        else if (s.equals("kakaomap")) pkg = "net.daum.android.map";
        if (pkg == null) return null;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, url);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (ActivityNotFoundException e) {
            try {
                Intent m = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg));
                m.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(m);
            } catch (Exception ignored) {}
        }
        return true;
    }
}
