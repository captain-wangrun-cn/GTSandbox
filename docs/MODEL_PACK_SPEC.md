# GTSandbox 纯数据模型包（Model Pack）规范

本文档定义 **GTSandbox** 中 **模型包（Model Pack）** 与 **代码扩展包（Addon）** 的清晰界限，以及免编译纯数据模型包的目录结构、JSON 清单格式、台词/音效槽位规则与联机策略。

- **当前清单格式版本**：`formatVersion = 1`
- **存放目录**：`<游戏运行目录>/data/gtsandbox/models/`（同时支持 `.zip` 压缩包与解压后的文件夹）
- **命名空间前缀**：`pack:<packId>/<modelName>`
- **代码扩展包开发文档**：见 [`ADDON_API.md`](ADDON_API.md)（前缀 `ext:<addonId>/<modelName>`，存放于 `mods/`）

---

## 一、 核心界限：模型包 vs 扩展包

一句话区分原则：
- **模型包（Model Pack，零代码）** 负责 **“她是谁、长什么样、说的话和声音是什么”**。
- **扩展包（Addon，Forge `.jar`）** 负责 **“她多出了什么新能力、新规则、新交互”**。

| 内容类型 | 归属 | 说明 |
| --- | --- | --- |
| 几何模型、贴图、变体（`.geo.json`、`.png`） | **模型包** | 纯静态资产，免编译、支持热重载 |
| 基础循环动画（`.animation.json`） | **模型包** | 呼吸/眨眼/待机等静态 GeckoLib 动画 |
| 骨骼映射、对齐微调、远景剪影调色板 | **模型包** | 声明在 `modelpack.json` 中，自动驱动 OBB 烘焙 |
| 静态台词文本、权重、冷却与语音引用 | **模型包** | 填充已有触发槽位（如 `grab_hold`、`stomp_attack`） |
| 音效槽位覆盖（引用已注册 `SoundEvent`） | **模型包** | 替换已有槽位（如脚步、踩踏、投掷、攀爬） |
| 新的对话触发机制、条件分支、好感度/LLM 对话 | **扩展包** | 需要 Java 逻辑、状态机或网络/UI 交互 |
| 新的音效注册（`.ogg`）与动态混音系统 | **扩展包** | 或通过原版资源包注册 `SoundEvent` 后供模型包引用 |
| 踩踏血迹/特效/新物品/方块/数据结构 | **扩展包** | 需监听 `StompEntityEvent` 等 Forge 事件 |
| 自定义渲染器（`GiantessRenderProvider`） | **扩展包** | 涉及动态着色器、程序化模型等代码逻辑 |
| 新 AI、技能判定、VS2/CC 生态联动 | **扩展包** | 必须双端运行代码并严格校验版本 |

> **模糊地带判定**：
> - **填内容**（“被捧起时说什么话”）→ **模型包**
> - **定规则**（“下雨天且好感度高于 50 时弹选项框触发新剧情”）→ **扩展包**

---

## 二、 官方内置模型包与自动释放

主模组代码与 `assets/gtsandbox/` 内**仅保留 `dummy`（体素白模）**作为核心兜底模型；其余全部官方角色均已拆分为标准纯数据模型包并随 `.jar` 打包在 `default_model_packs/` 下：

- `anime_pack/`（秦弦，`pack:anime/anime`，旧存档别名 `anime`）
- `shalin_pack/`（沙林，`pack:shalin/shalin`，旧存档别名 `shalin`）
- `aileen_pack/`（艾琳双模型，`pack:aileen/coat` / `nocoat`，旧存档别名 `aileen_coat` / `aileen_nocoat`）

游戏启动或执行 `/gtsaddons reload` 时，若 `<游戏运行目录>/data/gtsandbox/models/` 下缺少上述任一官方目录（且无同名 `.zip`），`DefaultModelPackExtractor` 会**自动从 `.jar` 复制释放**（若本地已存在则保留玩家修改，绝不覆盖）。仅存在于官方清单 `default_model_packs/index.json` 中的 `packId` 会被标记为 **`BUILTIN`（绿色「内置」标签）**，第三方模型包无法冒充内置。

> **关于扩展包是否包含模型**：架构上严格遵循「**模型包管资产、扩展包管逻辑**」。即使大型拓展同时新增玩法与角色，也推荐分别发布 `.jar` 扩展包（`mods/`）与纯数据模型包（`data/gtsandbox/models/`）；扩展包 API 的模型注册接口仅保留作兼容或自定义程序化渲染用途。

---

## 三、 目录结构

支持直接放解压目录，或打包成 `.zip`（允许压缩包内多套一层顶层目录，加载器会自动剥离）。

