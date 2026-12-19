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
            String initial = SessionLink.parse(clip).map(SessionLink::viewUrl).orElse("");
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
                ClipboardUtils.copyString(s.link.viewUrl());
                new Notification(tr("Link copied")).setDuration(Notification.TIME_SHORT).show();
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
            if (s.isHost()) {
                int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(),
                        tr("You started this session. Leaving ends it for everyone."), tr("End Live Session"),
                        JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
                if (answer != JOptionPane.OK_OPTION) {
                    return;
                }
            }
            LiveSession.leave(true);
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(LiveSession.current() != null);
        }
    }
}
