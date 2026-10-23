import sys
# usage: guardif.py file start:ifline ...  -> guard [start .. end of the if-block beginning at ifline]
p=sys.argv[1]; L=open(p,newline='',encoding='utf-8').read().split('\n'); rs=[]
for a in sys.argv[2:]:
    s,i=(int(x) for x in a.split(':')); j=i-1; d=0; started=False
    while True:
        for ch in L[j]:
            if ch=='{': d+=1; started=True
            elif ch=='}': d-=1
        if started and d==0: break
        if not started and L[j].rstrip().endswith(';'): break
        j+=1
    rs.append((s,j+1))
for s,e in sorted(rs,reverse=True):
    L.insert(e,'#endif'); L.insert(s-1,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L)); print('ok',p.split('\\')[-1],sorted(rs))
