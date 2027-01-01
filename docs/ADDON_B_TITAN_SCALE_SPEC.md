# 扩展包 B 工程规格书：行星级 / 天灾级巨人（1000x+）与远景双层渲染

* **适用仓库**：`GTSandbox`（Minecraft `1.20.1` / Forge `47.4.32` / Java `17` / Official Mojang Mappings / GeckoLib `4.8.4`）
* **根包名**：独立 Forge 附属 Mod（建议 `modId = "gtsandbox_titan"`，依赖 `gtsandbox` `AFTER`）
* **文档定位**：可直接交给执行代理落地的最小侵入技术规格（Chinese-first，对齐 `docs/ADDON_API.md` 与 `BLOCK1_ACTION_POSE_SPEC.md`）
* **前置工程红线（源自 `AGENTS.md` 与 `docs/ADDON_API.md`）**：
  1. **不拖累本体甜点区**：`GTSandbox` 本体继续稳守 `500x`（约 1000 格高，配 6000 格地平线剪影）体验上限，**不**在本体强行塞入天穹级双层渲染与特殊着色器管线。
  2. **双端隔离**：客户端渲染与投影矩阵逻辑严格隔离在 `Dist.CLIENT`；服务端代理逻辑严禁引用 `net.minecraft.client.*`。
  3. **扩展包规范**：通过 `GtsandboxAddonMeta`（`CURRENT_API_VERSION = 1`）与 `MinecraftForge.EVENT_BUS` 注册，遵循 `AddonSyncManager` 的服务器权威联机校验。
  4. **代码与构建规范**：中文优先 Javadoc/注释、`LogUtils.getLogger()`、条件语句强制 `{}`、不主动执行 Gradle 构建，提交格式 `type(scope): 中文简述`。

---

## 一、核心定位与本体边界

| 维度 | `GTSandbox` 本体 | 扩展包 B（`gtsandbox_titan`） |
| :--- | :--- | :--- |
| 尺度定位 | `1.5x ~ 500x`（约 3 \~ 1000 格） | **`1000x+`**（数千米高 / 行星天穹级） |
| 核心体验 | 完整 OBB 物理、攀爬、抓取、日常陪伴、生存闭环 | 纯享观赏、巨型摆拍人偶、大气层天灾压迫演出 |
| 现有复用基座 | `ColossalTerrainSampler`、`GiantessHorizonTracker`、`GiantessHorizonRenderer` | 直接复用本体模型目录、B1 `POSE_STUDIO` 与现有破坏/震屏反馈系统 |

---

## 二、双层渲染架构（解决 Z-Buffer 深度抖动与云层穿切）

在数千米高尺度下，若把巨型实体直接放进原版常规渲染管线，会导致 `near/far` 比例失衡、严重 Z-Fighting（闪面）、云层穿切以及远平面裁头/裁肢。扩展包 B 采用 **“天穹远景层 + 地面交互代理层”** 双层解耦方案：

### 2.1 天穹远景层（Skybox Projection Layer）

* **独立投影矩阵**：在天空盒 / 远景渲染阶段使用独立的近/远裁剪面与虚拟缩放矩阵绘制数千米高的巨娘躯体，将渲染距离压缩到安全的深度精度区间，彻底消除闪面与裁头。
* **遮挡与层次关系**：
  * 合理排序 **天空盒 → 远景巨娘上半身 → 云层/大气雾 → 常规 loaded 区块地形** 的渲染与深度写入；
  * 对穿出云层的肩头/头部保留清晰剪影与超高空光照保底（沿用本体大气光照思路），不因超出 `Y=319` 建筑上限变黑。

### 2.2 地面交互代理层（Local Ground Proxy）

* **按需局部映射**：仅将巨娘的**脚掌、膝盖或手指落地区域**实时投影映射回玩家所在维度已加载的真实区块坐标，**不要求全大陆强制加载区块**。
* **代理驱动内容**：
  * 局部巨型接触阴影圈（贴合地表高度）；
  * 复用本体 **`S2CCameraShakePacket`**（远距低频震屏）、低沉音震与尘雾粒子；
  * 在天灾模式下按需接入 **`GiantessDestructionEngine`**（严格保持分帧预算队列）与 **`StompImpactPhysics`**，将脚印压痕与冲击波落在代理区块内。

---

## 三、与 Distant Horizons (DH) / 远景优化模组的关系

