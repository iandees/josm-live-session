package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.Optional;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.datatransfer.ClipboardUtils;
import org.openstreetmap.josm.tools.Shortcut;

/** The Live Session menu's actions. */
final class LiveActions {
    private LiveActions() {
    }

    private abstract static class SessionAction extends JosmAction implements LiveSession.Listener {
        SessionAction(String name, String icon, String tooltip, String shortcutId) {
            super(name, icon, tooltip,
                    Shortcut.registerShortcut("live-session:" + shortcutId, tr("Live session: {0}", name),
                            KeyEvent.CHAR_UNDEFINED, Shortcut.NONE),
                    false, "live-session/" + shortcutId, false);
            LiveSession.addListener(this);
            updateEnabledState();
        }

        @Override
        public void sessionChanged(LiveSession session, LiveState.Change change) {
            updateEnabledState();
        }
    }

    /** Starts a session and copies its link. */
    static final class Start extends SessionAction {
        Start() {
            super(tr("Start Live Session"), "dialogs/live", tr("Share your pointer, view and unsaved edits with "
                    + "others in real time, and copy the link to share"), "start");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            LiveSession.startNew();
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(LiveSession.current() == null);
        }
    }

    /** Joins a session from a pasted link. */
    static final class Join extends SessionAction {
        Join() {
            // Side buttons need an icon.
            super(tr("Join Live Session…"), "openlocation", tr("Join a live session someone shared with you"), "join");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            String clip = ClipboardUtils.getClipboardStringContent();
            String initial = SessionLink.parse(clip).map(SessionLink::shareUrl).orElse("");
            Object answer = JOptionPane.showInputDialog(MainApplication.getMainFrame(),
                    tr("<html>Paste the link someone shared.<br>Everyone in the session will see your pointer, your "
                            + "view and your unsaved edits<br>(as a drawing; nothing is added to their data). Chat "
                            + "is shared too.</html>"),
                    tr("Join Live Session"), JOptionPane.PLAIN_MESSAGE, null, null, initial);
            if (answer == null) {
                return;
            }
            Optional<SessionLink> link = SessionLink.parse(answer.toString());
            if (link.isPresent()) {
                LiveSession.join(link.get());
            } else {
                new Notification(tr("That isn''t a live session link. It looks like https://live.mapki.com/s/abc123…"))
                        .setIcon(JOptionPane.WARNING_MESSAGE).show();
            }
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(true);
        }
    }

    /** Copies the session link. */
    static final class CopyLink extends SessionAction {
        CopyLink() {
            super(tr("Copy Live Session Link"), "copy", tr("Copy the link others use to watch or join"), "copy");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            LiveSession s = LiveSession.current();
            if (s != null) {
                ClipboardUtils.copyString(s.link.shareUrl());
                new Notification(tr("Link copied")).setDuration(Notification.TIME_SHORT).show();
            }
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(LiveSession.current() != null);
        }
    }

    /** Shows the link as a QR code, with the passcode. */
    static final class Share extends SessionAction {
        Share() {
            super(tr("Share Live Session…"), "copy", tr("Show the link as a QR code, with the passcode"), "share");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            LiveSession s = LiveSession.current();
            if (s != null) {
                ShareDialog.show(s);
            }
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(LiveSession.current() != null);
        }
    }

    /** Leaves the session; the host ends it for everyone. */
    static final class Leave extends SessionAction {
        Leave() {
            super(tr("Leave Live Session"), "cancel", tr("Stop sharing and leave the live session"), "leave");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            LiveSession s = LiveSession.current();
            if (s == null) {
                return;
            }
            if (!s.state.selfIsHost() && !s.isHost()) {
                LiveSession.leave(false);
                return;
            }
            askHost(s);
        }

        /** A host leaving: hand the session over to someone, end it, or leave it running. */
        private static void askHost(LiveSession s) {
            java.util.List<LiveState.Peer> others = s.state.othersOnline();
            java.util.Optional<LiveState.Peer> otherHost = others.stream().filter(p -> p.host).findFirst();
            String end = tr("End for everyone");
            String cancel = tr("Cancel");
            if (otherHost.isPresent()) {
                String leave = tr("Leave");
                int answer = JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
                        "<html>" + org.openstreetmap.josm.tools.Utils.escapeReservedCharactersHTML(
                                tr("{0} is also a host, so the session carries on without you.",
                                        otherHost.get().name)) + "</html>",
                        tr("Leave Live Session"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new Object[] {leave, end, cancel}, leave);
                if (answer == 0) {
                    LiveSession.leave(false);
                } else if (answer == 1) {
                    s.endForEveryone();
                }
            } else if (!others.isEmpty()) {
                String hand = tr("Hand over…");
                int answer = JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
                        tr("You are the host. Hand the session over to someone, or end it for everyone."),
                        tr("Leave Live Session"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new Object[] {hand, end, cancel}, hand);
                if (answer == 0) {
                    chooseSuccessor(s, others);
                } else if (answer == 1) {
                    s.endForEveryone();
                }
            } else {
                String keep = tr("Leave, keep it open");
                int answer = JOptionPane.showOptionDialog(MainApplication.getMainFrame(),
                        tr("Nobody else is here. The session stays open for up to 24 hours after the last person "
                                + "leaves, or you can end it now."),
                        tr("Leave Live Session"), JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                        new Object[] {keep, end, cancel}, end);
                if (answer == 0) {
                    LiveSession.leave(false);
                } else if (answer == 1) {
                    s.endForEveryone();
                }
            }
        }

        private static void chooseSuccessor(LiveSession s, java.util.List<LiveState.Peer> others) {
            String[] names = others.stream().map(p -> p.id + " · " + p.name).toArray(String[]::new);
            Object pick = JOptionPane.showInputDialog(MainApplication.getMainFrame(),
                    tr("Who should take over as host? You will leave once they have."), tr("Hand Over"),
                    JOptionPane.QUESTION_MESSAGE, null, names, names[0]);
            if (pick == null) {
                return;
            }
            for (int i = 0; i < names.length; i++) {
                if (names[i].equals(pick)) {
                    s.handOverTo(others.get(i).id);
                    return;
                }
            }
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(LiveSession.current() != null);
        }
    }
}
