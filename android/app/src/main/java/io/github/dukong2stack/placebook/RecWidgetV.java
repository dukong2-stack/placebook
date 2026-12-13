package io.github.dukong2stack.placebook;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

/** 홈 화면 세로 위젯(1칸 × 2~3줄). 내용과 버튼은 가로 위젯과 같고, RecWidget.update()가 함께 갱신함 */
public class RecWidgetV extends AppWidgetProvider {

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        RecWidget.update(c);
    }
}
