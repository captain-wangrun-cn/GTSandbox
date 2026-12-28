# AGENTS.md — GTSandbox AI 协作规范

本文件用于指导 AI 编程助手在 `GTSandbox` 仓库中进行开发，确保两位协作者与 AI 生成的代码风格、技术路线和资产规范保持一致。

## 1. 项目概况与技术栈

- **项目名称**：GTSandbox（Minecraft 巨大娘交互沙盒模组）
- **游戏版本**：Minecraft `1.20.1`
- **模组加载器**：Forge `47.4.32`（`loader_version_range=[47,)`）
- **Java 版本**：Java 17（`toolchain.languageVersion = 17`）
- **映射表**：Official Mojang Mappings（`official`）— 编写代码时严格使用 Mojmap 类名与方法名，勿混用 MCP/Yarn 名称
- **核心前置**：GeckoLib 4（`software.bernie.geckolib:geckolib-forge-1.20.1:4.8.4`）
- **Mod ID**：`gtsandbox`
- **基础包名**：`work.wstudio.gtsandbox`（主类 `Gtsandbox.java`，配置类 `Config.java`）

## 2. 核心架构红线（不可违背）

1. **固体躯体碰撞**：
   - 严禁通过每帧 `setBlock` 放置/删除真方块来模拟实体身体。
   - 采用**骨骼驱动的多部件硬碰撞箱**（参考 `Boat` / `Shulker` 的 `canBeCollidedWith` 机制），并在肢体移动时对站立其上的实体施加同步位移（Delta Sync）。
2. **动画与肢体算法分离**：
   - 基础姿态/待机/表情动画由 Blockbench + GeckoLib 动画驱动；
   - 头部注视（LookAt）与上肢抓取/避障（2-Bone IK）在代码中动态覆盖 GeckoLib 骨骼旋转与位移。
3. **超大实体渲染与视锥剔除**：
   - 任何巨大娘实体必须覆写 `getBoundingBoxForCulling()` 并配置足够大的 `clientTrackingRange`，防止玩家转头时实体消失。
4. **超大体型寻路**：
   - 避免直接依赖原版高分辨率逐格寻路，优先采用宏观粗网格寻路 + 微观越障/可配置地形破坏。
5. **客户端/服务端安全**：
   - 严禁在服务端逻辑中直接引用 `net.minecraft.client.*` 类；骨骼世界坐标、碰撞箱位置与抓取状态需保证服务端权威或明确同步机制。

## 3. 目录与资产规范

- **Java 代码**：`src/main/java/work/wstudio/gtsandbox/`
- **美术资产（由 Blockbench 导出，AI 勿随意覆盖贴图与模型文件）**：
  - 模型：`src/main/resources/assets/gtsandbox/geo/`（`.geo.json`）
  - 动画：`src/main/resources/assets/gtsandbox/animations/`（`.animation.json`）
  - 贴图：`src/main/resources/assets/gtsandbox/textures/`（`.png`）
- **核心骨骼命名约定**：`root`、`pelvis`、`torso`、`head`、`left/right_arm_upper`、`left/right_arm_lower`、`left/right_grab_anchor`、`left/right_leg_upper`、`left/right_leg_lower`。

### UI 字体、键帽与图标绘制规范

为保证控制面板、HUD 提示与未来新增界面视觉统一、在任意 GUI Scale 下像素锐利，自绘图标与字体接入须遵循以下约定：

1. **字体隔离与文件位置**
   - 统一使用独立命名空间 `gtsandbox:silver`（`src/main/resources/assets/gtsandbox/font/silver.json`），**严禁覆盖**原版 `default` 字体。
   - 字体与图集目录：
     - `assets/gtsandbox/font/silver.ttf`（Poppy Works Silver 字体，CC BY 4.0，须在 `META-INF/mods.toml` 的 `credits` 保留署名；`size: 21.0`、`oversample: 1.0`、`shift: [0.0, 0.0]` 按 1:100 原生像素度量校准）。
     - `assets/gtsandbox/textures/font/keycaps.png`（自绘键盘键帽图集，对应 `SilverKeyIcons`）。
     - `assets/gtsandbox/textures/font/ui_icons.png`（自绘 UI 功能图标图集，对应 `UiIcons`）。

