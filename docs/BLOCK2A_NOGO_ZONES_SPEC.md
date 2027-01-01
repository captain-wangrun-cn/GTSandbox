# Block 2-A 工程规格书：禁入区系统（No-Go Zones）+ 双视角 3D 选区编辑器

* **适用仓库**：`GTSandbox`（Minecraft `1.20.1` / Forge `47.4.32` / Java `17` / Official Mojang Mappings / GeckoLib `4.8.4`）
* **根包名**：`work.wstudio.gtsandbox`
* **文档定位**：可直接交给执行代理落地的最小侵入技术规格（Chinese-first，与仓库文档及 `BLOCK1_ACTION_POSE_SPEC.md` 风格一致）
* **本期目标**：
  * 让玩家能为基地、村庄或指定建筑划定空间禁入区（支持硬禁入绕行、软禁入高代价避让与擦边防破坏兜底）；
  * 在巨娘 `20 ~ 1000` 格尺度下，提供高效的\*\*俯视快捷平面（X-Z）+ 自由 3D 建模视角（Orbit/Pan/Zoom）\*\*双视角选区编辑器，取代低效的步行拉框；
  * 将客户端自由 3D 选区相机抽象为独立组件 `FreeZoneCameraController`，直接复用于后续 **B2-B（结构“细看”扫描与建造定位）**。
* **本期范围**：
  * **包含**：禁入区 `SavedData` 按维度持久化、统一判定服务（含“只出不进”防卡死策略）、寻路/落脚/破坏三处挂点、客户端同步缓存与线框渲染、区划道具、双视角 3D 选区编辑器与联机权限控制。
  * **不包含**：B2-B 结构扫描/建造逻辑、Valkyrien Skies 2 / Create 联动、剧情/成就。
* **前置工程红线（源自 `AGENTS.md`）**：
  1. **双端隔离**：服务端与通用数据/服务类严禁引用 `net.minecraft.client.*`。
  2. **代码规范**：中文优先 Javadoc、注释、日志与玩家提示；使用 `LogUtils.getLogger()`（禁止 `System.out.println` / 空 `catch`）；`if` / `else` / `for` / `while` 强制加 `{}`；现代 Java 17 特性（`record`、增强型 `switch`、模式匹配 `instanceof`）。
  3. **资产保护**：不修改 `assets/gtsandbox/{geo,animations,textures}/` 现有模型与贴图；复用 `gtsandbox:silver` 独立图标字体。
  4. **构建与提交规范**：默认**不要主动执行** Gradle 构建或编译命令（除非用户明确要求）；提交信息使用 `type(scope): 中文简述`。

---

## 一、数据结构与持久化

### 1.1 按维度持久化（`world/GiantessNoGoZoneSavedData.java`）

对齐 `world/GiantessRegistrySavedData.java`（251 行）的既有 `SavedData` 模式：

* **作用域**：按维度存储，通过 `ServerLevel.getDataStorage().computeIfAbsent(GiantessNoGoZoneSavedData::load, GiantessNoGoZoneSavedData::new, DATA_NAME)` 获取。
* **常量**：`DATA_NAME = "gtsandbox_nogo_zones"`、`TAG_ZONES = "Zones"`。
* **NBT 结构**：`ListTag` 存放每条 `CompoundTag`，沿用 `toNbt()` / `fromNbt()`、`load(CompoundTag)`、`save(CompoundTag)` 及 `setDirty()` 约定。

### 1.2 禁入区字段定义（`record NoGoZone`）

| 字段 | 类型 | 默认值 / 说明 |
| :--- | :--- | :--- |
| `id` | `UUID` | 禁入区唯一标识 |
| `name` | `String` | 玩家可读名称（如 `"主基地"`） |
| `bounds` | `AABB` | 规范化包围盒（`minX/minY/minZ/maxX/maxY/maxZ`，写入前自动排序保证 `min <= max`） |
| `enabled` | `boolean` | `true`；关闭后不参与寻路、落脚与破坏保护 |
| `mode` | `ZoneMode` | `HARD`（硬禁入不可穿越） / `SOFT`（高代价偏好绕行，无路时可借道） |
| `protectDestruction` | `boolean` | `true`；开启时即使手臂/腿部擦边扫过区内也保护方块不被破坏 |
| `targetGiantessUuid` | `@Nullable UUID` | `null` 表示对该维度**全局生效**；填值则**仅对指定巨娘生效** |
| `ownerUuid` | `@Nullable UUID` | 创建者玩家 UUID，用于联机权限校验与单人数量统计 |

### 1.3 统一判定服务（`world/GiantessNoGoZoneService.java`）

