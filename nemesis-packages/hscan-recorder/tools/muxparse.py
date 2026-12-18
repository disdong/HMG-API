import sys,struct,collections
def packets(path):
    b=open(path,'rb').read(); i=4
    while i+12<=len(b):
        t,n=struct.unpack('>QI',b[i:i+12]); c=b[i+12:i+12+n]; i+=12+n
        for k in range(0,len(c),264):
            yield t,c[k:k+264]
def entries(p):
    hdr=p[:9]; cnt=p[9]; j=11; out=[]
    for _ in range(cnt):
        if j+2>len(p): break
        idx,l=p[j],p[j+1]
        if l>8 or j+2+l>len(p): return hdr,cnt,out,False
        out.append((idx,p[j+2:j+2+l])); j+=2+l
    return hdr,cnt,out,True