2. **码位分配（严禁冲突）**
   - **鼠标按键与滚轮箭头**：复用 `silver.ttf` 原生码位（`U+2474` 中性鼠标、`U+2475` 左键、`U+2476` 右键、`U+2195` `↕`）。
   - **键盘键帽（`keycaps.png`）**：占用私用区 `U+E100..U+E1FF`（已用 `U+E100..U+E10A` 特殊键/方向键、`U+E110..U+E11C` `A-M`、`U+E120..U+E12C` `N-Z`、`U+E130..U+E139` `0-9`）。
   - **UI 功能图标（`ui_icons.png`）**：占用私用区 `U+E200..U+E2FF`（已用 `U+E200..U+E209` 行首分类、`U+E210..U+E21B` 列表与操作、`U+E220..U+E221` 扩展徽章）。
   - 后续新增独立图集时从 `U+E300` 起按整段顺延，空位统一使用 `\u0000` 占位。

3. **像素风格与绘制标准**
   - **纯白透明底**：所有 `bitmap` 图标一律绘制为 **纯白（`#FFFFFF`）+ 透明背景（RGBA）**，禁止使用半透明抗锯齿边缘或在贴图内写死颜色；运行时统一通过 `ChatFormatting` / RGB 动态染色：
     - 选中/开启/安全：`GREEN`（如跟随、放下、摔伤关闭、内置模型）
     - 外置/移动/刷新：`AQUA`（如刷新、走到准星、攀爬、传到前方、外置模型）
     - 警告/强化/热重载：`GOLD` / `YELLOW`（如奔袭、抛出、重载、`R` 键帽提示）
     - 温柔/特殊互动：`LIGHT_PURPLE`（如放肩、传到身边）
     - 危险/删除/伤害：`RED` / `DARK_RED`（如删除、二次确认、摔伤开启）
     - 禁用/静音/次要：`GRAY`
   - **基线对齐**：所有 `bitmap` 图集统一 `height: 8`、`ascent: 7`，与原版默认中文字体基线严格对齐。
   - **自绘键盘键帽（`keycaps.png`）**：单元格 `24×8px`，有效内容必须**左对齐贴 `x=0`**（便于 MC 自动裁剪字宽）；统一采用 Silver 立体托盘造型——底部 **2px 实心底座**、左右 **1px 侧边托槽**（顶部 2 行敞口）；内部文字使用统一 **5px 高大写像素字**（常规宽 3px，`I` 在多字母词内缩为 1px，`N` 宽 4px，`M`/`W` 宽 5px），字符间隔 1px，左右各留 1px 内边距。
   - **自绘 UI 功能图标（`ui_icons.png`）**：统一 **`8×8px` 网格**，采用清晰 1px 轮廓或高辨识剪影；新增图标应先输出放大预览图检查与已有图标是否撞形或糊成一团。
   - **图集维护**：修改或新增图集后同步更新 `silver.json` 的 `chars` 与对应 Java 常量类（`SilverKeyIcons` / `UiIcons`），及时清理废弃的散装单图标 PNG。

4. **代码接入规范**
   - 仅限客户端（`work.wstudio.gtsandbox.client.gui`）调用 `SilverKeyIcons` 与 `UiIcons`。
   - 混排文本使用 `Component.empty().append(...)` 拼接，并在图标后通过 `SilverKeyIcons.text(...)` 显式切回 `Minecraft.DEFAULT_FONT`，避免后续文字错误沿用图标字体。
   - 涉及玩家操作按键的 HUD 提示优先使用 `SilverKeyIcons.keyCapForMapping(KeyMapping)` 动态读取真实键位绑定，未收录按键平滑回退为 `[按键名]`。
   - 按钮内「图标 + 文字」优先使用 `UiIcons.buttonLabel(...)`（自带宽度阈值保护），保证窄窗口或高 GUI Scale 下自动隐藏前缀图标、保留可读文字，避免重叠与裁切。

## 4. 代码风格规范

结合项目协作者的编写习惯与 Java 17 / Forge 工程要求，统一遵循以下规范：

### 结构与模块化

- **按职责拆小类/小文件**：避免无意义的纯静态空壳包装类；单个方法保持聚焦，过长流程按“参数校验 → 核心计算 → 应用/同步”拆分为私有辅助方法。
- **配置与参数外置**：禁止在源码中硬编码本地路径、密钥、临时测试地址；可调参数统一放入 `Config.java`（`ForgeConfigSpec`）或显式命名的 `static final` 常量。
- **杜绝死代码**：清理未使用的导入、变量、不可达分支和废弃调试代码。

### 命名约定（严格遵循 Java / Mojmap）

- **类 / 接口 / Record / Enum**：`PascalCase`。
- **方法 / 局部变量 / 字段**：`camelCase`（**严禁**混入 Python 的 `snake_case`，如 `translate_image`、`column_index`）。
- **常量（`static final`）**：`UPPER_SNAKE_CASE`。
- **包名**：全小写英文单词，不使用下划线。
- **语义清晰**：避免过于随意的单字母或易混淆缩写（仅极短循环允许 `i`/`j`）；如优先使用 `entity`、`giantess`、`distSq`、`target`，不要遮蔽常见核心概念名。

