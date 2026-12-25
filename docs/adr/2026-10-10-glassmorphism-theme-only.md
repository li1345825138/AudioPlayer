# 只固化 Glassmorphism 一种主题，其余 7 种风格原型不实现

`prototype/button-style-prototype.html` 用 `data-style` 变量演示了 8 种按钮风格（Glassmorphism、Neumorphism、Material Flat、Gradient Rounded、Spotify Circular、Minimal Icon、Retro Pixel、Outline Ghost），并带一个运行时的风格切换器。原型的作用是比较与选型，不是交付清单。我们决定：只实现 **Glassmorphism** 作为面板的固定外观，另外 7 种不实现、不保留切换器。

为了让这个选择将来仍可撤销，风格数值不写死在绘制代码里，而是抽成一个 `Theme` token 对象（颜色 / 圆角 / 阴影 / 描边），绘制逻辑只读 token。将来若想换风格，是新增一个 `Theme` 实现并改一处绑定，而不是重写绘制代码。

**Considered Options**：8 种全实现 + 键盘 1-8 切换（可在真实程序里逐个比对，但要维护 8 套绘制分支）；先做 2-3 种候选（折中，仍需切换器基础设施）。两者都被否掉，因为本项目是一个单窗口小工具，风格切换器不属于产品功能。

**Consequences**：预置了"换主题只换 token"的结构；如果将来真要加第二种风格，绘制层应能直接复用，但**模糊背景**这一 Glassmorphism 特征不会随之泛化（见 spec 的 Out of Scope）。

**2026-12-25 更新**：`Theme` 内部的 Builder 已删除，Glassmorphism 的取值直接写在私有构造器里（原先每个 token 要写四遍，漏赋值还不会报错）。"绘制层只读 token、绑定只有一处"不变；将来加第二种风格时，需要先给 `Theme` 补一条传入取值的构造路径。
