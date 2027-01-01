# Block 1 工程规格书：分层动作基底 + 完整人体扭转 DoF 扩展 + Pose Studio MVP

* **适用仓库**：`GTSandbox`（Minecraft `1.20.1` / Forge `47.4.32` / Java `17` / Official Mojang Mappings / GeckoLib `4.8.4`）
* **根包名**：`work.wstudio.gtsandbox`
* **文档定位**：可直接交给执行代理落地的最小侵入技术规格（Chinese-first，与仓库文档风格一致）
* **本期范围**：
  * **包含**：完整人体关键自由度（DoF）补齐、三层混合动作播放器（`GiantessActionPlayer`）、摆拍冻结模式（`POSE_STUDIO`）、JSON 动作包 / 姿态文件规范（`api/pose/`）、网络权限同步与 NBT 持久化、`GiantessPoseStudioScreen` MVP。
  * **不包含**：区划系统、Valkyrien Skies 2 / Create 适配、行星级渲染、剧情/女巫小屋/手记/成就系统、3D Gizmo 拖拽、多轨道复杂混音、贝塞尔曲线手柄编辑器、自动触发器脚本 UI。
* **前置工程红线（源自 `AGENTS.md`）**：
  1. **OBB 物理驱动**：严禁每帧 `setBlock` 模拟身体；所有碰撞、受击射线、攀爬与站立随动统一走 `physics/` 下的 `GiantessObbRig` / `GiantessObbCollisionManager`。
  2. **双端隔离**：服务端代码及 `work.wstudio.gtsandbox.api.*` 严禁引用 `net.minecraft.client.*`。
  3. **代码规范**：中文优先 Javadoc、注释、日志与玩家提示；使用 `LogUtils.getLogger()`（禁止 `System.out.println` / 空 `catch`）；`if` / `else` / `for` / `while` 强制加 `{}`；现代 Java 17 特性（`record`、增强型 `switch`、模式匹配 `instanceof`）。
  4. **资产保护**：不随意覆写 `src/main/resources/assets/gtsandbox/` 下现有的 `geo/`、`animations/`、`textures/`；保留 `gtsandbox:silver` 独立字体（不覆盖原版 `default` 字体）。
  5. **构建与提交规范**：默认**不要主动执行** Gradle 构建或编译命令（除非用户明确要求）；提交信息使用 `type(scope): 中文简述`（单一改动单行，多独立改动逐行）。

---

## 一、现有管线定位与最小侵入切入点

### 1.1 当前数据规模现状

| 组件 | 路径 | 当前规模 | 说明 |
| :--- | :--- | :--- | :--- |
| 骨骼槽位枚举 | `model/GiantessBoneSlot.java`（90 行） | **27 槽** | 14 核心骨 + 2 可选脚骨（`LEFT_FOOT` / `RIGHT_FOOT`）+ 11 可选次级物理骨 |
| 客户端姿态平滑器 | `entity/GiantessClientPoseSmoother.java`（535 行） | **29 通道** | `CH_PELVIS_OFFSET (0)` \~ `CH_R_FOOT_SWING_PITCH (28)`，含临界阻尼滤波与次级弹簧物理 |
| 实体同步通道 | `entity/GiantessDummyEntity.java`（5,987 行） | **63 个 `EntityDataAccessor`** | 第 155–280 行，由原版 `SynchedEntityData` 在 20 TPS 下自动同步 S2C |
| 模型驱动器 | `client/model/GiantessDummyModel.java`（597 行） | 满帧覆写 | `applyMolangQueries` 重置次级骨；`setCustomAnimations` 重置核心骨与脚骨并写入平滑通道 |
| OBB 碰撞骨架 | `physics/GiantessObbRig.java`（1,035 行） | 直读实体 Getter | `rebuild(entity)` 直接读取同步后的骨骼通道重建碰撞盒、攀爬面与掌心平台 |
| 网络主通道 | `network/ModNetwork.java`（1,777 行） | 40 个 `ACTION_*` | `ACTION_SELECT_BIND (0)` \~ `ACTION_HOP_DOWN (39)`，无独立姿态帧 S2C 包 |