* **职责清晰分离**：
  * Distant Horizons (DH) 等模组负责**静态 LOD 地形**，**不负责**动态骨骼驱动的巨型实体。
  * `gtsandbox_titan` **不强依赖 DH**；两者各自独立运行、互不冲突。
* **可选雾色 / 深度对齐接口**：
  * 预留轻量可选适配层（`HorizonFogCompat`）：检测到安装 DH 时，动态读取其当前雾色与远景雾起止距离，使数千米高巨娘的下半身自然融入远雾地平线；
  * 未安装 DH 时，直接回退到原版天空雾与大气层散射参数。

---

## 四、玩法模式整合（衔接 B1 与现有天灾系统）

1. **巨型人偶模式（Pose Doll / GTS 拍照）**
   * 直接复用 B1 **`POSE_STUDIO`** 摆拍冻结模式与 `ActionClip` / JSON 姿态包；
   * 面向纯享观赏与摄影玩家，支持一键定格构图、慢呼吸与静态远景压迫感展示，默认关闭破坏与踩踏伤害。
2. **天灾预设模式（Cataclysm Preset）**
   * 整合本体既有 `GiantessDestructionEngine`（分帧预算队列）、`StompImpactPhysics`、`S2CCameraShakePacket` 与 `GiantessHorizonTracker`；
   * 默认尊重 `protectBuildings` 建筑保护与独立开关，避免意外拆毁玩家基地。

---

## 五、模块划分、性能预算与验收标准

### 5.1 模块划分（`gtsandbox_titan` 独立工程）

* **注册与配置**：`TitanAddonEntry`（注册 `GtsandboxAddonMeta`）、`TitanConfig`（天穹渲染分辨率/开关、代理影响半径、默认模式与性能上限）。
* **客户端双层渲染（仅 `Dist.CLIENT`）**：
  * `TitanSkyboxRenderer`：独立投影矩阵天穹层渲染、云层/大气雾融合与超高空光照保底。
  * `TitanShadowProxyRenderer`：玩家周边已加载区块的局部脚掌/手掌阴影圈与尘雾表现。
  * `HorizonFogCompat`：零强依赖的可选 DH 雾色/远距参数对齐接口。
* **双端交互代理**：
  * `TitanGroundProxyController`：将巨型足/掌落点映射至局部已加载区块，驱动 `S2CCameraShakePacket`、音效、粒子与可选 `GiantessDestructionEngine` 队列。
  * `TitanModeController`：切换「巨型人偶模式（复用 B1 `POSE_STUDIO`）」与「天灾预设模式」。

### 5.2 性能预算原则

* 天穹远景层每帧仅提交一次独立 Pass，禁止触发额外区块加载。
* 地面代理层仅对距离玩家视距范围内的**已加载区块**采样地表（沿用本体 `ColossalTerrainSampler` 思路），远端未加载区域只播远距剪影与低频音效/震动，不生成区块。
* 天灾破坏严格受本体 `GiantessDestructionEngine` 的每 tick 方块预算上限保护。

### 5.3 分步实施顺序（4 步）

1. **Step 1 — 独立附属骨架**：建立 `gtsandbox_titan`，注册 `GtsandboxAddonMeta` 与 `TitanConfig`。
2. **Step 2 — 天穹远景层渲染**：实现 `TitanSkyboxRenderer` 独立投影与云层/光照处理，验证 `1000x+` 无闪面与裁头。
3. **Step 3 — 地面代理与 DH 兼容**：实现 `TitanGroundProxyController`（局部阴影、`S2CCameraShakePacket`、可选破坏）与可选 `HorizonFogCompat`。
4. **Step 4 — 模式整合**：接通 B1 `POSE_STUDIO` 巨型人偶定格与天灾预设开关，实测性能与稳定性。

### 5.4 实机验收硬指标（4 条）

1. **无 DH 独立运行无闪面/裁头**：在未安装 DH 的环境下生成 `1000x+` 巨人，远景天穹躯体完整清晰、无明显 Z-Fighting 闪面、云层与光照层次正常。
2. **有 DH 共存过渡自然**：安装 DH 后两者互不冲突；下半身通过雾色与远景雾自然融入远端 LOD 地形地平线。
3. **代理交互精准对齐**：巨型脚掌落地或挥手经过玩家所在已加载区块时，局部阴影圈、低沉音震、`S2CCameraShakePacket` 震屏及可选压痕准确对齐视觉落点。
4. **性能与区块加载可控**：在 `1000x+` 尺度下运行，服务端不触发远端大陆区块强制生成，客户端帧率与服务端 TPS 保持可控稳定。