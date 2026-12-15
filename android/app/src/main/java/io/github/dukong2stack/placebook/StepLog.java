package io.github.dukong2stack.placebook;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 하루 걸음 수 기록 (앱을 켜지 않아도).
 *  - 폰의 만보기 센서(TYPE_STEP_COUNTER)는 '폰을 켠 뒤 누적 걸음'만 알려 줌.
 *  - 그래서 약 1시간마다(그리고 앱을 열 때) 값을 읽어, 지난번 값과의 차이를 그날 걸음에 더함.
 *  - 읽은 사이에 자정이 끼면 시간 비율로 나눔. 폰을 다시 켜서 값이 줄면 그 값 전체를 새 걸음으로 봄.
 *  - 폰이 꺼지기 직전(ACTION_SHUTDOWN)에도 한 번 읽어, 다시 켤 때 0으로 돌아가며 빠지는 걸음을 줄임.
 *  - 날짜별 값은 15일치만 남김.
 */
public class StepLog {
    static final String P = "steplog";

    static SharedPreferences sp(Context c) { return c.getSharedPreferences(P, Context.MODE_PRIVATE); }

    static String day(long t) { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(t)); }

    static long dayStart(long t) {
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(t);
        k.set(Calendar.HOUR_OF_DAY, 0); k.set(Calendar.MINUTE, 0); k.set(Calendar.SECOND, 0); k.set(Calendar.MILLISECOND, 0);
        return k.getTimeInMillis();
    }

    static boolean allowed(Context c) {
        if (Build.VERSION.SDK_INT >= 29 && c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return false;
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        return sm != null && sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null;
    }

    static synchronized void add(Context c, float value, long now) {
        SharedPreferences s = sp(c);
        float last = s.getFloat("last", -1f);
        long lt = s.getLong("lastT", 0L);
        long boot = now - SystemClock.elapsedRealtime();
        long lastBoot = s.getLong("boot", 0L);
        float delta;
        if (last < 0) {
            // 처음 읽음: 폰을 오늘 켰다면 켠 뒤 걸음을 오늘로, 아니면 지금부터 셈
            delta = boot >= dayStart(now) ? value : 0;
            lt = Math.max(boot, dayStart(now));
            if (!s.contains("since")) s.edit().putString("since", day(now)).apply();
        } else if (value < last || Math.abs(boot - lastBoot) > 120000) {
            delta = value;                       // 폰을 다시 켬
            lt = Math.max(boot, lt);
        } else {
            delta = value - last;
        }
        SharedPreferences.Editor e = s.edit();
        if (delta > 0 && delta < 150000) {
            String dn = day(now);
            if (lt > 0 && lt < dayStart(now)) {
                long mid = dayStart(now);
                double f = (double) (now - mid) / Math.max(1, now - lt);
                int today = (int) Math.round(delta * Math.min(1, f));
                e.putInt("d" + dn, s.getInt("d" + dn, 0) + today);
                String dp = day(mid - 1);
                e.putInt("d" + dp, s.getInt("d" + dp, 0) + Math.round(delta) - today);
            } else {
                e.putInt("d" + dn, s.getInt("d" + dn, 0) + Math.round(delta));
            }
        }
        e.putFloat("last", value).putLong("lastT", now).putLong("boot", boot);
        long cut = dayStart(now) - 15L * 86400000L;
        for (String k : s.getAll().keySet()) {
            if (k.startsWith("d2")) {
                try {
                    Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(k.substring(1));
                    if (d != null && d.getTime() < cut) e.remove(k);
                } catch (Exception ignored) {}
            }
        }
        e.apply();
    }

    /** 센서 값을 한 번 읽어 기록한 뒤 done 실행 (최대 4초 기다림) */
    static void sample(Context c, Runnable done) {
        final Context ac = c.getApplicationContext();
        if (!allowed(ac)) { if (done != null) done.run(); return; }
        final SensorManager sm = (SensorManager) ac.getSystemService(Context.SENSOR_SERVICE);
        final Sensor sn = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] fin = { false };
        final SensorEventListener[] L = new SensorEventListener[1];
        final Runnable end = () -> {
            if (fin[0]) return;
            fin[0] = true;
            try { sm.unregisterListener(L[0]); } catch (Exception ignored) {}
            if (done != null) done.run();
        };
        L[0] = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent ev) {
                if (fin[0]) return;
                add(ac, ev.values[0], System.currentTimeMillis());
                h.post(end);
            }
            @Override public void onAccuracyChanged(Sensor s, int a) {}
        };
        try {
            sm.registerListener(L[0], sn, SensorManager.SENSOR_DELAY_NORMAL, 0, h);
        } catch (Exception e) { end.run(); return; }
        h.postDelayed(end, 4000);
    }

    /** 약 1시간마다 읽도록 예약 (정확한 시각은 필요 없음, 배터리 절약) */
    static void schedule(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getBroadcast(c, 7301, new Intent(c, Alarm.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 15 * 60000L,
                AlarmManager.INTERVAL_HOUR, pi);
        } catch (Exception ignored) {}
    }

    /* 약 1시간마다, 그리고 폰이 꺼지기 직전(폰을 다시 켜면 센서 값이 0부터 시작하므로 그 전에 한 번 더 읽어 둠) */
    public static class Alarm extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            final PendingResult pr = goAsync();
            final boolean off = i != null && i.getAction() != null && i.getAction().contains("SHUTDOWN") || (i != null && i.getAction() != null && i.getAction().contains("POWEROFF"));
            sample(c, off ? pr::finish : () -> Home.check(c, pr::finish));
        }
    }
}