> **反膨胀约束**：`GiantessDummyEntity.java`（5,987 行）与 `ModNetwork.java`（1,777 行）已属于高风险巨型类。Block 1 的所有新增数据模型、编解码器、播放器、网络包与编辑器 UI 必须独立建类，禁止向这两个文件堆积业务实现。

### 1.2 真实 `GiantessDummyEntity.aiStep()` 执行顺序与切入点

当前 `GiantessDummyEntity.aiStep()`（第 2929 行起）核心时序如下：

 1. `macroLocomotion.decayMomentumWhenIdle()`（行 2939）
 2. `tryRestorePendingGrabServer()`（行 2944）
 3. `tickClimbAndGaitServer()`（行 2945，定义行 3154）——计算静态 `postureController.tick(...)`、攀爬脱困、定向攻击、双足步态与待机呼吸，写入 `desired*` 目标值
 4. `tickGrabSystemServer()`（行 2946）——抓取/托举/放置/投掷阶段覆写手臂 IK 目标
 5. **`[Block 1 切入点] actionPlayer.applyLayer(...)`** —— 在 `tickGrabSystemServer()` 之后、`applyHeavyTurningInertiaServer()` / `applyUnifiedJointInertiaServer()` 之前介入
 6. `applyVisionLookControlServer()`（行 2947）——根据 `visionSystem.getSuggestedLookTarget()` 更新 `LookControl`（当 `actionPlayer` 开启 `suppressLookAt` 时抑制）
 7. `applyHeavyTurningInertiaServer()`（行 2948，定义行 3037）——步进 `jBodyYaw`、`jHeadYaw`、`jHeadPitch` 并写入 `DATA_BODY_YAW`、`DATA_HEAD_YAW`、`DATA_HEAD_PITCH`
 8. `applyUnifiedJointInertiaServer()`（行 2949，定义行 3619）——二阶弹簧阻尼步进并写入 `SynchedEntityData`
 9. 客户端：`getClientPoseSmoother().sampleClientTick(this)`（行 2951）
10. `updateAllSolidParts()`（行 2953）——调用 `GiantessObbRig.rebuild(this)` 重建全身 OBB
11. `performHoldingPlatformInitialSnap()`（行 2956）、`tickFullBodyDestructionServer()`（行 2959）、`visionSystem.tick(this)`（行 2960）、`syncGrabbedEntityPosition()`（行 2966）

**切入此位置的收益**：动作层输出自动复用服务端二阶弹簧阻尼、`SynchedEntityData` 联机同步、客户端 `GiantessClientPoseSmoother` 临界阻尼插值（`MAIN_OMEGA = 44.0F` / `STANCE_OMEGA = 82.0F`），以及 `GiantessObbRig.rebuild()` 的碰撞盒、攀爬面与站立随动位移（Delta Sync），无需另写一套双端骨骼同步或碰撞代码。

---

## 二、完整人体自由度（DoF）补齐清单

### 2.1 本期必补与延后范围

* **必补核心通道（12 个新增数值通道）**：
  * `PELVIS`：`yaw`（转髋，转身先导）、`pitch`（前倾/后仰）、`roll`（顶胯/摆胯）、`shiftZ`（前后重心微移）
  * `TORSO`：`yaw`（转腰，胸腰反扭）
  * `HEAD`：`roll`（歪头）
  * 新增可选骨槽 **`LEFT_HAND` / `RIGHT_HAND`**（`GiantessBoneSlot` 从 27 槽扩至 **29 槽**）：各自支持 `rotX` / `rotY` / `rotZ`（腕屈伸、小臂旋前旋后、侧偏）
  * 已有可选骨槽 **`LEFT_FOOT` / `RIGHT_FOOT`**：补齐 `rotY`（内外八/脚尖转向）与 `rotZ`（脚踝侧倾贴坡；注：`GiantessDummyModel` 已有程序化 `computeAnkleCompensation` 脚踝补偿，新增通道需在其上支持叠加或覆盖）
