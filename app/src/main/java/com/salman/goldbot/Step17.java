package com.salman.goldbot;
import java.util.*;

/** Port of "Gold Bot - Step 17". Candles oldest first, CLOSED only, time in epoch seconds. */
public final class Step17 {
  public static final int EA=0,ST=1,BB=2,EF=3,TR=4, FIXED=1,TRAIL=2,TRAIL3=3;
  public static boolean is(String id){ return id!=null&&id.length()==2&&id.charAt(0)=='g'&&id.charAt(1)>='1'&&id.charAt(1)<='5'; }
  public static final String[] NAMES={"GB EA","GB ST","GB BB","GB EF","GB TR"};
  /** one closed candle for a live trade with a trailing exit: exit price or NaN; moves p.sl */
  public static double manage(Trade p,int mode,boolean keep,int i,double[] o,double[] h,double[] l,double[] c){
    boolean buy=p.side==1;
    if(buy?l[i]<=p.sl:h[i]>=p.sl) return p.sl;
    boolean three=i>=2; for(int j=0;j<3&&three;j++) three=buy?c[i-j]>o[i-j]:c[i-j]<o[i-j];
    if(mode==TRAIL3&&i-p.start>=3&&three) return c[i];
    if(keep&&(c[i]-p.entry)*p.side<=0) return Double.NaN;
    for(int j=i-1;j>=0;j--) if(buy?c[j]>o[j]:c[j]<o[j]){
      double g=buy?l[j]:h[j];
      if(buy?c[i]>o[i]&&g<c[i]:c[i]<o[i]&&g>c[i]) p.sl=buy?Math.max(p.sl,g):Math.min(p.sl,g);
      break; }
    return Double.NaN; }
  public static final class Cfg {
    public boolean on=true, trend, line=false, adxLv, adxUp, keepFirst=false, bufOn=false;
    public double adxMin=20, atrMin=0, buf=0.5, sl=3, tp=6; public int mode=FIXED;
    public double stFac=3, bbDev=1.5, efK=1.5; public int stPer=10, bbLen=20, wait=3, piv=5, emaLen=50, slope=5;
    public Cfg(int id){ trend=id!=EF; adxLv=adxUp=id==EA; }
  }
  public static final class Trade {
    public int side, start, end=-1, moves; public double entry, sl, firstSl, tp=Double.NaN, risk, exit, r;
    public String src, code; public List<double[]> trail=new ArrayList<>(); // {bar, new SL}
  }
  public static final class Result { public List<Trade> trades=new ArrayList<>(); public Trade open; public int[] trend; }

