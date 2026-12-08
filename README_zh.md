# 资源蜜蜂：创世 — Forge 1.20.1

**语言：** [English](README.md) · [中文](README_zh.md)

这是资源蜜蜂：创世的 **Forge 1.20.1** 维护分支。本模组是资源蜜蜂与通用机械的附属，
包含万象创世蜜蜂、通用机械蜂箱和离心机，以及可选的 AE2 联动。

| 组件 | 本分支基线 |
| --- | --- |
| 分支 | `forge/1.20.1` |
| 创世移植快照 | `1.2.8-forge-1.20.1` |
| Minecraft | `1.20.1` |
| Forge | `47.4.0` |
| Java | `17` |
| Productive Bees | `1.20.1-12.6.0` |
| Mekanism | `1.20.1-10.4.16.80` |

## 贡献者

- [mybong9](https://github.com/mybong9)：通过
  [PR #13](https://github.com/Ayoshiko/productive-bees-genesis/pull/13) 贡献 Forge 1.20.1 移植。
- Ayoshiko：维护上游项目与 Forge 分支。

[bpkiu 的独立移植](https://github.com/bpkiu/Productive-Bees-Genesis-1.20.1)
属于另一个仓库与代码来源，其发行文件不属于本分支。

本版本移植了上游 1.2.8 的蜜蜂设计器、资源产出和 JEI 搜索更新。[Forge 1.20.1 发行页](https://github.com/Ayoshiko/productive-bees-genesis/releases/tag/v1.2.8-forge-1.20.1)

新增联动的五项编译依赖需要按 `tools/forge_optional_compile_inputs.json` 准备；
无用联动使用 Useless Mod 20.2.5.6 的 Forge 1.20.1 公开配方接口。可使用
`tools/prepare_optional_compile_inputs.py` 从已有模组目录准备依赖，详见 [构建说明](README-FORGE.md)。
这些第三方 JAR 不随源码或发行 JAR 一同提交。

## 构建

使用 JDK 17 和 Python 3.11 或更高版本：

```sh
python tools/prepare_forge_dependencies.py
./gradlew --no-daemon jarJar reobfJarJar
python tools/verify_forge_artifact.py
```

Windows 下将 `./gradlew` 替换为 `.\gradlew.bat`。
产物为 `build/libs/productivebeesgenesis-1.2.8-forge-1.20.1-all.jar`，
必须在重混淆和产物检查完成后使用。
依赖准备与打包细节见 [README-FORGE.md](README-FORGE.md)。

## 当前状态与兼容边界

独立 Forge 1.20.1 服务端通过 14 项检查，覆盖配方加载、蜜蜂基因、机器升级库存、资源账户、本地无用联动，以及 Mekanism 蜂箱升级时红石状态的保留。
客户端目视渲染与 Multiblocked2 游戏内联动仍待验证。上方构建命令已用于验证发行包。[移植更新记录](PORT-COMPATIBILITY.md)

[NeoForge 1.21.1 分支](https://github.com/Ayoshiko/productive-bees-genesis/tree/main-neo/1.21.1)
是独立维护的新版及其文档入口。该分支的依赖、发行文件、编辑器功能与运行验证结论不适用于此分支。

## 参与维护

Forge 修复和翻译请以 **`forge/1.20.1`** 为目标分支。其他贡献者可 Fork 仓库后提交 PR，
注明 Java、Forge、依赖版本、打包结果以及实际验证过的运行场景。
反馈问题时请在标题注明 **Forge 1.20.1**。

Forge 维护者 `mybong9` 已有仓库写权限，可以直接向 `forge/1.20.1` 推送，维护构建与发布文件，
并创建或更新 Forge 版本标签及 GitHub Release。2026-11-13 已取消额外的强制 PR、审查、
状态检查、代码所有者、分支和标签限制。CI 保留为构建反馈，不作为维护前置。

Forge 发行标签使用 `v<版本>-forge-1.20.1` 或 `v<版本>-forge-1.20.1-<测试版后缀>`，
便于玩家区分加载器和游戏版本。没有写权限的贡献者仍可提交 PR。GitHub Release 写权限作用于
整个仓库，发布时使用对应平台分支和产物。

两个加载器之间共享的修复应分别适配 API 并验证。不要将整个 Forge 源码树合入
`main-neo/1.21.1`，也不要用 NeoForge 构建配置覆盖本分支。

## 许可证

项目代码采用 [MIT License](LICENSE)。第三方声明见
[THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)，仅编译期使用的 JDTE 接口来源见
[src/compatApi/README.md](src/compatApi/README.md)。
