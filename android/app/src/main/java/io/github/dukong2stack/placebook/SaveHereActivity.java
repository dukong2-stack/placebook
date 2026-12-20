package io.github.dukong2stack.placebook;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 위젯 ＋ 버튼: 지금 있는 곳의 상호와 짐작한 분류를 작은 창으로 보여 주고
 *  - [저장] 앱을 열지 않고 내 장소에 저장(대기열 placeQ → 앱을 열 때 목록에 넣음. 여행 기간이면 여행에도 담김)
 *  - [고치기] 상호·주소가 채워진 장소 추가 창을 앱에서 엶
 * 찾은 상호가 없거나 오래됐으면(15분) 창 없이 바로 앱의 장소 추가 창을 엶.
 */
public class SaveHereActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        SharedPreferences sp = Store.p(this);
        // 2분 안에 찾은 결과면 바로 보여 주고, 아니면 지금 위치로 새로 찾은 뒤 보여 줌(위젯의 자동 갱신은 30분 간격이라 옛 상호일 수 있음)
        if (System.currentTimeMillis() - sp.getLong("hAt", 0) < 2 * 60_000L && !failed(sp)) { ask(sp); return; }
        waitDlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("지금 있는 곳 찾는 중…")
            .setMessage("잠시만 기다려 주세요")
            .setNegativeButton("취소", (x, w) -> finish())
            .setOnCancelListener(x -> finish())
            .show();
        final long t0 = System.currentTimeMillis();
        Here.refresh(this, true);
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                if (sp.getLong("hAt", 0) >= t0) { if (waitDlg != null) waitDlg.dismiss(); if (failed(sp)) openForm(); else ask(sp); return; }
                if (System.currentTimeMillis() - t0 > 12_000) { if (waitDlg != null) waitDlg.dismiss(); openForm(); return; }
                h.postDelayed(this, 300);
            }
        }, 300);
    }

    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    private AlertDialog waitDlg;

    /** 위치를 못 읽은 결과면 확인 창 대신 앱의 장소 추가 창으로 */
    private static boolean failed(SharedPreferences sp) {
        String n = sp.getString("hName", "");
        return sp.getFloat("hLat", 0) == 0 || n.isEmpty() || n.startsWith("위치") || n.equals("주변 상호 없음");
    }

    private void ask(SharedPreferences sp) {
        final boolean isPlace = !sp.getString("hIsPlace", "").isEmpty();
        final String name = sp.getString("hName", ""), addr = sp.getString("hAddr", ""), sub = sp.getString("hCat", "");
        final String kind = sp.getString("hKind", "etc");
        String[] cat = catOf(sp, isPlace ? kind : "etc");   // {id, emoji, 이름}
        final String catId = cat[0];
        String msg = cat[1] + " " + cat[2] + (sub.isEmpty() || sub.equals(cat[2]) ? "" : " · " + sub)
            + (addr.isEmpty() ? "" : "\n" + addr);
        if (!isPlace) msg = "주변에서 상호를 찾지 못해 주소로 저장합니다.\n" + msg;
        final boolean onTrip = sp.getBoolean("tripOn", false);

        // B안: 앱과 같은 남색 창에 글자색을 직접 정함(폰이 밝은/어두운 화면이어도 잘 보이게)
        //  버튼 한 줄: [✕ 취소] [✎ 고치기] [✓ 저장(주황, 넓게)], 높이 48dp, 사이 8dp
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(18), dp(18), dp(16));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF13223A);
        bg.setCornerRadius(dp(22));
        box.setBackground(bg);
        android.widget.TextView tt = new android.widget.TextView(this);
        tt.setText("‘" + name + "’ 저장할까요?");
        tt.setTextColor(0xFFFFFFFF);
        tt.setTextSize(17);
        tt.setMaxLines(2);
        tt.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        box.addView(tt);
        android.widget.TextView mt = new android.widget.TextView(this);
        mt.setText(msg);
        mt.setTextColor(0xFFB9CBE0);
        mt.setTextSize(14);
        mt.setLineSpacing(0, 1.2f);
        mt.setPadding(0, dp(8), 0, onTrip ? dp(2) : dp(16));
        box.addView(mt);
        if (onTrip) {
            android.widget.TextView tr = new android.widget.TextView(this);
            tr.setText("✈ 여행 중이라 이 여행에도 담깁니다");
            tr.setTextColor(0xFFFFC27A);
            tr.setTextSize(14);
            tr.setPadding(0, dp(2), 0, dp(16));
            box.addView(tr);
        }
        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        android.widget.Button no = btn("✕ 취소", false), fix = btn("✎ 고치기", false), yes = btn("✓ 저장", true);
        row.addView(no, new android.widget.LinearLayout.LayoutParams(0, dp(48), 1f));
        android.widget.LinearLayout.LayoutParams l2 = new android.widget.LinearLayout.LayoutParams(0, dp(48), 1.1f);
        l2.setMarginStart(dp(8));
        row.addView(fix, l2);
        android.widget.LinearLayout.LayoutParams l3 = new android.widget.LinearLayout.LayoutParams(0, dp(48), 1.4f);
        l3.setMarginStart(dp(8));
        row.addView(yes, l3);
        box.addView(row);
        final AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setView(box)
            .setOnCancelListener(x -> finish())
            .create();
        yes.setOnClickListener(x -> { d.dismiss(); save(sp, name, addr, catId, sub); finish(); });
        fix.setOnClickListener(x -> { d.dismiss(); openForm(); });
        no.setOnClickListener(x -> { d.dismiss(); finish(); });
        if (d.getWindow() != null) d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));   // 시스템 창 바탕을 없애고 남색 상자만
        d.show();
    }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** 둥근 버튼: 저장은 주황 그라데이션·흰 굵은 글씨, 나머지는 진한 회청색 채움·밝은 글씨 */
    private android.widget.Button btn(String t, boolean main) {
        android.widget.Button b = new android.widget.Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        android.graphics.drawable.GradientDrawable g;
        if (main) {
            g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[] { 0xFFFFB062, 0xFFE8862F });
            b.setTextColor(0xFFFFFFFF);
            b.setTextSize(16);
            b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } else {
            g = new android.graphics.drawable.GradientDrawable();
            g.setColor(0xFF24364F);
            b.setTextColor(0xFFDCE8F6);
            b.setTextSize(15);
            b.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        }
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        return b;
    }

    private void save(SharedPreferences sp, String name, String addr, String catId, String sub) {
        try {
            JSONArray q = new JSONArray(sp.getString("placeQ", "[]"));
            q.put(new JSONObject().put("n", name).put("a", addr).put("k", catId).put("s", sub)
                .put("lat", (double) sp.getFloat("hLat", 0)).put("lng", (double) sp.getFloat("hLng", 0))
                .put("t", System.currentTimeMillis()));
            sp.edit().putString("placeQ", q.toString()).apply();
            Toast.makeText(this, "‘" + name + "’을(를) 내 장소에 저장했어요", Toast.LENGTH_SHORT).show();
            PlacebookPlugin.ping("changed");   // 앱이 열려 있으면 바로 목록에 넣음
        } catch (Exception e) {
            openForm();
        }
    }

    private void openForm() {
        try { PlaceWidget.saveIntent(this, 490).send(); } catch (Exception ignored) {}
        finish();
        overridePendingTransition(0, 0);
    }

    /** 앱의 분류 목록(widgetData의 cats: [[id, emoji, 이름]])에서 짐작한 분류를 찾음. 없으면 기타 */
    static String[] catOf(SharedPreferences sp, String kind) {
        String[] fb = { "", "📍", "기타" };
        try {
            JSONArray cs = new JSONObject(sp.getString("wData", "{}")).optJSONArray("cats");
            if (cs == null) return new String[] { kind, "📍", kind.equals("food") ? "맛집" : kind.equals("cafe") ? "카페" : kind.equals("sight") ? "관광지" : "기타" };
            String[] etc = null;
            for (int i = 0; i < cs.length(); i++) {
                JSONArray c = cs.getJSONArray(i);
                String[] v = { c.optString(0), c.optString(1), c.optString(2) };
                if (v[0].equals(kind)) return v;
                if (v[0].equals("etc")) etc = v;
            }
            if (etc != null) return etc;
            if (cs.length() > 0) { JSONArray c = cs.getJSONArray(cs.length() - 1); return new String[] { c.optString(0), c.optString(1), c.optString(2) }; }
        } catch (Exception ignored) {}
        return fb;
    }
}
