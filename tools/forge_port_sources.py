"""Source-level checks for the PBG port. These inspect declarations, not runtime behaviour."""
from __future__ import annotations

import hashlib
import json
import re
from pathlib import Path

if __package__:
    from .forge_port_config import extract_config
    from .forge_port_java import compact, parse, split
else:
    from forge_port_config import extract_config
    from forge_port_java import compact, parse, split

PACKAGE = Path('src/main/java/com/ayoshiko/productivebeesgenesis')
REGISTRIES = {'BLOCKS': 'blocks', 'ITEMS': 'items', 'CUSTOM_STATS': 'stats', 'CREATIVE_MODE_TABS': 'tabs'}
MENU_HELPERS = {'registerMachineContainer', 'registerApiaryContainer', 'registerApiaryFactoryContainer'}
METHODS = MENU_HELPERS | {'playToClient', 'playToServer', 'register', 'registerMenu', 'registerShader',
                         'mekBuilder', 'builder'}
GROUPS = (*REGISTRIES.values(), 'block_entities', 'menus', 'recipe_types', 'recipe_serializers',
          'ingredients', 'network', 'screens', 'geometry_loaders', 'shaders', 'ui_files', 'ui_keys')
# Only literal UI references. Dynamic translation suffixes are excluded from the comparison.
UI_KEY = re.compile(r'"(?:[a-zA-Z_0-9]+\.)*productivebeesgenesis\.[a-zA-Z0-9_.:/-]*[a-zA-Z0-9_]"\Z')


def walk(tokens):
    """Yield the enclosing token list so a local binding cannot leak into another method."""
    for index, token in enumerate(tokens):
        yield tokens, index, token
        if token.body:
            yield from walk(token.body)


def binding(scope, index, name):
    for i in range(index - 2, -1, -1):
        if scope[i].text == name and scope[i + 1].text == '=':
            for end in range(i + 2, index):
                if scope[end].text == ';':
                    return compact(scope[i + 2:end])
    return None


def location_id(expr):
    match = re.fullmatch(r'(?:newResourceLocation|ResourceLocation\.(?:parse|fromNamespaceAndPath))'
                         r'\((?:ProductiveBeesGenesis\.MOD_ID,)?"(?:productivebeesgenesis:)?([\w/.-]+)"\)', expr)
    if not match:
        raise ValueError(f'unrecognized project id {expr}')
    return match[1]


def registry_name(expr, scope, index):
    if expr in ('registryName', 'name'):
        expr = binding(scope, index, expr)
    if expr and re.fullmatch(r'"[a-z0-9_./-]+"', expr):
        return json.loads(expr)
    if expr:
        match = re.fullmatch(r'tier\.(get\w+Tier)\(\)\.getLowerName\(\)\+"([a-z_]+)"', expr)
        if match:
            return '{' + match[1] + '}' + match[2]
    raise ValueError(f'unrecognized registry expression {expr}')


