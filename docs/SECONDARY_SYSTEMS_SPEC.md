# 外围核心系统工程规格书：情感护栏、女巫协议、声学空间、不死机制、物理化破坏与四轴性格姿态

* **适用仓库**：`GTSandbox`（Minecraft `1.20.1` / Forge `47.4.32` / Java `17` / Official Mojang Mappings / GeckoLib `4.8.4`）
* **根包名**：`work.wstudio.gtsandbox`
* **文档定位**：可直接交给执行代理落地的最小侵入技术规格（Chinese-first，与 `BLOCK1_ACTION_POSE_SPEC.md`、`BLOCK2A_NOGO_ZONES_SPEC.md`、`BLOCK2B_BLUEPRINT_BUILD_SPEC.md`、`ADDON_A_VS2_CREATE_SPEC.md`、`ADDON_B_TITAN_SCALE_SPEC.md` 风格一致）
* **本期范围**：
  * **包含**：
    1. 女巫删档红字警告彩蛋（防造物主橡皮擦）
    2. 「女巫协议」（Witch's Pact）其他巨娘召唤机制
    3. 声音触发接线与体型驱动声学空间感
    4. 血条清空不死倒地 / 应急缩水机制
    5. 物理化破坏引擎升级（动能 + 压强 + 硬度 + 预算削减）
    6. 四轴性格姿态参数（收放 / 轻重 / 节奏 / 仪态）
    7. 存量卫生清理项
  * **明确不含**：体变药剂最终命名与配方平衡（下一轮单独细聊）、《残破的魔法手记》全文案与终局剧情演出（后续单独规划）。
* **前置工程红线（源自 `AGENTS.md`）**：
  1. **双端隔离**：服务端与 `api.*` 类严禁引用 `net.minecraft.client.*`。
  2. **代码规范**：中文优先 Javadoc、注释、日志与玩家提示；使用 `LogUtils.getLogger()`（禁止 `System.out.println` / 空 `catch`）；`if` / `else` / `for` / `while` 强制加 `{}`；现代 Java 17 特性。
  3. **资产保护**：不覆盖 `assets/gtsandbox/{geo,animations,textures}/` 现有资源；复用 `gtsandbox:silver` 独立字体。
  4. **构建与提交规范**：默认**不要主动执行** Gradle 构建或编译命令（除非用户明确要求）；提交信息使用 `type(scope): 中文简述`。

---

## 一、女巫删档红字警告彩蛋（防造物主橡皮擦）

### 1.1 触发条件（必须同时满足）

1. 当前存档已锁定剧情进度：`storyLocked == true`（由存档 `SavedData` 持久化标记，仅在玩家开启并推进主线剧情后置为 `true`）；
2. 目标实体为剧情绑定主角沙林：`isStoryProtagonist == true`（实体 NBT 独立布尔标记，与模型 ID 解耦）；
3. 当前操作为创造终端（`GiantessControllerItem`）触发的删除该实体动作（`ModNetwork.ACTION_DELETE = 13`）。

> **豁免边界**：非剧情存档、普通创造模式自行放置的其他巨娘（包括额外生成的沙林外观模型）均**完全不受影响**，可正常删除。

### 1.2 UI 表现与文案参考

* **删除按钮预警告**：在 `client/gui/GiantessControlScreen.java` 中，当选中目标满足 `storyLocked && isStoryProtagonist` 时，删除按钮旁/提示区显示震慑红字（参考：`「……别碰她。」`）。
* **强点全屏/浮层警告**：若玩家仍强行点击删除，弹出居中高对比红字警告浮层（参考）：

  > *「既然亲手翻开手记、答应陪她走下去，就别拿造物主的橡皮擦干这种龌龊事。——某个不在小屋里的女巫」*

### 1.3 服务端硬拦截

* 在 `network/ModNetwork.java` 处理 `ACTION_DELETE`（第 77 行常量对应分支）时执行**双端一致性校验**：若目标满足 `storyLocked && isStoryProtagonist`，直接拦截删除并返回拒绝提示。
* 仅在 `Config.java` 预留默认关闭的显式开发调试开关（如 `allowDebugDeleteStoryProtagonist = false`），供开发与测试环境重置存档使用。

---

## 二、「女巫协议」（Witch's Pact）其他巨娘召唤机制

### 2.1 设定与玩法定位

* 无需女巫本人现身；玩家在空地或炼药锅旁使用造价不菲的消耗性契约物品，激活轻量召唤仪式（粒子环 + 音效），打开选择面板从已注册的模型 / 性格列表中择一唤出新巨娘，凸显个体珍贵性。

### 2.2 生态对接与预留边界

* **复用现有扩展包体系**：对接 `GtsandboxAddonMeta`、`GtsandboxAddonEvents.RegisterModelsEvent` 与 `RegisterDialogueSetsEvent`（见 `docs/ADDON_API.md`），允许 Forge 附属 Mod 为自有角色注册协议条目与专属召唤条件。
* **预留双端安全接口（`api/pact/`）**：
  * `PactSummonEntry`（record：`entryId`、`modelId`、`displayName`、`defaultPersonalityAxes`、`dialogueSetId`、`soundSetId`）；
  * `PactRecipe`（契约配方/条件描述接口，本期仅定义结构与默认空实现）。
