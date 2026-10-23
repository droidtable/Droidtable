import sys,json
# usage: guardmarkers.py file spec.json ; spec=[[start_prefix,end_prefix],...]
# wraps lines [start, end) in #ifndef DARKTABLE_ENGINE_ONLY / #endif ; prefixes match line starts, start must be unique
p=sys.argv[1]; spec=json.load(open(sys.argv[2],encoding='utf-8'))
L=open(p,newline='',encoding='utf-8').read().split('\n')
ops=[]
for sp,ep in spec:
    idx=[i for i,l in enumerate(L) if l.startswith(sp)]
    assert len(idx)==1,(sp,idx)
    s=idx[0]
    e=next(i for i in range(s+1,len(L)) if L[i].startswith(ep))
    # back off trailing blank lines
    e2=e
    while L[e2-1].strip()=='' : e2-=1
    ops.append((s,e2))
for s,e in sorted(ops,reverse=True):
    L.insert(e,'#endif // DARKTABLE_ENGINE_ONLY')
    L.insert(s,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L)); print('ok',len(ops))
