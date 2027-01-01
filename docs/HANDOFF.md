# GTSandbox — 项目进度与交接总览（Handoff Guide）

> **用途**：本文件汇总 `GTSandbox` 截至 **`bcc330a`（2027-01-01）** 的全部工程进展、代码结构、实机环境配置、已拍板的世界观/角色/美术建模规范及待办排期，方便协作者（**Aux** / **WR**）或新开 AI 会话在数分钟内无损接手推进。
>
> **关联文档**：
> - 工程红线与代码/提交规范：[`AGENTS.md`](../AGENTS.md)
> - 世界观、玩法与 P1~P4 详细设计：[`docs/DESIGN.md`](DESIGN.md)
> - 分阶段开发进度清单：[`TODO.md`](../TODO.md)
> - 玩家向说明与协议：[`README.md`](../README.md)
> - 主角「沙林」已拍板三视图参考：[`docs/assets/shalin_concept_orig3.jpg`](assets/shalin_concept_orig3.jpg)

---

## 1. 项目基础信息与当前基线

| 项 | 当前值 |
| :--- | :--- |
| **仓库地址** | `https://github.com/captain-wangrun-cn/GTSandbox`（默认分支 `master`） |
| **基线提交** | `bcc330a`（已同步 WR 最新更新，工作区干净） |
| **协作者分工** | **Aux**（GitHub: `AugusMice`，MC 开发端名 `Aux` — 策划/美术/联调/AI 协作开发）<br/>**WR**（GitHub: `captain-wangrun-cn` / `WStudio` — 核心程序/模型/动画/联机服务器） |
| **运行平台** | Minecraft `1.20.1` · Forge `47.4.32`（`[47,)`）· Java `17` · Official Mojang Mappings（`official`） |
| **核心前置** | GeckoLib 4（`4.8.4`）· Mixin `0.8.5` |
| **Mod ID / 包名** | `gtsandbox` / `work.wstudio.gtsandbox`（主类 `Gtsandbox.java`，配置 `Config.java`） |
| **开源协议** | `LicenseRef-MITNC-1.1`（MIT + No Capture License，Copyright © 2026 WStudio） |
| **当前阶段** | **P1 核心全部完成并完成多人服务器实测** → 正式推进 **P2（沙林 YSM 模型落地 + 生存与叙事闭环）** |

---

## 2. 本地开发环境与一键启动说明

### 2.1 启动开发客户端

- `build.gradle` 已支持通过 `-PmcUsername=<玩家名>` 或环境变量 `MC_USERNAME` 传入开发端 `--username`（Aux 联机测试统一使用 **`Aux`**）。
- **命令行启动（Windows PowerShell 5.1）**：
  ```powershell
  $env:JAVA_HOME = 'C:\Users\lenovo\.jdks\jdk-17.0.21.1+2'
  $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
  $env:MC_USERNAME = 'Aux'
  Set-Location 'C:\Users\lenovo\.gemini\antigravity\scratch\GTSandbox'
  & "$env:USERPROFILE\.gradle\local-gradle-8.8\gradle-8.8\bin\gradle.bat" runClient -PmcUsername=Aux --no-daemon --offline
  ```
- **桌面一键启动（本机便捷配置，已忽略出 Git）**：
  - 桌面快捷方式：`GTSandbox MC.lnk`
  - 实际启动脚本：`run/launch_gtsandbox_mc.cmd`（`run/` 目录在 `.gitignore` 中，不污染仓库；如需指定其他玩家名可传参，默认 `Aux`）。

### 2.2 协作与构建约定（务必要遵守）

1. **禁止未经要求主动编译**：遵循 [`AGENTS.md`](../AGENTS.md)，默认**不要主动运行** `gradle build` / `compileJava`，仅在用户明确要求编译或启动 `runClient` 时执行。
2. **Git 同步与提交**：
   - 推送前先执行 `git pull --rebase origin master` 再 `git push origin master`；
   - 若遇 GitHub 连通问题，可使用本地代理 `127.0.0.1:7891` 或开启 TUN；
   - 提交信息遵循 `type(scope): 中文简述`，支持多行分条（每独立变更占一行，末尾无句号）。
