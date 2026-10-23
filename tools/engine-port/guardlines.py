import sys
# usage: guardlines.py file a:b [a:b ...]  (1-based inclusive line ranges, applied bottom-up)
p=sys.argv[1]
L=open(p,newline='',encoding='utf-8').read().split('\n')
rs=sorted([tuple(int(x) for x in a.split(':')) for a in sys.argv[2:]],reverse=True)
for a,b in rs:
    L.insert(b,'#endif')
    L.insert(a-1,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L)); print('ok',p.split('\\')[-1],rs)
