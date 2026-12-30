# AGENTS.md — GTSandbox 协作规范

指导协作者与 AI 编程助手在 `GTSandbox` 仓库中保持一致的技术路线、代码风格与资产约定。

## 1. 项目概况

- **版本与环境**：Minecraft `1.20.1` / Forge `47.4.32`（`[47,)`） / Java `17`
- **映射表**：Official Mojang Mappings（`official`）— 严禁混用 MCP/Yarn 名称
- **核心前置**：GeckoLib 4（`4.8.4`）
- **Mod ID / 包名**：`gtsandbox` / `work.wstudio.gtsandbox`（主类 `Gtsandbox.java`，配置 `Config.java`）

## 2. 核心架构红线

1. **固体躯体碰撞**：严禁每帧 `setBlock` 放真方块模拟身体。碰撞、受击射线与站立随动统一走 `physics/` 下的 3D 旋转 OBB 体系（`GiantessObbRig` / `GiantessObbCollisionManager`）。
2. **动画与算法分离**：基础待机与表情由 Blockbench + GeckoLib 动画驱动；头部注视（LookAt）、步态/攀岩与上下肢 2-Bone IK 在代码中动态覆写骨骼。
3. **超大实体渲染与追踪**：巨大娘实体必须覆写 `getBoundingBoxForCulling()` 并保持足够大的 `clientTrackingRange`，防止转头剔除或远距消失。
4. **超大体型寻路**：避免依赖原版逐格寻路，使用宏观粗网格寻路 + 越障/攀爬逻辑。
5. **双端隔离**：服务端严禁直接引用 `net.minecraft.client.*`；核心状态与碰撞需保持服务端权威或双端一致同步。

## 3. 资产与 UI 字体规范

- **美术资产**：`src/main/resources/assets/gtsandbox/` 下的 `geo/`、`animations/`、`textures/` 由 Blockbench 导出，**勿随意覆盖**。
- **核心骨骼命名**：`root`、`pelvis`、`torso`、`head`、`left/right_arm_upper`、`left/right_arm_lower`、`left/right_grab_anchor`、`left/right_leg_upper`、`left/right_leg_lower`。
- **自定义图标字体（`gtsandbox:silver`）**：
  - 使用独立字体 `assets/gtsandbox/font/silver.json`，**严禁覆盖**原版 `default` 字体，保留 `META-INF/mods.toml` 中 Silver 字体的 CC BY 4.0 署名。
  - **码位分配（严禁冲突）**：鼠标按键复用 `silver.ttf` 原生码位（`U+2474..U+2476`、`U+2195`）；键盘键帽 `keycaps.png` 占 `U+E100..U+E1FF`；UI 图标 `ui_icons.png` 占 `U+E200..U+E2FF`；新图集从 `U+E300` 顺延，空位用 `\u0000`。
  - **绘制标准**：所有 `bitmap` 图标必须是纯白（`#FFFFFF`）+ 透明底、无半透明抗锯齿（运行时动态染色），统一 `height: 8`、`ascent: 7`。`keycaps.png` 单元格 `24×8px` 内容左对齐贴 `x=0`；`ui_icons.png` 为 `8×8px` 网格。增改图集后同步更新 `silver.json` 与 `SilverKeyIcons` / `UiIcons`。
  - **代码接入**：仅客户端（`client.gui`）调用 `SilverKeyIcons` / `UiIcons`；混排图标后用 `SilverKeyIcons.text(...)` 切回 `Minecraft.DEFAULT_FONT`；按键提示优先用 `keyCapForMapping`，按钮图标优先用 `UiIcons.buttonLabel(...)`。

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

- **构建约定**：默认**不要主动执行** Gradle 构建或编译命令（`gradlew build` / `compileJava`），除非用户明确要求。
- **依赖与目录**：修改 `build.gradle` 或新增依赖时，同步更新 `gradle.properties` 与 `src/main/resources/META-INF/mods.toml`；禁止提交 `run/`、`.gradle/`、`build/`、`.idea/`；完成里程碑时同步更新 `TODO.md`。
- **Git 提交格式**：采用 `type(scope): 中文简述`（`type`/`scope` 小写英文，`scope` 可省略；冒号后一空格，简述末尾无句号；破坏性变更在冒号前加 `!`）。
  - **多行提交说明**：允许连续多行，**按“一个独立类型 / 功能 / 解决的问题占一行”编写，每行均采用 `type(scope): 中文简述` 格式**；单一改动保持单行，不强行拆分。
  - 常用 `type`：`feat` / `fix` / `refactor` / `perf` / `art` / `docs` / `build` / `ci` / `chore` / `test`。
  - 单行示例：`feat(locomotion): 新增双模式奔跑状态机`、`fix(obb): 修复靠近巨大娘 OBB 时的缓降副作用`。
  - 多行示例：
    ```text
    feat(model): 内置艾琳双模型与角色模型库预览菜单
    fix(obb): 新增子骨曲面预聚类修复侧胸与马丁靴碰撞缺失
    docs(agents): 同步多行提交规范
    ```
