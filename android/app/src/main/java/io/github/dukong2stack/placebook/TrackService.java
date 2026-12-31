package io.github.dukong2stack.placebook;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import java.util.Locale;

/**
 * 화면이 꺼져도 위치를 받는 포그라운드 서비스.
 *  - 이동 기록(rec): 1초 간격, 정확한 위치. 점은 rec.log 에 쌓이고 앱이 열리면 웹앱이 가져감.
 *  - 여행 기록(trip): 2분 간격. 1분에 한 점까지 trip.log 에 쌓이고, 앱을 열면 웹앱의 머문 곳 판단(tripObserve)에 넣음.
 *  - 만보기 센서(TYPE_STEP_COUNTER)로 실제 걸음 수.
 */
public class TrackService extends Service {

    static final String A_REC_START = "pb.REC_START";
    static final String A_REC_PAUSE = "pb.REC_PAUSE";
    static final String A_REC_RESUME = "pb.REC_RESUME";
    static final String A_REC_STOP = "pb.REC_STOP";
    static final String A_TRIP_START = "pb.TRIP_START";
    static final String A_TRIP_STOP = "pb.TRIP_STOP";
    static final String A_SYNC = "pb.SYNC";
    static final String A_W_START = "pb.W_START";   // 위젯: 앱을 열지 않고 바로 시작
    static final String A_W_STOP = "pb.W_STOP";     // 위젯: 앱을 열지 않고 끝냄 (앱을 열면 저장)
    // 자동 종료·자동 산행 시작
    static final String A_AUTO_KEEP = "pb.AUTO_KEEP";   // '계속' (멈춤 확인 알림)
    static final String A_AUTO_END = "pb.AUTO_END";     // '마치기' (멈춤 확인 알림)
    static final String A_AUTO_OK = "pb.AUTO_OK";       // 자동 시작한 산행: '맞아요'
    static final String A_AUTO_DEL = "pb.AUTO_DEL";     // 자동 시작한 산행: '아니에요 · 기록 지우기'
    static final String A_SEE_KEEP = "pb.SEE_KEEP";
    static final String A_ROUTE = "pb.ROUTE";           // 동선 기록 켜기·끄기·모드 바뀜 (앱이 설정을 바꾼 뒤)
    static final String A_ROUTE_OFF = "pb.ROUTE_OFF";
    static final String A_RT_MUTE = "pb.RT_MUTE";
    static final String A_ROUTE_ON = "pb.ROUTE_ON";     // 위젯의 🛤 (앱을 열지 않고 동선 기록 켜기)   // 알림의 '동선 끄기'     // 배웅·마중 물음: '그대로 두기'

    private FusedLocationProviderClient fused;
    private LocationCallback cb;
    private String mode = "";
    private SensorManager sm;
    private SensorEventListener stepL;
    private float stepBase = -1;
    private long lastNoti = 0;
    private Location lastRec;

