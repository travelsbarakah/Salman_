package com.salman.goldbot;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import okhttp3.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
public class BotService extends Service {
static final String URL="wss://api.derivws.com/trading/v1/options/ws/public";
volatile boolean run=false; Thread th; SharedPreferences sp; OkHttpClient cl=new OkHttpClient(); PowerManager.WakeLock wl;
public IBinder onBind(Intent i){return null;}
public int onStartCommand(Intent i,int f,int id){
sp=getSharedPreferences("bot",0);
NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
nm.createNotificationChannel(new NotificationChannel("run","Bot running",NotificationManager.IMPORTANCE_LOW));
nm.createNotificationChannel(new NotificationChannel("sig","Signals",NotificationManager.IMPORTANCE_HIGH));
Notification n=new Notification.Builder(this,"run").setContentTitle("Gold Bot running").setContentText("Screening XAUUSD 15m").setSmallIcon(android.R.drawable.ic_menu_compass).build();
if(Build.VERSION.SDK_INT>=34)startForeground(1,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(1,n);
if(wl==null){wl=((PowerManager)getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"gold:w");wl.acquire();}
if(th==null||!th.isAlive()){run=true;th=new Thread(()->{while(run){try{check();}catch(Exception e){sp.edit().putString("err",String.valueOf(e)).apply();}try{Thread.sleep(60000);}catch(Exception e){}}});th.start();}
return START_STICKY;}
public void onDestroy(){run=false;if(th!=null)th.interrupt();if(wl!=null&&wl.isHeld())wl.release();super.onDestroy();}
static double[] ema(double[] v,int p){double[] r=new double[v.length];double k=2.0/(p+1);r[0]=v[0];for(int i=1;i<v.length;i++)r[i]=v[i]*k+r[i-1]*(1-k);return r;}
void check() throws Exception{
final CountDownLatch lt=new CountDownLatch(1);final String[] res=new String[1];
WebSocket ws=cl.newWebSocket(new Request.Builder().url(URL).build(),new WebSocketListener(){
public void onOpen(WebSocket x,Response r){x.send("{\"ticks_history\":\"frxXAUUSD\",\"adjust_start_time\":1,\"count\":400,\"end\":\"latest\",\"granularity\":900,\"style\":\"candles\"}");}
public void onMessage(WebSocket x,String m){res[0]=m;lt.countDown();}
public void onFailure(WebSocket x,Throwable e,Response r){res[0]="ERR "+e;lt.countDown();}
});
lt.await(20,TimeUnit.SECONDS);ws.close(1000,null);
if(res[0]==null||res[0].startsWith("ERR")){sp.edit().putString("err",String.valueOf(res[0])).apply();return;}
JSONObject j=new JSONObject(res[0]);
if(!j.has("candles")){sp.edit().putString("err",res[0]).apply();return;}
JSONArray a=j.getJSONArray("candles");int n=a.length()-1;
double[] o=new double[n],h=new double[n],l=new double[n],c=new double[n];
for(int i=0;i<n;i++){JSONObject k=a.getJSONObject(i);o[i]=k.getDouble("open");h[i]=k.getDouble("high");l[i]=k.getDouble("low");c[i]=k.getDouble("close");}
long ep=a.getJSONObject(n-1).getLong("epoch");
double[] E20=ema(c,20),E50=ema(c,50),E200=ema(c,200);
double[] tr=new double[n],pd=new double[n],md=new double[n];
for(int i=1;i<n;i++){tr[i]=Math.max(h[i]-l[i],Math.max(Math.abs(h[i]-c[i-1]),Math.abs(l[i]-c[i-1])));double u=h[i]-h[i-1],d=l[i-1]-l[i];pd[i]=(u>d&&u>0)?u:0;md[i]=(d>u&&d>0)?d:0;}
double st=0,sP=0,sM=0;for(int i=1;i<=14;i++){st+=tr[i];sP+=pd[i];sM+=md[i];}
double[] dx=new double[n],pdi=new double[n],mdi=new double[n],ax=new double[n];
for(int i=14;i<n;i++){if(i>14){st=st-st/14+tr[i];sP=sP-sP/14+pd[i];sM=sM-sM/14+md[i];}pdi[i]=100*sP/st;mdi[i]=100*sM/st;double s=pdi[i]+mdi[i];dx[i]=s==0?0:100*Math.abs(pdi[i]-mdi[i])/s;}
double sd=0;for(int i=14;i<28;i++)sd+=dx[i];ax[27]=sd/14;for(int i=28;i<n;i++)ax[i]=(ax[i-1]*13+dx[i])/14;
double atr=st/14;int L=n-1;
boolean bull=E50[L]>E200[L],bear=E50[L]<E200[L];
double adxMin=Double.parseDouble(sp.getString("adx","20")),atrMin=Double.parseDouble(sp.getString("atr","1"));
int sh=sp.getInt("sh",7),eh=sp.getInt("eh",20);
boolean strong=ax[L]>adxMin&&ax[L]>ax[L-2];
boolean buy=bull&&strong&&pdi[L]>mdi[L]&&c[L-1]<=E20[L-1]&&c[L]>E20[L]&&c[L]>o[L];
boolean sell=bear&&strong&&mdi[L]>pdi[L]&&c[L-1]>=E20[L-1]&&c[L]<E20[L]&&c[L]<o[L];
int hr=Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.HOUR_OF_DAY);
boolean ses=hr>=sh&&hr<eh;
JSONObject stt=new JSONObject();stt.put("price",c[L]);stt.put("e50",E50[L]);stt.put("e200",E200[L]);stt.put("adx",ax[L]);stt.put("atr",atr);stt.put("trend",bull?"UP":bear?"DOWN":"SIDE");stt.put("ses",ses);stt.put("ts",System.currentTimeMillis());
sp.edit().putString("state",stt.toString()).putString("err","").apply();
String side=buy?"BUY":sell?"SELL":"";
if(!side.isEmpty()&&ses&&atr>atrMin&&sp.getLong("lastT",0)!=ep){
double lo=Math.min(l[L],Math.min(l[L-1],l[L-2])),hi=Math.max(h[L],Math.max(h[L-1],h[L-2]));
double sl=side.equals("BUY")?lo-0.5*atr:hi+0.5*atr;double tp=c[L]+2*(c[L]-sl);
JSONArray old=new JSONArray(sp.getString("sigs","[]"));JSONObject x=new JSONObject();
x.put("t",ep);x.put("side",side);x.put("entry",c[L]);x.put("sl",sl);x.put("tp",tp);
JSONArray ns=new JSONArray();ns.put(x);for(int i=0;i<old.length()&&i<49;i++)ns.put(old.get(i));
sp.edit().putString("sigs",ns.toString()).putLong("lastT",ep).apply();
String msg=side+" @ "+String.format("%.2f",c[L])+"  SL "+String.format("%.2f",sl)+"  TP "+String.format("%.2f",tp);
Notification nn=new Notification.Builder(this,"sig").setContentTitle("GOLD "+side).setContentText(msg).setSmallIcon(android.R.drawable.ic_menu_compass).setAutoCancel(true).build();
((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify((int)(ep%100000),nn);}
}
}
