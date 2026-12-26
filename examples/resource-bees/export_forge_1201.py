"""Export only the known resource-bees examples for Forge 47 / Productive Bees 12.6."""

import json
import re
from collections import Counter
from io import BytesIO
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
DATA = ROOT / "datapack/data/example"
LANG = ROOT / "resourcepack/assets/productivebees/lang"
OUT = ROOT.parents[1] / "build/forge-examples"
CORE = set("""pb_copper pb_redstone pb_tag pb_water combined energy energy_comb hydrogen
              copper_energy copper_energy_comb container_energy container_hydrogen container_water
              mixed mixed_essence mixed_tag""".split())
ADDONS = {
    "ae2": ("ae_key", "container_ae_key"),
    "ae2lt": ("lightning", "lightning_comb", "lightning_ehv", "lightning_ehv_comb"),
    "ars_nouveau": ("source", "source_comb"),
    "industrialforegoingsouls": ("soul", "soul_comb"),
    "pneumaticcraft": ("air", "air_comb"),
    "projecte": ("emc", "emc_comb"),
}
OPTIONAL = {bee: mod for mod, bees in ADDONS.items() for bee in bees}
EXCLUDED = {"experience", "experience_comb"}  # ResourceTypes.available(EXPERIENCE) == false
COMB = "productivebees:configurable_honeycomb"
EGG = "productivebees:spawn_egg_configurable_bee"


def require(ok, context):
    if not ok:
        raise ValueError(f"Unexpected resource-bees data: {context}")


def conditions(obj):
    for cond in obj.get("conditions", []):
        if cond["type"] == "neoforge:mod_loaded":
            cond["type"] = "forge:mod_loaded"
        else:
            require(cond["type"] == "productivebees:bee_exists", cond)


def definition(name):
    bee = json.loads((DATA / f"productivebees/{name}.json").read_bytes())
    conditions(bee)
    if name in OPTIONAL:
        require(bee["conditions"] == [{"type": "forge:mod_loaded", "modid": OPTIONAL[name]}], name)
    else:
        require(all(c.get("modid") == "productivebees" for c in bee.get("conditions", [])), name)
    # ForgeBeeDefinition.nativeDefinition uses zero-based PB 12 gene indices.
    genes = {"weather_tolerance.none": 0, "temper.passive": 0, "behavior.diurnal": 0,
             "endurance.normal": 1, "productivity.normal": 0}
    for key, value in bee.get("attributes", {}).items():
        bee["attributes"][key] = genes[value]
    return bee


def comb(stack):
    require(stack.get("item", stack.get("items")) == COMB, stack)
    bee = stack["components"]["productivebees:bee_type"]
    return {"type": "forge:nbt", "item": COMB, "nbt": {"EntityTag": {"type": bee}}}


def convert(recipe):
    """Return the target bee and convert this one recipe in place."""
    recipe["conditions"] = recipe.pop("neoforge:conditions")
    conditions(recipe)
    kind = recipe["type"]
    if kind == "minecraft:crafting_shapeless":
        result = recipe["result"]
        entity = result["components"]["minecraft:entity_data"]
        require(result["id"] == EGG and result["count"] == 1 and entity["id"] == "productivebees:configurable_bee", result)
        bee = entity["type"]
        recipe["result"] = {"item": EGG, "count": 1, "nbt": {"EntityTag": {"type": bee}}}
        # Match a freshly crafted, untagged cage. A filled cage has an entity tag.
        cage = recipe["ingredients"][0]
        require(cage == {"item": "productivebees:bee_cage"}, cage)
        cage["type"] = "forge:nbt"
    elif kind == "productivebees:bee_breeding":
        bee = recipe["offspring"]
        recipe["offspring"] = [bee]
    elif kind == "productivebees:bee_spawning":
        bee, = recipe["results"]
        recipe["results"] = [{"bee": bee}]
    elif kind == "productivebees:bee_conversion":
        bee = recipe["result"]
        require(recipe.pop("chance") == 1, bee)  # PB 12 defaults to 100 here.
    elif kind in ("productivebees:advanced_beehive", "productivebees:centrifuge"):
        if kind == "productivebees:centrifuge":
            recipe["ingredient"] = comb(recipe["ingredient"])
            bee = recipe["ingredient"]["nbt"]["EntityTag"]["type"]
            outputs = recipe["outputs"]
        else:
            bee = recipe["ingredient"]
            outputs = recipe["results"]
        for output in outputs:
            # PB 12 uses an integer threshold. Omission gives its guaranteed default.
            require(output.pop("chance") == 1, output)
            if "components" in output["item"]:
                output["item"] = comb(output["item"])
                require(output["item"]["nbt"]["EntityTag"]["type"] == bee, bee)
        if "fluid" in recipe:
            fluid = recipe.pop("fluid")
            outputs.append({"fluid": {"fluid": fluid["fluid"]}, "amount": fluid["amount"]})
    elif kind in ("productivebees:bee_fishing", "productivebeesgenesis:resource_production",
                  "productivebeesgenesis:resource_centrifuging"):
        bee = recipe["bee"]  # Fishing and Genesis still use fractional chances.
    else:
        raise ValueError(f"Unknown recipe type {kind}")
    require(bee.startswith("example:") and {"type": "productivebees:bee_exists", "bee": bee}
            in recipe["conditions"], recipe)
    return bee.removeprefix("example:")