* **本期不动 / 延后**：
  * 肘部（`LEFT/RIGHT_ARM_LOWER`）与膝部（`LEFT/RIGHT_LEG_LOWER`）保持单轴 `rotX`（符合人体解剖学，防畸形折叠）。
  * 手指、精细眉眼、鼠耳/鼠尾留作后续可选扩展槽位。

### 2.2 四处同步红线

每一个新增通道**必须**同步接入以下 4 处，缺一不可：

1. `GiantessDummyEntity` 的 `SynchedEntityData`（`EntityDataAccessor` + Getter + NBT 读写）
2. `GiantessClientPoseSmoother`（通道常量 + `CHANNEL_COUNT` + `sampleClientTick` / `snapToEntity` / `advanceToRenderFrame`）
3. `GiantessDummyModel.setCustomAnimations()`（骨骼变换应用；外置模型沿用 `preserveRestPose` 叠加静息快照）
4. `GiantessObbRig.rebuild()`（保证扭髋、扭腰、歪头、前后重心与手足角度同步驱动碰撞箱与攀爬平台）

> **缺骨兼容规则**：`LEFT_HAND`、`RIGHT_HAND`、`LEFT_FOOT`、`RIGHT_FOOT` 均为可选槽位（`core = false`）；当模型骨架未映射对应骨骼时，渲染与 OBB 端必须静默跳过或归零，严禁抛出空指针或破坏核心 14 骨对齐。

### 2.3 通道总表（现有 29 + 新增 14 = 43 通道规划）

> 注：下表按 `GiantessClientPoseSmoother` 通道维度汇总；现有 29 通道全部保留（编号 `0..28`），新增通道顺延编号 `29..42`（共 **14 个**新通道：骨盆 4 + 躯干 1 + 头部 1 + 双手 6 + 双脚 2）。

