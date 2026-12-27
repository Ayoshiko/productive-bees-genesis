# Forge 1.20.1 资源蜂示例 / Resource Bee Examples

本目录的 `datapack/`、`resourcepack/` 和 `INSTALL.txt` 保留了 1.21.1 NeoForge / PB 13 参考内容。Forge 1.20.1 请安装下面导出的 ZIP。示例不会随 Genesis 自动启用。

For Forge 1.20.1, use the exported ZIPs. The original folders and installation notes target NeoForge 1.21.1. Start with the core datapack in the world's `datapacks/` folder and the matching language pack in the client's `resourcepacks/` folder. Enable the language pack and reopen the world. The optional pair extends the core examples.

## 导出与安装

1. 在仓库根目录用 Python 3.10+ 运行 `python examples/resource-bees/export_forge_1201.py`。只用标准库，重复导出会覆盖下表中的同名文件。输出目录是 `build/forge-examples/`。
2. 基础环境按本分支的 Minecraft 1.20.1、Forge 47.4.0、Genesis、Productive Bees 12.6.0 和 Mekanism 10.4.16.80 准备。项目基础运行配置还包含 Productive Lib 0.0.4。核心示例不要求 AE2、JEI 或其他可选集成。
3. 关服或退出世界后按下表复制 ZIP，保留压缩格式。先只装核心包，避免与同名 `example:` 内容重复。在客户端资源包菜单启用中英文名称包，再进入世界。仅验证专服加载时只需要第一行。

| 文件 | 安装位置 | 作用 |
| --- | --- | --- |
| `resource-bees-forge-1.20.1-core-datapack.zip` | `<世界>/datapacks/` | 16 个蜂种、74 条配方、2 个标签 |
| `resource-bees-forge-1.20.1-core-resourcepack.zip` | `<客户端实例>/resourcepacks/` | 简中、英文各 16 个名称 |
| `resource-bees-forge-1.20.1-optional-datapack.zip` | 与核心数据包并用 | 按已安装模组增加最多 14 个蜂种、62 条配方 |
| `resource-bees-forge-1.20.1-optional-resourcepack.zip` | 与核心名称包并用 | 简中、英文各增加 14 个名称 |

## 基础专服验收

用 `/datapack list enabled` 确认核心 ZIP 已启用。该命令只能确认包状态。以下是按原版 PB 12.6.0 定义、无其他数据包覆盖时应在服务端读到的 ID。按命名空间单独计数，服务器的配方总数还包括其他来源。

- `BeeReloadListener.INSTANCE.getData()` 应有下列 16 个 `example:` 键。它们共用实体类型 `productivebees:configurable_bee`。
- `RecipeManager` 应有 74 条 `example:` 配方。Genesis 资源索引单独计为 8 条直接生产与 4 条资源离心。
- 方块和物品各有一个 `example:resource_flowers` 标签，均含 `minecraft:copper_block` 和 `minecraft:iron_block`。

下表中的每个名称都加前缀 `example:` 即为蜂种 ID。表中数量是配方声明的基础值，实际产量受机器、基因和升级影响。

| 蜂种 | 采蜜槽花源 | 主要产出路线 |
| --- | --- | --- |
| `pb_copper`、`pb_redstone`、`pb_tag`、`pb_water` | 依次为铜块、红石粉、花源标签、水桶 | 专属蜜脾经 PB 离心得铜锭、红石粉、铜锭、黏土球与 100 mB 水 |
| `energy`、`copper_energy` | 红石粉、铜锭 | 直接生产 1000 FE |
| `energy_comb`、`copper_energy_comb`、`hydrogen` | 红石粉、铜锭、铁锭 | 蜜脾经资源离心得 1000 FE、1000 FE、100 单位氢气 |
| `container_energy`、`container_water`、`container_hydrogen` | 分别装有至少 1000 FE、1000 mB 水、1000 单位氢气的容器 | 直接生产 1000 FE、1000 FE、100 单位氢气 |
| `mixed`、`mixed_essence`、`mixed_tag` | 铁锭、铁粒、花源标签 | 机械蜂箱同时产出物品和 1000 FE |
| `combined` | 铜锭 | 同一蜜脾合并 PB 物品与 Genesis 的 1000 FE 离心产出 |

以下配方路径也统一加 `example:`。尖括号代表对应蜂种的短名。

