package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.text.DateFormat;
import java.util.Arrays;
import java.util.Date;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.JToggleButton;
import javax.swing.ListSelectionModel;
import javax.swing.text.BadLocationException;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.SideButton;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;
import org.openstreetmap.josm.tools.Utils;

/** The Live Session panel: who is here, chat, and the session's buttons. */
public class LiveSessionDialog extends ToggleDialog implements LiveSession.Listener {
    private final JLabel status = new JLabel();
    private final DefaultListModel<LiveState.Peer> people = new DefaultListModel<>();
    private final JList<LiveState.Peer> peopleList = new JList<>(people);
    private final JTextPane chat = new JTextPane();
    private final JTextField input = new JTextField();
    private final JButton send = new JButton(tr("Send"));
    private final JButton locate = new JButton(tr("Locate"));
    private final javax.swing.JCheckBox lock = new javax.swing.JCheckBox(tr("Lock"));
    private final JButton sketch = new JButton(tr("Sketch"));
    private final JButton undo = new JButton(tr("Undo"));
    private final JButton clear = new JButton(tr("Clear"));
    private int chatShown = -1;
    private boolean wasActive;

    public LiveSessionDialog() {
        super(tr("Live Session"), "live", tr("People, chat and sharing for a live session"),
                Shortcut.registerShortcut("subwindow:livesession", tr("Windows: {0}", tr("Live Session")),
                        KeyEvent.CHAR_UNDEFINED, Shortcut.NONE),
                200, false);

        peopleList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        peopleList.setCellRenderer(new PeerRenderer());
        peopleList.setToolTipText(tr("Double-click someone to follow their view; again to stop"));
        peopleList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                LiveSession s = LiveSession.current();
                int i = peopleList.locationToIndex(e.getPoint());
                if (s != null && e.getClickCount() == 2 && i >= 0) {
                    s.follow(people.get(i).id);
                }
            }
        });

        chat.setEditable(false);
        input.setToolTipText(tr("Message everyone in the session"));
        input.addKeyListener(new KeyAdapter() {
            // JOSM binds plain letters to its tools at window level. Typed text reaches the field as KEY_TYPED,
            // so consuming the press and release of printable keys keeps it from also firing those shortcuts.
            @Override
            public void keyPressed(KeyEvent e) {
                swallowPrintable(e);
            }

            @Override
            public void keyReleased(KeyEvent e) {
                swallowPrintable(e);
            }

            private void swallowPrintable(KeyEvent e) {
                char c = e.getKeyChar();
                boolean printable = c != KeyEvent.CHAR_UNDEFINED && !Character.isISOControl(c);
                if (printable && !e.isControlDown() && !e.isMetaDown() && !e.isAltDown()) {
                    e.consume();
                }
            }
        });
        input.addActionListener(e -> sendChat());
        send.addActionListener(e -> sendChat());

        JPanel inputRow = new JPanel(new BorderLayout(4, 0));
        inputRow.add(input, BorderLayout.CENTER);
        inputRow.add(send, BorderLayout.EAST);

        sketch.setToolTipText(tr("Draw on the map for everyone: drag for a line, Shift+drag for an arrow, click "
                + "for a pin, right-click a sketch to remove it"));
        sketch.addActionListener(e -> {
            if (LiveSessionPlugin.sketch != null && MainApplication.getMap() != null) {
                MainApplication.getMap().selectMapMode(LiveSessionPlugin.sketch);
            }
        });
        undo.setToolTipText(tr("Remove the last sketch you drew"));
        undo.addActionListener(e -> {
            LiveSession s = LiveSession.current();
            if (s != null) {
                s.undoSketch();
            }
        });
        clear.setToolTipText(tr("Remove all your sketches"));
        clear.addActionListener(e -> {
            LiveSession s = LiveSession.current();
            if (s != null) {
                s.clearSketches(true);
            }
        });
        JPanel sketchRow = new JPanel(new java.awt.GridLayout(1, 0, 4, 0));
        sketchRow.add(sketch);
        sketchRow.add(undo);
        sketchRow.add(clear);
        JPanel south = new JPanel(new BorderLayout(0, 4));
        south.add(sketchRow, BorderLayout.NORTH);
        south.add(inputRow, BorderLayout.SOUTH);

        JPanel chatPanel = new JPanel(new BorderLayout(0, 4));
        chatPanel.add(new JScrollPane(chat), BorderLayout.CENTER);
        chatPanel.add(south, BorderLayout.SOUTH);

        locate.setToolTipText(tr("Centre the map on the selected person's shared location"));
        locate.addActionListener(e -> {
            LiveSession s = LiveSession.current();
            LiveState.Peer p = peopleList.getSelectedValue();
            if (s != null && p != null && !s.locate(p.id)) {
                // A name is someone else's text: escape it, and the "<html>" keeps it from being read as markup.
                new Notification("<html>" + Utils.escapeReservedCharactersHTML(
                        tr("{0} isn''t sharing their location", p.name)) + "</html>")
                        .setDuration(Notification.TIME_SHORT).show();
            }
        });
        JPanel peoplePanel = new JPanel(new BorderLayout());
        JScrollPane peopleScroll = new JScrollPane(peopleList);
        peopleScroll.setPreferredSize(new Dimension(200, 90));
        peoplePanel.add(peopleScroll, BorderLayout.CENTER);
        JPanel peopleButtons = new JPanel(new BorderLayout(4, 0));
        peopleButtons.add(locate, BorderLayout.CENTER);
        lock.setToolTipText(tr("Host only: stop new people joining. Anyone who has been in can still come back."));
        lock.addActionListener(e -> {
            LiveSession s = LiveSession.current();
            if (s != null) {
                s.setLocked(lock.isSelected());
            }
        });
        peopleButtons.add(lock, BorderLayout.EAST);
        peoplePanel.add(peopleButtons, BorderLayout.SOUTH);
        peopleList.setComponentPopupMenu(new HostMenu());
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, peoplePanel, chatPanel);
        split.setResizeWeight(0.3);
        split.setBorder(null);

        status.setBorder(BorderFactory.createEmptyBorder(2, 4, 4, 4));
        JPanel content = new JPanel(new BorderLayout());
        content.add(status, BorderLayout.NORTH);
        content.add(split, BorderLayout.CENTER);

        createLayout(content, false, Arrays.asList(
                new SideButton(LiveSessionPlugin.start, false),
                new SideButton(LiveSessionPlugin.join, false),
                new SideButton(LiveSessionPlugin.copyLink, false),
                new SideButton(LiveSessionPlugin.share, false),
                new SideButton(LiveSessionPlugin.leave, false)));

        LiveSession.addListener(this);
        refresh(LiveSession.current(), LiveState.Change.ALL);
    }

    @Override
    public void destroy() {
        LiveSession.removeListener(this);
        super.destroy();
    }

    @Override
    public void sessionChanged(LiveSession session, LiveState.Change change) {
        refresh(LiveSession.current(), change);
    }

    private void sendChat() {
        LiveSession s = LiveSession.current();
        if (s == null || input.getText().isBlank()) {
            return;
        }
        if (s.sendChat(input.getText())) {
            input.setText("");
        } else {
            // The server drops chat sent faster than a burst of five, then one every two seconds.
            new Notification(tr("Slow down: chat is limited to one message every couple of seconds."))
                    .setDuration(Notification.TIME_SHORT).show();
        }
    }

    private void refresh(LiveSession s, LiveState.Change change) {
        boolean active = s != null;
        if (active && !wasActive) {
            // Toggle dialogs start hidden; show it when a session begins so chat and people are visible.
            unfurlDialog();
        }
        wasActive = active;
        input.setEnabled(active);
        send.setEnabled(active);
        sketch.setEnabled(active);
        undo.setEnabled(active);
        clear.setEnabled(active);
        lock.setVisible(active && s.state.selfIsHost());
        if (active) {
            lock.setSelected(s.state.locked);
        }
        if (!active) {
            status.setText(tr("Not in a live session. Start one, or join with a link."));
            people.clear();
            chat.setText("");
            chatShown = -1;
            return;
        }
        LiveState st = s.state;
        long online = st.peers.values().stream().filter(p -> p.online).count();
        String state;
        switch (s.status()) {
            case CONNECTED:
                state = st.self == null ? tr("Joining…") : trn("Live · {0} here", "Live · {0} here", online, online);
                break;
            case RECONNECTING:
                state = tr("Reconnecting…");
                break;
            case PASSCODE:
                state = tr("Needs a passcode");
                break;
            default:
                state = tr("Connecting…");
        }
        String title = st.title == null || st.title.isEmpty() ? "" : " · " + st.title;
        String error = st.lastError == null ? "" : " · " + st.lastError;
        status.setText("<html><b>" + escape(state) + "</b>" + escape(title) + "<br><small>" + escape(s.link.viewUrl())
                + escape(error)
                // Anyone who has the passcode can read it out; it is not in the link shown above.
                + (s.link.passcode != null
                        ? "<br>" + escape(tr("Passcode:")) + " <b>" + escape(s.link.passcode) + "</b>" : "")
                + "</small></html>");

        if (change != LiveState.Change.CHAT && change != LiveState.Change.MAP) {
            people.clear();
            st.peers.values().stream()
                    .sorted((a, b) -> Boolean.compare(b.online, a.online))
                    .forEach(people::addElement);
            peopleList.repaint();
        }
        if (change == LiveState.Change.CHAT || change == LiveState.Change.ALL || chatShown != st.chat.size()) {
            showChat(st);
        }
    }

    private void showChat(LiveState st) {
        StyledDocument doc = chat.getStyledDocument();
        try {
            doc.remove(0, doc.getLength());
            DateFormat time = DateFormat.getTimeInstance(DateFormat.SHORT);
            if (st.chat.isEmpty()) {
                SimpleAttributeSet hint = new SimpleAttributeSet();
                StyleConstants.setForeground(hint, Color.GRAY);
                doc.insertString(0, tr("No messages yet. Say hi!"), hint);
            }
            for (LiveState.ChatMessage m : st.chat) {
                SimpleAttributeSet meta = new SimpleAttributeSet();
                StyleConstants.setForeground(meta, Color.GRAY);
                SimpleAttributeSet name = new SimpleAttributeSet();
                StyleConstants.setBold(name, true);
                StyleConstants.setForeground(name, st.colorOf(m.from).darker());
                SimpleAttributeSet body = new SimpleAttributeSet();
                if ("uploaded".equals(m.kind)) {
                    StyleConstants.setItalic(body, true);
                }
                doc.insertString(doc.getLength(), time.format(new Date(m.ts)) + " ", meta);
                doc.insertString(doc.getLength(), st.nameOf(m.from), name);
                doc.insertString(doc.getLength(), ": ", meta);
                doc.insertString(doc.getLength(), m.text + "\n", body);
            }
        } catch (BadLocationException e) {
            Logging.warn(e);
        }
        chat.setCaretPosition(doc.getLength());
        chatShown = st.chat.size();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** The host's menu on a person in the list: kick, ban, make host, remove host. */
    private final class HostMenu extends javax.swing.JPopupMenu {
        @Override
        public void show(Component invoker, int x, int y) {
            LiveSession s = LiveSession.current();
            if (s == null || !s.state.selfIsHost()) {
                return;
            }
            int i = peopleList.locationToIndex(new java.awt.Point(x, y));
            if (i >= 0 && peopleList.getCellBounds(i, i).contains(x, y)) {
                peopleList.setSelectedIndex(i);
            }
            removeAll();
            LiveState.Peer p = peopleList.getSelectedValue();
            LiveState.Peer me = s.state.peers.get(s.state.self);
            if (p != null && !p.id.equals(s.state.self)) {
                if (!p.host) {
                    add(tr("Make {0} a host", p.name)).addActionListener(e -> s.promote(p.id));
                    add(tr("Kick {0}", p.name)).addActionListener(e -> s.kick(p.id));
                    add(tr("Ban {0}…", p.name)).addActionListener(e -> {
                        int answer = javax.swing.JOptionPane.showConfirmDialog(this,
                                tr("Ban {0} for good? Everything they shared (edits, drawings, photos, chat) is "
                                        + "deleted, and they can''t come back with the same key.", p.name),
                                tr("Ban"), javax.swing.JOptionPane.OK_CANCEL_OPTION,
                                javax.swing.JOptionPane.WARNING_MESSAGE);
                        if (answer == javax.swing.JOptionPane.OK_OPTION) {
                            s.ban(p.id);
                        }
                    });
                } else if (me != null && me.owner && !p.owner) {
                    add(tr("Remove {0} as host", p.name)).addActionListener(e -> s.demote(p.id));
                }
            }
            if (getComponentCount() > 0) {
                addSeparator();
            }
            add(tr("Clear everyone''s sketches")).addActionListener(e -> s.clearSketches(false));
            super.show(invoker, x, y);
        }
    }

    /** A coloured dot. */
    private static final class Dot implements Icon {
        private final Color color;

        Dot(Color color) {
            this.color = color;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            g.setColor(color);
            g.fillOval(x + 1, y + 1, getIconWidth() - 2, getIconHeight() - 2);
        }

        @Override
        public int getIconWidth() {
            return 12;
        }

        @Override
        public int getIconHeight() {
            return 12;
        }
    }

    private static final class PeerRenderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected,
                boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            LiveSession s = LiveSession.current();
            LiveState.Peer p = (LiveState.Peer) value;
            StringBuilder text = new StringBuilder(p.name);
            if (s != null && p.id.equals(s.state.self)) {
                text.append(' ').append(tr("(you)"));
            }
            if (p.host) {
                text.append(" · ").append(tr("host"));
            }
            if (!p.editor) {
                text.append(" · ").append(tr("watching"));
            }
            if (s != null && p.id.equals(s.following())) {
                text.append(" · ").append(tr("following"));
            }
            if (s != null && p.editor) {
                int edits = s.state.edits.getOrDefault(p.id, java.util.Map.of()).size();
                if (edits > 0) {
                    text.append(" · ").append(trn("{0} edit", "{0} edits", edits, edits));
                }
            }
            if (!p.online) {
                text.append(" · ").append(tr("offline"));
                if (!selected) {
                    setForeground(Color.GRAY);
                }
            }
            setText(text.toString());
            setIcon(new Dot(p.online ? p.color : LiveLayer.withAlpha(p.color, 0x60)));
            // Names and client strings are other people's text, never markup.
            putClientProperty("html.disable", Boolean.TRUE);
            setToolTipText(p.client.isEmpty() ? null
                    : "<html>" + Utils.escapeReservedCharactersHTML(p.client) + "</html>");
            return this;
        }
    }
}
