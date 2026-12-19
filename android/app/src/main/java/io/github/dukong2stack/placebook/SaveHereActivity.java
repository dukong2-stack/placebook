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
 *  - [고쳐서 저장] 상호·주소가 채워진 장소 추가 창을 앱에서 엶
 * 찾은 상호가 없거나 오래됐으면(15분) 창 없이 바로 앱의 장소 추가 창을 엶.
 */
public class SaveHereActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        SharedPreferences sp = Store.p(this);
        boolean fresh = !sp.getString("hIsPlace", "").isEmpty() && sp.getFloat("hLat", 0) != 0
            && System.currentTimeMillis() - sp.getLong("hAt", 0) < 15 * 60_000L;
        if (!fresh) { openForm(); return; }

        final String name = sp.getString("hName", ""), addr = sp.getString("hAddr", ""), sub = sp.getString("hCat", "");
        final String kind = sp.getString("hKind", "etc");
        String[] cat = catOf(sp, kind);   // {id, emoji, 이름}
        final String catId = cat[0];
        String msg = cat[1] + " " + cat[2] + (sub.isEmpty() || sub.equals(cat[2]) ? "" : " · " + sub)
            + (addr.isEmpty() ? "" : "\n" + addr)
            + (sp.getBoolean("tripOn", false) ? "\n\n여행 중이라 이 여행에도 담깁니다." : "");
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("‘" + name + "’ 저장할까요?")
            .setMessage(msg)
            .setPositiveButton("저장", (x, w) -> { save(sp, name, addr, catId, sub); finish(); })
            .setNeutralButton("다른 곳·고치기", (x, w) -> openForm())
            .setNegativeButton("취소", (x, w) -> finish())
            .setOnCancelListener(x -> finish())
            .create();
        d.show();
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
