package com.majkeylab.seliacam;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Idle artwork. No camera is opened for this view. */
final class Viewfinder extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    Viewfinder(Context context) { super(context); }

    private Shader shade;
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        if (h > 0) shade = new RadialGradient(0,0,h*.84f,0xff23443c,0xff10191b,Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), r = h * .21f;
        c.translate(w/2, h/2);
        p.setShader(shade);
        c.drawRect(-w/2,-h/2,w/2,h/2,p);
        p.setShader(null);
        p.setColor(0x246ce8bf);
        for (int i=-11;i<=11;i++) for (int j=-6;j<=6;j++)
            if (i*i+j*j>10) c.drawCircle(i*h/12,j*h/12,h/240,p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r/28);
        p.setColor(0xff47816e);
        c.drawCircle(0,0,r,p);
        p.setColor(0xff8adabd);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(r*.085f);
        for (int i=0;i<6;i++) {
            c.drawLine(-r*.76f,-r*.36f,r*.2f,-r*.36f,p);
            c.rotate(60);
        }
        p.setStyle(Paint.Style.FILL);
    }
}