3. **代码红线**：
   - 严格使用 Official Mojang Mappings，严禁在非 `client/` 包中引用 `net.minecraft.client.*`；
   - 严禁每帧 `setBlock` 模拟躯体碰撞，碰撞/受击/攀爬/随动统一走 `physics/` 的 3D OBB 引擎；
   - `gtsandbox:silver` 图标字体码位严格分区：`U+E100..E1FF` 键帽、`U+E200..E2FF` UI 图标、新图集从 `U+E300` 顺延，混排后用 `SilverKeyIcons.text(...)` 切回默认字体。

---

## 3. 已完成功能总览（Phase 0 ~ P1 + 最新联调，截至 `bcc330a`）

### 3.1 躯体物理、碰撞与玩家攀爬
- **骨骼驱动 3D 旋转 OBB 统一引擎**（`GiantessObbRig` / `GiantessObbCollisionManager` / `OrientedBox`）：
  - 覆盖全身碰撞、箭矢与准星受击射线（`ProjectileUtilObbMixin`、`ServerInteractObbMixin`）、`F3+B` 调试线框与实体/寻路避障（`EntityObbCollisionMixin`、`WalkNodeEvaluatorObbMixin`）。
  - 烘焙模型支持**子骨局部曲面预聚类**，同步上限提升至 128 块（`d0c4382`），解决侧胸、马丁靴等复杂曲面碰撞缺失。
- **站立随动（Delta Sync）与防抖保护**：站在头顶、肩部、掌心或坐姿大腿上时随动作同步平移；玩家踩在头顶时放缓/抑制大幅转头防止甩落。
- **全身攀爬系统**（`GiantessBodyClimbManager` / `BodyClimbStateRegistry` / `HumanoidModelClimbMixin`）：
  - 靠近躯体**双击空格**起攀，支持第三人称攀爬肢体动画、顶沿翻越防回弹、放宽起攀探测并防止腰带凸缘误判登顶断攀（`ce3297e`）。

### 3.2 运动学、步态、重心与 `1.5x ~ 500x` 超巨型寻路
- **双脚分立程序化步态与 3D 2-Bone Leg IK**（`BipedalGaitController` / `GiantessKinematics` / `GiantessClientPoseSmoother`）：
  - **重心主导双腿（Body-First CoM Stabilization）**：顺高低台阶/断面行走时上半身保持平稳，高侧腿屈膝吸收落差。
  - **双脚防穿模 + 单脚发力回身 + 3D 脚踝贴地**：可选 `LEFT_FOOT` / `RIGHT_FOOT` 独立脚骨贴地补偿、最小脚距约束、单脚踩实带动躯干自然转身、骨盆最大腿长钳位。
  - **全关节与转身重型惯性**：全身关节二阶弹簧阻尼 + 按体型缩放的转头/转身惯性；仅陡坡或重心侧偏时展臂配重，平地放松轻快步行。
  - **双模式奔跑状态机**：日常默认 `AUTO`（平缓中远距轻快直立小跑），`/gtsandbox rush` 或指令触发压迫感大步奔袭（`STRIDE_RUN`）。
- **宏观粗网格 A\* 寻路 & 双手撑地攀岩脱困**（`GiantessMacroLocomotion` / `GiantessClimbController` / `ColossalTerrainSampler`）：
  - 支持 **`1.5x ~ 500x`（约 3 格 ～ 1000 格破云泰坦高）**，区块级高速地形采样，窄裂隙/浅海直接跨步涉水，大体型自然跨过树林植被不卡树。
  - 仅在真峭壁/深坑且双掌可承托时触发双手撑地攀岩脱困，避免矮坡误触。
- **超巨型视听与远景剪影**（`ColossalRenderHelper` / `GameRendererColossalMixin` / `GiantessHorizonTracker` / `GiantessHorizonRenderer`）：
  - 动态拉大渲染远平面防切头、高空光照保底、按体型最高 `6000` 格地平线远景剪影与小角平滑淡出；脚步声传播半径与低沉音效随体型缩放（`/gtsandbox sound`）。
- **五种生活姿态与重编动作**（`GiantessPostureController` / `GiantessIdlePose` / `GiantessShowcase`）：
  - 站立 / 坐下（悬崖边自动垂腿荡脚）/ 单膝俯身 / 趴下休息 / 蜷缩睡觉；`64484ad` 重编了全套实体与模型库 6 演示动作及发丝/衣摆物理过渡。

