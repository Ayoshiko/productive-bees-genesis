# CurseForge / Modrinth 发布清单

本文保留 Productive Bees Genesis 在 CurseForge、Modrinth 的既有项目资料和 NeoForge 发布记录，并补充 Forge 1.20.1 的发布信息。平台凭据由 GitHub Actions 仓库设置提供，不提交访问令牌。

## 统一项目资料

| 字段 | 内容 |
| --- | --- |
| 项目名称 | Productive Bees Genesis / 资源蜜蜂：创世 |
| 模组 ID | `productivebeesgenesis` |
| 内部/构建版本 | `1.0.9` |
| CurseForge 待发布版本 | `1.0.9` |
| 发布状态 | GitHub Release `v1.0.9` 与 CurseForge 正式版已发布 |
| CurseForge 渠道 | Release |
| Minecraft | `1.21.1` |
| 模组加载器 | NeoForge |
| 许可证 | MIT |
| 项目主页 | `https://github.com/Ayoshiko/productive-bees-genesis` |
| 问题反馈 | `https://github.com/Ayoshiko/productive-bees-genesis/issues` |
| 英文介绍 | `README.md` |
| 中文介绍 | `README_zh.md` |
| 版本说明 | `CHANGELOG.md` 对应版本章节 |

## 版本映射

内部版本 `1.0.9` 与计划发布的 CurseForge 版本 `1.0.9` 使用同一个 JAR：

```text
CurseForge 文件展示名: productivebeesgenesis-1.0.9.jar (MC 1.21.1)
上传文件: productivebeesgenesis-1.0.9.jar
JAR 内部版本: 1.0.9
CurseForge 版本: 1.0.9
发布渠道: Release
```

CurseForge 的 `1.0.9` 与 NeoForge 元数据、Manifest `Implementation-Version` 及 JAR 文件名保持一致。

## 历史开发版本

首个正式版前的所有 GitHub Release（原 `v1.0.0` 至 `v2.0.9-hotfix`）均为开发快照，不是正式发行版。
其 Git 标签统一使用 `dev-v...` 前缀，Release 标题使用 `dev-...` 前缀并标记为 Pre-release；新的
`v1.0.0` 和 `v1.0.1` 是不带该前缀的正式标签。历史 Release 的 JAR 资产维持原文件名和校验和，不重新打包或改名。

## 1.0.9 正式发布产物

```text
文件: build/libs/productivebeesgenesis-1.0.9.jar
大小: 2,793,872 bytes
SHA-256: CBD6280828A5AF08A92A9F857FB886B4CBC3E1C05773765AE80A12675E1FA2E5
```

发布 JAR 排除了本地材质备份、预览文件和 Java 调试符号；上传后应以此 SHA-256 核对平台下载文件。

2026-09-26 正式发布验证：

- `.\gradlew cleanTest test --no-build-cache --no-daemon`：完整普通测试成功，共 694 项，零失败、零错误，2 项按环境条件跳过。
- `.\gradlew clean build verifyReleaseArtifact --no-daemon`：干净构建成功；版本元数据、许可证、图标及开发资源排除检查通过，体积明细保存在 `build/reports/release-artifact.txt`。
- ECO `21.2.0-beta6-hotfix3` 的定向 NeoForge 原生兼容用例通过；详情见 `CHANGELOG.md` 的 1.0.9 验证记录。
- GitHub Release `v1.0.9` 已成为 Latest；远端附件大小、重新下载的 SHA-256 和 GitHub API 摘要一致。CurseForge 自动发布工作流 `36215349725` 成功，使用同一 GitHub Release JAR。
- 本轮未完成真实玩家存档中的客户端交互、在线 AE2 网络端到端及固定场景 Spark/MSPT 对照；不据此宣称实机性能提升比例。

## 图标

- 平台上传及模组内统一使用：`src/main/resources/productivebeesgenesis.png`
- 格式：PNG
- 尺寸：256 x 256
- SHA-256：`E1502E87A2C5EE69AC5AFDF3B7551A83E57C0A69BD41E6906717D8942C5A6A5D`
- NeoForge 元数据：`logoFile="productivebeesgenesis.png"`

不要另外压缩、截图或从 README 下载图标，避免不同平台出现不同版本。

## 依赖关系

平台依赖字段应与 `neoforge.mods.toml` 保持一致。

必需依赖：

- Productive Bees
- Mekanism
- NeoForge

可选集成：

- Mekanism Extras
- Evolved Mekanism
- Evolved Mekanism Extras
- Mekanism Empowered
- Applied Energistics 2
- Applied Flux
- Jade
- Iris Shaders
- Super Factory Manager
- KubeJS
- Just Enough Items
- GuideME
- Patchouli

若平台没有对应项目，保留在项目介绍的兼容列表中，不要错误标记为必需依赖。

