# Block 2-B 工程规格书：结构“细看”扫描 + 搭积木复刻（蓝图量产）

* **适用仓库**：`GTSandbox`（Minecraft `1.20.1` / Forge `47.4.32` / Java `17` / Official Mojang Mappings / GeckoLib `4.8.4`）
* **根包名**：`work.wstudio.gtsandbox`
* **文档定位**：可直接交给执行代理落地的最小侵入技术规格（Chinese-first，与 `BLOCK1_ACTION_POSE_SPEC.md` 及 `BLOCK2A_NOGO_ZONES_SPEC.md` 风格一致）
* **本期目标**：
  * 复用 Block 1 动作层 / IK 与 Block 2-A 双视角 3D 选区相机，形成 **“巨娘细看扫描结构 → 虚影选址备料 → 分帧按簇搭积木复刻”** 的完整闭环。
  * 统一使用原版 **`StructureTemplate`（`.nbt`）** 存储与交换蓝图，为后续外部格式扩展（`.litematic` / `.schem`）预留适配器接口。
* **核心既有与前置复用**：
  * 选区与相机：B2-A `client/camera/FreeZoneCameraController.java`、`item/ZoneWandItem.java`
  * 动作与 IK：B1 `entity/GiantessActionPlayer.java`、`entity/GiantessKinematics.java`（`solveArm2BoneIK(...)`）
  * 视觉注视：`entity/GiantessVisionSystem.java` + `LookControl`
  * 分帧预算思路：`world/GiantessDestructionEngine.java`（每 tick 限流修改队列，确保零 TPS 卡顿）
  * 持久化模式：`world/GiantessRegistrySavedData.java`（按维度 `SavedData` 模板）
* **前置工程红线（源自 `AGENTS.md`）**：
  1. **双端隔离**：服务端与 `blueprint/` 通用包严禁引用 `net.minecraft.client.*`。
  2. **代码规范**：中文优先 Javadoc、注释、日志与玩家提示；使用 `LogUtils.getLogger()`（禁止 `System.out.println` / 空 `catch`）；`if` / `else` / `for` / `while` 强制加 `{}`；现代 Java 17 特性。
  3. **资产保护**：不修改 `assets/gtsandbox/{geo,animations,textures}/` 现有资源；复用 `gtsandbox:silver` 图标字体。
  4. **构建与提交规范**：默认**不要主动执行** Gradle 构建或编译命令（除非用户明确要求）；提交信息使用 `type(scope): 中文简述`。

---

## 一、三阶段玩法闭环与数据规范

### 1.1 阶段 1：扫描与导入（原版 `StructureTemplate` / `.nbt`）

1. **框选建筑**：为 `ZoneWandItem` 新增“蓝图扫描”模式，直接复用 B2-A `FreeZoneCameraController`（俯视 `X-Z` 快捷拉框 + 自由 3D Orbit/Pan/Zoom + 6 面手柄裁剪）。
2. **“细看”扫描表现**：确认选区后，指定巨娘沿宏观寻路走近目标边缘、低头注视建筑中心（联动 `LookControl` / `GiantessVisionSystem`），播放轻量扫描反馈（视线/扫描光束 + 完成提示音效），并将区域内方块快照保存为原版 `StructureTemplate`。
3. **存储与外部导入**：
   * 蓝图文件统一保存为 `.nbt`（原版 `StructureTemplate` 格式），存放于世界存档目录（或指定蓝图库目录），天然兼容原版结构方块导出的 `.nbt`。
   * 定义抽象接口 `BlueprintFormatAdapter`，本期仅实现 `NbtStructureAdapter`，后续可在不改规划器/执行器的前提下扩展 `.litematic` / `.schem` 解析器。

### 1.2 阶段 2：选址虚影预览、旋转镜像与备料

1. **选址与变换**：复用 `FreeZoneCameraController` 调整放置锚点（`BlockPos`），支持 90° 旋转（`Rotation`：`NONE` / `CLOCKWISE_90` / `COUNTERCLOCKWISE_90` / `CLOCKWISE_180`）与镜像（`Mirror`：`NONE` / `LEFT_RIGHT` / `FRONT_BACK`）。
2. **半透明幽灵预览（`BlueprintGhostRenderer`）**：区分三种视觉状态：
   * **待放置**：目标位置为空气或可替换方块，渲染淡蓝/白半透明幽灵方块；
   * **位置冲突**：目标位置已存在与蓝图不同的非空方块，渲染橙/红提示框；
   * **已就绪**：位置已匹配蓝图目标状态，隐藏或极淡显示。
3. **材料来源（已拍板）**：
   * **创造模式**：免材料直接建造。
   * **生存模式**：自动从玩家绑定的一组箱子、木桶等容器（Forge `IItemHandler` 能力）扣除对应方块/物品；本期不做搬运跑腿 AI。
   * **材料清单 UI**：实时统计蓝图所需总材料、绑定容器内已有数量、缺失数量（缺少材料时暂停在对应方块并提示，支持补料后继续）。
