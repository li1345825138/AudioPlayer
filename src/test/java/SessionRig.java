import java.io.File;
import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 真实的播放会话接真实的引擎，每次装载的音频线都卡在同一帧，引擎写满了等在那里。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class SessionRig {

    final PlaybackSession session;

    private final EngineRig.KnownTrack track;

    private final long heldAt;

    private final BlockingQueue<HookedRig> loaded = new LinkedBlockingQueue<>();

    private HookedRig current;

    /**
     * @param heldAt 音频线卡在这一帧
     * @param observer 会话的通知交给谁
     */
    SessionRig(EngineRig.KnownTrack track, long heldAt, PlaybackSession.Observer observer) {
        this.track = track;
        this.heldAt = heldAt;
        this.session = new PlaybackSession(this::load, observer);
    }

    private AudioEngine load(String trackPath) throws IOException {
        try {
            HookedRig rig = new HookedRig(EngineRig.KnownTrack.of(new File(trackPath)));
            rig.line.holdAt(heldAt);
            loaded.add(rig);
            return rig.engine;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 按下播放。返回要用的那一条：继续时还是手上那一条，否则等它重新装载。写没写满还要再等 {@link FakeLine#awaitBlocked} */
    HookedRig play() throws InterruptedException {
        boolean resume = session.state() == PlaybackState.Paused;
        session.play(track.file().getPath());
        if (!resume) current = loaded.poll(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
        if (current == null) throw new IllegalStateException("没有重新装载");
        return current;
    }
}
