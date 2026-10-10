/**
 * Music play status monitor thread
 * use for monite whether music timeline has reach the end or pausing
 *
 * 只做两件事：周期性把真实播放位置喂给面板，以及在曲目播完后让面板收尾。
 * 界面该显示什么由面板决定，这里不碰任何控件，也不需要知道引擎怎么用。
 *
 * @author li1345825138
 * @date 02/27/2023
 */
public class MusicThreadMonitorRunnable implements Runnable {

    /** 进度刷新间隔，200ms 足够让进度条看起来是连续的 */
    private static final long TICK_MS = 200;

    // 本次要盯的播放会话
    private final MusicControlPanel.PlaybackSession session;

    // music control panel
    private final MusicControlPanel musicControlPanel;

    /**
     * Constructor
     * @param session - 本次播放会话
     * @param musicControlPanel - music control panel
     */
    public MusicThreadMonitorRunnable(MusicControlPanel.PlaybackSession session,
                                      MusicControlPanel musicControlPanel) {
        this.session = session;
        this.musicControlPanel = musicControlPanel;
    }

    @Override
    public void run() {
        Diag.log("会话 " + session.id() + " 监视线程启动");
        while (musicControlPanel.isCurrentSession(session) && session.isActive()) {
            musicControlPanel.updateProgress(session);
            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        Diag.log("会话 " + session.id() + " 监视线程退出：isCurrentSession="
                + musicControlPanel.isCurrentSession(session) + " isActive=" + session.isActive());
        // 会话已被停止或切歌取代时，endSession 会直接忽略，界面归取代者管
        musicControlPanel.endSession(session);
    }
}
