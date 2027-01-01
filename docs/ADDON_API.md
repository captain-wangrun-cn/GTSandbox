# GTSandbox 扩展包（Addon API）开发文档

本文档面向希望为 **GTSandbox** 制作角色、音效与台词扩展包的开发者，覆盖工程配置、双端事件 API、客户端渲染绑定、骨骼映射与 OBB 自动对齐、以及联机服务器权威校验机制。

- **适用版本**：Minecraft `1.20.1` / Forge `47.4.32`（`[47,)`） / Java `17` / Official Mojang Mappings
- **前置依赖**：`gtsandbox`（`1.0.0`）+ `geckolib`（`[4.4,)`）
- **当前扩展 API 版本**：`GtsandboxAddonMeta.CURRENT_API_VERSION = 1`
- **双端隔离原则**：`work.wstudio.gtsandbox.api.*` 双端安全；所有渲染与资源加载仅允许在 `Dist.CLIENT` 侧通过 `work.wstudio.gtsandbox.client.api.*` 注册。

> **扩展包（Addon）与模型包（Model Pack）的界限**：
> - **纯数据模型包（`data/gtsandbox/models/`）**：**专管角色与资产**——模型（`.geo.json`/`.png`/`.animation.json`）、骨骼对齐、静态台词文本与已注册音效槽位映射；零代码、可热重载、联机默认宽松回退。官方角色（秦弦 / 沙林 / 艾琳）已全部拆分为随 `.jar` 自动释放的官方内置模型包。详见 [`MODEL_PACK_SPEC.md`](MODEL_PACK_SPEC.md)。
> - **代码扩展包（本文档，`mods/` 下 Forge `.jar`）**：**专管逻辑与玩法**——事件挂载（`StompEntityEvent`）、自定义 `.ogg` `SoundEvent` 注册、新对话触发逻辑/分支 UI、AI/技能与外部模组联动，联机严格服务器权威。
> - 若某个内容同时需要「新玩法」和「新角色」，建议拆成一对发布：逻辑放 `mods/*.jar` 扩展包，角色放 `data/gtsandbox/models/` 模型包。下文 3.4 / 4.1 节的扩展包模型注册 API 仅保留作兼容与自定义代码渲染用途，普通角色模型请一律使用模型包。

---

## 一、 系统架构与运行规则

GTSandbox 扩展包以 **标准 Forge 附属 Mod（`.jar` 放于 `mods/` 目录）** 为载体，天然享有 Forge 的依赖排序、资源包挂载、`sounds.json` 与多语言 `lang/*.json` 合并能力。

### 1.1 服务器权威校验流程

```mermaid
sequenceDiagram
    participant S as 服务端 (GTSandbox)
    participant C as 客户端 (GTSandbox)
    Note over S,C: 启动阶段：双方通过 MinecraftForge.EVENT_BUS 注册各自本地扩展包
    C->>S: 玩家登录加入服务器
    S->>C: S2CAddonManifestPacket (服务端清单)
    Note over C: 立即禁用仅本机存在的扩展包，只激活双方共有集合
    C->>S: C2SAddonManifestAckPacket (缺失 / 版本不符 / 仅客户端)
    alt 存在缺失或版本不符
        S--xC: 直接提示差异列表并拒绝进入服务器（提示安装对应 .jar 到 mods/）
    else 仅存在客户端独有扩展包
        C->>C: 聊天栏提示已按服务器权威规则禁用
    end
```

### 1.2 核心规则

1. **单机 / 本地模式**：未收到服务端清单过滤时，激活本机已注册的全部扩展包。
2. **联机模式（服务器权威）**：
   - 客户端缺失或版本不匹配服务端已注册的扩展包时，服务端**直接提示差异并拒绝进入服务器**，引导玩家将对应版本 `.jar` 放入 `mods/` 目录后重启客户端。
   - 客户端额外安装了服务端没有的扩展包时，允许进入，但这些仅本机存在的扩展包会在联机世界中自动禁用。
   - 不提供运行时自动下载/热加载 `.jar`，避免安全风险与类加载污染。

---

## 二、 附属 Mod 工程配置

### 2.1 `mods.toml` 依赖声明