4. **联动 B2-A 禁入区**：若目标施工框与当前维度启用中的 **`HARD` 禁入区**重叠，弹出显著警告并要求玩家确认覆盖或调整选址。

### 1.3 阶段 3：分帧按簇搭积木复刻

1. **分层分簇调度（禁止逐格抽搐）**：
   * 按 **`Y` 坐标从下到上分层** → 每层按巨娘**手臂可达范围**划分为若干施工簇（cluster）。
   * 巨娘走到一个簇的站位后，站定连续放置该簇内的一批方块，再迈步前往下一个簇；**严禁逐格触发 A\* 寻路或逐格甩臂抽搐**。
2. **施工动作联动**：
   * 复用 B1 `GiantessActionPlayer` 播放俯身 / 单膝 / 蹲姿施工基座姿态；
   * 复用 `GiantessKinematics.solveArm2BoneIK(...)` 将手部温和引导至当前施工簇中心，配合轻尘粒子与方块放置音效。
3. **分帧预算队列**：
   * 对齐 `GiantessDestructionEngine` 预算思路，由 `Config` 控制每 tick 最大放置方块数（如 `buildBlocksPerTick`），确保数千格的大型建筑施工期间 TPS 稳定不卡顿。

---

## 二、关键防翻车设计红线

### 2.1 两轮放置排序（防附着件提前掉落）

同一蓝图内部强制划分为两轮放置队列：

* **第 1 轮（承重基础轮）**：所有不依赖相邻支撑的实心/常规方块（石头、木板、泥土、台阶、楼梯等）。
* **第 2 轮（附着与多格轮）**：依赖支撑或需要相邻方块的方块（火把、门、活板门、梯子、红石粉、按钮、拉杆、标牌、植物、床、旗帜等），统一在承重层就绪后按 `BlockState.canSurvive` 顺序放置。

### 2.2 防刷物品与危险 NBT 红线

* **生存模式（强制）**：遇到含容器物品栏或危险指令 NBT 的方块（箱子、木桶、潜影盒、漏斗、熔炉、发射器、投掷器、命令方块、结构方块等），**只放置干净的空方块外壳（剥离 `BlockEntityTag` 中的物品/命令数据）**，严禁通过蓝图复制物品或注入命令。
* **创造模式**：默认同样剥离危险命令/容器 NBT，仅在显式开启配置/选项时允许完整 NBT 复刻。

### 2.3 断点续建与状态持久化（`BlueprintJobSavedData`）

* 独立按维度 `SavedData`（`DATA_NAME = "gtsandbox_build_jobs"`，对齐 `GiantessRegistrySavedData` 模式），持久化每个施工任务 `BlueprintBuildJob`：
  * `jobId` (UUID)、`blueprintId`、`ownerUuid`、`assignedGiantessUuid`
  * `anchorPos` (`BlockPos`)、`rotation` (`Rotation`)、`mirror` (`Mirror`)
  * `boundContainers` (`List<BlockPos>`，已绑定的材料容器坐标)
  * `currentPass`（1 或 2）、`currentClusterIndex`、`completedBitMask`（或已完成的簇/条目索引）
  * `status`（`PENDING` / `RUNNING` / `PAUSED_MANUAL` / `PAUSED_MISSING_MAT` / `COMPLETED` / `CANCELLED`）
* 玩家手动暂停、巨娘被切走执行其他互动、缺料等待或服务器重启后，均可在原进度处**断点续建**。

---

## 三、代码模块拆分与改动边界清单

### 3.1 新建文件清单

| 包 / 文件路径 | 职责与端侧 |
| :--- | :--- |
| `blueprint/BlueprintFormatAdapter.java` | 双端安全格式适配器接口（预留 `.litematic` / `.schem` 扩展） |
| `blueprint/NbtStructureAdapter.java` | 原版 `StructureTemplate`（`.nbt`）读写与导入导出实现 |
| `blueprint/BlueprintPlacementPlanner.java` | 两轮排序（承重 → 附着）+ 从下到上分层 + 按臂展分簇规划器 |
| `blueprint/BlueprintBuildJob.java` | 施工任务数据对象（状态机、断点进度、容器列表、NBT 编解码） |
| `blueprint/BlueprintJobSavedData.java` | 按维度持久化施工任务（`gtsandbox_build_jobs`） |
| `blueprint/BlueprintBuildExecutor.java` | 服务端分帧预算执行器（`IItemHandler` 扣料、安全剥离 NBT 放块、冲突跳过、禁区检查） |
| `network/BlueprintPackets.java` | 独立 C2S/S2C 包：扫描确认、蓝图清单/预览同步、创建/暂停/恢复/取消任务、容器绑定与权限校验 |
| `client/blueprint/ClientBlueprintStore.java` | 客户端蓝图摘要与幽灵预览缓存（仅 `Dist.CLIENT`） |
| `client/renderer/BlueprintGhostRenderer.java` | 沿用 `@Mod.EventBusSubscriber` + `RenderLevelStageEvent` 渲染半透明幽灵方块与冲突高亮 |
| `client/gui/GiantessBlueprintScreen.java` | 蓝图库、材料统计（已有/缺失）、容器绑定管理、暂停/恢复/取消面板（复用深色终端与 `gtsandbox:silver` 字体） |

