import re,sys
# usage: enclosing.py file line... -> prints enclosing top-level function name for each line
p=sys.argv[1]; L=open(p,encoding='utf-8',errors='replace').read().split('\n')
seen={}
for a in sys.argv[2:]:
    n=int(a)-1; j=n
    while j>=0 and not (re.match(r'^[A-Za-z_].*\(',L[j]) and not L[j].rstrip().endswith(';')): j-=1
    m=re.search(r'(\w+)\s*\(',L[j]); name=m.group(1) if m else '?'
    seen.setdefault(name,[]).append(a)
for k,v in seen.items(): print(k,v)
