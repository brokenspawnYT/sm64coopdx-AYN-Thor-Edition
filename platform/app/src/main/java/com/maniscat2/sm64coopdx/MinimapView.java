package com.maniscat2.sm64coopdx;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.View;


public class MinimapView extends View {
    private static final int MM_SIZE = 256;
    private static final int MAX_PLAYERS = 16;
    private static final int PLAYER_FLOATS = 5;
    private static final long FRAME_MS = 33;

    public static native int nativeGetVersion();
    public static native void nativeCopyBase(int[] pixels, float[] bounds);
    public static native int nativeCopyPlayers(float[] out);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int[] pixels = new int[MM_SIZE * MM_SIZE];
    private final float[] bounds = new float[3];
    private final float[] players = new float[MAX_PLAYERS * PLAYER_FLOATS];
    private final Bitmap bitmap = Bitmap.createBitmap(MM_SIZE, MM_SIZE, Bitmap.Config.ARGB_8888);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final RectF dst = new RectF();

    private int version = -1;
    private int playerCount = 0;
    private boolean nativeReady = true;
    private boolean running = false;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            poll();
            invalidate();
            handler.postDelayed(this, FRAME_MS);
        }
    };

    public MinimapView(Context context) {
        super(context);
        setBackgroundColor(Color.BLACK);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(Color.BLACK);
        stroke.setStrokeWidth(3f);
        fill.setStyle(Paint.Style.FILL);
    }

    private void poll() {
        if (!nativeReady) return;
        try {
            int v = nativeGetVersion();
            if (v != version) {
                nativeCopyBase(pixels, bounds);
                bitmap.setPixels(pixels, 0, MM_SIZE, 0, 0, MM_SIZE, MM_SIZE);
                version = v;
            }
            playerCount = nativeCopyPlayers(players);
        } catch (UnsatisfiedLinkError e) {
            
            nativeReady = false;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        handler.post(tick);
    }

    @Override protected void onDetachedFromWindow() {
        running = false;
        handler.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private static int playerColor(int index, boolean local) {
        if (local) return Color.WHITE;
        float[] hsv = { (index * 47f + 20f) % 360f, 0.85f, 1f };
        return Color.HSVToColor(hsv);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (version < 0) return;

        
        float side = Math.min(getWidth(), getHeight());
        float left = (getWidth() - side) / 2f;
        float top = (getHeight() - side) / 2f;
        dst.set(left, top, left + side, top + side);
        canvas.drawBitmap(bitmap, null, dst, bitmapPaint);

        float cx = bounds[0], cz = bounds[1], half = bounds[2];
        if (half <= 0f) return;
        float unit = side / (2f * half);
        float r = Math.max(side / 40f, 8f);

        
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < playerCount; i++) {
                int o = i * PLAYER_FLOATS;
                boolean local = players[o + 4] > 0.5f;
                if ((pass == 1) != local) continue;
                int idx = (int) players[o];
                float x = left + (players[o + 1] - (cx - half)) * unit;
                float y = top + (players[o + 2] - (cz - half)) * unit;
                float yaw = players[o + 3];
                // SM64 yaw 0 faces +Z, positive yaw turns toward +X.
                float dx = (float) Math.sin(yaw), dy = (float) Math.cos(yaw);
                float px = -dy, py = dx; // perpendicular

                arrow.reset();
                arrow.moveTo(x + dx * r * 1.4f, y + dy * r * 1.4f);
                arrow.lineTo(x - dx * r + px * r * 0.9f, y - dy * r + py * r * 0.9f);
                arrow.lineTo(x - dx * r * 0.4f, y - dy * r * 0.4f);
                arrow.lineTo(x - dx * r - px * r * 0.9f, y - dy * r - py * r * 0.9f);
                arrow.close();

                fill.setColor(playerColor(idx, local));
                canvas.drawPath(arrow, fill);
                canvas.drawPath(arrow, stroke);
            }
        }
    }
}
