"""Read-only consistency checks for Android resources and view-binding references."""
from pathlib import Path
from collections import Counter
import re
import xml.etree.ElementTree as ET

root = Path(__file__).parent
res = root / 'app/src/main/res'
android = '{http://schemas.android.com/apk/res/android}'
trees = {p: ET.parse(p) for p in res.rglob('*.xml')}
problems = []
resource_names = {}
for p, tree in trees.items():
    if p.parent.name.startswith('values'):
        for node in tree.getroot():
            name = node.get('name')
            kind = node.tag
            if name: resource_names.setdefault(kind, set()).add(name)
            if kind == 'style':
                duplicates = [n for n,c in Counter(child.get('name') for child in node).items() if c > 1]
                if duplicates: problems.append(f'{p.name}: duplicate style items {duplicates}')
    else:
        resource_names.setdefault(p.parent.name.split('-')[0], set()).add(p.stem)
    ids = [n.get(android+'id').split('/')[-1] for n in tree.iter() if n.get(android+'id')]
    if len(ids) != len(set(ids)): problems.append(f'{p.name}: duplicate view IDs')
    resource_names.setdefault('id', set()).update(ids)

for p, tree in trees.items():
    for node in tree.iter():
        for value in node.attrib.values():
            for kind, name in re.findall(r'@(?!!)(color|drawable|string|layout|anim|menu|mipmap|id)/([\w.]+)', value):
                if name not in resource_names.get(kind, set()): problems.append(f'{p.name}: missing @{kind}/{name}')

def camel(s):
    bits=s.split('_')
    return bits[0]+''.join(x[:1].upper()+x[1:] for x in bits[1:])

layouts = {''.join(x.title() for x in p.stem.split('_'))+'Binding': p for p in (res/'layout').glob('*.xml')}
binding_checks = 0
for p in (root/'app/src/main/java').rglob('*.kt'):
    code=p.read_text(encoding='utf-8-sig')
    classes=re.findall(r'import .*\.databinding\.(\w+Binding)', code)
    if len(classes) == 1 and classes[0] in layouts:
        xml=trees[layouts[classes[0]]]
        ids={camel(n.get(android+'id').split('/')[-1]) for n in xml.iter() if n.get(android+'id')}
        for prop in set(re.findall(r'(?<!::)\bbinding\.(\w+)',code)) - {'root'}:
            binding_checks += 1
            if prop not in ids: problems.append(f'{p.name}: missing bound view {prop}')
    for kind, name in re.findall(r'\bR\.(id|color|drawable|anim|layout|string)\.(\w+)\b(?!\*)',code):
        if name not in resource_names.get(kind,set()) and f'android.R.{kind}.{name}' not in code:
            problems.append(f'{p.name}: missing R.{kind}.{name}')

if problems:
    print('\n'.join(problems))
    raise SystemExit(1)
print(f'PASS: {len(trees)} XML files parse; resource links resolve; {binding_checks} bound view references match layouts; no duplicate IDs or style items.')
print('This source check does not compile Kotlin, build an APK, run unit tests, or validate device behavior.')
