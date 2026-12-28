# 03: 迁到 Maven（行为不变）

**What to build:** 维护者用一条 Maven 命令完成编译、断言和打包，产物仍是项目根目录下、与 `songs/` 相邻的一个可双击运行的 jar。播放器的行为与外观一丝不变。

这张工单挡住所有改代码的工单，范围要收紧：只做构建迁移本身，文档更新交给工单 04。详细决定见 `../spec.md` 的「第一步」。

为了让后续工单能并行：断言套件要按命名约定自动发现并逐个在独立进程里执行，不在构建描述文件里维护套件名单——否则每张新增套件的工单都会改同一处而互相冲突。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [x] 一条 Maven 命令依次完成编译、运行全部断言套件、打包
- [x] 使用本机已安装的 Maven，不引入 Maven Wrapper
- [x] Maven 的本地仓库指向项目内的一个目录，该目录被 git 忽略；一次干净构建之后，用户目录的全局缓存里没有因本项目新增的内容
- [x] 源码在 Maven 标准目录结构里，文件用 `git mv` 移动，历史可以追溯；所有类仍在默认包
- [x] 原先独立的工具（预览图渲染、绘制基准）并入测试源码，仍能运行
- [x] 编译目标为 Java 25，源码编码 UTF-8
- [x] 现有 5 个断言套件不改内容，全部被执行并通过（需要图形环境的那个套件在无图形环境下失败属于既有限制，报告里写明实际运行环境与结果）
- [x] 套件按命名约定自动发现：新增一个符合约定的套件不需要改构建描述文件
- [x] 任一套件以非零状态退出时构建失败并且不产出 jar（用一个临时的必败套件验证，验证后删除）
- [x] 用 Maven 的标准跳过开关可以跳过断言而仍然打出 jar
- [x] 产物是项目根目录下的 `AudioPlayer.jar`，清单里有主类；包内只有生产代码，没有测试类与工具类
- [x] 删除旧构建脚本、手写的 IDE 模块文件与旧的 IDE 打包配置；git 忽略规则加入 Maven 输出目录与项目内本地仓库目录
- [x] 不声明任何第三方运行时依赖
- [x] 除路径相关的必要调整外，不改动任何 Java 源码的内容

## Comments

### 2026-12-27 实施结果

分支 `ticket/03-maven-migration`。验收条件全部验证过。

**命令**（都在项目根目录执行；工单 04 据此改文档）

| 用途 | 命令 |
| --- | --- |
| 清空重建、跑断言、打包 | `mvn clean package` |
| 跳过断言，仍打出 jar | `mvn clean package -DskipTests` |
| 重新生成预览图 | 先构建一次，再 `java -cp target/classes:target/test-classes PreviewRenderer prototype/render` |
| 绘制基准 | 先构建一次，再 `java -cp target/classes:target/test-classes PaintBench` |

- Windows 的 java 要把类路径分隔符 `:` 换成 `;`。
- 只想为预览图编译而不跑断言，用 `mvn test-compile`。
- `-Dmaven.test.skip=true` 也能跳过，但它连测试源码都不编译，之后跑不了预览图和基准。
- `mvn clean` 会删掉 `target/`、根目录的 `AudioPlayer.jar` 和 `prototype/render/`（原脚本也清这几样）。不带 `clean` 的 `mvn package` 断言失败时，根目录会留着上一次的旧 jar，所以文档里应当写带 `clean` 的命令。
- 构建后 `target/` 会保留，原脚本则会删掉中间产物。

**项目内本地仓库**：`.m2/repository`（忽略规则是 `/.m2/`），由 `.mvn/maven.config` 指定，从子目录用 `-f` 调用也指向同一处。目前 18 MB。新 worktree 可以把别处的 `.m2/` 复制过来省掉下载。

**新增断言套件**：放进 `src/test/java`，类名以 `Test` 结尾、带 `main()`、失败时以非零状态退出即可，不用改 `pom.xml`。按类名字母序执行，遇到第一个失败就中止。辅助类的类名不要以 `Test` 结尾。

**各套件结果**（WSL2，OpenJDK 25.0.5.1，Maven 3.9.12，`DISPLAY=:0`）：迁移前后一致。

| 套件 | 断言数 | 失败 |
| --- | --- | --- |
| MusicLibraryTest | 2 | 0 |
| PaintDifferentialTest（要建窗口） | 19 | 0 |
| PlaybackModelTest | 34 | 0 |
| PlaybackSessionTest | 68 | 0 |
| WavFrameSourceTest | 118 | 0 |

去掉 `DISPLAY` 后 PaintDifferentialTest 抛 HeadlessException，构建中止，属于既有限制。因为改成了字母序，此时排在它后面的三个套件都不会执行（原脚本里只有 WavFrameSourceTest 排在它后面）。

**其它验证**

- 全局缓存：第一次构建时项目内仓库是空的。历次构建前后对 `~/.m2` 全部文件的路径、大小、修改时间做比对，没有差异。
- 临时必败套件：以状态 1 退出的、抛未捕获异常的各试一次，都没改 `pom.xml` 就被发现。两次构建都失败，根目录都没有 jar，包括事先留有旧 jar 的那次。两个临时套件已删除。
- jar 的条目清单与旧脚本产物完全相同（33 个 class 加清单），`Main-Class: AudioPlayerGUI`。体积从 54092 字节变为 59535 字节，推测是 Maven 默认带完整调试信息所致，未逐一核对。
- 用旧产物的 class 与新编译的 class 各渲染一遍预览图，7 张 PNG 逐字节相同。
- 把 jar 复制到空目录启动，10 秒内没有退出或报错，并创建了 `songs/`。本机没有音频设备，没有验证出声。

**需要知道的取舍**

- `src/META-INF/MANIFEST.MF` 一并删除：它只服务于 IDE 打包，主类现在只在 `pom.xml` 里声明一处。
- `.idea/` 除了模块文件与打包配置，还删了写死 Java 21 的 `compiler.xml`，并改写 `misc.xml` 让 IDE 从 `pom.xml` 导入、JDK 改为 25。没有在 IDEA 里实际打开验证过。
- 原脚本打包后会检查主类与清单，现在没有对应的构建步骤：主类由 `pom.xml` 声明，历史残留靠 `clean` 避免。
- Maven 坐标取为 `io.github.li1345825138:audio-player:1.3.0-SNAPSHOT`，版本号接在现有标签 v1.2.0 之后。

**留给别的工单**

- `Expect.java` 的类注释仍写着"不引入 JUnit 或构建工具"，`PlaybackModelTest.java` 的注释仍指向 `test/PlaybackSessionTest.java`。前者不是路径问题，后者属于"套件不改内容"，所以都没动。工单 04 也不改代码，需要另找工单顺手改掉。
- 工单 10：断言套件的类路径取自 Maven 的测试类路径，新依赖会自动带上。jar 由 maven-jar-plugin 直接写到项目根目录，合并依赖时要留意输出位置。