```toml
modLoader = "javafml"
loaderVersion = "[47,)"
license = "MIT"

[[mods]]
modId = "my_addon"
version = "1.0.0"
displayName = "示例角色扩展包"
authors = "AuthorName"
description = '''GTSandbox 示例扩展包：角色模型 + 音效 + 台词'''

[[dependencies.my_addon]]
modId = "forge"
mandatory = true
versionRange = "[47,)"
ordering = "NONE"
side = "BOTH"

[[dependencies.my_addon]]
modId = "minecraft"
mandatory = true
versionRange = "[1.20.1,1.21)"
ordering = "NONE"
side = "BOTH"

[[dependencies.my_addon]]
modId = "gtsandbox"
mandatory = true
versionRange = "[1.0,)"
ordering = "AFTER"
side = "BOTH"
```

> **注意版本号排序**：在 Maven/Forge 版本规范中，带 `-SNAPSHOT` 后缀的版本**小于**对应正式版（如 `1.0-SNAPSHOT < 1.0`）。当前主模组已为 `1.0.0`，扩展包依赖范围可直接填写 `"[1.0,)"`。

> 建议将 `gtsandbox` 的 `ordering` 设为 `AFTER`，并保证扩展包的 `modId` 与注册 `GtsandboxAddonMeta` 时传入的 `addonId` 保持一致。

### 2.2 `build.gradle` 开发依赖

在你的 ForgeGradle 1.20.1 工程中，将 GTSandbox 放入 `libs/` 或本地 Maven 引入：

```groovy
repositories {
    flatDir {
        dir 'libs'
    }
    maven {
        name = 'GeckoLib'
        url = 'https://dl.cloudsmith.io/public/geckolib3/geckolib/maven/'
        content {
            includeGroupByRegex("software\\.bernie.*")
            includeGroup("com.eliotlash.mclib")
        }
    }
}

dependencies {
    minecraft "net.minecraftforge:forge:1.20.1-47.4.32"
    implementation fg.deobf("software.bernie.geckolib:geckolib-forge-1.20.1:4.8.4")
    implementation fg.deobf("work.wstudio:gtsandbox-1.20.1:1.0.0")
}
```

> 实际 artifact 名称请以你本地打包出的 `.jar` 文件名为准。

### 2.3 推荐资源目录结构

```text
src/main/
├── java/com/example/myaddon/
│   ├── MyAddon.java                  # @Mod 入口，注册 SoundEvent 等
│   ├── MyAddonEvents.java            # 双端注册（meta / sound / dialogue / model）
│   └── client/
│       └── MyAddonClientEvents.java  # 仅客户端渲染绑定（Dist.CLIENT）
└── resources/
    ├── META-INF/mods.toml
    └── assets/my_addon/
        ├── geo/
        │   └── alice.geo.json        # Bedrock 1.8 ~ 1.21 几何模型
        ├── animations/
        │   └── alice.animation.json  # 可选 GeckoLib 动画
        ├── textures/entity/
        │   └── alice.png
        ├── sounds/
        │   ├── alice_step.ogg        # 单声道 .ogg，用于 3D 距离衰减
        │   └── alice_grab.ogg
        ├── sounds.json
        └── lang/
            ├── zh_cn.json
            └── en_us.json
```

---

## 三、 双端注册 API（`work.wstudio.gtsandbox.api.*`）

所有注册事件均通过 `MinecraftForge.EVENT_BUS` 在主模组 `FMLCommonSetupEvent` 阶段按以下顺序派发：

1. `GtsandboxAddonEvents.RegisterAddonsEvent`
2. `GtsandboxAddonEvents.RegisterSoundSetsEvent`
3. `GtsandboxAddonEvents.RegisterDialogueSetsEvent`
4. `GtsandboxAddonEvents.RegisterModelsEvent`

此外，主模组还会在服务端运行时派发踩踏命中事件 `GtsandboxAddonEvents.StompEntityEvent`（详见 3.5 节），供音效、血迹、击杀特效类扩展包挂载自定义反馈。

### 3.1 注册扩展包元信息（`RegisterAddonsEvent`）

```java
event.register(new GtsandboxAddonMeta(
        "my_addon",                 // addonId：建议与 mods.toml 的 modId 完全一致
        "示例角色扩展包",            // displayName
        "1.0.0",                    // version：参与联机版本比对
        "AuthorName",               // author
        "MIT",                      // license
        "包含爱丽丝角色模型、语音与台词" // description
));
```

- 构造函数自动填入 `apiVersion = GtsandboxAddonMeta.CURRENT_API_VERSION`（当前为 `1`）。
- 联机校验以 `addonId` 与 `version` 为准；请确保每次发布内容或接口变更时递增 `version`。

