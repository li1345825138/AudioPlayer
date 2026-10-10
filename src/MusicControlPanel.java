import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSliderUI;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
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
 * Glassmorphism 外观的播放控制面板，见 docs/specs/2026-10-10-glassmorphism-ui-rebuild.md
 *
 * 面板只做两件事：把 PlaybackModel 的状态渲染出来，把用户操作翻译成模型迁移与音频引擎调用。
 *
 * @author li1345825138
 * @date 11/24/2022
 */
public class MusicControlPanel extends JPanel {

    // ---- 设计尺寸，控件按原型的像素一比一摆放，见 docs/adr/2026-10-10-null-absolute-layout.md ----
    private static final int DESIGN_WIDTH = 760;
    private static final int DESIGN_HEIGHT = 380;

    /** 左侧曲库列宽 */
    private static final int LIST_WIDTH = 191;

    /** 控制区内边距 */
    private static final int CONTROL_PADDING = 30;

    /** 控制区内容左右边界 */
    private static final int CONTENT_LEFT = LIST_WIDTH + CONTROL_PADDING;
    private static final int CONTENT_RIGHT = DESIGN_WIDTH - CONTROL_PADDING;
    private static final int CONTENT_WIDTH = CONTENT_RIGHT - CONTENT_LEFT;

    private static final String PLACEHOLDER = "<== Select Music From Left Side First";

    /**
     * 等待引擎出声时的轮询间隔。
     * 这里刻意不设"启动失败"的截止时间：Clip 会把整段音频预加载进内存，
     * 本机 songs/ 里那首是 32 分钟 / 320MB 的 wav，光 clip.open 就可能吃掉好几秒。
     * 用固定超时会把慢启动误判成失败，顺手把整个播放会话收尾——听起来就是音乐自己停了。
     */
    private static final long ENGINE_START_POLL_MS = 200;

    private final Theme theme = Theme.GLASSMORPHISM;

    /** 曲库、选中曲目、播放状态、进度的唯一真相 */
    private final PlaybackModel model = new PlaybackModel();

    // ---- 左侧曲库 ----
    private DefaultListModel<String> defaultModule;
    private JList<String> musicList;
    private JScrollPane musicListScrollPanel;
    private GlassListCellRenderer listRenderer;
    private JPanel listPanel;
    private JLabel listHeading;

    // ---- 控制区 ----
    private JLabel selectMusicTitle;
    private GlassIconButton previousMusicBtn;
    private GlassIconButton playPauseMusicBtn;
    private GlassIconButton nextMusicBtn;
    private GlassIconButton stopMusicBtn;
    private GlassCheckBox repeatCheckBox;
    private GlassTextButton refreshMusicListBtn;
    private JSlider progressSlider;
    private JLabel currentTimeLabel;
    private JLabel totalTimeLabel;

    private final Shape playIcon;
    private final Shape pauseIcon;

    // ---- 音频 ----
    private final String musicPath;
    private final ExecutorService virtualMusicThreadService;

    private final Object engineLock = new Object();

    /** 当前播放会话，null 表示没有活跃的播放会话 */
    private PlaybackSession currentSession;

    /** 当前会话是否已经有监视线程在跑。启动失败或启动途中被暂停时会没有，续播时要补上 */
    private boolean monitorRunning;

    /** 会话代号计数器。停止、切歌、收尾时自增，让在途的启动与旧监视线程一并失效 */
    private long sessionCounter;

    /** 面板自己同步列表选中项时置位，避免把程序性选中当成用户点击 */
    private boolean syncingSelection;

