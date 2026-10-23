import re,sys
p=sys.argv[1]; pat=re.compile(sys.argv[2] if len(sys.argv)>2 else r'\b(gtk_|gdk_|GTK_|GDK_|dt_gui_|dt_ui_|Gtk[A-Z])')
L=open(p,encoding='utf-8',errors='replace').read().split('\n')
cur=None; start=0; res={}
for i,l in enumerate(L,1):
    if re.match(r'^[A-Za-z_].*\(',l) and not l.rstrip().endswith(';') and not l.startswith('#'):
        cur=l.strip(); start=i
    if pat.search(l) and not l.lstrip().startswith('//'):
        res.setdefault((start,cur),[]).append(i)
for (s,c),v in res.items(): print(f'{s}: {c[:90]}  -> {v[:12]}')