### 注释与文档

- **中文优先**：注释、Javadoc、日志与面向玩家的提示文案统一使用中文；专有名词与框架术语（`OBB`、`SAT`、`IK`、`LookAt`、`GeckoLib` 等）保留英文。
- **Javadoc**：类与关键公共方法使用简洁中文 Javadoc，说明职责与边界条件。
- **行尾短注释**：鼓励在关键变量、常量或魔数旁写简短中文说明意图（可适度对齐，但不要复述显而易见的代码）。
- **步骤与结构注释**：多阶段流程使用 `// 1. ...`、`// 2. ...` 或分区注释梳理；涉及复杂坐标变换/数据结构时补充简短示意。

### 格式与排版

- **基础格式**：4 空格缩进、UTF-8 编码、文件末尾保留一个换行。
- **花括号**：`if`、`else`、`for`、`while` 即使只有一行也**必须加 `{}`**。
- **导入顺序**：按“第三方与 MC/Forge 依赖 → 本项目 `work.wstudio.gtsandbox.*` → `java.*` / `javax.*`”分组（分组间空 1 行），禁止保留未使用导入。
- **行宽与换行**：建议单行不超过 120 字符；链式调用、多参数方法与长 lambda 适当换行对齐，保持易读。
- **现代 Java 17 特性**：鼓励使用 `record`、增强型 `switch`（`->`）、模式匹配 `instanceof`。

### 控制流、异常与日志

- **扁平卫语句（Guard Clauses）**：空值、端侧、权限、状态不符时尽早 `return`，避免深层嵌套。
- **统一日志**：使用 `LogUtils.getLogger()`（SLF4J `Logger`），禁止使用 `System.out.println` 和 `e.printStackTrace()`；关键日志带上简洁模块前缀（如 `[GTSandbox]`、`[OBB]`、`[Horizon]`）。
- **异常处理**：禁止无说明的空 `catch` 块；若确实需要忽略，必须在 `catch` 内用中文注释说明原因。

## 5. 开发与 Git 提交规范

### 开发约定

- 阶段进度与待办事项见根目录 `TODO.md`；完成某项里程碑后同步勾选。
- 修改 `build.gradle` 或新增前置依赖前，先同步更新 `gradle.properties` 与 `src/main/resources/META-INF/mods.toml`。
- 不要提交 `run/`、`.gradle/`、`build/`、`.idea/` 等本地生成目录。
- 默认不要主动执行 Gradle 构建/编译命令（如 `gradlew build` / `gradlew compileJava`），除非用户明确要求。

### Git 提交规范（Conventional Commits / 约定式提交）

- **格式**：`type(scope): 中文简述`（冒号后保留一个空格；`scope` 可选，涉及明确模块时建议填写）。
- **语言**：`type` 与 `scope` 使用小写英文，简述和正文统一使用**中文**，直接说明改动内容，末尾不加句号。
- **常用 `type`**：
  - `feat`：新增功能
  - `fix`：修复 Bug
  - `refactor`：重构代码（不改变对外行为）
  - `perf`：性能优化
  - `art`：模型、贴图、动画等美术资产更新
  - `docs`：文档修改（如 `README.md`、`AGENTS.md`、`TODO.md`）
  - `build`：构建脚本、Gradle、依赖变更
  - `ci`：CI/CD 工作流配置
  - `chore`：杂项维护（如 `.gitignore`、文件权限、工具配置）
  - `test`：测试相关
- **常用 `scope` 参考**（按实际模块使用小写英文）：
  - `gait`、`locomotion`、`obb`、`grab`、`ik`、`client`、`network`、`config`、`render`、`model`、`ai`、`cmd`、`deps`
- **示例**：
  - `feat(locomotion): 新增双模式奔跑状态机`
  - `fix(obb): 修复靠近巨大娘 OBB 时的缓降副作用`
  - `refactor(gait): 改为相位锁定的贴地剪刀步态`
  - `art: 更新默认模型贴图与眨眼动画`
  - `docs: 补充 Git 提交规范`
- **避免**：
  - `update` / `fix bug` / `改了下代码`（缺少类型或说明不清）
  - `Fix(OBB):修复碰撞。`（大小写不规范、冒号后缺空格、末尾有多余句号）
- **破坏性变更**：在 `type` 或 `(scope)` 后加 `!`（如 `feat(network)!: 调整骨骼同步包结构`），并在正文说明影响与迁移方式。

*(后续随着系统细化，持续补充包划分、网络包协议、自定义配置项和调试指令说明。)*