    /**
     * Music Control Panel Constructor
     * @param musicsPath the root of music files locate path
     */
    public MusicControlPanel(String musicsPath) {
        setLayout(null);
        setOpaque(true);
        setFocusable(true);
        this.musicPath = musicsPath;
        this.virtualMusicThreadService = Executors.newVirtualThreadPerTaskExecutor();
        this.playIcon = Icons.play(theme.iconLargeSize);
        this.pauseIcon = Icons.pause(theme.iconLargeSize);
        setUpComponents();
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(DESIGN_WIDTH, DESIGN_HEIGHT);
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
    private void setUpComponents() {
        setUpMusicList();
        setUpTitle();
        setUpMainControls();
        setUpRefreshButton();
        setUpProgressRow();
        setUpKeyboard();
        // 等所有控件都建好再刷状态，refreshControls 会碰到它们每一个
        refreshControls();
        renderProgress();
    }

    /** 左侧曲库列表：标题、自绘条目、细滚动条 */
    private void setUpMusicList() {
        this.defaultModule = new DefaultListModel<>();
        String[] musicListNames = getMusicList();
        boolean hasMusic = musicListNames != null && musicListNames.length > 0;
        if (hasMusic) {
            this.defaultModule.addAll(List.of(musicListNames));
        }
        this.model.setLibrary(hasMusic ? List.of(musicListNames) : List.of());

        this.listPanel = new JPanel(null);
        this.listPanel.setOpaque(true);
        this.listPanel.setBackground(theme.listSurface);
        this.listPanel.setBounds(0, 0, LIST_WIDTH, DESIGN_HEIGHT);
        this.add(this.listPanel);

        this.listHeading = new JLabel("MUSIC LIBRARY");
        this.listHeading.setFont(theme.fontListHeading);
        this.listHeading.setForeground(theme.textMuted);
        this.listHeading.setBounds(12, 12, LIST_WIDTH - 24, 14);
        this.listPanel.add(this.listHeading);

        this.listRenderer = new GlassListCellRenderer(theme);

        this.musicList = new JList<>(this.defaultModule);
        this.musicList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        this.musicList.setFocusable(false);
        this.musicList.setOpaque(false);
        this.musicList.setCellRenderer(this.listRenderer);
        this.musicList.setFixedCellHeight(33);
        this.musicList.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting() || syncingSelection) return;
            int index = this.musicList.getSelectedIndex();
            if (index < 0) return;
            this.model.selectTrack(index);
            syncTitle();
            renderProgress();
            refreshControls();
        });
        this.musicList.addMouseMotionListener(new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                int index = musicList.locationToIndex(e.getPoint());
                Rectangle bounds = index < 0 ? null : musicList.getCellBounds(index, index);
                boolean inside = bounds != null && bounds.contains(e.getPoint());
                listRenderer.setHoverIndex(inside ? index : -1);
                musicList.repaint();
            }
        });
        this.musicList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseExited(MouseEvent e) {
                listRenderer.setHoverIndex(-1);
                musicList.repaint();
            }
        });

        this.musicListScrollPanel = new JScrollPane(this.musicList);
        this.musicListScrollPanel.setBounds(10, 32, LIST_WIDTH - 20, DESIGN_HEIGHT - 42);
        this.musicListScrollPanel.setBorder(null);
        this.musicListScrollPanel.setOpaque(false);
        this.musicListScrollPanel.getViewport().setOpaque(false);
        this.musicListScrollPanel.getVerticalScrollBar().setUI(new GlassScrollBarUI(theme));
        this.musicListScrollPanel.getVerticalScrollBar().setUnitIncrement(16);
        this.musicListScrollPanel.getVerticalScrollBar().setOpaque(false);
        this.musicListScrollPanel.setFocusable(false);
        this.listPanel.add(this.musicListScrollPanel);

        if (!hasMusic) {
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                    "There is no wav music files on songs/ directory", "Warning", JOptionPane.WARNING_MESSAGE));
        }
    }

    /** 曲目标题行 */
    private void setUpTitle() {
        this.selectMusicTitle = new JLabel(PLACEHOLDER);
        this.selectMusicTitle.setFont(theme.fontTitle);
        this.selectMusicTitle.setForeground(theme.textPrimary);
        this.selectMusicTitle.setHorizontalAlignment(SwingConstants.CENTER);
        this.selectMusicTitle.setBounds(CONTENT_LEFT, theme.marginTop, CONTENT_WIDTH, 21);
        this.add(this.selectMusicTitle);
    }

    /**
     * 主控制行：上一首 | 播放/暂停 | 下一首 | 停止 | Repeat
     * 按钮的 setBounds 从圆形本体位置回退 PAD，把阴影占的空白算进去。
     */
    private void setUpMainControls() {
        int rowTop = 57;
        int centerY = rowTop + theme.iconButtonLargeSize / 2;
        int cursorX = CONTENT_LEFT;
        int gap = 10;

        this.previousMusicBtn = new GlassIconButton(theme, Icons.previous(theme.iconSize), theme.iconSize, false);
        placeIconButton(this.previousMusicBtn, cursorX, rowTop);
        this.previousMusicBtn.setToolTipText("Previous");
        this.previousMusicBtn.addActionListener(e -> switchTrack(false));
        this.add(this.previousMusicBtn);
        cursorX += theme.iconButtonSize + gap;

        this.playPauseMusicBtn = new GlassIconButton(theme, playIcon, theme.iconLargeSize, true);
        placeIconButton(this.playPauseMusicBtn, cursorX, rowTop);
        this.playPauseMusicBtn.setToolTipText("Play (Space)");
        this.playPauseMusicBtn.addActionListener(e -> {
            AudioStreamRunnable.MusicStatus state = model.getState();
            if (state == AudioStreamRunnable.MusicStatus.Playing) {
                pausePlayback();
            } else if (state == AudioStreamRunnable.MusicStatus.Pause) {
                // 暂停态按下要接着放，不能从头重来（与空格键行为保持一致）
                resumePlayback();
            } else {
                startPlayback();
            }
        });
        this.add(this.playPauseMusicBtn);
        cursorX += theme.iconButtonLargeSize + gap;

        this.nextMusicBtn = new GlassIconButton(theme, Icons.next(theme.iconSize), theme.iconSize, false);
        placeIconButton(this.nextMusicBtn, cursorX, rowTop);
        this.nextMusicBtn.setToolTipText("Next");
        this.nextMusicBtn.addActionListener(e -> switchTrack(true));
        this.add(this.nextMusicBtn);
        cursorX += theme.iconButtonSize + gap;

        this.stopMusicBtn = new GlassIconButton(theme, Icons.stop(theme.iconSize), theme.iconSize, false);
        placeIconButton(this.stopMusicBtn, cursorX, rowTop);
        this.stopMusicBtn.setToolTipText("Stop");
        this.stopMusicBtn.addActionListener(e -> stopPlayback());
        this.add(this.stopMusicBtn);
        cursorX += theme.iconButtonSize + gap;

        this.repeatCheckBox = new GlassCheckBox(theme, "Repeat");
        this.repeatCheckBox.addActionListener(e -> applyRepeat());
        int checkHeight = this.repeatCheckBox.getPreferredSize().height;
        this.repeatCheckBox.setBounds(cursorX, centerY - checkHeight / 2,
                Math.max(120, this.repeatCheckBox.getPreferredSize().width), checkHeight);
        this.add(this.repeatCheckBox);
    }

    /** 按钮外框比圆形本体大一圈 PAD，这里按圆形本体左上角的位置摆按钮 */
    private void placeIconButton(GlassIconButton button, int left, int top) {
        Dimension size = button.getPreferredSize();
        button.setBounds(left - GlassIconButton.PAD, top - GlassIconButton.PAD, size.width, size.height);
    }

    /** 刷新曲库按钮 */
    private void setUpRefreshButton() {
        this.refreshMusicListBtn = new GlassTextButton(theme, "Refresh Music List");
        this.refreshMusicListBtn.addActionListener(e -> refreshMusicList());
        Dimension size = this.refreshMusicListBtn.getPreferredSize();
        this.refreshMusicListBtn.setBounds(CONTENT_LEFT, 125, size.width, size.height);
        this.add(this.refreshMusicListBtn);
    }

    /** 底部进度行：当前时间 | 进度条 | 总时长 */
    private void setUpProgressRow() {
        int rowHeight = 32;
        int rowTop = DESIGN_HEIGHT - theme.marginTop - rowHeight;
        int labelWidth = 44;
        int gap = 12;
        int trackWidth = CONTENT_WIDTH - (labelWidth + gap) * 2;

        this.currentTimeLabel = new JLabel("0:00");
        this.currentTimeLabel.setFont(theme.fontTime);
        this.currentTimeLabel.setForeground(theme.textMuted);
        this.currentTimeLabel.setHorizontalAlignment(SwingConstants.RIGHT);
        this.currentTimeLabel.setBounds(CONTENT_LEFT, rowTop + 6, labelWidth, 20);
        this.add(this.currentTimeLabel);

        this.progressSlider = new SelfClearingSlider(theme, this);
        this.progressSlider.setUI(new SeekBarUI(this.progressSlider, theme));
        this.progressSlider.setBounds(CONTENT_LEFT + labelWidth + gap, rowTop, trackWidth, rowHeight);
        this.progressSlider.setFocusable(false);
        this.progressSlider.setEnabled(false);
        // 拖动中让时间显示跟着手走，落位由 mouseReleased 交给模型
        this.progressSlider.addChangeListener(e -> {
            if (!model.isSeeking()) return;
            long total = model.getDurationMs();
            currentTimeLabel.setText(formatTime(Math.round(progressSlider.getValue() / 100.0 * total)));
        });
        this.progressSlider.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (!progressSlider.isEnabled()) return;
                model.beginSeek();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (!model.isSeeking()) return;
                long total = model.getDurationMs();
                long target = Math.round(progressSlider.getValue() / 100.0 * total);
                model.endSeek(target);
                PlaybackSession session = currentSession();
                if (session != null) {
                    AudioStreamRunnable engine = session.engine();
                    virtualMusicThreadService.execute(() -> engine.setPosition(target));
                }
                renderProgress();
            }
        });
        this.add(this.progressSlider);

        this.totalTimeLabel = new JLabel("0:00");
        this.totalTimeLabel.setFont(theme.fontTime);
        this.totalTimeLabel.setForeground(theme.textMuted);
        this.totalTimeLabel.setHorizontalAlignment(SwingConstants.LEFT);
        this.totalTimeLabel.setBounds(CONTENT_RIGHT - labelWidth, rowTop + 6, labelWidth, 20);
        this.add(this.totalTimeLabel);
    }

    /** 空格播放 / 暂停，与重构前一致：只在播放或暂停中生效 */
    private void setUpKeyboard() {
        this.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() != KeyEvent.VK_SPACE) return;
                if (model.getState() == AudioStreamRunnable.MusicStatus.Stop) return;
                if (model.getState() == AudioStreamRunnable.MusicStatus.Playing) {
                    pausePlayback();
                } else {
                    resumePlayback();
                }
            }
        });
    }

    // ================= 播放会话 =================

    /** 加载并播放当前选中曲目 */
    private void startPlayback() {
        String track = model.getSelectedTrack();
        if (track == null) return;

        long ticket;
        PlaybackSession previous;
        synchronized (engineLock) {
            sessionCounter++;
            ticket = sessionCounter;
            previous = currentSession;
            currentSession = null;
        }

        model.play();
        repeatCheckBox.setSelected(false);
        renderProgress();
        refreshControls();

        virtualMusicThreadService.execute(() -> {
            Diag.log("会话 " + ticket + " 启动：开始收尾上一个会话 " + (previous == null ? "无" : previous.id()));
            if (previous != null) previous.engine().stopMusic();
            Diag.log("会话 " + ticket + " 旧引擎已停");

            AudioStreamRunnable engine = new AudioStreamRunnable();
            engine.setMusicProperties(musicPath, track);
            PlaybackSession session = new PlaybackSession(engine, ticket);
            Diag.log("会话 " + ticket + " 新引擎已加载：" + track);

            boolean superseded;
            synchronized (engineLock) {
                superseded = ticket != sessionCounter;   // 期间已被停止或切歌
                if (!superseded) {
                    currentSession = session;
                    // 在锁内提交播放：与停止互斥，杜绝"界面已经停了、声音却放出来"
                    virtualMusicThreadService.execute(engine);
                    Diag.log("会话 " + ticket + " 已提交播放");
                }
            }

            if (superseded) {
                Diag.log("会话 " + ticket + " 期间已被取代，放弃启动并关闭引擎");
                // 刚打开的 Clip 得自己关掉，否则 mixer line 一直泄漏
                virtualMusicThreadService.execute(engine::stopMusic);
                return;
            }

            // 只等它出声，不等超时判失败：慢启动不是失败。
            // 收手的条件只有两个——会话被停止/切歌取代，或用户按了暂停。
            long waitStart = System.currentTimeMillis();
            while (!engine.awaitPlaying(ENGINE_START_POLL_MS)) {
                if (!isCurrentSession(session)) {
                    Diag.log("会话 " + ticket + " 等待出声期间被取代，关闭引擎");
                    // 已被取代，刚打开的 Clip 自己关掉，否则 mixer line 一直泄漏
                    virtualMusicThreadService.execute(engine::stopMusic);
                    return;
                }
                if (model.getState() == AudioStreamRunnable.MusicStatus.Pause) {
                    Diag.log("会话 " + ticket + " 等待出声期间用户按了暂停");
                    return;
                }
            }
            Diag.log("会话 " + ticket + " 已出声，等待耗时 " + (System.currentTimeMillis() - waitStart) + "ms");

            synchronized (engineLock) {
                if (ticket != sessionCounter) return;
                monitorRunning = true;
                virtualMusicThreadService.execute(new MusicThreadMonitorRunnable(session, this));
            }
        });
    }

    /** 暂停播放，保留播放位置 */
    private void pausePlayback() {
        PlaybackSession session = currentSession();
        model.pause();
        repeatCheckBox.setSelected(false);
        refreshControls();
        if (session == null) return;
        AudioStreamRunnable engine = session.engine();
        // 暂停会自动取消 Repeat，必须同时告诉引擎，否则界面显示未勾选、引擎还在单曲循环
        virtualMusicThreadService.execute(() -> {
            engine.setRepeat(false);
            engine.pauseAudioStream();
        });
    }

    /** 从暂停处继续播放 */
    private void resumePlayback() {
        PlaybackSession session = currentSession();
        if (session == null) return;
        model.play();
        refreshControls();

        AudioStreamRunnable engine = session.engine();
        boolean startMonitor;
        synchronized (engineLock) {
            // 启动途中被暂停的会话从来没挂上监视线程，续播时补一个，否则进度永远不会走
            startMonitor = !monitorRunning;
            monitorRunning = true;
        }
        virtualMusicThreadService.execute(engine::resumeAudioStream);
        if (startMonitor) {
            virtualMusicThreadService.execute(new MusicThreadMonitorRunnable(session, this));
        }
    }

    /** 停止播放并释放音频流，进度归零 */
    private void stopPlayback() {
        PlaybackSession previous = detachSession();
        model.stop();
        repeatCheckBox.setSelected(false);
        renderProgress();
        refreshControls();
        if (previous != null) virtualMusicThreadService.execute(previous.engine()::stopMusic);
    }

    /**
     * 切歌。切歌不会自动发生，只由用户点击触发。
     * 正在播放（含暂停）就接着播新曲目，停在停止态就只换选中与标题。
     */
    private void switchTrack(boolean forward) {
        if (model.getTrackCount() == 0 || model.getSelectedTrack() == null) return;
        boolean sessionAlive = model.getState() != AudioStreamRunnable.MusicStatus.Stop;
        if (forward) {
            model.next();
        } else {
            model.previous();
        }
        syncTitle();
        syncListSelection();
        if (sessionAlive) {
            startPlayback();
        } else {
            renderProgress();
            refreshControls();
        }
    }

    /** Repeat 只作用于当前曲目，不推进曲库 */
    private void applyRepeat() {
        PlaybackSession session = currentSession();
        if (session == null) return;
        boolean repeat = repeatCheckBox.isSelected();
        AudioStreamRunnable engine = session.engine();
        virtualMusicThreadService.execute(() -> engine.setRepeat(repeat));
    }

    /**
     * 曲目自然播完，收尾一次播放会话。由监视线程调用。
     * 已经被停止或切歌取代的会话直接忽略，界面归取代者管。
     */
    public void endSession(PlaybackSession session) {
        synchronized (engineLock) {
            if (session != currentSession) {
                Diag.log("会话 " + session.id() + " 请求收尾，但它已不是当前会话，忽略");
                return;
            }
            Diag.log("会话 " + session.id() + " 收尾：界面复位为停止");
            currentSession = null;
            monitorRunning = false;
            sessionCounter++;
        }
        virtualMusicThreadService.execute(session.engine()::stopMusic);
        SwingUtilities.invokeLater(() -> {
            model.onTrackEnded();
            repeatCheckBox.setSelected(false);
            renderProgress();
            refreshControls();
        });
    }

    /** 刷新曲库：重新扫描 songs/ 目录 */
    private void refreshMusicList() {
        String[] musicListNames = getMusicList();

        syncingSelection = true;
        try {
            this.defaultModule.removeAllElements();
            this.musicList.clearSelection();
        } finally {
            syncingSelection = false;
        }

        boolean hasMusic = musicListNames != null && musicListNames.length > 0;
        if (hasMusic) {
            this.defaultModule.addAll(List.of(musicListNames));
        }
        model.setLibrary(hasMusic ? List.of(musicListNames) : List.of());
        syncTitle();
        renderProgress();
        refreshControls();

        if (!hasMusic) {
            JOptionPane.showMessageDialog(this, "There is no wav music files on songs/ directory",
                    "Warning", JOptionPane.WARNING_MESSAGE);
        }
    }

    // ================= 状态呈现 =================

    /**
     * 把模型状态渲染到各个控件上。
     * 图标、启用态该怎样，全部由这里决定，外部不需要知道按钮长什么样。
     */
    private void refreshControls() {
        AudioStreamRunnable.MusicStatus state = model.getState();
        boolean playing = state == AudioStreamRunnable.MusicStatus.Playing;
        boolean active = playing || state == AudioStreamRunnable.MusicStatus.Pause;
        boolean hasSelection = model.getSelectedTrack() != null;

        this.playPauseMusicBtn.setIconShape(playing ? pauseIcon : playIcon);
        this.playPauseMusicBtn.setToolTipText(playing ? "Pause (Space)" : "Play (Space)");
        this.playPauseMusicBtn.setEnabled(hasSelection);
        this.previousMusicBtn.setEnabled(hasSelection);
        this.nextMusicBtn.setEnabled(hasSelection);
        this.stopMusicBtn.setEnabled(active);

        // 取消 Repeat 是播放会话的行为，不在这里做——渲染函数不该顺手改引擎状态
        this.repeatCheckBox.setEnabled(playing);

        this.refreshMusicListBtn.setEnabled(!active);
        this.musicList.setEnabled(!active);
        this.progressSlider.setEnabled(playing);
    }

    /** 把进度渲染到进度条与两侧时间标签 */
    private void renderProgress() {
        this.progressSlider.setValue(model.getProgressPercent());
        this.currentTimeLabel.setText(formatTime(model.getPositionMs()));
        this.totalTimeLabel.setText(formatTime(model.getDurationMs()));
    }

    /** 标题行跟随选中曲目 */
    private void syncTitle() {
        String track = model.getSelectedTrack();
        this.selectMusicTitle.setText(track == null ? PLACEHOLDER : track);
    }

    /** 程序性同步列表选中项，不触发选中监听里的用户点击逻辑 */
    private void syncListSelection() {
        int index = model.getSelectedIndex();
        if (index < 0) return;
        syncingSelection = true;
        try {
            this.musicList.setSelectedIndex(index);
            this.musicList.ensureIndexIsVisible(index);
        } finally {
            syncingSelection = false;
        }
    }

    /**
     * 把播放位置喂给进度显示。由监视线程周期调用。
     * @param session 调用方所属的播放会话
     */
    public void updateProgress(PlaybackSession session) {
        AudioStreamRunnable engine = session.engine();
        long duration = engine.getTotalDuration();
        long position = engine.getCurrentPosition();
        SwingUtilities.invokeLater(() -> {
            if (!isCurrentSession(session)) return;
            model.setDurationMs(duration);
            // 拖动期间不要用后台位置把把手和时间标签拉回去
            if (model.isSeeking()) return;
            model.tick(position);
            renderProgress();
        });
    }

    /**
     * 判断给定会话是否仍是当前会话。
     * 监视线程用它识别自己是否已经被停止或切歌取代。
     */
    public boolean isCurrentSession(PlaybackSession session) {
        synchronized (engineLock) {
            return session != null && session == currentSession;
        }
    }

    /** 摘掉当前会话：代号自增，让在途的启动与旧监视线程一并失效 */
    private PlaybackSession detachSession() {
        synchronized (engineLock) {
            sessionCounter++;
            PlaybackSession previous = currentSession;
            currentSession = null;
            monitorRunning = false;
            return previous;
        }
    }

    private PlaybackSession currentSession() {
        synchronized (engineLock) {
            return currentSession;
        }
    }

    /** Format milliseconds to MM:SS */
    private String formatTime(long ms) {
        long seconds = ms / 1000;
        long minutes = seconds / 60;
        seconds = seconds % 60;
        return String.format("%d:%02d", minutes, seconds);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);

        // 浅灰到淡紫的渐变底，半透明控件靠它才有层次；不做真实模糊
        g2.setPaint(new GradientPaint(0, 0, theme.gradientTop, 0, getHeight(), theme.gradientBottom));
        g2.fillRect(0, 0, getWidth(), getHeight());

        // 曲库与控制区之间的分隔线
        g2.setColor(theme.border);
        g2.drawLine(LIST_WIDTH, 0, LIST_WIDTH, getHeight());

        g2.dispose();
    }

    /**
     * 一次播放会话：一个音频引擎加上它的代号。
     * 代号不单独流传，判活与失效都通过这个类型进行。
     *
     * @author li1345825138
     * @date 10/10/2026
     */
    public static final class PlaybackSession {

        private final AudioStreamRunnable engine;

        private final long id;

        private PlaybackSession(AudioStreamRunnable engine, long id) {
            this.engine = engine;
            this.id = id;
        }

        /** 引擎是否还在播或暂停中（播完、停止后为 false） */
        public boolean isActive() {
            return engine.isActive();
        }

        private AudioStreamRunnable engine() {
            return engine;
        }

        /** 仅供诊断与测试断言使用 */
        public long id() {
            return id;
        }
    }

    /**
     * 自清除的滑块。
     * 非不透明的子组件靠祖先组件在脏区里重画背景来擦掉上一次的像素；只要这个区域算少了，
     * 拖动时就会留下上一帧的把手（白环 + 光晕）形成拖尾。
     * 这里让它自己把整块背景铺成和面板同一段渐变，每次重画都自擦，不依赖祖先的重绘范围。
     *
     * @author li1345825138
     * @date 10/10/2026
     */
    private static class SelfClearingSlider extends JSlider {

        private final Theme theme;

        private final JComponent gradientSource;

        SelfClearingSlider(Theme theme, JComponent gradientSource) {
            super(0, 100, 0);
            this.theme = theme;
            this.gradientSource = gradientSource;
            setOpaque(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            // 面板的渐变是按面板自身高度铺的，这里要按"我在面板里的位置"错位接上同一段
            int offsetY = -getY();
            g2.setPaint(new GradientPaint(0, offsetY, theme.gradientTop,
                    0, offsetY + gradientSource.getHeight(), theme.gradientBottom));
            g2.fillRect(0, 0, getWidth(), getHeight());
            g2.dispose();
            // 轨道与把手是 SliderUI 在 super.paintComponent 里通过 ui.update() 画的，不能跳过
            super.paintComponent(g);
        }

        /**
         * 把"只重绘把手那一小块"的申请扩成整块重绘。
         * 拖动时上层按把手矩形（约 19×18）申请重绘，而把手实际画出的描边有一半在它外面、
         * 光晕还要再往外 4px——超出去的那一圈永远不落在任何一次重绘范围里，擦不掉，
         * 攒起来就是拖动时那条把手拖尾。滑块本身很小又自带背景，整块重绘最省事。
         */
        @Override
        public void repaint(long tm, int x, int y, int width, int height) {
            boolean partial = width > 0 && height > 0
                    && (width < getWidth() || height < getHeight());
            if (partial) {
                super.repaint(tm, 0, 0, getWidth(), getHeight());
            } else {
                super.repaint(tm, x, y, width, height);
            }
        }
    }

    /**
     * 主题化的进度条绘制。
     * track、fill、thumb 三个部分全部取自 Theme token；thumb 与原型一致，只在悬停或拖动时显形。
     *
     * @author li1345825138
     * @date 10/10/2026
     */
    private static class SeekBarUI extends BasicSliderUI {

        private final Theme theme;

        private boolean trackHovered;

        SeekBarUI(JSlider slider, Theme theme) {
            super(slider);
            this.theme = theme;
            slider.setOpaque(false);
            slider.setFocusable(false);
        }

        @Override
        protected void installListeners(JSlider slider) {
            super.installListeners(slider);
            slider.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    trackHovered = true;
                    slider.repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    trackHovered = false;
                    slider.repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    slider.repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    slider.repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize(javax.swing.JComponent c) {
            return new Dimension(200, theme.thumbHoverDiameter + 8);
        }

        @Override
        protected void calculateTrackRect() {
            super.calculateTrackRect();
            // 给 hover 时放大的把手留出空间，免得两端被裁掉
            int inset = theme.thumbHoverDiameter / 2 + 2;
            trackRect.x += inset;
            trackRect.width -= inset * 2;
        }

        @Override
        protected void calculateThumbLocation() {
            super.calculateThumbLocation();
            thumbRect.y = trackRect.y + (trackRect.height - thumbRect.height) / 2;
        }

        @Override
        protected Dimension getThumbSize() {
            int diameter = visibleThumbDiameter();
            return new Dimension(diameter, diameter);
        }

        private int visibleThumbDiameter() {
            return slider.isEnabled() && (trackHovered || slider.getValueIsAdjusting())
                    ? theme.thumbHoverDiameter
                    : theme.thumbDiameter;
        }

        @Override
        public void paintTrack(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Gfx.antialias(g2);

            int trackY = trackRect.y + (trackRect.height - theme.trackHeight) / 2;
            Shape whole = new RoundRectangle2D.Float(trackRect.x, trackY, trackRect.width, theme.trackHeight,
                    theme.trackHeight, theme.trackHeight);

            boolean enabled = slider.isEnabled();
            g2.setColor(enabled ? theme.trackBg : theme.disabledTrackBg);
            g2.fill(whole);

            int thumbCenter = thumbRect.x + thumbRect.width / 2;
            int fillWidth = Math.max(0, Math.min(trackRect.width, thumbCenter - trackRect.x));
            if (enabled && fillWidth > 0) {
                Shape fill = new RoundRectangle2D.Float(trackRect.x, trackY, fillWidth, theme.trackHeight,
                        theme.trackHeight, theme.trackHeight);
                // 渐变铺满已播放那一段，和原型的 .progress-fill 一致；铺满整条轨道会让颜色永远停在紫色端
                g2.setPaint(new GradientPaint(trackRect.x, trackY, theme.accent,
                        trackRect.x + fillWidth, trackY, theme.accentEnd));
                g2.fill(fill);
            }

            g2.dispose();
        }

        @Override
        public void paintThumb(Graphics g) {
            if (!slider.isEnabled()) return;
            if (!trackHovered && !slider.getValueIsAdjusting()) return;

            Graphics2D g2 = (Graphics2D) g.create();
            Gfx.antialias(g2);

            int diameter = theme.thumbHoverDiameter;
            int x = thumbRect.x + (thumbRect.width - diameter) / 2;
            int y = thumbRect.y + (thumbRect.height - diameter) / 2;
            Shape thumb = new RoundRectangle2D.Float(x, y, diameter, diameter, diameter, diameter);

            Gfx.softShadow(g2, thumb, theme.thumbGlow);

            g2.setColor(theme.accent);
            g2.fill(thumb);
            g2.setColor(theme.primaryText);
            g2.setStroke(new BasicStroke(theme.thumbBorderWidth));
            g2.draw(thumb);

            g2.dispose();
        }
    }
}
