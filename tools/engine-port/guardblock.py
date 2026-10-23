import sys
# usage: guardblock.py file line1 [line2 ...]  (1-based lines starting an if-block; wraps through matching close brace; handles following else blocks only if 'else' given as line:else)
path=sys.argv[1]
src=open(path,encoding='utf-8',newline='').read().split('\n')
specs=[]
for a in sys.argv[2:]:
    with_else = a.endswith(':else')
    specs.append((int(a.split(':')[0]), with_else))
def block_end(i):
    depth=0; started=False
    j=i
    while True:
        for ch in src[j]:
            if ch=='{': depth+=1; started=True
            elif ch=='}': depth-=1
        if started and depth==0: return j
        if not started and src[j].rstrip().endswith(';'): return j
        j+=1
for ln,with_else in sorted(specs,reverse=True):
    i=ln-1
    e=block_end(i)
    if with_else:
        k=e+1
        while src[k].strip()=='' : k+=1
        assert src[k].strip().startswith('else'), src[k]
        e=block_end(k)
    src.insert(e+1,'#endif')
    src.insert(i,'#ifndef DARKTABLE_ENGINE_ONLY')
    print('guarded',ln,'->',e+1)
open(path,'w',encoding='utf-8',newline='').write('\n'.join(src))

