package org.openstreetmap.josm.plugins.livesession;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.image.BufferedImage;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.datatransfer.ClipboardUtils;
import org.openstreetmap.josm.tools.Logging;

/**
 * Shows how to invite people: a QR code of the link (so phones can join quickly), the link, and the
 * passcode, hidden until asked for, with a button to copy each. The link carries the passcode unless
 * the person unticks that, in which case they give the passcode separately.
 */
final class ShareDialog {
    /** Pixels per QR module, and modules of white around it. */
    private static final int SCALE = 6;
    private static final int QUIET = 4;

    private ShareDialog() {
    }

    static void show(LiveSession session) {
        SessionLink link = session.link;
        JLabel qr = new JLabel();
        JTextField url = new JTextField(34);
        url.setEditable(false);
        JCheckBox includePasscode = new JCheckBox(tr("Include the passcode in the link"), true);
        includePasscode.setVisible(link.passcode != null);
        Runnable refresh = () -> {
            String shown = includePasscode.isSelected() ? link.shareUrl() : link.viewUrl();
            url.setText(shown);
            url.setCaretPosition(0);
            qr.setIcon(qrIcon(shown));
        };
        includePasscode.addActionListener(e -> refresh.run());
        refresh.run();

        JButton copyLink = new JButton(tr("Copy link"));
        copyLink.addActionListener(e -> {
            ClipboardUtils.copyString(url.getText());
            new Notification(tr("Link copied")).setDuration(Notification.TIME_SHORT).show();
        });
        JPanel linkRow = new JPanel(new BorderLayout(4, 0));
        linkRow.add(url, BorderLayout.CENTER);
        linkRow.add(copyLink, BorderLayout.EAST);

        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        JPanel qrRow = new JPanel(new FlowLayout(FlowLayout.CENTER));
        qrRow.add(qr);
        content.add(qrRow);
        content.add(linkRow);
        content.add(includePasscode);

        if (link.passcode != null) {
            JPasswordField code = new JPasswordField(link.passcode, 12);
            code.setEditable(false);
            char hidden = code.getEchoChar();
            JCheckBox reveal = new JCheckBox(tr("Show"));
            reveal.addActionListener(e -> code.setEchoChar(reveal.isSelected() ? (char) 0 : hidden));
            JButton copyCode = new JButton(tr("Copy passcode"));
            copyCode.addActionListener(e -> {
                ClipboardUtils.copyString(link.passcode);
                new Notification(tr("Passcode copied")).setDuration(Notification.TIME_SHORT).show();
            });
            JPanel codeRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
            codeRow.add(new JLabel(tr("Passcode:")));
            codeRow.add(code);
            codeRow.add(reveal);
            codeRow.add(copyCode);
            content.add(codeRow);
        } else {
            content.add(new JLabel(tr("This session has no passcode: anyone with the link can join.")));
        }
        content.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        JOptionPane.showMessageDialog(MainApplication.getMainFrame(), content, tr("Share Live Session"),
                JOptionPane.PLAIN_MESSAGE);
    }

    private static javax.swing.Icon qrIcon(String text) {
        try {
            return new javax.swing.ImageIcon(render(QrCode.encode(text)));
        } catch (IllegalArgumentException e) {
            Logging.warn(e);
            return null;
        }
    }

    /** The modules as an image, black on white with a quiet zone. */
    static BufferedImage render(boolean[][] modules) {
        int size = (modules.length + 2 * QUIET) * SCALE;
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int row = y / SCALE - QUIET;
                int col = x / SCALE - QUIET;
                boolean dark = row >= 0 && col >= 0 && row < modules.length && col < modules.length
                        && modules[row][col];
                image.setRGB(x, y, dark ? Color.BLACK.getRGB() : Color.WHITE.getRGB());
            }
        }
        return image;
    }
}
