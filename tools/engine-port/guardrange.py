# usage: guardrange.py file "start line prefix" "end line exact(after strip) after start" [comment]
# wraps lines [start .. first matching end] in #ifndef DARKTABLE_ENGINE_ONLY
import sys
p,a,b=sys.argv[1:4]
L=open(p,newline='',encoding='utf-8').read().split('\n')
idx=[i for i,l in enumerate(L) if l.startswith(a)]
assert len(idx)==1,(a,idx)
s=idx[0]; e=s
while L[e].strip()!=b: e+=1
L.insert(e+1,'#endif // DARKTABLE_ENGINE_ONLY')
L.insert(s,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L))
print('wrapped',s+1,e+1)
