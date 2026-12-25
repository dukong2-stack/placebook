package io.github.dukong2stack.placebook;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** 설정값, 위치 기록 파일, 알림 채널, 앱 열기 등 여러 곳에서 쓰는 도구 모음 */
final class Store {

    static final String PREFS = "pb";
    static final String REC_LOG = "rec.log";
    static final String TRIP_LOG = "trip.log";

    static final String CH_REC = "rec";
    static final String CH_TRIP = "trip";
    static final String CH_ASK = "ask_v2";
    static final String CH_PLAN = "plan";   // 진동을 분명히 넣으며 새 채널로 (채널 설정은 만든 뒤 못 바꿈)

    static final int N_SERVICE = 7;
    static final int N_ASK = 8;
    static final int N_RESTART = 9;
    static final int N_DONE = 10;
    static final int N_AUTO = 11;
    static final int N_SEE = 12;    // 배웅·마중이었나요?   // 자동 종료 확인 · 자동 시작한 산행 확인

    private Store() {}

    static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 설정 > 알림에서 끈 종류인지 (끈 것은 알림만 안 보냄, 기록·자동 시작은 그대로) */
    static boolean ntf(Context c, String key) {
        return p(c).getBoolean("ntf_" + key, true);
    }

    /* ---------- 위치 기록 파일 (한 줄에 JSON 하나) ---------- */

