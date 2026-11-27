import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.MultipleGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Renders the SOSync app icons as PNG. Run: java tools/IconGen.java web/icons */
public class IconGen {

    public static void main(String[] args) throws Exception {
        File out = new File(args.length > 0 ? args[0] : "web/icons");
        out.mkdirs();
        write(new File(out, "icon-192.png"), 192, false);
        write(new File(out, "icon-512.png"), 512, false);
        write(new File(out, "icon-maskable-512.png"), 512, true);
        System.out.println("Icons written to " + out.getAbsolutePath());
    }

    static void write(File f, int size, boolean maskable) throws Exception {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        float s = size;
        RadialGradientPaint paint = new RadialGradientPaint(s * .35f, s * .28f, s * .8f,
                new float[]{0f, .55f, 1f},
                new Color[]{new Color(0xff5b69), new Color(0xe11d2e), new Color(0xa50f1b)},
                MultipleGradientPaint.CycleMethod.NO_CYCLE);
        g.setPaint(paint);
        if (maskable) g.fillRect(0, 0, size, size);
        else g.fill(new RoundRectangle2D.Float(0, 0, s, s, s * .45f, s * .45f));

        // Siren glyph on a 24-unit grid, centred; maskable icons keep it inside the 80% safe zone.
        float unit = s * (maskable ? .026f : .036f);
        float ox = s / 2 - 12 * unit, oy = s / 2 - 12.5f * unit;
        g.translate(ox, oy);
        g.scale(unit, unit);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D dome = new Path2D.Float();
        dome.moveTo(7, 18);
        dome.lineTo(7, 12);
        dome.append(new Arc2D.Float(7, 7, 10, 10, 180, -180, Arc2D.OPEN), true);
        dome.lineTo(17, 18);
        g.draw(dome);
        g.draw(new RoundRectangle2D.Float(5, 18, 14, 4, 2, 2));
        g.draw(new Line2D.Float(21, 12, 22, 12));
        g.draw(new Line2D.Float(2, 12, 3, 12));
        g.draw(new Line2D.Float(12, 2, 12, 3));
        g.draw(new Line2D.Float(18.5f, 4.5f, 18, 5));
        g.draw(new Line2D.Float(4.9f, 4.9f, 5.6f, 5.6f));
        g.dispose();
        ImageIO.write(img, "png", f);
    }
}
