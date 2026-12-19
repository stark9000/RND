import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * ToranDatPlayer - Java 8 Swing player for the "2k wifi" toran .dat files
 * (data/1.dat ... , bg/bg.dat, tg/tg.dat).
 *
 * File layout found by analysis (not an official spec):
 *   - Every frame is 6144 bytes = 2048 slots x 3 bytes (8 outputs x 256 pixels x RGB).
 *   - Header = fileSize % 6144 bytes (368 for data files, 512 for bg/tg).
 *   - Real LEDs sit in slots 48..2047 (2000 LEDs); the first 48 slots are empty.
 *   - Data bytes are 0 or 253 (a per-channel on/off mask). bg/tg hold real colours.
 *   - Round layout: 200 spokes x 10 LEDs, LED i -> spoke i/10, ring i%10.
 *
 * The way bg/tg combine with the data mask is NOT known, so several rules are offered.
 *
 * Build:  javac ToranDatPlayer.java      Run:  java ToranDatPlayer
 * Headless test:  java ToranDatPlayer --png out.png data/1.dat [frame] [mode 0-5]
 */
public class ToranDatPlayer {

    static final int FRAME_BYTES = 6144;
    static final int SLOTS = FRAME_BYTES / 3;

    static final String[] MODES = {
        "Raw mask colours (data only)",
        "B: any mask -> tg colour, else bg",
        "A: per channel pick tg / bg",
        "C: raw mask colours on bg",
        "bg only",
        "tg only"
    };
    static final String[] VIEWS = { "Round (spokes x rings)", "Grid (spokes x rings)" };

    // ------------------------------------------------------------------ file
    static class DatFile {
        final File file;
        final RandomAccessFile raf;
        final int header;
        final int frames;

        DatFile(File f) throws IOException {
            file = f;
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            if (len < FRAME_BYTES) {
                raf.close();
                throw new IOException("File is smaller than one frame (" + len + " bytes).");
            }
            header = (int) (len % FRAME_BYTES);
            frames = (int) ((len - header) / FRAME_BYTES);
        }

        void read(int frame, byte[] buf) throws IOException {
            if (frame < 0) frame = 0;
            if (frame >= frames) frame = frames - 1;
            raf.seek(header + (long) frame * FRAME_BYTES);
            raf.readFully(buf, 0, FRAME_BYTES);
        }

        void close() {
            try { raf.close(); } catch (IOException ignored) { }
        }
    }

    // ----------------------------------------------------------------- model
    static class Model {
        DatFile data, bg, tg;
        int frame = 0;
        int spokes = 200, perSpoke = 10, skip = 48, rotateDeg = 0;
        boolean flip = false;        // hub <-> rim
        boolean loopBgTg = true;     // bg/tg frame = frame % count, else hold last frame
        int mode = 1;
        int view = 0;
        int[] pix = new int[0];      // 0xFFRRGGBB, 0 = slot outside the frame
        String error = null;
        final byte[] d = new byte[FRAME_BYTES];
        final byte[] b = new byte[FRAME_BYTES];
        final byte[] t = new byte[FRAME_BYTES];

        int count() { return spokes * perSpoke; }

        static int sc(int v) {                    // 0/253 -> 0/255
            if (v == 0) return 0;
            return Math.min(255, (v * 255 + 126) / 253);
        }

        static int rgb(int r, int g, int bl) {
            return 0xFF000000 | (r << 16) | (g << 8) | bl;
        }