    static synchronized void append(Context c, String name, String line) {
        try (FileOutputStream out = new FileOutputStream(new File(c.getFilesDir(), name), true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    static synchronized void clear(Context c, String name) {
        File f = new File(c.getFilesDir(), name);
        if (f.exists()) f.delete();
    }

    /** 위젯에서 끝낸 기록: rec.log → recp-시각.log (앱을 열면 웹앱이 저장하고 지움) */
    static synchronized String park(Context c, long now) {
        File f = new File(c.getFilesDir(), REC_LOG);
        if (!f.exists()) return null;
        String name = "recp-" + now + ".log";
        return f.renameTo(new File(c.getFilesDir(), name)) ? name : null;
    }

    static synchronized String[] parked(Context c) {
        String[] n = c.getFilesDir().list((d, x) -> x.matches("recp-\\d+\\.log"));
        if (n == null) return new String[0];
        java.util.Arrays.sort(n);
        return n;
    }

    static boolean isParked(String name) {
        return name != null && name.matches("recp-\\d+\\.log");
    }

    static synchronized long size(Context c, String name) {
        File f = new File(c.getFilesDir(), name);
        return f.exists() ? f.length() : 0;
    }

    /** from 바이트 위치부터 최대 max 바이트까지 온전한 줄만 읽음. 반환: [다음 위치, 내용] */
    static synchronized Object[] read(Context c, String name, long from, int max) {
        File f = new File(c.getFilesDir(), name);
        if (!f.exists() || from >= f.length()) return new Object[] { Math.min(from, f.exists() ? f.length() : 0), "" };
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            long len = Math.min(max, f.length() - from);
            byte[] buf = new byte[(int) len];
            r.seek(from);
            r.readFully(buf);
            int end = buf.length;
            while (end > 0 && buf[end - 1] != '\n') end--;
            if (end == 0) return new Object[] { from, "" };
            return new Object[] { from + end, new String(buf, 0, end, StandardCharsets.UTF_8) };
        } catch (Exception e) {
            return new Object[] { from, "" };
        }
    }

    /* ---------- 알림·위젯·바로가기에서 넘어온 동작 ---------- */

    static void stashAction(Context c, Intent i) {
        if (i == null) return;
        String a = i.getStringExtra("pb_action");
        if (a == null || a.isEmpty()) {
            // 앱 아이콘으로 그냥 열었으면 남아 있던 동작은 버림
            if (Intent.ACTION_MAIN.equals(i.getAction())) p(c).edit().remove("action").remove("actionAt").apply();
            return;
        }
        p(c).edit().putString("action", a).putLong("actionAt", System.currentTimeMillis()).apply();
        i.removeExtra("pb_action");
    }

    static void forgetIfLauncher(Context c, Intent i) {
        if (i != null && Intent.ACTION_MAIN.equals(i.getAction())) p(c).edit().remove("action").remove("actionAt").apply();
    }

    static String takeAction(Context c) {
        SharedPreferences sp = p(c);
        String a = sp.getString("action", "");
        long at = sp.getLong("actionAt", 0);
        sp.edit().remove("action").remove("actionAt").apply();
        if (a == null || a.isEmpty() || System.currentTimeMillis() - at > 60_000L) return "";
        return a;
    }

    /** 앱 없이 한 여행 시작·마침을 앱이 열릴 때까지 쌓아 둠: [{a:start|startlocal|end, t}] */
    static synchronized void tripQ(Context c, String a, long t) {
        try {
            org.json.JSONArray q = new org.json.JSONArray(p(c).getString("tripQ", "[]"));
            q.put(new org.json.JSONObject().put("a", a).put("t", t));
            p(c).edit().putString("tripQ", q.toString()).commit();
        } catch (Exception ignored) {}
    }

    static boolean tripQPending(Context c) {
        return !"[]".equals(p(c).getString("tripQ", "[]"));
    }

    static synchronized String tripQTake(Context c) {
        String s = p(c).getString("tripQ", "[]");
        p(c).edit().putString("tripQ", "[]").commit();
        return s;
    }

    /** 여행 시작·마치기 버튼: 위치 권한이 있으면 앱을 열지 않고 서비스로 바로, 없으면 앱을 열어 권한부터 */
    /** 위젯 🛤: 동선 기록 켜기·끄기 (앱을 열지 않음) */
    static PendingIntent routePI(Context c, boolean on, int req) {
        if (!TrackService.hasFine(c)) return openApp(c, "open:trip", req);
        Intent i = new Intent(c, TrackService.class).setAction(on ? TrackService.A_ROUTE_ON : TrackService.A_ROUTE_OFF);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(c, req, i, fl) : PendingIntent.getService(c, req, i, fl);
    }

    static PendingIntent tripPI(Context c, boolean start, boolean local, int req) {
        if (!TrackService.hasFine(c)) return openApp(c, start ? (local ? "tripstartlocal" : "tripstart") : "tripend", req);
        Intent i = new Intent(c, TrackService.class).setAction(start ? TrackService.A_TRIP_START : TrackService.A_TRIP_STOP);
        i.putExtra("w", true).putExtra("local", local);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return Build.VERSION.SDK_INT >= 26 ? PendingIntent.getForegroundService(c, req, i, fl) : PendingIntent.getService(c, req, i, fl);
    }

    static PendingIntent openApp(Context c, String action, int req) {
        Intent i = new Intent(c, ActionActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (action != null) i.putExtra("pb_action", action);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /* ---------- 알림 채널 ---------- */

    static void channels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel rec = new NotificationChannel(CH_REC, "이동 기록", NotificationManager.IMPORTANCE_LOW);
        rec.setDescription("걷기·조깅 등 기록 중 표시와 일시정지·종료 버튼");
        rec.setShowBadge(false);
        NotificationChannel trip = new NotificationChannel(CH_TRIP, "여행 기록", NotificationManager.IMPORTANCE_LOW);
        trip.setDescription("여행 중 머문 곳을 모으고 있다는 표시");
        trip.setShowBadge(false);
        NotificationChannel ask = new NotificationChannel(CH_ASK, "여행 시작·종료 물어보기", NotificationManager.IMPORTANCE_HIGH);
        ask.setDescription("공항 도착·외박·귀가 때 여행 기록을 시작하거나 마칠지 물어봄 (소리·진동)");
        ask.enableVibration(true);
        ask.setVibrationPattern(new long[] { 0, 350, 200, 350 });
        ask.enableLights(true);
        ask.setLightColor(0xFF6FB6F5);
        try { nm.deleteNotificationChannel("ask"); } catch (Exception ignored) {}
        nm.createNotificationChannel(rec);
        nm.createNotificationChannel(trip);
        nm.createNotificationChannel(ask);
        NotificationChannel plan = new NotificationChannel(CH_PLAN, "여행 준비 알림", NotificationManager.IMPORTANCE_DEFAULT);
        plan.setDescription("출발 전 숙소·가고 싶은 곳 담기, 여행 중 확인할 곳 알림");
        nm.createNotificationChannel(plan);
    }

    static String typeName(String t) {
        if ("run".equals(t)) return "조깅";
        if ("trek".equals(t)) return "등산·트레킹";
        if ("bike".equals(t)) return "자전거";
        return "걷기";
    }

    /** 위젯 배경 진하기: 앱 설정(위젯 배경 진하기 %)을 0~255로. 기본 95% */
    static int widgetAlpha(Context c) {
        try {
            org.json.JSONObject d = new org.json.JSONObject(p(c).getString("wData", "{}"));
            int pc = Math.max(0, Math.min(100, d.optInt("wa", 95)));
            return Math.round(pc * 2.55f);
        } catch (Exception e) {
            return 242;
        }
    }

    static void widgetBg(Context c, android.widget.RemoteViews v, int res) {
        widgetBg(c, v, res, null, null);
    }

    /** 바탕 투명도 + 버튼 바탕은 바탕보다 30%p 진하게(최대 100%). 바탕이 50%보다 옅으면 흐린 글씨를 진한 글씨색으로 */
    static void widgetBg(Context c, android.widget.RemoteViews v, int res, int[] btnBg, int[] muText) {
        int a = widgetAlpha(c);
        v.setImageViewResource(R.id.w_bgimg, res);
        v.setInt(R.id.w_bgimg, "setImageAlpha", a);
        if (btnBg != null) for (int id : btnBg) v.setInt(id, "setImageAlpha", Math.min(255, a + 77));
        if (muText != null) {
            int col = c.getResources().getColor(a < 128 ? R.color.w_ink : R.color.w_mu, null);
            for (int id : muText) v.setTextColor(id, col);
        }
    }

    static String km(double m) {
        return String.format(java.util.Locale.US, "%.2fkm", m / 1000.0);
    }

    static String dur(long ms) {
        long s = Math.max(0, ms / 1000);
        return String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    /** 모든 위젯 다시 그리기 (버튼에 걸린 동작까지 새로) */
    static void allWidgets(Context c) {
        try { PlaceWidget.update(c); } catch (Exception ignored) {}
        try { RecWidget.update(c); } catch (Exception ignored) {}
        try { AddWidget.update(c); } catch (Exception ignored) {}
        try { TripWidget.update(c); } catch (Exception ignored) {}
        try { WalkWidget.update(c); } catch (Exception ignored) {}
    }
}
