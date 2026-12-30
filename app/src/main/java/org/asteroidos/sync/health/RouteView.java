package org.asteroidos.sync.health;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Paint;
import android.view.MotionEvent;

import android.preference.PreferenceManager;

import org.json.JSONArray;
import org.osmdroid.config.Configuration;
import org.osmdroid.tileprovider.tilesource.TileSourceFactory;
import org.osmdroid.util.BoundingBox;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.views.MapView;
import org.osmdroid.views.overlay.Polyline;
import org.osmdroid.views.overlay.simplefastpoint.LabelledGeoPoint;
import org.osmdroid.views.overlay.simplefastpoint.SimpleFastPointOverlay;
import org.osmdroid.views.overlay.simplefastpoint.SimplePointTheme;
import org.osmdroid.views.overlay.simplefastpoint.SimpleFastPointOverlayOptions;

import java.util.ArrayList;
import java.util.List;

/** A workout's GNSS track on an OpenStreetMap map: route line, green start / red end dot, zoomed to fit. */
@SuppressLint("ViewConstructor")
public class RouteView extends MapView {
    private final List<GeoPoint> pts = new ArrayList<>();

    /** {@code gps}: [[s, lat, lon, alt, hacc], ...] as synced from the watch. */
    @SuppressLint("ClickableViewAccessibility")
    public RouteView(Context c, JSONArray gps, int color) {
        super(prepare(c));
        for (int i = 0; i < gps.length(); i++) {
            JSONArray p = gps.optJSONArray(i);
            if (p != null) pts.add(new GeoPoint(p.optDouble(1), p.optDouble(2)));
        }
        setTileSource(TileSourceFactory.MAPNIK);
        setMultiTouchControls(true);
        getZoomController().setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER);
        setTilesScaledToDpi(true);
        if (pts.isEmpty()) return;

        float d = getResources().getDisplayMetrics().density;
        Polyline line = new Polyline(this);
        line.setPoints(pts);
        line.getOutlinePaint().setColor(color);
        line.getOutlinePaint().setStrokeWidth(4 * d);
        line.getOutlinePaint().setStrokeCap(Paint.Cap.ROUND);
        line.getOutlinePaint().setStrokeJoin(Paint.Join.ROUND);
        getOverlays().add(line);
        getOverlays().add(dot(pts.get(0), 0xFF2EB872, d));
        getOverlays().add(dot(pts.get(pts.size() - 1), 0xFFE5484D, d));

        // pan/zoom the map without scrolling the page underneath
        setOnTouchListener((v, e) -> {
            v.getParent().requestDisallowInterceptTouchEvent(e.getAction() != MotionEvent.ACTION_UP
                    && e.getAction() != MotionEvent.ACTION_CANCEL);
            return false;
        });
        addOnFirstLayoutListener((v, l, t, r, b) -> {
            if (pts.size() == 1) {
                getController().setZoom(17.0);
                getController().setCenter(pts.get(0));
            } else {
                zoomToBoundingBox(BoundingBox.fromGeoPointsSafe(pts).increaseByScale(1.25f), false);
            }
        });
    }

    /** osmdroid needs its config (user agent = app id, tile cache) before the first MapView. */
    private static Context prepare(Context c) {
        Configuration.getInstance().load(c, PreferenceManager.getDefaultSharedPreferences(c));
        Configuration.getInstance().setUserAgentValue(c.getPackageName());
        return c;
    }

    private SimpleFastPointOverlay dot(GeoPoint p, int color, float d) {
        List<org.osmdroid.api.IGeoPoint> l = new ArrayList<>();
        l.add(new LabelledGeoPoint(p.getLatitude(), p.getLongitude(), ""));
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(color);
        SimpleFastPointOverlayOptions o = SimpleFastPointOverlayOptions.getDefaultStyle()
                .setPointStyle(fill).setRadius(6 * d).setIsClickable(false)
                .setSymbol(SimpleFastPointOverlayOptions.Shape.CIRCLE);
        return new SimpleFastPointOverlay(new SimplePointTheme(l, false), o);
    }
}