| 状态 | 槽位 | 通道 / 含义 | 必填/可选 | 单位 | 默认值 | 作用说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| 现有 | `PELVIS` | `CH_PELVIS_OFFSET` (`0`) | 必填 | `px` | `0.0` | 骨盆垂直起伏/下蹲高度 |
| 现有 | `PELVIS` | `CH_PELVIS_SHIFT_X` (`1`) | 必填 | `px` | `0.0` | 骨盆左右重心侧移 |
| **新增** | `PELVIS` | `CH_PELVIS_SHIFT_Z` | 必填 | `px` | `0.0` | 骨盆前后重心微移 |
| **新增** | `PELVIS` | `CH_PELVIS_PITCH` | 必填 | `deg` | `0.0` | 骨盆前倾 / 后仰 |
| **新增** | `PELVIS` | `CH_PELVIS_YAW` | 必填 | `deg` | `0.0` | 转髋（转身先导） |
| **新增** | `PELVIS` | `CH_PELVIS_ROLL` | 必填 | `deg` | `0.0` | 顶胯 / 摆胯 |
| 现有 | `TORSO` | `CH_TORSO_PITCH` (`2`) | 必填 | `deg` | `0.0` | 躯干俯仰 |
| **新增** | `TORSO` | `CH_TORSO_YAW` | 必填 | `deg` | `0.0` | 转腰（胸腰反扭） |
| 现有 | `TORSO` | `CH_TORSO_ROLL` (`3`) | 必填 | `deg` | `0.0` | 躯干侧倾 |
| 现有 | `HEAD` | `CH_HEAD_WATCH_WEIGHT` (`4`) | 必填 | `0~1` | `0.0` | 自动注视混合权重 |
| 现有 | `HEAD` | `CH_HEAD_WATCH_PITCH` (`5`) | 必填 | `deg` | `0.0` | 自动注视俯仰 |
| 现有 | `HEAD` | `CH_HEAD_WATCH_YAW` (`6`) | 必填 | `deg` | `0.0` | 自动注视偏航 |
| 现有 | `HEAD` | `CH_HEAD_REL_YAW` (`7`) | 必填 | `deg` | `0.0` | 基础相对偏航 |
| 现有 | `HEAD` | `CH_HEAD_PITCH` (`8`) | 必填 | `deg` | `0.0` | 基础俯仰 |
| **新增** | `HEAD` | `CH_HEAD_ROLL` | 必填 | `deg` | `0.0` | 歪头角 |
| 现有 | `LEFT_LEG_UPPER` | `CH_L_LEG_UP_X/Y/Z` (`9..11`) | 必填 | `deg` | `0.0` | 左大腿三轴旋转 |
| 现有 | `LEFT_LEG_LOWER` | `CH_L_LEG_LOW_X` (`12`) | 必填 | `deg` | `0.0` | 左小腿单轴屈膝 |
| 现有 | `RIGHT_LEG_UPPER` | `CH_R_LEG_UP_X/Y/Z` (`13..15`) | 必填 | `deg` | `0.0` | 右大腿三轴旋转 |
| 现有 | `RIGHT_LEG_LOWER` | `CH_R_LEG_LOW_X` (`16`) | 必填 | `deg` | `0.0` | 右小腿单轴屈膝 |
| 现有 | `LEFT_ARM_UPPER` | `CH_L_ARM_UP_X/Y/Z` (`17..19`) | 必填 | `deg` | `0.0` | 左上臂三轴旋转 |
| 现有 | `LEFT_ARM_LOWER` | `CH_L_ARM_LOW_X` (`20`) | 必填 | `deg` | `0.0` | 左前臂单轴屈肘 |
| 现有 | `RIGHT_ARM_UPPER` | `CH_R_ARM_UP_X/Y/Z` (`21..23`) | 必填 | `deg` | `0.0` | 右上臂三轴旋转 |
| 现有 | `RIGHT_ARM_LOWER` | `CH_R_ARM_LOW_X` (`24`) | 必填 | `deg` | `0.0` | 右前臂单轴屈肘 |
| 现有 | `LEFT/RIGHT_FOOT` | `CH_{L,R}_FOOT_GROUND_W` (`25..26`) | 可选 | `0~1` | `0.0` | 脚踝自动贴地权重 |
| 现有 | `LEFT/RIGHT_FOOT` | `CH_{L,R}_FOOT_SWING_PITCH` (`27..28`) | 可选 | `deg` | `0.0` | 摆动期脚尖俯仰 |
| **新增** | `LEFT_FOOT` | `CH_L_FOOT_YAW`, `CH_L_FOOT_ROLL` | 可选 | `deg` | `0.0` | 左脚内外八与脚踝侧倾 |
| **新增** | `RIGHT_FOOT` | `CH_R_FOOT_YAW`, `CH_R_FOOT_ROLL` | 可选 | `deg` | `0.0` | 右脚内外八与脚踝侧倾 |
| **新增** | `LEFT_HAND` | `CH_L_HAND_X/Y/Z` | 可选 | `deg` | `0.0` | 左腕屈伸/旋前旋后/侧偏 |
| **新增** | `RIGHT_HAND` | `CH_R_HAND_X/Y/Z` | 可选 | `deg` | `0.0` | 右腕屈伸/旋前旋后/侧偏 |

---

## 三、三层混合架构与摆拍冻结模式（`POSE_STUDIO`）

### 3.1 三层求值管线

```text
Layer 0（底层程序驱动）
  现有 GiantessPostureController / BipedalGaitController / GiantessIdlePose / GiantessClimbController
        │
        ▼
Layer 1（动作包 / 摆拍层 — GiantessActionPlayer）
  支持 override（绝对覆盖）与 additive（相对叠加）
  支持分骨遮罩（仅覆盖关键帧中声明的骨骼）与混合权重（0.0 ~ 1.0）
  支持 transitionInTicks / transitionOutTicks 淡入淡出
        │
        ▼
Layer 2（硬约束 / 安全层）
  关节解剖限位（防肘膝反折）、掌心抓持锚定保护、防穿模护栏
  suppressLookAt 控制是否屏蔽 LookControl 与 CH_HEAD_WATCH_WEIGHT
```

