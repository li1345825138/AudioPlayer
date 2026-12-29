import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 记下播放会话报出来的通知。会话在自己的线程上报，断言前先用 {@link Await} 等它落地。
 * 引擎上报的事件另见 {@link RecordedEvents}。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class RecordedNotices implements PlaybackSession.Observer {

    private final List<PlaybackState> states = Collections.synchronizedList(new ArrayList<>());

    private final List<Progress> progresses = Collections.synchronizedList(new ArrayList<>());

    /** 最近一次报状态的时候，已经报过几次进度 */
    private int progressesBeforeLastState;

    private final List<Failure> failures = Collections.synchronizedList(new ArrayList<>());

    /** 一次播放失败通知，连同它到达时界面最后收到的状态与播放位置（还没收到过进度时为 -1） */
    record Failure(String trackPath, String reason, PlaybackState stateSeen, long positionSeen) {
    }

    @Override
    public void stateChanged(PlaybackState state) {
        synchronized (progresses) {
            states.add(state);
            progressesBeforeLastState = progresses.size();
        }
    }

    @Override
    public void progressChanged(Progress progress) {
        progresses.add(progress);
    }

    @Override
    public void playbackFailed(String trackPath, String reason) {
        Progress seen = lastProgress();
        failures.add(new Failure(trackPath, reason, lastState(), seen == null ? -1 : seen.positionMs()));
    }

    /** 报过的状态，按先后顺序 */
    List<PlaybackState> states() {
        synchronized (states) {
            return List.copyOf(states);
        }
    }

    /** 这个状态报过几次 */
    int count(PlaybackState state) {
        return Collections.frequency(states(), state);
    }

    /** 最近一次报的状态，还没报过则为 null */
    PlaybackState lastState() {
        synchronized (states) {
            return states.isEmpty() ? null : states.getLast();
        }
    }

    /** 报过的进度，按先后顺序 */
    List<Progress> progresses() {
        synchronized (progresses) {
            return List.copyOf(progresses);
        }
    }

    /** 报过几次进度 */
    int progressCount() {
        return progresses.size();
    }

    /** 最近一次报的进度，还没报过则为 null */
    Progress lastProgress() {
        synchronized (progresses) {
            return progresses.isEmpty() ? null : progresses.getLast();
        }
    }

    /** 最近一次报状态之后又报过的进度，按先后顺序。"归零之后还有没有别的"看它 */
    List<Progress> progressesSinceLastState() {
        synchronized (progresses) {
            return List.copyOf(progresses.subList(progressesBeforeLastState, progresses.size()));
        }
    }

    /** 播放失败的提示，按先后顺序，每条是"曲目: 原因" */
    List<String> failures() {
        return failuresInContext().stream().map(failure -> failure.trackPath() + ": " + failure.reason()).toList();
    }

    /** 同上，连同每条到达时界面的样子 */
    List<Failure> failuresInContext() {
        synchronized (failures) {
            return List.copyOf(failures);
        }
    }
}