### 3.3 视觉感知、实体避让、动能破坏与定点踩拍
- **真实头骨视锥视觉系统**（`GiantessVisionSystem` / `GiantessVisionDebugRenderer`）：基于 `head` 真实朝向的梯台扇面视野 + LOS 方块遮挡检测 + 短期目标记忆 + 脚下预警。
- **落脚点预判与实体避让**（`FootstepSafetyAvoidance`）：与视觉系统联动，支持 `谨慎避让 / 仅避友方 / 无意识放开` 三档模式。
- **统一动能-硬度破坏与踩踏物理**（`StompImpactPhysics` / `GiantessDestructionEngine` / `GiantessStompFeedback` / `StompDamageRules`）：
  - `59d0b32` 接入统一动能与方块硬度/抗爆性物理模型，驱动「完全击碎 → 压裂降级 → 硬度阻挡」三级反馈、逐层能量衰减、连踩疲劳弱化与真实撞击速度传递。
  - 支持 5 级破坏开关（`OFF / SOFT / FOOTPRINT / COLLAPSE / CATACLYSM`）、默认严格人工建筑保护、TPS 预算队列、脚掌旋转 OBB 轮廓压痕与全身 OBB 扫掠/落座/攀爬/重坠破坏。
  - 分类踩踏伤害开关（主人 / 友方 / 中立 / 敌对 / 其他玩家）与全局伤害倍率持久化。
- **定点踩踏、连续踩扁与俯身掌拍**（`GiantessDirectedAttackController` / `GiantessStompPreviewRenderer` / `GiantessPointSelectController`）：
  - 选点预览支持**滚轮旋转脚掌/手掌朝向**（`00046ef`），默认强力破坏或跟随全局破坏配置。

### 3.4 交互体验：抓捧放丢、白色极简轮盘与双控制器
- **双手捧起 vs 右手单手抓起解耦**（`ce3297e` / `c0b9b0d` / `e586ffc` / `bcc330a`）：
  - 双手捧起形成闭合可行走掌心平台；右手单手抓起自动定位至掌部 OBB 前顶面并自然垂下左臂；第一人称近距半透明淡化防遮挡。
  - 支持两种握持切换、**双击 Shift 轻盈跳下**、抓握期间安全兼容执行踩踏/掌拍/移动/姿态不掉落、**抓握状态 NBT 持久化**（防保存重进高空坠落）。
  - 精准“放到”（白色圆环 + 细光柱，支持地面与巨娘全身部位直接放置，修复树冠/山体埋地并保障零摔伤）与“丢到”（右手方向瞄准 + 3D 白色抛物线 + 三档挥臂/抡臂蓄力投掷 + 巨型弹道曲线）。
- **近距双击右键极简白色多级轮盘**（`GiantessCloseCommController` / `GiantessRadialMenuScreen`）：
  - 支持鼠标划选、方向键、数字键，中心常驻返回图标，覆盖互动、移动、姿态、踩拍、音量等完整菜单，已阻止长按右键或状态重置误触（`bcc330a`）。
- **双控制器拆分 & 四页控制终端 & 统一 HUD 提示卡**：
  - `gtsandbox:giantess_controller`（创造控制终端，四页：`主页 / 数值 / 踩踏 / 设置` + 远距未加载花名册 + 主人绑定 + 3D 预览）
  - `gtsandbox:survival_controller`（契约控制器，半魔半工初版，仅控已认领伙伴，屏蔽传送/改体型/换模/删实体/全局规则）
  - 接入 `gtsandbox:silver` 自定义图标字体与自绘键帽/UI 图标（`SilverKeyIcons` / `UiIcons` / `KeyHintHudCard`），捧起/抓起 HUD 提示卡实时显示控制器当前绑定的快捷操作（`bcc330a`）。
- **6 国语言国际化**（`773b9cc`）：已覆盖 `zh_cn`、`en_us`、`ja_jp`、`ko_kr`、`es_es`、`ru_ru`。