### 3.2 既有文件最小改动清单

| 既有文件 | 允许改动范围 | 禁止顺手改动 |
| :--- | :--- | :--- |
| `item/ZoneWandItem.java` | 仅增加“蓝图扫描 / 选址”模式切换分支 | 不破坏 B2-A 禁入区模式逻辑 |
| `client/camera/FreeZoneCameraController.java` | 仅新增蓝图锚点平移、90° 旋转、镜像回调接口 | 不将蓝图业务写死进通用相机控制器 |
| `entity/GiantessDummyEntity.java` | 仅挂载轻量的当前施工任务执行钩子与簇中心 IK 目标请求 | 禁止将扫描/扣料/规划算法内联进实体类 |
| `Config.java` | 仅新增 `buildBlocksPerTick`、`maxBlueprintVolume`、`maxActiveBuildJobsPerPlayer` | 不改动既有破坏与踩踏配置项 |

### 3.3 联机权限与配额

* `Config.java` 预留项：`buildBlocksPerTick`（单维度/单任务每 tick 放块上限）、`maxBlueprintVolume`（单蓝图最大体积，防超大选区卡死内存）、`maxActiveBuildJobsPerPlayer`（每名玩家最大并发施工任务数）。
* **权限校验（`BlueprintPackets`）**：生存模式下仅可指派自己**已认领**的巨娘施工，且只能绑定自己有权限访问的容器；OP（`player.hasPermissions(2)`）或创造模式可管理全局任务并跳过材料扣除。

---

## 四、分步实施顺序与验收标准

### 4.1 推荐提交顺序（4 个小步骤）

1. **Step 1 — 格式适配与规划器**：新建 `BlueprintFormatAdapter`、`NbtStructureAdapter`、`BlueprintPlacementPlanner`（两轮排序 + 分层分簇）及最小扫描命令验证。
2. **Step 2 — 持久化与执行引擎**：新建 `BlueprintBuildJob`、`BlueprintJobSavedData`、`BlueprintBuildExecutor`（分帧预算、`IItemHandler` 扣料、防刷物 NBT 剥离）。
3. **Step 3 — 网络、幽灵预览与 UI**：新建 `BlueprintPackets`、`ClientBlueprintStore`、`BlueprintGhostRenderer`、`GiantessBlueprintScreen`，扩展 `ZoneWandItem` 与 `FreeZoneCameraController` 选址/旋转/镜像回调。
4. **Step 4 — 实体动作与 IK 联调**：接入 `GiantessDummyEntity` 走近“细看”扫描、B1 `GiantessActionPlayer` 施工基座与 `GiantessKinematics.solveArm2BoneIK()` 簇中心引导。

### 4.2 实机验收硬指标（5 条）

1. **附着件完整复刻**：包含火把、门、活板门、梯子与床等附着/多格方块的房屋能够两轮完整复刻，无提前掉落或半扇门问题。
2. **防刷物安全校验**：生存模式下复刻装满贵重物品的箱子/潜影盒/熔炉时，成品仅为空容器外壳，不会复制原容器物品或危险命令数据。
3. **性能与动作平滑**：数千格大型建筑施工期间服务端 TPS 稳定（受 `buildBlocksPerTick` 限流）；巨娘按簇站定连续放块，无逐格甩臂抽搐或频繁原地打转。
4. **断点续建**：施工中途手动暂停、切走巨娘互动、缺料等待或重启存档/服务器后，任务进度完整保留并能从断点继续完成。
5. **3D 选址与禁区联动**：复用 `FreeZoneCameraController` 可准确调整锚点、90° 旋转与镜像预览，幽灵方块正确区分“待放置 / 冲突 / 已就绪”，与 `HARD` 禁入区重叠时正确提示。

### 4.3 给执行代理的注意事项

* 每次改动仅限对应步骤文件范围，不要修改 `GiantessDestructionEngine.java` 既有破坏逻辑（只借鉴其分帧预算思路）。
* 默认不要运行 `gradlew build` / `compileJava`，完成后按 `AGENTS.md` 汇报改动文件与待实机验证项，等待用户明确指示。
* 新增玩家提示与 UI 文本同步补齐 `src/main/resources/assets/gtsandbox/lang/zh_cn.json` 与 `en_us.json`。