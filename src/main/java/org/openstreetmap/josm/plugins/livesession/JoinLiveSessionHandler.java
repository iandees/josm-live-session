package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Optional;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.io.remotecontrol.PermissionPrefWithDefault;
import org.openstreetmap.josm.io.remotecontrol.handler.RequestHandler;
import org.openstreetmap.josm.tools.Utils;

/**
 * Remote Control {@code join_live_session?url=<link>}: what a live session page's "Join in my
 * editor" button sends. Any web page can send it, so it always asks before joining.
 */
public class JoinLiveSessionHandler extends RequestHandler.RawURLParseRequestHandler {
    /** The command. */
    public static final String COMMAND = "join_live_session";

    /**
     * Whether the command is accepted at all (Preferences › Remote Control). When it is, joining
     * still asks every time.
     */
    public static final PermissionPrefWithDefault PERMISSION = new PermissionPrefWithDefault(
            "remotecontrol.permission.join-live-session", true,
            tr("Join live sessions (asks each time; shares your pointer, view and unsaved edits)"));

    private SessionLink link;

    @Override
    protected void validateRequest() throws RequestHandlerBadRequestException {
        Optional<SessionLink> parsed = SessionLink.parse(args == null ? null : args.get("url"));
        if (!parsed.isPresent()) {
            throw new RequestHandlerBadRequestException(tr("The url must be a live session link (…/s/<id>)"));
        }
        link = parsed.get();
    }

    @Override
    protected void handleRequest() {
        SessionLink l = link;
        GuiHelper.runInEDT(() -> {
            LiveSession s = LiveSession.current();
            if (s != null && s.link.viewUrl().equals(l.viewUrl())) {
                return;
            }
            String from = sender == null ? "" : "<br>" + tr("Asked by: {0}", Utils.escapeReservedCharactersHTML(sender));
            String extra = s == null ? "" : "<br><br>" + tr("You will leave the session you are in now.");
            int answer = JOptionPane.showConfirmDialog(MainApplication.getMainFrame(),
                    "<html>" + tr("Join this live session?") + "<br><b>"
                            + Utils.escapeReservedCharactersHTML(l.viewUrl()) + "</b>" + from + "<br><br>"
                            + tr("Everyone in it will see your pointer, your view and your unsaved edits.") + extra
                            + "</html>",
                    tr("Join Live Session"), JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (answer == JOptionPane.OK_OPTION) {
                LiveSession.join(l);
            }
        });
    }

    @Override
    public String getPermissionMessage() {
        return tr("Remote Control has been asked to join a live session:") + "<br>" + (link == null ? ""
                : Utils.escapeReservedCharactersHTML(link.viewUrl()));
    }

    @Override
    public PermissionPrefWithDefault getPermissionPref() {
        return PERMISSION;
    }

    @Override
    public String[] getMandatoryParams() {
        return new String[] {"url"};
    }

    @Override
    public String getUsage() {
        return tr("joins a live session (the url must come last)");
    }

    @Override
    public String[] getUsageExamples() {
        return new String[] {"/join_live_session?url=https://live.mapki.com/s/abcdefgh12345678"};
    }
}
