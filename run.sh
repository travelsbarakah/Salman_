#!/data/data/com.termux/files/usr/bin/bash
cd ~/Salman_
pip install -q websocket-client
cat > bot.py << 'PYEOF'
import json,time,os,websocket
URL='wss://ws.derivws.com/websockets/v3?app_id=1089'
def get(): ws=websocket.create_connection(URL,timeout=20); ws.send(json.dumps({"ticks_history":"frxXAUUSD","adjust_start_time":1,"count":400,"end":"latest","granularity":900,"style":"candles"})); r=json.loads(ws.recv()); ws.close(); return r
def ema(v,n): k=2/(n+1); o=[v[0]]; [o.append(x*k+o[-1]*(1-k)) for x in v[1:]]; return o
def wil(v,n): o=[sum(v[:n])]; [o.append(o[-1]-o[-1]/n+x) for x in v[n:]]; return o
r=get()
if 'candles' not in r: print(r); raise SystemExit
cs=r['candles'][:-1]
o=[x['open'] for x in cs]; h=[x['high'] for x in cs]; l=[x['low'] for x in cs]; c=[x['close'] for x in cs]; n=len(c)
e20=ema(c,20); e50=ema(c,50); e200=ema(c,200)
tr=[max(h[i]-l[i],abs(h[i]-c[i-1]),abs(l[i]-c[i-1])) for i in range(1,n)]
up=[h[i]-h[i-1] for i in range(1,n)]; dn=[l[i-1]-l[i] for i in range(1,n)]
pdm=[u if u>d and u>0 else 0 for u,d in zip(up,dn)]; mdm=[d if d>u and d>0 else 0 for u,d in zip(up,dn)]
st=wil(tr,14); sp=wil(pdm,14); sm=wil(mdm,14)
pdi=[100*a/b for a,b in zip(sp,st)]; mdi=[100*a/b for a,b in zip(sm,st)]
dx=[100*abs(a-b)/(a+b) if a+b else 0 for a,b in zip(pdi,mdi)]
ax=[sum(dx[:14])/14]; [ax.append((ax[-1]*13+x)/14) for x in dx[14:]]
atr=st[-1]/14
t=cs[-1]['epoch']; ses=7<=time.gmtime().tm_hour<20
bull=e50[-1]>e200[-1]; bear=e50[-1]<e200[-1]; strong=ax[-1]>20 and ax[-1]>ax[-3]
buy=bull and strong and pdi[-1]>mdi[-1] and c[-2]<=e20[-2] and c[-1]>e20[-1] and c[-1]>o[-1]
sell=bear and strong and mdi[-1]>pdi[-1] and c[-2]>=e20[-2] and c[-1]<e20[-1] and c[-1]<o[-1]
print(time.strftime('%H:%M:%S',time.gmtime()),'UTC price',c[-1],'ema50/200',round(e50[-1],2),round(e200[-1],2),'adx',round(ax[-1],1),'atr',round(atr,2),'session',ses)
side='BUY' if buy else 'SELL' if sell else ''
last=open('last.txt').read() if os.path.exists('last.txt') else ''
if side and ses and atr>1 and str(t)!=last: sl=min(l[-3:])-0.5*atr if side=='BUY' else max(h[-3:])+0.5*atr; tp=c[-1]+2*(c[-1]-sl); msg=side+' @ '+str(c[-1])+' SL '+str(round(sl,2))+' TP '+str(round(tp,2)); print('>>> SIGNAL',msg); os.system('termux-notification -t "GOLD" -c "'+msg+'" 2>/dev/null'); open('last.txt','w').write(str(t))
PYEOF
termux-wake-lock
while true; do python bot.py; sleep 60; done
