package com.joassam.hud;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/**
 * 티맵 화면 모드 오른쪽 4분의 1 칸: 속도를 크게 (km/h).
 * 티맵 영상과 같은 판에 들어가서 같이 뒤집히므로 유리에 비치면 바르게 읽힘.
 */
class MirrorSpeedPanel extends View {
    private final Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint();
    private String text = "--";

    MirrorSpeedPanel(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        num.setColor(Color.WHITE);
        num.setTypeface(Typeface.DEFAULT_BOLD);
        num.setTextAlign(Paint.Align.CENTER);
        unit.setColor(Color.rgb(200, 200, 200));
        unit.setTextAlign(Paint.Align.CENTER);
        line.setColor(Color.rgb(70, 70, 70));
    }

    /** km/h, 음수면 '--' */
    void setKmh(float v) {
        String t = MirrorSplit.speedText(v);
        if (t.equals(text)) return;
        text = t;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        // 티맵 칸과의 경계선 (판이 뒤집혀도 늘 티맵 쪽)
        float lw = Math.max(2f, w * 0.005f);
        c.drawRect(0, h * 0.04f, lw, h * 0.96f, line);
        num.setTextSize(100f);
        float s = MirrorSplit.numberSize(w, h, num.measureText("188") / 100f);
        num.setTextSize(s);
        unit.setTextSize(s * 0.24f);
        c.drawText(text, w / 2f, h * 0.55f, num);
        c.drawText("km/h", w / 2f, h * 0.55f + s * 0.45f, unit);
    }
}
