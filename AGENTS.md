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
