# GTSandbox

一个基于 **Minecraft 1.20.1 (Forge)** 的巨大娘交互沙盒模组，由 **Aux** & **WR (WStudio)** 制作。

和普通“一碰就穿模”的大号模型不同，这里的巨大娘有实打实的立体身体：你可以站在她头上或肩上跟着一起走、贴着她的腿一路爬到肩膀、被她捧在手里指定落点，也可以自己换模型、调大到上百格高，看她在地图里翻山越岭。

---

## 能玩什么

- **能站、也能爬的实体身体**
  头、肩、手臂、腿部都有贴合动作的立体碰撞，不会穿模。站在她肩上、头顶或坐姿大腿上时，她走路转身你也会稳稳跟着移动；踩在头顶时她还会放缓转头，不把你甩下去。靠近身体双击空格还能直接往上爬，爬到肩头或头顶边缘会自动翻上去。
- **会自己找路，也会换姿势**
  体型支持 `2x ~ 60x`（约 4 格到 120 格高）自由调节。她会自己绕路、涉水、翻山爬陡壁，支持走路、小跑和大步奔袭，也能切换「站立 / 坐下 / 单膝俯身 / 趴下休息 / 蜷缩睡觉」五种姿态（坐在悬崖或高台边时还会自然垂腿荡脚）。
- **抓取、放肩与掌心选点**
  她会走近俯身伸手把你捧起来，也能温柔放到肩膀上——不是僵硬的骑乘状态，放上去之后你可以自由走动或随时跳下。在她掌心里还能选定目标点，让她走过去把你轻放下来，或者蓄力把你抛向远处。
- **巨型氛围与超远视野**
  脚步声、镜头微震、尘土和水花粒子都会随体型变化；重踏破坏默认关闭，且开启时默认保护人工建筑，不用担心拆家。就算隔着一两千格，远处地平线上依然能看到她的巨大剪影。
- **模型包 & 扩展包双轨体系（职责严格分离）**
  主模组仅硬编码保留「体素白模（`dummy`）」作为兜底；「秦弦」「沙林」「艾琳」全部已拆分为官方内置纯数据模型包，**首次启动若 `data/gtsandbox/models/` 中缺失会自动复制释放并统一标记为「内置」**。任何纯数据模型包或开源（明文）YSM 文件夹 / `.zip` 放入 `<游戏运行目录>/data/gtsandbox/models/` 即可热加载（零代码、联机默认宽松回退，详见 [模型包规范（MODEL_PACK_SPEC.md）](docs/MODEL_PACK_SPEC.md)）。Forge 附属 `.jar` 扩展包**专管逻辑与玩法**（事件、新触发器、音效事件注册、AI/联动，联机严格服务器权威校验，详见 [扩展包开发文档（ADDON_API.md）](docs/ADDON_API.md)）。

---

## 快速上手

### 环境要求

