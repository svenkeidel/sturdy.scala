"""Explains the false positives and false negatives that evaluate.py wrote (<project>.fp.tsv, <project>.fn.tsv).

Usage: python3 -I breakdown.py <analysis-dir> <out.json> project...

false positives (edges of the analysis that are not in the ground truth):
  caller not executed   the caller has no edge in the ground truth (the analysis assumes it may be executed)
  site not executed     the caller has edges in the ground truth, but not at this call site
  other target          the call site has edges in the ground truth, but not to this callee (imprecise dispatch)
false negatives (edges of the ground truth that the analysis misses):
  caller not reached    the analysis has no edge in the caller (incl. library callers: callbacks)
  site not reached      the analysis has edges in the caller, but not at this call site
  target missing        the analysis has edges at the call site, but not to this callee
"""
import json, os, sys
from collections import Counter


def load(path):
    with open(path) as f:
        return [tuple(l.rstrip('\n').split('\t')) for l in f]


def main():
    adir, out = sys.argv[1], sys.argv[2]
    res = {}
    for p in sys.argv[3:]:
        fp, fn = load(os.path.join(adir, p + '.fp.tsv')), load(os.path.join(adir, p + '.fn.tsv'))
        # the normalized graphs are g = tp + fn and a = tp + fp (<project>.tp.tsv)
        g_sites, g_callers, a_sites, a_callers = set(), set(), set(), set()
        for c, caller, pc, callee in fn:
            g_sites.add((caller, pc)); g_callers.add(caller)
        for c, caller, pc, callee in fp:
            a_sites.add((caller, pc)); a_callers.add(caller)
        with open(os.path.join(adir, p + '.tp.tsv')) as f:
            for l in f:
                c, caller, pc, callee = l.rstrip('\n').split('\t')
                g_sites.add((caller, pc)); a_sites.add((caller, pc))
                g_callers.add(caller); a_callers.add(caller)
        fpc, fnc = Counter(), Counter()
        for c, caller, pc, callee in fp:
            if caller == '*':
                fpc['static initializer not executed'] += 1
            elif caller not in g_callers:
                fpc['caller not executed'] += 1
            elif (caller, pc) not in g_sites:
                fpc['site not executed'] += 1
            else:
                fpc['other target'] += 1
        for c, caller, pc, callee in fn:
            if caller == '*':
                fnc['static initializer not analyzed'] += 1
            elif caller not in a_callers:
                fnc['caller not reached (library caller)' if c == 'library -> app' else 'caller not reached'] += 1
            elif (caller, pc) not in a_sites:
                fnc['site not reached'] += 1
            else:
                fnc['target missing'] += 1
        res[p] = {'fp': dict(fpc), 'fn': dict(fnc)}
    with open(out, 'w') as f:
        json.dump(res, f, indent=1)


if __name__ == '__main__':
    main()
