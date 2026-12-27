"""Build the KubeJS 6 installation from the verified Forge/PB12 data and language packs."""

from io import BytesIO
import json
from pathlib import Path
import re
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


OUT = Path(__file__).resolve().parents[3] / "build/forge-examples"
NAME = "resource-bees-forge-1.20.1"
SCRIPT = "kubejs/server_scripts/genesis_resource_bees.js"


def require(ok, detail):
    if not ok:
        raise ValueError(f"Unexpected Forge example input: {detail}")


def read_pack(group, kind):
    path = OUT / f"{NAME}-{group}-{kind}.zip"
    if not path.is_file():
        raise FileNotFoundError("Run python examples/resource-bees/export_forge_1201.py first")
    with ZipFile(path) as pack:
        require(pack.testzip() is None and len(set(pack.namelist())) == len(pack.namelist()), path)
        require(json.loads(pack.read("pack.mcmeta"))["pack"]["pack_format"] == 15, path)
        return {name: json.loads(pack.read(name)) for name in pack.namelist() if name != "pack.mcmeta"}


def script(recipes):
    # KubeJS 6 event.custom goes through its schema and calls the serializer directly. That route
    # does not evaluate arbitrary Forge conditions. Register virtual data *before* recipe loading
    # so PB's bee_exists and Forge's strict cage ingredient use their normal datapack pipeline.
    lines = ["// Forge 1.20.1 + KubeJS 6. Keep kubejs/data. Do not also install the example datapacks.",
             "// 保留 kubejs/data 内的蜂种和标签。请勿同时安装示例数据包。",
             "ServerEvents.highPriorityData(event => {"]
    for path, recipe in sorted(recipes.items()):
        inputs = json.dumps(recipe, ensure_ascii=False, allow_nan=False, indent=2).replace("\n", "\n  ")
        lines.append(f"  event.addJson('{path}', {inputs})")
    lines.append("})")
    return "\n\n".join(lines) + "\n"


def collect():
    data, recipes = {}, {}
    languages = {f"assets/productivebees/lang/{lang}.json": {} for lang in ("en_us", "zh_cn")}
    for group, bees, count in (("core", 16, 74), ("optional", 14, 62)):
        names, before = set(), len(recipes)
        for name, obj in read_pack(group, "datapack").items():
            if re.fullmatch(r"data/example/recipes/[a-z0-9_/]+\.json", name):
                path = name.replace("data/example/", "example:")
                require(path not in recipes and obj.get("conditions"), name)
                recipes[path] = obj
                continue
            bee = re.fullmatch(r"data/example/productivebees/([a-z0-9_]+)\.json", name)
            if bee:
                names.add(f"entity.productivebees.{bee[1]}_bee")
            else:
                require(group == "core" and name in ("data/example/tags/blocks/resource_flowers.json",
                                                      "data/example/tags/items/resource_flowers.json"), name)
            require(name not in data, name)
            data[name] = obj
        require(len(names) == bees and len(recipes) - before == count, group)
        resources = read_pack(group, "resourcepack")
        require(resources.keys() == languages.keys(), resources.keys())
        for name, labels in resources.items():
            require(names == labels.keys() and not names.intersection(languages[name]), name)
            require(all(isinstance(value, str) and value.strip() for value in labels.values()), name)
            languages[name].update(labels)
    require(len(data) == 32, data.keys())
    data.update(languages)
    files = {"kubejs/" + name: json.dumps(obj, indent=2, ensure_ascii=False, allow_nan=False) + "\n"
             for name, obj in data.items()}
    files[SCRIPT] = script(recipes)
    return files


def main():
    files = collect()
    archive = BytesIO()
    with ZipFile(archive, "w") as out:
        for path, text in sorted(files.items()):
            out.writestr(ZipInfo(path), text.encode("utf-8"), compress_type=ZIP_DEFLATED)
    with ZipFile(archive) as check:
        require(check.testzip() is None and set(check.namelist()) == files.keys(), "archive contents")
        for path, text in files.items():
            require(check.read(path).decode("utf-8") == text, path)
    path = OUT / f"{NAME}-kubejs.zip"
    path.write_bytes(archive.getvalue())
    print(f"{path} (30 bee definitions, 2 tags, 2 languages, 136 scripted recipes before conditions)")


if __name__ == "__main__":
    main()
