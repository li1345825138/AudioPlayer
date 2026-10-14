/**
 * 一次进度读数。
 * 当前位置与总时长总是一起用（界面要同时显示两者，进度条也要按两者算），合成一个值传。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
public record Progress(long positionMs, long durationMs) {
}
