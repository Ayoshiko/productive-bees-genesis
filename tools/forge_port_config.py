"""Extract PBG's registered Forge / NeoForge config keys without executing Java.

Walk the config builders from their constructors, including section factories. Only
literal expressions and the project's finite loops are supported. An unvisited
registration or an unsupported expression is an error, never a missing key.
"""
from __future__ import annotations

import json
import math
import re
from dataclasses import dataclass, field
from pathlib import Path

if __package__:
    from .forge_port_java import Token, compact, parse, split
else:
    from forge_port_java import Token, compact, parse, split


_LIMITS = {
    'Integer.MIN_VALUE': -(2 ** 31), 'Integer.MAX_VALUE': 2 ** 31 - 1,
    'Long.MIN_VALUE': -(2 ** 63), 'Long.MAX_VALUE': 2 ** 63 - 1,
    'Double.MAX_VALUE': float.fromhex('0x1.fffffffffffffp+1023'),
}


def _registrations(tokens):
    for i, token in enumerate(tokens):
        if token.text.startswith('define') and i + 1 < len(tokens) and tokens[i + 1].text == '(':
            yield token
        if token.body:
            yield from _registrations(token.body)


@dataclass
class _Builder:
    scope: str
    path: list[str] = field(default_factory=list)


@dataclass
class _Method:
    owner: str
    params: list[str]
    body: list[Token]