* **待细化项**：具体稀有消耗材料与合成数值留待下一轮道具平衡阶段敲定。

---

## 三、声音触发接线与体型驱动声学空间感

### 3.1 内容层接线（轻量起步）

当前 `api/dialogue/GiantessDialogueTrigger.java` 共定义 **13 个**触发时机，`entity/GiantessDummyEntity.java` 已接入 **7 个**（`FOLLOW_STOP`、`FOLLOW_START`、`GRAB_HOLD`、`PLACE_SHOULDER`、`PLACE_DOWN`、`STOMP_ATTACK`/`PALM_SLAM`、`THROW_LAUNCH`）。

* **补齐剩余未接线触发器**：
  * `VISION_SPOTTED`（视锥首次发现目标）
  * `VISION_LOST`（目标脱离视锥）
  * `PICKUP_SINGLE`（单手抓起）
  * `THROW_PREPARE`（蓄力投掷瞄准）
  * `POSTURE_CHANGE`（切换生活姿态）
* 为默认主角沙林预留短情绪反应音效槽位（对接 `GiantessSoundSlot` / `GiantessSoundSet`），本期不强行制作大型社区语音包。

### 3.2 声学物理层（独立于具体音效内容）

在 `api/sound/GiantessSoundResolver.java` 及客户端音频播放层增加随 `scale` 与距离动态计算的声学调节：

1. **轻微降调与拉长（Pitch）**：按体型对数曲线做克制降调，保留少女声线辨识度，避免巨化后失真成怪兽低吼。
2. **远距低通闷响（Low-pass / 衰减）**：高频随距离更快衰减，低频共鸣传播更远，增强空气吸收质感。
3. **多拍延迟回音（Echo / Reverb）**：当 `scale > 20x` 时随尺度渐强，产生 **1\~2 拍衰减回音**；优先采用轻量纯软件多段延迟回放（兼容所有声卡驱动），OpenAL `EXT_EFX` 仅作可选增强或自动兜底降级。

---

## 四、血条清空不死机制（重个体珍贵性与情感）

采用**克制版组合方案**，巨娘实体**绝不死亡、绝不掉落物品、绝不永久消失**：

1. **普通归零 → `INCAPACITATED` 倒地休眠态**
   * 当生命值降至 `<= 0`（非持续致命环境伤害）时，钳制在最小存活血量并进入 `INCAPACITATED` 状态；
   * **冻结行为**：暂停宏观寻路、主动行动与攻击；通过 B1 `GiantessActionPlayer` 切入无力倒下 / 蜷缩喘息姿态（保留 `GiantessObbRig` 碰撞盒防穿模）；
   * **恢复途径**：喂食甜食、使用治疗药水，或随时间自然缓慢恢复生命后重新起身。
2. **持续致命环境伤害（岩浆 / 虚空等）→ 应急缩水续命**
   * 处于致命环境持续扣血时，消耗部分体型能量转为临时护盾与缓释恢复；
   * **硬保底**：应急缩水严格停在 **`GiantessDummyEntity.MIN_SCALE = 1.5F`**，不再继续扣死或销毁实体；
   * **与 Addon A `LOCK_SCALE` 联动**：若实体当前佩戴了 `RING_WRAP` 环抱构造并触发保护（缩水通常允许，若外部扩展包阻止变小则遵循 `ValidateScaleChangeEvent`），仅维持当前安全态并提示玩家。

---

## 五、物理化破坏系统升级（`world/GiantessDestructionEngine.java`）

在既有分帧预算队列与建筑保护基础上，将固定数值破坏规则升级为轻量化物理模型：

### 5.1 破坏力（进攻方）

* **动能估算**：`K ∝ mass(scale³) × speed²`（自然区分轻走、慢踩、冲刺、高空重坠与掌拍）；
* **接触压强修正**：`P = Force / contactArea`（接触面积越小压强越高——脚尖/拳掌比趴下整身压地更容易击碎硬质方块）。

### 5.2 抵抗力与三档材质响应（防守方）

结合方块硬度 / 抗爆度划分为三档响应：

1. **脆碎类**（玻璃、冰、木板等）：达到阈值直接粉碎/掉落碎屑；
2. **压陷类**（泥土、草方块、沙子等）：优先压出轮廓脚印与边缘隆起；
3. **裂纹阻挡类**（石材、深板岩、黑曜石等）：单次不足以击穿时先积累表面裂纹进度，多次重击累计达标后再破碎。

### 5.3 剩余预算削减与保护红线

