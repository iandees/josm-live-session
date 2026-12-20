package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics2D;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.mapmode.MapMode;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.layer.MapViewPaintable;

/**
 * Sketching for everyone in the live session: drag for a line, Shift+drag for an arrow, click for a
 * pin (it asks for a label), right-click a sketch to remove it. Sketches are never OSM data.
 */
public class SketchMode extends MapMode implements MapViewPaintable {
    /** Fewest pixels the pointer moves before a press-and-release counts as a drag, not a click. */
    private static final int CLICK_SLOP = 4;
    /** Pixels between stroke points: enough to follow the hand, few enough to stay under 2000. */
    private static final double POINT_SPACING = 3;
    private static final int MAX_POINTS = 2000;
    /** How close a right-click must be to a sketch to remove it. */
    private static final double HIT_PIXELS = 8;

    private final List<Point2D> pixels = new ArrayList<>();
    private final List<LatLon> points = new ArrayList<>();
    private boolean arrow;
    private boolean dragged;

    public SketchMode() {
        super(tr("Live sketch"), "live-sketch",
                tr("Draw for everyone in the live session: drag for a line, Shift+drag for an arrow, click for a "
                        + "pin, right-click a sketch to remove it"),
                Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
    }

    @Override
    public boolean layerIsSupported(org.openstreetmap.josm.gui.layer.Layer layer) {
        // Sketches are not tied to a data layer.
        return true;
    }

    @Override
    public void enterMode() {
        super.enterMode();
        MapView mv = MainApplication.getMap().mapView;
        mv.addMouseListener(this);
        mv.addMouseMotionListener(this);
        mv.addTemporaryLayer(this);
        mv.setNewCursor(cursor, this);
    }

    @Override
    public void exitMode() {
        MapView mv = MainApplication.getMap().mapView;
        mv.removeMouseListener(this);
        mv.removeMouseMotionListener(this);
        mv.removeTemporaryLayer(this);
        mv.setNewCursor(null, this);
        reset();
        super.exitMode();
    }

    @Override
    public String getModeHelpText() {
        return tr("Drag: line. Shift+drag: arrow. Click: pin. Right-click a sketch: remove it.");
    }

    private void reset() {
        pixels.clear();
        points.clear();
        dragged = false;
    }

    @Override
    public void mousePressed(MouseEvent e) {
        updateKeyModifiers(e);
        if (e.getButton() != MouseEvent.BUTTON1 || !MainApplication.getMap().mapView.isActiveLayerVisible()) {
            return;
        }
        reset();
        arrow = shift;
        add(e);
    }

    @Override
    public void mouseDragged(MouseEvent e) {
        if (pixels.isEmpty()) {
            return;
        }
        Point2D last = pixels.get(pixels.size() - 1);
        if (arrow) {
            // Only the ends of an arrow matter.
            if (pixels.size() > 1) {
                pixels.remove(pixels.size() - 1);
                points.remove(points.size() - 1);
            }
            add(e);
        } else if (last.distance(e.getX(), e.getY()) >= POINT_SPACING) {
            add(e);
        }
        if (pixels.get(0).distance(e.getX(), e.getY()) > CLICK_SLOP) {
            dragged = true;
        }
        MainApplication.getMap().mapView.repaint();
    }

    private void add(MouseEvent e) {
        MapView mv = MainApplication.getMap().mapView;
        LatLon ll = mv.getLatLon(e.getX(), e.getY());
        if (ll != null && ll.isValid()) {
            pixels.add(new Point2D.Double(e.getX(), e.getY()));
            points.add(ll);
        }
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        LiveSession session = LiveSession.current();
        if (e.getButton() == MouseEvent.BUTTON3) {
            remove(e, session);
            return;
        }
        if (e.getButton() != MouseEvent.BUTTON1 || points.isEmpty()) {
            return;
        }
        List<LatLon> sent = new ArrayList<>(points);
        boolean wasDrag = dragged;
        boolean wasArrow = arrow;
        reset();
        MainApplication.getMap().mapView.repaint();
        if (session == null) {
            new Notification(tr("Start or join a live session to sketch.")).setIcon(JOptionPane.INFORMATION_MESSAGE)
                    .show();
            return;
        }
        if (!wasDrag) {
            Object label = JOptionPane.showInputDialog(MainApplication.getMainFrame(),
                    tr("Label for this pin (optional)"), tr("Live Pin"), JOptionPane.QUESTION_MESSAGE, null, null, "");
            if (label != null) {
                session.sketch("pin", sent.subList(0, 1), label.toString().strip());
            }
        } else if (wasArrow && sent.size() >= 2) {
            session.sketch("arrow", List.of(sent.get(0), sent.get(sent.size() - 1)), null);
        } else if (sent.size() >= 2) {
            session.sketch("stroke", thin(sent), null);
        }
    }

    /** At most {@link #MAX_POINTS} points, keeping the first and last. */
    static List<LatLon> thin(List<LatLon> in) {
        if (in.size() <= MAX_POINTS) {
            return in;
        }
        List<LatLon> out = new ArrayList<>(MAX_POINTS);
        double step = (in.size() - 1) / (double) (MAX_POINTS - 1);
        for (int i = 0; i < MAX_POINTS; i++) {
            out.add(in.get((int) Math.round(i * step)));
        }
        return out;
    }

    /** Right-click: removes the nearest sketch within a few pixels, if it is ours or we are a host. */
    private void remove(MouseEvent e, LiveSession session) {
        if (session == null) {
            return;
        }
        MapView mv = MainApplication.getMap().mapView;
        LiveState.Drawing nearest = null;
        double best = HIT_PIXELS;
        for (LiveState.Drawing d : session.state.drawings.values()) {
            double dist = distanceTo(mv, d.coords, e.getX(), e.getY());
            if (dist <= best) {
                best = dist;
                nearest = d;
            }
        }
        if (nearest == null) {
            return;
        }
        if (session.mayRemove(nearest.from)) {
            session.removeDrawing(nearest.id);
        } else {
            new Notification(tr("That sketch is {0}''s. Only they or a host can remove it.",
                    session.state.nameOf(nearest.from))).setDuration(Notification.TIME_SHORT).show();
        }
    }

    /** Pixel distance from (x, y) to the polyline (or the single point) {@code coords}. */
    static double distanceTo(MapView mv, List<LatLon> coords, double x, double y) {
        if (coords.isEmpty()) {
            return Double.MAX_VALUE;
        }
        Point2D prev = mv.getPoint2D(coords.get(0));
        double best = prev.distance(x, y);
        for (int i = 1; i < coords.size(); i++) {
            Point2D p = mv.getPoint2D(coords.get(i));
            best = Math.min(best, java.awt.geom.Line2D.ptSegDist(prev.getX(), prev.getY(), p.getX(), p.getY(), x, y));
            prev = p;
        }
        return best;
    }

    /** Shows the sketch being drawn. */
    @Override
    public void paint(Graphics2D g, MapView mv, Bounds bbox) {
        if (pixels.size() < 2) {
            return;
        }
        LiveSession s = LiveSession.current();
        Color c = s == null || s.state.self == null ? Color.RED : s.state.colorOf(s.state.self);
        Path2D path = new Path2D.Double();
        path.moveTo(pixels.get(0).getX(), pixels.get(0).getY());
        for (int i = 1; i < pixels.size(); i++) {
            path.lineTo(pixels.get(i).getX(), pixels.get(i).getY());
        }
        g.setColor(c);
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(path);
    }
}
