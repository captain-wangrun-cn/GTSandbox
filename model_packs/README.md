# GTSandbox 官方内置模型包说明

除兜底用的「体素白模（`dummy`）」仍内置于 `assets/gtsandbox/` 外，全部官方人物模型已拆分为标准纯数据模型包并打包在：

```text
src/main/resources/default_model_packs/
├── index.json
├── anime_pack/     # 秦弦（pack:anime/anime，旧存档别名 anime）
├── shalin_pack/    # 沙林（pack:shalin/shalin，旧存档别名 shalin）
└── aileen_pack/    # 艾琳双模型（pack:aileen/coat & nocoat，旧存档别名 aileen_coat/nocoat）
```

## 自动释放机制

游戏启动或执行 `/gtsaddons reload` 时，若 `<游戏运行目录>/data/gtsandbox/models/` 下缺少上述任一官方模型包（且无同名 `.zip`），模组会自动从 `.jar` 复制释放，且在模型库中统一标记为 **「内置」**（绿色标签）；如果本地已存在该文件夹，则保留本地修改不覆盖。

完整模型包格式与开源 YSM 兼容说明见 [`docs/MODEL_PACK_SPEC.md`](../docs/MODEL_PACK_SPEC.md)。
