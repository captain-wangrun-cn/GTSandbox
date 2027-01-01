# 扩展包 A 工程规格书：本体骨骼锚点 API + VS2 / 机械动力（Create）适配

* **适用仓库**：`GTSandbox`（Minecraft `1.20.1` / Forge `47.4.32` / Java `17` / Official Mojang Mappings / GeckoLib `4.8.4`）
* **根包名**：
  * 本体接口：`work.wstudio.gtsandbox.api.anchor.*`（双端安全）
  * 独立附属 Mod（建议）：`gtsandbox_vs2`（`modId = "gtsandbox_vs2"`）
* **文档定位**：可直接交给执行代理落地的最小侵入技术规格（Chinese-first，对齐 `docs/ADDON_API.md` 与 `BLOCK1_ACTION_POSE_SPEC.md`）
* **前置工程红线（源自 `AGENTS.md` 与 `docs/ADDON_API.md`）**：
  1. **本体零外部模组依赖**：`GTSandbox` 本体 `build.gradle` 与 `mods.toml` **严禁**引入 Valkyrien Skies 2 (VS2) 或 Create 依赖。
  2. **双端隔离**：`work.wstudio.gtsandbox.api.*` 严禁引用 `net.minecraft.client.*`。
  3. **扩展包权威规则**：附属 Mod 声明 `GtsandboxAddonMeta`（`CURRENT_API_VERSION = 1`），通过 `MinecraftForge.EVENT_BUS` 注册，遵循 `AddonSyncManager` 的服务器权威校验。
  4. **代码与构建规范**：中文优先 Javadoc/注释、`LogUtils.getLogger()`、条件语句强制 `{}`、不主动执行 Gradle 构建，提交格式 `type(scope): 中文简述`。

---

## 一、核心边界与解耦原则

* **本体职责（极简、通用、零依赖）**：
  * 仅在 `work.wstudio.gtsandbox.api.anchor.*` 暴露只读骨骼世界位姿快照、锚点查询注册表与缩放校验拦截事件。
  * 本体既不知道“船体”也不知道“齿轮/传送带”；除 VS2/Create 外，后续任意挂件、粒子发射器、CC:Tweaked 外设都可复用同一套锚点 API。
* **附属 Mod `gtsandbox_vs2` 职责**：
  * 依赖 `gtsandbox`（`AFTER`）+ 可选/强制 `valkyrienskies`（以及可选联动 `create`）；
  * 负责将玩家搭建的 1:1 真实方块结构物理化为 VS2 Ship，并在每 tick 读取巨娘骨骼锚点驱动船体单向跟随；
  * 负责记录与持久化位点绑定关系、处理 `LOCK_SCALE` 缩放拦截与解绑 UI。

---

## 二、本体骨骼锚点接口定义（`work.wstudio.gtsandbox.api.anchor.*`）

### 2.1 `BoneAnchorSnapshot`（双端安全 `record`）

每 tick 从 `GiantessObbRig` 同步后的骨骼变换输出：

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `giantessUuid` | `UUID` | 目标巨娘实体唯一标识 |
| `slot` | `GiantessBoneSlot` | 复用既有枚举（含 14 核心骨 + `LEFT_FOOT`/`RIGHT_FOOT` + B1 新增 `LEFT_HAND`/`RIGHT_HAND`） |
| `worldPos` | `Vec3` | 骨骼锚点世界坐标（`double` 精度，兼容远距坐标） |
| `worldQuat` | `Quaternionf` | 骨骼世界朝向四元数（杜绝欧拉角万向节锁） |
| `linearVelocity` | `Vec3` | 线速度（格/秒，供物理引擎同步惯性/预测） |
| `angularVelocity` | `Vec3` | 角速度（弧度/秒） |
| `scale` | `float` | 当前巨娘体型倍率 |
| `obbHalfExtents` | `Vec3` | 当前骨骼对应 OBB 半尺寸（世界格单位，供 `SURFACE` 外推） |
| `valid` | `boolean` | 该骨骼在当前模型中是否存在且变换有效（缺可选骨时为 `false`） |

### 2.2 核心接口与事件

* **`BoneAnchorProvider`**：按 `(entity, slot)` 提供最新 `BoneAnchorSnapshot`。
* **`BoneAnchorRegistry`**：统一查询入口，供附属 Mod 在服务端 tick 中安全读取（不直接耦合 `GiantessDummyEntity` 内部私有字段）。
* **`ValidateScaleChangeEvent`**（通过 `MinecraftForge.EVENT_BUS` 派发，可取消 `Cancelable`）：
  * 字段：`giantessUuid`、`oldScale`、`requestedScale`、`reasonComponent`（可写入本地化拦截原因）；
  * 当 `gtsandbox_vs2` 判定继续变大会破坏环抱构造或造成严重穿模时，调用 `event.setCanceled(true)` 并返回明确提示文案。

---

## 三、物理实体 1:1 与位点（Mount Point）机制

### 3.1 1:1 真实方块尺度原则

* 物理化后的船体（VS2 Ship）**永远保持 1:1 真实 Minecraft 方块大小**，不随巨娘 `scale` 等比缩放；
* 巨娘变大/变小时，改变的是船体的**挂载点世界坐标**，而非方块自身尺寸（保证 Create 齿轮、传送带、动力臂、玩家站立与交互 100% 真实物理可用）。

### 3.2 绑定元数据与两种位点模式

每条绑定关系记录：`shipId`、`giantessUuid`、`boneSlot`（`GiantessBoneSlot`）、`localOffset`（绑定时局部偏移）、`localQuat`（局部朝向四元数）、`bindScale`（绑定时刻体型倍率）、`mountMode`：

