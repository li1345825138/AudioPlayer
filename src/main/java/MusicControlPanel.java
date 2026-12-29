import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.ActionListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.util.Arrays;
import java.util.List;

/**
 * Music Control Panel
 * Glassmorphism 外观的播放控制面板，见 docs/specs/2026-10-10-glassmorphism-ui-rebuild.md
 *
 * 面板只做两件事：把 PlaybackModel 的状态渲染出来，把用户操作翻译成模型迁移与播放会话调用。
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
     * 生产侧的接缝绑定：装载是流式的（只读文件头或 MP3 帧头，再开一条输出线），
     * 仍由播放会话放到命令线程上，免得任何一次打开设备卡住界面。
     * 换成别的引擎只改这一处。
     */
    private static final AudioEngineFactory STREAMING_ENGINE_FACTORY = StreamingEngine::open;

    private final Theme theme = Theme.GLASSMORPHISM;

    /** 曲库、选中曲目、以及用于显示的进度 */
    private final PlaybackModel model = new PlaybackModel();

    // ---- 左侧曲库 ----
    private DefaultListModel<String> defaultModule;
    private JList<String> musicList;
    private GlassListCellRenderer listRenderer;
    private JPanel listPanel;

    // ---- 控制区 ----
    private JLabel selectMusicTitle;
    private GlassIconButton previousMusicBtn;
    private GlassIconButton playPauseMusicBtn;
    private GlassIconButton nextMusicBtn;
    private GlassIconButton stopMusicBtn;
    private GlassCheckBox repeatCheckBox;
    private GlassTextButton refreshMusicListBtn;
    private SeekBar progressSlider;
    private JLabel currentTimeLabel;
    private JLabel totalTimeLabel;

    private final Shape playIcon;
    private final Shape pauseIcon;

    // ---- 播放 ----

    private final String musicPath;

    /**
     * 播放会话：一次播放的唯一 owner。
     * 面板只做两件事——把点击翻译成会话上的动作，以及听它的通知去画界面；
     * 存活规则、缓存、进度轮询、状态全在它里面。
     */
    private final PlaybackSession playback;

    /** 面板自己同步列表选中项时置位，避免把程序性选中当成用户点击 */
    private boolean syncingSelection;

    /**
     * Music Control Panel Constructor
     * @param musicsPath the root of music files locate path
     */
    public MusicControlPanel(String musicsPath) {
        this(musicsPath, STREAMING_ENGINE_FACTORY);
    }

    /**
     * 注入引擎来源的构造器。
     * 预览与自检要渲染"播放中"这类状态，而状态现在归播放会话——换成内存替身就不必为了
     * 画一张图去开真实音频设备。接缝这一头本来就是两个适配器：生产用流式引擎，验证用替身。
     * @param musicsPath 曲库目录
     * @param engines 引擎来源
     */
    MusicControlPanel(String musicsPath, AudioEngineFactory engines) {
        setLayout(null);
        setOpaque(true);
        setFocusable(true);
        this.musicPath = musicsPath;
        this.playIcon = Icons.play(theme.iconLargeSize);
        this.pauseIcon = Icons.pause(theme.iconLargeSize);
        this.playback = new PlaybackSession(engines, new ScreenUpdater());
        setUpComponents();
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(DESIGN_WIDTH, DESIGN_HEIGHT);
    }

    /**
     * Return all tracks in the music directory, WAV and MP3 mixed, in directory listing order
     * @return all the tracks, empty when there is none
     */
    private List<Track> getMusicList() {
        File musicFiles = new File(musicPath);
        if (!musicFiles.exists()) {
            musicFiles.mkdir();
            JOptionPane.showMessageDialog(this, "songs directory is not exists, auto create", "Warning", JOptionPane.WARNING_MESSAGE);
            return List.of();
        }
        String[] musicNames = musicFiles.list((dir, name) -> Track.isTrackFile(name));
        if (musicNames == null) return List.of();
        return Track.listOf(Arrays.asList(musicNames));
    }

    /**
     * 曲目到文件路径。目录与文件名是曲库侧的知识，
     * 不往播放会话与音频引擎里带——它们只认路径。
     * @param track 曲目
     * @return 曲目文件路径
     */
    private String trackPath(Track track) {
        return musicPath + track.fileName();
    }

    /**
     * 曲目文件路径换回曲目名，{@link #trackPath} 的反向。
     * 不能从路径里截：重名的几条曲目名带扩展名，只有曲库知道。曲库里已经没有它时退回完整文件名
     */
    private String trackName(String trackPath) {
        return model.getLibrary().stream()
                .filter(track -> trackPath(track).equals(trackPath))
                .map(Track::name)
                .findFirst()
                .orElseGet(() -> new File(trackPath).getName());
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
        List<Track> tracks = getMusicList();
        applyLibrary(tracks);

        this.listPanel = new JPanel(null);
        this.listPanel.setOpaque(true);
        this.listPanel.setBackground(theme.listSurface);
        this.listPanel.setBounds(0, 0, LIST_WIDTH, DESIGN_HEIGHT);
        this.add(this.listPanel);

        JLabel listHeading = new JLabel("MUSIC LIBRARY");
        listHeading.setFont(theme.fontListHeading);
        listHeading.setForeground(theme.textMuted);
        listHeading.setBounds(12, 12, LIST_WIDTH - 24, 14);
        this.listPanel.add(listHeading);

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

        JScrollPane musicListScrollPanel = new JScrollPane(this.musicList);
        musicListScrollPanel.setBounds(10, 32, LIST_WIDTH - 20, DESIGN_HEIGHT - 42);
        musicListScrollPanel.setBorder(null);
        musicListScrollPanel.setOpaque(false);
        musicListScrollPanel.getViewport().setOpaque(false);
        musicListScrollPanel.getVerticalScrollBar().setUI(new GlassScrollBarUI(theme));
        musicListScrollPanel.getVerticalScrollBar().setUnitIncrement(16);
        musicListScrollPanel.getVerticalScrollBar().setOpaque(false);
        musicListScrollPanel.setFocusable(false);
        this.listPanel.add(musicListScrollPanel);

        if (tracks.isEmpty()) SwingUtilities.invokeLater(this::warnNoMusic);
    }

    /** 把扫描到的曲库同时交给列表与模型，两边的索引必须一一对应 */
    private void applyLibrary(List<Track> tracks) {
        this.defaultModule.addAll(tracks.stream().map(Track::name).toList());
        this.model.setLibrary(tracks);
    }

    private void warnNoMusic() {
        JOptionPane.showMessageDialog(this, "There are no WAV or MP3 files in the songs/ directory",
                "Warning", JOptionPane.WARNING_MESSAGE);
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

        this.previousMusicBtn = addIconButton(Icons.previous(theme.iconSize), false, cursorX, rowTop,
                "Previous", e -> switchTrack(false));
        cursorX += theme.iconButtonSize + gap;

        // 三分支（播放中→暂停 / 暂停中→续播 / 停止态→起播）收进了会话，面板不再自己判断
        this.playPauseMusicBtn = addIconButton(playIcon, true, cursorX, rowTop,
                "Play (Space)", e -> togglePlayPause());
        cursorX += theme.iconButtonLargeSize + gap;

        this.nextMusicBtn = addIconButton(Icons.next(theme.iconSize), false, cursorX, rowTop,
                "Next", e -> switchTrack(true));
        cursorX += theme.iconButtonSize + gap;

        this.stopMusicBtn = addIconButton(Icons.stop(theme.iconSize), false, cursorX, rowTop,
                "Stop", e -> playback.stop());
        cursorX += theme.iconButtonSize + gap;

        this.repeatCheckBox = new GlassCheckBox(theme, "Repeat");
        this.repeatCheckBox.addActionListener(e -> playback.setRepeat(repeatCheckBox.isSelected()));
        int checkHeight = this.repeatCheckBox.getPreferredSize().height;
        this.repeatCheckBox.setBounds(cursorX, centerY - checkHeight / 2,
                Math.max(120, this.repeatCheckBox.getPreferredSize().width), checkHeight);
        this.add(this.repeatCheckBox);
    }

    /** 造一个图标按钮并摆好。按钮外框比圆形本体大一圈 PAD，left / top 给的是圆形本体的左上角 */
    private GlassIconButton addIconButton(Shape icon, boolean primary, int left, int top,
                                          String toolTip, ActionListener action) {
        GlassIconButton button = new GlassIconButton(theme, icon, primary);
        Dimension size = button.getPreferredSize();
        button.setBounds(left - GlassIconButton.PAD, top - GlassIconButton.PAD, size.width, size.height);
        button.setToolTipText(toolTip);
        button.addActionListener(action);
        this.add(button);
        return button;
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

        this.currentTimeLabel = addTimeLabel(CONTENT_LEFT, rowTop + 6, labelWidth, SwingConstants.RIGHT);

        this.progressSlider = new SeekBar(theme);
        this.progressSlider.setBounds(CONTENT_LEFT + labelWidth + gap, rowTop, trackWidth, rowHeight);
        this.progressSlider.setFocusable(false);
        this.progressSlider.setEnabled(false);
        // 拖动中让时间显示跟着手走，落位由 mouseReleased 交给模型
        this.progressSlider.addChangeListener(e -> {
            if (!model.isSeeking()) return;
            currentTimeLabel.setText(formatTime(model.positionAtPercent(progressSlider.getValue())));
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
                long target = model.positionAtPercent(progressSlider.getValue());
                model.endSeek(target);
                playback.seek(target);
                renderProgress();
            }
        });
        this.add(this.progressSlider);

        this.totalTimeLabel = addTimeLabel(CONTENT_RIGHT - labelWidth, rowTop + 6, labelWidth, SwingConstants.LEFT);
    }

    private JLabel addTimeLabel(int left, int top, int width, int alignment) {
        JLabel label = new JLabel("0:00");
        label.setFont(theme.fontTime);
        label.setForeground(theme.textMuted);
        label.setHorizontalAlignment(alignment);
        label.setBounds(left, top, width, 20);
        this.add(label);
        return label;
    }

    /** 空格播放 / 暂停，与重构前一致：只在播放或暂停中生效 */
    private void setUpKeyboard() {
        this.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() != KeyEvent.VK_SPACE) return;
                // 与按钮不同：空格键只在已经在播或已暂停时才动作，不从停止态起播
                if (playback.state() == PlaybackState.Stopped) return;
                togglePlayPause();
            }
        });
    }

    // ================= 播放 =================

    /** 播放/暂停。按钮与空格键都走这里；曲目由面板给出（会话不认曲库） */
    private void togglePlayPause() {
        Track track = model.getSelectedTrack();
        if (track == null) return;
        playback.togglePlayPause(trackPath(track));
    }

    /**
     * 切歌。切歌不会自动发生，只由用户点击触发。
     * 正在播放（含暂停）就接着播新曲目，停在停止态就只换选中与标题。
     */
    private void switchTrack(boolean forward) {
        if (model.getSelectedTrack() == null) return;
        boolean playing = playback.state() != PlaybackState.Stopped;
        if (forward) {
            model.next();
        } else {
            model.previous();
        }
        syncTitle();
        syncListSelection();
        if (playing) {
            playback.play(trackPath(model.getSelectedTrack()));
        } else {
            renderProgress();
            refreshControls();
        }
    }

    /**
     * 播放会话的通知去处。
     * 回调可能来自会话自己的工作线程，所以一律切回 EDT 再动控件。
     */
    private final class ScreenUpdater implements PlaybackSession.Observer {

        @Override
        public void stateChanged(PlaybackState state) {
            SwingUtilities.invokeLater(() -> {
                // Repeat 属于播放会话，勾选态跟着它走，不在面板里另存一份
                repeatCheckBox.setSelected(playback.repeat());
                if (state == PlaybackState.Stopped) model.resetProgress();
                renderProgress();
                refreshControls();
            });
        }

        @Override
        public void progressChanged(Progress reported) {
            SwingUtilities.invokeLater(() -> {
                // 画会话此刻的进度，不画报来的那一个：它排队的时候，排在前面的点击可能已经停止或切歌。
                // 停止与切歌都在界面线程上按下，所以问到之后、画完之前不会又变
                Progress current = playback.progress();
                model.setDurationMs(current.durationMs());
                // 拖动期间 tick 会自行忽略，不会用后台位置把把手和时间标签拉回去
                model.tick(current.positionMs());
                renderProgress();
            });
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            // 回到停止那条通知先排进了队列，所以弹框出现时界面已经是停止态，曲目仍选中
            SwingUtilities.invokeLater(() -> warnPlaybackFailed(trackName(trackPath), reason));
        }
    }

    private void warnPlaybackFailed(String trackName, String reason) {
        JOptionPane.showMessageDialog(this, "Cannot play \"" + trackName + "\"\n" + reason,
                "Warning", JOptionPane.WARNING_MESSAGE);
    }

    /** 刷新曲库：重新扫描 songs/ 目录 */
    private void refreshMusicList() {
        List<Track> tracks = getMusicList();

        // 曲库变了，手上那一首可能已被删掉或换过内容：放掉它，下次播放重新读盘。
        // 刷新按钮在播放/暂停期间是禁用的，所以这时一定是停止态
        playback.forget();

        syncingSelection = true;
        try {
            this.defaultModule.removeAllElements();
            this.musicList.clearSelection();
        } finally {
            syncingSelection = false;
        }

        applyLibrary(tracks);
        syncTitle();
        renderProgress();
        refreshControls();

        if (tracks.isEmpty()) warnNoMusic();
    }

    // ================= 状态呈现 =================

    /**
     * 把模型状态渲染到各个控件上。
     * 图标、启用态该怎样，全部由这里决定，外部不需要知道按钮长什么样。
     */
    private void refreshControls() {
        PlaybackState state = playback.state();
        boolean playing = state == PlaybackState.Playing;
        boolean active = state != PlaybackState.Stopped;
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
        Track track = model.getSelectedTrack();
        this.selectMusicTitle.setText(track == null ? PLACEHOLDER : track.name());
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
}
