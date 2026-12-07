import time
cpus=list(range(48,64))+list(range(112,128))
def s():
    d={}
    for l in open('/proc/stat'):
        if l.startswith('cpu') and l[3].isdigit():
            f=l.split(); c=int(f[0][3:]); v=list(map(int,f[1:])); d[c]=(sum(v),v[3]+v[4])
    return d
a=s(); time.sleep(3); b=s()
print(round(100*sum(1-(b[c][1]-a[c][1])/max(1,b[c][0]-a[c][0]) for c in cpus)/len(cpus),1))