将所有几何查询与策略收口到独立服务类，避免在寻路、落脚与破坏引擎中重复编写 AABB 遍历逻辑：

* `isHardBlocked(ServerLevel/Level, @Nullable UUID giantessUuid, double x, double y, double z, double inflateXZ)`
* `computeSoftPenalty(Level, @Nullable UUID giantessUuid, double x, double y, double z, double inflateXZ)`
* `isFootstepBlocked(GiantessDummyEntity, Vec3 footPos, double footRadius)`
* `isDestructionProtected(ServerLevel, BlockPos pos)`（仅匹配 `enabled && protectDestruction` 的区域）
* `isEscapeAllowed(AABB zone, Vec3 fromPos, Vec3 toPos)`（实现“**只出不进**”边界距离单调性判断）
* **同步机制**：服务端增删改/启停任一禁区时，通过 `NoGoZonePackets` 推送增量或全量快照至该维度客户端 `ClientNoGoZoneStore`。

---

## 二、四大既有管线精准挂载点

> 所有行号均基于当前代码快照实测核对。

### 2.1 宏观寻路绕行（`entity/GiantessMacroLocomotion.java`，1,699 行）

* **目标方法**：`private void planMacroAStarPath(Level level, Vec3 startPos, Vec3 goalPos, float scale, double maxClimb)`（行 521），`PriorityQueue<Node> open`（行 591）。
* **切入位置**：neighbor 评估循环（行 630–690）：
  1. 在 chunk 加载检查 `!ColossalTerrainSampler.isChunkLoadedAt(level, wx, wz)`（行 633）之后，计算当前粗网格点 `(wx, info.groundY, wz)` 按巨娘身宽外扩（`inflateXZ`）后的禁入区状态：
     * **`HARD` 区**：直接跳过 neighbor（`continue`）；但若起点已在区内，走第 2.4 节“只出不进”规则放行远离中心/缩短逃离距离的 neighbor。
     * **`SOFT` 区**：在 `terrainPenalty`（行 668–688，现有低矮建筑 `+2.6D`、陡坡攀岩 `+5.5D+`）基础上叠加高额绕行代价（例如 `+18.0D ~ +32.0D`，有绕路时优先绕开，完全封死时允许借道）。
  2. 同步保留 `double nextG = cur.gCost + stepDist + terrainPenalty;`（行 690）原有结构。

### 2.2 落脚点拦截（`entity/FootstepSafetyAvoidance.java`，897 行）

* **目标方法**：`evaluateAndAdjustFoothold(...)`（行 345）与 `checkMidStepEmergency(...)`（行 472）。
* **覆盖范围**：`entity/BipedalGaitController.java`（1,594 行）中所有候选落脚点均统一经过 `private Vec3 applyFootholdAvoidance(...)`（行 1457），调用点位于行 **345、559、614、618、623、627**。
* **行为规则**：
  * `HARD` 禁区：将与 `FootprintBasis` 重叠的落脚候选视为不可踏入（高惩罚/强制外移），在区内时仅允许向外退出。
  * `SOFT` 禁区：叠加惩罚分值，促使落脚点优先选在禁区外侧的合法地面。
  * 无需改动 `BipedalGaitController.java` 各处调用逻辑。

### 2.3 破坏兜底（`world/GiantessDestructionEngine.java`，3,337 行）

* **目标方法**：`private static boolean isProtectedWithContext(ServerLevel level, BlockPos pos, BlockState state)`（行 2912）。
* **行为规则**：
  * 在现有方块实体、`GiantessStompFeedback.isProtectedBuildingBlock(state)`、持久树叶、人工原木检查之后，增加 `if (GiantessNoGoZoneService.isDestructionProtected(level, pos)) { return true; }`。
  * 仍沿用调用点既有的 `opProtect = !op.forceOverride() && globalProtect;`（行 1842）语义：常规踩踏与全身 OBB 扫掠擦边自动受保护；仅显式带 `forceOverride` 的创造强拆指令可绕过。

### 2.4 核心边界情况：区内部署防卡死（“只出不进”）

当玩家在巨娘**已经站立的区域内部**新建或启用禁入区时：

* **严禁**瞬间传送巨娘或将其彻底锁死在原地；
* **统一采用“只出不进”策略**：
  * 计算 `fromPos` 与 `toPos` 到禁区最近边界面的外向距离（或到禁区中心的距离）；
  * 当 `fromPos` 位于禁区内时：
    * 若 `toPos` 正在朝边界外移动（`distToExit(toPos) < distToExit(fromPos)` 或已移出禁区），**正常放行**；
    * 若 `toPos` 继续向禁区内部深入，则**拦截或施加高惩罚**；
  * 一旦巨娘完全走出禁区，立即恢复标准的外部禁止进入行为。

