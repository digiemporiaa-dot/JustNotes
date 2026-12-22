# Makes the clock alarm's morning sound (D-38): a brook, birds and a slow bell melody, 48 s, looping without a seam. All synthesised here,
# no recordings. Run it in an empty folder, then: ffmpeg -i morning.wav -c:a libvorbis -q:a 3 android/app/src/main/res/raw/morning.ogg
import numpy as np
SR=44100; T=48; N=SR*T; rng=np.random.default_rng(38)
out=np.zeros((N,2))
def add(sig,t,pan=0.0,g=1.0):
    i=int(t*SR)%N; idx=(i+np.arange(len(sig)))%N
    np.add.at(out[:,0],idx,sig*g*np.cos((pan+1)*np.pi/4)); np.add.at(out[:,1],idx,sig*g*np.sin((pan+1)*np.pi/4))
# Brook: noise shaped in the frequency domain, so it loops.
f=np.fft.rfftfreq(N,1/SR)
for ch in range(2):
    sp=np.fft.rfft(rng.standard_normal(N)); shape=1/(1+(f/500)**2)**0.5*(f/(f+180))*np.exp(-(f/6500)**2)
    w=np.fft.irfft(sp*shape,N); w/=np.abs(w).max(); t=np.arange(N)/SR
    out[:,ch]+=w*(0.11+0.03*np.sin(2*np.pi*3*t/T+ch))
for _ in range(420): # drops
    d=rng.uniform(.012,.05); n=int(d*SR); t=np.arange(n)/SR; f0=rng.uniform(500,1700)
    add(np.sin(2*np.pi*(f0*t+f0*rng.uniform(2,9)*t*t))*np.exp(-t/d*4)*np.minimum(1,t/.002),rng.uniform(0,T),rng.uniform(-.9,.9),rng.uniform(.008,.035))
def chirp(freqs,d,trem=0,h2=.18):
    n=int(d*SR); t=np.arange(n)/SR; fr=np.interp(t/d,np.linspace(0,1,len(freqs)),freqs); ph=2*np.pi*np.cumsum(fr)/SR
    e=np.sin(np.pi*np.clip(t/d,0,1))**.6
    if trem: e=e*(.55+.45*np.sin(2*np.pi*trem*t))
    return (np.sin(ph)+h2*np.sin(2*ph))*e
def robin(t,p,g):
    for _ in range(rng.integers(5,9)):
        b=rng.uniform(2300,3900); k=[b*rng.uniform(.8,1.25) for _ in range(rng.integers(3,6))]; d=rng.uniform(.10,.24); add(chirp(k,d),t,p,g); t+=d+rng.uniform(.03,.10)
def tit(t,p,g):
    for _ in range(rng.integers(3,6)): add(chirp([4700,4500],.11),t,p,g); add(chirp([3500,3350],.15),t+.14,p,g); t+=.36
def warbler(t,p,g):
    b=rng.uniform(3200,4300)
    for i in range(rng.integers(9,16)): add(chirp([b*1.25,b*.8,b*1.05],.055),t,p,g*(.5+.05*i)); t+=.075
def trill(t,p,g): add(chirp([5200,4700,5400],.7,trem=26),t,p,g)
def cuckoo(t,p,g):
    for _ in range(3): add(chirp([690,672],.20,h2=.05),t,p,g*1.5); add(chirp([552,540],.32,h2=.05),t+.33,p,g*1.5); t+=1.25
B=[robin,tit,warbler,trill]; t=.6
while t<T-.5:
    B[rng.integers(0,4)](t,rng.uniform(-.85,.85),rng.uniform(.05,.17)); t+=rng.uniform(.45,1.5)
cuckoo(9,-.6,.07); cuckoo(33,.55,.06)
# Melody: struck glass bells over warm pads, D major pentatonic, 60 bpm.
def bell(fr,d=3.2):
    n=int(d*SR); t=np.arange(n)/SR
    return sum(a*np.sin(2*np.pi*fr*m*t)*np.exp(-t*k) for m,a,k in[(1,1,1.5),(2.0,.35,2.6),(3.01,.16,4.2),(5.4,.05,8)])*np.minimum(1,t/.004)
note=lambda m:440*2**((m-69)/12)
mel=[74,None,78,81,None,83,81,78, 76,None,78,81,86,None,83,81, 79,None,83,86,None,88,86,83, 81,78,76,78,74,None,None,None]
for r in range(3):
    for i,m in enumerate(mel):
        if m: add(bell(note(m)),r*16+i*.5,.35*np.sin(i),.105); add(bell(note(m)),r*16+i*.5+.375,-.5*np.sin(i),.03)
def pad(ms,t,d=5.2):
    n=int(d*SR); x=np.arange(n)/SR; e=np.sin(np.pi*x/d)**1.2
    for m in ms:
        for det,p in((-.6,-.6),(.7,.6)): add(sum(np.sin(2*np.pi*(note(m)+det*.4)*h*x+h)*a for h,a in((1,1),(2,.28),(3,.1)))*e,t,p,.034)
ch=[[50,57,62,66],[47,54,59,62],[43,55,59,62],[45,52,57,61]]
for r in range(3):
    for i,c in enumerate(ch): pad(c,r*16+i*4-.6)
# A little open-air echo, made circular so the loop has no seam.
ir=np.zeros((N,2))
for k in range(1,900):
    tt=.03+1.5*rng.random()**1.4; ir[int(tt*SR),rng.integers(0,2)]+=rng.choice([-1,1])*np.exp(-tt*3.4)*.05
lp=1/(1+(f/3800)**2)
wet=np.stack([np.fft.irfft(np.fft.rfft(out[:,c])*np.fft.rfft(ir[:,c])*lp,N) for c in range(2)],1)
x=out+wet; x=np.tanh(x/np.percentile(np.abs(x),99.9)*1.05); x*=.93/np.abs(x).max()
import wave
with wave.open('morning.wav','wb') as w: w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR); w.writeframes((x*32767).astype('<i2').tobytes())
print('rms dB',20*np.log10(np.sqrt((x**2).mean())),'seam',np.abs(x[0]-x[-1]).max())
