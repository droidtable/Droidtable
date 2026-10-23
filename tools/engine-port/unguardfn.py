import sys
p=sys.argv[1]
L=open(p,newline='',encoding='utf-8').read().split('\n')
for sig in sys.argv[2:]:
    idx=[i for i,l in enumerate(L) if l.startswith(sig)]
    assert len(idx)==1,(sig,idx)
    s=idx[0]
    assert L[s-1]=='#ifndef DARKTABLE_ENGINE_ONLY',sig
    e=s
    while L[e]!='}': e+=1
    assert L[e+1]=='#endif // DARKTABLE_ENGINE_ONLY',sig
    del L[e+1]; del L[s-1]
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L))
print('ok')
