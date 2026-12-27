// Development fixture for -PportScriptSmoke only. The distributable archive excludes this file.
ServerEvents.highPriorityData(event => {
  event.addJson('genesis_port_smoke:productivebees/script_bee.json', {
    primaryColor: '#4977F5', secondaryColor: '#232B3D', flowerFluid: 'minecraft:water',
    createComb: true, waterproof: true, breedingItem: 'minecraft:honey_bottle', breedingItemCount: 1
  })
  event.addJson('genesis_port_smoke:recipes/script_delete.json', {
    type: 'minecraft:crafting_shapeless', ingredients: [{item: 'minecraft:stick'}],
    result: {item: 'minecraft:stick'}
  })
  if (Platform.isLoaded('ae2')) {
    event.addJson('genesis_port_smoke:recipes/script_replace.json', {
      type: 'productivebees:bee_fishing', bee: 'genesis_port_smoke:script_bee',
      biomes: ['minecraft:ocean'], chance: 0.5
    })
  }
})

// The minimal profile deliberately has no ordinary recipe event listener.
if (Platform.isLoaded('ae2')) {
  ServerEvents.recipes(event => {
    const id = 'genesis_port_smoke:script_replace'
    event.remove({id: id})
    event.custom({
      type: 'productivebees:bee_fishing', bee: 'genesis_port_smoke:script_bee',
      biomes: ['minecraft:river'], chance: 0.375
    }).id(id)
  })
}

MyriadBeeEvents.register(event => {
  const bee = 'genesis_port_smoke:script_bee'
  const prefix = 'genesis_port_smoke:script_'
  event.addBreeding(prefix + 'breeding', 'productivebees:iron', 'productivebees:gold', bee)
  event.addFishing(prefix + 'fishing', bee, ['river', 'minecraft:river'], 0.125)
  event.addFishing(prefix + 'tag_fishing', bee, '#minecraft:is_ocean', 0.25)
  event.addConversion(prefix + 'conversion', 'minecraft:bee', bee, 'minecraft:amethyst_shard', 0.5)
  event.addSpawning(prefix + 'spawning', 'productivebees:gravel_nest', bee, '#minecraft:is_ocean')
  event.addSpawning(prefix + 'list_spawning', 'productivebees:gravel_nest',
    [bee, 'example:pb_water'], ['river', 'minecraft:plains'])
  event.addCentrifuge(prefix + 'centrifuge', bee, ['minecraft:stick|0', 'minecraft:flint|0.75'],
    125, 'minecraft:water', 120)
  event.addBeeProduce(prefix + 'produce', bee, ['productivebees:configurable_honeycomb|1', 'minecraft:flint|0.25'])
  event.addMekData(prefix + 'mek_data', ['AB'], {A: 'minecraft:flint', B: '#forge:ingots/iron'}, 'minecraft:stick')
  event.remove(prefix + 'delete')
})
