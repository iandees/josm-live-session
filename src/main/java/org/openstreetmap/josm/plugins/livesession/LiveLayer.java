package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.Map;

import javax.swing.Action;
import javax.swing.Icon;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.visitor.BoundingXYVisitor;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.dialogs.LayerListPopup;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Draws a session's other people on the map: their unuploaded edits in their colour, their
 * pointers, sketches and pinned chat. Nothing here is OSM data.
 */
public class LiveLayer extends Layer {
    /** Pointers not moved for this long fade out. */
    static final long POINTER_FADE_MS = 20_000;
    /** Pinned chat messages shown. */
    static final int PINNED_SHOWN = 30;
    private static final Color DELETED = new Color(0xe5383b);
    private static final float[] DASH = {8f, 6f};

    private final LiveSession session;

    LiveLayer(LiveSession session) {
        super(tr("Live session"));
        this.session = session;
    }

    @Override
    public void paint(Graphics2D g, MapView mv, Bounds box) {
        LiveState st = session.state;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        Stroke oldStroke = g.getStroke();
        Composite oldComposite = g.getComposite();

        for (Map.Entry<String, Map<String, LiveState.Feature>> e : st.edits.entrySet()) {
            if (e.getKey().equals(st.self)) {
                // JOSM already shows this mapper's own edits.
                continue;
            }
            Color c = st.colorOf(e.getKey());
            for (LiveState.Feature f : e.getValue().values()) {
                paintFeature(g, mv, f, c);
            }
        }

        for (LiveState.Drawing d : st.drawings.values()) {
            paintDrawing(g, mv, d);
        }

        int pinned = 0;
        for (int i = st.chat.size() - 1; i >= 0 && pinned < PINNED_SHOWN; i--) {
            LiveState.ChatMessage m = st.chat.get(i);
            if (m.at != null) {
                pinned++;
                paintBubble(g, mv, m.at, st.nameOf(m.from) + ": " + truncate(m.text, 80), st.colorOf(m.from));
            }
        }

        long now = System.currentTimeMillis();
        for (Map.Entry<String, LiveState.Cursor> e : st.cursors.entrySet()) {
            if (e.getKey().equals(st.self)) {
                continue;
            }
            long age = now - e.getValue().seen;
            if (age > POINTER_FADE_MS) {
                continue;
            }
            float alpha = age < POINTER_FADE_MS / 2 ? 1f : 1f - (age - POINTER_FADE_MS / 2f) / (POINTER_FADE_MS / 2f);
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, Math.max(0.1f, alpha)));
            paintPointer(g, mv.getPoint2D(e.getValue().at), st.nameOf(e.getKey()), st.colorOf(e.getKey()));
            g.setComposite(oldComposite);
        }

        g.setStroke(oldStroke);
        g.setComposite(oldComposite);
    }

    private static void paintFeature(Graphics2D g, MapView mv, LiveState.Feature f, Color peer) {
        if (f.coords.isEmpty()) {
            return;
        }
        boolean deleted = "deleted".equals(f.status);
        boolean dashed = !"created".equals(f.status);
        Color c = deleted ? DELETED : peer;
        if (f.isPoint() || f.coords.size() == 1) {
            Point2D p = mv.getPoint2D(f.coords.get(0));
            Ellipse2D dot = new Ellipse2D.Double(p.getX() - 5, p.getY() - 5, 10, 10);
            g.setColor(withAlpha(c, deleted ? 0x60 : 0xc0));
            g.fill(dot);
            g.setColor(c);
            g.setStroke(new BasicStroke(2f));
            g.draw(dot);
            return;
        }
        Path2D path = path(mv, f.coords);
        if (f.isClosed() && !deleted) {
            g.setColor(withAlpha(c, 0x40));
            g.fill(path);
        }
        g.setColor(c);
        g.setStroke(dashed
                ? new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, DASH, 0f)
                : new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(path);
        if (!deleted) {
            g.setColor(withAlpha(c, 0xd0));
            for (LatLon ll : f.coords) {
                Point2D p = mv.getPoint2D(ll);
                g.fill(new Ellipse2D.Double(p.getX() - 2.5, p.getY() - 2.5, 5, 5));
            }
        }
    }

    private static void paintDrawing(Graphics2D g, MapView mv, LiveState.Drawing d) {
        if (d.coords.isEmpty()) {
            return;
        }
        g.setColor(d.color);
        g.setStroke(new BasicStroke(Math.max(1f, Math.min(20f, d.width)), BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND));
        switch (d.kind) {
            case "pin": {
                Point2D p = mv.getPoint2D(d.coords.get(0));
                Path2D pin = new Path2D.Double();
                pin.moveTo(p.getX(), p.getY());
                pin.curveTo(p.getX() - 4, p.getY() - 8, p.getX() - 9, p.getY() - 12, p.getX() - 9, p.getY() - 18);
                pin.curveTo(p.getX() - 9, p.getY() - 30, p.getX() + 9, p.getY() - 30, p.getX() + 9, p.getY() - 18);
                pin.curveTo(p.getX() + 9, p.getY() - 12, p.getX() + 4, p.getY() - 8, p.getX(), p.getY());
                g.fill(pin);
                g.setColor(Color.WHITE);
                g.fill(new Ellipse2D.Double(p.getX() - 3.5, p.getY() - 21.5, 7, 7));
                if (d.label != null && !d.label.isBlank()) {
                    paintTag(g, p.getX() + 12, p.getY() - 26, truncate(d.label, 60), d.color);
                }
                break;
            }
            case "arrow": {
                Path2D line = path(mv, d.coords);
                g.draw(line);
                if (d.coords.size() >= 2) {
                    Point2D a = mv.getPoint2D(d.coords.get(d.coords.size() - 2));
                    Point2D b = mv.getPoint2D(d.coords.get(d.coords.size() - 1));
                    double angle = Math.atan2(b.getY() - a.getY(), b.getX() - a.getX());
                    double size = 10 + d.width * 2;
                    Path2D head = new Path2D.Double();
                    head.moveTo(b.getX(), b.getY());
                    head.lineTo(b.getX() - size * Math.cos(angle - 0.45), b.getY() - size * Math.sin(angle - 0.45));
                    head.lineTo(b.getX() - size * Math.cos(angle + 0.45), b.getY() - size * Math.sin(angle + 0.45));
                    head.closePath();
                    g.fill(head);
                }
                break;
            }
            default:
                g.draw(path(mv, d.coords));
        }
    }

    private static void paintPointer(Graphics2D g, Point2D p, String name, Color c) {
        Path2D arrow = new Path2D.Double();
        arrow.moveTo(0, 0);
        arrow.lineTo(0, 17);
        arrow.lineTo(4.5, 13);
        arrow.lineTo(8, 20);
        arrow.lineTo(11, 18.5);
        arrow.lineTo(7.5, 11.8);
        arrow.lineTo(13, 11.8);
        arrow.closePath();
        AffineTransform at = AffineTransform.getTranslateInstance(p.getX(), p.getY());
        java.awt.Shape shape = at.createTransformedShape(arrow);
        g.setColor(c);
        g.fill(shape);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(1.5f));
        g.draw(shape);
        paintTag(g, p.getX() + 12, p.getY() + 20, name, c);
    }

    /** A rounded label in {@code bg} with white text, its top-left at (x, y). */
    private static void paintTag(Graphics2D g, double x, double y, String text, Color bg) {
        Font old = g.getFont();
        g.setFont(old.deriveFont(Font.BOLD, 11f));
        FontMetrics fm = g.getFontMetrics();
        int w = fm.stringWidth(text) + 10;
        int h = fm.getHeight() + 4;
        g.setColor(bg);
        g.fill(new RoundRectangle2D.Double(x, y, w, h, 8, 8));
        g.setColor(readableOn(bg));
        g.drawString(text, (float) x + 5, (float) y + 2 + fm.getAscent());
        g.setFont(old);
    }

    private static void paintBubble(Graphics2D g, MapView mv, LatLon at, String text, Color c) {
        Point2D p = mv.getPoint2D(at);
        Font old = g.getFont();
        g.setFont(old.deriveFont(12f));
        FontMetrics fm = g.getFontMetrics();
        int w = fm.stringWidth(text) + 14;
        int h = fm.getHeight() + 8;
        double x = p.getX() - 10;
        double y = p.getY() - h - 8;
        Path2D tail = new Path2D.Double();
        tail.moveTo(p.getX(), p.getY());
        tail.lineTo(p.getX() - 2, y + h);
        tail.lineTo(p.getX() + 8, y + h);
        tail.closePath();
        g.setColor(new Color(0, 0, 0, 50));
        g.fill(new RoundRectangle2D.Double(x + 1, y + 2, w, h, 10, 10));
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Double(x, y, w, h, 10, 10));
        g.fill(tail);
        g.setColor(c);
        g.setStroke(new BasicStroke(2f));
        g.draw(new RoundRectangle2D.Double(x, y, w, h, 10, 10));
        g.setColor(new Color(0x222222));
        g.drawString(text, (float) x + 7, (float) y + 4 + fm.getAscent());
        g.setColor(c);
        g.fill(new Ellipse2D.Double(p.getX() - 3, p.getY() - 3, 6, 6));
        g.setFont(old);
    }

    private static Path2D path(MapView mv, List<LatLon> coords) {
        Path2D path = new Path2D.Double();
        boolean first = true;
        for (LatLon ll : coords) {
            Point2D p = mv.getPoint2D(ll);
            if (first) {
                path.moveTo(p.getX(), p.getY());
                first = false;
            } else {
                path.lineTo(p.getX(), p.getY());
            }
        }
        return path;
    }

    static Color withAlpha(Color c, int alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha);
    }

    static Color readableOn(Color bg) {
        double luma = 0.299 * bg.getRed() + 0.587 * bg.getGreen() + 0.114 * bg.getBlue();
        return luma > 170 ? new Color(0x222222) : Color.WHITE;
    }

    static String truncate(String s, int max) {
        String one = s.replaceAll("\\s+", " ").strip();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    @Override
    public Icon getIcon() {
        return ImageProvider.get("dialogs", "live", ImageProvider.ImageSizes.LAYER);
    }

    @Override
    public String getToolTipText() {
        int people = (int) session.state.peers.values().stream().filter(p -> p.online).count();
        return tr("Live session {0}", session.link.viewUrl()) + " · " + trn("{0} here", "{0} here", people, people);
    }

    @Override
    public void mergeFrom(Layer from) {
        // Not mergeable.
    }

    @Override
    public boolean isMergable(Layer other) {
        return false;
    }

    @Override
    public void visitBoundingBox(BoundingXYVisitor v) {
        for (Map<String, LiveState.Feature> set : session.state.edits.values()) {
            for (LiveState.Feature f : set.values()) {
                f.coords.forEach(v::visit);
            }
        }
    }

    @Override
    public Object getInfoComponent() {
        return getToolTipText();
    }

    @Override
    public Action[] getMenuEntries() {
        return new Action[] {
            LayerListDialog.getInstance().createShowHideLayerAction(),
            LayerListDialog.getInstance().createDeleteLayerAction(),
            new LayerListPopup.InfoAction(this),
        };
    }
}
