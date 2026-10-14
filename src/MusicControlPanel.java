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
import java.util.ArrayList;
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

    /**
     * 旧路径不接受引擎事件，靠轮询判活，所以这里给一个空实现。
     * 第 2 步面板切到播放会话之后，引擎事件才真正有人听，这个常量与整条旧路径一并删掉。
     */
    private static final AudioEngine.Listener noEngineEvents = () -> { };

    private final Object engineLock = new Object();

    /** 当前播放会话，null 表示没有活跃的播放会话 */
    private LegacySession currentSession;

    /**
     * 已解码音频的缓存，只有一个槽位：记住当前这一首的引擎。
     * 同一首停止后再播、播完再播都不再读盘重新解码；轮到别的曲目就把旧的关掉。
     * 代价是这一首的 PCM 会一直占着堆，直到换曲目或刷新曲库。见
     * docs/adr/2026-10-14-single-slot-audio-reuse.md
     */
    private ClipEngine loadedEngine;

    /** 缓存里那一首对应的曲目名 */
    private String loadedTrack;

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
     * 曲目名到文件路径。目录与 .wav 这个约定是曲库侧的知识，
     * 不往播放会话与音频引擎里带——它们只认路径。
     * @param track 曲目名（不含扩展名）
     * @return 曲目文件路径
     */
    private String trackPath(String track) {
        return musicPath + track + ".wav";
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
                setHoveredRow(inside ? index : -1);
            }
        });
        this.musicList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseExited(MouseEvent e) {
                setHoveredRow(-1);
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

    /**
     * 切换列表的悬停条目，只重绘发生变化的那两行。
     * 整表重绘会把列表实底连同所有可见条目全部重铺一遍，而鼠标在列表里每移动一个
     * 像素都会走到这里——悬停没换行时连一次重绘都不该发。
     */
    private void setHoveredRow(int index) {
        int previous = listRenderer.getHoverIndex();
        if (index == previous) return;
        listRenderer.setHoverIndex(index);

        Rectangle changed = cellBounds(previous);
        Rectangle current = cellBounds(index);
        if (current != null) {
            changed = changed == null ? current : changed.union(current);
        }
        if (changed != null) {
            musicList.repaint(changed.x, changed.y, changed.width, changed.height);
        }
    }

    private Rectangle cellBounds(int row) {
        return row < 0 ? null : musicList.getCellBounds(row, row);
    }

    /**
     * 进度把手画出来时会超出自己布局矩形的像素量。
     * 三笔账：把手按 hover 直径居中画，比布局矩形最多大一圈；描边有一半落在轮廓外；
     * 光晕从轮廓再往外扩散 spread 圈，并整体下移 offsetY。
     * 局部重绘至少要比把手矩形多扩这么多，少一个像素就是一条擦不掉的残影。
     */
    static int thumbPaintPadding(Theme theme) {
        int sizeMismatch = (theme.thumbHoverDiameter - theme.thumbDiameter) / 2;
        return sizeMismatch
                + (int) Math.ceil(theme.thumbBorderWidth / 2.0)
                + theme.thumbGlow.spread()
                + Math.abs(theme.thumbGlow.offsetY());
    }

    /**
     * 局部重绘的区域：当前把手、上一次把手的位置，以及已播放那一段，三者取包围盒，
     * 再按绘制溢出量外扩。已播放那一段必须算进来——它的渐变是从轨道起点铺到把手中心的，
     * 长度一变整段颜色都会跟着变，只圈住把手会留下一条颜色错位的残影。
     */
    static Rectangle dirtyRegionFor(Rectangle current, Rectangle previous, int padding,
                                    Rectangle played) {
        Rectangle region = new Rectangle(current);
        region.grow(padding, padding);
        if (previous.width > 0 && previous.height > 0) {
            Rectangle older = new Rectangle(previous);
            older.grow(padding, padding);
            region = region.union(older);
        }
        if (played != null && !played.isEmpty()) {
            region = region.union(played);
        }
        return region;
    }

    /**
     * 当前把手的布局矩形，也就是上层申请重绘时给的那一块。
     * 这是全类唯一一处只为验证而开的取值口：基准与自检都要从真实几何出发，
     * 否则就得在测试里把 SeekBarUI 的轨道内缩算法抄一份，抄错了测试还照样绿。
     */
    static Rectangle thumbBoundsOf(JSlider slider) {
        return slider.getUI() instanceof SeekBarUI seekBar ? seekBar.thumbBounds() : null;
    }

    /** 进度条一次局部重绘最终会申请的范围。参数是上层前后两次给出的把手矩形 */
    static Rectangle repaintRegionOf(JSlider slider, Rectangle requested, Rectangle previous) {
        return slider.getUI() instanceof SeekBarUI seekBar
                ? seekBar.repaintRegion(requested, previous)
                : null;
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
            PlaybackState state = model.getState();
            if (state == PlaybackState.Playing) {
                pausePlayback();
            } else if (state == PlaybackState.Paused) {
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
                LegacySession session = currentSession();
                if (session != null) {
                    ClipEngine engine = session.engine();
                    virtualMusicThreadService.execute(() -> engine.seek(target));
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
                if (model.getState() == PlaybackState.Stopped) return;
                if (model.getState() == PlaybackState.Playing) {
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
        LegacySession previous;
        List<ClipEngine> doomed;
        final ClipEngine reusable;
        synchronized (engineLock) {
            sessionCounter++;
            ticket = sessionCounter;
            previous = currentSession;
            currentSession = null;

            // 命中缓存就复用这一份已经解码好的音频，否则把缓存里那一首放掉
            reusable = track.equals(loadedTrack) && loadedEngine != null && loadedEngine.isUsable()
                    ? loadedEngine : null;
            doomed = new ArrayList<>(2);
            addDoomed(doomed, previous == null ? null : previous.engine(), reusable);
            addDoomed(doomed, loadedEngine, reusable);
            loadedEngine = reusable;
            loadedTrack = reusable == null ? null : track;
        }

        model.play();
        repeatCheckBox.setSelected(false);
        renderProgress();
        refreshControls();

        virtualMusicThreadService.execute(() -> {
            for (ClipEngine engine : doomed) engine.close();

            Diag.log("会话 " + ticket + " 启动：" + (reusable == null ? "开始加载 " : "复用已解码的 ") + track);
            ClipEngine engine = reusable;
            if (engine == null) {
                engine = new ClipEngine(noEngineEvents);
                engine.load(trackPath(track));
            }
            final ClipEngine playing = engine;
            LegacySession session = new LegacySession(playing, ticket);

            boolean superseded;
            synchronized (engineLock) {
                superseded = ticket != sessionCounter;   // 期间已被停止或切歌
                if (!superseded) {
                    currentSession = session;
                    // 新加载的这一首放进缓存，同一首再播就不必重新解码
                    loadedEngine = playing;
                    loadedTrack = track;
                    // 在锁内提交播放：与停止互斥，杜绝"界面已经停了、声音却放出来"。
                    // 复用的引擎要先回零再出声，两件事必须在同一个任务里按序发生，
                    // 又不能占着 engineLock 去动音频线（EDT 会来抢这把锁读会话）。
                    virtualMusicThreadService.execute(() -> {
                        playing.rewind();
                        playing.playUnlessPaused();
                    });
                    Diag.log("会话 " + ticket + " 已提交播放");
                }
            }

            if (superseded) {
                Diag.log("会话 " + ticket + " 期间已被取代，放弃启动");
                // 自己刚打开的 Clip 得自己关掉，否则 mixer line 一直泄漏；
                // 复用的那一个是缓存里的，可能已经被新的会话拿去用，不能碰
                closeIfNewlyLoaded(playing, reusable);
                return;
            }

            // 只等它出声，不等超时判失败：慢启动不是失败。
            // 收手的条件只有三个——会话被停止/切歌取代、用户按了暂停，或出声自己失败了。
            long waitStart = System.currentTimeMillis();
            while (!playing.awaitPlaying(ENGINE_START_POLL_MS)) {
                if (!isCurrentSession(session)) {
                    Diag.log("会话 " + ticket + " 等待出声期间被取代，关闭引擎");
                    closeIfNewlyLoaded(playing, reusable);
                    return;
                }
                if (!playing.isUsable()) {
                    // 出声失败。收尾一次，别在这儿空转，也别让界面一直显示"播放中"却没声音
                    Diag.log("会话 " + ticket + " 出声失败，收尾");
                    endSession(session);
                    return;
                }
                if (model.getState() == PlaybackState.Paused) {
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

    /** 只关本次启动自己读盘解出来的引擎。复用中的那一个是缓存里的，不归这次启动管 */
    private void closeIfNewlyLoaded(ClipEngine engine, ClipEngine reused) {
        if (reused == null) virtualMusicThreadService.execute(engine::close);
    }

    /**
     * 收集本次启动要关掉的引擎。
     * 被取代的旧会话与不再复用的缓存可能指向同一个引擎，这里按引用去重；复用中的那个一律跳过。
     */
    private static void addDoomed(List<ClipEngine> doomed, ClipEngine engine,
                                  ClipEngine reusable) {
        if (engine == null || engine == reusable || doomed.contains(engine)) return;
        doomed.add(engine);
    }

    /** 暂停播放，保留播放位置 */
    private void pausePlayback() {
        LegacySession session = currentSession();
        model.pause();
        repeatCheckBox.setSelected(false);
        refreshControls();
        if (session == null) return;
        ClipEngine engine = session.engine();
        // 暂停会自动取消 Repeat，必须同时告诉引擎，否则界面显示未勾选、引擎还在单曲循环
        virtualMusicThreadService.execute(() -> {
            engine.setRepeat(false);
            engine.pause();
        });
    }

    /** 从暂停处继续播放 */
    private void resumePlayback() {
        LegacySession session = currentSession();
        if (session == null) return;
        model.play();
        refreshControls();

        ClipEngine engine = session.engine();
        boolean startMonitor;
        synchronized (engineLock) {
            // 启动途中被暂停的会话从来没挂上监视线程，续播时补一个，否则进度永远不会走
            startMonitor = !monitorRunning;
            monitorRunning = true;
        }
        virtualMusicThreadService.execute(engine::play);
        if (startMonitor) {
            virtualMusicThreadService.execute(new MusicThreadMonitorRunnable(session, this));
        }
    }

    /** 停止播放，进度归零。音频线留着不关，这一首仍在缓存里 */
    private void stopPlayback() {
        LegacySession previous = detachSession();
        model.stop();
        repeatCheckBox.setSelected(false);
        renderProgress();
        refreshControls();
        if (previous != null) virtualMusicThreadService.execute(previous.engine()::rewind);
    }

    /**
     * 切歌。切歌不会自动发生，只由用户点击触发。
     * 正在播放（含暂停）就接着播新曲目，停在停止态就只换选中与标题。
     */
    private void switchTrack(boolean forward) {
        if (model.getTrackCount() == 0 || model.getSelectedTrack() == null) return;
        boolean sessionAlive = model.getState() != PlaybackState.Stopped;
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
        LegacySession session = currentSession();
        if (session == null) return;
        boolean repeat = repeatCheckBox.isSelected();
        ClipEngine engine = session.engine();
        virtualMusicThreadService.execute(() -> engine.setRepeat(repeat));
    }

    /**
     * 曲目自然播完，收尾一次播放会话。由监视线程调用。
     * 已经被停止或切歌取代的会话直接忽略，界面归取代者管。
     */
    public void endSession(LegacySession session) {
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
        // 播完不关音频线：这一首留在缓存里，再按播放直接从零出声
        virtualMusicThreadService.execute(session.engine()::rewind);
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

        // 曲库变了，缓存里那一首可能已被删掉或换过内容，直接丢掉。
        // 刷新按钮在播放/暂停期间是禁用的，所以这里手上的缓存引擎一定没在播
        ClipEngine stale;
        synchronized (engineLock) {
            stale = loadedEngine;
            loadedEngine = null;
            loadedTrack = null;
        }
        if (stale != null) virtualMusicThreadService.execute(stale::close);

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
        PlaybackState state = model.getState();
        boolean playing = state == PlaybackState.Playing;
        boolean active = playing || state == PlaybackState.Paused;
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
    public void updateProgress(LegacySession session) {
        ClipEngine engine = session.engine();
        Progress progress = engine.progress();
        long duration = progress.durationMs();
        long position = progress.positionMs();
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
    public boolean isCurrentSession(LegacySession session) {
        synchronized (engineLock) {
            return session != null && session == currentSession;
        }
    }

    /** 摘掉当前会话：代号自增，让在途的启动与旧监视线程一并失效 */
    private LegacySession detachSession() {
        synchronized (engineLock) {
            sessionCounter++;
            LegacySession previous = currentSession;
            currentSession = null;
            monitorRunning = false;
            return previous;
        }
    }

    private LegacySession currentSession() {
        synchronized (engineLock) {
            return currentSession;
        }
    }

    /**
     * Format milliseconds to MM:SS
     * 每个 tick 要算两次，手工拼比 String.format 少一次 Formatter 与参数数组的分配
     */
    private String formatTime(long ms) {
        long seconds = ms / 1000;
        long remainder = seconds % 60;
        return (seconds / 60) + ":" + (remainder < 10 ? "0" : "") + remainder;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);

        // 浅灰到淡紫的渐变底，半透明控件靠它才有层次；不做真实模糊。
        // 左栏由 listPanel 铺自己的实底，这里跳过它——渐变只有纵向变化，少铺一列像素不影响观感
        g2.setPaint(new GradientPaint(0, 0, theme.gradientTop, 0, getHeight(), theme.gradientBottom));
        g2.fillRect(LIST_WIDTH, 0, getWidth() - LIST_WIDTH, getHeight());

        // 曲库与控制区之间的分隔线
        g2.setColor(theme.border);
        g2.drawLine(LIST_WIDTH, 0, LIST_WIDTH, getHeight());

        g2.dispose();
    }

    /**
     * 旧面板路径用的「引擎 + 代号」对，**第 2 步连同面板里的编排一起删掉**。
     * 真正的播放会话已经搬到顶层 {@link PlaybackSession}；这个壳只是让还没切过去的老路径继续跑，
     * 名字里的 Legacy 就是提醒：不要往它上面加东西。
     *
     * @author li1345825138
     * @date 10/10/2026
     */
    public static final class LegacySession {

        private final ClipEngine engine;

        private final long id;

        private LegacySession(ClipEngine engine, long id) {
            this.engine = engine;
            this.id = id;
        }

        /** 引擎是否还在播或暂停中（播完、停止后为 false） */
        public boolean isActive() {
            return engine.isActive();
        }

        private ClipEngine engine() {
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

        /** 上一次申请重绘的把手矩形，用来把"旧把手"一起圈进重绘范围 */
        private final Rectangle lastThumb = new Rectangle();

        /**
         * 把"只重绘把手那一小块"的申请，外扩成盖得住把手画出来的所有像素的范围。
         *
         * 拖动时上层按把手矩形（约 18×18）申请重绘，而把手画出的描边有一半在它外面、
         * 光晕还要再往外扩散、再整体下移——超出去的那一圈不落在任何一次重绘范围里，
         * 擦不掉，攒起来就是拖动时那条把手拖尾。同时必须带上上一帧把手的位置：
         * 点击轨道会让把手一次跳很远，只圈新位置就会在原地留下一颗旧把手。
         */
        @Override
        public void repaint(long tm, int x, int y, int width, int height) {
            if (width <= 0 || height <= 0) return;
            if (x <= 0 && y <= 0 && width >= getWidth() && height >= getHeight()) {
                // 整块重绘已经把旧把手一并擦掉，之后只管新位置
                lastThumb.setBounds(0, 0, 0, 0);
                super.repaint(tm, x, y, width, height);
                return;
            }
            Rectangle requested = new Rectangle(x, y, width, height);
            Rectangle region = repaintRegionOf(this, requested, lastThumb);
            if (region == null) {
                super.repaint(tm, x, y, width, height);
                return;
            }
            lastThumb.setBounds(requested);
            super.repaint(tm, region.x, region.y, region.width, region.height);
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

        /** 把手的布局矩形。参见 MusicControlPanel.thumbBoundsOf */
        Rectangle thumbBounds() {
            return new Rectangle(thumbRect);
        }

        /**
         * 已播放那一段的矩形。
         * 渐变是从轨道起点铺到把手中心的，长度一变整段颜色都跟着伸缩，
         * 所以这一段整个都要算进重绘范围，不能只圈把手。
         */
        Rectangle fillBounds() {
            int thumbCenter = thumbRect.x + thumbRect.width / 2;
            int fillWidth = Math.max(0, Math.min(trackRect.width, thumbCenter - trackRect.x));
            return new Rectangle(trackRect.x, trackBandY(), fillWidth, theme.trackHeight);
        }

        /** 一次局部重绘最终申请的范围 */
        Rectangle repaintRegion(Rectangle requested, Rectangle previous) {
            return dirtyRegionFor(requested, previous, thumbPaintPadding(theme), fillBounds());
        }

        /** 轨道底那一条的纵向位置 */
        private int trackBandY() {
            return trackRect.y + (trackRect.height - theme.trackHeight) / 2;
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

            int trackY = trackBandY();
            Shape whole = new RoundRectangle2D.Float(trackRect.x, trackY, trackRect.width, theme.trackHeight,
                    theme.trackHeight, theme.trackHeight);

            boolean enabled = slider.isEnabled();
            g2.setColor(enabled ? theme.trackBg : theme.disabledTrackBg);
            g2.fill(whole);

            Rectangle played = fillBounds();
            if (enabled && played.width > 0) {
                Shape fill = new RoundRectangle2D.Float(played.x, played.y, played.width, played.height,
                        theme.trackHeight, theme.trackHeight);
                // 渐变铺满已播放那一段，和原型的 .progress-fill 一致；铺满整条轨道会让颜色永远停在紫色端
                g2.setPaint(new GradientPaint(played.x, played.y, theme.accent,
                        played.x + played.width, played.y, theme.accentEnd));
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