```text
data/gtsandbox/models/
└── aileen_pack/                    # 或 aileen_pack.zip
    ├── modelpack.json              # 必需：模型包清单
    ├── geo/
    │   ├── aileen_coat.geo.json
    │   └── aileen_nocoat.geo.json
    ├── textures/
    │   ├── aileen_coat.png
    │   └── aileen_nocoat.png
    ├── animations/
    │   └── aileen.animation.json   # 可选
    ├── dialogues/
    │   └── aileen.json             # 可选：静态台词表
    └── sounds/
        └── aileen.json             # 可选：音效槽位覆盖
```

安全限制：
- 所有路径必须为包内相对路径（拒绝绝对路径、盘符、`:` 与 `..` 路径遍历）。
- 单个包内文件上限 `32 MiB`。

---

## 四、 `modelpack.json` 完整示例

以下以将艾琳双模型迁移为纯数据模型包为例：

```json
{
  "formatVersion": 1,
  "packId": "aileen",
  "displayName": "艾琳角色模型包",
  "version": "1.0.0",
  "author": "WR",
  "license": "All Rights Reserved",
  "description": "艾琳白外套与无外套战术常服双版本（纯数据模型包）",
  "aliases": {
    "aileen_coat": "pack:aileen/coat",
    "aileen_nocoat": "pack:aileen/nocoat"
  },
  "models": [
    {
      "name": "coat",
      "displayName": "艾琳",
      "description": "白色露肩战术风衣版，含衣摆次级物理与眨眼呼吸动画",
      "softClothStyle": true,
      "geo": "geo/aileen_coat.geo.json",
      "texture": "textures/aileen_coat.png",
      "animation": "animations/aileen.animation.json",
      "idleAnimation": "animation.giantess_dummy.idle",
      "dialogues": "dialogues/aileen.json",
      "sounds": "sounds/aileen.json",
      "boneOverrides": {
        "HAIR_BACK": "LongHair",
        "HAIR_BANGS": "front_h1",
        "SKIRT_BACK": "CoatSkirtBack",
        "SKIRT_LEFT": "CoatSkirtLeft",
        "SKIRT_RIGHT": "CoatSkirtRight"
      },
      "alignment": {
        "autoNormalize": true,
        "yOffsetPx": 0.0,
        "forwardFlip180": false
      },
      "horizonPalette": {
        "leg": [0.18, 0.20, 0.25],
        "skirt": [0.92, 0.94, 0.98],
        "torso": [0.93, 0.95, 0.99],
        "arm": [0.90, 0.93, 0.98],
        "head": [0.96, 0.87, 0.82],
        "hair": [0.88, 0.91, 0.96],
        "animeSilhouette": true
      }
    },
    {
      "name": "nocoat",
      "displayName": "艾琳（无外套）",
      "description": "战术常服无外套版，含腰间飘带与眨眼呼吸动画",
      "softClothStyle": true,
      "geo": "geo/aileen_nocoat.geo.json",
      "texture": "textures/aileen_nocoat.png",
      "animation": "animations/aileen.animation.json",
      "idleAnimation": "animation.giantess_dummy.idle",
      "boneOverrides": {
        "HAIR_BACK": "LongHair",
        "HAIR_BANGS": "front_h1"
      }
    }
  ]
}
```

### 字段说明

- `packId`：包唯一标识（自动清洗为小写安全字符）；生成的模型 ID 为 `pack:<packId>/<name>`。
- `aliases`（可选）：旧模型 ID 重定向表（例如将旧存档 NBT 中的 `aileen_coat` 映射到 `pack:aileen/coat`）。**仅当目标模型真实加载成功时别名才会生效**，未安装模型包时不会误改写存档 ID。
- `boneOverrides`（可选）：键为 `GiantessBoneSlot` 枚举名，值为 Blockbench 骨骼名。
- `alignment`（可选）：`autoNormalize`（默认 `true`，归一化到 `32px` 基准）、`scaleOverride`（可选手填缩放）、`yOffsetPx`、`forwardFlip180`。
- `horizonPalette`（可选）：远景地平线剪影各部位 RGB（`0.0 ~ 1.0`）与 `animeSilhouette`。

---

## 五、 静态台词表 `dialogues/*.json`

```json
{
  "cooldownTicks": 80,
  "lines": {
    "gtsandbox:grab_hold": [
      "§b[艾琳] 抓紧一点，别从我掌心滑下去。",
      {
        "text": "§b[艾琳] 哇，你在我手里真的好小。",
        "weight": 2,
        "sendToChat": false
      }
    ],
    "gtsandbox:stomp_attack": [
      {
        "key": "dialogue.my_pack.stomp_1",
        "voiceSound": "minecraft:entity.ravager.roar",
        "voiceVolume": 0.6,
        "voicePitch": 1.3
      }
    ],
    "some_addon:future_custom_trigger": [
      "未知触发槽位会被静默忽略，不会报错或崩溃"
    ]
  }
}
```

