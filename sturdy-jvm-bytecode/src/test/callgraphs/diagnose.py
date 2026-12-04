"""Why the analysis misses the edges at the false-negative boundary (see boundary.py).

Usage: python3 -I diagnose.py <qualitas-dir> <ground-truth-dir> <analysis-dir> <out.json> [project...]

Needs <analysis-dir>/<project>.visited.tsv (the pcs the analysis evaluated per method) and
<project>.receivers.tsv (what the analysis knew about the receivers at invoke instructions), written by
QualitasCallGraphs, and javap (JDK) for the bytecode of the callers.

For every call site at the boundary (boundary.py): if the analysis has edges at the site, it resolves other
targets or calls library methods without the callbacks behind the boundary. Otherwise:
  * site visited: the receiver was unknown (an object the analysis does not track, e.g., returned by a library
    method without a model), only null, or objects of other classes ('other targets')
  * site not visited: the *stop*, i.e., the visited instruction closest before the site whose successors were not
    all visited. An invoke there never returned normally in the analysis; a branch there only took one side; any
    other instruction always threw (e.g., a null pointer).
"""
import json
import os
import re
import subprocess
import sys
import zipfile
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boundary as bd  # noqa: E402
import evaluate as ev  # noqa: E402

BRANCH = re.compile(r'^(if\w*|goto(_w)?|jsr(_w)?)$')
NOFALL = {'goto', 'goto_w', 'return', 'ireturn', 'lreturn', 'freturn', 'dreturn', 'areturn', 'athrow',
          'tableswitch', 'lookupswitch', 'ret'}


def jar_index(qualitas, project):
    idx = {}
    repo = os.path.join(qualitas, project, 'repo')
    for j in sorted(os.listdir(repo)):
        if not j.endswith('.jar'):
            continue
        with zipfile.ZipFile(os.path.join(repo, j)) as z:
            for n in z.namelist():
                if n.endswith('.class'):
                    idx.setdefault(n[:-6].replace('/', '.'), os.path.join(repo, j))
    return idx


def erase(t):
    """the erasure of a type as javap prints it (generic signatures, varargs)"""
    prev = None
    while prev != t:
        prev, t = t, re.sub(r'<[^<>]*>', '', t)
    return t.replace('...', '[]').strip()


def params_of(s):
    s = erase(s)
    return ','.join(erase(p) for p in s.split(',')) if s.strip() else ''


def javap_methods(jar, cls):
    """{method signature in the notation of the ground truth: [(pc, opcode, text)]} for one class."""
    out = subprocess.run(['javap', '-c', '-p', '-cp', jar, cls], capture_output=True, text=True).stdout
    methods, cur = {}, None
    simple = cls.rsplit('.', 1)[-1]
    for line in out.splitlines():
        if line.startswith('  ') and not line.startswith('   ') and line.endswith(';') and '(' in line:
            decl = erase(re.sub(r' throws .*;$', ';', line.strip()))
            m = re.match(r'^(?:.*? )?([\w$.\[\]]+) ([\w$]+)\((.*)\);$', decl)
            if m:
                ret, name, params = m.groups()
                cur = f'{cls}: {ret} {name}({params_of(params)})'
                methods[cur] = []
                continue
            m = re.match(r'^(?:.*? )?([\w$.]+)\((.*)\);$', decl)
            if m and m.group(1) in (cls, simple):
                cur = f'{cls}: void <init>({params_of(m.group(2))})'
                methods[cur] = []
                continue
        if line.strip() == 'static {};':
            cur = f'{cls}: void <clinit>()'
            methods[cur] = []
            continue
        m = re.match(r'^\s+(\d+): (\w+)\s*(.*)$', line)
        if m and cur is not None:
            methods[cur].append((int(m.group(1)), m.group(2), m.group(3)))
    return methods


def successors(code):
    pcs = [c[0] for c in code]
    succ = {}
    for i, (pc, op, arg) in enumerate(code):
        s = []
        if op not in NOFALL and i + 1 < len(code):
            s.append(pcs[i + 1])
        if BRANCH.match(op):
            t = re.match(r'(\d+)', arg)
            if t:
                s.append(int(t.group(1)))
        succ[pc] = s
    # switch targets are on the following lines of javap (case: target), which are not instructions
    return succ


def stop_before(code, visited, site):
    succ = successors(code)
    frontier = [pc for pc, _, _ in code if pc in visited and any(s not in visited for s in succ[pc])
                and code_op(code, pc) not in ('tableswitch', 'lookupswitch')]
    before = [pc for pc in frontier if pc < site]
    if not before:
        return None
    return max(before)


def code_op(code, pc):
    for p, op, arg in code:
        if p == pc:
            return op
    return None


def code_text(code, pc):
    for p, op, arg in code:
        if p == pc:
            return f'{op} {arg}'.strip()
    return None