### 3.2 注册音效集（`RegisterSoundSetsEvent`）

使用 `GiantessSoundSet.builder(addonId, name)`，最终生成的 `soundSetId` 为 `"<addonId>:<name>"`。

```java
event.register(GiantessSoundSet.builder("my_addon", "alice_voice")
        // 完整参数：slot, soundEvent, volumeMultiplier, pitchMultiplier, keepFallbackLayer
        .override(GiantessSoundSlot.FOOTSTEP_LAND, MySounds.ALICE_STEP.get(), 1.0F, 0.95F, true)
        // 简写：默认音量/音高倍率 1.0，不叠加原版音层
        .override(GiantessSoundSlot.CLIMB_PLAYER_CLOTH, MySounds.ALICE_CLOTH.get())
        .build());
```

- `keepFallbackLayer = true` 时，会**同时**播放自定义音效与原版默认音层（适合保留重低音冲击感的同时叠加角色专属声响）。
- 未覆盖的槽位会自动回退至原版默认音效。

#### `GiantessSoundSlot` 完整槽位表

| 槽位 | 默认回退音效 | 触发时机 |
| --- | --- | --- |
| `FOOTSTEP_LAND` | `SoundEvents.RAVAGER_STEP` | 陆地步行 / 奔跑主脚步音（涉水时也会作为辅助层） |
| `FOOTSTEP_WATER` | `SoundEvents.GENERIC_SPLASH` | 涉水脚步主音 |
| `FOOTSTEP_SUB_BASS` | `SoundEvents.WARDEN_STEP`（落座为 `RAVAGER_STEP`） | 大体型、压迫奔跑、落座、重坠与定向重击的低频震响层 |
| `POSTURE_SETTLE` | 脚下方块步声 | 切换非站立姿态并落稳地面时 |
| `HEAVY_LANDING_LAND` | `SoundEvents.RAVAGER_STEP` | 高空坠落陆地重击 |
| `HEAVY_LANDING_WATER` | `SoundEvents.GENERIC_SPLASH` | 高空坠落水面重击 |
| `STOMP_IMPACT_LAND` | `SoundEvents.RAVAGER_STEP` | 定点重踏 / 连续踩扁 / 掌拍陆地命中 |
| `STOMP_IMPACT_WATER` | `SoundEvents.GENERIC_SPLASH` | 定点重踏 / 连续踩扁 / 掌拍水面命中 |
| `CLIMB_HAND` | 手部支撑方块步声 | 巨大娘双手撑地攀爬脱困时 |
| `THROW_SWEEP` | `SoundEvents.PLAYER_ATTACK_SWEEP` | 抛掷玩家脱手瞬间挥臂破风声 |
| `THROW_WINDMILL_BOOM` | `SoundEvents.ENDER_DRAGON_FLAP` | 满力大风车抛掷音爆声 |
| `CLIMB_PLAYER_CLOTH` | `SoundEvents.WOOL_STEP` | 玩家攀爬 `softClothStyle = true` 模型时的摩擦声 |
| `CLIMB_PLAYER_LADDER` | `SoundEvents.LADDER_STEP` | 玩家攀爬 `softClothStyle = false` 模型时的攀爬声 |

### 3.3 注册台词与语音集（`RegisterDialogueSetsEvent`）

使用 `GiantessDialogueSet.builder(addonId, name)`，最终生成的 `dialogueSetId` 为 `"<addonId>:<name>"`。

```java
event.register(GiantessDialogueSet.builder("my_addon", "alice_dialogue")
        .cooldownTicks(80) // 单个实体两次触发最小间隔（默认 60 ticks = 3 秒）
        .addLine(
                GiantessDialogueTrigger.GRAB_HOLD,
                GiantessDialogueLine.translatable("dialogue.my_addon.grab_1", MySounds.ALICE_GRAB.get())
        )
        .addLine(
                GiantessDialogueTrigger.GRAB_HOLD,
                new GiantessDialogueLine(
                        "dialogue.my_addon.grab_2", // 本地化键或纯文本
                        true,                       // translatable
                        null,                       // 可选语音 SoundEvent
                        1.0F,                       // 语音音量
                        1.0F,                       // 语音音高
                        2,                          // 随机权重（必须 > 0）
                        false                       // true=聊天栏，false=ActionBar
                )
        )
        .build());
```

#### `GiantessDialogueTrigger` 枚举与当前接入状态