def extract_source(result, file, source, is_ui, constants, language_keys):
    """Read the two registration dialects used by the maintained and Forge branches."""
    tokens = parse(source, file)
    for scope, i, token in walk(tokens):
        method = token.text
        if is_ui and method.startswith('"') and UI_KEY.fullmatch(method):
            key = method[1:-1].replace('designer.option.neoforge:mod_loaded', 'designer.option.forge:mod_loaded')
            # A language entry can be referenced by multiple screens. Keep the first location per file.
            if key in language_keys:
                result['ui_keys'].setdefault(f'{file}#{key}', {'value': key, 'file': file, 'line': token.line})
        if method not in METHODS or i + 1 >= len(scope) or scope[i + 1].text != '(':
            continue
        receiver = scope[i - 2].text if i >= 2 and scope[i - 1].text == '.' else ''
        if method in ('playToClient', 'playToServer') and (i == 0 or scope[i - 1].text != '.'):
            continue  # A compatibility facade may declare these methods.
        if method not in MENU_HELPERS and method not in ('playToClient', 'playToServer') and receiver not in (
                *REGISTRIES, 'MENU_TYPES', 'BLOCK_ENTITIES', 'event', 'MenuScreens', 'ForgeNetwork', 'CraftingHelper'):
            continue
        args = [compact(arg) for arg in split(scope[i + 1].body)]
        if not args:
            continue
        first = args[0]

        def record(group, key, value=True):
            if not key or key in result[group]:
                raise ValueError(f'duplicate or empty {group} registration {key!r}')
            result[group][key] = {'value': value, 'file': file, 'line': token.line}

        try:
            if method in ('playToServer', 'playToClient') or (receiver == 'ForgeNetwork' and method == 'register'):
                forge = method == 'register'
                if forge and file.endswith('/port/RegisterPayloadHandlersEvent.java') and first == '(Class<T>)nested':
                    # Forwarding adapter. Its callers are counted via playToServer / playToClient.
                    continue
                payload = re.fullmatch(r'([\w.]+)\.' + ('class' if forge else 'TYPE'), first)
                if not payload:
                    raise ValueError(f'unrecognized packet class {first}')
                direction = method.removeprefix('playTo').lower()
                if forge:
                    match = re.fullmatch(r'(?:net\.minecraftforge\.network\.)?NetworkDirection\.PLAY_TO_(SERVER|CLIENT)', args[-1])
                    if not match:
                        raise ValueError(f'unrecognized packet direction {args[-1]}')
                    direction = match[1].lower()
                record('network', f'{Path(file).stem}.{payload[1]}', direction)
            elif receiver in REGISTRIES and method == 'register' and len(args) >= 2:
                record(REGISTRIES[receiver], registry_name(first, scope, i))
            elif receiver == 'BLOCK_ENTITIES' and method in ('builder', 'mekBuilder'):
                block = re.search(r'\bModBlocks\.(\w+)', first)
                if block:
                    key = block[1]
                elif 'deferredBlock' in first:
                    key = binding(scope, i, 'deferredBlock')
                else:
                    raise ValueError(f'unrecognized block binding {first}')
                tile = re.search(r'new(TileEntity\w+)\(', args[1])
                if not tile:
                    raise ValueError(f'unrecognized block entity {args[1]}')
                record('block_entities', key, tile[1])
            elif method in MENU_HELPERS and first.startswith('"'):
                record('menus', registry_name(first, scope, i), args[1].removesuffix('.class'))
            elif receiver == 'MENU_TYPES' and method in ('register', 'registerMenu') and len(args) > 1:
                # The generic helpers register their 'name' parameter, already tracked at each call.
                if first == 'name' and binding(scope, i, 'name') is None and 'tileClass' in args[1]:
                    continue
                tile = re.search(r'(TileEntity\w+)\.class', args[1])
                if not tile:
                    raise ValueError(f'unrecognized menu tile {args[1]}')
                record('menus', registry_name(first, scope, i), tile[1])
            elif receiver == 'event' and method == 'register' and first in (
                    'Registries.RECIPE_TYPE', 'Registries.RECIPE_SERIALIZER', 'NeoForgeRegistries.INGREDIENT_TYPES.key()'):
                group = {'Registries.RECIPE_TYPE': 'recipe_types', 'Registries.RECIPE_SERIALIZER': 'recipe_serializers',
                         'NeoForgeRegistries.INGREDIENT_TYPES.key()': 'ingredients'}[first]
                record(group, constants[Path(file).stem] if args[1] == 'ID' else location_id(args[1]))
            elif receiver == 'CraftingHelper' and method == 'register' and first.endswith('.ID'):
                record('ingredients', constants[first.removesuffix('.ID')])
            elif method == 'registerShader':
                shader = re.fullmatch(r'newShaderInstance\(event\.getResourceProvider\(\),(.+),DefaultVertexFormat\.(\w+)\)', first)
                if not shader:
                    raise ValueError(f'unrecognized shader {first}')
                record('shaders', location_id(shader[1]), shader[2])
            elif method == 'register' and (receiver == 'MenuScreens' or receiver == 'event') and len(args) > 1:
                menu = re.fullmatch(r'(?:\(MenuType\))?(\w+\.\w+)\.get\(\)', first)
                if menu and ('Gui' in args[1] or receiver == 'MenuScreens'):
                    screen = re.search(r'(Gui\w+)::new|new(Gui\w+)', args[1])
                    if not screen:
                        raise ValueError(f'unrecognized screen {args[1]}')
                    record('screens', menu[1], screen[1] or screen[2])
                elif args[1].startswith('newGeometryLoader'):
                    record('geometry_loaders', json.loads(first) if first.startswith('"') else location_id(first),
                           args[1].removeprefix('new').removesuffix('()'))
        except (IndexError, KeyError, ValueError) as error:
            raise ValueError(f'{file}:{token.line}: {error}') from error


def extract_sources(root, language_keys):
    directory = root / PACKAGE
    if not directory.is_dir():
        raise ValueError(f'{root}: missing {PACKAGE}')
    result = {name: {} for name in GROUPS}
    files = {}
    constants = {}
    candidates = []
    for path in sorted(directory.rglob('*.java')):
        raw = path.read_bytes()
        file = path.relative_to(root).as_posix()
        name = path.relative_to(directory).as_posix()
        files[name] = {'file': file, 'sha256': hashlib.sha256(raw.replace(b'\r\n', b'\n')).hexdigest()}
        is_ui = name.startswith(('client/screen/', 'client/gui/', 'client/resource/')) or path.stem.startswith('Gui')
        if is_ui and path.name != 'package-info.java':
            result['ui_files'][name] = {'file': file, 'line': 1, 'value': True}
        source = raw.decode('utf-8-sig')
        if path.stem in ('ResourceProductionRecipe', 'ResourceCentrifugeRecipe', 'EmptyBeeCageIngredient'):
            for scope, index, token in walk(parse(source, file)):
                if token.text == 'ID' and index and scope[index - 1].text == 'ResourceLocation':
                    constants[path.stem] = location_id(binding(scope, len(scope), 'ID'))
        if is_ui or any(s in source for s in ('register', 'playTo', 'BLOCK_ENTITIES')):
            candidates.append((file, source, is_ui))
    for file, source, is_ui in candidates:
        extract_source(result, file, source, is_ui, constants, language_keys)
    result['config'] = extract_config(root)
    for group, rows in result.items():
        if not rows:
            raise ValueError(f'{root}: no {group} declarations recognized, check the source layout')
    return files, result


def compare_sources(reference, port, language_keys):
    ref_files, ref = extract_sources(reference, language_keys)
    port_files, dst = extract_sources(port, language_keys)
    common = ref_files.keys() & port_files.keys()
    files = {'reference': ref_files, 'port': port_files, 'missing': sorted(ref_files.keys() - port_files.keys()),
             'extra': sorted(port_files.keys() - ref_files.keys()),
             'changed': sorted(k for k in common if ref_files[k]['sha256'] != port_files[k]['sha256'])}
    categories = {}
    for group, a in ref.items():
        b = dst[group]
        categories[group] = {'reference': a, 'port': b, 'missing': sorted(a.keys() - b.keys()),
                             'extra': sorted(b.keys() - a.keys()),
                             'changed': sorted(k for k in a.keys() & b.keys() if a[k]['value'] != b[k]['value'])}
    return {'files': files, 'declarations': categories}