  public static Result run(int id, Cfg k, boolean smooth, double[] o, double[] h, double[] l, double[] c, long[] t){
    int n=c.length; Result res=new Result(); res.trend=new int[n];
    double[] e9=ema(c,9), e20=ema(c,20), e50=ema(c,50), e200=ema(c,200), trE=ema(c,k.emaLen);
    double[] tr=new double[n], tr1=nan(n), pd=nan(n), md=nan(n), hl2=new double[n];
    for(int i=0;i<n;i++){ hl2[i]=(h[i]+l[i])/2;
      tr[i]= i==0? h[i]-l[i] : Math.max(h[i]-l[i],Math.max(Math.abs(h[i]-c[i-1]),Math.abs(l[i]-c[i-1])));
      if(i>0){ tr1[i]=tr[i]; double up=h[i]-h[i-1], dn=l[i-1]-l[i];
        pd[i]= up>dn&&up>0?up:0; md[i]= dn>up&&dn>0?dn:0; } }
    double[] atr=rma(tr,14), tur=rma(tr1,14), rp=rma(pd,14), rm=rma(md,14), dp=nan(n), dm=nan(n), dx=nan(n);
    for(int i=0;i<n;i++){ dp[i]=100*rp[i]/tur[i]; dm[i]=100*rm[i]/tur[i];
      if(Double.isNaN(dp[i])&&i>0) dp[i]=dp[i-1]; if(Double.isNaN(dm[i])&&i>0) dm[i]=dm[i-1];
      double s=dp[i]+dm[i]; dx[i]=Math.abs(dp[i]-dm[i])/(s==0?1:s); }
    double[] adx=rma(dx,14); for(int i=0;i<n;i++) adx[i]*=100;
    int[] sd=superDir(k.stFac,k.stPer,tr,hl2,c), sd2=superDir(3,10,tr,hl2,c);

    double lastH=Double.NaN,prevH=Double.NaN,lastL=Double.NaN,prevL=Double.NaN; int held=0;
    double sumTp=0, dayAvgPrev=Double.NaN; int cnt=0; long day=Long.MIN_VALUE;
    double trV=Double.NaN, trF=Double.NaN; double[] f=nan(n); boolean[] turn=new boolean[n];
    int arm=0, armBar=0; double armH=0, armL=0;
    double gLowPrev=Double.NaN, rHighPrev=Double.NaN, gLowNow=Double.NaN, rHighNow=Double.NaN;
    Trade p=null;
    for(int i=0;i<n;i++){
      // trend line (swing strength 5, EMA 50, slope 5)
      if(i>=2*k.piv){ int q=i-k.piv; boolean ph=true, pl=true;
        for(int j=1;j<=k.piv;j++){ if(h[q-j]>h[q]||h[q+j]>=h[q]) ph=false; if(l[q-j]<l[q]||l[q+j]<=l[q]) pl=false; }
        if(ph){prevH=lastH; lastH=h[q];} if(pl){prevL=lastL; lastL=l[q];} }
      boolean up= lastH>prevH&&lastL>prevL&&c[i]>lastL&&c[i]>trE[i]&&i>=k.slope&&trE[i]>trE[i-k.slope];
      boolean dn= lastH<prevH&&lastL<prevL&&c[i]<lastH&&c[i]<trE[i]&&i>=k.slope&&trE[i]<trE[i-k.slope];
      int raw=up?1:dn?-1:0; held= raw!=0?raw: held!=0?held: c[i]>=trE[i]?1:-1;
      int trend=smooth?held:raw; res.trend[i]=trend;
      // day average, resets 00:00 UTC
      dayAvgPrev= cnt==0?Double.NaN:sumTp/cnt;
      long d=t[i]/86400; if(d!=day){ day=d; sumTp=0; cnt=0; } sumTp+=(h[i]+l[i]+c[i])/3; cnt++;
      // Fisher (9)
      if(i>=8){ double hi=hl2[i], lo=hl2[i]; for(int j=1;j<9;j++){ hi=Math.max(hi,hl2[i-j]); lo=Math.min(lo,hl2[i-j]); }
        double v=0.66*((hl2[i]-lo)/Math.max(hi-lo,0.001)-0.5)+0.67*nz(trV); trV= v>0.99?0.999: v<-0.99?-0.999:v;
        trF=0.5*Math.log((1+trV)/(1-trV))+0.5*nz(trF); }
      f[i]=trF;
      boolean buyEv=false, sellEv=false;
      if(i>=2){ double a=f[i], b=f[i-1], z=f[i-2];
        buyEv=(a>b&&b<=z&&a>0)||(a>0&&b<=0&&a>b); sellEv=(a<b&&b>=z&&a<0)||(a<0&&b>=0&&a<b); }
      turn[i]= i>=2 && ((f[i]-f[i-1]>0) != (f[i-1]-f[i-2]>0));
      int turns=0; for(int j=Math.max(0,i-8);j<=i;j++) if(turn[j]) turns++;
      // Triple: arm, then break
      int dir=sd2[i]<0?1:-1;
      if(arm!=0&&(i-armBar>k.wait||arm!=dir)) arm=0;
      boolean trB=arm==1&&i>armBar&&c[i]>armH, trS=arm==-1&&i>armBar&&c[i]<armL;
      boolean calm=!(trB||trS)&&turns<=3&&i>0&&adx[i]>adx[i-1];
      boolean nB=calm&&dir==1&&buyEv, nS=calm&&dir==-1&&sellEv;
      if(nB||nS){ armH=h[i]; armL=l[i]; armBar=i; }
      arm= (trB||trS)?0: nB?1: nS?-1: arm;
      // last green low / red high before this candle
      gLowPrev=gLowNow; rHighPrev=rHighNow; if(c[i]>o[i]) gLowNow=l[i]; if(c[i]<o[i]) rHighNow=h[i];
      // entry signals
      boolean b=false, s=false;
      if(id==EA){ if(i>0){ b=e50[i]>e200[i]&&dp[i]>dm[i]&&c[i-1]<=e20[i-1]&&c[i]>e20[i]&&c[i]>o[i];
          s=e50[i]<e200[i]&&dm[i]>dp[i]&&c[i-1]>=e20[i-1]&&c[i]<e20[i]&&c[i]<o[i]; }
        boolean atrOk=atr[i]>k.atrMin; b&=atrOk; s&=atrOk;
      } else if(id==ST){ if(i>0){ b=sd[i]<0&&sd[i-1]>0&&c[i]>e200[i]; s=sd[i]>0&&sd[i-1]<0&&c[i]<e200[i]; }
      } else if(id==BB){ if(i>=k.bbLen){ double[] x=band(c,i,k.bbLen,k.bbDev), y=band(c,i-1,k.bbLen,k.bbDev);
          boolean below=full(o,h,l,c,i,x[0],true)||full(o,h,l,c,i-1,y[0],true);
          boolean above=full(o,h,l,c,i,x[1],false)||full(o,h,l,c,i-1,y[1],false);
          b=below&&c[i]>x[0]&&c[i-1]<=y[0]; s=above&&c[i]<x[1]&&c[i-1]>=y[1]; }
      } else if(id==EF){ if(i>=5){ int q=i-1; int green=0, red=0;
          for(int j=2;j<=5;j++){ if(c[i-j]>o[i-j]) green++; if(c[i-j]<o[i-j]) red++; }
          double rng=h[q]-l[q], body=Math.abs(c[q]-o[q]);
          boolean exTop=rng>0&&((h[q]-Math.max(o[q],c[q]))/rng>=0.4||body/rng<=0.3||c[q]<o[q]);
          boolean exBot=rng>0&&((Math.min(o[q],c[q])-l[q])/rng>=0.4||body/rng<=0.3||c[q]>o[q]);
          b=Math.min(e9[q],dayAvgPrev)-c[q]>=k.efK*atr[i] && red>=3 && exBot && c[i]>o[i] && c[i]>h[q];
          s=c[q]-Math.max(e9[q],dayAvgPrev)>=k.efK*atr[i] && green>=3 && exTop && c[i]<o[i] && c[i]<l[q]; }
      } else { b=trB; s=trS; }
      // filters
      boolean adxOk=(!k.adxLv||adx[i]>k.adxMin)&&(!k.adxUp||(i>=2&&adx[i]>adx[i-2]));
      b&=k.on&&adxOk&&(!(k.trend||smooth)||trend>=0)&&(!k.line||e50[i]>e200[i]);
      s&=k.on&&adxOk&&(!(k.trend||smooth)||trend<=0)&&(!k.line||e50[i]<e200[i]);
      // open trade: exits, then trailing
      boolean free=p==null;
      if(p!=null){
        boolean isBuy=p.side==1;
        boolean slHit=isBuy?l[i]<=p.sl:h[i]>=p.sl;
        boolean tpHit=!slHit&&k.mode==FIXED&&(isBuy?h[i]>=p.tp:l[i]<=p.tp);
        boolean three=i>=2; for(int j=0;j<3&&three;j++) three=isBuy?c[i-j]>o[i-j]:c[i-j]<o[i-j];
        boolean cd=!slHit&&k.mode==TRAIL3&&i-p.start>=3&&three;
        if(slHit||tpHit||cd){
          p.exit=slHit?(isBuy?Math.min(o[i],p.sl):Math.max(o[i],p.sl)): tpHit?p.tp:c[i];
          p.code=slHit?(p.src.equals("T")?"T"+p.moves:p.src): tpHit?"TP":"3C";
          p.r=(p.exit-p.entry)*p.side/p.risk; p.end=i; res.trades.add(p); p=null;
        } else if(k.mode!=FIXED&&(!k.keepFirst||(c[i]-p.entry)*p.side>0)){
          double next=p.sl;
          if(isBuy&&c[i]>o[i]&&gLowPrev<c[i]) next=Math.max(p.sl,gLowPrev);
          if(!isBuy&&c[i]<o[i]&&rHighPrev>c[i]) next=Math.min(p.sl,rHighPrev);
          if(next!=p.sl){ p.sl=next; p.moves++; p.src="T"; p.trail.add(new double[]{i,next}); }
        }
      }
      // new entry (not on the candle that closed a trade)
      if(free&&(b||s)){
        p=new Trade(); p.side=b?1:-1; p.start=i; p.entry=c[i];
        if(k.mode==FIXED){ p.sl=c[i]-p.side*k.sl; p.tp=c[i]+p.side*k.tp; p.src="F"; }
        else { double a=Double.isNaN(atr[i])?h[i]-l[i]:atr[i];
          double sw= b? Math.min(Double.isNaN(gLowPrev)?l[i]:gLowPrev, Math.min(i>0?l[i-1]:l[i], l[i]))
                      : Math.max(Double.isNaN(rHighPrev)?h[i]:rHighPrev, Math.max(i>0?h[i-1]:h[i], h[i]));
          boolean good=b?sw<c[i]:sw>c[i];
          p.sl=(good?sw:c[i]-p.side*a)-p.side*(k.bufOn?k.buf*a:0); p.src=good?"I":"A"; }
        p.firstSl=p.sl; p.risk=Math.abs(c[i]-p.sl);
      }
    }
    res.open=p; return res;
  }
  static double nz(double v){ return Double.isNaN(v)?0:v; }
  static double[] nan(int n){ double[] a=new double[n]; Arrays.fill(a,Double.NaN); return a; }
  static double[] ema(double[] x,int len){ double[] r=new double[x.length]; double a=2.0/(len+1);
    for(int i=0;i<x.length;i++) r[i]=i==0?x[0]:a*x[i]+(1-a)*r[i-1]; return r; }
  static double[] rma(double[] x,int len){ double[] r=nan(x.length); double sum=0; int m=0;
    for(int i=0;i<x.length;i++){ if(Double.isNaN(x[i])) continue;
      if(m<len){ sum+=x[i]; if(++m==len) r[i]=sum/len; } else r[i]=(r[i-1]*(len-1)+x[i])/len; }
    return r; }
  static int[] superDir(double fac,int per,double[] tr,double[] hl2,double[] c){
    int n=c.length; double[] atr=rma(tr,per); int[] d=new int[n]; double pu=0, pl=0;
    for(int i=0;i<n;i++){ double up=hl2[i]+fac*atr[i], lo=hl2[i]-fac*atr[i];
      if(i>0){ if(!(lo>pl||c[i-1]<pl)) lo=pl; if(!(up<pu||c[i-1]>pu)) up=pu; }
      if(i==0||Double.isNaN(atr[i-1])) d[i]=1;
      else if(d[i-1]==1) d[i]=c[i]>up?-1:1; else d[i]=c[i]<lo?1:-1;
      pu=nz(up); pl=nz(lo); }
    return d; }
  static double[] band(double[] c,int i,int len,double dev){ double m=0,v=0;
    for(int j=0;j<len;j++) m+=c[i-j]; m/=len;
    for(int j=0;j<len;j++) v+=(c[i-j]-m)*(c[i-j]-m);
    double s=dev*Math.sqrt(v/len); return new double[]{m-s,m+s}; }
  static boolean full(double[] o,double[] h,double[] l,double[] c,int i,double band,boolean below){
    return below? o[i]<band&&c[i]<band&&l[i]<band&&h[i]<band : o[i]>band&&c[i]>band&&l[i]>band&&h[i]>band; }
}