| 触发时机 | 含义 | 当前主模组接入状态 |
| --- | --- | --- |
| `GRAB_HOLD` | 双手捧起玩家（及复用入口的单手抓起） | ✅ 已接入 |
| `PLACE_DOWN` | 温柔放下玩家 | ✅ 已接入 |
| `PLACE_SHOULDER` | 将玩家放到肩上 | ✅ 已接入 |
| `THROW_LAUNCH` | 蓄力抛出瞬间 | ✅ 已接入 |
| `STOMP_ATTACK` | 定点重踏 / 连续踩扁命中 | ✅ 已接入 |
| `PALM_SLAM` | 俯身掌拍命中 | ✅ 已接入 |
| `FOLLOW_START` | 开启跟随 | ✅ 已接入 |
| `FOLLOW_STOP` | 停止跟随 | ✅ 已接入 |
| `PICKUP_SINGLE` | 独立单手抓起时机 | ⏳ 预留枚举 |
| `THROW_PREPARE` | 进入抛掷瞄准态 | ⏳ 预留枚举 |
| `POSTURE_CHANGE` | 切换生活姿态 | ⏳ 预留枚举 |
| `VISION_SPOTTED` | 真实头骨视锥发现玩家 | ⏳ 预留枚举 |
| `VISION_LOST` | 真实头骨视锥丢失玩家 | ⏳ 预留枚举 |

### 3.4 注册角色模型定义（`RegisterModelsEvent`，仅兼容/高级用途）

> 普通角色模型请直接使用 [`MODEL_PACK_SPEC.md`](MODEL_PACK_SPEC.md) 的纯数据模型包格式；本接口仅保留用于兼容或配合自定义 Java 渲染后端的高级扩展。

使用 `AddonModelDefinition.builder(addonId, modelName)`，最终生成的 `modelId` 为 `"ext:<addonId>/<modelName>"`（不可与内置 ID `dummy` 或官方内置模型包冲突）。

```java
event.register(AddonModelDefinition.builder("my_addon", "alice")
        .displayName("爱丽丝")
        .author("AuthorName")
        .license("MIT")
        .description("示例扩展角色")
        .softClothStyle(true) // true=布料攀爬声，false=硬质梯子声
        .horizonPalette(new GiantessModelDescriptor.HorizonPalette(
                0.20F, 0.22F, 0.30F, // 腿部 RGB (0~1)
                0.85F, 0.88F, 0.96F, // 裙部 RGB
                0.88F, 0.92F, 0.98F, // 躯干 RGB
                0.95F, 0.86F, 0.80F, // 手臂 RGB
                0.96F, 0.87F, 0.82F, // 头部 RGB
                0.78F, 0.85F, 0.96F, // 发色 RGB
                true                 // true=二次元剪影，false=方块白模剪影
        ))
        .soundSetId("my_addon:alice_voice")
        .dialogueSetId("my_addon:alice_dialogue")
        .rigSummary("16 骨双段 IK + 次级物理")
        .build());
```

### 3.5 踩踏命中反馈事件（`StompEntityEvent`）

当巨大娘踩踏或掌拍成功对存活实体造成伤害后，主模组会在**服务端**向 `MinecraftForge.EVENT_BUS` 派发 `GtsandboxAddonEvents.StompEntityEvent`，供血迹、击杀特效、专属压扁/碎裂音效等玩法扩展包监听：

```java
@Mod.EventBusSubscriber(modid = "my_addon")
public final class MyStompHandler {

    @SubscribeEvent
    public static void onStompEntity(GtsandboxAddonEvents.StompEntityEvent event) {
        ServerLevel level = event.getLevel();
        LivingEntity target = event.getTarget();
        boolean killed = event.isKilled();
        GtsandboxAddonEvents.StompKind kind = event.getKind();
        // 在 event.getImpactPos() / target.position() 处生成血迹贴花、粒子或播放自定义音效
    }
}
```

`StompEntityEvent` 主要字段说明：

| 方法 | 说明 |
| --- | --- |
| `getLevel()` | 服务端世界 `ServerLevel` |
| `getGiantess()` | 触发踩踏/掌拍的巨大娘实体 |
| `getTarget()` | 被命中的生物实体 |
| `getKind()` | 命中类型：`FOOTSTEP` / `HEAVY_LANDING` / `DIRECTED_STOMP` / `PALM_SLAM` |
| `getImpactPos()` | 落脚或掌拍中心世界坐标 |
| `getGiantessScale()` | 巨大娘当前体型缩放倍率 |
| `getImpactRadius()` | 接触面等效半径 |
| `getDamageDealt()` | 本次计算的冲击伤害值 |
| `isKilled()` | 本次命中是否直接致死 |
| `isInWater()` | 是否发生在水体中 |
| `isStrideRun()` | 是否为奔跑/强击态 |

