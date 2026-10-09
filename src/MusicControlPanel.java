import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import javax.swing.plaf.basic.BasicSliderUI;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Music Control Panel
 * Update from original MusicControlPanel Class
 *
 * @author li1345825138
 * @date 11/24/2022
 */
public class MusicControlPanel extends JPanel implements ActionListener {
    // Default Module set up for JList
    private DefaultListModel<String> defaultModule;

    // Store all wav music file in list
    private JList<String> musicList;

    // Scroll Panel to display value on musicList
    private JScrollPane musicListScrollPanel;

    // display select music title
    private JLabel selectMusicTitle;

    // Play and Pause Button (Pause function not implement yet)
    private JButton playPauseMusicBtn;

    // Stop current playing music
    private JButton stopMusicBtn;

    // Refresh Music List Button
    private JButton refreshMusicListBtn;

    // loop current playing music check box
    private JCheckBox loopCheckBox;

    // Progress bar components
    private JSlider progressSlider;
    private JLabel currentTimeLabel;
    private JLabel totalTimeLabel;
    private volatile boolean isSeeking = false;

    // music files locate root path
    private String musicPath;

    // music virtual thread replace thread pool
    private ExecutorService virtualMusicThreadService;

    // music play thread
    private AudioStreamRunnable musicRunnable;

    // is current music thread pause
    private volatile boolean isPause;

    /**
     * Music Control Panel Constructor
     * @param musicsPath the root of music files locate path
     */
    public MusicControlPanel(String musicsPath) {
        setLayout(null);
        this.virtualMusicThreadService = Executors.newVirtualThreadPerTaskExecutor();
        this.musicPath = musicsPath;
        this.isPause = false;
        setUpComponents();
        this.musicRunnable = new AudioStreamRunnable();
    }

    /**
     * Return all wav format music file
     * @return a string array of all the files that are WAV format
     */
    private String[] getMusicList() {
        File musicFiles = new File(musicPath);
        if (!musicFiles.exists()) {
            musicFiles.mkdir();
            JOptionPane.showMessageDialog(this, "songs directory is not exists, auto create", "Warning", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        String[] musicNames = musicFiles.list((dir, name) -> name.endsWith(".wav"));
        if (musicNames == null) return null;
        for (int i = 0; i < musicNames.length; i++)
            musicNames[i] = musicNames[i].replace(".wav", "");
        return musicNames;
    }

    /**
     * Set up all Component on Panel
     */
    private void setUpComponents () {
        // Set up Music List Panel
        this.defaultModule = new DefaultListModel<>();
        String[] musicListNames = getMusicList();
        if (musicListNames == null || musicListNames.length == 0) {
            JOptionPane.showMessageDialog(this, "There is no wav music files on songs/ directory", "Warning", JOptionPane.WARNING_MESSAGE);
        } else {
            this.defaultModule.addAll(List.of(musicListNames));
        }
        this.musicList = new JList<>(this.defaultModule);
        this.musicList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        this.musicList.setFocusable(false);
        this.musicList.addListSelectionListener((e) -> this.selectMusicTitle.setText(this.musicList.getSelectedValue()));
        this.musicListScrollPanel = new JScrollPane();
        this.musicListScrollPanel.setViewportView(this.musicList);
        this.musicListScrollPanel.setBounds(10, 10, 191, 261);
        this.musicListScrollPanel.setFocusable(false);
        this.add(this.musicListScrollPanel);

        // Set up Music Label, if one music been select from music panel, display music name
        this.selectMusicTitle = new JLabel("<== Select Music From Left Side First");
        this.selectMusicTitle.setBounds(230, 20, 331, 21);
        this.selectMusicTitle.setHorizontalAlignment(SwingConstants.CENTER);
        this.add(this.selectMusicTitle);

        this.refreshMusicListBtn = new JButton("Refresh Music List");
        this.refreshMusicListBtn.setFocusable(false);
        this.refreshMusicListBtn.setBounds(250, 130, 171, 31);
        this.refreshMusicListBtn.addActionListener(this);
        this.add(this.refreshMusicListBtn);

        this.playPauseMusicBtn = new JButton("Play");
        this.playPauseMusicBtn.setFocusable(false);
        this.playPauseMusicBtn.addActionListener(this);
        this.playPauseMusicBtn.setBounds(250, 90, 81, 31);
        this.add(this.playPauseMusicBtn);

        this.stopMusicBtn = new JButton("Stop");
        this.stopMusicBtn.setFocusable(false);
        this.stopMusicBtn.setEnabled(false);
        this.stopMusicBtn.addActionListener(this);
        this.stopMusicBtn.setBounds(340, 90, 81, 31);
        this.add(this.stopMusicBtn);

        this.loopCheckBox = new JCheckBox("Repeat", false);
        this.loopCheckBox.setFocusable(false);
        this.loopCheckBox.setBounds(440, 90, 81, 21);
        this.loopCheckBox.addActionListener(this);
        this.loopCheckBox.setEnabled(false);
        this.add(this.loopCheckBox);

        // Set up Progress Bar with custom SeekBarUI
        this.currentTimeLabel = new JLabel("0:00");
        this.currentTimeLabel.setBounds(230, 172, 50, 21);
        this.currentTimeLabel.setHorizontalAlignment(SwingConstants.CENTER);
        this.currentTimeLabel.setFont(this.currentTimeLabel.getFont().deriveFont(11f));
        this.add(this.currentTimeLabel);

        this.progressSlider = new JSlider(0, 100, 0);
        this.progressSlider.setUI(new SeekBarUI(this.progressSlider));
        this.progressSlider.setBounds(280, 168, 241, 32);
        this.progressSlider.setFocusable(false);
        this.progressSlider.setEnabled(false);
        this.progressSlider.setOpaque(false);
        this.progressSlider.addChangeListener(new ChangeListener() {
            @Override
            public void stateChanged(ChangeEvent e) {
                if (!progressSlider.getValueIsAdjusting() && isSeeking && musicRunnable != null) {
                    long totalDuration = musicRunnable.getTotalDuration();
                    if (totalDuration > 0) {
                        long newPosition = (long) ((progressSlider.getValue() / 100.0) * totalDuration);
                        musicRunnable.setPosition(newPosition);
                    }
                    isSeeking = false;
                }
            }
        });
        // Mouse listener to detect drag start/end
        this.progressSlider.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                isSeeking = true;
            }
            @Override
            public void mouseReleased(MouseEvent e) {
                if (isSeeking) {
                    isSeeking = false;
                    if (musicRunnable != null) {
                        long totalDuration = musicRunnable.getTotalDuration();
                        if (totalDuration > 0) {
                            long newPosition = (long) ((progressSlider.getValue() / 100.0) * totalDuration);
                            musicRunnable.setPosition(newPosition);
                        }
                    }
                }
            }
        });
        this.add(this.progressSlider);

