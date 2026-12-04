"""Call-site edge precision and recall of the call graphs of the constant analysis against the dynamic ground truths.

Usage: python3 -I evaluate.py <qualitas-dir> <ground-truth-dir> <analysis-dir> <out.json> [project...]

<ground-truth-dir>/<project>.tsv   edges of the dynamic call graph with inlined JVM frames (GroundTruth.java)
<analysis-dir>/<project>.edges.tsv edges recorded by the constant analysis (QualitasCallGraphs.scala)
<analysis-dir>/<project>.meta.tsv  status of the analysis

Normalization (both sides):
  1. lambdas: the frames of the lambda machinery are inlined, such that a call site has an edge directly to the
     body of the lambda. Ground truth (GroundTruth.java): the frames of lambda proxies ($$Lambda), lambda forms,
     method handle holders and string concatenation; an inlined edge is kept if a lambda proxy or the invoker of a
     direct method handle (LambdaForm$DMH) calls the callee, i.e., the callee is the body of the lambda, the target
     of a method reference or of a method handle. Analysis: the proxy classes that OPAL generates for invokedynamic
     (<class>$<method>(<descriptor>):<pc>$Lambda) and the methods into which OPAL rewrites invokedynamic string
     concatenation ($string_concat$...); an inlined edge is kept if a proxy calls the callee. Inlined edges into
     java.lang.invoke are dropped on both sides. String concatenation by invokedynamic therefore has no edges on
     either side (string concatenation with StringBuilder, javac up to Java 8, has its edges on both sides).
  2. only edges whose caller or callee is in the application package (compare_package of the conf) are kept
  3. edges to a static initializer get the caller "*" (and no pc), so every initialized class counts once
"""
import json
import os
import re
import sys
from collections import Counter, defaultdict

OPAL_PROXY = re.compile(r'.*:\d+\$Lambda$')
OPAL_CONCAT = re.compile(r'\S+ \$string_concat\$')
VM_UPCALL = re.compile(r'^(java\.lang\.ClassLoader: \S+ loadClass\(|java\.lang\.invoke\.MethodHandleNatives: )')


def cls(method):
    return method.split(': ', 1)[0]


def read_conf(qualitas, project):
    with open(os.path.join(qualitas, project, project + '.conf')) as f:
        conf = json.load(f)
    return conf


def ground_truth(path):
    edges = set()
    with open(path) as f:
        for line in f:
            caller, pc, callee, kind = line.rstrip('\n').split('\t')
            if kind and (kind == 'machinery' or cls(callee).startswith('java.lang.invoke.')):
                continue
            edges.add((caller, int(pc), callee))
    return edges


def analysis(path):
    raw = []
    abstract = 0
    with open(path) as f:
        for line in f:
            caller, pc, callee, *flag = line.rstrip('\n').split('\t')
            flag = flag[0] if flag else ''
            if flag == 'abstract':
                # the call of an interface method on a view of a library model: no concrete target
                abstract += 1
                continue
            raw.append((caller, int(pc), callee))
    proxy = lambda m: bool(OPAL_PROXY.match(cls(m)))
    internal = lambda m: proxy(m) or bool(OPAL_CONCAT.search(m.split(': ', 1)[1]))
    out = defaultdict(set)
    for caller, pc, callee in raw:
        out[caller].add((pc, callee))
    edges = set()
    for caller, pc, callee in raw:
        if internal(caller):
            continue
        if not internal(callee):
            edges.add((caller, pc, callee))
            continue
        # follow the calls of the proxy methods to the first non-proxy callees
        seen, todo = set(), [callee]
        while todo:
            m = todo.pop()
            if m in seen:
                continue
            seen.add(m)
            for _, t in out.get(m, ()):
                if internal(t):
                    todo.append(t)
                elif proxy(m) and not cls(t).startswith('java.lang.invoke.'):
                    edges.add((caller, pc, t))
    return edges, abstract


def normalize(edges, app):
    result = set()
    for caller, pc, callee in edges:
        if not (app.fullmatch(cls(caller)) or app.fullmatch(cls(callee))):
            continue
        if callee.endswith(' <clinit>()'):
            result.add(('*', '*', callee))
        else:
            result.add((caller, pc, callee))
    return result


