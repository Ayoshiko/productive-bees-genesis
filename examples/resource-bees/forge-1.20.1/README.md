# Forge 1.20.1 脚本与 Java 示例 / Script and Java examples

本目录适用于 Forge 47.4.0、Productive Bees 12.6.0、Mekanism 10.4.16.80 和本分支的 Genesis。基础依赖、各蜂种的花源与产量见[资源蜂说明](../README-FORGE-1.20.1.md)。上一级 `kubejs/`、`api/`、`useless/` 和 `api-example.gradle` 保留了 NeoForge 1.21.1 的示例。

## KubeJS 6 整包安装 / Installing the scripts

在仓库根目录用 Python 3.10+ 依次运行以下命令。两个导出器都只使用标准库。

```sh
python examples/resource-bees/export_forge_1201.py
python examples/resource-bees/forge-1.20.1/export_kubejs.py
python -B examples/resource-bees/forge-1.20.1/test_export_kubejs.py -v
```

1. 在实例内安装 KubeJS Forge 2001.6.5-build.16、Rhino 2001.2.3-build.10 和 Architectury 9.2.14。关服或退出世界，备份已有 `kubejs/` 文件。
2. 将 `build/forge-examples/resource-bees-forge-1.20.1-kubejs.zip` 解压至实例根目录。保留 `kubejs/data/example/` 内的蜂种与标签、`kubejs/server_scripts/genesis_resource_bees.js` 内的配方。客户端另需 `kubejs/assets/productivebees/lang/` 中的中英文名称。若已有同名语言文件，合并键值以保留自己的翻译。
3. 启动新测试世界。每个 `example:` ID 只保留一个来源。使用脚本时移除同名的示例数据包，并避免重复安装示例名称包。专服可在 `logs/kubejs/server.log` 检查脚本加载错误。虚拟配方来自 `ServerEvents.highPriorityData`，KubeJS 的 `Added … recipes` 计数不包含这些 JSON。

生成脚本用 `event.addJson` 交给 Forge 和 PB 处理 `conditions`，包括可选模组条件和蜂种存在条件。没有可选集成时应加载 16 个蜂种、74 条配方和两个花源标签。启用全部六种集成时应加载 30 个蜂种、136 条配方和两个标签。Python 测试逐条对比两种包中的配方并检查 64 种依赖组合。它不运行游戏。

Run the three commands above from the repository root. Install KubeJS 6 and its Forge dependencies, then extract the generated KubeJS ZIP into the instance directory. Keep the server scripts and data together. Merge the client language files with any existing translations. Remove duplicate example packs before starting a test world. The script adds virtual JSON files before recipe loading so Forge and PB can evaluate their conditions.

## 自定义蜂种配方 / Custom bee recipes

需要少量自定义配方时，可在 `kubejs/server_scripts/` 新建 JS 文件。下面的示例使用原有的铁蜂和金蜂，不要求安装上面的资源蜂整包。

```js
MyriadBeeEvents.register(event => {
  event.addBreeding('my_pack:iron_from_gold', 'productivebees:gold', 'productivebees:iron', 'productivebees:iron')
  event.addFishing('my_pack:fish_gold', 'productivebees:gold', '#minecraft:is_ocean', 0.125)
  event.addSpawning('my_pack:iron_nest', 'productivebees:gravel_nest', 'productivebees:iron', ['river', 'plains'])
})
```

- `addBreeding` 的可选第五个参数只接受 0。PB12 不支持亲代死亡概率。钓鱼保留小数概率，转化、离心和蜂箱物品按 PB12 的百分比精度取整。脚本统一使用 0 到 1 的概率。
- 钓鱼群系标签在本轮重载时展开，缺失或空标签会报错。巢穴支持单个群系、标签或列表，列表会生成一个原生群系标签。`#c:` 前缀按本分支转换为 `#forge:`。
- [开发探针脚本](smoke/forge_api.js) 包含七个添加方法和 `remove` 的完整用法。它依赖测试蜂和 `example:pb_water`，不在分发 ZIP 中。Genesis 对万象蜂的服务器配置仍生效。

Use `MyriadBeeEvents.register` in a server script for individual recipes. Probabilities range from 0 to 1. PB12 has no parent death field, so omit the fifth breeding argument or pass zero. Fishing uses decimal chances and expands biome tags during reload. The development fixture exercises all seven recipe methods and removal. It depends on test data and is excluded from the ZIP.

## Java API 与 Useless / Java API and Useless