| 配方类型 | 数量 | 路径 |
| --- | ---: | --- |
| `minecraft:crafting_shapeless` | 16 | `acquisition/<蜂种>`，覆盖全部核心蜂 |
| `productivebees:bee_breeding` | 13 | `bee_breeding/<蜂种>`，覆盖 12 个非 `pb_` 蜂种和 `pb_copper` |
| `productivebees:bee_conversion` | 13 | `bee_conversion/<蜂种>`，覆盖 12 个非 `pb_` 蜂种和 `pb_redstone` |
| `productivebees:bee_fishing` | 2 | `bee_fishing/pb_water`、`bee_fishing/container_water` |
| `productivebees:bee_spawning` | 2 | `bee_spawning/pb_tag`、`bee_spawning/copper_energy` |
| `productivebees:advanced_beehive` | 11 | 4 个 `pb_` 蜂种以及 `energy`、`copper_energy_comb`、`hydrogen`、`combined` 后加 `_honeycomb`，3 个混合蜂种后加 `_items` |
| `productivebees:centrifuge` | 5 | 4 个 `pb_` 蜂种后加 `_centrifuging`，另有 `combined_items` |
| `productivebeesgenesis:resource_production` | 8 | `energy_production`、`copper_energy_production`、`container_energy_production`、`container_water_production`、`container_hydrogen_production`、`mixed_production`、`mixed_essence_production`、`mixed_tag_production` |
| `productivebeesgenesis:resource_centrifuging` | 4 | `energy_centrifuging`、`copper_energy_comb_centrifuging`、`hydrogen_centrifuging`、`combined_centrifuging` |

**快速试用** 用全新空蜂笼、蜂蜜点心和红石粉无序合成 `example:energy` 蜂蛋。再加一份 PB 蜂蜡则得到 `example:energy_comb` 蜂蛋。空笼用 `forge:nbt` 严格匹配，带蜂或带自定义 NBT 的笼子不匹配。用 Genesis 机械蜂箱、红石粉花源和已供电的机械离心机分别检查直接生产和蜜脾离心。留意资源账户与机器运行电量的区别。

## 可选集成与范围

下表列出本分支本地核对的 Forge 依赖版本。各模组仍需自身前置。可选包按模组 ID 和蜂种条件筛选，条件不会检查具体版本。

| 模组 | 额外蜂种 | 额外配方 |
| --- | --- | ---: |
| AE2 15.4.12（含 GuideME 前置） | `ae_key`、`container_ae_key` | 8 |
| AE2 LT 2.1.3（需 AE2、GuideME、Thunderbolt） | `lightning`、`lightning_comb`、`lightning_ehv`、`lightning_ehv_comb` | 17 或 18 |
| Ars Nouveau 4.12.7 | `source`、`source_comb` | 9 |
| Industrial Foregoing Souls 1.20.1-1.0.9 | `soul`、`soul_comb` | 9 |
| PneumaticCraft 6.0.23+mc1.20.1 | `air`、`air_comb` | 9 |
| ProjectE 1.0.1 | `emc`、`emc_comb` | 9 |

- `example:bee_breeding/lightning_ehv` 的亲本包括 `example:emc`，需同时有 ProjectE。仅缺该亲本时仍可合成蜂蛋或转化。AE2 容器示例要求 ME 物品存储元件中有至少 16 个钻石。
- 当前 Forge 分支的 `ResourceTypes.available(EXPERIENCE)` 返回 `false`。已排除 `experience`、`experience_comb` 及其 9 条配方和语言键。Forge 的灵魂输出使用原生网络，示例不提供灵魂 ME 键。
- [Forge 版 KubeJS 6、Java API 与 Useless 示例](forge-1.20.1/README.md) 独立提供。KubeJS 版与本页数据包使用相同的配方 ID，请择一安装。上一级原有的 NeoForge 示例和注释材料保留供参考。
- 两类包的 `pack_format` 均为 15。导出器只处理本目录已知结构，保留 `data/example/productivebees/`，改用 `recipes/`、`tags/blocks/`、`tags/items/`、`conditions` 与 `forge:mod_loaded`。语言键按 PB 12 的 `entity.productivebees.<短名>_bee` 生成。
- 对照 PB 12.6.0 依赖中的 `BeeCreator`、各配方序列化器及随包 JSON，蜂蛋与蜜脾使用 `nbt.EntityTag.type`，基因用整数，繁殖子代用数组，巢穴结果用含 `bee` 的对象数组，离心流体放入 `outputs`。PB 蜂箱、离心、转化的必定结果使用默认整数概率，钓鱼与 Genesis 保留小数概率。Genesis 数量沿用正整数字符串。
- 脚本检查目录输入、部分条件与引用、数量、遗留格式及 ZIP 回读。上表为静态预期。专服加载、客户端显示、机器实际产出和可选模组联动需分别核验。
