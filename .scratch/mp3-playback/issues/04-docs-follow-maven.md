# 04: 文档跟随 Maven

**What to build:** 读文档的人按文档里写的目录和命令操作时，得到的是迁到 Maven 之后真实可用的结果，而不是已经不存在的脚本和路径。

这是纯文档工单，与其它代码工单并行。它只改构建、目录、命令相关的内容；README 里对功能的描述（支持哪些格式、播放失败的表现）由工单 12 统一更新，这里不动，以免多张工单同时改同一段。规格见 `../spec.md`。

**Blocked by:** 03

**Status:** ready-for-agent

- [x] README 里的构建与运行说明改为 Maven 的做法，包括如何跳过断言、产物在哪里、运行需要什么版本的 JRE
- [x] 重新生成预览图的步骤改为迁移后可用的命令，并实际照着执行一遍确认可行
- [x] 文档里仍被当作操作指引的旧目录、旧脚本、旧命令全部改对（README、ADR、已有的规格与验收文档）
- [x] ADR 与已有规格里属于历史叙述的内容不改写；确有必要时在末尾加一条带日期的补记，说明目录与构建方式后来的变化
- [x] 全仓库文档里搜不到仍指向旧构建脚本的操作指引
- [x] 没有改动 README 里关于播放器功能的描述
- [x] 没有改动任何代码与构建文件

## Comments

### 2026-12-27 实施结果

分支 `ticket/04-docs-follow-maven`。验收条件全部核对过。

**改了什么**

- `README.md`：原先没有构建说明，新增「Build & Run」一节（构建、跳过断言、运行、项目内本地仓库、重新生成预览图、绘制基准）。另外只改了 TODO 里 `PaintBench.java` 的路径。功能描述没动。
- `docs/verification/2026-11-20-streaming-engine.md`：构建那一行改为 `mvn clean package`。
- `docs/specs/2026-10-10-glassmorphism-ui-rebuild.md`：「测试如何运行」里的 `javac` 命令块换成现在可用的命令，并注明日期；文末加一条补记，列出旧目录、旧脚本与现在的对应关系。
- `docs/adr/2026-10-14-precise-slider-repaint.md`：末尾加一条补记，说明两个文件的新位置。

**实际执行过的命令**（WSL2，`DISPLAY=:0`）

- 先 `mvn clean`，再原样执行 README 里重新生成预览图的两条命令：生成 7 张 PNG。
- `mvn clean package`：5 个套件全部通过，根目录产出 jar。`mvn clean package -DskipTests`：不跑断言，仍产出 jar。
- 旧规格里单独跑 `PlaybackModelTest` 的命令、README 提到的 `PaintBench`：都正常结束。
- 前后比对 `~/.m2`，没有变化。

**没有验证的**：Windows 上的命令（分号分隔、加引号的类路径）没有在 Windows 上跑过。

**仍能搜到的旧名字**：`build.sh`、`test/`、`tools/` 还出现在上面那份规格和 ADR 的历史叙述里，都不是操作指引，由各自文末的补记说明。

**留给别的工单**：上面那份验收清单的「异常路径」仍写着装载失败后程序退出，工单 05 合并后就过时了。这是行为描述，不在本工单范围内。