---

## 四、 客户端渲染绑定（`work.wstudio.gtsandbox.client.api.*`）

所有客户端注册类必须标注 `value = Dist.CLIENT`，严禁在双端类直接引用客户端类。

### 4.1 简易模式：`RegisterClientModelSpecsEvent`（推荐）

只需提供 `assets/<modid>/` 下的 `.geo.json`、`.png` 与可选 `.animation.json`，GTSandbox 会自动执行：
- `BedrockGeoNormalizer` 几何与动画规范化（兼容 Bedrock `1.8 ~ 1.21`）
- `SkeletonBoneMapper` 四级骨骼映射（自动识别单段/双段肢体、脚踝接地与次级物理骨）
- `BoneCollisionBaker` 逐骨 3D OBB 烘焙与 `32px` 脚底贴地归一化，并自动回写模型目录

```java
@Mod.EventBusSubscriber(modid = "my_addon", value = Dist.CLIENT)
public final class MyAddonClientEvents {

    @SubscribeEvent
    public static void onRegisterSpecs(GtsandboxClientAddonEvents.RegisterClientModelSpecsEvent event) {
        Map<GiantessBoneSlot, String> boneOverrides = Map.of(
                GiantessBoneSlot.HAIR_BACK, "LongHair",
                GiantessBoneSlot.SKIRT_BACK, "SkirtBack"
        );
        SkeletonBoneMapper.AlignmentOverride alignment =
                new SkeletonBoneMapper.AlignmentOverride(true, null, 0.0F, false);

        event.register(new GtsandboxClientAddonEvents.ClientModelSpec(
                "ext:my_addon/alice",
                new ResourceLocation("my_addon", "geo/alice.geo.json"),
                new ResourceLocation("my_addon", "textures/entity/alice.png"),
                new ResourceLocation("my_addon", "animations/alice.animation.json"), // 可为 null
                "animation.alice.idle", // 可选默认循环待机动画名，可为 null
                boneOverrides,
                alignment
        ));
    }
}
```

`AlignmentOverride` 参数说明：

| 参数 | 说明 |
| --- | --- |
| `autoNormalize` | 是否自动按静态测量身高归一化至标准 `32px` 基准 |
| `scaleOverride` | 手动指定视觉缩放系数（`null` 表示自动计算） |
| `yOffsetPx` | 额外垂直贴地偏移（单位：模型像素） |
| `forwardFlip180` | 若模型导出时面朝反方向，设为 `true` 旋转 `180°` 纠正 |

### 4.2 高级模式：`RegisterClientModelRenderersEvent`

需要完全自定义 `BakedGeoModel`、程序化动画解析或动态纹理时，可实现 `GiantessRenderProvider` 接口并注册：

```java
@SubscribeEvent
public static void onRegisterRenderers(GtsandboxClientAddonEvents.RegisterClientModelRenderersEvent event) {
    event.register(new MyCustomRenderProvider());
}
```

---

## 五、 骨骼槽位参考（`GiantessBoneSlot`）

自动映射器会先读取 `boneOverrides` 手动覆盖，再匹配内置多语言/TLM/YSM 别名词典与层级结构。推荐的规范骨骼名如下：

### 核心骨架槽位（14 个）

| 槽位枚举 | 规范名 | 说明 |
| --- | --- | --- |
| `ROOT` | `root` | 根节点（枢轴在脚底中心） |
| `PELVIS` | `pelvis` | 骨盆（控制身体起伏与重心侧移） |
| `TORSO` | `torso` | 躯干 |
| `HEAD` | `head` | 头部（枢轴在颈部） |
| `LEFT_ARM_UPPER` / `RIGHT_ARM_UPPER` | `left_arm_upper` / `right_arm_upper` | 左右上臂（肩部枢轴） |
| `LEFT_ARM_LOWER` / `RIGHT_ARM_LOWER` | `left_arm_lower` / `right_arm_lower` | 左右前臂（肘部枢轴） |
| `LEFT_GRAB_ANCHOR` / `RIGHT_GRAB_ANCHOR` | `left_grab_anchor` / `right_grab_anchor` | 左右掌心抓取锚点空组 |
| `LEFT_LEG_UPPER` / `RIGHT_LEG_UPPER` | `left_leg_upper` / `right_leg_upper` | 左右大腿（胯部枢轴） |
| `LEFT_LEG_LOWER` / `RIGHT_LEG_LOWER` | `left_leg_lower` / `right_leg_lower` | 左右小腿（膝部枢轴） |