def main():
    qualitas, gtdir, adir, out = sys.argv[1:5]
    projects = sys.argv[5:] or sorted(d for d in os.listdir(qualitas) if os.path.isdir(os.path.join(qualitas, d)))
    topn = 50
    report = []
    for p in projects:
        r = bd.analyze(qualitas, gtdir, adir, p, keep_sets=True)
        conf = json.load(open(os.path.join(qualitas, p, p + '.conf')))
        app = re.compile(conf['compare_package'])
        visited = {}
        with open(os.path.join(adir, p + '.visited.tsv')) as f:
            for line in f:
                m, pcs = line.rstrip('\n').split('\t')
                visited[m] = set(map(int, pcs.split(','))) if pcs else set()
        recv = {}
        with open(os.path.join(adir, p + '.receivers.tsv')) as f:
            next(f)
            for line in f:
                c, pc, decl, unk, mn, on, objs, views = line.rstrip('\n').split('\t')
                recv[(c, int(pc))] = {'declared': decl, 'unknown': unk == 'true', 'maybeNull': mn == 'true',
                                      'onlyNull': on == 'true', 'objects': int(objs), 'views': views == 'true'}
        idx = jar_index(qualitas, p)
        code_cache = {}

        def code_of(m):
            c = m.split(': ', 1)[0]
            if c not in code_cache:
                code_cache[c] = javap_methods(idx[c], c) if c in idx else {}
            return code_cache[c].get(m)

        # the diagnosis of the greedy list, then of all boundary edges (aggregated)
        raw_a, _ = ev.analysis(os.path.join(adir, p + '.edges.tsv'))
        site_edges = defaultdict(set)
        for ac, apc, am in raw_a:
            site_edges[(ac, apc)].add(am)

        # the diagnosis of a boundary call site
        def diag(b):
            c, pc = b['caller'], b['pc']
            d = {k: b[k] for k in ('caller', 'pc', 'targets', 'via', 'edges', 'gain', 'boundary_edges') if k in b}
            d['analysis_targets'] = sorted(site_edges.get((c, pc), ()))[:5]
            if d['analysis_targets']:
                # the analysis calls something at the site, but not the methods behind the boundary: either other
                # targets of a virtual call, or library methods without the callbacks (no model or summary)
                lib = [t for t in d['analysis_targets'] if not app.fullmatch(ev.cls(t)) and '.' in ev.cls(t)]
                d['cause'] = 'library call without callback' if b['via'] and lib else 'other targets'
                return d
            if c not in visited:
                d['cause'] = 'caller not evaluated'
                return d
            code = code_of(c)
            if code:
                d['site'] = code_text(code, pc)
            if pc in visited[c]:
                rv = recv.get((c, pc))
                if rv is None:
                    d['cause'] = 'visited, %s without edge' % (code_op(code, pc) if code else '?')
                elif rv['unknown'] and rv['objects'] == 0:
                    d['cause'] = 'visited, receiver unknown'
                elif rv['onlyNull'] and rv['objects'] == 0 and not rv['unknown']:
                    d['cause'] = 'visited, receiver null'
                elif rv['unknown']:
                    d['cause'] = 'visited, receiver objects and unknown'
                else:
                    d['cause'] = 'visited, receiver of other classes'
                d['receiver'] = rv
                return d
            if not code:
                d['cause'] = 'not visited (no code)'
                return d
            s = stop_before(code, visited[c], pc)
            if s is None:
                d['cause'] = 'not visited (no stop before site)'
                return d
            op = code_op(code, s)
            d['stop_pc'] = s
            d['stop'] = code_text(code, s)
            if op.startswith('invoke'):
                d['cause'] = 'not visited, stop at invoke'
                d['stop_receiver'] = recv.get((c, s))
            elif BRANCH.match(op):
                d['cause'] = 'not visited, stop at branch'
            else:
                d['cause'] = 'not visited, stop at ' + op
            return d

        greedy = [diag(b) for b in r['greedy'][:topn]]
        agg = Counter()
        union = defaultdict(int)
        diags = []
        for b in r['sites']:
            d = diag(b)
            agg[d['cause']] += 1
            union[d['cause']] |= b['_ce']
            diags.append(d)
        # the FN edges behind the boundary sites of a cause (the closures overlap, also across causes)
        cause_edges = {c: bin(u).count('1') for c, u in union.items()}
        report.append({'project': p, **{k: r[k] for k in ('fn_edges', 'boundary_sites', 'behind_boundary',
                       'between_reached', 'no_application_caller', 'unexplained')},
                       'greedy': greedy, 'causes': dict(agg), 'cause_edges': cause_edges, 'sites': diags})
        print(p, dict(agg), file=sys.stderr)
    with open(out, 'w') as f:
        json.dump(report, f, indent=1)


if __name__ == '__main__':
    main()
