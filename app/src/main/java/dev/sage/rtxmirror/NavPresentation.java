package dev.sage.rtxmirror;

import android.app.Presentation;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;

import com.google.android.libraries.navigation.NavigationViewForAuto;

/**
 * Shows Google's Navigation SDK view on our private cluster display (the same
 * virtual display the MapLibre map uses). The pacer copies it into the encoder,
 * so Google's own map and turns reach the cluster with the phone screen off.
 */
public final class NavPresentation extends Presentation {
    private NavigationViewForAuto view;

    public NavPresentation(Context outer, Display d) { super(outer, d); }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            view = new NavigationViewForAuto(getContext());
            view.onCreate(null);
            view.onStart();
            view.onResume();
            setContentView(view);
            view.getMapAsync(map -> {
                try {
                    map.getUiSettings().setCompassEnabled(false);
                    map.getUiSettings().setZoomControlsEnabled(false);
                } catch (Exception ignored) {}
                L.i("GoogleNav: cluster map ready");
            });
            L.i("GoogleNav: NavigationViewForAuto shown on the cluster display");
        } catch (Throwable t) {
            L.i("GoogleNav: cluster view failed to start: " + t);
        }
    }

    public void release() {
        try { if (view != null) { view.onPause(); view.onStop(); view.onDestroy(); } }
        catch (Exception ignored) {}
    }
}
