package com.salman.goldbot;
import android.content.SharedPreferences;
import org.json.*;
import java.io.File;
import java.util.*;
/** Test page: runs the same Step17 logic as live trading on past candles */
final class GTest {
  static volatile String state="{}"; private static volatile boolean busy=false;
  static synchronized void start(final SharedPreferences sp,final File dir,final String ids,final int tf,final int days){
    if(busy) return; busy=true; state="{\"run\":true}";
    new Thread(){ public void run(){
      JSONObject res=new JSONObject(); JSONArray list=new JSONArray();
      try{
        File folder=new File(dir,"tests"); File[] old=folder.listFiles();
        if(!sp.getBoolean("s32t",false)){ if(old!=null) for(File f:old) f.delete(); sp.edit().putBoolean("s32t",true).apply(); }
        for(String id:ids.split(",")){
          if(!Step17.is(id)) continue;
          int n=id.charAt(1)-'1'; String sym=Ea.sym(sp,id);
          Tester.Data d=Tester.load(dir,sym,tf,days,false,1000);
          Step17.Result r=Step17.run(n,G.cfg(sp,sp,id),G.smooth(sp),d.o,d.h,d.l,d.c,d.ep);
          double stake=Tester.dd(sp.getString("stake","10"),10), mult=Tester.dd(sp.getString("mult","100"),100);
          double comm=Cost.perTrade(sp,sym,stake,mult), usd=0, netR=0, pts=0; int wins=0, total=0;
          long from=d.ep[d.ep.length-1]-days*86400L; JSONArray rows=new JSONArray();
          for(Step17.Trade t:r.trades){
            if(d.ep[t.start]<from) continue;
            double move=(t.exit-t.entry)*t.side, money=Math.max(-stake*Ea.CAP,stake*mult*move/t.entry)-comm;
            total++; if(t.r>0) wins++; netR+=t.r; pts+=move; usd+=money;
            JSONObject q=new JSONObject(); q.put("t",d.ep[t.end]); q.put("s",t.side); q.put("r",t.r); q.put("usd",money); q.put("code",t.code); rows.put(q);
          }
          JSONObject q=new JSONObject(); q.put("name",Ea.name(id)); q.put("n",total); q.put("w",wins); q.put("r",netR); q.put("usd",usd); q.put("pts",pts);
          JSONArray last=new JSONArray(); for(int i=rows.length()-1;i>=0&&last.length()<20;i--) last.put(rows.get(i));
          q.put("rows",last); q.put("comm",comm); list.put(q);
        }
      }catch(Throwable e){ try{ res.put("err",String.valueOf(e.getMessage())); }catch(Exception x){} }
      try{ res.put("list",list); }catch(Exception e){}
      state=res.toString(); busy=false;
    }}.start();
  }
}