[ResourceBeeApiExample.java](java/example/resourcebees/ResourceBeeApiExample.java) 展示生产宿主和 Mekanism 气体交接。接入模组需先在自己的模组事件总线上注册方块与 `BlockEntityType`，再使用 Forge 游戏事件总线注册宿主和配方。下面的 `PRODUCER_TYPE` 指接入方的 `RegistryObject<BlockEntityType<Producer>>`。

```java
MinecraftForge.EVENT_BUS.addListener((RegisterResourceHostsEvent event) ->
        ResourceBeeApiExample.registerHost(event, PRODUCER_TYPE.get()));
MinecraftForge.EVENT_BUS.addListener((RegisterResourceRecipesEvent event) -> {
    ResourceBeeApiExample.registerRecipe(event);
    ResourceBeeApiExample.registerCombinedCentrifuge(event);
});
```

`example_api:hydrogen` 是宿主使用的独立生产 ID。组合离心示例还需要核心包中的 `example:combined` 蜂及 PB 物品离心配方。同 ID 的数据配方优先。可选 AE2 示例传入实际键的 `getType().getId()`、`getId()` 和 `toTag()`，AE2 类应只在对应联动加载时解析。

生产宿主在服务端验证输入、权限和工作条件后调用 `supply`。绑定由已认证玩家通过 `ResourceHostApi.bind` 完成。`finishOneCycle` 在预约成功后同步扣除一次输入并推进持久化游标。`exportHydrogen` 按接收端的实际余量结算，接收结果未知时保留异常，避免重复发货。账户余额保存在世界数据中。显式删除宿主会使旧绑定失效，认领托管账户时应使用当前代际的引用。

[ResourceBeeUselessExample.java](java/example/resourcebees/ResourceBeeUselessExample.java) 仅供 AE2 和 Useless 20.2.5.6 的可选联动使用。示例复用 Genesis 已注册的适配器，查询时保留蜜脾的蜂种 NBT。安装 Applied Mekanistics 1.4.3 后，单个氢气蜜脾和蜜脾块对应 100 和 400 单位氢气。缺少匹配的 ME 键或需要与 PB 物品合并时，不生成该静态转换。实际产物由 Useless 持有，不再记入 Genesis 账户。

Register your block and block entity type on the mod bus, then attach the two listeners above to the Forge game bus. Validate permissions and inputs on the server. Reserve before committing a cycle and persist the cursor with your inputs. Report only the amount accepted by the current gas handler. Useless owns its output inventory. Reuse the registered adapter and avoid crediting those outputs to Genesis a second time.

## 开发验证 / Development checks

在准备好本项目本地依赖和已接受 EULA 的隔离服务器目录后，可用以下参数编译和运行探针。先生成上面的 ZIP，两个实例使用各自的空测试世界。示例 Java 源码仅加入 `portSmoke` 源码集。

```sh
./gradlew -PportSmoke -PportSmokeDir=build/script-with-ae -PportScriptSmoke -PportExampleSmoke=optional -PportDesignerSmoke forgeTest runServer
./gradlew -PportSmoke -PportSmokeDir=build/script-minimal -PportSmokeNoAe2 -PportScriptSmoke -PportExampleSmoke=optional runServer
```

检查退出码、服务器日志和实例内的 `port-smoke-result.json`。带 AE2 的命令会额外启用 Useless、Applied Mekanistics 及两次设计器发布重载。探针核实同 ID 的钓鱼配方从海洋 50% 改为河流 37.5%，并检查设计器读取的新来源。无 AE2 时探针仅用自定义事件注册这些 PB 配方，不注册普通的 `ServerEvents.recipes` 监听器。两种环境都会检验生产 100 单位氢气、接收 37、NBT 重载后仍有 63 且不重复结算。

Useless 20.2.5.6 随附的九条 `useless_mod:machine/smelter/ae2/common/` 配方缺少其 KubeJS schema 要求的 `id`，每次重载都会记录回退警告。探针会逐条检查原生反序列化后的炉子配方，要求每条仍产出对应的 64 件 AE2 物品。其他路径出现的警告需要单独检查。

Check the exit status, logs and `port-smoke-result.json` in each isolated instance. The AE2 profile adds Useless, Applied Mekanistics and two designer reloads. It checks the effective JSON of a same-ID recipe replacement and the output of all nine bundled Useless recipes that fall back to native JSON parsing. The minimal profile exercises the same Java producer and custom KubeJS event without AE2 or an ordinary `ServerEvents.recipes` listener. The Java examples and server probes are excluded from the distributable mod.
