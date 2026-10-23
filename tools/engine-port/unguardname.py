import sys,re
# usage: unguardname.py file fname... : remove the #ifndef DARKTABLE_ENGINE_ONLY/#endif pair that wraps exactly a function definition
p=sys.argv[1]; L=open(p,newline='',encoding='utf-8').read().split('\n'); G='#ifndef DARKTABLE_ENGINE_ONLY'
for n in sys.argv[2:]:
    hits=[]
    for i,l in enumerate(L):
        if l==G:
            for k in (i+1,i+2):
                if k<len(L) and re.search(r'(^|[\s\*])'+n+r'\s*\(',L[k]) and not L[k].startswith((' ','\t')):
                    j=k
                    while L[j]!='}': j+=1
                    if L[j+1]=='#endif': hits.append((i,j+1))
                    break
    assert len(hits)==1,(n,hits)
    i,e=hits[0]; del L[e]; del L[i]
    print('unguarded',n)
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L))
