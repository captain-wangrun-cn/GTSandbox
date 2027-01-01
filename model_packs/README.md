# GTSandbox 官方示例纯数据模型包

本目录存放从主模组拆分出来的官方纯数据模型包（零代码、可热重载）。

## 安装方式

将任意模型包文件夹（或自行打包成 `.zip`）放入游戏运行目录下的：

```text
data/gtsandbox/models/
```

启动游戏，或在游戏内执行 `/gtsaddons reload`（也可按 `F3+T`）即可热加载。

## 当前包含

- `aileen_pack/`：艾琳双模型（`pack:aileen/coat`、`pack:aileen/nocoat`，作者 WR，All Rights Reserved），内置 `aliases` 自动兼容旧存档 NBT 中的 `aileen_coat` 与 `aileen_nocoat`。

完整模型包格式规范（含台词表 `dialogues/*.json` 与音效槽位映射 `sounds/*.json`）见 [`docs/MODEL_PACK_SPEC.md`](../docs/MODEL_PACK_SPEC.md)。