* **默认关闭（无激活 Clip）**：`GiantessActionPlayer` 零开销直通，实体行为与当前版本 100% 一致。
* **`override` 模式**：目标骨通道按 `lerp(layer0, clipValue, weight * boneWeight)` 覆盖；未出现在当前关键帧 `bones` 映射中的骨骼保留 Layer 0 输出。
* **`additive` 模式**：目标骨通道按 `layer0 + clipValue * weight * boneWeight` 叠加（典型场景：边走路边歪头、挥手、扭腰）。
* **权重与过渡**：Clip 启动与停止时分别按 `transitionInTicks` / `transitionOutTicks` 线性或 `smoothstep` 渐变；也支持 `snap = true` 跳过过渡与弹簧直接定格当前帧。

### 3.2 `POSE_STUDIO` 摆拍冻结模式

当 `freezeMovement == true` 或实体处于 Pose Studio 摆拍编辑态时进入 `POSE_STUDIO` 模式：

* **冻结项**：暂停宏观寻路（`Goto`/`Rush`/漫步/跟随）、暂停主动步态循环、抑制自动转头注视（`suppressLookAt = true`）。
* **保留项**：保留 `GiantessObbRig.rebuild()` 碰撞盒重建、玩家双击空格攀爬与站在肩头/大腿/掌心的随动位移（Delta Sync），以及发丝/裙摆轻量待机次级物理。
* **过渡模式**：
  * **平滑过渡（默认）**：经过 `transitionInTicks` 与 `applyUnifiedJointInertiaServer()` 弹簧柔顺过渡到目标姿态。
  * **立即定格（`snap`）**：跳过过渡与弹簧阻尼（直接 `snap` 服务端弹簧并调用客户端 `smoother.snapToEntity()`），方便逐帧摆拍与截图对位。
* **静态摆姿 vs 多帧播放**：统一走 `ActionClip`；`durationTicks == 0` 视为静态单帧摆姿，持续保持直到手动清除或退出 `POSE_STUDIO`。

---

## 四、JSON 动作包 / 姿态文件规范

### 4.1 命名空间与通用约定

对齐 `GiantessModelCatalog` / `AddonModelDefinition` 现有规范：

* **ID 命名空间**：`builtin:<name>`（内置动作）、`local:<name>`（本地 Pose Studio 保存/导入）、`ext:<addonId>/<name>`（Forge 扩展包注册），最大长度对齐 `MAX_MODEL_ID_LENGTH = 96`。
* **骨骼键名**：统一通过 `GiantessBoneSlot.fromCanonicalName(String)` 解析（忽略大小写与连字符）。
* **数值单位**：所有旋转 `rot` 为角度（**deg**，`[x, y, z]`）；所有位移 `offset` 为模型像素（**px**，`[x, y, z]`）；权重范围为 `0.0 ~ 1.0`。
* **Easing 枚举**：`linear`、`smoothstep`、`ease_in`、`ease_out`、`step`。

### 4.2 字段定义（`version = 1`）

| 字段 | 类型 | 必填 | 说明 |
| :--- | :--- | :--- | :--- |
| `id` | `string` | 是 | 命名空间 ID（如 `local:shy_tilt_walk`） |
| `version` | `int` | 是 | 格式版本，当前固定为 `1` |
| `displayName` | `string` | 否 | 编辑器与指令显示名，缺省取 `id` 后缀 |
| `durationTicks` | `int` | 是 | 总时长（20 ticks = 1 秒）；`0` 表示静态单帧摆姿 |
| `loop` | `boolean` | 否 | 是否循环播放，默认 `false` |
| `blendMode` | `string` | 否 | `"override"`（默认）或 `"additive"` |
| `suppressLookAt` | `boolean` | 否 | 播放期间是否抑制自动注视，默认 `false` |
| `freezeMovement` | `boolean` | 否 | 是否冻结寻路/步态（`POSE_STUDIO`），默认 `false` |
| `transitionInTicks` | `int` | 否 | 淡入时长，默认 `6`（`snap` 时忽略） |
| `transitionOutTicks` | `int` | 否 | 淡出时长，默认 `6` |
| `keyframes` | `array` | 是 | 按 `tick` 升序排列的关键帧列表，至少 1 帧 |
| `keyframes[].tick` | `int` | 是 | 当前关键帧时刻（`0 <= tick <= durationTicks`） |
| `keyframes[].easing` | `string` | 否 | 到达下一帧的插值曲线，默认 `"smoothstep"` |
| `keyframes[].bones` | `object` | 是 | 骨名 → `{ "rot"?: [x,y,z], "offset"?: [x,y,z], "weight"?: 0..1 }` |
| `events` | `array` | 预留 | 本期仅解析保留结构、暂不执行：指定 `tick` 的音效/台词/打击帧/外部回调 |
| `triggers` | `array` | 预留 | 本期仅解析保留结构、暂不执行：后续遇树/受击/红石等自动触发条件 |