### 3.5 内置模型包自动释放、纯数据模型包、扩展包与 3D 模型库
- **主模组硬编码仅保留 1 套兜底模型**：`dummy`（体素白模，标准 32px 原生 14 骨，存于 `assets/gtsandbox/`）。
- **全部官方人物均拆分为随 `.jar` 自动释放的内置模型包**（`src/main/resources/default_model_packs/` + `DefaultModelPackExtractor`）：
  1. `anime_pack/`：秦弦（`pack:anime/anime`，旧存档别名 `anime`）
  2. `shalin_pack/`：沙林素体测试版（`pack:shalin/shalin`，旧存档别名 `shalin`）
  3. `aileen_pack/`：艾琳双模型（`pack:aileen/coat` / `pack:aileen/nocoat`，WR 制作，旧存档别名 `aileen_coat` / `aileen_nocoat`）
  - 启动或重载时若 `data/gtsandbox/models/<folder>/`（及同名 `.zip`）不存在则自动复制释放，已存在绝不覆盖玩家本地修改；仅官方 `index.json` 白名单内的 `packId` 标记为 `ModelSource.BUILTIN`（绿色「内置」）。
- **3D 角色模型库界面**（`GiantessModelGalleryScreen`）：升级为 **`全部 / 内置 / 模型包 / 扩展包`** 四档精确筛选（按 `ModelSource`），已适配高 GUI 缩放与小窗口（`07d2ee2`）。
- **纯数据模型包（管模型/资产）与扩展包（管逻辑/玩法）双轨体系**：
  - **模型包**（`modelpack/` / `ModelPackRenderProvider`，详见 [`docs/MODEL_PACK_SPEC.md`](MODEL_PACK_SPEC.md)）：扫描 `<游戏目录>/data/gtsandbox/models/` 下的文件夹与 `.zip`，零代码、可热重载，支持 `modelpack.json`（含 `dialogues/*.json`、`sounds/*.json`、`aliases`）及**开源（明文）YSM 文件夹 / `.zip` 自动适配**（`OpenYsmPackAdapter`，双端拒收 `YSGP` 加密文件）；联机默认宽松回退（`Config.strictModelPacks = false`）。
  - **扩展包**（`api/` / `client/api/` / `AddonSyncManager`，详见 [`docs/ADDON_API.md`](ADDON_API.md)）：Forge 附属 `.jar` 放于 `mods/`，专管新逻辑/事件/触发器/音效事件/联动，联机严格服务器权威校验（旧模型注册 API 仅保留作兼容与自定义渲染用途）。
  - 指令 `/gtsaddons list|check|reload|mods|packs|inspect <模型ID>`。

---

## 4. 代码目录速查（`src/main/java/work/wstudio/gtsandbox/`）