def category(edge, app):
    caller, _, callee = edge
    if caller == '*':
        return 'clinit (app)' if app.fullmatch(cls(callee)) else 'clinit (library)'
    a, b = bool(app.fullmatch(cls(caller))), bool(app.fullmatch(cls(callee)))
    if a and b:
        return 'app -> app'
    if a:
        return 'app -> library'
    return 'library -> app'


def prf(a, g):
    tp = len(a & g)
    p = tp / len(a) if a else float('nan')
    r = tp / len(g) if g else float('nan')
    return {'analysis': len(a), 'ground_truth': len(g), 'tp': tp, 'precision': p, 'recall': r}


def evaluate(qualitas, gtdir, adir, project):
    conf = read_conf(qualitas, project)
    app = re.compile(conf['compare_package'])
    g = normalize(ground_truth(os.path.join(gtdir, project + '.tsv')), app)
    meta = {}
    mpath = os.path.join(adir, project + '.meta.tsv')
    if os.path.exists(mpath):
        with open(mpath) as f:
            meta = dict(l.rstrip('\n').split('\t', 1) for l in f if '\t' in l)
    epath = os.path.join(adir, project + '.edges.tsv')
    if os.path.exists(epath):
        raw, abstract = analysis(epath)
    else:
        raw, abstract = set(), 0
    a = normalize(raw, app)
    res = {'project': project, 'java': conf.get('java'), 'status': meta.get('status', 'missing'),
           'millis': int(meta['millis']) if 'millis' in meta else None, 'abstract_callees_dropped': abstract}
    res['all'] = prf(a, g)
    nv = lambda s: {e for e in s if not VM_UPCALL.match(e[2])}
    res['without_vm_upcalls'] = prf(nv(a), nv(g))
    # call sites in methods that the analysis reached (callers of an analysis edge): how much of the ground truth
    # of the reached code it finds
    reached = {e[0] for e in raw}
    gr = {e for e in g if e[0] in reached}
    res['reached_callers'] = prf({e for e in a if e[0] in reached}, gr)
    res['reached_callers']['reached_methods'] = len({m for m in reached if app.fullmatch(cls(m))})
    res['ground_truth_app_methods'] = len({e[0] for e in g if e[0] != '*' and app.fullmatch(cls(e[0]))} |
                                          {e[2] for e in g if app.fullmatch(cls(e[2]))})
    cats = {}
    for c in ['app -> app', 'app -> library', 'library -> app', 'clinit (app)', 'clinit (library)']:
        cats[c] = prf({e for e in a if category(e, app) == c}, {e for e in g if category(e, app) == c})
    res['categories'] = cats
    return res, a, g


def main():
    qualitas, gtdir, adir, out = sys.argv[1:5]
    projects = sys.argv[5:] or sorted(d for d in os.listdir(qualitas) if os.path.isdir(os.path.join(qualitas, d)))
    results = []
    for p in projects:
        if not os.path.exists(os.path.join(gtdir, p + '.tsv')):
            print(f'{p}: no ground truth', file=sys.stderr)
            continue
        res, a, g = evaluate(qualitas, gtdir, adir, p)
        results.append(res)
        with open(os.path.join(adir, p + '.fp.tsv'), 'w') as f:
            for e in sorted(a - g, key=str):
                f.write('%s\t%s\t%s\t%s\n' % (category(e, re.compile(read_conf(qualitas, p)['compare_package'])), *e))
        with open(os.path.join(adir, p + '.tp.tsv'), 'w') as f:
            for e in sorted(a & g, key=str):
                f.write('%s\t%s\t%s\t%s\n' % (category(e, re.compile(read_conf(qualitas, p)['compare_package'])), *e))
        with open(os.path.join(adir, p + '.fn.tsv'), 'w') as f:
            for e in sorted(g - a, key=str):
                f.write('%s\t%s\t%s\t%s\n' % (category(e, re.compile(read_conf(qualitas, p)['compare_package'])), *e))
        r = res['all']
        print(f"{p:28s} {res['status']:22s} P={r['precision']:.3f} R={r['recall']:.3f} |A|={r['analysis']} |G|={r['ground_truth']} TP={r['tp']}")
    with open(out, 'w') as f:
        json.dump(results, f, indent=1)


if __name__ == '__main__':
    main()
