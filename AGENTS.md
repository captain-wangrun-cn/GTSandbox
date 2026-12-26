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
- **核心骨骼命名约定**：`root`、`pelvis`、`torso`、`head`、`left/right_arm_upper`、`left/right_arm_lower`、`left/right_hand`、`left/right_grab_anchor`、`left/right_leg_upper`、`left/right_leg_lower`、`left/right_foot`。

## 4. 开发与提交约定

- 阶段进度与待办事项见根目录 `TODO.md`；完成某项里程碑后同步勾选。
- 提交信息建议遵循简洁前缀：`feat:`、`fix:`、`build:`、`docs:`、`refactor:`、`art:`。
- 修改 `build.gradle` 或新增前置依赖前，先同步更新 `gradle.properties` 与 `src/main/resources/META-INF/mods.toml`。
- 不要提交 `run/`、`.gradle/`、`build/`、`.idea/` 等本地生成目录。

*(后续随着系统细化，持续补充包划分、网络包协议、自定义配置项和调试指令说明。)*