        this.totalTimeLabel = new JLabel("0:00");
        this.totalTimeLabel.setBounds(525, 172, 50, 21);
        this.totalTimeLabel.setHorizontalAlignment(SwingConstants.CENTER);
        this.totalTimeLabel.setFont(this.totalTimeLabel.getFont().deriveFont(11f));
        this.add(this.totalTimeLabel);

        // this.addKeyListener(this);
        this.setFocusable(true);

        // Add keyboard listener for space key to play/pause
        this.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_SPACE) {
                    // Only handle if music is playing or paused
                    if (musicRunnable != null && (musicRunnable.isPlaying() || isPause)) {
                        if (isPause) {
                            // Resume from pause
                            playPauseMusicBtn.doClick();
                        } else {
                            // Pause
                            playPauseMusicBtn.doClick();
                        }
                    }
                }
            }
        });
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        switch (e.getActionCommand()) {
            case "Play" -> {
                if (this.selectMusicTitle.getText() == null || this.selectMusicTitle.getText().isEmpty() || this.selectMusicTitle.getText().equals("<== Select Music From Left Side First"))
                    return;
                if (this.isPause) {
                    this.musicRunnable.setRepeat(this.loopCheckBox.isSelected());
                    this.virtualMusicThreadService.execute(this.musicRunnable);
                    this.playPauseMusicBtn.setText("Pause");
                    this.loopCheckBox.setEnabled(true);
                    this.setProgressEnabled(true);
                    this.isPause = false;
                    return;
                }
                this.playPauseMusicBtn.setText("Pause");
                this.musicList.setEnabled(false);
                this.refreshMusicListBtn.setEnabled(false);
                this.stopMusicBtn.setEnabled(true);
                this.musicRunnable.setMusicProperties(this.musicPath, this.selectMusicTitle.getText());
                this.virtualMusicThreadService.execute(this.musicRunnable);
                while (!this.musicRunnable.isPlaying());
                this.virtualMusicThreadService.execute(new MusicThreadMonitorRunnable(this.musicRunnable, this));
                this.loopCheckBox.setEnabled(true);
                this.setProgressEnabled(true);
            }
            case "Pause" -> {
                if (this.musicRunnable == null) return;
                this.musicRunnable.pauseAudioStream();
                this.loopCheckBox.setEnabled(false);
                this.setProgressEnabled(false);
                this.playPauseMusicBtn.setText("Play");
                this.isPause = true;
            }
            case "Stop" -> {
                this.playPauseMusicBtn.setEnabled(false);
                this.stopMusicBtn.setEnabled(false);
                this.setProgressEnabled(false);
                this.resetProgress();
                this.musicRunnable.stopMusic();
                this.isPause = false;
            }
            case "Repeat" -> this.musicRunnable.setRepeat(this.loopCheckBox.isSelected());
            case "Refresh Music List" -> {
                this.defaultModule.removeAllElements();
                String[] musicListNames = getMusicList();
                if (musicListNames == null || musicListNames.length == 0) {
                    JOptionPane.showMessageDialog(this, "There is no wav music files on songs/ directory", "Warning", JOptionPane.WARNING_MESSAGE);
                } else {
                    this.defaultModule.addAll(List.of(musicListNames));
                }
                this.selectMusicTitle.setText("<== Select Music From Left Side First");
            }
        }
    }

    public JList<String> getMusicListComp() {
        return this.musicList;
    }

    public JButton getPlayPauseMusicBtn() {
        return playPauseMusicBtn;
    }

    public JButton getStopMusicBtn() {
        return stopMusicBtn;
    }

    public JButton getRefreshMusicListBtn() {
        return refreshMusicListBtn;
    }

    public JCheckBox getLoopCheckBox() {
        return loopCheckBox;
    }

    public void setPauseFlag(boolean flag) {
        this.isPause = flag;
    }

    /**
     * Update progress bar with current playback position
     * Called from MusicThreadMonitorRunnable
     */
    public void updateProgress() {
        if (this.musicRunnable == null || isSeeking) return;
        long current = this.musicRunnable.getCurrentPosition();
        long total = this.musicRunnable.getTotalDuration();
        if (total > 0) {
            int progress = (int) ((current / (double) total) * 100);
            this.progressSlider.setValue(progress);
            this.currentTimeLabel.setText(formatTime(current));
            this.totalTimeLabel.setText(formatTime(total));
        }
    }

    /**
     * Enable/disable progress bar components
     */
    public void setProgressEnabled(boolean enabled) {
        this.progressSlider.setEnabled(enabled);
    }

    /**
     * Reset progress bar to initial state
     */
    public void resetProgress() {
        this.progressSlider.setValue(0);
        this.currentTimeLabel.setText("0:00");
        this.totalTimeLabel.setText("0:00");
    }

    /**
     * Format milliseconds to MM:SS
     */
    private String formatTime(long ms) {
        long seconds = ms / 1000;
        long minutes = seconds / 60;
        seconds = seconds % 60;
        return String.format("%d:%02d", minutes, seconds);
    }

    /**
     * Custom SeekBar UI for modern music player appearance
     * Features: rounded track (4px), gradient fill, circular thumb with glow effect on hover
     */
    private static class SeekBarUI extends BasicSliderUI {
        // Colors
        private static final Color TRACK_BG = new Color(0xE0E0E0);           // Light gray for unplayed portion
        private static final Color GRADIENT_START = new Color(0x6C63FF);      // Blue-purple start
        private static final Color GRADIENT_END = new Color(0xA855F7);        // Purple end
        private static final Color THUMB_COLOR = new Color(0x6C63FF);         // Thumb base color
        private static final Color THUMB_BORDER = Color.WHITE;                // White border
        private static final Color THUMB_HOVER_GLOW = new Color(0x6C, 0x63, 0xFF, 80); // Glow on hover
        private static final Color THUMB_PRESSED = new Color(0x5A52D6);       // Darker when pressed
        private static final Color DISABLED_TRACK = new Color(0xF0F0F0);      // Disabled track
        private static final Color DISABLED_THUMB = new Color(0xCCCCCC);      // Disabled thumb

        // Dimensions
        private static final int TRACK_HEIGHT = 4;        // Track height in pixels
        private static final int THUMB_RADIUS = 4;        // Thumb radius (normal)
        private static final float HOVER_SCALE = 1.5f;    // Hover scale factor (1.5x)
        private static final int THUMB_BORDER_WIDTH = 3;  // White border width

        private boolean isHovered = false;
        private boolean isPressed = false;

        public SeekBarUI(JSlider slider) {
            super(slider);
            slider.setOpaque(false);
            slider.setFocusable(false);
        }

        @Override
        public Dimension getPreferredSize(javax.swing.JComponent c) {
            int hoverRadius = (int) (THUMB_RADIUS * HOVER_SCALE);
            return new Dimension(200, hoverRadius * 2 + 8);
        }

        @Override
        protected void installListeners(JSlider slider) {
            super.installListeners(slider);
            slider.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    isHovered = true;
                    slider.repaint();
                }
                @Override
                public void mouseExited(MouseEvent e) {
                    isHovered = false;
                    isPressed = false;
                    slider.repaint();
                }
                @Override
                public void mousePressed(MouseEvent e) {
                    isPressed = true;
                    slider.repaint();
                }
                @Override
                public void mouseReleased(MouseEvent e) {
                    isPressed = false;
                    slider.repaint();
                }
            });
            slider.addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    // Check if mouse is over thumb area
                    int thumbX = thumbRect.x + thumbRect.width / 2;
                    int thumbY = thumbRect.y + thumbRect.height / 2;
                    int hoverRadius = (int) (THUMB_RADIUS * HOVER_SCALE);
                    double dist = Math.hypot(e.getX() - thumbX, e.getY() - thumbY);
                    boolean wasHovered = isHovered;
                    isHovered = dist <= hoverRadius + 4;
                    if (wasHovered != isHovered) {
                        slider.repaint();
                    }
                }
            });
        }

        @Override
        protected void calculateThumbLocation() {
            super.calculateThumbLocation();
            // Center thumb vertically on track
            if (slider.getOrientation() == SwingConstants.HORIZONTAL) {
                thumbRect.y = trackRect.y + (trackRect.height - thumbRect.height) / 2;
            }
        }

        @Override
        protected void calculateTrackRect() {
            super.calculateTrackRect();
            // Inset track so thumb (including glow) never clips at edges
            int hoverRadius = (int) (THUMB_RADIUS * HOVER_SCALE);
            int glowPadding = 2; // matches paintThumb glow extension
            int inset = hoverRadius + glowPadding; // thumb radius + glow
            trackRect.x += inset;
            trackRect.width -= inset * 2;
        }

        @Override
        protected Dimension getThumbSize() {
            int hoverRadius = (int) (THUMB_RADIUS * HOVER_SCALE);
            int radius = isHovered || isPressed ? hoverRadius : THUMB_RADIUS;
            return new Dimension(radius * 2, radius * 2);
        }

        @Override
        public void paintTrack(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int trackWidth = trackRect.width;
            int trackHeight = TRACK_HEIGHT;
            int trackX = trackRect.x;
            int trackY = trackRect.y + (trackRect.height - trackHeight) / 2;

            // Background track (unplayed portion)
            RoundRectangle2D trackBg = new RoundRectangle2D.Float(
                trackX, trackY, trackWidth, trackHeight,
                trackHeight, trackHeight
            );

            if (slider.isEnabled()) {
                g2.setColor(TRACK_BG);
            } else {
                g2.setColor(DISABLED_TRACK);
            }
            g2.fill(trackBg);

            // Filled track (played portion) with gradient
            int fillWidth = thumbRect.x + thumbRect.width / 2 - trackX;
            if (fillWidth > 0 && fillWidth < trackWidth) {
                RoundRectangle2D fillTrack = new RoundRectangle2D.Float(
                    trackX, trackY, fillWidth, trackHeight,
                    trackHeight, trackHeight
                );
                java.awt.Paint gradient = new java.awt.GradientPaint(
                    trackX, trackY, GRADIENT_START,
                    trackX + trackWidth, trackY, GRADIENT_END
                );
                g2.setPaint(gradient);
                g2.fill(fillTrack);
            }

            g2.dispose();
        }

        @Override
        public void paintThumb(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int hoverRadius = (int) (THUMB_RADIUS * HOVER_SCALE);
            int radius = isHovered || isPressed ? hoverRadius : THUMB_RADIUS;
            int x = thumbRect.x + (thumbRect.width - radius * 2) / 2;
            int y = thumbRect.y + (thumbRect.height - radius * 2) / 2;

            // Draw glow effect on hover (behind thumb)
            if (isHovered && !isPressed && slider.isEnabled()) {
                g2.setColor(THUMB_HOVER_GLOW);
                g2.fillOval(x - 2, y - 2, hoverRadius * 2 + 4, hoverRadius * 2 + 4);
            }

            // Draw thumb circle
            if (slider.isEnabled()) {
                g2.setColor(isPressed ? THUMB_PRESSED : THUMB_COLOR);
            } else {
                g2.setColor(DISABLED_THUMB);
            }
            g2.fillOval(x, y, radius * 2, radius * 2);

            // Draw white border
            if (slider.isEnabled()) {
                g2.setColor(THUMB_BORDER);
                g2.setStroke(new java.awt.BasicStroke(THUMB_BORDER_WIDTH));
                g2.drawOval(x + THUMB_BORDER_WIDTH / 2, y + THUMB_BORDER_WIDTH / 2,
                    radius * 2 - THUMB_BORDER_WIDTH, radius * 2 - THUMB_BORDER_WIDTH);
            }

            g2.dispose();
        }

        @Override
        public void paintFocus(Graphics g) {
            // No focus ring - we use hover glow instead
        }
    }
}