| 模式 | 典型构造 | 缩放跟随行为 |
| :--- | :--- | :--- |
| **`SURFACE`（表面贴附）** | 背屋、肩甲、炮塔、巨剑、手掌工具平台 | 巨娘缩放时，锚点沿当前骨骼 OBB **表面法线外推**（根据 `obbHalfExtents` 动态重算），确保构造始终贴合体表外侧，不被吞入体内。 |
| **`RING_WRAP`（环抱闭合约束）** | 臂环、腰带、项圈、闭合护甲 | 记录绑定时的骨骼截面内径上限（`maxInnerRadius`），受第 4 节 `LOCK_SCALE` 双向保护约束。 |

---

## 四、撑大双向保护（单一默认策略：`LOCK_SCALE`）

> **设计拍板**：本期**明确不做** `POP_OFF`（撑爆/崩裂弹出）双模式，避免玩家精心搭建的工程结构突然炸裂掉落导致强烈挫败感。

* 统一采用 **`LOCK_SCALE`（双向保护拦截）** 作为唯一默认策略：
  * 当任何途径（指令、控制终端、体变药剂）尝试调大 `scale`，且 `gtsandbox_vs2` 在 `ValidateScaleChangeEvent` 中检测到：
    1. 任一 `RING_WRAP` 绑定构造的骨骼截面超过内径阈值 `maxInnerRadius`；或
    2. 任一 `SURFACE` 锚点在目标体型下产生严重穿模；
  * **直接拦截此次变大请求**，保持原体型不变，并向操作者发送统一提示：

    > *“受限于当前佩戴构造，请先解绑该结构后再调整体型。”*
  * 缩小体型始终允许（但 `SURFACE` 构造仍随 OBB 表面法线平滑贴回，不悬空）。

---

## 五、单向运动学锚定与生态联动预留

* **MVP 单向跟随（已拍板）**：
  * 本期只实现 **巨娘骨骼 → VS2 Ship 位姿** 的**单向运动学锚定**（Kinematic Anchor）。
  * **暂不做**船体质量/外力反向拖拽巨娘骨骼的双向刚体耦合，彻底规避物理抖动、鬼畜飞车与甩飞站立玩家的风险。
* **与 B1 / 未来生态的联动预留**：
  * **机械动力（Create）**：如在 `RIGHT_HAND` 锚定 Create 采木机 / 钻头 / 机械手平台，配合 B1 `ActionClip` 的俯身挥手动作实现巨型伐木/采矿；
  * **巨剑挥砍 / 打击帧**：利用 B1 `ActionClip.events` 预留字段在指定 `tick` 触发接触帧回调；
  * **红石 / CC:Tweaked**：未来可通过统一动作与锚点接口编排姿态切换、装卸解绑与船体机构启停。

---

## 六、模块划分、联机权限与验收标准

### 6.1 模块划分

* **本体（`GTSandbox`）最小新增**：
  * `api/anchor/BoneAnchorSnapshot.java`
  * `api/anchor/BoneAnchorProvider.java`
  * `api/anchor/BoneAnchorRegistry.java`
  * `api/anchor/ValidateScaleChangeEvent.java`
  * 在 `GiantessDummyEntity` / `GiantessObbRig` 暴露只读锚点采集入口，并在 `setGiantessScale(...)` 前派发 `ValidateScaleChangeEvent`。
* **独立附属 Mod（`gtsandbox_vs2`）**：
  * `Vs2AddonEntry`（注册 `GtsandboxAddonMeta`）
  * `ShipMountSavedData`（持久化绑定元数据、`mountMode`、`maxInnerRadius`）
  * `KinematicAnchorTicker`（每服务端 tick 从 `BoneAnchorRegistry` 拉取位姿并更新 VS2 Ship 位姿）
  * `ScaleLockHandler`（监听 `ValidateScaleChangeEvent` 执行 `LOCK_SCALE`）
  * `MountCommand / MountWand`（绑定、解绑、模式切换；联机仅允许创造/OP 或巨娘主人操作已认领实体）

### 6.2 分步实施顺序（4 步）

1. **Step 1 — 本体锚点 API**：新增 `api/anchor/*` 4 个文件并接入 `GiantessObbRig` 读取与 `ValidateScaleChangeEvent` 派发（本体可独立无依赖运行）。
2. **Step 2 — 附属 Mod 骨架与绑定持久化**：创建 `gtsandbox_vs2` 工程、注册 `GtsandboxAddonMeta`、完成 `ShipMountSavedData` 与绑定/解绑指令。
3. **Step 3 — 单向运动学锚定与贴面外推**：实现 `KinematicAnchorTicker`（`SURFACE` 沿 OBB 法线外推）与 `LOCK_SCALE` 拦截。
4. **Step 4 — Create 实机联调**：验证齿轮/传送带/采木机/旋转平台在巨娘行走与手臂挥动时稳定运行。

### 6.3 实机验收硬指标（4 条）

1. **本体零前置启动**：在不安装 VS2 或 Create 的情况下，`GTSandbox` 本体正常启动且零报错；`ValidateScaleChangeEvent` 无监听器时默认放行。
2. **1:1 贴面不吞没**：在肩甲、背部或掌心挂载 `SURFACE` 1:1 方块结构后，调整巨娘体型（如 `10x → 30x → 10x`），结构始终保持 1:1 方块尺寸并沿体表法线贴合，不被吞入体内。
3. **环抱物双向拦截**：佩戴 `RING_WRAP` 臂环/腰带后尝试将巨娘调大超过阈值，变大被拦截并弹出明确中文提示；解绑后即可正常继续变大。
4. **Create 机械正常运转**：在 `RIGHT_HAND` 或肩部锚定含动力源与运转机构的 Create 装置，在巨娘行走、转身与摆臂期间装置持续稳定运转，无明显抖动或玩家甩飞。