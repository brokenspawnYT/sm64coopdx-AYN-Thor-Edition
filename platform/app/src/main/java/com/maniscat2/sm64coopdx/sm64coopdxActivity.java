package com.maniscat2.sm64coopdx;

import android.app.Presentation;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;

import org.libsdl.app.SDLActivity;

public class sm64coopdxActivity extends SDLActivity
{
    private Presentation minimapPresentation;
    private int minimapDisplayId = -1;

    
    private void showMinimapOnSecondScreen() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        if (dm == null) return;

        int currentId = getWindowManager().getDefaultDisplay().getDisplayId();
        Display target = null;
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() != currentId && d.getState() != Display.STATE_OFF) {
                target = d;
                break;
            }
        }
        if (target == null) return;

        if (minimapPresentation != null && minimapDisplayId == target.getDisplayId()) {
            if (!minimapPresentation.isShowing()) minimapPresentation.show();
            return;
        }
        dismissMinimap();

        try {
            Presentation p = new Presentation(this, target);
            p.setContentView(new MinimapView(p.getContext()));
            p.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            p.show();
            minimapPresentation = p;
            minimapDisplayId = target.getDisplayId();
        } catch (WindowManager.InvalidDisplayException | SecurityException e) {

            minimapPresentation = null;
            minimapDisplayId = -1;
        }
    }

    private void dismissMinimap() {
        if (minimapPresentation != null) {
            try { minimapPresentation.dismiss(); } catch (Exception ignored) {}
            minimapPresentation = null;
            minimapDisplayId = -1;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        showMinimapOnSecondScreen();
    }

    @Override
    protected void onPause() {
        dismissMinimap();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        dismissMinimap();
        super.onDestroy();
    }
}