        void compute() {
            int n = count();
            if (pix.length != n) pix = new int[n];
            error = null;
            if (data == null) {
                java.util.Arrays.fill(pix, rgb(0, 0, 0));
                return;
            }
            try {
                data.read(frame, d);
                if (bg != null) bg.read(bgIndex(bg), b); else java.util.Arrays.fill(b, (byte) 0);
                if (tg != null) tg.read(bgIndex(tg), t); else java.util.Arrays.fill(t, (byte) 0);
            } catch (IOException ex) {
                error = ex.getMessage();
                return;
            }
            for (int i = 0; i < n; i++) {
                int o = (skip + i) * 3;
                if (o < 0 || o + 2 >= FRAME_BYTES) { pix[i] = 0; continue; }
                int dr = d[o] & 255, dg = d[o + 1] & 255, db = d[o + 2] & 255;
                int br = b[o] & 255, bgc = b[o + 1] & 255, bb = b[o + 2] & 255;
                int tr = t[o] & 255, tgc = t[o + 1] & 255, tb = t[o + 2] & 255;
                boolean any = (dr | dg | db) != 0;
                int c;
                switch (mode) {
                    case 0: c = rgb(sc(dr), sc(dg), sc(db)); break;
                    case 1: c = any ? rgb(tr, tgc, tb) : rgb(br, bgc, bb); break;
                    case 2: c = rgb(dr != 0 ? tr : br, dg != 0 ? tgc : bgc, db != 0 ? tb : bb); break;
                    case 3: c = any ? rgb(sc(dr), sc(dg), sc(db)) : rgb(br, bgc, bb); break;
                    case 4: c = rgb(br, bgc, bb); break;
                    default: c = rgb(tr, tgc, tb); break;
                }
                pix[i] = c;
            }
        }

        private int bgIndex(DatFile f) {
            return loopBgTg ? frame % f.frames : Math.min(frame, f.frames - 1);
        }
    }

    // ---------------------------------------------------------------- canvas
    static class Canvas extends JPanel {
        final Model m;

        Canvas(Model m) {
            this.m = m;
            setBackground(new Color(12, 12, 12));
            setPreferredSize(new Dimension(760, 760));
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight();
            g.setColor(getBackground());
            g.fillRect(0, 0, w, h);
            int[] pix = m.pix;
            int spokes = Math.max(1, m.spokes), per = Math.max(1, m.perSpoke);
            if (m.view == 0) paintRound(g, pix, spokes, per, w, h);
            else paintGrid(g, pix, spokes, per, w, h);
            if (m.data == null) {
                g.setColor(new Color(170, 170, 170));
                g.drawString("Click \"Open data...\" and choose a data/*.dat file", 20, 24);
            }
            g.dispose();
        }

        private void paintRound(Graphics2D g, int[] pix, int spokes, int per, int w, int h) {
            double cx = w / 2.0, cy = h / 2.0;
            double R = Math.min(w, h) / 2.0 - 12;
            double r0 = R * 0.14;
            double step = per > 1 ? (R - r0) / (per - 1) : 0;
            double dot = Math.max(1.2, Math.min(R * Math.PI / spokes * 0.55, per > 1 ? step * 0.45 : 6));
            double rot = Math.toRadians(m.rotateDeg);
            for (int i = 0; i < pix.length; i++) {
                int c = pix[i];
                if (c == 0) continue;
                int spoke = i / per, k = i % per;
                if (m.flip) k = per - 1 - k;
                double ang = rot - Math.PI / 2 + 2 * Math.PI * spoke / spokes;
                double rad = per > 1 ? r0 + step * k : R;
                double x = cx + rad * Math.cos(ang), y = cy + rad * Math.sin(ang);
                g.setColor((c & 0xFFFFFF) == 0 ? new Color(35, 35, 35) : new Color(c));
                g.fill(new java.awt.geom.Ellipse2D.Double(x - dot, y - dot, dot * 2, dot * 2));
            }
        }