class _Config:
    def __init__(self):
        self.files = {}
        self.constants = {}
        self.enums = {}
        self.methods = {}
        self.pending = {}
        self.result = {}
        self.multiplier_rule = ''
        self.tier_fields = ['configKey', 'configGroup', 'groupIndex', 'evolvedMekanism', 'parallelProcesses',
                            'centrifugeOutputStackDefault', 'centrifugeInputStackDefault',
                            'centrifugeFluidTankDefault', 'apiaryOutputStackDefault']
        self.server_scopes = ['server.gameplay', 'server.machines', 'server.capacities']

    def check_tier_method(self, name, args, body, line):
        # The matrix below interprets these accessors and this sort, so a new
        # transformation or filter must not silently reuse the old interpretation.
        if name == 'FactoryTierKey':
            self.tier_fields = [a[-1].text for a in args]
            return
        if name == 'configGroups':
            expected = 'returnCONFIG_GROUPS;'
        elif name == 'groupTiers':
            expected = ('returnArrays.stream(values()).filter(tier->tier.configGroup.equals(group))'
                        '.sorted(Comparator.comparingInt(FactoryTierKey::groupIndex)).toList();')
        elif name in self.tier_fields:
            expected = f'return{name};'
        else:
            return
        if compact(body).replace('java.util.', '') != expected:
            raise ValueError(f'{self.files["FactoryTierKey"]}:{line}: unsupported tier mapping in {name}')

    def server_bindings(self, body):
        # A constructor argument can be renamed or moved independently of the
        # field to which builder.build() assigns its finished configuration.
        bindings, arguments = {}, []
        for i, token in enumerate(body):
            if token.text != '{' or i == 0 or body[i - 1].text != 'static':
                continue
            for statement in split(token.body, ';'):
                expr = compact(statement)
                if match := re.fullmatch(r'([A-Z_]+)_SERVER_SPEC=(\w+)\.build\(\)', expr):
                    bindings[match[2]] = 'server.' + match[1].lower()
                if match := re.search(r'\bnewServerConfig\(([^()]*)\)$', expr):
                    arguments = match[1].split(',')
        if bindings or arguments:
            if not bindings or len(set(arguments)) != len(arguments) or set(bindings) != set(arguments):
                raise ValueError(f'{self.files["ModConfig"]}: unresolved server builder bindings')
            self.server_scopes = [bindings[arg] for arg in arguments]

    def read(self, root, file):
        owner = file.stem
        path = file.relative_to(root).as_posix()
        tokens = parse(file.read_text(encoding='utf-8-sig'), path)
        if not tokens:
            return
        self.files[owner] = path
        self.pending.update((t, path) for t in _registrations(tokens))
        body = next((t.body for t in tokens if t.text == '{'), [])
        if owner == 'ModConfig':
            self.server_bindings(body)
        # The top-level BalancePreset and FactoryTierKey enums and nested FilterMode.
        for container in (tokens, body):
            for i, token in enumerate(container[:-2]):
                if token.text == 'enum':
                    name = container[i + 1].text
                    enum_body = next(t.body for t in container[i + 2:] if t.text == '{')
                    entries = split(split(enum_body, ';')[0])
                    self.enums[name] = entries
        for statement in split(body, ';'):
            words = [t.text for t in statement]
            if '=' in words and 'static' in words and 'final' in words:
                eq = words.index('=')
                self.constants[f'{owner}.{words[eq - 1]}'] = statement[eq + 1:]
        for i, token in enumerate(body[1:-1], 1):
            if token.text != '(' or body[i + 1].text != '{':
                continue
            name = body[i - 1].text
            args = split(token.body)
            if owner == 'FactoryTierKey':
                self.check_tier_method(name, args, body[i + 1].body, token.line)
            if name == 'isValidMultiplier' and owner == 'FactoryTierConfigValues':
                self.multiplier_rule = compact(body[i + 1].body)
            if not any(len(a) >= 2 and a[-2].text == 'Builder' for a in args):
                continue
            key = (owner, name)
            if key in self.methods:
                raise ValueError(f'{path}:{token.line}: ambiguous configuration method {name}')
            self.methods[key] = _Method(owner, [a[-1].text for a in args], body[i + 1].body)

    def literal(self, tokens, owner, env, resolving=()):
        text = compact(tokens)
        if text in env:
            return env[text]
        if text in _LIMITS:
            return _LIMITS[text]
        if text in ('true', 'false'):
            return text == 'true'
        if len(tokens) == 1 and text.startswith('"'):
            return json.loads(text)
        if text.startswith('()->'):
            return self.literal(tokens[3:], owner, env, resolving)
        if len(tokens) == 1 and tokens[0].text == '(':
            return self.literal(tokens[0].body, owner, env, resolving)
        if text.startswith(('(double)', '(long)', '(int)')):
            cast = float if text.startswith('(double)') else int
            return cast(self.literal(tokens[1:], owner, env, resolving))
        number = text.replace('_', '')
        if re.fullmatch(r'[+-]?\d+[lL]?', number):
            return int(number.rstrip('lL'))
        if re.fullmatch(r'[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?[dDfF]?', number):
            value = float(number.rstrip('dDfF'))
            if math.isfinite(value):
                return value
        if text in ('List::of', 'Collections::emptyList', 'Collections.emptyList()'):
            return []
        if tokens and ((tokens[-1].text == '(' and compact(tokens[:-1]) in ('List.of', 'Set.of', 'Arrays.asList'))
                       or (tokens[-1].text == '{' and compact(tokens[:-1]) in ('', 'newString[]'))):
            return [self.literal(a, owner, env, resolving) for a in split(tokens[-1].body)]
        key = text if '.' in text else f'{owner}.{text}'
        if key in self.constants:
            if key in resolving:
                raise ValueError(f'cyclic constant {key}')
            return self.literal(self.constants[key], key.split('.')[0], {}, (*resolving, key))
        parts = text.split('.')
        if len(parts) >= 2 and parts[-2] in self.enums and parts[-1] in self.choices(parts[-2]):
            return parts[-1]
        raise ValueError(f'unsupported configuration expression {text!r}')

    def choices(self, enum):
        return [entry[0].text for entry in self.enums[enum]]

    def expanded_name(self, tokens, owner):
        # literal() already checked for cycles. Keep type information that a
        # decoded JSON integer or enum string alone cannot carry.
        text = compact(tokens)
        while True:
            key = text if '.' in text else f'{owner}.{text}'
            if key not in self.constants:
                return text
            text = compact(self.constants[key])
            owner = key.split('.')[0]

    def schema(self, owner, method, args, env):
        def value(expr):
            return self.literal(expr, owner, env)

        if len(args) < 2:
            raise ValueError(f'incomplete {method} call')
        default = value(args[1])
        kind = {str: 'string', bool: 'boolean', int: 'int', float: 'double', list: 'list'}[type(default)]
        default_name = self.expanded_name(args[1], owner)
        if kind == 'int' and re.search(r'(?:\d[lL]|Long\.(?:MAX|MIN)_VALUE|^\(long\).*)$', default_name):
            kind = 'long'
        item = {'type': kind, 'default': default}
        if method == 'defineInRange' and len(args) == 4:
            item.update(min=value(args[2]), max=value(args[3]))
        elif method == 'defineEnum' and len(args) == 2:
            enum = default_name.split('.')[-2]
            item.update(type='enum', choices=self.choices(enum))
        elif method in ('defineList', 'defineListAllowEmpty') and len(args) in (3, 4, 5):
            if kind != 'list':
                raise ValueError(f'not a list default: {default!r}')
            item.update(min_length=int(method == 'defineList'), validator=compact(args[2 if len(args) == 3 else 3], True))
            if len(args) >= 4 and compact(args[2]) != 'null':
                item['new_element'] = value(args[2])
            if len(args) == 5:
                if not compact(args[4][:-1]).endswith('Range.of'):
                    raise ValueError('unsupported list size range')
                start, end = split(args[4][-1].body)
                item.update(min_length=value(start), max_length=value(end))
        elif method == 'define' and len(args) in (2, 3):
            if len(args) == 3:
                item['validator'] = compact(args[2], True)
        else:
            raise ValueError(f'unsupported builder call {method} with {len(args)} arguments')
        if 'validator' in item:
            # Include static sets referenced by predicates, not only their Java field names.
            for key, expr in self.constants.items():
                if key in item['validator']:
                    item.setdefault('constants', {})[key] = self.literal(expr, key.split('.')[0], {})
        return item

    def matrix(self, selector):
        # groupTiers sorts by each group's explicit index. Enum order is not the TOML order.
        column = selector.removeprefix('FactoryTierKey::')
        if column == selector or not column.endswith('Default') or column not in self.tier_fields:
            raise ValueError(f'unknown tier default {selector}')
        groups = self.literal(self.constants['FactoryTierKey.CONFIG_GROUPS'], 'FactoryTierKey', {})
        by_group = {group: {} for group in groups}
        for entry in self.enums['FactoryTierKey']:
            if len(entry) != 2 or entry[1].text != '(':
                raise ValueError('unsupported FactoryTierKey entry')
            values = [self.literal(arg, 'FactoryTierKey', {}) for arg in split(entry[1].body)]
            row = dict(zip(self.tier_fields, values, strict=True))
            group, index = row['configGroup'], row['groupIndex']
            if group not in by_group or any(type(row[k]) is not int for k in ('parallelProcesses', column)):
                raise ValueError(f'invalid tier {entry[0].text} at FactoryTierKey.java:{entry[0].line}')
            if type(index) is not int or index in by_group[group]:
                raise ValueError(f'duplicate or invalid group index {group}[{index}]')
            by_group[group][index] = (row['configKey'], row['parallelProcesses'], row[column])
        for group in groups:
            rows = by_group[group]
            if not rows or sorted(rows) != list(range(len(rows))):
                raise ValueError(f'noncontiguous or empty tier group {group}')
            keys, processes, defaults = zip(*(rows[i] for i in range(len(rows))))
            yield {'group': group, 'groupDefaults': list(defaults), 'tiers.size()': len(keys),
                   'tiers': list(keys), 'processes': list(processes)}

    def matrix_constraints(self, item, env):
        # NeoForge uses a fixed-length defineList. Forge expresses that same
        # length as a predicate on the entire list. Reject unrecognized rewrites.
        rule = item.pop('validator').replace(' ', '')
        validator = 'FactoryTierConfigValues::isValidMultiplier'
        if rule == f'value->valueinstanceofList<?>list&&list.size()==tiers.size()&&list.stream().allMatch({validator})':
            item.update(min_length=env['tiers.size()'], max_length=env['tiers.size()'])
        elif rule != validator or 'max_length' not in item:
            raise ValueError(f'unknown factory list validation {rule}')
        match = re.fullmatch(r'returnvalueinstanceofIntegerinteger&&integer>=(\d+);', self.multiplier_rule)
        if not match:
            raise ValueError(f'unknown multiplier constraint {self.multiplier_rule}')
        item.update(element_min=int(match[1]), tiers=env['tiers'], processes=env['processes'])

    def chain(self, owner, tokens, i, env):
        builder = env[tokens[i].text]
        i += 1
        while i < len(tokens) and tokens[i].text == '.':
            i += 1
            if tokens[i].text == '<':  # e.g. .<List<? extends Integer>>define(...)
                depth = 0
                while True:
                    depth += (tokens[i].text == '<') - (tokens[i].text == '>')
                    i += 1
                    if not depth:
                        break
            token = tokens[i]
            name = token.text
            if tokens[i + 1].text != '(':
                raise ValueError(f'expected builder call at {name}')
            args = split(tokens[i + 1].body)
            i += 2
            if name in ('comment', 'translation'):
                continue
            if name == 'pop':
                count = self.literal(args[0], owner, env) if args else 1
                if len(args) > 1 or type(count) is not int or not 1 <= count <= len(builder.path):
                    raise ValueError(f'invalid pop({count}) in {builder.scope}')
                del builder.path[-count:]
                continue
            key = self.literal(args[0], owner, env)
            components = key.split('.') if isinstance(key, str) else key
            if not isinstance(components, list) or not components or not all(isinstance(k, str) and k for k in components):
                raise ValueError(f'invalid config key {key!r}')
            if name == 'push' and len(args) == 1:
                builder.path.extend(components)
                continue
            path = '.'.join([builder.scope, *builder.path, *components])
            if path in self.result:
                raise ValueError(f'duplicate config path {path}')
            item = self.schema(owner, name, args, env)
            file, line = self.files[owner], token.line
            if owner == 'FactoryTierConfigValues':
                self.matrix_constraints(item, env)
                file, line = env['site']
            self.result[path] = {'value': item, 'file': file, 'line': line}
            self.pending.pop(token, None)
        return i

    def loop(self, owner, header, block, env, calls):
        if block.text != '{':
            raise ValueError('configuration loop requires a block')
        variable, iterable = split(header.body, ':')
        name = variable[-1].text
        if compact(iterable) == 'FactoryTierKey.configGroups()':
            expressions = compact(block.body)
            if (name != 'group' or 'tiers=FactoryTierKey.groupTiers(group);' not in expressions
                    or 'groupDefaults=tiers.stream().map(defaults::applyAsInt).toList();' not in expressions):
                raise ValueError('unsupported factory default mapping')
            for data in self.matrix(env['defaults']):
                self.walk(owner, block.body, env | data, calls)
        else:
            values = self.literal(iterable, owner, env)
            if not isinstance(values, list):
                raise ValueError(f'unsupported loop over {values!r}')
            for value in values:
                self.walk(owner, block.body, env | {name: value}, calls)

    def invoke(self, key, args, calls, site=None):
        if key in calls:
            raise ValueError(f'recursive config delegation through {key}')
        method = self.methods[key]
        env = dict(zip(method.params, args, strict=True))
        if site:
            env['site'] = site
        self.walk(method.owner, method.body, env, (*calls, key))

    def walk(self, owner, tokens, env, calls):
        i = 0
        while i < len(tokens):
            token = tokens[i]
            word = token.text
            try:
                if word == 'for':
                    self.loop(owner, tokens[i + 1], tokens[i + 2], env, calls)
                    i += 3
                    continue
                if word in ('if', 'switch', 'while', 'do'):
                    raise ValueError(f'conditional builder registration ({word}) needs review')
                if isinstance(env.get(word), _Builder) and i + 1 < len(tokens) and tokens[i + 1].text == '.':
                    i = self.chain(owner, tokens, i, env)
                    continue
                if word == '(' and i:
                    args = split(token.body)
                    names = [compact(arg) for arg in args]
                    if any(isinstance(env.get(name), _Builder) for name in names):
                        # Follow new Section(builder), Section.create(builder) and unique
                        # registry calls. Multiple builders must keep independent paths.
                        name = tokens[i - 1].text
                        receiver = tokens[i - 3].text if i >= 3 and tokens[i - 2].text == '.' else None
                        matches = [k for k in self.methods if k[1] == name and
                                   (receiver not in self.files or k[0] == receiver)]
                        if len(matches) != 1:
                            raise ValueError(f'cannot resolve builder delegation {name}')
                        values = [name if matches[0] == ('FactoryTierConfigValues', 'register') and j == 2
                                  else self.literal(arg, owner, env) for j, (name, arg) in enumerate(zip(names, args))]
                        self.invoke(matches[0], values, calls, (self.files[owner], token.line))
                        i += 1
                        continue
                if token.body:
                    self.walk(owner, token.body, env, calls)
            except (KeyError, IndexError, ValueError) as exc:
                raise ValueError(f'{self.files[owner]}:{token.line}: {exc}') from exc
            i += 1

    def extract(self):
        roots = {'ClientConfig': ['client'], 'CommonConfig': ['common'], 'ServerConfig': self.server_scopes}
        for name, scopes in roots.items():
            key = (name, name)
            if key not in self.methods:
                continue
            builders = [_Builder(scope) for scope in scopes[:len(self.methods[key].params)]]
            self.invoke(key, builders, ())
            for builder in builders:
                if builder.path:
                    raise ValueError(f'unclosed {builder.scope} section {builder.path}')
        if self.pending:
            token, file = next(iter(self.pending.items()))
            raise ValueError(f'{file}:{token.line}: unvisited configuration registration {token.text}')
        if not self.result:
            raise ValueError('no config registrations found')
        return dict(sorted(self.result.items()))


def extract_config(root: Path) -> dict[str, dict]:
    """Return client, common and split server TOML paths with schemas and Java source locations."""
    folder = root / 'src/main/java/com/ayoshiko/productivebeesgenesis/config'
    if not folder.is_dir():
        raise ValueError(f'config source directory missing: {folder}')
    config = _Config()
    for file in sorted(folder.rglob('*.java')):
        config.read(root, file)
    return config.extract()
