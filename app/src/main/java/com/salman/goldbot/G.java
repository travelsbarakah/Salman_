package com.salman.goldbot;
import android.content.SharedPreferences;
import org.json.*;
/** live glue for the Step 17 strategies */
final class G {
  static void once(SharedPreferences sp){ if(!sp.getBoolean("s30",false)) sp.edit().putString("lives","").putBoolean("run",false).putBoolean("s30",true).apply(); }
  static void manage(BotService s,String id,double[] o,double[] h,double[] l,double[] c,long[] ea,int L,double px){
    if(s.dv==null||!s.dv.trdUp) return;
    synchronized(BotService.LOCK){
      JSONArray a=s.trades(); boolean ch=false;
      for(int q=0;q<a.length();q++){
        JSONObject r=a.optJSONObject(q);
        if(r==null||!id.equals(r.optString("sid"))||!"open".equals(r.optString("state"))||r.optBoolean("closing",false)) continue;
        String m=r.optString("ex","own"); long cid=r.optLong("id",0);
        if(cid==0||!(m.equals("trail")||m.equals("c3"))) continue;
        Step17.Trade t=new Step17.Trade(); t.side="BUY".equals(r.optString("side"))?1:-1; t.sl=r.optDouble("vsl",0); t.start=-1000;
        for(int j=0;j<=L;j++) if(ea[j]==r.optLong("t",0)) t.start=j;
        long last=r.optLong("lastEp",0); double ex=Double.NaN;
        for(int j=0;j<=L&&Double.isNaN(ex);j++){ if(ea[j]<=last) continue;
          ex=Step17.manage(t,m.equals("c3")?Step17.TRAIL3:Step17.TRAIL,j,o,h,l,c); last=ea[j]; }
        if(Double.isNaN(ex)&&(t.side==1?px<=t.sl:px>=t.sl)) ex=px;
        try{ r.put("vsl",t.sl); r.put("lastEp",last);
          if(!Double.isNaN(ex)){ r.put("closing",true); r.put("note","Closed by the "+Bots.name(id)+" exit rule"); } }catch(Exception e){}
        ch=true; if(!Double.isNaN(ex)) s.dv.close(cid);
      }
      if(ch) s.saveTrades(a);
    }
  }
}
