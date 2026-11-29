import sys,re,collections,subprocess
f=sys.argv[1]; ev=sys.argv[2] if len(sys.argv)>2 else 'jdk.ExecutionSample'
flt=sys.argv[3] if len(sys.argv)>3 else None
out=subprocess.run(['jfr','print','--stack-depth','400','--events',ev,f],capture_output=True,text=True).stdout
blocks=out.split(ev+' {')[1:]
incl=collections.Counter(); selfc=collections.Counter(); first=collections.Counter(); n=0
for b in blocks:
    m=re.search(r'stackTrace = \[(.*?)\n\s*\]',b,re.S)
    if not m: continue
    frames=[re.sub(r'\s+line:.*','',l.strip()) for l in m.group(1).strip().split('\n') if l.strip() and not l.strip().startswith('...')]
    if not frames: continue
    if flt and not any(flt in x for x in frames): continue
    w=1
    if ev=='jdk.ObjectAllocationSample':
        mw=re.search(r'weight = ([\d.]+) (\w+)',b)
        if mw:
            v=float(mw.group(1)); u=mw.group(2); w=v*{'bytes':1,'kB':1e3,'MB':1e6,'GB':1e9}.get(u,1)
    n+=w
    selfc[frames[0]]+=w
    for fr in set(frames): incl[fr]+=w
    for fr in frames:
        if fr.startswith('com.servpp'): first[fr]+=w; break
print('total',n)
print('--- top self'); [print(f'{c:10.0f} {k}') for k,c in selfc.most_common(25)]
print('--- first com.servpp frame (self-ish)'); [print(f'{c:10.0f} {k}') for k,c in first.most_common(25)]
print('--- inclusive'); [print(f'{c:10.0f} {k}') for k,c in incl.most_common(70) if not k.startswith(('java.lang.Thread','jdk.internal.reflect','java.lang.reflect.Method.invoke'))]
