package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;

import javax.swing.JMenu;
import javax.swing.JMenuItem;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MainMenu;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.io.remotecontrol.PermissionPrefWithDefault;
import org.openstreetmap.josm.io.remotecontrol.RemoteControl;
import org.openstreetmap.josm.plugins.Plugin;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Live sessions: share your pointer, view, unsaved edits and chat with other mappers and
 * watchers in real time, through the same server and protocol as osm-gpui.
 */
public class LiveSessionPlugin extends Plugin {
    static LiveActions.Start start;
    static LiveActions.Join join;
    static LiveActions.CopyLink copyLink;
    static LiveActions.Share share;
    static LiveActions.Leave leave;
    /** The sketch tool of the current map frame, or {@code null} before there is one. */
    static SketchMode sketch;

    public LiveSessionPlugin(PluginInformation info) {
        super(info);
        LiveSession.setPluginVersion(info.localversion == null ? "dev" : info.localversion);

        start = new LiveActions.Start();
        join = new LiveActions.Join();
        copyLink = new LiveActions.CopyLink();
        share = new LiveActions.Share();
        leave = new LiveActions.Leave();

        MainMenu menu = MainApplication.getMenu();
        if (menu != null) {
            JMenu sub = new JMenu(tr("Live Session"));
            sub.setIcon(ImageProvider.get("dialogs", "live", ImageProvider.ImageSizes.MENU));
            sub.add(new JMenuItem(start));
            sub.add(new JMenuItem(join));
            sub.add(new JMenuItem(copyLink));
            sub.add(new JMenuItem(share));
            sub.add(new JMenuItem(leave));
            menu.toolsMenu.addSeparator();
            menu.toolsMenu.add(sub);
        }

        PermissionPrefWithDefault.addPermissionPref(JoinLiveSessionHandler.PERMISSION);
        new RemoteControl().addRequestHandler(JoinLiveSessionHandler.COMMAND, JoinLiveSessionHandler.class);
    }

    @Override
    public void mapFrameInitialized(MapFrame oldFrame, MapFrame newFrame) {
        if (newFrame != null) {
            newFrame.addToggleDialog(new LiveSessionDialog());
            sketch = new SketchMode();
            newFrame.addMapMode(new org.openstreetmap.josm.gui.IconToggleButton(sketch));
            LiveSession s = LiveSession.current();
            if (s != null) {
                s.attachMap();
            }
        }
    }
}
