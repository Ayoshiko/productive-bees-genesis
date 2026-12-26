"""Regression tests for the offline config comparison. Run with unittest discovery."""
import json
from pathlib import Path
import tempfile
from textwrap import dedent
import unittest

if __package__:
    from .forge_port_config import extract_config
    from .forge_port_java import Token, compact, parse, split
else:
    from forge_port_config import extract_config
    from forge_port_java import Token, compact, parse, split


class JavaTokenTest(unittest.TestCase):
    def test_nested_groups_literals_and_lines(self):
        tokens = parse('''/* ignored
                         ) */ call("//,", ','), // ]
                         new int[]{1, 2}, a[b(i, j)],''', 'Example.java')
        parts = split(tokens)
        self.assertIsInstance(parts[0][0], Token)
        self.assertEqual([p[0].line for p in parts], [2, 3, 3])
        self.assertEqual([compact(p, separate_words=True) for p in parts],
                         ["call(\"//,\",',')", 'new int[]{1,2}', 'a[b(i,j)]'])
        self.assertEqual(compact(parts[1]), 'newint[]{1,2}')
        first, second = split(parse('x; x;', 'Example.java'), ';')
        self.assertEqual(len({first[0], second[0]}), 2)

    def test_unbalanced_group_reports_file_and_line(self):
        for source, message in [('(\n]', 'unexpected ]'), ('\n{\n', 'unclosed {')]:
            with self.subTest(source=source):
                with self.assertRaises(ValueError) as error:
                    parse(source, 'Example.java')
                self.assertEqual(str(error.exception), 'Example.java:2: ' + message)


class ConfigExtractionTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.config = self.root / 'src/main/java/com/ayoshiko/productivebeesgenesis/config'
        self.config.mkdir(parents=True)

    def write(self, name, content):
        (self.config / f'{name}.java').write_text(dedent(content).strip() + '\n', encoding='utf-8')

    def client(self, body):
        self.write('ClientConfig', 'class ClientConfig { ClientConfig(ForgeConfigSpec.Builder builder) {\n'
                   + dedent(body).strip() + '\n} }')

    def values(self):
        result = extract_config(self.root)
        json.dumps(result, allow_nan=False)
        return {key: entry['value'] for key, entry in result.items()}

    def test_literals_supplier_comments_and_location(self):
        self.write('Limits', '''
            class Limits {
                static final int LOWER = 2;
                static final int DEFAULT = LOWER;
                static final long SMALL_LONG = 3L;
                static final Set<String> TYPES = Set.of("cold", "warm");
            }''')
        self.client(r'''
            /* builder.push("shadow");
               builder.define("ghost", true); */
            builder.comment("// literal: builder.pop() and \"quoted\"").push("section");
            // builder.define("ignored", 42);
            builder.defineInRange("size", Limits.DEFAULT, Limits.LOWER, 20_000);
            builder.defineInRange("long", Limits.SMALL_LONG, 0L, Long.MAX_VALUE);
            builder.defineInRange("decimal", 2.147483647E9D, 0D, (double) Integer.MAX_VALUE);
            builder.defineListAllowEmpty("biomes", () -> List.of("x, y", "a://z", "b/* */c"),
                     () -> "initial", text -> Limits.TYPES.contains(text));
            builder.pop();
        ''')
        raw = extract_config(self.root)
        self.assertEqual(raw['client.section.size']['line'], 6)
        self.assertEqual(raw['client.section.size']['file'], 'src/main/java/com/ayoshiko/productivebeesgenesis/config/ClientConfig.java')
        items = self.values()
        self.assertEqual(len(items), 4)
        self.assertEqual(items['client.section.size'], {'type': 'int', 'default': 2, 'min': 2, 'max': 20000})
        self.assertEqual(items['client.section.long']['max'], 2**63 - 1)
        self.assertEqual(items['client.section.long']['type'], 'long')
        self.assertIsInstance(items['client.section.decimal']['max'], float)
        self.assertEqual(items['client.section.decimal']['default'], 2147483647.0)
        biomes = items['client.section.biomes']
        self.assertEqual(biomes['default'], ['x, y', 'a://z', 'b/* */c'])
        self.assertEqual(biomes['min_length'], 0)
        self.assertEqual(biomes['new_element'], 'initial')
        self.assertEqual(biomes['constants']['Limits.TYPES'], ['cold', 'warm'])

    def test_delegation_interleaved_scopes_and_enums(self):
        self.write('CommonConfig', '''
            class CommonConfig { CommonConfig(ModConfigSpec.Builder builder) { builder.define("mode", true); } }
        ''')
        self.write('Modes', '''
            class Modes { enum Mode { ON, OFF } static final Mode DEFAULT = Mode.OFF; }
        ''')
        self.write('ServerConfig', '''
            class ServerConfig {
                ServerConfig(ModConfigSpec.Builder builder, ModConfigSpec.Builder machineBuilder,
                             ModConfigSpec.Builder capacityBuilder) {
                    builder.defineEnum("mode", Modes.DEFAULT);
                    machineBuilder.push("apiary");
                    capacityBuilder.push("sizes");
                    this.registry.registerApiary(machineBuilder, capacityBuilder);
                    capacityBuilder.pop(); machineBuilder.pop();
                }
            }''')
        self.write('Registry', '''
            class Registry {
                void registerApiary(ModConfigSpec.Builder builder, ModConfigSpec.Builder capacityBuilder) {
                    builder.push("basic"); capacityBuilder.push("limit");
                    builder.define("mode", 2);
                    builder.pop(); capacityBuilder.define("mode", 4); capacityBuilder.pop();
                }
            }''')
        items = self.values()
        self.assertEqual(len(items), 4)
        self.assertIs(items['common.mode']['default'], True)
        self.assertEqual(items['server.gameplay.mode'], {'type': 'enum', 'default': 'OFF', 'choices': ['ON', 'OFF']})
        self.assertEqual(items['server.machines.apiary.basic.mode']['default'], 2)
        self.assertEqual(items['server.capacities.sizes.limit.mode']['default'], 4)

    def test_server_scope_follows_the_built_spec_and_delegated_parameters(self):
        self.write('ModConfig', '''
            class ModConfig {
                static {
                    SERVER = new ServerConfig(c, a, b);
                    GAMEPLAY_SERVER_SPEC = a.build();
                    MACHINES_SERVER_SPEC = b.build();
                    CAPACITIES_SERVER_SPEC = c.build();
                }
            }''')
        self.write('ServerConfig', '''
            class ServerConfig {
                ServerConfig(ForgeConfigSpec.Builder x, ForgeConfigSpec.Builder y, ForgeConfigSpec.Builder z) {
                    x.define("tank", 4); y.define("enabled", true); create(z, "speed");
                }
                void create(ForgeConfigSpec.Builder builder, String key) { builder.define(key, 7); }
            }''')
        self.assertEqual(set(self.values()), {'server.capacities.tank', 'server.gameplay.enabled', 'server.machines.speed'})
        self.write('ModConfig', '''
            class ModConfig { static { SERVER = new ServerConfig(a, a, b); GAMEPLAY_SERVER_SPEC = a.build(); } }
        ''')
        with self.assertRaisesRegex(ValueError, 'unresolved server builder bindings'):
            self.values()

    def test_traits_and_window_arrays_use_real_loop_body(self):
        self.client('''
            for (String trait : new String[]{"red", "green"}) {
                traits.put(trait, builder.translation("prefix." + trait).define(trait, true));
            }
            windows.registerAll(builder);
        ''')
        self.write('Windows', '''
            class Windows {
                static final String[] WINDOW_NAMES = {"window_a", "window_b",};
                void registerAll(ForgeConfigSpec.Builder builder) {
                    builder.push("windows");
                    for (String name : WINDOW_NAMES) {
                        builder.push(name);
                        new Entry(builder.defineInRange("x", Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE),
                                  builder.defineInRange("y", -4, -100, 200), builder.define("pinned", true));
                        builder.pop();
                    }
                    builder.pop();
                }
            }''')
        items = self.values()
        self.assertEqual(len(items), 8)
        for key in ('red', 'green'):
            self.assertIs(items[f'client.{key}']['default'], True)
        for window in ('a', 'b'):
            path = f'client.windows.window_{window}.'
            self.assertEqual(items[path + 'x']['min'], -(2**31))
            self.assertEqual(items[path + 'y']['default'], -4)
            self.assertIs(items[path + 'pinned']['default'], True)

    def test_unknown_dynamic_code_or_collision_is_never_silent(self):
        self.write('Dynamic', '''
            class Dynamic { void add(ForgeConfigSpec.Builder b, String k) { b.define(k, true); } }
        ''')
        for statement, error in [
            ('dynamic.add(builder, unknownKey());', 'unsupported configuration expression'),
            ('builder.define(dynamic(), false);', 'unsupported configuration expression'),
            ('builder.define("x", Unknown.VALUE);', 'unsupported configuration expression'),
            ('builder.defineList("x", () -> defaults(), v -> true);', 'unsupported configuration expression'),
            ('builder.pop();', 'invalid pop'),
            ('builder.push("bad");', 'unclosed'),
            ('builder.define("x", true); builder.define("x", false);', 'duplicate config path'),
            ('for (String k : dynamicKeys()) { builder.define(k, true); }', 'unsupported configuration expression'),
            ('if (enabled) builder.define("x", true);', 'conditional builder registration'),
            ('alternate.define("x", true);', 'unvisited configuration registration'),
            ('registry.registerMissing(builder);', 'cannot resolve builder delegation'),
        ]:
            with self.subTest(statement=statement):
                self.client('dynamic.add(builder, "good"); ' + statement)
                with self.assertRaisesRegex(ValueError, error):
                    extract_config(self.root)

    def write_matrix(self, neo=False, processes=5, second_index=1):
        self.write('FactoryTierKey', f'''
            enum FactoryTierKey {{
                ADVANCED("advanced", "mek", {second_index}, false, {processes}, 100, 200, 300, 400),
                BASIC("basic", "mek", 0, false, 3, 10, 20, 30, 40),
                PLUS("plus", "extra", 0, true, 12, 11, 21, 31, 41);
                static final List<String> CONFIG_GROUPS = List.of("mek", "extra");
            }}''')
        definition = '''
            .defineList(List.of(group), () -> groupDefaults, () -> 1,
                FactoryTierConfigValues::isValidMultiplier, ModConfigSpec.Range.of(tiers.size(), tiers.size()))
        ''' if neo else '''
            .<List<? extends Integer>>define(List.of(group), groupDefaults,
                value -> value instanceof List<?> list && list.size() == tiers.size()
                && list.stream().allMatch(FactoryTierConfigValues::isValidMultiplier))
        '''
        self.write('FactoryTierConfigValues', '''
            class FactoryTierConfigValues {
                static void register(ForgeConfigSpec.Builder builder, String translationPrefix, ToIntFunction<FactoryTierKey> defaults) {
                    for (String group : FactoryTierKey.configGroups()) {
                        var tiers = FactoryTierKey.groupTiers(group);
                        var groupDefaults = tiers.stream().map(defaults::applyAsInt).toList();
                        values.put(group, builder.translation(translationPrefix + group) DEFINITION);
                    }
                }
                static boolean isValidMultiplier(Object value) { return value instanceof Integer integer && integer >= 1; }
            }'''.replace('DEFINITION', definition))
        self.write('ServerConfig', '''
            class ServerConfig {
                ServerConfig(ForgeConfigSpec.Builder b, ForgeConfigSpec.Builder m, ForgeConfigSpec.Builder c) {
                    c.push("out"); FactoryTierConfigValues.register(c, "ignored", FactoryTierKey::centrifugeOutputStackDefault); c.pop();
                    c.push("in"); FactoryTierConfigValues.register(c, "ignored", FactoryTierKey::centrifugeInputStackDefault); c.pop();
                    c.push("fluid"); FactoryTierConfigValues.register(c, "ignored", FactoryTierKey::centrifugeFluidTankDefault); c.pop();
                    c.push("hive"); FactoryTierConfigValues.register(c, "ignored", FactoryTierKey::apiaryOutputStackDefault); c.pop();
                }
            }''')

    def test_four_matrix_columns_sorted_by_index_with_parallelism(self):
        self.write_matrix()
        forge = self.values()
        self.assertEqual(len(forge), 8)
        for i, name in enumerate(('out', 'in', 'fluid', 'hive'), 1):
            prefix = f'server.capacities.{name}.'
            self.assertEqual(forge[prefix + 'mek']['default'], [10*i, 100*i])
            self.assertEqual(forge[prefix + 'mek']['tiers'], ['basic', 'advanced'])
            self.assertEqual(forge[prefix + 'mek']['processes'], [3, 5])
            self.assertEqual(forge[prefix + 'extra']['default'], [10*i + 1])
            self.assertEqual(forge[prefix + 'extra']['max_length'], 1)
        self.write_matrix(neo=True)
        neo = self.values()
        for key in neo:
            self.assertEqual(neo[key].pop('new_element'), 1)
        self.assertEqual(neo, forge)
        self.write_matrix(processes=17)
        self.assertEqual(self.values()['server.capacities.out.mek']['processes'], [3, 17])
        for bad_index in (0, 3):
            with self.subTest(index=bad_index):
                self.write_matrix(second_index=bad_index)
                with self.assertRaisesRegex(ValueError, 'group index|noncontiguous'):
                    extract_config(self.root)

    def test_new_dynamic_matrix_transform_is_reported(self):
        self.write_matrix()
        file = self.config / 'FactoryTierConfigValues.java'
        original = file.read_text(encoding='utf-8')
        file.write_text(original.replace('.map(defaults', '.filter(this::enabled).map(defaults'), encoding='utf-8')
        with self.assertRaisesRegex(ValueError, r'FactoryTierConfigValues.java:\d+: unsupported factory default mapping'):
            self.values()
        file.write_text(original, encoding='utf-8')
        file = self.config / 'FactoryTierKey.java'
        original = file.read_text(encoding='utf-8')
        file.write_text(original.replace('static final List', 'int parallelProcesses() { return processes * 2; } static final List'),
                        encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'unsupported tier mapping in parallelProcesses'):
            self.values()

    def test_current_tree_sources_are_locatable(self):
        root = Path(__file__).resolve().parents[1]
        items = extract_config(root)
        for key, entry in items.items():
            lines = (root / entry['file']).read_text(encoding='utf-8').splitlines()
            self.assertGreater(entry['line'], 0, key)
            self.assertRegex(lines[entry['line'] - 1], 'define|register', key)
        self.assertIn('client.window_positions.window_resource_sides.pinned', items)
        self.assertIn('server.gameplay.bee_attributes.coldResistant', items)
        self.assertIn('server.machines.mek_apiary.basic.energyPerTick', items)
        self.assertIn('server.capacities.mek_centrifuge.input_stack_multiplier.evolved_mekanism_extras', items)


if __name__ == '__main__':
    unittest.main()