- 触发器支持简写（`grab_hold`）与命名空间写法（`gtsandbox:grab_hold`）；当前支持的内置触发器列表见 [`ADDON_API.md`](ADDON_API.md) 的 `GiantessDialogueTrigger` 表。
- 遇到未知或未安装扩展包定义的触发器时，加载器会自动跳过（不报错、不崩溃）。
- 每条台词可写为纯字符串，或对象（`text` 纯文本 / `key` 翻译键 / `voiceSound` 可选已注册 `SoundEvent` / `voiceVolume` / `voicePitch` / `weight` / `sendToChat`）。

---

## 六、 音效槽位映射 `sounds/*.json`

```json
{
  "slots": {
    "gtsandbox:footstep_land": {
      "sound": "minecraft:entity.iron_golem.step",
      "volumeMultiplier": 1.1,
      "pitchMultiplier": 0.85,
      "keepFallbackLayer": true
    },
    "climb_player_cloth": "minecraft:block.wool.step"
  }
}
```

- 支持槽位见 [`ADDON_API.md`](ADDON_API.md) 的 `GiantessSoundSlot` 表，同样支持简写与 `gtsandbox:` 前缀，未知槽位静默跳过。
- **重要边界**：纯数据模型包只声明**槽位到已注册 `SoundEvent` ID 的映射**（原版、资源包或扩展包注册的音效）。若角色需要全新 `.ogg` 语音文件，请搭配标准 Minecraft 资源包（`resourcepacks/`）或 Forge 扩展包（`mods/`）注册对应 `SoundEvent`。

---

## 七、 联机校验策略

模型包与扩展包在联机时采用**两套独立策略**：

| 类型 | 配置开关 | 默认行为 |
| --- | --- | --- |
| **纯数据模型包**（`data/gtsandbox/models/`） | `Config.strictModelPacks` | **默认 `false`（宽松模式）**：服务端不校验也不踢人，客户端有包则正常显示，没包则安全回退至 `dummy` |
| **代码扩展包**（`mods/`） | 始终严格 | **服务器权威**：缺失或版本不一致直接提示差异并拒绝进入 |

当服主在 `config/gtsandbox-common.toml` 中将 `strictModelPacks = true` 时，服务端会把 `data/gtsandbox/models/` 下已加载的模型包以 `pack:<packId>` 前缀纳入登录校验清单，确保全服玩家模型与台词完全一致。

---

## 八、 兼容开源（明文）YSM 文件夹 / `.zip`

除标准 `modelpack.json` 模型包外，`data/gtsandbox/models/` 也支持**直接放入开源（未加密）的 YSM 模型文件夹或 `.zip`**（自动剥离多余单层顶层目录）：

1. **有 `ysm.json`（推荐）**：自动读取 `metadata`（名称 / 作者 / 授权 / 简介）与 `files.player` 中的 `model.main`、`animation.main` 与 `texture[]`（兼容字符串数组与 `{ "uv", "name" }` 对象数组，最多注册 `8` 个贴图变体）。
2. **无 `ysm.json`（极简目录）**：自动探测 `models/main.json` / `main.json` / 非辅助 `*.geo.json`，主贴图 `textures/*.png`（自动过滤 `_n/_s/_e/gui/icon/arrow`），以及 `animations/main.animation.json` / `*.animation.json`。
3. **格式规范化与骨架映射**：自动复用 `BedrockGeoNormalizer`（兼容 Bedrock `1.8 ~ 1.21.x`）与 `SkeletonBoneMapper`（内置 YSM / TLM 多语言骨骼别名词典，自动归一化至 `32px` 与 3D OBB）。
4. **合规红线**：任何检测到 `YSGP` 加密头的 `.ysm` / 加密几何文件都会被**立即拒收**并记录警告日志，不做任何解密；YSM 专属控制器脚本、轮盘动作绑定等逻辑不在纯数据加载范围内。

> 提示：若某个开源 YSM 模型存在非标准骨骼名或需要绑定静态台词/音效/远景调色板，只需在根目录补充一份 `modelpack.json` 即可（优先级高于自动探测）。

---

## 九、 热重载与排查指令

| 指令 | 作用 |
| --- | --- |
| `/gtsaddons list` | 分别列出代码扩展包（`mods/`）与纯数据模型包（`data/gtsandbox/models/`） |
| `/gtsaddons packs` | 显示并点击复制 `data/gtsandbox/models/` 目录路径 |
| `/gtsaddons reload` | 热重载内置精模、纯数据模型包与扩展包模型（也可按 `F3+T`） |
| `/gtsaddons inspect <modelId>` | 输出骨骼映射、身高缩放与 3D OBB 对齐报告 |
| `/gtsaddons check` | 查看联机校验差异（含严格模式下的模型包差异） |
