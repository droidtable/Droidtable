import sys,json
# usage: repl.py file spec.json  ; spec = [[old,new],...] each old must occur exactly once
path=sys.argv[1]; spec=json.load(open(sys.argv[2],encoding='utf-8'))
t=open(path,encoding='utf-8',newline='').read()
for old,new in spec:
    n=t.count(old)
    if n!=1: sys.exit('count=%d for: %r'%(n,old[:120]))
    t=t.replace(old,new)
open(path,'w',encoding='utf-8',newline='').write(t); print('ok',len(spec))