### 4.3 完整 JSON 示例（`additive` 边走边歪头扭腰短动作）

```json
{
  "id": "local:walk_tilt_twist",
  "version": 1,
  "displayName": "边走边歪头扭腰",
  "durationTicks": 40,
  "loop": true,
  "blendMode": "additive",
  "suppressLookAt": false,
  "freezeMovement": false,
  "transitionInTicks": 8,
  "transitionOutTicks": 8,
  "keyframes": [
    {
      "tick": 0,
      "easing": "smoothstep",
      "bones": {
        "pelvis": { "rot": [0.0, -6.0, 4.0], "offset": [0.0, 0.0, 0.0], "weight": 1.0 },
        "torso": { "rot": [2.0, 10.0, -3.0], "weight": 1.0 },
        "head": { "rot": [4.0, -4.0, 11.0], "weight": 0.9 },
        "right_hand": { "rot": [-12.0, 18.0, 6.0], "weight": 1.0 }
      }
    },
    {
      "tick": 20,
      "easing": "smoothstep",
      "bones": {
        "pelvis": { "rot": [0.0, 6.0, -4.0], "offset": [0.0, 0.0, 0.0], "weight": 1.0 },
        "torso": { "rot": [2.0, -10.0, 3.0], "weight": 1.0 },
        "head": { "rot": [3.0, 4.0, -11.0], "weight": 0.9 },
        "right_hand": { "rot": [-18.0, -12.0, -6.0], "weight": 1.0 }
      }
    },
    {
      "tick": 40,
      "easing": "smoothstep",
      "bones": {
        "pelvis": { "rot": [0.0, -6.0, 4.0], "offset": [0.0, 0.0, 0.0], "weight": 1.0 },
        "torso": { "rot": [2.0, 10.0, -3.0], "weight": 1.0 },
        "head": { "rot": [4.0, -4.0, 11.0], "weight": 0.9 },
        "right_hand": { "rot": [-12.0, 18.0, 6.0], "weight": 1.0 }
      }
    }
  ],
  "events": [],
  "triggers": []
}
```

---

## 五、代码模块拆分与改动边界清单

### 5.1 新建文件清单

| 包 / 文件 | 职责与端侧 |
| :--- | :--- |
| `api/pose/PoseBoneFrame.java` | 双端安全 `record`：单骨目标 `rot[x,y,z]`、`offset[x,y,z]`、`weight` 及是否声明掩码 |
| `api/pose/PoseKeyframe.java` | 双端安全 `record`：`tick`、`easing`、`Map<GiantessBoneSlot, PoseBoneFrame>` |
| `api/pose/ActionClip.java` | 双端安全 `record`：完整 Clip 定义 + 预留 `events` / `triggers` 原始结构 |
| `api/pose/ActionClipCatalog.java` | 双端安全注册表（对齐 `GiantessModelCatalog`）：管理 `builtin:` / `local:` / `ext:` |
| `api/pose/ActionPackCodec.java` | Gson 序列化与反序列化、版本校验、骨名归一与安全边界钳位 |
| `api/pose/RegisterActionPacksEvent.java` | Forge 总线事件（`FMLCommonSetupEvent` 派发，对齐 `RegisterModelsEvent`） |
| `entity/GiantessActionPlayer.java` | 实体挂载的 Layer 1 状态机：播放进度、循环、淡入淡出、混合求值、`POSE_STUDIO` 冻结标记与 NBT 序列化 |
| `network/PoseStudioPackets.java` | 独立注册 Pose Studio C2S/S2C 数据包（播放/暂停/停止/应用单帧/切换冻结/`snap`/导入同步） |
| `client/gui/GiantessPoseStudioScreen.java` | 纯客户端编辑器 UI（仅 `Dist.CLIENT`），复用深色扁平终端风格与 `gtsandbox:silver` 图标字体 |