* **剩余预算削减**：每次足/肢接触按当前动能初始化破坏预算；每破坏/压陷一格扣除对应抵抗值，**预算耗尽立即停止**（防止高体型像割草机一样无限穿地）。
* **最高优先级保护红线**：始终优先尊重 **B2-A `GiantessNoGoZoneService`** 的 `protectDestruction` 与既有 **`isProtectedWithContext()`（`GiantessDestructionEngine.java` 行 2912）** 人工建筑保护。

---

## 六、四轴性格姿态参数

将“所有巨娘共用同一套机械动作”解耦为 **4 个正交浮点旋钮**（建议归一化至 `0.0 ~ 1.0`，默认值 `0.5` 对齐现有标准手感），直接注入 `entity/GiantessMotion.java` 与 B1 `entity/GiantessActionPlayer.java` Layer 0/1：

| 轴向 | 参数名 | 低值 (`0.0`) 表现 | 高值 (`1.0`) 表现 |
| :--- | :--- | :--- | :--- |
| **收放** | `openness` | 收敛内收、占地小（腼腆 / 拘谨） | 狂放舒展、抬手高（活力 / 自信） |
| **轻重** | `weight` | 轻盈温柔、轻落脚、少震动 | 沉重狠劲、重踏、强冲击反馈 |
| **节奏** | `tempo` | 慵懒拖曳（温柔 / 巨物沉重感） | 利落果断（元气 / 敏捷感） |
| **仪态** | `poise` | 松弛随性、微驼歪头（打杂少女 / 随意） | 挺拔内敛、步小稳当（大小姐 / 克制） |

* **数据来源优先级**：实体 NBT 覆盖 / 终端滑块实时调节 > `PactSummonEntry` / 扩展包模型默认值 > 全局默认 `0.5`。
* **调试入口**：支持在控制终端或 B1 `GiantessPoseStudioScreen` 中提供 4 条独立滑块实时预览差异。

---

## 七、存量卫生清理、分步实施与验收标准

### 7.1 存量卫生清理清单（独立小 commit）

1. **`network/ModNetwork.java` 第 592–605 行**：为非生存模式下的全局规则修改（`ACTION_TOGGLE_THROW_FALL_DAMAGE`、`handleStompRuleAction`、`handleSandboxRuleAction`）补齐 `player.hasPermissions(2)` OP 权限校验。
2. **`Gtsandbox.java`**：移除 Forge 模板残留注册（`EXAMPLE_BLOCK`、`EXAMPLE_BLOCK_ITEM`、`EXAMPLE_ITEM`、`EXAMPLE_TAB`）及对应无用资源引用。
3. **`README.md`**：将过期缩放范围 `2x ~ 60x` 更新为实机范围 `1.5x ~ 500x`，并补齐 `survival_controller` 说明。

### 7.2 推荐实施顺序（5 个小步骤）

1. **Step 1 — 存量卫生清理**：OP 权限补齐、模板残留清理、`README.md` 同步。
2. **Step 2 — 声音触发接线与声学空间层**：补齐 5 个未接线 `GiantessDialogueTrigger` 与 `GiantessSoundResolver` 降调/低通/回音。
3. **Step 3 — 情感护栏与不死机制**：女巫删档红字拦截（含 `storyLocked` / `isStoryProtagonist`）、`INCAPACITATED` 倒地休眠与 `1.5x` 应急缩水保底。
4. **Step 4 — 物理化破坏升级与四轴性格参数**：动能/压强/三档材质/预算削减接入 `GiantessDestructionEngine`；四轴参数注入 `GiantessMotion` / `GiantessActionPlayer`。
5. **Step 5 — 「女巫协议」接口骨架**：新建 `api/pact/*` 契约数据结构与仪式入口，等待下一轮道具策划敲定稀有配方。

### 7.3 实机验收硬指标（6 条）

1. **女巫警告拦截**：在 `storyLocked == true` 存档中，创造终端选中 `isStoryProtagonist == true` 的沙林时显示红字预警告，强点触发全屏/浮层警告且服务端拒绝删除。
2. **非剧情不受影响**：非剧情存档或普通自放的其他巨娘（含额外沙林外观）可正常删除，无警告拦截。
3. **声音接线与大体型回音**：视锥发现/丢失、单手抓起、投掷瞄准与姿态切换均能触发对应槽位；`scale > 20x` 时远距离脚步与反应带明显降调、低通闷响与 1\~2 拍衰减回音。
4. **不死倒地与 `1.5x` 保底**：巨娘 HP 归零后进入 `INCAPACITATED` 倒地喘息不死亡不消失，喂甜食/治疗可起身；持续岩浆/虚空伤害下应急缩水稳停在 `1.5x`（`MIN_SCALE`）不再致死。
5. **物理化破坏不穿地**：重踏玻璃/泥土/石材分别呈现脆碎、压陷脚印、裂纹阻挡三档反馈，且动能预算耗尽即停，绝不无限穿透深层岩石，且尊重 B2-A 禁入区与建筑保护。
6. **四轴性格差异肉眼可见**：在终端/Pose Studio 拖动四轴滑块，可清晰拉开“高收放+轻盈+利落”与“收敛+沉重+慵懒”的行走与姿态差异。