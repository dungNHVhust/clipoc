package clipoc;

import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/** Swing tree helpers for the parts of Burp that Montoya does not expose. Call on the EDT. */
final class Ui {
    private Ui() {
    }

    static List<AbstractButton> findButtons(Component root, String text) {
        List<AbstractButton> out = new ArrayList<>();
        walk(root, c -> {
            if (c instanceof AbstractButton b && b.getText() != null && b.getText().trim().equals(text)) out.add(b);
        });
        return out;
    }

    /** Repeater's own tab bar: the secondarySuiteTabBar under the main "Repeater" tab. */
    static JTabbedPane repeaterTabs(Component frame) {
        Component main = byName(frame, "burpTabBar");
        if (!(main instanceof JTabbedPane tp)) return null;
        for (int i = 0; i < tp.getTabCount(); i++) {
            if ("Repeater".equals(tp.getTitleAt(i))) {
                Component sub = byName(tp.getComponentAt(i), "secondarySuiteTabBar");
                return sub instanceof JTabbedPane s ? s : null;
            }
        }
        return null;
    }

    static Component byName(Component root, String name) {
        Component[] hit = new Component[1];
        walk(root, c -> {
            if (hit[0] == null && name.equals(c.getName())) hit[0] = c;
        });
        return hit[0];
    }

    static String text(Component c) {
        if (c instanceof JLabel l) return l.getText();
        if (c instanceof AbstractButton b) return b.getText();
        return null;
    }

    /** Press a component the way a mouse would; Burp's buttons are not all AbstractButtons. */
    static void click(Component c) {
        if (c == null) return;
        AbstractButton[] inner = new AbstractButton[1];
        walk(c, k -> {
            if (inner[0] == null && k instanceof AbstractButton b) inner[0] = b;
        });
        if (inner[0] != null) {
            inner[0].doClick();
            return;
        }
        int x = Math.max(1, c.getWidth() / 2), y = Math.max(1, c.getHeight() / 2);
        long t = System.currentTimeMillis();
        for (int id : new int[]{MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED}) {
            int count = id == MouseEvent.MOUSE_ENTERED ? 0 : 1;
            int mods = id == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0;
            c.dispatchEvent(new MouseEvent(c, id, t, mods, x, y, count, false, MouseEvent.BUTTON1));
        }
    }

    interface Visitor {
        void visit(Component c);
    }

    static void walk(Component c, Visitor v) {
        if (c == null) return;
        v.visit(c);
        if (c instanceof Container ct) {
            for (Component ch : ct.getComponents()) walk(ch, v);
        }
    }

    /** One line per component; with match, only lines whose label contains it (plus their ancestors' depth). */
    static void dump(Component c, int depth, int maxDepth, String match, StringBuilder sb) {
        if (c == null || depth > maxDepth) return;
        String label = label(c);
        String line = "  ".repeat(depth) + c.getClass().getName()
                + (c.getName() != null ? " name=" + c.getName() : "")
                + (label.isEmpty() ? "" : " \"" + label + "\"")
                + (c.isShowing() ? "" : " [hidden]")
                + " " + c.getWidth() + "x" + c.getHeight();
        if (match.isEmpty() || line.contains(match)) sb.append(line).append('\n');
        if (c instanceof JTabbedPane tp) {
            for (int i = 0; i < tp.getTabCount(); i++) {
                String t = "  ".repeat(depth + 1) + "tab[" + i + "] \"" + tp.getTitleAt(i) + "\"" + (i == tp.getSelectedIndex() ? " *" : "");
                if (match.isEmpty() || t.contains(match)) sb.append(t).append('\n');
            }
        }
        if (c instanceof Container ct) {
            for (Component ch : ct.getComponents()) dump(ch, depth + 1, maxDepth, match, sb);
        }
    }

    private static String label(Component c) {
        String s = null;
        if (c instanceof AbstractButton b) s = b.getText();
        else if (c instanceof JLabel l) s = l.getText();
        if (s == null) return "";
        s = s.replace('\n', ' ');
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }
}
