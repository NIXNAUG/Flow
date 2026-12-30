import sys
from loguru import logger; logger.remove()
from androguard.core.apk import APK
from androguard.core.dex import DEX
a=APK(sys.argv[1]); defs={}; refs=set(); jar=set(l.strip() for l in open(sys.argv[2]))
for i,d in enumerate(a.get_all_dex()):
    d=DEX(d); cs=[c.get_name() for c in d.get_classes()]; print(i,len(cs), [c for c in cs if 'mobile' in c or c.startswith('Lgo/')][:30])
    for c in d.get_classes():
        defs[c.get_name()]={m.get_name()+m.get_descriptor().replace(' ','') for m in c.get_methods()}
    for m in d.get_methods.__self__.methods.gen if False else []: pass
    ids=d.get_cm_type if False else None
    for m in range(d.header.method_ids_size): 
        cl,n,p=d.CM.get_method(m); refs.add((cl,n,''.join(p).replace(' ','')))
miss=[]
for cl,n,p in refs:
    if cl.startswith('['): continue
    if cl in defs:
        k=n+p
        if k not in defs[cl] and not cl.startswith(('Lio/github/nixnaug/flow/','Lrikka/','Lmoe/')): miss.append((cl,n,p))
    elif cl[1:-1] not in jar: miss.append((cl,n,p))
print('unresolved:'); [print(' ',m) for m in sorted(miss)]