### 可选脚掌贴地槽位（2 个）

| 槽位枚举 | 规范名 | 说明 |
| --- | --- | --- |
| `LEFT_FOOT` / `RIGHT_FOOT` | `left_foot` / `right_foot` | 嵌套在小腿下时自动启用 3D 脚踝水平贴地补偿 |

### 可选次级物理与表情槽位（11 个）

| 槽位枚举 | 规范名 | 说明 |
| --- | --- | --- |
| `EYELIDS` | `eyelids` | 眼睑闭眼贴片（另兼容 `LeftEyelid` / `RightEyelid` 双侧缩放式眼睑） |
| `SKIRT_FRONT` / `SKIRT_BACK` / `SKIRT_LEFT` / `SKIRT_RIGHT` | 同左小写 | 分片裙摆/外套下摆（抬腿自动顶起防穿模 + 空气摆动） |
| `HAIR_PONYTAIL` | `hair_ponytail` | 马尾弹性物理 |
| `AHOGE` | `ahoge` | 呆毛弹性物理 |
| `HAIR_BACK` | `hair_back` | 后发弹性物理 |
| `HAIR_SIDE_LEFT` / `HAIR_SIDE_RIGHT` | 同左小写 | 左右侧发弹性物理 |
| `HAIR_BANGS` | `hair_bangs` | 前刘海弹性物理 |

---

## 六、 完整最小示例资源

### `assets/my_addon/sounds.json`

```json
{
  "alice_step": {
    "category": "neutral",
    "sounds": [
      { "name": "my_addon:alice_step", "stream": false }
    ]
  },
  "alice_grab": {
    "category": "neutral",
    "sounds": [
      { "name": "my_addon:alice_grab", "stream": false }
    ]
  }
}
```

### `assets/my_addon/lang/zh_cn.json`

```json
{
  "dialogue.my_addon.grab_1": "§d[爱丽丝] 抓到你啦，别乱动哦。",
  "dialogue.my_addon.grab_2": "§d[爱丽丝] 哇，你在我手里好小一只。"
}
```

---

## 七、 客户端指令 `/gtsaddons`

| 指令 | 作用 |
| --- | --- |
| `/gtsaddons list` | 列出当前已安装的扩展包及其启用状态（不含内置角色模型） |
| `/gtsaddons check` | 查看当前扩展包加载与服务器校验状态 |
| `/gtsaddons reload` | 重新烘焙内置精模与扩展包模型资源（等同 `F3+T` 的模型阶段） |
| `/gtsaddons inspect <modelId>` | 输出该模型的骨骼映射、身高缩放与 3D OBB 对齐诊断报告 |
| `/gtsaddons mods` | 显示并点击复制本地 `mods/` 目录路径 |

---

## 八、 常见问题与排错

1. **为什么模型列表里看不到我的扩展包？**
   - 检查 `mods.toml` 的 `modId` 与注册 `GtsandboxAddonMeta` 的 `addonId` 是否一致。
   - 确认事件监听类带有 `@Mod.EventBusSubscriber(modid = "...")` 且方法为 `public static void`。
   - 若处于联机模式，确认**服务端**也安装了该扩展包；客户端独有扩展包会自动禁用。
2. **模型大小不对或双脚悬空/陷地怎么办？**
   - 先运行 `/gtsaddons inspect ext:<addonId>/<modelName>` 查看静态测量高度、视觉缩放与核心骨骼命中数。
   - 检查 `boneOverrides` 是否遗漏了腿部或脚掌骨骼，或通过 `AlignmentOverride` 微调 `yOffsetPx` / `scaleOverride`。
3. **进服被提示“扩展包不匹配”怎么办？**
   - 对照断开界面列出的“缺失”与“版本不符”清单，将与服务端完全一致版本的扩展包 `.jar` 放入客户端 `mods/` 目录并重启客户端。
4. **自定义音效没有远近衰减？**
   - Minecraft 的 3D 定位音效要求 `.ogg` 文件为**单声道（Mono）**，立体声文件会以全图无衰减方式播放。
