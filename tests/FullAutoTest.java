package local.blackmamba.vpn;

import java.util.*;import java.util.concurrent.*;import org.json.*;import static local.blackmamba.vpn.Store.*;

public final class FullAutoTest {
 static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 public static void main(String[] args)throws Exception{
  JSONArray nodes=arr(obj("id","a","name","Fast","profile","first"),obj("id","b","name","Slower","profile","second"),obj("id","c","name","🇷🇺 RU"),obj("id","d","name","🇷🇺 → 🇩🇪"),obj("id","e","name","Offline"));
  FullAutoSurvey scan=new FullAutoSurvey(nodes);List<String> geo=new ArrayList<>();
  FullAutoSurvey.Engine engine=new FullAutoSurvey.Engine(){public int ping(String id){return Map.of("a",5,"b",60,"d",20,"e",-1).get(id);}public String country(String id){check(scan.done.get()==4,"rank only after full survey");geo.add(id);return Map.of("a","RU","d","XX","b","DE").get(id);}};
  check("b".equals(scan.run(engine,""))&&geo.equals(Arrays.asList("a","d","b")),"filter, measure all profiles and check exits in fresh ping order");
  check(FullAutoPolicy.russianLabel("Exit: Россия")&&!FullAutoPolicy.russianLabel("Brussels"),"RU word boundaries");
  check(FullAutoPolicy.rank(Map.of("a",10,"b",10),"b").get(0).equals("b"),"do not switch on a tie");
  scan.cancelled=true;check(scan.run(engine,"")==null,"cancel before dispatch");
  FullAutoSurvey interrupted=new FullAutoSurvey(nodes);check(interrupted.run(new FullAutoSurvey.Engine(){public int ping(String id){interrupted.cancelled=true;return 10;}public String country(String id){throw new AssertionError("checked stale network");}},"")==null,"discard cancelled measurements");
  FullAutoSurvey slow=new FullAutoSurvey(arr(nodes.getJSONObject(0),nodes.getJSONObject(1)));List<Long> starts=new CopyOnWriteArrayList<>();
  check("b".equals(slow.run(new FullAutoSurvey.Engine(){public int ping(String id){starts.add(System.nanoTime());return id.equals("b")?10:20;}public String country(String id){starts.add(System.nanoTime());return "DE";}},"",true)),"slow mode must still select the fastest foreign exit");
  check(starts.size()==3,"slow mode must probe both servers before checking the winner's exit");
  for(int i=1;i<starts.size();i++)check(starts.get(i)-starts.get(i-1)>=TimeUnit.MILLISECONDS.toNanos(950),"slow mode started another check too soon");
  FullAutoPolicy policy=new FullAutoPolicy();long now=100;for(int mins:new int[]{15,30,60,60}){check(policy.backoff(now)==now+mins*60000L,"incident cooldown");now=policy.incidentAllowed;}
  policy.success(now);check(policy.next-now==7200000,"two-hour cadence");policy.stable(now);check(policy.backoff(now)==now+900000,"reset after stability");
  FullAutoPolicy switched=new FullAutoPolicy();switched.success(now);switched.networkChanged();check(switched.forceSurvey&&switched.next==0,"network change demands a survey at once");
  check(switched.surveyFailed(now)==now+60000&&!switched.forceSurvey,"first empty survey retries in one minute");now=switched.next;
  check(switched.surveyFailed(now)==now+180000,"second empty survey retries in three minutes");now=switched.next;
  check(switched.surveyFailed(now)==now+900000,"third empty survey keeps the regular cooldown");
  FullAutoPolicy periodic=new FullAutoPolicy();periodic.networkChanged();periodic.surveyFailed(now);periodic.success(now);check(!periodic.forceSurvey&&periodic.surveyFailed(now)==now+900000,"success ends the fast chain");
  FullAutoPolicy rebuilt=new FullAutoPolicy();rebuilt.resumed();check(!rebuilt.forceSurvey&&rebuilt.surveyFailed(now)==now+60000&&rebuilt.surveyFailed(now+60000)==now+60000+180000,"a rebuilt process gets the quick retries without a forced survey");
  VpnRecovery recovery=VpnRecovery.until(now,now+3600000);check(recovery.remainingSeconds(now)==3600&&recovery.isDue(now+3600000),"use full-auto deadline in existing direct UI");
  check("NL".equals(FullAutoExit.parse("HTTP/1.1 200 OK\r\nX: loc=RU\r\n\r\nip=x\nloc=NL\n")),"use response body only");
  for(String trace:new String[]{"HTTP/1.1 301 Moved\r\n\r\nloc=NL","HTTP/1.0 200 OK\r\n\r\nloc=RU\nloc=NL"})check(!FullAutoPolicy.foreign(FullAutoExit.parse(trace)),"reject ambiguous trace or redirect");
  JSONObject cfg=obj("inbounds",arr(obj("tag","tun-in")),"route",obj("rules",arr(obj("action","reject")),"final","auto"));FullAutoExit.configure(cfg,nodes,25252,"secret");
  JSONObject local=cfg.getJSONArray("inbounds").getJSONObject(1);check(local.getString("listen").equals("127.0.0.1")&&local.getJSONArray("users").length()==5,"loopback auth");JSONArray rules=cfg.getJSONObject("route").getJSONArray("rules");
  check(rules.getJSONObject(0).getString("inbound").equals("tun-in")&&rules.getJSONObject(1).getString("outbound").equals("auto"),"preserve app rules and final");
  for(int i=2;i<rules.length()-1;i++){JSONObject rule=rules.getJSONObject(i);check(rule.getString("auth_user").equals(rule.getString("outbound"))&&rule.getInt("port")==443&&rule.getString("ip_cidr").equals("1.1.1.1/32"),"restricted verifier");}check(rules.getJSONObject(rules.length()-1).getString("action").equals("reject"),"no verifier fallback");
  System.out.println("PASS full-auto survey, ranking, RU/unknown, cancellation, network-change retries, cooldown, timer and scoped exit verification");
 }
}
