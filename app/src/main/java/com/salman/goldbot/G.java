package com.salman.goldbot;
import android.content.SharedPreferences;
import org.json.*;
/** live glue for the Step 17 strategies */
final class G {
  static final String[] KEYS={"flt","line","adxLv","adxUp","adxMin","atrMin","sl","tp","keep","bufOn","buf","stPer","stFac","bbLen","bbDev","efK","wait","smooth","piv","ema","slope"};
  static boolean global(String k){ return k.equals("smooth")||k.equals("piv")||k.equals("ema")||k.equals("slope"); }
  private static double num(SharedPreferences p,String key,double d,double lo,double hi){
    try{ double v=Double.parseDouble(p.getString(key,"")); return Math.max(lo,Math.min(hi,v)); }catch(Exception e){ return d; } }
  private static boolean on(SharedPreferences p,String key,boolean d){ return p.getString(key,d?"1":"0").equals("1"); }
  static boolean smooth(SharedPreferences sp){ return on(sp,"g_smooth",false); }
  static Step17.Cfg cfg(SharedPreferences sp,SharedPreferences p,String b){
    Step17.Cfg k=new Step17.Cfg(b.charAt(1)-'1'); String x=b+"_g_"; String m=Ea.exMode(p,b);
    k.mode=m.equals("trail")?Step17.TRAIL:m.equals("c3")?Step17.TRAIL3:Step17.FIXED;
    k.trend=on(p,x+"flt",k.trend); k.line=on(p,x+"line",false); k.adxLv=on(p,x+"adxLv",k.adxLv); k.adxUp=on(p,x+"adxUp",k.adxUp);
    k.adxMin=num(p,x+"adxMin",20,0,100); k.atrMin=num(p,x+"atrMin",0,0,1e9); k.sl=num(p,x+"sl",3,0.01,1e9); k.tp=num(p,x+"tp",6,0.01,1e9);
    k.keepFirst=on(p,x+"keep",false); k.bufOn=on(p,x+"bufOn",false); k.buf=num(p,x+"buf",0.5,0.05,100);
    k.stPer=(int)num(p,x+"stPer",10,2,50); k.stFac=num(p,x+"stFac",3,0.5,100); k.bbLen=(int)num(p,x+"bbLen",20,2,500); k.bbDev=num(p,x+"bbDev",1.5,0.5,100);
    k.efK=num(p,x+"efK",1.5,0.5,100); k.wait=(int)num(p,x+"wait",3,1,10);
    k.piv=(int)num(sp,"g_piv",5,2,100); k.emaLen=(int)num(sp,"g_ema",50,2,1000); k.slope=(int)num(sp,"g_slope",5,1,500);
    return k; }
  static String json(SharedPreferences sp,SharedPreferences p,String b){
    JSONObject o=new JSONObject();
    try{ Step17.Cfg k=cfg(sp,p,b);
      Object[] v={k.trend,k.line,k.adxLv,k.adxUp,k.adxMin,k.atrMin,k.sl,k.tp,k.keepFirst,k.bufOn,k.buf,k.stPer,k.stFac,k.bbLen,k.bbDev,k.efK,k.wait,smooth(sp),k.piv,k.emaLen,k.slope};
      for(int i=0;i<KEYS.length;i++) o.put(KEYS[i],v[i]); }catch(Exception e){}
    return o.toString(); }
  static void once(SharedPreferences sp){
    if(!sp.getBoolean("s32",false)){ StringBuilder on=new StringBuilder();
      for(String x:sp.getString("lives","").split(",")) if(Step17.is(Bots.base(x))) on.append(on.length()>0?",":"").append(x);
      sp.edit().putString("lives",on.toString()).putString("cur","g1").putBoolean("s32",true).apply(); }
    if(!sp.getBoolean("s30",false)) sp.edit().putString("lives","").putBoolean("run",false).putBoolean("s30",true).apply(); }
  static void manage(BotService s,String id,double[] o,double[] h,double[] l,double[] c,long[] ea,int L,double px){
    if(s.dv==null||!s.dv.trdUp) return;
    synchronized(BotService.LOCK){
      JSONArray a=s.trades(); boolean ch=false;
      for(int q=0;q<a.length();q++){
        JSONObject r=a.optJSONObject(q);
        if(r==null||!id.equals(r.optString("sid"))||!"open".equals(r.optString("state"))||r.optBoolean("closing",false)) continue;
        String m=r.optString("ex","own"); long cid=r.optLong("id",0);
        if(cid==0||!(m.equals("trail")||m.equals("c3"))) continue;
        Step17.Trade t=new Step17.Trade(); t.side="BUY".equals(r.optString("side"))?1:-1; t.sl=r.optDouble("vsl",0); t.entry=r.optDouble("entry",0); t.start=-1000;
        for(int j=0;j<=L;j++) if(ea[j]==r.optLong("t",0)) t.start=j;
        long last=r.optLong("lastEp",0); double ex=Double.NaN;
        for(int j=0;j<=L&&Double.isNaN(ex);j++){ if(ea[j]<=last) continue;
          ex=Step17.manage(t,m.equals("c3")?Step17.TRAIL3:Step17.TRAIL,cfg(s.sp,Bots.prefs(s.sp,id),Bots.base(id)).keepFirst,j,o,h,l,c); last=ea[j]; }
        if(Double.isNaN(ex)&&(t.side==1?px<=t.sl:px>=t.sl)) ex=px;
        try{ r.put("vsl",t.sl); r.put("lastEp",last);
          if(!Double.isNaN(ex)){ r.put("closing",true); r.put("note","Closed by the "+Bots.name(id)+" exit rule"); } }catch(Exception e){}
        ch=true; if(!Double.isNaN(ex)) s.dv.close(cid);
      }
      if(ch) s.saveTrades(a);
    }
  }
}
