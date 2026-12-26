#!/usr/bin/env python3
"""Inventory differences between the maintained NeoForge tree and this Forge port."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path

ROOTS = ('src/main/resources', 'src/generated/resources')
PLURALS = {'recipe': 'recipes', 'advancement': 'advancements', 'loot_table': 'loot_tables'}
PLACEHOLDER = re.compile(r'%(?:(\d+)\$)?([sdfoxegcb%])')


def strict_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f'duplicate JSON key {key!r}')
        obj[key] = value
    return obj


def inventory(root):
    result = {}
    for source in ROOTS:
        for file in sorted((root / source).rglob('*')):
            if not file.is_file():
                continue
            name = file.relative_to(root / source).as_posix().split('/')
            if name[0] == 'data' and len(name) > 3:
                name[2] = PLURALS.get(name[2], name[2])
                if name[2] == 'tags':
                    name[3] = {'block': 'blocks', 'item': 'items', 'fluid': 'fluids',
                               'entity_type': 'entity_types'}.get(name[3], name[3])
            path = '/'.join(name)
            if path in result:
                raise ValueError(f'{file}: duplicate normalized resource {path}')
            raw = file.read_bytes()
            parsed = None
            if file.suffix == '.json':
                try:
                    parsed = json.loads(raw.decode('utf-8-sig'), object_pairs_hook=strict_object)
                except ValueError as error:
                    raise ValueError(f'{file}: {error}') from error
            result[path] = (file.relative_to(root).as_posix(), hashlib.sha256(raw).hexdigest(), parsed)
    return result


def normalize(value, path=()):
    if isinstance(value, dict):
        output = {}
        for key, child in value.items():
            name = {'neoforge:conditions': 'conditions', 'neoforge_data': 'forge_data'}.get(key, key)
            if name == 'id' and path in (('result',), ('display', 'icon')):
                name = 'item'
            if name in output:
                raise ValueError(f'normalization collision at {path + (name,)}')
            output[name] = normalize(child, path + (name,))
        if output.get('item') == 'patchouli:guide_book' and isinstance(output.get('components'), dict):
            if set(output['components']) == {'patchouli:book'} and 'nbt' not in output:
                output['nbt'] = output.pop('components')
        return output
    if isinstance(value, list):
        return [normalize(entry, path) for entry in value]
    if isinstance(value, str):
        if value == 'neoforge:mod_loaded':
            return 'forge:mod_loaded'
        if path and path[-1] == 'tag' and value.startswith('c:'):
            return 'forge:' + value[2:]
    return value


def differences(a, b, path=''):
    if isinstance(a, dict) and isinstance(b, dict):
        for key in sorted(a.keys() | b.keys()):
            pointer = path + '/' + key.replace('~', '~0').replace('/', '~1')
            if key not in a:
                yield {'pointer': pointer, 'port': b[key]}
            elif key not in b:
                yield {'pointer': pointer, 'reference': a[key]}
            else:
                yield from differences(a[key], b[key], pointer)
    elif isinstance(a, list) and isinstance(b, list) and len(a) == len(b):
        for i, (x, y) in enumerate(zip(a, b)):
            yield from differences(x, y, path + '/' + str(i))
    elif type(a) is not type(b) or a != b:
        yield {'pointer': path, 'reference': a, 'port': b}


def placeholders(text):
    implicit = 0
    fields = set()
    for match in PLACEHOLDER.finditer(text):
        index, kind = match.groups()
        if kind == '%':
            continue
        if index is None:
            implicit += 1
        fields.add((int(index) if index else implicit, kind))
    return sorted(fields)


def language(a, b):
    a = {key.replace('designer.option.neoforge:mod_loaded', 'designer.option.forge:mod_loaded'): value
         for key, value in a.items()}
    common = a.keys() & b.keys()
    return {'missing': sorted(a.keys() - b.keys()), 'extra': sorted(b.keys() - a.keys()),
            'changed': sorted(key for key in common if a[key] != b[key]),
            'placeholder_mismatches': sorted(key for key in common if placeholders(a[key]) != placeholders(b[key]))}


def git(root, *args):
    result = subprocess.run(['git', '-C', str(root), *args], capture_output=True, text=True, encoding='utf-8')
    return result.stdout.strip() if result.returncode == 0 else None


def compare(reference, port):
    a, b = inventory(reference), inventory(port)
    report = {'trees': {}, 'missing': sorted(a.keys() - b.keys()), 'extra': sorted(b.keys() - a.keys()),
              'normalized_equal': [], 'changed': {}, 'languages': {}}
    for label, root, files in (('reference', reference, a), ('port', port, b)):
        index = {name: {'file': item[0], 'sha256': item[1]} for name, item in files.items()}
        status = git(root, 'status', '--porcelain')
        report['trees'][label] = {'root': str(root), 'head': git(root, 'rev-parse', 'HEAD'),
                                  'dirty': None if status is None else bool(status), 'index': index}
    for name in sorted(a.keys() & b.keys()):
        _, hash_a, data_a = a[name]
        _, hash_b, data_b = b[name]
        if '/lang/' in name and isinstance(data_a, dict) and isinstance(data_b, dict):
            report['languages'][name] = language(data_a, data_b)
        elif hash_a != hash_b:
            if name.endswith('.json'):
                delta = list(differences(normalize(data_a), normalize(data_b)))
                if not delta:
                    report['normalized_equal'].append(name)
                    continue
            else:
                delta = [{'reference_sha256': hash_a, 'port_sha256': hash_b}]
            report['changed'][name] = delta
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', required=True, type=Path)
    parser.add_argument('--port', default=Path(__file__).resolve().parent.parent, type=Path)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--strict', action='store_true', help='Fail on missing or changed reference resources, missing translations, or mismatched placeholders')
    args = parser.parse_args()
    try:
        for root in (args.reference, args.port):
            if not (root / ROOTS[0]).is_dir():
                raise ValueError(f'{root}: missing {ROOTS[0]}')
        report = compare(args.reference.resolve(), args.port.resolve())
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False, sort_keys=True) + '\n', encoding='utf-8')
    except (OSError, ValueError) as error:
        parser.exit(2, f'{error}\n')
    print(f"{len(report['missing'])} missing, {len(report['extra'])} extra, {len(report['changed'])} changed, "
          f"{len(report['normalized_equal'])} equal after normalization")
    return int(args.strict and bool(report['missing'] or report['changed'] or any(
        row['missing'] or row['placeholder_mismatches'] for row in report['languages'].values())))


if __name__ == '__main__':
    raise SystemExit(main())