def write_pack(group, kind, contents):
    name = f"resource-bees-forge-1.20.1-{group}-{kind}"
    contents["pack.mcmeta"] = {"pack": {"pack_format": 15, "description": f"PB + Genesis | {name}"}}
    path = OUT / f"{name}.zip"
    buffer = BytesIO()
    with ZipFile(buffer, "w") as archive:
        for filename, obj in sorted(contents.items()):
            payload = json.dumps(obj, ensure_ascii=False, indent=2, allow_nan=False) + "\n"
            require(not any(token in payload for token in (
                '"components"', '"productivebees:component"', '"neoforge:', '"experiencelib"')), filename)
            if group == "core":
                require(not any(f'"{mod}:' in payload or f'"{mod}"' in payload for mod in ADDONS), filename)
            archive.writestr(ZipInfo(filename), payload.encode("utf-8"), compress_type=ZIP_DEFLATED)
    with ZipFile(buffer) as archive:
        require(archive.testzip() is None and set(archive.namelist()) == contents.keys(), path)
        for filename, obj in contents.items():
            require(json.loads(archive.read(filename)) == obj, filename)
    path.write_bytes(buffer.getvalue())
    print(f"{path} ({len(contents)} files)")


def main():
    require({p.stem for p in (DATA / "productivebees").glob("*.json")} == CORE | OPTIONAL.keys() | EXCLUDED,
            "unexpected bee list")
    packs = {"core": {}, "optional": {}}
    for tag in ("block", "item"):
        packs["core"][f"data/example/tags/{tag}s/resource_flowers.json"] = json.loads(
            (DATA / f"tags/{tag}/resource_flowers.json").read_bytes())
    for path in sorted((DATA / "recipe").rglob("*.json")):
        recipe = json.loads(path.read_bytes())
        bee = convert(recipe)
        if bee in EXCLUDED:
            continue
        group = "core" if bee in CORE else "optional"
        if group == "optional":
            require({"type": "forge:mod_loaded", "modid": OPTIONAL[bee]} in recipe["conditions"], path)
        # PB 12's bee_exists tests the definition's own conditions. Guard every
        # example parent too, including the ProjectE parent of lightning_ehv.
        refs = set(re.findall(r'"example:([a-z0-9_]+)"', json.dumps(recipe)))
        require(refs <= (CORE if group == "core" else CORE | OPTIONAL.keys()), path)
        guards = {c["bee"] for c in recipe["conditions"] if c["type"] == "productivebees:bee_exists"}
        require(all(f"example:{ref}" in guards for ref in refs), path)
        packs[group]["data/example/recipes/" + path.relative_to(DATA / "recipe").as_posix()] = recipe

    OUT.mkdir(parents=True, exist_ok=True)
    for group, names, total in (("core", CORE, 74), ("optional", OPTIONAL.keys(), 62)):
        pack = packs[group]
        counts = Counter(v["type"] for k, v in pack.items() if "/recipes/" in k)
        require(counts.total() == total, counts)
        print(f"{group}: {len(names)} bees, {total} recipes {dict(counts)}")
        for name in sorted(names):
            require(f"data/example/recipes/acquisition/{name}.json" in pack, name)
            pack[f"data/example/productivebees/{name}.json"] = definition(name)
        write_pack(group, "datapack", pack)
        assets = {}
        for lang in ("en_us", "zh_cn"):
            source = json.loads((LANG / f"{lang}.json").read_bytes())
            keys = [f"entity.productivebees.{name}_bee" for name in sorted(names)]
            assets[f"assets/productivebees/lang/{lang}.json"] = {k: source[k] for k in keys}
        write_pack(group, "resourcepack", assets)


if __name__ == "__main__":
    main()
