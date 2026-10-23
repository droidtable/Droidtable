import sys,re
# usage: iopguard.py file... : guard GUI-only includes and IOP GUI API callbacks for DARKTABLE_ENGINE_ONLY
GUI_INC=re.compile(r'^#include\s+[<"](dtgtk/|gdk/|gtk/|gui/accelerators\.h|gui/guides\.h|gui/drag_and_drop\.h|gui/gtkentry\.h|libs/colorpicker\.h|libs/lib\.h|libs/scopes\.h)')
GUI_API=['gui_init','gui_update','gui_reset','gui_changed','gui_cleanup','gui_post_expose','gui_focus',
         'mouse_actions','mouse_leave','mouse_moved','button_released','button_pressed','scrolled',
         'color_picker_apply','set_preferences']
G='#ifndef DARKTABLE_ENGINE_ONLY'
def find_def(L,n):
    out=[]
    for j,l in enumerate(L):
        if re.search(r'(^|[\s\*])'+n+r'\s*\(',l) and not l.startswith((' ','\t','#','/','*')) and not l.rstrip().endswith(';'):
            k=j
            while '{' not in L[k] and not L[k].rstrip().endswith(';'): k+=1
            if '{' not in L[k]: continue
            s=j
            if not re.match(r'^(static|void|int|float|gboolean|const|inline|__|GSList|dt_)',L[j]) and j>0 and re.match(r'^(static|void|int|float|gboolean|const|inline|__|GSList)',L[j-1]): s=j-1
            e=k
            while L[e]!='}': e+=1
            out.append((s,e))
    return out
for p in sys.argv[1:]:
    L=open(p,newline='',encoding='utf-8').read().split('\n')
    ranges=[]; names=[]
    for i,l in enumerate(L):
        if GUI_INC.match(l) and not (i>0 and L[i-1]==G): ranges.append((i,i))
    for n in GUI_API:
        d=find_def(L,n)
        assert len(d)<=1,(p,n,d)
        if d and not (d[0][0]>0 and L[d[0][0]-1]==G): ranges.append(d[0]); names.append(n)
    for s,e in sorted(ranges,reverse=True):
        L.insert(e+1,'#endif')
        L.insert(s,G)
    open(p,'w',newline='',encoding='utf-8').write('\n'.join(L)); print('ok',p.split('/')[-1].split('\\')[-1],names)