        private void paintGrid(Graphics2D g, int[] pix, int spokes, int per, int w, int h) {
            double cw = (w - 24.0) / spokes, ch = (h - 24.0) / per;
            double cell = Math.max(1, Math.min(cw, ch));
            double x0 = (w - cell * spokes) / 2, y0 = (h - cell * per) / 2;
            for (int i = 0; i < pix.length; i++) {
                int c = pix[i];
                if (c == 0) continue;
                int spoke = i / per, k = i % per;
                if (m.flip) k = per - 1 - k;
                g.setColor((c & 0xFFFFFF) == 0 ? new Color(35, 35, 35) : new Color(c));
                int x = (int) Math.round(x0 + spoke * cell), y = (int) Math.round(y0 + k * cell);
                int s = (int) Math.max(1, Math.ceil(cell) - (cell > 4 ? 1 : 0));
                g.fillRect(x, y, s, s);
            }
        }
    }

    // ------------------------------------------------------------------- app
    static class App extends JFrame {
        final Model m = new Model();
        final Canvas canvas = new Canvas(m);
        final JSlider slider = new JSlider(0, 0, 0);
        final JLabel status = new JLabel(" ");
        final JLabel frameLabel = new JLabel("frame 0 / 0");
        final JButton playBtn = new JButton("Play");
        final JSpinner fpsSpin = new JSpinner(new SpinnerNumberModel(25, 1, 240, 1));
        final JCheckBox loopBox = new JCheckBox("Loop", true);
        final JCheckBox bgLoopBox = new JCheckBox("bg/tg loop", true);
        final JCheckBox flipBox = new JCheckBox("Hub<->rim flip");
        final JSpinner spokeSpin = new JSpinner(new SpinnerNumberModel(200, 1, 2048, 1));
        final JSpinner perSpin = new JSpinner(new SpinnerNumberModel(10, 1, 256, 1));
        final JSpinner skipSpin = new JSpinner(new SpinnerNumberModel(48, 0, 2047, 1));
        final JSpinner rotSpin = new JSpinner(new SpinnerNumberModel(0, -360, 360, 1));
        final JComboBox<String> modeBox = new JComboBox<String>(MODES);
        final JComboBox<String> viewBox = new JComboBox<String>(VIEWS);
        final Timer timer;
        boolean adjusting = false;
        File lastDir = null;

        App() {
            super("Toran .dat player");
            setDefaultCloseOperation(EXIT_ON_CLOSE);
            timer = new Timer(40, e -> tick());
            modeBox.setSelectedIndex(m.mode);

            JButton openData = new JButton("Open data...");
            JButton openBg = new JButton("Open bg...");
            JButton openTg = new JButton("Open tg...");
            JButton clearBgTg = new JButton("Clear bg/tg");
            JButton prev = new JButton("<");
            JButton next = new JButton(">");
            JButton savePng = new JButton("Save PNG...");

            openData.addActionListener(e -> chooseFile("data", 0));
            openBg.addActionListener(e -> chooseFile("bg", 1));
            openTg.addActionListener(e -> chooseFile("tg", 2));
            clearBgTg.addActionListener(e -> {
                closeQuiet(m.bg); closeQuiet(m.tg);
                m.bg = null; m.tg = null;
                refresh();
            });
            playBtn.addActionListener(e -> togglePlay());
            prev.addActionListener(e -> step(-1));
            next.addActionListener(e -> step(1));
            savePng.addActionListener(e -> savePng());

            slider.addChangeListener(e -> {
                if (adjusting) return;
                m.frame = slider.getValue();
                refresh();
            });
            fpsSpin.addChangeListener(e -> timer.setDelay(1000 / (Integer) fpsSpin.getValue()));
            bgLoopBox.addActionListener(e -> { m.loopBgTg = bgLoopBox.isSelected(); refresh(); });
            flipBox.addActionListener(e -> { m.flip = flipBox.isSelected(); refresh(); });
            modeBox.addActionListener(e -> { m.mode = modeBox.getSelectedIndex(); refresh(); });
            viewBox.addActionListener(e -> { m.view = viewBox.getSelectedIndex(); refresh(); });
            javax.swing.event.ChangeListener layoutL = e -> {
                m.spokes = (Integer) spokeSpin.getValue();
                m.perSpoke = (Integer) perSpin.getValue();
                m.skip = (Integer) skipSpin.getValue();
                m.rotateDeg = (Integer) rotSpin.getValue();
                refresh();
            };
            spokeSpin.addChangeListener(layoutL);
            perSpin.addChangeListener(layoutL);
            skipSpin.addChangeListener(layoutL);
            rotSpin.addChangeListener(layoutL);

            JPanel row1 = flow(openData, openBg, openTg, clearBgTg, new JLabel("  Colour:"), modeBox,
                    new JLabel("View:"), viewBox, savePng);
            JPanel row2 = flow(prev, playBtn, next, slider, frameLabel, new JLabel("FPS"), fpsSpin, loopBox, bgLoopBox);
            slider.setPreferredSize(new Dimension(330, 24));
            JPanel row3 = flow(new JLabel("Spokes"), spokeSpin, new JLabel("LEDs/spoke"), perSpin,
                    new JLabel("Skip slots"), skipSpin, new JLabel("Rotate\u00B0"), rotSpin, flipBox);

            JPanel top = new JPanel(new GridLayout(3, 1));
            top.add(row1); top.add(row2); top.add(row3);
            JPanel bottom = new JPanel(new BorderLayout());
            bottom.setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));
            bottom.add(status, BorderLayout.CENTER);

