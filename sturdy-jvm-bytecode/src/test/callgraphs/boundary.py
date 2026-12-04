"""Edges at the false-negative boundary and the size of the false-negative closures behind them.

Usage: python3 -I boundary.py <qualitas-dir> <ground-truth-dir> <analysis-dir> <out.json> [project...]

<ground-truth-dir>/<project>.tsv         edges of the dynamic call graph (GroundTruth.java)
<ground-truth-dir>/<project>.owners.tsv  for edges from library into application methods, the nearest application
                                         call site on the calling context (GroundTruth.java with the application regex)

The graph is that of the application methods (the compare_package of the conf and the default package, i.e., the
code that the analysis analyzes). Library code is contracted with the calling-context tree: a callback from the
library into the application method m that happens during the call at the application call site (c, pc) is an edge
(c, pc, m) "via the library". (Traversing the library methods of the context-insensitive ground truth instead would
connect almost everything through hubs such as HashMap.get or ClassLoader.loadClass.)

A method is *reached* if it occurs in an edge of the analysis, and *false negative* (FN) if it is an application
method of the ground truth that is not reached. A ground-truth edge (direct or via the library) is at the *FN
boundary* if its caller is reached and its callee is an FN method.

For an FN method m, the FN closure is the set of FN methods reachable from m through FN methods. Sizes:
  * methods: the FN methods of the closure that are in compare_package
  * edges:   the FN edges (normalized as in evaluate.py) that the methods of the closure *own*: the edges at their
             call sites, and the callbacks from the library that happen during the calls at their call sites.
The impact of a boundary edge (c, pc, m) is the closure of m plus the FN edges of the edge itself (the direct edge,
or the edges of the library call and the callback). It is an upper bound of the recall gained if the analysis took
the edge. The closures are computed with Purdom's algorithm: Tarjan's strongly connected components of the FN
subgraph (emitted in reverse topological order), then the closure of a component is the union of its own members
and the closures of its successors; sets are Python ints used as bitsets.

Call sites are ranked by their impact (the union of their boundary edges and their own FN edges); the closures
overlap, so the greedy ranking gives the gain of each site given the sites before it.
"""
import json
import os
import re
import sys
from collections import defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import evaluate as ev  # noqa: E402


def load_gt_raw(path):
    edges = []
    with open(path) as f:
        for line in f:
            caller, pc, callee, kind = line.rstrip('\n').split('\t')
            if kind and (kind == 'machinery' or ev.cls(callee).startswith('java.lang.invoke.')):
                continue
            edges.append((caller, int(pc), callee))
    return edges


def load_owners(path):
    owners = defaultdict(set)
    with open(path) as f:
        for line in f:
            oc, opc, c, pc, m, kind = line.rstrip('\n').split('\t')
            if kind and (kind == 'machinery' or ev.cls(m).startswith('java.lang.invoke.')):
                continue
            owners[(c, int(pc), m)].add(None if oc == '-' else (oc, int(opc)))
    return owners


def norm_key(edge):
    caller, pc, callee = edge
    return ('*', '*', callee) if callee.endswith(' <clinit>()') else edge


def sccs(nodes, succ):
    """Tarjan's algorithm, iterative; yields components in reverse topological order (sinks first)."""
    index, low, on, stack = {}, {}, set(), []
    counter = 0
    for root in nodes:
        if root in index:
            continue
        work = [(root, iter(succ.get(root, ())))]
        index[root] = low[root] = counter
        counter += 1
        stack.append(root)
        on.add(root)
        while work:
            v, it = work[-1]
            advanced = False
            for w in it:
                if w not in index:
                    index[w] = low[w] = counter
                    counter += 1
                    stack.append(w)
                    on.add(w)
                    work.append((w, iter(succ.get(w, ()))))
                    advanced = True
                    break
                elif w in on:
                    low[v] = min(low[v], index[w])
            if advanced:
                continue
            work.pop()
            if work:
                low[work[-1][0]] = min(low[work[-1][0]], low[v])
            if low[v] == index[v]:
                comp = []
                while True:
                    w = stack.pop()
                    on.discard(w)
                    comp.append(w)
                    if w == v:
                        break
                yield comp


def popcount(x):
    return bin(x).count('1')


