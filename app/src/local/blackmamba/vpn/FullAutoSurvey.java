package local.blackmamba.vpn;

import org.json.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.AtomicInteger;

/** One cancellable survey. Measurements belong to this run only. Never selects a live route. */
final class FullAutoSurvey {
 interface Engine {int ping(String id)throws Exception;String country(String id)throws Exception;}
 final List<String> ids=new ArrayList<>();final Map<String,Integer> samples=new ConcurrentHashMap<>();final AtomicInteger done=new AtomicInteger();volatile boolean cancelled;
 FullAutoSurvey(JSONArray nodes)throws JSONException{for(int i=0;i<nodes.length();i++){JSONObject n=nodes.getJSONObject(i);if(!FullAutoPolicy.russianLabel(n.optString("name")))ids.add(n.getString("id"));}}
 String run(Engine engine,String current)throws InterruptedException,ExecutionException{
  return run(engine,current,false);
 }
 String run(Engine engine,String current,boolean slow)throws InterruptedException,ExecutionException{
  if(ids.isEmpty()||cancelled)return null;int count=slow?1:Math.min(ids.size(),FullAutoPolicy.FANOUT);ExecutorService pool=Executors.newFixedThreadPool(count);AtomicInteger index=new AtomicInteger();List<Future<?>> work=new ArrayList<>();
  try{
   for(int i=0;i<count;i++)work.add(pool.submit(()->{int pos;while(!cancelled&&(pos=index.getAndIncrement())<ids.size()){String id=ids.get(pos);int ms=-1;try{ms=slow?SlowProbe.run(()->cancelled,()->engine.ping(id),-1):engine.ping(id);}catch(InterruptedException e){Thread.currentThread().interrupt();return;}catch(Exception ignored){}samples.put(id,ms);done.incrementAndGet();}}));
   for(Future<?> f:work)f.get();
   for(String id:FullAutoPolicy.rank(samples,current)){if(cancelled)return null;try{String country=slow?SlowProbe.run(()->cancelled,()->engine.country(id),""):engine.country(id);if(FullAutoPolicy.foreign(country))return id;}catch(InterruptedException e){throw e;}catch(Exception ignored){}}
   return null;
  }finally{pool.shutdownNow();}
 }
}