---

## 三、双视角 3D 选区编辑器

### 3.1 设计原则

在 `20 ~ 1000` 格的巨娘尺度下，纯粹“步行选两点”极其低效。因此本期引入**纯客户端双视角 3D 选区编辑器**：

* **零玩家位移**：通过独立渲染相机控制器 `client/camera/FreeZoneCameraController.java` 接管客户端视角渲染，**绝不修改玩家在服务端的真实位置与碰撞状态**（杜绝反作弊踢出、高空坠落及穿墙风险）。
* **可复用架构**：`FreeZoneCameraController` 保持与“禁入区”业务解耦，仅输出相机位姿、屏幕射线与拖拽平面交互，供后续 **B2-B（结构“细看”扫描与建造定位）** 直接复用。

### 3.2 两种核心操作模式

1. **模式 A：俯视快捷平面（Top-Down `X-Z`）**
   * Minecraft 中 **`Y` 轴为垂直高度轴**，俯视视角沿 `-Y` 向下观察，圈选的是 **`X-Z` 水平矩形面积**。
   * **左键拖拽 1 秒拉出矩形**：自动生成默认通高高度带（例如以地表参考高度自动上下包络 `minY / maxY`，或使用面板中记住的默认高度带），适合快速圈出整个村庄或基地。
2. **模式 B：自由 3D 建模视角（Orbit / Pan / Zoom）**
   * 类 Blender / Blockbench 操控：旋转（Orbit）、平移（Pan）、滚轮缩放（Zoom），相机无物理碰撞阻挡。
   * **6 面手柄拖拽裁剪 / 拉伸**：高亮当前选区的 6 个面，拖拽任意一面即可单独调整 `minX / maxX / minY / maxY / minZ / maxZ`（如快速拉低顶面 `maxY` 或收缩东侧 `maxX`）。
   * **精确数值面板**：侧边栏直接输入 `min/max` 整数坐标、名称、`HARD/SOFT` 模式、`protectDestruction` 开关与全局/指定巨娘目标。

### 3.3 未加载区块兜底与联机防透视护栏

* **未加载区块兜底**：当视角或拉框延伸到客户端视距之外的未加载区块时，渲染半透明水平坐标网格兜底，并允许继续通过手柄与数值输入框完成选区。
* **生存防透视护栏**：
  * **创造模式**：不限制自由相机移动半径。
  * **生存模式**：在服务端/通用 `Config.java` 新增可配置项 `survivalCameraMaxRadius`（默认例如 `128.0D` 格，或按已认领巨娘体型等比适度放宽），防止利用自由相机卡地下透视找矿或侦察远端敌情。
* **备用点选方式**：保留轻量角点 `A → B` 射线点选作为快速辅助入口（交互模式参考 `client/GiantessPointSelectController.java` 的 `onInteractionKey` + `onRenderLevel` + `onRenderHudOverlay` + `KeyHintHudCard` 模式，但不侵入该 895 行类）。

---

## 四、代码模块拆分与改动边界清单

### 4.1 新建文件清单

| 文件路径 | 职责与端侧 |
| :--- | :--- |
| `world/GiantessNoGoZoneSavedData.java` | 按维度持久化禁入区（`DATA_NAME = "gtsandbox_nogo_zones"`），含 `NoGoZone` record 与 `ZoneMode` 枚举 |
| `world/GiantessNoGoZoneService.java` | 双端安全查询与“只出不进”几何判定服务，统一供寻路、落脚、破坏与单测调用 |
| `network/NoGoZonePackets.java` | 独立注册 C2S/S2C 包：全量同步、新增/编辑/启停/删除、服务端权限校验与数量上限检查 |
| `item/ZoneWandItem.java` | 区划选区道具（预留模式枚举，供后续 B2-B 复用为结构扫描/定位道具） |
| `client/zone/ClientNoGoZoneStore.java` | 客户端当前维度禁入区缓存（仅 `Dist.CLIENT`） |
| `client/camera/FreeZoneCameraController.java` | 纯客户端可复用自由 3D / 俯视正交感相机控制器（含生存半径限制与屏幕射线） |
| `client/renderer/GiantessNoGoZoneRenderer.java` | 沿用 `@Mod.EventBusSubscriber` + `RenderLevelStageEvent` 渲染禁区半透明体框、6 面手柄与未加载兜底网格 |
| `client/gui/GiantessZoneEditorScreen.java` | 双视角选区编辑器 UI（复用深色扁平终端控件与 `gtsandbox:silver` 字体） |

### 4.2 既有文件最小改动清单

