import sys,re
# usage: maskguard.py file field1 field2 ... : guard table entries and the static function definitions they reference
p=sys.argv[1]; fields=sys.argv[2:]
L=open(p,newline='',encoding='utf-8').read().split('\n')
names=[]
for i,l in enumerate(L):
    m=re.match(r'^\s+\.(\w+)\s*=\s*(\w+)\s*,?\s*$',l)
    if m and m.group(1) in fields and m.group(2)!='NULL':
        names.append((i,m.group(2)))
# guard table lines (descending), wrap each line
ranges=[]
for i,n in names:
    ranges.append((i,i))
    # find definition: a top-level line containing name( where function body follows
    cands=[]
    for j,l in enumerate(L):
        if re.search(r'\b'+n+r'\s*\(',l) and not l.startswith(' ') and not l.startswith('\t'):
            # walk to '{' or ';'
            k=j
            while '{' not in L[k] and not L[k].rstrip().endswith(';'): k+=1
            if '{' in L[k]:
                # start may be previous line if type on separate line
                s=j
                if not re.match(r'^(static|void|int|float|gboolean)',L[j]) and re.match(r'^(static|void|int|float|gboolean)',L[j-1]): s=j-1
                e=k
                while L[e]!='}': e+=1
                cands.append((s,e))
    assert len(cands)==1,(n,cands)
    ranges.append(cands[0])
# merge table lines that are contiguous
for s,e in sorted(set(ranges),reverse=True):
    L.insert(e+1,'#endif')
    L.insert(s,'#ifndef DARKTABLE_ENGINE_ONLY')
open(p,'w',newline='',encoding='utf-8').write('\n'.join(L)); print('ok',p,[n for _,n in names])
