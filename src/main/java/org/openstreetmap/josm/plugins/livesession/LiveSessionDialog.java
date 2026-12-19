package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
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

import org.openstreetmap.josm.gui.SideButton;
import org.openstreetmap.josm.gui.dialogs.ToggleDialog;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Shortcut;

/** The Live Session panel: who is here, chat, and the session's buttons. */
public class LiveSessionDialog extends ToggleDialog implements LiveSession.Listener {
    private final JLabel status = new JLabel();
    private final DefaultListModel<LiveState.Peer> people = new DefaultListModel<>();
    private final JList<LiveState.Peer> peopleList = new JList<>(people);
    private final JTextPane chat = new JTextPane();
    private final JTextField input = new JTextField();
    private final JToggleButton pin = new JToggleButton(ImageProvider.get("dialogs", "live", ImageProvider.ImageSizes.SMALLICON));
    private final JButton send = new JButton(tr("Send"));
    private int chatShown = -1;

    public LiveSessionDialog() {
        super(tr("Live Session"), "live", tr("People, chat and sharing for a live session"),
                Shortcut.registerShortcut("subwindow:livesession", tr("Windows: {0}", tr("Live Session")),
                        KeyEvent.CHAR_UNDEFINED, Shortcut.NONE),
                200);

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
        input.addActionListener(e -> sendChat());
        send.addActionListener(e -> sendChat());
        pin.setToolTipText(tr("Pin the next message to the map where your pointer is"));

        JPanel inputRow = new JPanel(new BorderLayout(4, 0));
        inputRow.add(pin, BorderLayout.WEST);
        inputRow.add(input, BorderLayout.CENTER);
        inputRow.add(send, BorderLayout.EAST);

        JPanel chatPanel = new JPanel(new BorderLayout(0, 4));
        chatPanel.add(new JScrollPane(chat), BorderLayout.CENTER);
        chatPanel.add(inputRow, BorderLayout.SOUTH);

        JScrollPane peopleScroll = new JScrollPane(peopleList);
        peopleScroll.setPreferredSize(new Dimension(200, 90));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, peopleScroll, chatPanel);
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
        s.sendChat(input.getText(), pin.isSelected());
        input.setText("");
        pin.setSelected(false);
    }

    private void refresh(LiveSession s, LiveState.Change change) {
        boolean active = s != null;
        input.setEnabled(active);
        send.setEnabled(active);
        pin.setEnabled(active);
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
            default:
                state = tr("Connecting…");
        }
        String title = st.title == null || st.title.isEmpty() ? "" : " · " + st.title;
        String error = st.lastError == null ? "" : " · " + st.lastError;
        status.setText("<html><b>" + escape(state) + "</b>" + escape(title) + "<br><small>" + escape(s.link.viewUrl())
                + escape(error) + "</small></html>");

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
                doc.insertString(doc.getLength(), (m.at != null ? " 📍" : "") + ": ", meta);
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
            setToolTipText(p.client);
            return this;
        }
    }
}