| 既有文件 | 允许改动范围 | 禁止顺手改动 |
| :--- | :--- | :--- |
| `entity/GiantessMacroLocomotion.java` | 仅在 `planMacroAStarPath()`（行 633 后及行 668 `terrainPenalty`）接入 `GiantessNoGoZoneService` | 不重写 A\* 主循环、山体防穿或攀爬边计算 |
| `entity/FootstepSafetyAvoidance.java` | 仅在 `evaluateAndAdjustFoothold()`（行 345）与 `checkMidStepEmergency()`（行 472）接入禁区惩罚/拦截 | 不改动既有实体避让评分权重 |
| `world/GiantessDestructionEngine.java` | 仅在 `isProtectedWithContext()`（行 2912）追加禁区保护判断 | 不改动分帧预算队列与碎块飞溅逻辑 |
| `Gtsandbox.java` / `Config.java` | 注册 `ZoneWandItem`、`NoGoZonePackets` 及 `maxZonesPerPlayer`、`survivalCameraMaxRadius` 配置项 | 不顺手清理无关模板代码（如 `EXAMPLE_*`） |

### 4.3 联机权限与配额

* `Config.java` 预留配置项：
  * `maxZonesPerPlayer`（每名普通生存玩家可创建的禁区上限，防止无限刷区拖慢寻路与渲染）
  * `survivalCameraMaxRadius`（生存模式自由相机相对玩家实体的最大半径）
* **服务端权威鉴权（`NoGoZonePackets`）**：
  * 普通生存玩家仅可修改/删除自己创建的禁区（`ownerUuid` 匹配），且创建专属禁区时必须为自己已认领的巨娘。
  * **OP（`player.hasPermissions(2)`）或创造模式**可管理全局禁区及他人创建的禁区。

---

## 五、分步实施顺序与验收标准

### 5.1 推荐提交顺序（4 个小步骤）

1. **Step 1 — 数据层与几何服务**：新建 `GiantessNoGoZoneSavedData.java` 与 `GiantessNoGoZoneService.java`（含 `HARD`/`SOFT` 查询、AABBs 归一化与“只出不进”判定逻辑）。
2. **Step 2 — 三处管线挂载**：最小改动接入 `GiantessMacroLocomotion.java`、`FootstepSafetyAvoidance.java`、`GiantessDestructionEngine.java`。
3. **Step 3 — 联机同步与渲染**：新建 `NoGoZonePackets.java`、`ClientNoGoZoneStore.java`、`GiantessNoGoZoneRenderer.java` 及 `Config.java` 配额项。
4. **Step 4 — 双视角 3D 选区编辑器与道具**：新建 `ZoneWandItem.java`、`FreeZoneCameraController.java`、`GiantessZoneEditorScreen.java`，接通俯视快捷拉框、6 面拖拽裁剪、精确坐标输入与 `A→B` 备用点选。

### 5.2 实机验收硬指标（5 条）

1. **硬禁区绕行**：在巨娘前往目标的直线路径上放置 `HARD` 禁入区，宏观寻路会自动绕开且落脚点不踩入区内。
2. **软禁区偏好绕行**：放置 `SOFT` 禁入区时，有绕行路径则优先绕开；若唯一通道被 `SOFT` 区完全堵死，则允许借道通过。
3. **擦边防破坏**：开启重踏/全身破坏时，让巨娘在启用 `protectDestruction = true` 的禁入区边缘走动或摆臂擦边，区内方块完好无损。
4. **区内部署不卡死（“只出不进”）**：当巨娘已经站在某区域内部时新建/启用 `HARD` 禁入区，她不会被瞬移或锁死，能正常向区外走出；走出后再次下令穿过该区会被绕开。
5. **双视角 3D 选区与安全校验**：俯视模式（`X-Z`）左键拖拽可快速圈出大范围通高区域，切换自由 3D 视角可拖拽 6 面手柄裁剪 `minY/maxY`；操作全过程玩家服务端真实坐标不变、无反作弊误判或高空坠落；生存模式下自由相机移动受 `survivalCameraMaxRadius` 限制，未加载区块显示兜底坐标网格。

### 5.3 给执行代理的注意事项

* 每次改动仅限对应步骤文件范围，禁止修改 `GiantessGotoMarkerRenderer.java`、`GiantessStompPreviewRenderer.java` 或 `GiantessPointSelectController.java`。
* `FreeZoneCameraController` 务必保持与禁入区业务解耦，避免把 B2-A 专属逻辑写死在相机类中，方便后续 B2-B 直接复用。
* 默认不要运行 `gradlew build` / `compileJava`，完成后按 `AGENTS.md` 汇报改动文件与待实机验证项，等待用户明确指示。