### 5.2 既有文件最小改动清单

| 既有文件 | 允许改动范围 | 禁止顺手改动 |
| :--- | :--- | :--- |
| `model/GiantessBoneSlot.java` | 仅追加 `LEFT_HAND`、`RIGHT_HAND`（可选，`core = false`），27 → 29 槽 | 不修改既有 27 槽的 `canonicalName` 与 `core` 属性 |
| `entity/GiantessClientPoseSmoother.java` | 仅扩展新增 DoF 通道常量、`CHANNEL_COUNT`、`sampleClientTick` / `snapToEntity` / `advanceToRenderFrame` | 不改写次级弹簧物理算法与 `MAIN_OMEGA` / `STANCE_OMEGA` |
| `entity/GiantessDummyEntity.java` | 仅增加新通道 `EntityDataAccessor` 与 Getter、持有 `GiantessActionPlayer` 实例、在 `aiStep()` 指定切入点调用、接通 NBT 读写 | 禁止将播放器逻辑、JSON 解析或编辑校验内联进实体类 |
| `client/model/GiantessDummyModel.java` | 仅在 `setCustomAnimations()` 中应用新增骨盆/腰/歪头/手/脚通道（缺骨静默跳过） | 不改写既有眼睑/裙摆/发丝逻辑，不覆盖现有 `geo/` 与 `animations/` |
| `physics/GiantessObbRig.java` | 仅在 `rebuild()` 读取新增扭髋/扭腰/歪头/`shiftZ` 与手脚旋转参与变换 | 不改写 SAT/碰撞解算器或掌心抓持锚点算法 |

### 5.3 安全与持久化

* **联机权限校验**：`PoseStudioPackets` 中所有修改动作/冻结态/强设单帧的 C2S 包默认要求**创造模式或 OP 权限（`player.hasPermissions(2)`）**，且拒绝非服务端权威的越界数值（对角度/位移/权重做服务端钳位）。
* **NBT 持久化**：将 `poseStudioFrozen`、`activeClipId`、`activeClipJson`（或本地自定义帧快照）、`playbackTick`、`playing`、`loop`、`blendWeight`、`suppressLookAt` 写入实体 NBT，确保重进存档或区块卸载重载后摆拍姿态不丢失。
* **存量问题附注（建议单开 commit 处理）**：在 `network/ModNetwork.java` 第 592–605 行，非生存请求修改全服规则（`ACTION_TOGGLE_THROW_FALL_DAMAGE`、`handleStompRuleAction`、`handleSandboxRuleAction`）目前**未校验 `player.hasPermissions(2)`**（与 `TODO.md` 中 P1 收尾打磨项一致），建议执行代理单独提 PR/commit 修复，不要混入 Block 1。

---

## 六、Pose Studio 编辑器 MVP 范围

* **明确要做**：
  * **骨骼列表点选**：按 `核心躯干 / 手臂与手腕 / 腿部与脚掌` 分组列出当前可编辑 `GiantessBoneSlot`（标注当前模型是否实际拥有该可选骨）。
  * **XYZ 滑块调节**：选中骨骼后调节 `rotX / rotY / rotZ`（肘膝仅显示 `rotX`），选中 `PELVIS` 额外显示 `offsetX / offsetY / offsetZ` 滑块，实时预览并支持 `snap` 即时定格。
  * **一键左右镜像**：复制当前左/右肢体旋转至对侧（自动翻转 `Y` / `Z` 符号）。
  * **单行关键帧时间轴**：增删关键帧、选择帧间 `easing`（`linear` / `smoothstep` / `ease_in` / `ease_out` / `step`）、拖拽时间游标实时预览、播放 / 暂停 / 循环开关。
  * **本地 JSON 导入导出**：读写 `config/gtsandbox/poses/`（或 `run/` 下同路径）标准 `version = 1` JSON 文件，导出后可直接作为 `local:` 动作包复用。
  * **UI 视觉一致性**：复用 `GiantessControlScreen` 的深色扁平终端风格（`TerminalButton`、`TerminalSwitch`）与 `gtsandbox:silver` 字体图标（调用 `SilverKeyIcons` / `UiIcons`）。