    /** 짧은 안내 (앱을 열지 않고 위젯·알림으로 여행을 시작·마쳤을 때) */
    private void toast(String t) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try { android.widget.Toast.makeText(getApplicationContext(), t, android.widget.Toast.LENGTH_SHORT).show(); } catch (Exception ignored) {}
        });
    }

    static void send(Context c, String action, String type, boolean fromJs) {
        Intent i = new Intent(c, TrackService.class).setAction(action);
        if (type != null) i.putExtra("type", type);
        i.putExtra("fromJs", fromJs);
        ContextCompat.startForegroundService(c, i);
    }

    static boolean hasFine(Context c) {
        return ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasActivity(Context c) {
        return Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Diag.install(this);
        Store.channels(this);
        fused = LocationServices.getFusedLocationProviderClient(this);
        sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null && intent.getAction() != null ? intent.getAction() : A_SYNC;
        boolean fromJs = intent != null && intent.getBooleanExtra("fromJs", false);
        SharedPreferences sp = Store.p(this);
        SharedPreferences.Editor ed = sp.edit();
        long now = System.currentTimeMillis();

        switch (a) {
            case A_W_START:
                if (sp.getBoolean("recOn", false)) break;   // 이미 기록 중이면 그대로
                // fall through
            case A_REC_START: {
                String type = intent.getStringExtra("type");
                Store.clear(this, Store.REC_LOG);
                Store.append(this, Store.REC_LOG, "{\"k\":\"start\",\"t\":" + now + ",\"type\":\"" + (type == null ? "walk" : type) + "\",\"w\":" + (A_W_START.equals(a) ? 1 : 0) + "}");
                ed.putBoolean("recOn", true).putBoolean("recRunning", true)
                    .putString("recType", type == null ? "walk" : type)
                    .putLong("recStart", now).putLong("recAcc", 0).putLong("recSeg", now)
                    .putFloat("recDist", 0).putInt("recSteps", 0).putInt("recStepsAcc", 0);
                lastRec = null;
                stepBase = -1;
                resetAuto();
                break;
            }
            case A_AUTO_KEEP:
                anchor = null;
                asked = false;
                cancelAuto();
                break;
            case A_AUTO_OK:
                cancelAuto();
                break;
            case A_SEE_KEEP:
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(Store.N_SEE);
                break;
            case A_AUTO_END:
                if (sp.getBoolean("recOn", false))
                    autoEnd(intent.getLongExtra("end", now), intent.getFloatExtra("dist", sp.getFloat("recDist", 0)), "직접 눌러");
                cancelAuto();
                break;
            case A_AUTO_DEL:
                cancelAuto();
                if (sp.getBoolean("recOn", false)) {
                    Store.append(this, Store.REC_LOG, "{\"k\":\"del\",\"t\":" + now + "}");
                    Store.park(this, now);   // 앱을 열면 저장하지 않고 지움
                    ed.putBoolean("recOn", false).putBoolean("recRunning", false)
                        .putLong("trekNoUntil", now + 3 * 3600_000L);   // 같은 곳에서 다시 자동 시작하지 않게 3시간 쉼
                    Diag.log(this, "자동 시작 산행 → 산행 아님, 기록 지움");
                    toast("산행 기록을 지웠어요");
                }
                break;
            case A_REC_PAUSE:
                if (sp.getBoolean("recOn", false) && sp.getBoolean("recRunning", false)) {
                    ed.putBoolean("recRunning", false)
                        .putLong("recAcc", sp.getLong("recAcc", 0) + now - sp.getLong("recSeg", now))
                        .putInt("recStepsAcc", sp.getInt("recSteps", 0));
                    if (!fromJs) Store.append(this, Store.REC_LOG, "{\"k\":\"pause\",\"t\":" + now + "}");
                    lastRec = null;
                    stepBase = -1;
                }
                break;
            case A_REC_RESUME:
                if (sp.getBoolean("recOn", false) && !sp.getBoolean("recRunning", false)) {
                    ed.putBoolean("recRunning", true).putLong("recSeg", now);
                    anchor = null;
                    asked = false;
                    if (!fromJs) Store.append(this, Store.REC_LOG, "{\"k\":\"resume\",\"t\":" + now + "}");
                }
                break;
            case A_W_STOP:
                if (sp.getBoolean("recOn", false)) {
                    long acc = sp.getLong("recAcc", 0) + (sp.getBoolean("recRunning", false) ? now - sp.getLong("recSeg", now) : 0);
                    String type = sp.getString("recType", "walk");
                    float dist = sp.getFloat("recDist", 0);
                    int steps = sp.getInt("recSteps", 0);
                    boolean tooShort = dist < 20;   // 앱과 같은 기준: 20m 미만은 저장하지 않음
                    if (tooShort) {
                        Store.clear(this, Store.REC_LOG);
                    } else {
                        Store.append(this, Store.REC_LOG, "{\"k\":\"stop\",\"t\":" + now + ",\"steps\":" + steps + "}");
                        Store.park(this, now);
                    }
                    ed.putBoolean("recOn", false).putBoolean("recRunning", false);
                    cancelAuto();
                    Diag.log(this, "위젯 종료: " + Store.typeName(type) + " " + Store.km(dist) + (tooShort ? " → 20m 미만이라 저장 안 함" : " → 앱을 열면 저장"));
                    doneNotice(type, dist, acc, steps, tooShort);
                }
                break;
            case A_REC_STOP:
                cancelAuto();
                ed.putBoolean("recOn", false).putBoolean("recRunning", false);
                Store.clear(this, Store.REC_LOG);
                break;
            case A_TRIP_START:
                if (intent.getBooleanExtra("w", false)) {
                    // 위젯·알림 버튼: 앱을 열지 않고 여행 시작 (앱을 열 때 웹앱이 tripQueue 로 여행을 만듦)
                    androidx.core.app.NotificationManagerCompat.from(this).cancel(Store.N_ASK);
                    if (sp.getBoolean("tripOn", false)) break;
                    boolean local = intent.getBooleanExtra("local", false), auto = intent.getBooleanExtra("auto", false);
                    long at = Math.min(now, intent.getLongExtra("at", now));
                    Store.tripQ(this, auto ? "autostart" : local ? "startlocal" : "start", at);
                    ed.putBoolean("tripLocal", local);
                    ed.putBoolean("tripOn", true).putLong("tripOnAt", at).putBoolean("tripAbroad", false).putBoolean("tripAutoOn", auto);
                    Diag.log(this, "앱 없이 여행 시작" + (local ? " (국내)" : auto ? " (공항 자동)" : ""));
                    Geo.activity(this, true);
                    if (auto) GeoReceiver.autoNotice(this, intent.getStringExtra("name"));
                    else toast("✈️ 여행 기록을 시작했어요");
                }
                // 앱이 아직 정리하지 않은 여행 점이 있으면 지우지 않음
                if (!sp.getBoolean("tripSvc", false) && !Store.tripQPending(this)) Store.clear(this, Store.TRIP_LOG);
                ed.putBoolean("tripSvc", true);
                break;
            case A_TRIP_STOP:
                if (intent.getBooleanExtra("w", false)) {
                    androidx.core.app.NotificationManagerCompat.from(this).cancel(Store.N_ASK);
                    if (!sp.getBoolean("tripOn", false) && !sp.getBoolean("tripSvc", false)) break;
                    boolean discard = intent.getBooleanExtra("discard", false);
                    ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(Store.N_SEE);
                    Store.tripQ(this, discard ? "discard" : "end", now);
                    ed.putBoolean("tripOn", false).putBoolean("tripAbroad", false).putBoolean("tripSvc", false).putBoolean("routeOn", false).putBoolean("rtUsed", false).putBoolean("rtAtHotel", false);   // 여행을 마치면 동선도 끔
                    ed.putLong("tripEndAt", now);
                    Diag.log(this, "앱 없이 여행 마침 → 앱을 열면 정리");
                    Geo.activity(this, false);
                    ed.putBoolean("tripAutoOn", false);
                    if (intent.getBooleanExtra("auto", false)) GeoReceiver.endNotice(this, intent.getStringExtra("name"));
                    else toast(discard ? "배웅·마중으로 보고 여행 기록을 지웠어요" : "여행 기록을 마쳤어요. 앱을 열면 정리돼요");
                    break;   // 점은 앱이 정리할 때까지 남겨 둠
                }
                ed.putBoolean("tripSvc", false).putBoolean("routeOn", false).putBoolean("rtUsed", false).putBoolean("rtAtHotel", false);
                ed.putLong("tripEndAt", now);   // 공항에서 마친 뒤 곧바로 다시 시작하지 않게 (GeoReceiver)
                Store.clear(this, Store.TRIP_LOG);
                break;
            case A_ROUTE:
                tripRate = "";   // 아래에서 위치 간격을 다시 정함
                break;
            case A_ROUTE_ON:
                if (sp.getBoolean("tripOn", false) && !sp.getBoolean("routeOn", false)) {
                    ed.putBoolean("routeOn", true).putLong("routeAt", now).putBoolean("routeEcoTold", false).putBoolean("rtUsed", true).putBoolean("rtAway", false);
                    ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(Store.N_SEE + 22);
                    Store.tripQ(this, "routeon", now);
                    toast("🛤 동선 기록을 켰어요. 숙소에 오면 자동으로 꺼져요");
                }
                tripRate = "";
                break;
            case A_ROUTE_OFF:
                if (sp.getBoolean("routeOn", false)) {
                    ed.putBoolean("routeOn", false);
                    Store.tripQ(this, "routeoff", now);
                    toast("🛤 동선 기록을 껐어요");
                }
                tripRate = "";
                break;
            case A_RT_MUTE:   // 아침 '오늘도 동선?' 알림 그만 받기
                ed.putBoolean("rtMorning", false);
                Store.tripQ(this, "rtmute", now);
                ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(Store.N_SEE + 22);
                toast("아침 동선 알림을 껐어요. 설정 › 여행 기록에서 다시 켤 수 있어요");
                break;
            default:
                break;
        }
        ed.commit();
        if (A_TRIP_START.equals(a) || A_TRIP_STOP.equals(a) || A_ROUTE.equals(a) || A_ROUTE_ON.equals(a) || A_ROUTE_OFF.equals(a)) PlaceWidget.update(this);

        String want = wantMode();
        // startForegroundService 로 불렸으면 반드시 startForeground 를 먼저 불러야 함 (멈출 때도)
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Store.N_SERVICE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(Store.N_SERVICE, n);
            }
        } catch (Exception e) {
            // 위치 권한이 없거나 백그라운드에서 시작이 막힌 경우
            Diag.log(this, "서비스 시작 실패(" + a + "): " + e.getClass().getSimpleName() + " " + e.getMessage());
            want = "";
        }
        if (want.isEmpty()) {
            stopLocation();
            stepSensor(false);
            baroSensor(false);
            stopForegroundCompat();
            stopSelf();
            RecWidget.update(this);
            PlacebookPlugin.ping("changed");
            return START_NOT_STICKY;
        }
        if (!a.equals(A_SYNC) || !want.equals(mode)) Diag.log(this, "서비스 " + a.replace("pb.", "") + " → " + want);
        applyMode(want);
        if ("trip".equals(mode) && tripRate.isEmpty() && cb != null) reRate(sp, now);
        stepSensor("rec".equals(want) && !"bike".equals(sp.getString("recType", "walk")) && hasActivity(this));
        baroSensor("rec".equals(want));
        RecWidget.update(this);
        PlacebookPlugin.ping("changed");
        return START_STICKY;
    }

    /** rec: 기록 중 / paused: 기록 일시정지(위치 끔) / trip: 여행만 / "" : 할 일 없음 */
    private String wantMode() {
        SharedPreferences sp = Store.p(this);
        boolean recOn = sp.getBoolean("recOn", false), running = sp.getBoolean("recRunning", false);
        boolean trip = sp.getBoolean("tripSvc", false);
        if (recOn && running) return "rec";
        if (trip) return "trip";
        if (recOn) return "paused";
        return "";
    }

    private void applyMode(String want) {
        if (want.equals(mode)) return;
        stopLocation();
        mode = want;
        if (!hasFine(this)) return;
        LocationRequest req;
        if ("rec".equals(want)) {
            long ms = recMs();
            req = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, ms)
                .setMinUpdateIntervalMillis(ms)
                .build();
        } else if ("trip".equals(want)) {
            tripRate = tripRateWant(Store.p(this), System.currentTimeMillis());
            req = tripReq(tripRate);
        } else {
            return;
        }
        cb = new LocationCallback() {
            @Override
            public void onLocationResult(LocationResult r) {
                for (Location l : r.getLocations()) onLoc(l);
            }
        };
        try {
            fused.requestLocationUpdates(req, cb, Looper.getMainLooper());
        } catch (SecurityException ignored) {}
    }

    private void stopLocation() {
        if (cb != null) {
            try {
                fused.removeLocationUpdates(cb);
            } catch (Exception ignored) {}
            cb = null;
        }
        mode = "";
    }

    private void onLoc(Location l) {
        SharedPreferences sp = Store.p(this);
        long t = l.getTime();
        double lat = l.getLatitude(), lng = l.getLongitude();
        float acc = l.hasAccuracy() ? l.getAccuracy() : 999;
        float spd = l.hasSpeed() ? l.getSpeed() : -1;

        if (sp.getBoolean("recOn", false) && sp.getBoolean("recRunning", false)) {
            // 높이(오르막 계산용): 해수면 높이가 있으면 그것을, 없으면 GPS 높이
            String hs = "";
            if (l.hasAltitude()) {
                double h = l.getAltitude();
                try {
                    if (Build.VERSION.SDK_INT >= 34 && (Boolean) Location.class.getMethod("hasMslAltitude").invoke(l))
                        h = (Double) Location.class.getMethod("getMslAltitudeMeters").invoke(l);
                } catch (Exception ignore) {}
                hs = String.format(Locale.US, ",\"h\":%.1f", h);
            }
            if (baro > 0) hs += String.format(Locale.US, ",\"b\":%.2f", baro);
            Store.append(this, Store.REC_LOG,
                String.format(Locale.US, "{\"k\":\"p\",\"a\":%.6f,\"o\":%.6f,\"c\":%.0f,\"t\":%d", lat, lng, acc, t) + hs + "}");
            // 알림에 보여 줄 거리 (웹앱과 같은 거름: 정확도 35m, 4m 미만 무시, 튄 점 무시)
            if (acc <= 35) {
                if (lastRec != null) {
                    float d = lastRec.distanceTo(l);
                    long dt = Math.max(1, (t - lastRec.getTime()) / 1000);
                    float cap = "bike".equals(sp.getString("recType", "walk")) ? 30 : 12;
                    if (d >= 4 && d / dt <= cap) {
                        sp.edit().putFloat("recDist", sp.getFloat("recDist", 0) + d).apply();
                        lastRec = l;
                    }
                } else {
                    lastRec = l;
                }
                autoCheck(l, sp, t);
            }
        }

        if (sp.getBoolean("tripSvc", false) && !sp.getBoolean("recOn", false)) { tripAdapt(sp, l, t); stopWatch(sp, l, t, acc); }
        // 동선 기록 중에 걷기·트레킹 기록을 켜도 동선에 이어서 넣음 (예전엔 운동 기록으로만 가서 동선이 끊겼음)
        if (sp.getBoolean("tripSvc", false) && sp.getBoolean("routeOn", false) && acc <= 40
            && (lastRoute == null || lastRoute.distanceTo(l) >= 8 || t - lastRoute.getTime() >= 10 * 60_000)) {
            boolean vh = sp.getBoolean("veh", false) || spd > 7;
            Store.append(this, Store.TRIP_LOG,
                String.format(Locale.US, "{\"k\":\"p\",\"a\":%.6f,\"o\":%.6f,\"c\":%.0f,\"t\":%d,\"v\":%d,\"r\":1}", lat, lng, acc, t, vh ? 1 : 0));
            lastRoute = l;
        }
        if (sp.getBoolean("tripSvc", false) && acc <= 60 && t - sp.getLong("tripLastT", 0) >= 60_000) {
            boolean veh = sp.getBoolean("veh", false) || spd > 7;
            Store.append(this, Store.TRIP_LOG,
                String.format(Locale.US, "{\"k\":\"p\",\"a\":%.6f,\"o\":%.6f,\"c\":%.0f,\"t\":%d,\"v\":%d}", lat, lng, acc, t, veh ? 1 : 0));
            SharedPreferences.Editor e2 = sp.edit().putLong("tripLastT", t);
            // 앱을 열지 않아도 '해외에 다녀옴'을 알아야 귀국 때 공항에서 마칠지 물어볼 수 있음
            if (!sp.getBoolean("tripAbroad", false) && Diag.inKorea(lat, lng)) Home.onTripPoint(this, lat, lng, t);
            if (!sp.getBoolean("tripAbroad", false) && !Diag.inKorea(lat, lng)) {
                e2.putBoolean("tripAbroad", true);
                Diag.log(this, "해외 위치 확인 → 귀국 시 공항에서 여행 종료를 물어봄");
            }
            e2.apply();
            // 여행 중 걸어서 오르막이 이어지면 산행 기록을 자동으로 시작
            double alt = l.hasAltitude() ? l.getAltitude() : Double.NaN;
            tw.addLast(new double[]{lat, lng, t, alt, spd, veh ? 1 : 0});
            while (!tw.isEmpty() && tw.peekFirst()[2] < t - 25 * 60_000) tw.removeFirst();
            if (!sp.getBoolean("recOn", false) && System.currentTimeMillis() > sp.getLong("trekNoUntil", 0)
                && System.currentTimeMillis() > sp.getLong("autoCool", 0)) checkTrekStart(t);
        }

        long now = SystemClock.elapsedRealtime();
        if (now - lastNoti > 30_000) {   // 시간은 크로노미터가 알아서 흐름 → 거리만 30초마다
            lastNoti = now;
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            try {
                nm.notify(Store.N_SERVICE, buildNotification());
            } catch (Exception ignored) {}
            RecWidget.update(this);
        }
        if (PlacebookPlugin.fg || now - lastBgPing > 60_000) {   // 앱이 안 보일 때는 웹앱을 매초 깨우지 않음
            lastBgPing = now;
            PlacebookPlugin.ping("changed");
        }
    }

    /* ---------- 기압 센서 (오르막 계산용, 있는 폰만) ---------- */
    private SensorEventListener baroL;
    private float baro = 0;            // 최근 기압 hPa (평균)

    private void baroSensor(boolean on) {
        if (sm == null) return;
        if (on && baroL == null) {
            Sensor s = sm.getDefaultSensor(Sensor.TYPE_PRESSURE);
            if (s == null) return;
            baro = 0;
            baroL = new SensorEventListener() {
                @Override
                public void onSensorChanged(SensorEvent e) {
                    float v = e.values[0];
                    if (v < 300 || v > 1100) return;
                    baro = baro == 0 ? v : baro * 0.8f + v * 0.2f;   // 잔떨림 줄이기
                }

                @Override
                public void onAccuracyChanged(Sensor sensor, int accuracy) {}
            };
            sm.registerListener(baroL, s, SensorManager.SENSOR_DELAY_NORMAL);
        } else if (!on && baroL != null) {
            sm.unregisterListener(baroL);
            baroL = null;
            baro = 0;
        }
    }

    /* ---------- 만보기 센서 ---------- */

    private void stepSensor(boolean on) {
        if (sm == null) return;
        if (on && stepL == null) {
            Sensor s = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
            if (s == null) {
                Store.p(this).edit().putBoolean("stepsOK", false).apply();
                return;
            }
            Store.p(this).edit().putBoolean("stepsOK", true).apply();
            stepBase = -1;
            stepL = new SensorEventListener() {
                @Override
                public void onSensorChanged(SensorEvent e) {
                    float v = e.values[0];
                    if (stepBase < 0) stepBase = v;
                    SharedPreferences sp = Store.p(TrackService.this);
                    int steps = sp.getInt("recStepsAcc", 0) + Math.round(v - stepBase);
                    sp.edit().putInt("recSteps", steps).apply();
                }

                @Override
                public void onAccuracyChanged(Sensor sensor, int accuracy) {}
            };
            sm.registerListener(stepL, s, SensorManager.SENSOR_DELAY_NORMAL);
        } else if (!on && stepL != null) {
            sm.unregisterListener(stepL);
            stepL = null;
            stepBase = -1;
        }
    }

    /* ---------- 여행 중 위치 간격 (배터리) ----------
       pre  : 해외여행 출국 전(국내) — 머문 곳을 모으지 않으므로 10분·절전 정확도 (해외 도착만 알면 됨)
       veh  : 차·기차로 이동 중 — 차 안 위치는 머문 곳 판단에 안 씀 → 5분·절전
       still: 한자리(150m)에 30분 넘게 — 숙소·식당 → 5분·절전, 움직이면 바로 원래대로
       walk : 그 밖 — 2분·높은 정확도 (머문 곳·산행 자동 시작 판단) */
    private String tripRate = "";
    private long lastBgPing, stillT;
    private double stillLat = 999, stillLng;
    private int seeFar;
    private long seeFarT;

    /* ---------- 동선 기록 (여행 중 직접 켬) ----------
       rwalk : 걷기 15초·10m (보통) / rwalkF : 5초·5m (정밀)
       rveh  : 차량 15초·30m
       rstill: 한자리 10분 넘게 → 1분·절전 (움직이면 바로 원래대로)
       배터리 20% 아래(충전 중 아님)면 예전 여행 간격으로 (한 번 알림) */
    private Location lastRoute;

    private void reRate(SharedPreferences sp, long t) {
        String w = tripRateWant(sp, t);
        tripRate = w;
        try {
            fused.removeLocationUpdates(cb);
            fused.requestLocationUpdates(tripReq(w), cb, Looper.getMainLooper());
            Diag.log(this, "여행 위치 간격 → " + w);
        } catch (Exception ignored) {}
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_SERVICE, buildNotification()); } catch (Exception ignored) {}
    }

    private boolean batteryLow() {
        try {
            android.os.BatteryManager bm = (android.os.BatteryManager) getSystemService(BATTERY_SERVICE);
            int pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
            return pct > 0 && pct < 20 && !bm.isCharging();
        } catch (Exception e) { return false; }
    }

    private boolean nearHotel(SharedPreferences sp, double lat, double lng) { return nearHotel(sp, lat, lng, 150); }
    private boolean nearHotel(SharedPreferences sp, double lat, double lng, float r) {
        try {
            org.json.JSONArray a = new org.json.JSONArray(sp.getString("routeHotels", "[]"));
            for (int i = 0; i < a.length(); i++) {
                org.json.JSONArray h = a.getJSONArray(i);
                if (Home.dist(h.getDouble(0), h.getDouble(1), lat, lng) <= r) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void morningNotice() {
        if (!Store.ntf(this, "route")) return;
        try {
            String txt = "숙소를 나서셨네요. 오늘 다닌 길도 촘촘히 남기려면 '동선 켜기'를 누르세요.";
            Notification n = new NotificationCompat.Builder(this, Store.CH_ASK)
                .setSmallIcon(R.drawable.ic_stat_pb).setColor(0xFF1F4D3A)
                .setContentTitle("🛤 오늘도 동선을 기록할까요?").setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setAutoCancel(true).setTimeoutAfter(3 * 3600_000L)
                .setContentIntent(Store.openApp(this, "open:trip", 109))
                .addAction(0, "동선 켜기", svc(A_ROUTE_ON, 110))
                .addAction(0, "그만 받기", svc(A_RT_MUTE, 111)).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_SEE + 22, n);
            Diag.log(this, "숙소를 나섬 → 아침 동선 알림");
        } catch (Exception ignored) {}
    }

    private void routeNotice(String title, String txt, int id) {
        if (!Store.ntf(this, "route")) return;
        try {
            Notification n = new NotificationCompat.Builder(this, Store.CH_ASK)
                .setSmallIcon(R.drawable.ic_stat_pb).setColor(0xFF1F4D3A)
                .setContentTitle(title).setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setAutoCancel(true).setContentIntent(Store.openApp(this, "open:trip", 108)).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(id, n);
        } catch (Exception ignored) {}
    }

    private long recMs() {
        return "bike".equals(Store.p(this).getString("recType", "walk")) ? 2000 : 1000;
    }

    private static LocationRequest tripReq(String r) {
        if ("rwalk".equals(r)) return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 15_000)
            .setMinUpdateIntervalMillis(10_000).setMinUpdateDistanceMeters(10).setMaxUpdateDelayMillis(60_000).build();
        if ("rwalkF".equals(r)) return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000)
            .setMinUpdateIntervalMillis(3_000).setMinUpdateDistanceMeters(5).setMaxUpdateDelayMillis(30_000).build();
        if ("rveh".equals(r)) return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 15_000)
            .setMinUpdateIntervalMillis(10_000).setMinUpdateDistanceMeters(30).setMaxUpdateDelayMillis(60_000).build();
        if ("rstill".equals(r)) return new LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 60_000)
            .setMinUpdateIntervalMillis(30_000).setMaxUpdateDelayMillis(120_000).build();
        if ("pre".equals(r)) return new LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 600_000)
            .setMinUpdateIntervalMillis(300_000).setMaxUpdateDelayMillis(1_200_000).build();
        if ("veh".equals(r) || "still".equals(r)) return new LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 300_000)
            .setMinUpdateIntervalMillis(180_000).setMaxUpdateDelayMillis(900_000).build();
        return new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 120_000)
            .setMinUpdateIntervalMillis(60_000).setMaxUpdateDelayMillis(600_000).build();
    }

    private String tripRateWant(SharedPreferences sp, long t) {
        if (sp.getBoolean("routeOn", false)) {
            if (batteryLow()) {
                if (!sp.getBoolean("routeEcoTold", false)) {
                    sp.edit().putBoolean("routeEcoTold", true).apply();
                    routeNotice("🔋 동선 기록을 절전으로 바꿨어요", "배터리가 20% 아래라 위치를 드물게 받아요. 충전하면 다시 촘촘하게 기록해요.", Store.N_SEE + 20);
                }
            } else {
                boolean veh = sp.getBoolean("veh", false) && t - sp.getLong("vehAt", 0) < 6 * 3600_000L;
                if (stillT > 0 && t - stillT >= 10 * 60_000) return "rstill";
                if (veh) return "rveh";
                return sp.getBoolean("routeFine", false) ? "rwalkF" : "rwalk";
            }
        }
        if (!sp.getBoolean("tripAbroad", false) && !sp.getBoolean("tripLocal", false)) return "pre";
        if (sp.getBoolean("veh", false) && t - sp.getLong("vehAt", 0) < 6 * 3600_000L) return "veh";
        if (stillT > 0 && t - stillT >= 30 * 60_000) return "still";
        return "walk";
    }

    // 숙소를 나섰는지: 위치 한 번이 튀어도(높은 건물 사이·실내) 나간 것으로 보지 않도록
    // 숙소에서 300m 밖 위치가 3분 넘게 두 번 이상 이어져야 '나섬' (동선 중엔 오차 50m, 아닐 땐 100m 안)
    private long outT = 0, awayT = 0, hotelInT = 0;
    private int hotelOutN = 0;
    private int outN = 0, awayN = 0;

    /* ---------- 머문 곳 정밀 측정 ----------
       걷다가 멈추면(2분 사이 40m 안) 그때만 GPS를 1분 동안 3초마다 받아 '도착 지점'을 정함.
       건물에 들어가기 직전의 정확한 위치(오차 15m 안)는 '입구'로, 주변 와이파이 이름은 가게 이름 단서로 함께 남김.
       → trip.log 에 {"k":"a", a, o, c, ea, eo, w[]} 한 줄. 앱이 머문 곳을 고를 때 씀 */
    private Location swLast, swGood;
    private boolean swMoving = true, burstOn;
    private long burstAt;
    private final java.util.ArrayList<Location> burstL = new java.util.ArrayList<>();
    private LocationCallback burstCb;

    private void stopWatch(SharedPreferences sp, Location l, long t, float acc) {
        if (acc <= 15) swGood = l;
        if (acc > 50) return;
        // v251: 기준 자리(swLast)에서 60m 넘게 벗어나면 '움직임'으로 보고 기준을 새로 잡음.
        // 기준 자리 40m 안에 3분 넘게 있으면 '멈춤' → 정밀 측정 (신호 대기 같은 짧은 멈춤은 빠짐)
        if (swLast == null) { swLast = l; return; }
        float d = swLast.distanceTo(l);
        if (d > 60) { swMoving = true; swLast = l; }
        else if (swMoving && d <= 40 && t - swLast.getTime() >= 180_000 && !sp.getBoolean("veh", false)) {
            swMoving = false;
            startBurst(l);
        }
    }

    @SuppressWarnings("MissingPermission")
    private double bLa = 999, bLo = 999;   // 마지막으로 정밀 측정한 자리
    private void startBurst(Location at) {
        long now = System.currentTimeMillis();
        if (burstOn || now - burstAt < 10 * 60_000 || batteryLow() || !hasFine(this) || "pre".equals(tripRate)) return;   // 출국 전(국내)엔 머문 곳을 안 모으므로 재지 않음 · v251: 10분에 한 번까지
        if (at != null && bLa != 999 && now - burstAt < 60 * 60_000 && Home.dist(bLa, bLo, at.getLatitude(), at.getLongitude()) <= 80) return;   // 1시간 안에 같은 자리(80m)면 다시 재지 않음
        if (at != null) { bLa = at.getLatitude(); bLo = at.getLongitude(); }
        burstOn = true;
        burstAt = now;
        burstL.clear();
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) wm.startScan();   // 허용 횟수를 넘으면 그냥 실패 → 폰이 받아 둔 결과를 씀
        } catch (Exception ignored) {}
        burstCb = new LocationCallback() {
            @Override
            public void onLocationResult(LocationResult r) {
                for (Location x : r.getLocations()) burstL.add(x);
                int good = 0;
                for (Location x : burstL) if (x.hasAccuracy() && x.getAccuracy() <= 25) good++;
                if (good >= 6) endBurst();
            }
        };
        try {
            fused.requestLocationUpdates(new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 3_000)
                .setMinUpdateIntervalMillis(2_000).build(), burstCb, Looper.getMainLooper());
        } catch (Exception e) { burstOn = false; return; }
        new android.os.Handler(Looper.getMainLooper()).postDelayed(this::endBurst, 60_000);
        Diag.log(this, "멈춤 → 머문 곳 정밀 측정 시작");
    }

    private void endBurst() {
        if (!burstOn) return;
        burstOn = false;
        try { if (burstCb != null) fused.removeLocationUpdates(burstCb); } catch (Exception ignored) {}
        burstCb = null;
        java.util.ArrayList<Location> g = new java.util.ArrayList<>();
        for (Location x : burstL) if (x.hasAccuracy() && x.getAccuracy() <= 25) g.add(x);
        if (g.isEmpty()) {   // 실내라 정확한 위치가 없으면 가장 정확한 두 개
            java.util.ArrayList<Location> all = new java.util.ArrayList<>(burstL);
            java.util.Collections.sort(all, (a, b) -> Float.compare(a.hasAccuracy() ? a.getAccuracy() : 999, b.hasAccuracy() ? b.getAccuracy() : 999));
            for (int i = 0; i < Math.min(2, all.size()); i++) if (all.get(i).getAccuracy() <= 60) g.add(all.get(i));
        }
        if (g.isEmpty()) { Diag.log(this, "정밀 측정: 쓸 만한 위치 없음"); return; }
        double[] la = new double[g.size()], lo = new double[g.size()], ac = new double[g.size()];
        for (int i = 0; i < g.size(); i++) { la[i] = g.get(i).getLatitude(); lo[i] = g.get(i).getLongitude(); ac[i] = g.get(i).getAccuracy(); }
        java.util.Arrays.sort(la); java.util.Arrays.sort(lo); java.util.Arrays.sort(ac);
        double mLa = la[la.length / 2], mLo = lo[lo.length / 2], mAc = ac[ac.length / 2];
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("k", "a").put("a", Math.round(mLa * 1e6) / 1e6).put("o", Math.round(mLo * 1e6) / 1e6).put("c", Math.round(mAc)).put("n", g.size()).put("t", System.currentTimeMillis());
            Location e = swGood;
            if (e != null && System.currentTimeMillis() - e.getTime() < 6 * 60_000 && Home.dist(e.getLatitude(), e.getLongitude(), mLa, mLo) <= 120)
                o.put("ea", Math.round(e.getLatitude() * 1e6) / 1e6).put("eo", Math.round(e.getLongitude() * 1e6) / 1e6);
            org.json.JSONArray w = new org.json.JSONArray();
            try {
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                java.util.List<android.net.wifi.ScanResult> sr = wm == null ? null : wm.getScanResults();
                if (sr != null) {
                    java.util.Collections.sort(sr, (a, b) -> b.level - a.level);
                    java.util.HashSet<String> seen = new java.util.HashSet<>();
                    long nowEl = SystemClock.elapsedRealtime() * 1000;
                    for (android.net.wifi.ScanResult x : sr) {
                        String id = x.SSID == null ? "" : x.SSID.replace("\"", "").trim();
                        if (id.isEmpty() || seen.contains(id) || x.level < -85) continue;
                        if (nowEl - x.timestamp > 10 * 60_000_000L) continue;   // 10분 넘은 검색 결과는 뺌
                        seen.add(id);
                        w.put(id);
                        if (w.length() >= 12) break;
                    }
                }
            } catch (Exception ignored) {}
            if (w.length() > 0) o.put("w", w);
            Store.append(this, Store.TRIP_LOG, o.toString());
            Diag.log(this, String.format(Locale.US, "정밀 측정: %d개 위치, 오차 %.0fm%s, 와이파이 %d개", g.size(), mAc, o.has("ea") ? ", 입구 있음" : "", w.length()));
        } catch (Exception ignored) {}
    }

    private void tripAdapt(SharedPreferences sp, Location l, long t) {
        double lat = l.getLatitude(), lng = l.getLongitude();
        float acc = l.hasAccuracy() ? l.getAccuracy() : 999, spd = l.hasSpeed() ? l.getSpeed() : -1;
        // 해외 도착은 절전 위치(정확도 낮음)로도 알 수 있음
        if (!sp.getBoolean("tripAbroad", false) && acc <= 3000 && !Diag.inKorea(lat, lng)) {
            sp.edit().putBoolean("tripAbroad", true).apply();
            Diag.log(this, "해외 위치 확인 → 머문 곳 모으기 시작, 귀국 시 공항에서 여행 종료를 물어봄");
        }
        // 한자리 머묾
        if (acc <= 150) {
            if (stillLat > 900 || Home.dist(stillLat, stillLng, lat, lng) > 150) { stillLat = lat; stillLng = lng; stillT = t; }
        }
        // 동선을 켠 뒤 숙소에서 300m 넘게 나갔다가 돌아와야 '도착'으로 봄 (숙소에서 켜고 나서는 길에 꺼지지 않게)
        if (sp.getBoolean("routeOn", false) && !sp.getBoolean("rtAway", false)) {
            if (nearHotel(sp, lat, lng, 300)) { awayN = 0; awayT = 0; }
            else if (acc <= 50) {
                if (awayN == 0) awayT = t;
                awayN++;
                if (awayN >= 2 && t - awayT >= 3 * 60_000) { sp.edit().putBoolean("rtAway", true).apply(); awayN = 0; Diag.log(this, "동선: 숙소에서 나섬 확인(3분 넘게 300m 밖)"); }
            }
        } else { awayN = 0; awayT = 0; }
        // 동선 기록을 켠 채 숙소에 와서 15분 넘게 있으면 자동으로 끔
        //  - 숙소 둘레(150m, 위치가 흐리면 오차만큼 넓혀 최대 250m)에 처음 들어온 때부터 셈
        //  - 실내에서 위치가 한두 번 튀어도 이어서 셈: 300m 밖 위치가 두 번 연달아 잡혀야 처음부터 다시
        boolean hotelDone = false;
        if (sp.getBoolean("routeOn", false) && sp.getBoolean("rtAway", false) && acc <= 200) {
            float r = Math.min(250f, Math.max(150f, acc));
            if (nearHotel(sp, lat, lng, r)) { if (hotelInT == 0 || hotelInT < sp.getLong("routeAt", 0)) { hotelInT = t; Diag.log(this, "동선: 숙소 둘레에 들어옴 → 15분 뒤 자동 끔"); } hotelOutN = 0; }
            else if (!nearHotel(sp, lat, lng, 300)) { if (++hotelOutN >= 2) hotelInT = 0; }
            hotelDone = hotelInT > 0 && t - hotelInT >= 15 * 60_000;
        } else if (!sp.getBoolean("routeOn", false)) { hotelInT = 0; hotelOutN = 0; }
        if (hotelDone) {
            hotelInT = 0; hotelOutN = 0;
            sp.edit().putBoolean("routeOn", false).apply();
            Store.tripQ(this, "routeoff", t);
            routeNotice("🏨 숙소에 도착해 동선 기록을 껐어요", "내일 다시 다닐 때 앱이나 알림에서 동선 기록을 켜 주세요.", Store.N_SEE + 21);
            Diag.log(this, "숙소 도착 → 동선 기록 자동 끔");
            PlaceWidget.update(this);
            tripRate = "";
        }
        // 아침: 이번 여행에서 동선을 쓴 적이 있고, 숙소에서 5시간 넘게 지낸 뒤 숙소를 나서면 '오늘도 동선 기록할까요?' 한 번 물음
        if (!sp.getBoolean("routeOn", false) && sp.getBoolean("rtUsed", false) && sp.getBoolean("rtMorning", true) && acc <= 100) {
            if (nearHotel(sp, lat, lng, 150)) {
                outN = 0; outT = 0;
                if (!sp.getBoolean("rtAtHotel", false)) sp.edit().putBoolean("rtAtHotel", true).putLong("rtHotelT", t).apply();
            } else if (sp.getBoolean("rtAtHotel", false) && !nearHotel(sp, lat, lng, 300) && acc <= 100) {   // 동선이 꺼져 있을 땐 절전 위치라 오차 100m까지
                if (outN == 0) outT = t;
                outN++;
                if (outN >= 2 && t - outT >= 3 * 60_000) {
                    boolean night = outT - sp.getLong("rtHotelT", outT) >= 5 * 3600_000L;
                    sp.edit().putBoolean("rtAtHotel", false).apply();
                    outN = 0; outT = 0;
                    Diag.log(this, "숙소에서 나섬 확인(3분 넘게 300m 밖)" + (night ? " → 아침 동선 알림" : ""));
                    if (night) morningNotice();
                }
            }
        }
        // 배웅·마중: 공항에서 자동 시작했는데 해외에 안 가고 공항에서 5km 넘게 떠남(비행기 속도 아님)이 8분 넘게 이어지면 한 번 물음
        if (sp.getBoolean("tripAutoOn", false) && !sp.getBoolean("tripAbroad", false) && !sp.getBoolean("tripSeeAsked", false)
            && sp.contains("tripAirLat") && t - sp.getLong("tripOnAt", t) > 30 * 60_000 && acc <= 500) {
            float far = Home.dist(sp.getFloat("tripAirLat", 0), sp.getFloat("tripAirLng", 0), lat, lng);
            if (far > 5000 && spd < 60) {
                if (seeFar == 0) seeFarT = t;
                seeFar++;
                if (seeFar >= 2 && t - seeFarT >= 8 * 60_000) { sp.edit().putBoolean("tripSeeAsked", true).apply(); seeNotice(); }
            } else if (spd >= 60) { seeFar = 0; }   // 비행기
        }
        String want = tripRateWant(sp, t);
        if (!want.equals(tripRate) && "trip".equals(mode) && cb != null) {
            tripRate = want;
            try {
                fused.removeLocationUpdates(cb);
                fused.requestLocationUpdates(tripReq(want), cb, Looper.getMainLooper());
                Diag.log(this, "여행 위치 간격 → " + want);
            } catch (Exception ignored) {}
            try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_SERVICE, buildNotification()); } catch (Exception ignored) {}
        }
    }

    private void seeNotice() {
        try {
            Intent d = new Intent(this, TrackService.class).setAction(A_TRIP_STOP).putExtra("w", true).putExtra("discard", true);
            PendingIntent del = PendingIntent.getService(this, 131, d, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String txt = "공항에서 여행 기록을 시작했는데 해외에 가지 않고 공항을 떠나셨어요. 배웅·마중이었다면 '여행 지우기'를 누르세요.";
            Notification n = new NotificationCompat.Builder(this, Store.CH_ASK)
                .setSmallIcon(R.drawable.ic_stat_pb).setColor(0xFF1F4D3A)
                .setContentTitle("✈️ 배웅·마중이었나요?").setContentText(txt)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                .setContentIntent(Store.openApp(this, "open:trip", 132))
                .addAction(0, "여행 지우기", del)
                .addAction(0, "그대로 두기", svc(A_SEE_KEEP, 133)).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_SEE, n);
            Diag.log(this, "공항 떠남(해외 안 감) → 배웅·마중인지 물음");
        } catch (Exception ignored) {}
    }

    /* ---------- 자동 종료 ----------
       걷기·조깅: 50m 안에 30분 → 묻기, 40분 → 자동 종료 / 자전거 35분·45분
       등산·트레킹: 멈춤으로는 끝내지 않음(정상 휴식·식사·산장). 하루 넘게 멈추면 묻기만
       모든 종류: 차를 탐(걷기 시속 25km·자전거 45km 넘게 3분 또는 2km) → 마지막으로 걸은 때로 / 집 100m 안 3분 → 도착한 때로
       등산·트레킹: 출발지에서 1km 넘게 갔다가 출발지 200m 안으로 돌아와 10분 → 돌아온 때로
       끝 시각을 실제로 멈춘 때로 되돌림(그 뒤 점은 앱이 저장할 때 잘라 냄: "cut") */
    private Location anchor, startLoc;
    private long anchorT, vehSince, lastSlowT, backAt, homeSince;
    private float anchorDist, slowDist, backDist, homeDist0, maxFromStart, maxHome;
    private boolean asked, recSlow;
    private double vehLat, vehLng;
    private final java.util.ArrayDeque<double[]> tw = new java.util.ArrayDeque<>();   // 여행 점: lat,lng,t,높이,속도,차량

    private void resetAuto() {
        anchor = null; startLoc = null; asked = false;
        vehSince = 0; lastSlowT = 0; backAt = 0; homeSince = 0;
        maxFromStart = 0; maxHome = 0; slowDist = 0;
        cancelAuto();
    }

    private void autoCheck(Location l, SharedPreferences sp, long t) {
        String type = sp.getString("recType", "walk");
        boolean trek = "trek".equals(type), bike = "bike".equals(type);
        float dNow = sp.getFloat("recDist", 0);
        if (lastSlowT == 0) { lastSlowT = t; slowDist = dNow; }
        if (startLoc == null) startLoc = l;
        float fs = startLoc.distanceTo(l);
        if (fs > maxFromStart) maxFromStart = fs;

        // 1) 차를 탐
        float spd = l.hasSpeed() ? l.getSpeed() : -1, thr = bike ? 12.5f : 6.94f;
        if (spd > thr) {
            if (vehSince == 0) { vehSince = t; vehLat = l.getLatitude(); vehLng = l.getLongitude(); }
            if (t - vehSince >= 180_000 || Home.dist(vehLat, vehLng, l.getLatitude(), l.getLongitude()) >= 2000) {
                autoEnd(lastSlowT, slowDist, "차로 이동하는 것 같아");
                return;
            }
        } else if (spd >= 0 && spd < thr / 2) {
            vehSince = 0;
            lastSlowT = t;
            slowDist = dNow;
        }

        // 2) 집 도착 (집에서 300m 넘게 갔다가 돌아왔을 때만)
        float hd = Home.nearest(this, l.getLatitude(), l.getLongitude());
        if (hd >= 0) {
            if (hd > maxHome) maxHome = hd;
            if (maxHome > 300 && hd < 100) {
                if (homeSince == 0) { homeSince = t; homeDist0 = dNow; }
                else if (t - homeSince >= 180_000) { autoEnd(homeSince, homeDist0, "집에 도착해"); return; }
            } else homeSince = 0;
        }

        // 3) 등산·트레킹: 출발지로 돌아와 머묾
        if (trek) {
            if (maxFromStart > 1000 && fs < 200) {
                if (backAt == 0) { backAt = t; backDist = dNow; }
                else if (t - backAt >= 600_000) { autoEnd(backAt, backDist, "출발지로 돌아와"); return; }
            } else if (fs >= 250) backAt = 0;
        }

        // 4) 오래 멈춤
        if (anchor == null || anchor.distanceTo(l) > 50) {
            anchor = l; anchorT = t; anchorDist = dNow;
            if (asked) cancelAuto();
            asked = false;
            if (recSlow) setRecRate(false);
            return;
        }
        long still = t - anchorT;
        long askMs = trek ? 24 * 3600_000L : (bike ? 35 : 30) * 60_000L;   // 걷기·조깅 30분, 자전거 35분에 묻고
        long endMs = trek ? -1 : (bike ? 45 : 40) * 60_000L;                // 40분·45분이면 멈춘 때로 마침
        if (still >= 10 * 60_000 && !recSlow) setRecRate(true);   // 멈춘 동안 배터리 아끼기
        if (endMs > 0 && still >= endMs) { autoEnd(anchorT, anchorDist, (still / 60_000) + "분 넘게 멈춰"); return; }
        if (still >= askMs && !asked) {
            asked = true;
            Store.p(this).edit().putString("wAsk", "stop")
                .putString("wAskTxt", Store.typeName(type) + (trek ? " · 하루 넘게 거의 멈춰 있어요\n마칠까요?" : " · " + (still / 60_000) + "분째 멈춰 있어요\n마칠까요?"))
                .putString("wAskShort", (trek ? "하루 넘게" : (still / 60_000) + "분째") + "\n멈춤\n마칠까요?")
                .putLong("wAskEnd", anchorT).putFloat("wAskDist", anchorDist).commit();
            RecWidget.update(this);
            askNotice(Store.typeName(type) + (trek ? " · 하루 넘게 거의 움직이지 않았어요" : " · " + (still / 60_000) + "분째 멈춰 있어요"),
                trek ? "산행을 마쳤으면 '마치기'를 누르세요." : "쉬는 중이면 '계속'을 누르세요. 대답이 없으면 " + (endMs / 60_000) + "분에 멈춘 때로 마칩니다.");
        }
    }

    /** 멈춘 동안은 위치를 20초마다만 받음 (움직이면 다시 1초) */
    private void setRecRate(boolean slow) {
        if (!"rec".equals(mode) || cb == null) return;
        recSlow = slow;
        try {
            fused.removeLocationUpdates(cb);
            LocationRequest req = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, slow ? 20_000 : recMs())
                .setMinUpdateIntervalMillis(slow ? 10_000 : recMs()).build();
            fused.requestLocationUpdates(req, cb, Looper.getMainLooper());
        } catch (Exception ignored) {}
    }

    /** 자동 종료: endT 까지로 저장 (그 뒤 점은 앱이 잘라 냄) */
    private void autoEnd(long endT, float distAt, String why) {
        SharedPreferences sp = Store.p(this);
        if (!sp.getBoolean("recOn", false)) return;
        long now = System.currentTimeMillis();
        boolean running = sp.getBoolean("recRunning", false);
        long acc = sp.getLong("recAcc", 0) + (running ? Math.max(0, endT - sp.getLong("recSeg", endT)) : 0);
        String type = sp.getString("recType", "walk");
        int steps = sp.getInt("recSteps", 0);
        boolean tooShort = distAt < 20;
        if (tooShort) {
            Store.clear(this, Store.REC_LOG);
        } else {
            Store.append(this, Store.REC_LOG, "{\"k\":\"stop\",\"t\":" + endT + ",\"steps\":" + steps + ",\"cut\":1}");
            Store.park(this, now);
        }
        sp.edit().putBoolean("recOn", false).putBoolean("recRunning", false).putLong("autoCool", now + 30 * 60_000L).commit();
        Diag.log(this, "자동 종료(" + why + "): " + Store.typeName(type) + " " + Store.km(distAt));
        cancelAuto();
        recSlow = false;
        if (Store.ntf(this, "ex")) try {
            Notification n = new NotificationCompat.Builder(this, Store.CH_REC)
                .setSmallIcon(R.drawable.ic_stat_pb).setColor(0xFF1F4D3A)
                .setContentTitle(Store.typeName(type) + " 기록을 자동으로 마쳤어요")
                .setContentText(tooShort ? "이동 거리가 20m가 안 되어 저장하지 않았어요." : why + " 마쳤어요 · " + Store.km(distAt) + " · " + Store.dur(acc))
                .setStyle(new NotificationCompat.BigTextStyle().bigText(tooShort ? "이동 거리가 20m가 안 되어 저장하지 않았어요."
                    : why + " 실제로 멈춘 때로 마쳤어요.\n" + Store.km(distAt) + " · " + Store.dur(acc) + "\n앱을 열면 기록 목록에 저장돼요."))
                .setAutoCancel(true).setTimeoutAfter(60 * 60_000L)
                .setContentIntent(Store.openApp(this, "open:rec", 107)).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_DONE, n);
        } catch (Exception ignored) {}
        try { startService(new Intent(this, TrackService.class).setAction(A_SYNC)); } catch (Exception ignored) {}
    }

    private void askNotice(String title, String text) {
        if (!Store.ntf(this, "ex")) return;
        try {
            Intent e = new Intent(this, TrackService.class).setAction(A_AUTO_END).putExtra("end", anchorT).putExtra("dist", anchorDist);
            PendingIntent endPI = PendingIntent.getService(this, 121, e, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new NotificationCompat.Builder(this, Store.CH_ASK)
                .setSmallIcon(R.drawable.ic_stat_pb).setColor(0xFF1F4D3A)
                .setContentTitle(title).setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                .setContentIntent(Store.openApp(this, "open:rec", 120))
                .addAction(0, "계속", svc(A_AUTO_KEEP, 122))
                .addAction(0, "마치기", endPI).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_AUTO, n);
        } catch (Exception ignored) {}
    }

    /** 알림과 위젯의 질문을 함께 지움 (어디서 눌러도, 다시 움직여도) */
    private void cancelAuto() {
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(Store.N_AUTO); } catch (Exception ignored) {}
        SharedPreferences sp = Store.p(this);
        if (!sp.getString("wAsk", "").isEmpty()) {
            sp.edit().remove("wAsk").remove("wAskTxt").remove("wAskShort").remove("wAskEnd").remove("wAskDist").commit();
            RecWidget.update(this);
        }
    }

    /* 여행 중 산행 자동 시작: 최근 20분 동안 차 없이 걸으며(시속 9km 미만) 800m 넘게 움직이고 300m 넘게 멀어졌으며
       오르막이 80m 넘게 이어지면 → 20분 전부터 산행 기록으로 시작하고 '산행이 맞나요?'를 물음 */
    private void checkTrekStart(long t) {
        java.util.List<double[]> w = new java.util.ArrayList<>();
        for (double[] q : tw) if (q[2] >= t - 20 * 60_000) w.add(q);
        if (w.size() < 8 || w.get(w.size() - 1)[2] - w.get(0)[2] < 14 * 60_000) return;
        double path = 0;
        java.util.List<Double> hs = new java.util.ArrayList<>();
        for (int i = 0; i < w.size(); i++) {
            double[] q = w.get(i);
            if (q[5] > 0 || q[4] > 2.5) return;
            if (i > 0) path += Home.dist(w.get(i - 1)[0], w.get(i - 1)[1], q[0], q[1]);
            if (!Double.isNaN(q[3])) hs.add(q[3]);
        }
        double net = Home.dist(w.get(0)[0], w.get(0)[1], w.get(w.size() - 1)[0], w.get(w.size() - 1)[1]);
        if (path < 800 || net < 300 || hs.size() < 6) return;
        double h0 = med(hs.subList(0, 3)), h1 = med(hs.subList(hs.size() - 3, hs.size()));
        if (h1 - h0 < 80) return;
        autoStartTrek(w, path);
    }

    private static double med(java.util.List<Double> a) {
        java.util.List<Double> b = new java.util.ArrayList<>(a);
        java.util.Collections.sort(b);
        return b.get(b.size() / 2);
    }

    private void autoStartTrek(java.util.List<double[]> w, double path) {
        long t0 = (long) w.get(0)[2];
        Store.clear(this, Store.REC_LOG);
        Store.append(this, Store.REC_LOG, "{\"k\":\"start\",\"t\":" + t0 + ",\"type\":\"trek\",\"w\":1,\"auto\":1}");
        for (double[] q : w)
            Store.append(this, Store.REC_LOG, String.format(Locale.US, "{\"k\":\"p\",\"a\":%.6f,\"o\":%.6f,\"c\":20,\"t\":%d", q[0], q[1], (long) q[2])
                + (Double.isNaN(q[3]) ? "" : String.format(Locale.US, ",\"h\":%.1f", q[3])) + "}");
        Store.p(this).edit().putBoolean("recOn", true).putBoolean("recRunning", true).putString("recType", "trek")
            .putLong("recStart", t0).putLong("recAcc", 0).putLong("recSeg", t0)
            .putFloat("recDist", (float) path).putInt("recSteps", 0).putInt("recStepsAcc", 0).commit();
        lastRec = null;
        stepBase = -1;
        resetAuto();
        Location s0 = new Location("trip");
        s0.setLatitude(w.get(0)[0]); s0.setLongitude(w.get(0)[1]); s0.setTime(t0);
        startLoc = s0;
        tw.clear();
        Diag.log(this, "여행 중 산행 자동 시작 (" + Store.km(path) + ", 오르막 이어짐)");
        Store.p(this).edit().putString("wAsk", "trek").putString("wAskTxt", "⛰️ 산행 기록을 시작했어요\n산행이 맞나요?")
            .putString("wAskShort", "⛰️ 산행\n기록 시작\n맞나요?").commit();
        RecWidget.update(this);
        if (Store.ntf(this, "ex")) try {
            String txt = "걸어서 오르막이 이어져 " + new java.text.SimpleDateFormat("H:mm", Locale.KOREA).format(new java.util.Date(t0))
                + "부터 산행으로 기록하고 있어요. 산행이 아니면 '아니에요'를 누르면 기록을 지웁니다.";
            Notification n = new NotificationCompat.Builder(this, Store.CH_ASK)
                .setSmallIcon(R.drawable.ic_stat_pb).setColor(0xFF1F4D3A)
                .setContentTitle("⛰️ 산행 기록을 시작했어요").setContentText("산행이 맞나요?")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(txt))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                .setContentIntent(Store.openApp(this, "open:rec", 123))
                .addAction(0, "맞아요", svc(A_AUTO_OK, 124))
                .addAction(0, "아니에요 · 기록 지우기", svc(A_AUTO_DEL, 125)).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_AUTO, n);
        } catch (Exception ignored) {}
        try { startService(new Intent(this, TrackService.class).setAction(A_SYNC)); } catch (Exception ignored) {}
    }

    /* ---------- 알림 ---------- */

    private PendingIntent svc(String action, int req) {
        Intent i = new Intent(this, TrackService.class).setAction(action);
        return PendingIntent.getService(this, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        SharedPreferences sp = Store.p(this);
        boolean recOn = sp.getBoolean("recOn", false), running = sp.getBoolean("recRunning", false);
        boolean trip = sp.getBoolean("tripSvc", false);
        NotificationCompat.Builder b;
        if (recOn) {
            String name = Store.typeName(sp.getString("recType", "walk"));
            long acc = sp.getLong("recAcc", 0), seg = sp.getLong("recSeg", System.currentTimeMillis());
            long el = acc + (running ? System.currentTimeMillis() - seg : 0);
            String dist = Store.km(sp.getFloat("recDist", 0));
            int steps = sp.getInt("recSteps", 0);
            String body = dist + (steps > 0 ? " · " + String.format(Locale.US, "%,d", steps) + "걸음" : "") + (trip ? " · 여행 기록도 함께" : "");
            b = new NotificationCompat.Builder(this, Store.CH_REC)
                .setContentTitle(name + (running ? " 기록 중" : " 일시정지 · " + Store.dur(el)))
                .setContentText(body)
                .setContentIntent(Store.openApp(this, "open:rec", 101));
            if (running) {
                b.setUsesChronometer(true).setWhen(System.currentTimeMillis() - el).setShowWhen(true);
                b.addAction(0, "일시정지", svc(A_REC_PAUSE, 102));
            } else {
                b.setShowWhen(false);
                b.addAction(0, "계속", svc(A_REC_RESUME, 103));
            }
            b.addAction(0, "종료·저장", Store.openApp(this, "rec:stop", 104));
        } else {
            boolean rt = Store.p(this).getBoolean("routeOn", false);
            b = new NotificationCompat.Builder(this, Store.CH_TRIP)
                .setContentTitle(rt ? "🛤 동선 기록 중 (" + (Store.p(this).getBoolean("routeFine", false) ? "정밀" : "보통") + ")" : "✈️ 여행 기록 중")
                .setContentText(rt ? "다닌 길을 촘촘히 기록하고 있어요. 숙소에 오면 자동으로 꺼져요." : "머문 곳을 모으고 있어요. 앱을 열면 정리돼요.")
                .setShowWhen(false)
                .setContentIntent(Store.openApp(this, "open:trip", 105));
            if (rt) b.addAction(0, "동선 끄기", svc(A_ROUTE_OFF, 107));
            b.addAction(0, "여행 마치기", Store.openApp(this, "tripendask", 106));   // 주머니 속 잘못 누름 방지: 앱에서 한 번 더 물음
        }
        return b.setSmallIcon(R.drawable.ic_stat_pb)
            .setColor(0xFF1F4D3A)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build();
    }

    /** 위젯으로 끝냈을 때: 결과를 알림으로 잠깐 보여 줌 */
    private void doneNotice(String type, float dist, long acc, int steps, boolean tooShort) {
        try {
            String body = Store.km(dist) + " · " + Store.dur(acc) + (steps > 0 ? " · " + String.format(Locale.US, "%,d", steps) + "걸음" : "")
                + (tooShort ? "\n이동 거리가 20m가 안 되어 저장하지 않았어요." : "\n앱을 열면 기록 목록에 저장돼요.");
            Notification n = new NotificationCompat.Builder(this, Store.CH_REC)
                .setSmallIcon(R.drawable.ic_stat_pb)
                .setColor(0xFF1F4D3A)
                .setContentTitle(Store.typeName(type) + (tooShort ? " 기록을 끝냈어요 (저장 안 함)" : " 기록을 끝냈어요"))
                .setContentText(tooShort ? "이동 거리가 20m가 안 되어 저장하지 않았어요." : Store.km(dist) + " · " + Store.dur(acc) + " · 앱을 열면 저장")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setTimeoutAfter(30 * 60_000L)
                .setContentIntent(Store.openApp(this, "open:rec", 107))
                .build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(Store.N_DONE, n);
        } catch (Exception e) {
            Diag.log(this, "끝냄 알림 실패: " + e.getMessage());
        }
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
    }

    @Override
    public void onDestroy() {
        stopLocation();
        stepSensor(false);
        baroSensor(false);
        super.onDestroy();
    }
}
