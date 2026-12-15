package com.joassam.hud;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * 티맵 화면 모드에서 구석에 따로 띄우는 작은 속도 배지 (GPS 속도, km/h).
 * 티맵 영상과 같은 판(stage)에 들어가서 같이 뒤집히므로 유리에 비치면 바르게 읽힘.
 */
class SpeedBadge extends View {
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint unit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private int kmh = -1; // -1: GPS 속도 아직 없음

    SpeedBadge(Context c) {
        super(c);
        bg.setColor(Color.argb(200, 0, 0, 0));
        num.setColor(Color.WHITE);
        num.setTypeface(Typeface.DEFAULT_BOLD);
        num.setTextAlign(Paint.Align.CENTER);
        unit.setColor(Color.rgb(200, 200, 200));
        unit.setTextAlign(Paint.Align.CENTER);
    }

    /** km/h, 음수면 '--' */
    void setKmh(float v) {
        int k = v < 0 ? -1 : Math.round(v);
        if (k == kmh) return;
        kmh = k;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float r = h * 0.22f;
        box.set(0, 0, w, h);
        c.drawRoundRect(box, r, r, bg);
        num.setTextSize(h * 0.58f);
        unit.setTextSize(h * 0.2f);
        c.drawText(kmh < 0 ? "--" : String.valueOf(kmh), w / 2f, h * 0.62f, num);
        c.drawText("km/h", w / 2f, h * 0.9f, unit);
    }
}
