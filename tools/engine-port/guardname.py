import sys,re
# usage: guardname.py file fname1 fname2 ... : guard top-level function definitions by name
p=sys.argv[1]
L=open(p,newline='',encoding='utf-8').read().split('\n')
ranges=[]
for n in sys.argv[2:]:
    cands=[]
    for j,l in enumerate(L):
        if re.search(r'\b'+n+r'\s*\(',l) and not l.startswith((' ','\t','#','/','*')):
            k=j
            while '{' not in L[k] and not L[k].rstrip().endswith(';'): k+=1
            if '{' in L[k]:
                s=j
                if not re.match(r'^(static|void|int|float|gboolean|const|inline|__)',L[j]) and re.match(r'^(static|void|int|float|gboolean|const|inline|__)',L[j-1]): s=j-1
                e=k
                while L[e]!='}': e+=1
                cands.append((s,e))
    assert len(cands)==1,(n,cands)
    ranges.append(cands[0])
for s,e in sorted(ranges,reverse=True):
    L.insert(e+1,'#endif')
    L.insert(s,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L)); print('ok',p)
