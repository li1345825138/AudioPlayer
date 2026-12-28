import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;

/**
 * 流式播放引擎判定"自己播完"与取出监听者，必须在同一次加锁里：判定之后才换上来的监听者，不能收到前一次的播完。
 *
 * 放锁与取监听者之间只隔几纳秒，靠多根线程去撞，核少的机器上撞不出来。所以这里不碰运气：
 * 装入引擎之前改写它的字节码，每次放锁之后都调一下 {@link #unlocked}，后一次出声就能正好排在判定刚放锁的那一刻。
 * 改写只多出这一个调用，引擎的其它行为不变；也因此单独成一个套件，不影响别的断言用的引擎。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class ListenerHandoverTest {

    /** 引擎下一次放锁之后要做的事，做一次就撤掉 */
    private static volatile Runnable onNextUnlock;

    public static void main(String[] args) throws Exception {
        hookEngineUnlocks();
        listenerSwappedRightAfterFinishing();

        System.exit(Expect.report(ListenerHandoverTest.class));
    }

    private static void listenerSwappedRightAfterFinishing() throws Exception {
        Expect.section("刚判定播完就换了监听者");
        FakeLine line = new FakeLine();
        FrameSource source = FrameSource.open(SampleTrack.wav(1_000));
        StreamingEngine engine = StreamingEngine.openOn(source, line);
        RecordedEvents first = new RecordedEvents();
        RecordedEvents second = new RecordedEvents();
        try {
            line.holdAt(source.frameCount() - 1);
            engine.play(first);
            Expect.isTrue(line.awaitBlocked(), "该写的都写完了，只差尾音");

            // 尾音播完之后，引擎的下一次加锁就是判定播完的那一次
            onNextUnlock = () -> {
                try {
                    engine.play(second);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            };
            line.release();
            Expect.isTrue(first.awaitNext(), "前一次的播完报给前一次的监听者");
            Expect.equal(second.finishedCount(), 0, "后一次的监听者没有收到它");

            // 播放线程还在上报时换的监听者，跳转会让它重新跑起来
            engine.seek(0);
            Expect.isTrue(second.awaitNext(), "后一次自己播完，报给后一次的监听者");
        } finally {
            engine.close();
        }
        Expect.equal(first.finishedCount(), 1, "前一次恰好报一次");
        Expect.equal(second.finishedCount(), 1, "后一次恰好报一次");
        Expect.equal(first.failures().size() + second.failures().size(), 0, "没有上报播到中途失败");
    }

    /** 由改写过的引擎调用，在刚放锁的那根线程上 */
    static void unlocked() {
        Runnable action = onNextUnlock;
        if (action == null) return;
        onNextUnlock = null;
        action.run();
    }

    /** 必须赶在引擎的类装入之前，晚了 defineClass 会抛 LinkageError */
    private static void hookEngineUnlocks() throws Exception {
        byte[] original;
        try (InputStream in = ListenerHandoverTest.class.getResourceAsStream("StreamingEngine.class")) {
            original = in.readAllBytes();
        }
        ClassDesc hook = ClassDesc.of(ListenerHandoverTest.class.getName());
        ClassFile classFile = ClassFile.of();
        byte[] hooked = classFile.transformClass(classFile.parse(original),
                ClassTransform.transformingMethodBodies((code, element) -> {
                    code.with(element);
                    if (element instanceof MonitorInstruction monitor && monitor.opcode() == Opcode.MONITOREXIT) {
                        code.invokestatic(hook, "unlocked", MethodTypeDesc.of(ConstantDescs.CD_void));
                    }
                }));
        MethodHandles.lookup().defineClass(hooked);
    }
}