def analyze(qualitas, gtdir, adir, project, keep_sets=False):
    conf = ev.read_conf(qualitas, project)
    cmp_pkg = re.compile(conf['compare_package'])
    in_cmp = lambda m: bool(cmp_pkg.fullmatch(ev.cls(m)))
    is_app = lambda m: in_cmp(m) or '.' not in ev.cls(m)
    raw_a, _ = ev.analysis(os.path.join(adir, project + '.edges.tsv'))
    a_norm = ev.normalize(raw_a, cmp_pkg)
    reached = {e[0] for e in raw_a} | {e[2] for e in raw_a}

    gt = load_gt_raw(os.path.join(gtdir, project + '.tsv'))
    owners = load_owners(os.path.join(gtdir, project + '.owners.tsv'))
    fn_norm = ev.normalize(gt, cmp_pkg) - a_norm
    ebit = {e: i for i, e in enumerate(sorted(fn_norm, key=str))}
    gt_app = {m for e in gt for m in (e[0], e[2]) if is_app(m)}
    fn_methods = gt_app - reached
    mbit = {m: i for i, m in enumerate(sorted(m for m in fn_methods if in_cmp(m)))}

    # the FN edges per owning call site, the application targets per call site (direct or via the library)
    site_own = defaultdict(int)          # (c, pc) -> FN edge bits
    site_hop = defaultdict(int)          # (c, pc, m) -> FN edge bits of the edge to m itself
    site_targets = defaultdict(dict)     # (c, pc) -> {m: 'direct' | library caller of the callback}
    unowned = 0                          # FN edges from library code without an application call site above
    for e in gt:
        c, pc, m = e
        k = norm_key(e)
        bit = (1 << ebit[k]) if k in ebit else 0
        if is_app(c):
            site_own[(c, pc)] |= bit
            if is_app(m):
                site_targets[(c, pc)][m] = 'direct'
                site_hop[(c, pc, m)] |= bit
        elif is_app(m):
            for o in owners.get(e, ()):
                if o is None:
                    unowned |= bit
                    continue
                site_own[o] |= bit
                site_targets[o].setdefault(m, c)
                site_hop[(o[0], o[1], m)] |= bit
    own = defaultdict(int)
    succ = defaultdict(set)
    for (c, pc), bits in site_own.items():
        own[c] |= bits
    for (c, pc), ts in site_targets.items():
        if c in fn_methods:
            succ[c].update(t for t in ts if t in fn_methods)

    # Purdom: closure per SCC of the FN subgraph
    comp_of, closure_m, closure_e = {}, [], []
    for comp in sccs(sorted(fn_methods), succ):
        ci = len(closure_m)
        for v in comp:
            comp_of[v] = ci
        cm, ce = 0, 0
        for v in comp:
            if v in mbit:
                cm |= 1 << mbit[v]
            ce |= own.get(v, 0)
            for w in succ.get(v, ()):
                cw = comp_of[w]
                if cw != ci:
                    cm |= closure_m[cw]
                    ce |= closure_e[cw]
        closure_m.append(cm)
        closure_e.append(ce)

    boundary, sites = [], []
    for (c, pc), ts in site_targets.items():
        if c not in reached:
            continue
        site_bits = site_own.get((c, pc), 0)
        edges_here = []
        for m, via in ts.items():
            if m not in fn_methods:
                continue
            ci = comp_of[m]
            ce = closure_e[ci] | site_hop.get((c, pc, m), 0)
            # a callback: the edges of the call into the library belong to it as well
            if via != 'direct':
                ce |= site_own.get((c, pc), 0) & ~sum_hops(site_hop, c, pc, ts)
            b = {'caller': c, 'pc': pc, 'callee': m, 'via': via, 'methods': popcount(closure_m[ci]),
                 'edges': popcount(ce), '_ce': ce}
            edges_here.append(b)
            site_bits |= ce
        if edges_here:
            boundary.extend(edges_here)
            sites.append({'caller': c, 'pc': pc, 'boundary_edges': len(edges_here), 'edges': popcount(site_bits),
                          'targets': sorted((b['callee'] for b in edges_here), key=lambda m: -next(
                              x['edges'] for x in edges_here if x['callee'] == m))[:5],
                          'via': sorted({b['via'] for b in edges_here} - {'direct'})[:5], '_ce': site_bits})
    boundary.sort(key=lambda b: (-b['edges'], -b['methods'], b['caller'], b['pc']))
    sites.sort(key=lambda s: (-s['edges'], s['caller'], s['pc']))

    # FN edges behind the boundary, and the rest: missing edges between reached methods, edges in code below no
    # reached call site (e.g., threads started by the library)
    behind = 0
    for s in sites:
        behind |= s['_ce']
    covered, greedy = 0, []
    pool = sites[:]
    while pool and len(greedy) < 100:
        best = max(pool, key=lambda s: popcount(s['_ce'] & ~covered))
        gain = popcount(best['_ce'] & ~covered)
        if gain == 0:
            break
        covered |= best['_ce']
        greedy.append({**{k: v for k, v in best.items() if k != '_ce'}, 'gain': gain})
        pool.remove(best)
    all_fn = (1 << len(ebit)) - 1
    reached_own = 0
    for (c, pc), bits in site_own.items():
        if c in reached:
            reached_own |= bits
    res = {'project': project, 'fn_edges': len(ebit), 'fn_app_methods': len(mbit),
           'boundary_edges': len(boundary), 'boundary_sites': len(sites), 'behind_boundary': popcount(behind),
           'between_reached': popcount(reached_own & ~behind),
           'no_application_caller': popcount(unowned & ~behind & ~reached_own),
           'unexplained': popcount(all_fn & ~behind & ~reached_own & ~unowned),
           'boundary': boundary, 'sites': sites, 'greedy': greedy}
    if not keep_sets:
        for x in boundary + sites:
            del x['_ce']
    return res


def sum_hops(site_hop, c, pc, ts):
    bits = 0
    for m in ts:
        bits |= site_hop.get((c, pc, m), 0)
    return bits


def main():
    qualitas, gtdir, adir, out = sys.argv[1:5]
    projects = sys.argv[5:] or sorted(d for d in os.listdir(qualitas) if os.path.isdir(os.path.join(qualitas, d)))
    results = []
    for p in projects:
        r = analyze(qualitas, gtdir, adir, p)
        print(f"{p:28s} FN={r['fn_edges']:6d} sites={r['boundary_sites']:5d} behind={r['behind_boundary']:6d} "
              f"between-reached={r['between_reached']:5d} no-app-caller={r['no_application_caller']:5d} "
              f"rest={r['unexplained']:5d}", file=sys.stderr)
        results.append(r)
    with open(out, 'w') as f:
        json.dump(results, f, indent=1)


if __name__ == '__main__':
    main()