- **Minecraft**：`1.20.1`
- **Forge**：`47.4.32` 及以上
- **前置模组**：[GeckoLib 4](https://www.curseforge.com/minecraft/mc-mods/geckolib)（`4.4+`）
- **Java**：Java 17

### 常用物品

以下物品均可在创造模式的模组专属物品栏（或对应的原版「刷怪蛋 / 工具与实用物品」栏）中获取：

- **巨大娘素体刷怪蛋**（`gtsandbox:giantess_dummy_spawn_egg`）
  对着地面右键即可召唤一名巨大娘。
- **巨大娘控制终端**（`gtsandbox:giantess_controller`）
  用来管理全部巨大娘和触发互动的核心道具：`右键` 打开控制面板（调体型、换模型、切姿态、设步速、传送或删除，对着巨大娘右键会顺便锁定她）；`Shift + 右键` 对已锁定的巨大娘一键执行快捷动作（走到准星处、奔袭、跟随、抓取、放肩、攀爬、传送）。

### 常用指令

```text
/gtsandbox scale <2~60>                                      # 调整体型（10x 约 20 格高）
/gtsandbox model dummy|anime|shalin|set <模型ID>             # 切换内置、模型包或扩展包模型
/gtsaddons list|check|reload|mods|packs|inspect <模型ID>       # 管理模型包与校验扩展包
/gtsandbox pose stand|sit|kneel|lie|sleep                    # 切换生活姿态
/gtsandbox pace auto|walk|jog|sprint                         # 切换步速模式
/gtsandbox goto | rush | follow                              # 走到准星处 / 奔袭到准星处 / 开关跟随
/gtsandbox grab | release | shoulder | throw | climb         # 抓取 / 放下 / 放肩 / 抛出 / 攀爬高台
/gtsandbox sound [0~5]                                       # 查询或调节脚步声大小（0 为静音）
/gtsandbox fx shake|particles|trample|destroy|protect on|off # 开关震动、粒子、压痕、破坏与建筑保护
```

---

## 本地构建

需要 **JDK 17**：

```bash
git clone https://github.com/captain-wangrun-cn/GTSandbox.git
cd GTSandbox

# 启动开发客户端
./gradlew runClient

# 打包构建（输出在 build/libs/）
./gradlew build
```

开发规范、模型包规范、扩展包 API 与进度见 [`AGENTS.md`](AGENTS.md)、[`docs/MODEL_PACK_SPEC.md`](docs/MODEL_PACK_SPEC.md)、[`docs/ADDON_API.md`](docs/ADDON_API.md) 与 [`TODO.md`](TODO.md)。

---

## 开源协议

本项目采用 **MIT + No Capture License (MITNC-1.1)**（`SPDX-License-Identifier: LicenseRef-MITNC-1.1`，Copyright © 2026 WStudio），原文文件见 [`LICENSE`](LICENSE)。

<details>
<summary>展开查看完整协议正文（MITNC-1.1）</summary>

```text
MIT + No Capture License (MITNC-1.1)
SPDX-License-Identifier: LicenseRef-MITNC-1.1
Source-Available License (Not OSI Open Source)

Copyright (c) 2026 WStudio

Subject to the exclusions and conditions below (including Section 2(e)),
permission is hereby granted, free of charge, to any person or entity
other than an Excluded Party obtaining a copy of this software, source
code, research, prose, documentation, benchmarks, datasets, weights,
configurations, and associated files (the "Work"), to use, copy, modify,
merge, publish, distribute, sublicense, and/or sell the Work.

1. NOTICE, CMI, AND FLOW-DOWN. Every copy or substantial portion of the
Work must keep the above copyright notice, this entire license (including
Sections 1 and 2), the SPDX identifier, and any attribution or
rights-management identifier the author links to this license. Where
protected as copyright management information (17 U.S.C. § 1202(c)) or
electronic rights-management information, none of it may be removed or
altered in copying, scraping, ingestion, or distribution. "Covered
Artifact" means the Work, any substantial portion or direct modification
of it, and any dataset, synthetic training corpus, benchmark, or
fine-tuned weights incorporating or derived from it (not independent
third-party material or unrelated end-user apps in ordinary commerce).
Redistributed or sublicensed Covered Artifacts remain subject to this
license. Grants under this license to Excluded Parties are void.

2. NO CAPTURE EXCLUSION AND RESERVATION OF RIGHTS. This Section limits the
grant. All text and data mining rights are expressly reserved (including
EU Directive 2019/790 Art. 4(3) and equivalent laws worldwide) and
licensed only to non-Excluded parties, except as non-waivable law
requires. No copyright, patent, database, or other right is granted to an
Excluded Party, absent written terms with the copyright holder.
(a) Excluded Party. Any public or private entity whose Controlled Group
trains, post-trains, or commissions a general-purpose or foundation AI
model on publicly available third-party works (directly or via base models
or synthetic data) and, for that model, its family, or successors:
(i) Asymmetric Research Restriction: offers a public model that blocks or
materially degrades lawful scientific, software, defensive security, or
AI/ML research (including pretraining, architecture, tokenizer, optimizer,
or scaling) by policy, classifier, or capability cap, while keeping an
internal or privileged model free of that restriction or cap; or
(ii) Asymmetric VIP Gating: externally offers or deploys a general-purpose
frontier model or capability tier to an invitation-only, discretionarily
vetted, government-selected, or exclusive partner group, but withholds
substantially equivalent capabilities from the public on practically
obtainable, non-discriminatory published terms ("Public Terms").
"Controlled Group" means the entity, its predecessors, assignors,
successors and assigns, any entity controlling, controlled by, or under
common control with it (by majority voting ownership or power to direct
management or policies), and any coordinating joint venture or funded
proxy. Excluded Parties also include (A) officers, directors, employees,
contractors, and agents, solely while acting for such a Controlled Group;
and (B) any third-party cloud distributor, marketplace, or hosting
intermediary, solely while and to the extent it hosts, fine-tunes,
evaluates, operates, or commercially distributes a model or service whose
restriction or gating triggers Section 2(a)(i) or 2(a)(ii) for an Excluded
Party, or supplies it training or evaluation data (never its unrelated
products, open-source teams, or non-Excluded customer workloads).
(b) Safe Harbors. Conduct as to a model does not trigger Section 2(a) if
the Controlled Group (i) publicly releases unrestricted weights of the
uncapped or gated model (or a substantially equivalent one) for public use
and research. Nor is an entity excluded solely for: (ii) narrow safeguards
strictly against unlawful acts, CSAM, non-consensual intimate imagery,
CBRN weapons, or unauthorized active cyberattacks or malware, never as a
pretext for Section 2(a) conduct; (iii) mandatory sanctions, export
controls, or binding law; (iv) one non-commercial pre-release testing,
red-teaming, or rollout window of up to 90 consecutive days from earliest
external access across a model family, not reset by renaming or
relaunching, after which the model goes generally available, open-weight,
or is permanently withdrawn; (v) for Section 2(a)(ii) only, strictly
internal models, non-commercial academic peer-review checkpoints up to 180
days before publication, bespoke single-client vertical models trained
predominantly on that client's proprietary data, or narrow single-domain
defensive cyber or bio vetting programs, while the Controlled Group's
general-purpose frontier models stay available on Public Terms; or (vi)
Public Terms pricing, usage quotas, or objective capacity waitlists.
(c) Excluded Uses. All reservable rights are reserved against any Excluded
Party, and any crawler, pipeline, harness, model, or service run by or for
one, to access, copy, scrape, ingest, train, post-train, reinforce,
distill, evaluate, benchmark, generate synthetic data from, modify,
distribute, or use any Covered Artifact for any purpose ("Excluded Uses").
(d) No Pass-Through; Independent Users; Good Faith. No licensee or data
intermediary may sublicense, transfer, sell, curate, or knowingly supply a
Covered Artifact for use by an Excluded Party; mere public hosting is not
a breach. Notwithstanding any other provision of this license, an
independent non-Excluded licensee may send any Covered Artifact to any
third-party AI service for its own non-Excluded purposes, and that service
may only perform ephemeral session-scoped inference, transient prompt
caching, and legally required security and abuse logging strictly for that
licensee (transient tokenized caches need not retain notices). No right is
granted to that service, including via its terms of service, to retain it
beyond that scope or for any other Excluded Use. Non-Excluded licensees
are not in breach for good-faith dealings with a party not publicly
announced as an Excluded Party, absent actual knowledge or written notice.
(e) Status Flip, Exit Ramp, Termination, Severability. On becoming an
Excluded Party, an entity's rights end immediately and prospectively: no
rights in later versions and no new or continuing Excluded Use on any
copy, though its earlier compliant artifacts do not retroactively
infringe. It and every member of its Controlled Group, including
later-formed ones, stay excluded (within any Section 2(a)(A)-(B) limit)
until 30 consecutive days of publicly verifiable cure of all triggering
conduct (e.g., satisfying Section 2(b)(i)); a Section 2(a)(B) intermediary
is cured 30 consecutive days after ceasing the covered activity, or when
its principal completes its cure; prospective rights then resume
automatically, without excusing prior infringement or overriding an
uncured breach termination. Any breach of Section 1 or 2 ends the
breaching party's rights; a non-Excluded licensee curing an unintentional
breach within 30 days of written notice is reinstated. Compliant
downstream recipients are unaffected. If any term is unenforceable, the
rest survives and no right passes to any Excluded Party, as far as lawful.

3. DISCLAIMER. THE WORK IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN
NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE WORK OR THE USE
OR OTHER DEALINGS IN THE WORK.
```

</details>