            setLayout(new BorderLayout());
            add(top, BorderLayout.NORTH);
            add(canvas, BorderLayout.CENTER);
            add(bottom, BorderLayout.SOUTH);

            bindKey("SPACE", () -> togglePlay());
            bindKey("LEFT", () -> step(-1));
            bindKey("RIGHT", () -> step(1));

            pack();
            setLocationRelativeTo(null);
            refresh();
        }

        static JPanel flow(Component... cs) {
            JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
            for (Component c : cs) p.add(c);
            return p;
        }

        void bindKey(String key, Runnable r) {
            JRootPane rp = getRootPane();
            rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(key), key);
            rp.getActionMap().put(key, new AbstractAction() {
                public void actionPerformed(ActionEvent e) { r.run(); }
            });
        }

        void chooseFile(String what, int slot) {
            JFileChooser fc = new JFileChooser(lastDir);
            fc.setDialogTitle("Open " + what + " .dat file");
            fc.setFileFilter(new FileNameExtensionFilter("Toran .dat files (*.dat)", "dat"));
            if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            File f = fc.getSelectedFile();
            lastDir = f.getParentFile();
            try {
                loadInto(f, slot);
                if (slot == 0) autoLoadBgTg(f);
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Cannot open file", JOptionPane.ERROR_MESSAGE);
            }
            refresh();
        }

        void loadInto(File f, int slot) throws IOException {
            DatFile nf = new DatFile(f);
            if (slot == 0) { closeQuiet(m.data); m.data = nf; m.frame = 0; }
            else if (slot == 1) { closeQuiet(m.bg); m.bg = nf; }
            else { closeQuiet(m.tg); m.tg = nf; }
        }

        /** Looks for ../bg/bg.dat, ../tg/tg.dat (or bg.dat/tg.dat next to the data file). */
        void autoLoadBgTg(File dataFile) {
            File dir = dataFile.getParentFile();
            if (dir == null) return;
            File root = dir.getParentFile();
            File[] bgC = { root == null ? null : new File(root, "bg/bg.dat"), new File(dir, "bg.dat") };
            File[] tgC = { root == null ? null : new File(root, "tg/tg.dat"), new File(dir, "tg.dat") };
            try {
                for (File f : bgC) if (f != null && f.isFile()) { loadInto(f, 1); break; }
                for (File f : tgC) if (f != null && f.isFile()) { loadInto(f, 2); break; }
            } catch (IOException ignored) { }
        }

        static void closeQuiet(DatFile f) { if (f != null) f.close(); }

        void togglePlay() {
            if (timer.isRunning()) { timer.stop(); playBtn.setText("Play"); }
            else if (m.data != null) { timer.setDelay(1000 / (Integer) fpsSpin.getValue()); timer.start(); playBtn.setText("Pause"); }
        }

        void step(int d) {
            if (m.data == null) return;
            m.frame = Math.floorMod(m.frame + d, m.data.frames);
            refresh();
        }

        void tick() {
            if (m.data == null) return;
            int nf = m.frame + 1;
            if (nf >= m.data.frames) {
                if (loopBox.isSelected()) nf = 0;
                else { timer.stop(); playBtn.setText("Play"); return; }
            }
            m.frame = nf;
            refresh();
        }

        void refresh() {
            adjusting = true;
            int max = m.data == null ? 0 : m.data.frames - 1;
            slider.setMaximum(Math.max(0, max));
            slider.setValue(Math.min(m.frame, Math.max(0, max)));
            adjusting = false;
            m.compute();
            frameLabel.setText("frame " + m.frame + " / " + (m.data == null ? 0 : m.data.frames));
            StringBuilder sb = new StringBuilder();
            if (m.data == null) sb.append("No data file loaded.");
            else {
                sb.append(m.data.file.getName()).append(": ").append(m.data.frames).append(" frames, header ")
                  .append(m.data.header).append(" bytes");
            }
            sb.append("   |   bg: ").append(m.bg == null ? "-" : m.bg.frames + " frames");
            sb.append("   tg: ").append(m.tg == null ? "-" : m.tg.frames + " frames");
            sb.append("   |   LEDs shown: ").append(m.count());
            if (m.skip + m.count() > SLOTS) sb.append("  (layout runs past slot 2047, extra LEDs hidden)");
            if (m.error != null) sb.append("   |   read error: ").append(m.error);
            status.setText(sb.toString());
            canvas.repaint();
        }

        void savePng() {
            JFileChooser fc = new JFileChooser(lastDir);
            fc.setDialogTitle("Save current frame as PNG");
            fc.setFileFilter(new FileNameExtensionFilter("PNG image (*.png)", "png"));
            fc.setSelectedFile(new File("frame_" + m.frame + ".png"));
            if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
            File f = fc.getSelectedFile();
            if (!f.getName().toLowerCase().endsWith(".png")) f = new File(f.getPath() + ".png");
            if (f.exists() && JOptionPane.showConfirmDialog(this, f.getName() + " exists. Overwrite?",
                    "Save PNG", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            try {
                writePng(canvas, f);
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Save failed", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    static void writePng(Canvas c, File f) throws IOException {
        int w = Math.max(1, c.getWidth()), h = Math.max(1, c.getHeight());
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.paint(g);
        g.dispose();
        javax.imageio.ImageIO.write(img, "png", f);
    }

    // ------------------------------------------------------------------ main
    public static void main(String[] args) throws Exception {
        if (args.length >= 3 && "--png".equals(args[0])) {      // headless test / batch render
            System.setProperty("java.awt.headless", "true");
            Model m = new Model();
            m.data = new DatFile(new File(args[2]));
            File root = new File(args[2]).getAbsoluteFile().getParentFile().getParentFile();
            File bgF = new File(root, "bg/bg.dat"), tgF = new File(root, "tg/tg.dat");
            if (bgF.isFile()) m.bg = new DatFile(bgF);
            if (tgF.isFile()) m.tg = new DatFile(tgF);
            m.frame = args.length > 3 ? Integer.parseInt(args[3]) : 0;
            m.mode = args.length > 4 ? Integer.parseInt(args[4]) : 1;
            m.compute();
            Canvas c = new Canvas(m);
            c.setSize(760, 760);
            writePng(c, new File(args[1]));
            System.out.println("wrote " + args[1] + "  (" + m.data.frames + " frames, header " + m.data.header + ")");
            return;
        }
        SwingUtilities.invokeLater(() -> {
            try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
            new App().setVisible(true);
        });
    }
}
