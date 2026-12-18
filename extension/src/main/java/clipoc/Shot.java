package clipoc;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Paints a Repeater tab's request/response split pane into a PNG, off screen. */
final class Shot {
    private Shot() {
    }

    static byte[] png(Component tabPanel, double scale) throws Exception {
        byte[][] out = new byte[1][];
        Exception[] err = new Exception[1];
        Runnable paint = () -> {
            try {
                Component c = Ui.byName(tabPanel, "rrvSplitViewerSplitPane");
                if (c == null) throw new IOException("no rrvSplitViewerSplitPane in this tab");
                if (c.getWidth() <= 0 || c.getHeight() <= 0) throw new IOException("viewer has no size yet");
                int w = c.getWidth(), h = c.getHeight();
                BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                try {
                    g.setColor(c.getBackground() != null ? c.getBackground() : java.awt.Color.WHITE);
                    g.fillRect(0, 0, w, h);
                    // printAll paints the whole tree straight into our Graphics,
                    // bypassing Swing's on-screen buffers, so it works whether or
                    // not the Repeater tab is the one on screen.
                    c.printAll(g);
                } finally {
                    g.dispose();
                }
                // Always paint at 1x: Burp's editors place each text run using
                // 1x font metrics, so painting through a scaled Graphics leaves
                // gaps between runs ("Host :"). Enlarge the finished image
                // instead; whole-number factors copy pixels, so text stays sharp.
                if (scale != 1) {
                    int sw = (int) Math.round(w * scale), sh = (int) Math.round(h * scale);
                    BufferedImage big = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB);
                    Graphics2D bg = big.createGraphics();
                    try {
                        bg.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                                scale == Math.rint(scale)
                                        ? java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                                        : java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                        bg.drawImage(img, 0, 0, sw, sh, null);
                    } finally {
                        bg.dispose();
                    }
                    img = big;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ImageIO.write(img, "png", bos);
                out[0] = bos.toByteArray();
            } catch (Exception e) {
                err[0] = e;
            }
        };
        if (SwingUtilities.isEventDispatchThread()) paint.run();
        else SwingUtilities.invokeAndWait(paint);
        if (err[0] != null) throw err[0];
        return out[0];
    }
}