* **明确不做**：
  * 3D Gizmo 鼠标拖拽旋转柄
  * 多轨道混合 / 图层叠放时间轴
  * 曲线贝塞尔手柄编辑器
  * 自动触发器（`triggers`）/ 事件（`events`）可视化脚本 UI

---

## 七、分步实施顺序与验收标准

### 7.1 推荐提交顺序（4 个可独立回滚的小步骤）

1. **Step 1 — DoF 与通道扩展**：更新 `GiantessBoneSlot`（27 → 29）、`GiantessDummyEntity` 新增 `SynchedEntityData` 与 Getter、`GiantessClientPoseSmoother` 通道扩展、`GiantessDummyModel` 骨骼应用、`GiantessObbRig.rebuild()` 同步参与碰撞。
2. **Step 2 — 动作包模型与播放器**：新建 `api/pose/*`（6 个类）与 `entity/GiantessActionPlayer.java`，接入 `GiantessDummyEntity.aiStep()` 指定切入点。
3. **Step 3 — 网络权限与 NBT 持久化**：新建 `network/PoseStudioPackets.java`（含创造/OP 权限与服务端钳位），接通实体 NBT 持久化与 `POSE_STUDIO` 冻结模式。
4. **Step 4 — Pose Studio MVP 界面**：新建 `client/gui/GiantessPoseStudioScreen.java`，接通骨骼选择、滑块、左右镜像、单行关键帧时间轴与本地 JSON 导入导出。

### 7.2 实机验收硬指标（4 条）

1. **零回归**：无激活 `ActionClip` 时，站立、行走、奔跑、坐/跪/趴/睡、抓放投掷与攀爬手感与改动前完全一致；旧模型（无 `LEFT_HAND`/`RIGHT_HAND`/`LEFT_FOOT`/`RIGHT_FOOT` 的白模或外置模型）不报错、不扭曲。
2. **OBB 与视觉同构**：在 `POSE_STUDIO` 冻结模式下扭转 `PELVIS`（`yaw`/`pitch`/`roll`/`shiftZ`）、`TORSO`（`yaw`）、`HEAD`（`roll`）及双臂双腿，开启 `F3+B` / OBB 调试框确认碰撞箱与模型轮廓实时重合，玩家可正常贴体攀爬并站立在躯干/大腿/掌心不穿模、不悬空。
3. **分层叠加与过渡**：加载 `additive` 动作包（如 `walk_tilt_twist`）时，巨娘可一边正常寻路行走一边叠加歪头扭腰；开启 `override` + `freezeMovement` 时立刻停下步态与自动注视，退出后按 `transitionOutTicks` 平滑恢复或 `snap` 即时定格。
4. **联机安全与持久化**：非创造且非 OP 的普通玩家发送 `PoseStudioPackets` 被服务端拒绝；保存的 `POSE_STUDIO` 姿态在重启存档或远距卸载重加载后完整保持；导出的 JSON 可无损重新导入。

### 7.3 给执行代理的注意事项

* 每次改动仅限对应步骤文件范围，不要顺手重构 `GiantessDummyEntity` 或 `ModNetwork` 的无关方法。
* 默认不要运行 `gradlew build` / `compileJava`，完成后按 `AGENTS.md` 汇报改动文件与待实机验证项，等待用户明确指示再构建或提交。
* 若新增客户端提示或按钮文字，同步补齐 `src/main/resources/assets/gtsandbox/lang/zh_cn.json` 与 `en_us.json` 键名（遵循 `gtsandbox.*` 命名空间）。