## 每次发布前

1. 确认 `gradle.properties` 中 `mod_version=1.0.9`、`curseforge_release_version=1.0.9`。
2. 以 `CHANGELOG.md` 的 `[1.0.9]` 中英文内容整理发布说明，不使用过期的本地草稿。GitHub Release body 必须包含 `## English` 段落（从 changelog 提取时将 `### English` 调整为该标题），工作流会将其后的英文段落同步到 CurseForge。
3. 在 PowerShell 运行 `.\gradlew cleanTest build --no-build-cache --no-daemon`。
4. 确认 `build/libs/productivebeesgenesis-1.0.9.jar` 存在并记录 SHA-256，并先将同一 JAR 附加到 GitHub Release；CurseForge 工作流会下载该已校验资产，不依赖 CI 的本地 `libs/` 开发库。
5. `verifyReleaseArtifact` 必须确认 JAR 内含 NeoForge 元数据、图标、Manifest、MIT 许可证和第三方许可说明。
6. 检查 `neoforge.mods.toml` 中版本 `1.0.9`、依赖范围、主页、问题反馈和 `logoFile`。
7. 在干净的测试实例中至少完成客户端启动、服务器启动、蜂箱/离心机放置及 AE2 连接测试。
8. CurseForge 文件版本填写 `1.0.9`，渠道固定选择 `Release`，上传第 4 步的同一 JAR。
9. 正式发布时将 changelog 的 `未发布` 改为实际日期、更新本文发布状态，并核对中英文 README 的平台链接。

## 文件命名

构建产物由 Gradle 统一命名：

```text
productivebeesgenesis-1.0.9.jar
```

不要为平台上传手工重命名 JAR，以便校验哈希并确认各平台提供的是同一构建产物。

## Forge 1.20.1 补充记录

Forge 1.20.1 与 NeoForge 1.21.1 使用同一个 [Productive Bees Genesis CurseForge 项目](https://www.curseforge.com/minecraft/mc-mods/productive-bees-genesis)，上传文件分别标记对应的 Minecraft 版本和加载器。

| 设置 | Forge 值 |
| --- | --- |
| CurseForge 项目 ID | `1655067` |
| GitHub Actions Variable | `CURSEFORGE_PROJECT_ID`，值为 `1655067` |
| GitHub Actions Secret | `CURSEFORGE_TOKEN`，上传所需的仓库 Secret |
| Forge 上传工作流 | `.github/workflows/publish-curseforge-forge.yml` |
| 版本标签格式 | `v<版本>-forge-1.20.1` |

### 已发布的 GitHub Release

| 字段 | 值 |
| --- | --- |
| Git 标签 | `v1.2.8-forge-1.20.1` |
| 发布日期 | 2026-11-30 |
| Minecraft / Forge | `1.20.1` / `47.4.0` |
| Java | `17` |
| GitHub Release 文件 | `productivebeesgenesis-1.2.8-forge-1.20.1.jar` |
| 文件大小 | `7,530,668` bytes |
| SHA-256 | `d3abe63bc2654de0f55b8df21c51b1603c8a1f28c8570722cbceeac84e9a1dcd` |

该 1.2.8 标签早于 Forge 上传校验脚本和工作流，标签本身不含 `.github/scripts/prepare_forge_curseforge_release.py`，所以当前上传工作流会拒绝该历史标签。此记录只确认 GitHub Release 资产，不表示 CurseForge 已接受或公开了该文件。

截至 2026-12-09，公开项目页列出的文件为 Minecraft 1.21.1 NeoForge，尚无 Forge 1.20.1 文件。项目简介也将模组描述为 NeoForge addon。首次公开 Forge 文件前，应更新项目简介和支持范围。上传前需要核实仓库 Actions 中的 `CURSEFORGE_PROJECT_ID` 和 `CURSEFORGE_TOKEN` 设置状态，工作流会检查两项配置是否非空。

### Forge 上传工作流

`.github/workflows/publish-curseforge-forge.yml` 在发布带有 `-forge-1.20.1` 的 GitHub Release 标签时运行，也支持手动输入已有标签。工作流检出准确标签，确认提交属于 `forge/1.20.1`，使用 Java 17 重新构建并验证 Forge 发行 JAR，再发送到 CurseForge。文件名、版本、版本类型、更新日志、依赖及 `forge` / `1.20.1` / Java `17` 元数据由仓库脚本和工作流提供。

构建产物精简后保存在 `build/distributions/*-all.jar`。`build/libs/*-all.jar` 是重混淆任务原样生成的中间产物。发布工作流、CI artifact 和默认产物校验都使用 `build/distributions/` 下的发行 JAR。

GitHub Release 已发布、上传工作流成功、CurseForge 审核通过以及公开文件可下载是不同状态，应分别核实和记录。
