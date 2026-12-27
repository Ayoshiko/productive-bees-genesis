"""Check the distributable KubeJS example after running both exporters. Uses Python's standard library."""

import itertools
import json
import re
import unittest
from zipfile import ZipFile

from export_kubejs import NAME, OUT, SCRIPT, collect, read_pack


ADDONS = ("ae2", "ae2lt", "ars_nouveau", "industrialforegoingsouls", "pneumaticcraft", "projecte")


def read_script(source):
    # Only permit the exact high-priority data event and literal JSON calls. No script evaluation.
    lines = [line for line in source.splitlines() if line.strip() and not line.startswith("//")]
    if lines[0] != "ServerEvents.highPriorityData(event => {" or lines[-1] != "})":
        raise ValueError("Missing KubeJS 6 data event")
    recipe = re.compile(r"  event\.addJson\('(example:recipes/[a-z0-9_/]+\.json)', (\{.*?\n  \})\)\n", re.S)
    body = "\n".join(lines[1:-1]) + "\n"
    pos, recipes = 0, {}
    while pos < len(body):
        match = recipe.match(body, pos)
        if not match or match[1] in recipes:
            raise ValueError(f"Missing or duplicate literal recipe near {body[pos:pos + 80]}")
        recipes[match[1]] = json.loads(match[2])
        pos = match.end()
    return recipes


def enabled(conditions, mods, bees):
    for condition in conditions:
        if condition["type"] == "forge:mod_loaded":
            if condition["modid"] not in mods:
                return False
        elif condition["type"] == "productivebees:bee_exists":
            if condition["bee"].startswith("example:") and condition["bee"] not in bees:
                return False
        else:
            raise ValueError(f"Unrecognized condition {condition}")
    return True


class KubeJSExampleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with ZipFile(OUT / f"{NAME}-kubejs.zip") as pack:
            cls.files = {name: pack.read(name).decode("utf-8") for name in pack.namelist()}
            if len(cls.files) != len(pack.namelist()):
                raise ValueError("Duplicate archive paths")
        cls.recipes = read_script(cls.files[SCRIPT])
        cls.bees = {"example:" + name.rsplit("/", 1)[1][:-5]: json.loads(text)
                    for name, text in cls.files.items() if name.startswith("kubejs/data/example/productivebees/")}

    def test_exact_pack_contents(self):
        self.assertEqual(collect(), self.files)
        self.assertEqual(35, len(self.files))
        self.assertEqual(30, len(self.bees))
        self.assertEqual(136, len(self.recipes))
        expected = {name.replace("data/example/", "example:"): obj for group in ("core", "optional")
                    for name, obj in read_pack(group, "datapack").items() if "/recipes/" in name}
        self.assertEqual(expected, self.recipes)
        self.assertEqual([SCRIPT], [path for path in self.files if path.endswith(".js")])

    def test_all_dependency_combinations(self):
        for flags in itertools.product((False, True), repeat=len(ADDONS)):
            with self.subTest(flags=flags):
                mods = {mod for mod, present in zip(ADDONS, flags) if present} | {"productivebees"}
                bees = {id_ for id_, obj in self.bees.items() if enabled(obj.get("conditions", ()), mods, set())}
                active = {path: obj for path, obj in self.recipes.items() if enabled(obj["conditions"], mods, bees)}
                self.assertEqual(16 + 2 * sum(flags) + 2 * flags[1], len(bees))
                self.assertEqual(bees, {"example:" + path.rsplit("/", 1)[1][:-5] for path in active
                                        if "/acquisition/" in path})
                for path, obj in active.items():
                    refs = set(re.findall(r'"(example:[a-z0-9_]+)"', json.dumps(obj)))
                    self.assertTrue(refs <= bees, (path, refs - bees))
                self.assertEqual("ae2lt" in mods and "projecte" in mods,
                                 "example:recipes/bee_breeding/lightning_ehv.json" in active)
                if not any(flags):
                    self.assertEqual(74, len(active))
                if all(flags):
                    self.assertEqual(136, len(active))

    def test_script_rejects_duplicate_or_unexpected_calls(self):
        source = self.files[SCRIPT]
        first = source[source.index("  event.addJson"):source.index("\n  })") + 5]
        with self.assertRaises(ValueError):
            read_script(source.replace(first, first + "\n" + first))
        with self.assertRaises(ValueError):
            read_script(source.replace("event.addJson", "event.custom", 1))


if __name__ == "__main__":
    unittest.main()