| 包 / 文件 | 核心职责 |
| :--- | :--- |
| `Gtsandbox.java` / `Config.java` / `registry/ModEntities.java` | 模组入口、物品/创造栏/实体注册、`ForgeConfigSpec` 全部可调参数 |
| `entity/` | `GiantessDummyEntity`（主实体核心）、`BipedalGaitController`（双脚步态与重心）、`GiantessKinematics`（正向/逆向运动学）、`GiantessMacroLocomotion`（宏观 A\* 寻路）、`GiantessClimbController`（双手攀岩脱困）、`GiantessPostureController` / `GiantessIdlePose` / `GiantessShowcase`（姿态与演示动画）、`GiantessVisionSystem`（头骨视锥视觉）、`FootstepSafetyAvoidance`（落脚避让）、`GiantessDirectedAttackController`（定点踩拍）、`ColossalTerrainSampler`（500x 高速采样）、`GiantessClientPoseSmoother`（客户端平滑） |
| `physics/` | `GiantessObbRig`、`GiantessObbCollisionManager`、`OrientedBox`、`GiantessPhysicsEvents`、`BodyClimbStateRegistry` |
| `world/` | `StompImpactPhysics`（动能/硬度物理模型）、`GiantessDestructionEngine`（分帧破坏队列与脚印/全身压痕）、`GiantessStompFeedback`（音效/粒子/震屏）、`StompDamageRules`（分类伤害）、`GiantessHorizonTracker`（远距剪影追踪）、`GiantessRegistrySavedData`（全球花名册持久化） |
| `model/` & `modelpack/` | 双端安全模型目录与纯数据模型包加载：`GiantessModelCatalog`、`GiantessModelDescriptor`（含 `ModelSource`）、`GiantessBoneSlot`、`GiantessRigProportions`、`ModelAlignmentMetrics`、`BakedBoneObb`；`ModelPackManifest`、`ModelPackContentReader`、`ModelPackRegistry`、`OpenYsmPackAdapter` |
| `client/` | 交互控制：`GiantessCloseCommController`（近距双击轮盘）、`GiantessHoldAimController`（掌心选点/投掷瞄准）、`GiantessPointSelectController`（定点踩拍选点与滚轮旋向）、`GiantessBodyClimbManager`（玩家攀爬）、`ClientPacketHandler` |
| `client/gui/` | `GiantessControlScreen`（四页终端）、`GiantessModelGalleryScreen`（3D 模型库）、`GiantessRadialMenuScreen`（白色极简轮盘）、`KeyHintHudCard`、`SilverKeyIcons`、`UiIcons`、`TerminalButton`、`TerminalSwitch` |
| `client/model/` & `client/modelpack/` | `GiantessDummyModel`、`GiantessRenderProvider`、`BuiltinRigModelProvider`（仅 `shalin`）、`ModelPackRenderProvider`（`data/gtsandbox/models/` 热加载与 `DynamicTexture`）、`BedrockGeoNormalizer`、`SkeletonBoneMapper`、`SkeletonRigProfile`、`BoneCollisionBaker` |
| `client/renderer/` & `client/horizon/` & `client/fx/` | `GiantessDummyRenderer`、`ColossalRenderHelper`、`GiantessGotoMarkerRenderer`、`GiantessStompPreviewRenderer`、`GiantessObbDebugRenderer`、`GiantessVisionDebugRenderer`、`GiantessHorizonRenderer`、`ClientHorizonStore`、`GiantessCameraShakeHandler` |
| `item/` & `command/` & `network/` | `GiantessControllerItem`、`SurvivalControllerItem`、`GiantessSpawnEggItem`；`ModCommands`（`/gtsandbox ...`）、`ClientModelCommands`（`/gtsaddons ...`）；`ModNetwork`、`GiantessSummary`、`S2CCameraShakePacket`、`S2CHorizonGiantsPacket`、`AddonNetworkPackets` |
| `mixin/` | `EntityObbCollisionMixin`、`EntityRenderDispatcherObbMixin`、`GameRendererColossalMixin`、`HumanoidModelClimbMixin`、`ProjectileUtilObbMixin`、`ServerInteractObbMixin`、`WalkNodeEvaluatorObbMixin` |

---

## 5. 默认主角「沙林（Shalin）」美术定稿与正宗 YSM 建模规范

### 5.1 角色设定与已拍板服装（Original Design 3）

- **参考原画**：[`docs/assets/shalin_concept_orig3.jpg`](assets/shalin_concept_orig3.jpg)（已由 Aux 拍板定稿，灵感借鉴娜兹玲式高辨识度极简轮廓但 100% 原创）。
- **基础人设**：
  - 名字暂定 **「沙林（Shalin）」**；原为附近村庄好奇心旺盛的打杂少女，帮沼泽女巫打杂时打翻整排陈年杂药骤然巨化并沾染鼠化副作用。
  - 性格：**短发俏皮、慌乱软萌、元气好奇**；中世纪类西幻朴素主仆观。
- **固定外貌锚点（不可随意改动）**：
  - **体型比例**：4.5~5 头身年轻娇小萝莉体态 + 适度丰盈二次元少女曲线；
  - **发与眼**：银灰蓬松短鲍勃 + 头顶俏皮小卷问号呆毛；浅天蓝大眼（软绵日式动漫风，忌写实/恐怖谷/欧美风）；
  - **鼠特征**：**极简立体「板耳」**（简洁无写实褶皱、无写实绒毛）、细长浅粉灰光滑鼠尾；
  - **禁忌项**：**初遇不戴任何耳坠**（传声耳坠为后期玩法道具）、**严格纯赤足露腿**（无鞋无袜）；
  - **Original Design 3 服装（两大极简视觉锚点）**：
    1. 极简淡雾白短袖迷你 A 字连衣裙，袖口与裙摆带利落深炭蓝滚边；
    2. 颈间侧系**深炭蓝三角领巾** + 腰间斜跨**暖焦糖色皮带与几何信封翻盖小腰包**（裙底配套极简纯白棉质安全短裤）。

