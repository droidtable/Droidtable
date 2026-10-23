# usage: guardfn.py file "signature prefix" [...]  wraps each top-level function in #ifndef DARKTABLE_ENGINE_ONLY
import sys
p=sys.argv[1]
t=open(p,newline='',encoding='utf-8').read()
L=t.split('\n')
for sig in sys.argv[2:]:
    idx=[i for i,l in enumerate(L) if l.startswith(sig)]
    assert len(idx)==1,(sig,idx)
    s=idx[0]
    # include preceding comment block lines
    e=s
    while L[e]!='}': e+=1
    assert L[s-1]!='#ifndef DARKTABLE_ENGINE_ONLY'
    L.insert(e+1,'#endif // DARKTABLE_ENGINE_ONLY')
    L.insert(s,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L))
print('ok')