### 5.2 正宗 YSM 极简素体建模红线（重要踩坑总结）

> **历史教训（务必避免重蹈覆辙）**：早期在 Blender 中曾尝试 472 个方块的多段解剖放样素体（含脸颊斜切、方块鼻子、24 边形圆盘耳、分指手掌、矢量渐变眼贴图），**已被 Aux 明确否决**——观感过于写实碎裂，违背主流 YSM 风格。

后续制作沙林素体与换装精模（无论在 Blender 还是 Blockbench 中），**必须严格遵循以下已拍板标准**：

1. **核心审美参照**：对照本地测试包 `run/data/gtsandbox/models/default/models/main.json` 与 `run/data/gtsandbox/models/wine_fox/01_taisho_maid/models/main.json` 的极简概括比例，总素体块数控制在 **55~95 个干净体块**，拒绝碎片化曲线放样。
2. **关键部位拍板规格**：
   - **头部**：单个干净 `7×7×7` 方块，绝不做脸颊斜切块、绝不做立体方块鼻子；
   - **胸部（已拍板）**：挂在 `Breast` 骨下，使用 **左右对称的 2 块略微前倾的干净体块**（既非一块平板，也非 12 段弧面切片），用克制体块表达丰盈少女曲线；
   - **板状鼠耳（已拍板）**：采用 **纯体素风 2~3 个干净体块拼成的圆润方盘**，契合 MC/YSM 风格（禁止 24 边形工业圆盘）；
   - **立体三层眼（已拍板）**：采用主流 YSM 内嵌 `1px` 深度的三层结构——`Left/RightEyelid`（眼皮遮罩）→ 可左右移动的 `Left/RightEyesBase`（眼白+虹膜基底）→ 微凸 `Left/RightPupil`（瞳孔/高光）+ `Left/RightEyebrow`，贴图走统一日式动漫像素/软赛璐璐风（`GiantessDummyModel` 已内置 `LeftEyelid/RightEyelid/LeftEyebrow/RightEyebrow` 复位支持）；
   - **躯干与四肢**：3 块简洁躯干（胸/腰/胯），单块上臂/前臂（不分指、不做独立拇指），单块大腿/小腿，`1~2` 块可爱赤足挂 `LeftFoot/RightFoot` 且底面严丝合缝贴地 `Y=0`；
   - **素体打底衣**：极简纯白棉质细肩带抹胸（带微小浅蓝蝴蝶结）+ 纯白棉质安全短裤。
3. **已验证的 Bedrock ↔ Blender 坐标/旋转换算公式**（若通过 Blender 5.3 + MCP 构建）：
   - 坐标映射：Bedrock `(bx, by, bz)`（`+X`=角色左，`+Y`=上，`-Z`=前）→ Blender `(X = bx/16, Y = bz/16, Z = by/16)`（角色朝 `-Y`）；
   - 旋转映射：Bedrock 欧拉角 `[rx, ry, rz]`（度）→ Blender `Euler((rad(rx), rad(rz), rad(ry)), 'XZY')`；
   - 动画链静息约束：`Tail1→2→3`、`Arm→ForeArm` 等父子链静息旋转保持 `[0, 0, 0]` 防累积错位；
   - Blender MCP 注意：**严禁调用** `bpy.ops.wm.read_factory_settings()`（会卸载 MCP 插件）；若做 Alpha 贴片，禁止对透明面执行 `recalc_face_normals()` 以防法线翻转。

> **当前状态**：Aux 已带着完整 YSM 极简素体规范与参考图另开新会话通过 Blender MCP 构建沙林素体；素体验收后，将叠加 **Original Design 3** 服装导出为 Bedrock `.geo.json` + `.png` + `.animation.json`，并接入 `GiantessModelCatalog` 成为默认/内置主角模型。

---

## 6. P2 ~ P4 待推进事项与未决项（交接清单）

### 6.1 P2 生存与叙事闭环（近期核心主线，执行顺序待 Aux 拍板）

1. **主角「沙林」3D 模型整合**：
   - 待新会话完成 YSM 极简素体 → 叠加 Original Design 3 服装与眨眼/发丝/鼠耳/鼠尾/脚踝动画 → 接入内置模型目录并实机验证 16 骨 IK 与 OBB 烘焙。
2. **佩戴式「传声耳坠」整合**：
   - 将现有 `SurvivalControllerItem`（契约控制器）演进为佩戴式传声耳坠（紫水晶 + 铜锭 + 红石 + 金粒），佩戴即可按专属热键呼出并**直接复用白色极简多级轮盘**；
   - **待定项**：具体佩戴槽位方案（背包被动生效 / 专属饰品位 / 可选 Curios 兼容）与默认热键。
3. **体变药剂「喝了我吧 / 吃了我吧」（原版炼药台 + 原版炼药锅）**：
   - 配方链已拍板：`粗制的药水 + 紫水晶碎片` → `不稳定原液` → `+糖/蜂蜜瓶` = **「喝了我吧」**（`-5x`，下限 `1.5x`）→ `+发酵蛛眼` = `巨化原液` → 倒入原版炼药锅 + 手持蛋糕右键浸取 = **「吃了我吧」**（`+5x`，常规上限 `50x`）；
   - `+龙息` 提纯浓缩版（`±50x`，突破至 `500x`）；
   - 玩家自食彩蛋：提示「你吃这个并没有什么效果」并回复饱食度（蛋糕管饱 / 药水调成甜口）；
   - **待定项**：`10x` 以下微调是否需要更细步长（如 `±1x` 或 `±2x`）。
4. **破顶女巫小屋与初遇认主（路线 C + 开场方案 A）**：
   - 自然生成破顶女巫小屋结构、女巫跑路字条、《残破的魔法手记》拾取、初遇默认 `10x` 沙林及甜食（蛋糕/曲奇/甜浆果）安抚认主流程；
   - 补齐近距自然沟通的大体型沉浸逻辑（“引起注意 → 她俯身捧起凑近听清 → 弹出轮盘/UI”）。
5. **《残破的魔法手记》（10+ 页长程解读解锁）**：
   - 初始仅读懂第 1 页，完成任务逐页解锁对应功能与配方（`Config` 预留 `bypassJournalLock` 开关兼容二周目/整合包）；
   - 含新旧纸张区分与终页红墨溶解动画；
   - **待定项**：由 Aux 先起草中段 10+ 页大纲与“她在偷学”伏笔台词，随后细化落地。
6. **原版成就树与夕阳山坡终局演出**：
   - 各玩法模块专项成就分支 + 主线炼药成就轴 **`[Eat me]` → `[Drink me]` → `[Love you]`**；
   - 终页任务：`50x` 宽容判定 + 发光移动光源药瓶「？？？」（`蛋糕 + 萤石粉 + 虞美人 + 金粒 + 蜂蜜瓶`）+ 夕阳山坡递药 → 她先喂玩家第一口 → **「很甜」**（回八成饱食度 + 持续治疗大爱心 + 幸运 + 村庄英雄）→ 揭秘自编终页 → 红墨褪去勾勒爱心与 `Love you` + 史诗成就音效同步触发。

### 6.2 P1 收尾与实机验收（中短期穿插）
- [ ] 多人服务器 & 单人实机全面验收 `bcc330a`（动作重编、内置/外置模型切换、`100x~500x` 极端体型站立碰撞、坡地落脚、双手捧起/单手抓起掌台承载、动能分级破坏与打击接触帧）。
- [ ] 创造终端修改全局物理/破坏规则补齐 OP 权限校验与多端界面同步。
- [ ] 视锥视觉事件接入表情/台词反馈；同步更新 [`README.md`](../README.md) 中过时的参数说明（如 `2x~60x` 已扩展至 `1.5x~500x`、内置模型已增至 4 套含艾琳双版）。

### 6.3 远期路线（P3 ~ P4）
- **P3 生态联动**：可编程动作排班 / 红石控制接口；可选前置 **Valkyrien Skies 2 (VS2)** 骨骼锚定船体桥接（支持在巨娘肩/背自由放置方块与 Create 机械动力装置，无 VS2 时降级轻量挂件）；可选 **CC:Tweaked** 外设 API。
- **P4 终极天穹奇观**：`1000x+` 行星/天穹级双层渲染物理实验（天空盒大气层投影 + 局部脚掌地面代理）。
- **多性格扩展预留**：若后续引入 2 号（雌小鬼有点坏）/ 3 号（长发腼腆）性格伙伴，需补充对应的出现与召唤方案。
