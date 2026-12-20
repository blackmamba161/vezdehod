package local.blackmamba.vpn;
import android.app.Notification;
import android.app.*;import android.content.*;import android.content.pm.*;import android.net.*;import android.os.*;import io.nekohasekai.libbox.*;import org.json.*;import java.net.*;import java.io.*;import java.util.*;import java.util.concurrent.*;import static local.blackmamba.vpn.Store.*;

public class TunnelService extends VpnService implements PlatformInterface {
 public static volatile TunnelService instance;public static volatile String status="off",error="",network="wifi",server="";public static volatile String health=L10n.s(R.string.msg_5f496335d3);public static volatile int lastPing=-1;public static final Map<String,Integer> pings=new ConcurrentHashMap<>();public static volatile double down=0,up=0;public static volatile long totalDown=0,totalUp=0;private volatile Configuration.Plan connectedScope=null;
 private volatile ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();private final ExecutorService tests=Executors.newFixedThreadPool(2);private final ExecutorService pingWorker=Executors.newFixedThreadPool(4);private final Map<String,List<TestResult>> pendingPings=new HashMap<>();private final Set<String> refreshing=ConcurrentHashMap.newKeySet();private final Map<String,Long> refreshAttempt=new ConcurrentHashMap<>();private volatile ConnectionDeadline connectionDeadline=new ConnectionDeadline();private final ExecutorService aborter=Executors.newSingleThreadExecutor();private final java.util.concurrent.locks.ReentrantLock tunLock=new java.util.concurrent.locks.ReentrantLock();private volatile BoxService box;private ParcelFileDescriptor tun;private java.lang.Process xray;private XrayProcesses groups;private volatile Network underlying;private boolean coreIpv6;SocketProtector socketProtector;private InterfaceUpdateListener listener;private ConnectivityManager cm;private boolean registered=false;private volatile boolean wanted=false;private volatile long epoch=0;private long retryAt=0,lastHealth=0;private long scannedEpoch=-1;/* Package-visible: a service probe is in flight; radarBusy() decides when the home radar shows it. */static volatile boolean checkingHealth=false;private final FailoverPolicy failover=new FailoverPolicy();private String primary="";private long lastTime=0,lastUp=0,lastDown=0;private String password=UUID.randomUUID().toString();private final Map<String,Integer> ports=new HashMap<>();private ScheduledFuture<?> refresh;private int deadChecks=0,wedges,stopWedges;private volatile int workerGeneration;private volatile VpnRecovery recovery;private final ScheduledExecutorService watchdog=Executors.newSingleThreadScheduledExecutor();private final java.util.concurrent.atomic.AtomicLong heartbeat=new java.util.concurrent.atomic.AtomicLong();private volatile long coreStartedAt,brownAt,brownWindowStart;private int brownRestarts;/* Health cadence counters (worker-confined): consecutive answered / failed checks, failed fail-open probes. */private volatile int steadyChecks,errorChecks,recoveryAttempts;private final java.util.concurrent.atomic.AtomicLong ownerCalls=new java.util.concurrent.atomic.AtomicLong(),ownerMs=new java.util.concurrent.atomic.AtomicLong(),ownerMax=new java.util.concurrent.atomic.AtomicLong(),ownerMiss=new java.util.concurrent.atomic.AtomicLong();
 private final java.util.concurrent.atomic.AtomicBoolean networkQueued=new java.util.concurrent.atomic.AtomicBoolean();private final java.util.concurrent.atomic.AtomicBoolean reloadQueued=new java.util.concurrent.atomic.AtomicBoolean();
 private final ExecutorService healthChecks=Executors.newFixedThreadPool(2);
 private final ExecutorService fullSurveys=Executors.newSingleThreadExecutor();
 private final FullAutoPolicy fullPolicy=new FullAutoPolicy();
 private volatile FullAutoSurvey survey;
 private volatile boolean fullMode;
 private String fullWinner="";private int exitPort;private boolean revalidateExit;
 String surveyProgress(){FullAutoSurvey run=survey;return run==null?"":run.done.get()+"/"+run.ids.size();}
 boolean canRescan(){return fullMode&&wanted&&!isStopping()&&box!=null&&underlying!=null;}
 void applyFullMode(){try{worker.execute(()->{if(wanted&&!isStopping()&&fullMode!=Store.get(this).data.optBoolean(FullAutoPolicy.KEY))startCore(true);});}catch(RejectedExecutionException ignored){}}
 void rescan(){try{worker.execute(()->{if(wanted&&!isStopping()&&fullMode&&box!=null&&underlying!=null&&survey==null)launchSurvey();});}catch(RejectedExecutionException ignored){}}
 private void cancelSurvey(){FullAutoSurvey old=survey;if(old!=null)old.cancelled=true;survey=null;}
 private String notifiedSurvey="";
 /* The shade follows the survey counter like the round button and returns to the normal status when the survey ends. */
 void surveyNotification(){if(!wanted||isStopping())return;String now=survey==null?"":surveyProgress();if(now.equals(notifiedSurvey))return;notifiedSurvey=now;notifyStatus(currentStatusText());}
 /* The winner keeps serving while the survey the new network demands runs; only its result replaces the route. */
 private void fullNetworkChanged(){cancelSurvey();checkingHealth=false;deadChecks=0;lastHealth=0;steadyChecks=0;revalidateExit=true;epoch++;cancelDelays();pings.clear();fullPolicy.networkChanged();}
 private void launchSurvey(){
  if(survey!=null||underlying==null||!wanted||isStopping()||!Store.get(this).data.optBoolean(FullAutoPolicy.KEY))return;
  final FullAutoSurvey run;try{run=new FullAutoSurvey(Store.get(this).data.getJSONArray("servers"));}catch(Exception e){fail(e);return;}
  final BoxService engine=box;final XrayProcesses runtime=groups;final Network net=underlying;final long generation=epoch;
  final String current=fullWinner,secret=password;final int port=exitPort;final boolean slow=Store.get(this).data.optBoolean(Preferences.SLOW_BATCH_PING);
  survey=run;if(recovery!=null)recovery=VpnRecovery.CHECKING;notifiedSurvey="";surveyNotification();
  fullSurveys.execute(()->{
   String best=null;try{best=run.run(new FullAutoSurvey.Engine(){
    public int ping(String id)throws Exception{if(run.cancelled)return -1;runtime.borrow(id);try{return run.cancelled?-1:engine.mobileDelayFor(id,4500);}finally{runtime.giveBack(id);}}
    public String country(String id)throws Exception{if(run.cancelled)return "";runtime.borrow(id);try{return run.cancelled?"":FullAutoExit.country(port,id,secret);}finally{runtime.giveBack(id);}}
   },current,slow);}catch(Exception e){NetworkErrors.record("auto-scan","",e.toString());}
   final String winner=best;try{worker.execute(()->{
    if(survey!=run)return;survey=null;
    if(run.cancelled||!wanted||isStopping()||box!=engine||epoch!=generation||!net.equals(underlying)||!Store.get(this).data.optBoolean(FullAutoPolicy.KEY))return;
    if(!net.equals(ProbeManager.physical(this))){scheduleNetwork();return;}
    pings.putAll(run.samples);long now=SystemClock.elapsedRealtime();
    try{
     if(winner==null){fullUnavailable(now,true);return;}
     if(!winner.equals(server)){runtime.borrow(winner);try{engine.mobileSelect(winner);}catch(Exception e){runtime.giveBack(winner);throw e;}runtime.giveBack(server);}
     server=primary=fullWinner=winner;deadChecks=errorChecks=0;revalidateExit=false;recovery=null;lastHealth=now;fullPolicy.success(now);
     connectionResult(run.samples.get(winner));notifyStatus(label());
    }catch(Exception e){NetworkErrors.record("auto-select","",e.toString());fullUnavailable(now);}
   });}catch(RejectedExecutionException ignored){}
  });
 }
 private void fullUnavailable(long now){fullUnavailable(now,false);}
 /* An empty survey retries quickly after a network change; a dead winner keeps the regular cooldown. */
 private void fullUnavailable(long now,boolean emptySurvey){
  String previous=server;fullWinner="";lastPing=-1;deadChecks=0;fullPolicy.next=emptySurvey?fullPolicy.surveyFailed(now):now<fullPolicy.incidentAllowed?fullPolicy.incidentAllowed:fullPolicy.backoff(now);
  if(Store.get(this).data.optBoolean("failOpen",true)){
   if(!server.equals("direct"))failOpen(box);
   if(server.equals("direct")){groups.giveBack(previous);recovery=VpnRecovery.until(now,fullPolicy.next);}
  }else try{box.mobileSelect(FullAutoPolicy.HOLD);groups.giveBack(previous);server=primary="";recovery=null;retryHealth();}catch(Exception e){fail(e);}
 }
 private void maintainFull(long now){
  if(underlying==null||survey!=null||checkingHealth)return;
  if(fullWinner.isEmpty()){if(now>=fullPolicy.next)launchSurvey();return;}
  if(fullPolicy.forceSurvey){launchSurvey();return;}
  if(!revalidateExit&&fullPolicy.next!=0&&now>=fullPolicy.next&&Store.get(this).data.optBoolean(FullAutoPolicy.PERIODIC,true)){launchSurvey();return;}
  long interval=deadChecks>0?10000:steadyChecks>=7?300000:steadyChecks>=4?120000:steadyChecks>=2?60000:30000;
  if(lastHealth!=0&&now-lastHealth<interval&&(now-lastHealth<10000||NetworkErrors.failures(now,10000)<6))return;
  lastHealth=now;checkingHealth=true;final long gen=epoch;final BoxService engine=box;final String id=fullWinner;final boolean checkExit=revalidateExit;final int port=exitPort;
  healthChecks.execute(()->{int measured=-1;try{int ms=engine.mobileDelayFor(id,4500);if(ms>=0&&(!checkExit||FullAutoPolicy.foreign(FullAutoExit.country(port,id,password))))measured=ms;}catch(Exception ignored){}
   final int ms=measured;try{worker.execute(()->{
    if(epoch!=gen||box!=engine||!wanted||!fullMode)return;checkingHealth=false;
    if(survey!=null||!id.equals(fullWinner))return;
    if(ms>=0){deadChecks=0;revalidateExit=false;steadyChecks=Math.min(8,steadyChecks+1);fullPolicy.stable(SystemClock.elapsedRealtime());connectionResult(ms);return;}
    retryHealth();if(++deadChecks<2)return;long failedAt=SystemClock.elapsedRealtime();
    if(failedAt<fullPolicy.incidentAllowed){fullUnavailable(failedAt);return;}
    fullPolicy.backoff(failedAt);launchSurvey();
   });}catch(RejectedExecutionException ignored){}
  });
 }
 static volatile java.util.function.Function<String,Integer> testHealthReply;
 private final java.util.concurrent.atomic.AtomicBoolean stopping=new java.util.concurrent.atomic.AtomicBoolean();
 private volatile boolean shutdownComplete;
 private volatile long stopStarted;
 private static final String STOP_LOG="VezdehodStop";
 boolean isStopping(){return stopping.get();}
 private final ConnectivityManager.NetworkCallback callback=new ConnectivityManager.NetworkCallback(){public void onAvailable(Network n){scheduleNetwork();}public void onLost(Network n){scheduleNetwork();}public void onCapabilitiesChanged(Network n,NetworkCapabilities c){scheduleNetwork();}public void onLinkPropertiesChanged(Network n,LinkProperties p){scheduleNetwork();}};
 public static void start(Context c){c.startForegroundService(new Intent(c,TunnelService.class).setAction("start"));}
 public static void stop(Context c){TunnelService current=instance;if(current!=null)current.requestStop();}
 public static void reload(){TunnelService s=instance;if(s==null||!s.reloadQueued.compareAndSet(false,true))return;try{s.worker.execute(()->{s.reloadQueued.set(false);if(s.wanted)s.startCore();});}catch(RejectedExecutionException ignored){s.reloadQueued.set(false);}}
 @Override public void onCreate(){super.onCreate();instance=this;cm=getSystemService(ConnectivityManager.class);try{socketProtector=new SocketProtector(this,()->underlying);}catch(IOException e){throw new IllegalStateException("Cannot create outbound socket protection",e);}getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("vpn",L10n.s(R.string.msg_643b39ad20),NotificationManager.IMPORTANCE_LOW));watchdog.scheduleWithFixedDelay(this::checkWorker,5,5,TimeUnit.SECONDS);}
 @Override public void onConfigurationChanged(android.content.res.Configuration configuration){super.onConfigurationChanged(configuration);L10n.invalidate();getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("vpn",L10n.s(R.string.msg_643b39ad20),NotificationManager.IMPORTANCE_LOW));if(wanted)notifyStatus(currentStatusText());}
 private SharedPreferences sessionPreferences(){return getSharedPreferences("vpn-session",MODE_PRIVATE);}
 @Override public int onStartCommand(Intent i,int flags,int startId){
  if(i!=null&&"stop".equals(i.getAction())){requestStop();return START_NOT_STICKY;}
   /* OEM freezers thaw a frozen VPN only for system-initiated binder calls: this alarm is that wake-up source. */
   boolean wake=i!=null&&"wake".equals(i.getAction());
   if(wake&&wanted){if(isStopping())return START_NOT_STICKY;try{worker.execute(()->{if(!wanted||isStopping())return;stats();autoRefresh();maintenance();armWake();});}catch(RejectedExecutionException ignored){}return START_STICKY;}
   if(isStopping())return START_NOT_STICKY;
   boolean bare=i!=null&&"test-bare-tun".equals(i.getAction())&&(getApplicationInfo().flags&ApplicationInfo.FLAG_DEBUGGABLE)!=0;
   /* HyperOS "OneKeyClean" kills the process while the tunnel is up and this alarm restarts it with wanted=false: rebuild the tunnel like a cold start, or stop cleanly. The old early return left a service that only answered "stop" to the first tap on Power. */
   if((i==null||wake)&&(!sessionPreferences().getBoolean("requested",false)||!Store.get(this).data.optBoolean("reconnect",true)||prepare(this)!=null)){
   stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId);return START_NOT_STICKY;
  }
  if(!bare)sessionPreferences().edit().putBoolean("requested",true).apply();
  notifyStatus(wanted?currentStatusText():L10n.s(R.string.msg_40b27edf9a));
  worker.execute(()->{
   if(wanted||isStopping())return;wanted=true;if(isStopping()){wanted=false;return;}
   try{
    if(!registered){cm.registerNetworkCallback(new NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),callback);registered=true;}
    updateNetwork();if(bare){startBareTun();return;}startCore();if(wake)fullPolicy.resumed();
    if(wanted){refresh=loop();armWake();}
   }catch(Exception e){if(wanted)fail(e);}
  });
  // Android may restore a user-started foreground VPN after process eviction, but not after a user stop.
  return bare?START_NOT_STICKY:START_STICKY;
 }
 private void startBareTun()throws Exception{
  Builder builder=new Builder().setSession("TUN shutdown test").setMtu(1400).setMetered(network.equals("cellular"));
  builder.addAddress("172.19.0.1",30).addRoute("192.0.2.0",24).addAllowedApplication(getPackageName());
  tunLock.lock();try{if(!wanted)return;tun=builder.establish();if(tun==null)throw new IOException("Could not establish test TUN");}finally{tunLock.unlock();}
  status="connected";
 }
 ParcelFileDescriptor keepTestTunOpen()throws IOException{
  if((getApplicationInfo().flags&ApplicationInfo.FLAG_DEBUGGABLE)==0)throw new SecurityException("Test build required");
  tunLock.lock();try{if(tun==null)throw new IOException("Test TUN is not open");return ParcelFileDescriptor.dup(tun.getFileDescriptor());}finally{tunLock.unlock();}
 }
 VpnRecovery directRecovery(){VpnRecovery state=recovery;return state!=null&&wanted&&status.equals("connected")&&server.equals("direct")?state:null;}
 String currentStatusText(){return switch(status){
  case "connected"->label();case "waiting"->L10n.s(R.string.msg_a6ee13c1ee);
  case "retrying"->L10n.s(R.string.connection_retry_pending);case "error"->L10n.s(R.string.msg_4ec4a7927c);
  default->L10n.s(R.string.msg_aa409ed202);
 };}
 /* While a survey runs the shade carries the same counter as the round button on the home screen. */
 void notifyStatus(String text){if(survey!=null)text=L10n.s(R.string.connection_recovery_checking)+" · "+surveyProgress();
  Intent open=new Intent(this,MainActivity.class);PendingIntent pi=PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
  PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,TunnelService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
  Notification.Builder n=new Notification.Builder(this,"vpn").setSmallIcon(R.drawable.ic_vpn).setColor(0xff39aaf8).setContentTitle(L10n.s(R.string.app_name)).setContentText(text).setContentIntent(pi).setSound(null).setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,L10n.s(R.string.msg_94d07a2171),stop).build());
  VpnRecovery direct=directRecovery();
  // System UI timers outlive the app process on some Android builds. Keep the live timer on the home screen only.
  if(direct!=null)n.setContentTitle(L10n.s(R.string.connection_temporary_unavailable)).setContentText(L10n.s(R.string.connection_direct)).setShowWhen(false);
  try{startForeground(1,n.build());}catch(RuntimeException e){/* An alarm-restarted process may lack the right to go foreground; the next wake-up retries. */android.util.Log.w(STOP_LOG,"startForeground refused: "+e.getClass().getSimpleName());}
 }
 void scheduleNetwork(){if(!networkQueued.compareAndSet(false,true))return;try{worker.execute(()->{networkQueued.set(false);if(!wanted)return;try{Network previous=underlying;updateNetwork();boolean changed=!Objects.equals(previous,underlying);if(fullMode&&changed)fullNetworkChanged();if(box!=null){if(coreIpv6!=effectiveIpv6()||(xray!=null&&underlying!=null&&!Objects.equals(previous,underlying))){EventLog.add(this,L10n.s(R.string.msg_683f4493ca));startCore(true);return;}if(fullMode){if(changed){box.resetNetwork();status=underlying==null?"waiting":server.equals("direct")?"connected":"connecting";notifyStatus(currentStatusText());}return;}String selected=Store.get(this).selected(network);if(!Objects.equals(previous,underlying)||!selected.equals(primary)){epoch++;cancelDelays();pings.clear();primary=selected;deadChecks=0;recovery=null;if(groups!=null)groups.ensure(selected);box.mobileSelect(selected);server=selected;health=L10n.s(R.string.msg_5f496335d3);lastPing=-1;failover.reset();checkingHealth=false;lastHealth=0;status=underlying==null?"waiting":"connecting";error="";box.resetNetwork();lastTime=0;EventLog.add(this,L10n.s(R.string.msg_b3be92a610)+(network.equals("wifi")?"Wi-Fi":L10n.s(R.string.msg_9dfa170d49)));}if(underlying!=null){if(status.equals("waiting")){status="connecting";lastHealth=0;}notifyStatus(currentStatusText());}else{status="waiting";health=L10n.s(R.string.msg_f0a50c59fc);notifyStatus(L10n.s(R.string.msg_a6ee13c1ee));}}}catch(Exception e){fail(e);}});}catch(RejectedExecutionException ignored){networkQueued.set(false);}}
 void updateNetwork() throws Exception {Network best=null;int bestScore=-1;for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);if(c==null||!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)||c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue;int score=(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)?100:0)+(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)?20:10);if(score>bestScore){bestScore=score;best=n;}}Network previous=underlying;underlying=best;if(best!=null){NetworkCapabilities c=cm.getNetworkCapabilities(best);network=c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)?"cellular":"wifi";}if(!Objects.equals(previous,best))setUnderlyingNetworks(best==null?null:new Network[]{best});updateListener();}
 // Only advertise IPv6 to clients when the underlying network can route it.
 // Otherwise gVisor accepts the TCP handshake before the direct IPv6 dial fails,
 // preventing Chromium's Happy Eyeballs from falling back to IPv4.
 boolean nativeIpv6(){return supportsIpv6(underlying==null?null:cm.getLinkProperties(underlying));}
 boolean effectiveIpv6(){return Store.get(this).data.optBoolean("ipv6",true)&&nativeIpv6();}
 static boolean supportsIpv6(LinkProperties p){
  if(p==null)return false;boolean address=false,route=false;
  for(LinkAddress a:p.getLinkAddresses())if(a.getAddress() instanceof Inet6Address&&!a.getAddress().isLinkLocalAddress()&&!a.getAddress().isLoopbackAddress()&&!a.getAddress().isAnyLocalAddress())address=true;
  for(RouteInfo r:p.getRoutes())if(r.isDefaultRoute()&&r.getDestination().getAddress() instanceof Inet6Address)route=true;
  return address&&route;
 }
 String label(){if(server.equals("direct"))return (network.equals("wifi")?"Wi-Fi":L10n.s(R.string.msg_6679cdceb0))+" · "+L10n.s(R.string.msg_8db805fb1a);JSONObject n=Store.find(Store.get(this).data.optJSONArray("servers"),server);return (network.equals("wifi")?"Wi-Fi":L10n.s(R.string.msg_6679cdceb0))+" · "+(n==null?"VPN":n.optString("name"));}
 void startCore(){startCore(false);}
 void startCore(boolean networkHandover){if(!wanted)return;final long armedAt=SystemClock.elapsedRealtime();connectionDeadline.arm(20000,()->connectionTimedOut(armedAt));status="connecting";error="";notifyStatus(L10n.s(R.string.msg_40b27edf9a));BoxService mine=null;long token=-1;try{closeCore(networkHandover);token=epoch;JSONObject d=Store.get(this).snapshot();boolean enabled=d.optBoolean(FullAutoPolicy.KEY);if(!enabled||enabled!=fullMode){fullWinner="";fullPolicy.reset();}fullMode=enabled;
  String selected=d.optString(d.optBoolean("auto",true)?network:d.optString("manual","wifi"));d.put("networkIpv6",nativeIpv6());d.put("gvisorSupported",Libbox.mobileGvisorSupported());coreIpv6=d.optBoolean("ipv6",true)&&d.getBoolean("networkIpv6");ports.clear();JSONArray ns=d.getJSONArray("servers");if(fullMode&&ns.length()>0){if(!fullWinner.isEmpty()&&find(ns,fullWinner)==null){fullWinner="";fullPolicy.next=0;}selected=fullWinner.isEmpty()?FullAutoPolicy.HOLD:fullWinner;
   // Only the in-memory builder snapshot needs a valid seed; never overwrite manual settings.
   d.put("auto",true).put(network,fullWinner.isEmpty()?ns.getJSONObject(0).getString("id"):fullWinner);}
  List<ServerSocket> reserved=new ArrayList<>();try{if(fullMode){ServerSocket guard=new ServerSocket(0,0,InetAddress.getByName("127.0.0.1"));reserved.add(guard);exitPort=guard.getLocalPort();}for(int i=0;i<ns.length();i++){JSONObject n=ns.getJSONObject(i);if(Arrays.asList("xhttp","xray","xray-group").contains(n.getJSONObject("outbound").getString("type"))){ServerSocket ss=new ServerSocket(0,0,InetAddress.getLoopbackAddress());reserved.add(ss);ports.put(n.getString("id"),ss.getLocalPort());}}}finally{for(ServerSocket ss:reserved)ss.close();}Configuration.Result config=Configuration.build(d,network,ports,password);
  if(fullMode){JSONObject cfg=new JSONObject(config.singbox);FullAutoExit.configure(cfg,ns,exitPort,password);JSONArray outs=cfg.getJSONArray("outbounds");JSONObject selector=null;for(int j=0;j<outs.length();j++)if("auto".equals(outs.getJSONObject(j).optString("tag")))selector=outs.getJSONObject(j);
   selector.getJSONArray("outbounds").put(FullAutoPolicy.HOLD);selector.put("default",selected);outs.put(obj("type","block","tag",FullAutoPolicy.HOLD));config.singbox=cfg.toString();}
  SetupOptions options=new SetupOptions();options.setBasePath(getFilesDir().getPath());options.setWorkingPath(getFilesDir().getPath());options.setTempPath(getCacheDir().getPath());options.setFixAndroidStack(true);Libbox.setup(options);CoreRuntime.configure(this);Libbox.checkConfig(config.singbox);
  if(config.xray!=null){File f=new File(getFilesDir(),"xray.json");RuntimeSecrets.write(f,XrayBootstrap.runtime(config.xray,underlying));ProcessBuilder process=new ProcessBuilder(getApplicationInfo().nativeLibraryDir+"/libxray.so","run","-config",f.getPath()).redirectErrorStream(true).redirectOutput(new File("/dev/null"));socketProtector.apply(process);xray=process.start();Thread.sleep(300);if(!xray.isAlive())throw new Exception(L10n.s(R.string.msg_87fe71dbf1));}
  if(!wanted)throw new InterruptedException("Connection cancelled");groups=new XrayProcesses(this,config.groups);if(fullMode)groups.borrow(selected);else groups.ensure(selected);JSONArray routeRules=d.optJSONArray("rules");for(int ri=0;routeRules!=null&&ri<routeRules.length();ri++){JSONObject r=routeRules.getJSONObject(ri);if(r.optBoolean("enabled",true))groups.ensure(r.optString("target").replace("server:",""));}groups.ensure(d.optString("defaultTarget").replace("server:",""));
  if(!wanted)throw new InterruptedException("Connection cancelled");mine=Libbox.newService(config.singbox,this);if(!wanted||token!=epoch){mine.mobileCancel();throw new InterruptedException("Connection cancelled");}box=mine;mine.start();if(!wanted||token!=epoch)throw new InterruptedException("Connection cancelled");/* Native selector restores cache before its configured default: enforce the app selection. */mine.mobileSelect(selected);server=FullAutoPolicy.HOLD.equals(selected)?"":selected;primary=server;failover.reset();lastHealth=0;steadyChecks=0;errorChecks=0;health=L10n.s(R.string.msg_5f496335d3);lastPing=-1;retryAt=0;deadChecks=0;recovery=null;coreStartedAt=SystemClock.elapsedRealtime();NetworkErrors.resetFailures();ownerCalls.set(0);ownerMs.set(0);ownerMax.set(0);ownerMiss.set(0);EventLog.add(this,L10n.s(R.string.msg_b84eb59edf));status=underlying==null?"waiting":"connecting";lastTime=0;notifyStatus(underlying==null?L10n.s(R.string.msg_a6ee13c1ee):L10n.s(R.string.msg_aa409ed202));
  if(fullMode){connectionDeadline.clear();revalidateExit=!fullWinner.isEmpty();if(fullWinner.isEmpty()){if(fullPolicy.next>SystemClock.elapsedRealtime())fullUnavailable(SystemClock.elapsedRealtime());else fullPolicy.next=0;}return;}
  // The engine startup deadline is separate from the two bounded health checks.
  String backup=d.optString(Preferences.fallbackKey(d.optBoolean("auto",true)?network:d.optString("manual","wifi")));
  if(wanted&&underlying!=null&&!backup.equals(selected)&&find(ns,backup)!=null){final long rearmedAt=SystemClock.elapsedRealtime();connectionDeadline.arm(20000,()->connectionTimedOut(rearmedAt));}
 }catch(Exception e){/* A wedged worker may finish long after a newer cycle or the watchdog took over: it must not touch that state. */if(token>=0&&token!=epoch){if(mine!=null&&box!=mine)try{mine.mobileCancel();}catch(Exception ignored){}return;}if(wanted)fail(e);else closeCore();}}
 int connectionPing(BoxService current,XrayProcesses processes,String id)throws Exception{return connectionPing(current,processes,id,id);}
 int connectionPing(BoxService current,XrayProcesses processes,String id,String route)throws Exception{
  java.util.function.Function<String,Integer> fixture=testHealthReply;
  if(fixture!=null&&(getApplicationInfo().flags&ApplicationInfo.FLAG_DEBUGGABLE)!=0){Integer reply=fixture.apply(id);if(reply!=null)return reply;}
  if(processes!=null)processes.ensure(id);
  if(processes==null||!processes.configs.containsKey(id))return current.mobileDelay(route);
  /* Two bounded attempts at most: the old 8-second loop started a new URL test every 150 ms, so a dead server meant dozens of overlapping TLS handshakes per check. */
  Exception last=null;for(int attempt=0;attempt<2;attempt++){try{int ping=current.mobileDelayFor(route,6000);if(ping>=0)return ping;}catch(Exception e){last=e;}if(attempt==0)Thread.sleep(300);}
  throw last==null?new IOException("Connection check failed"):last;
 }
 void connectionResult(int ping){
  connectionDeadline.clear();lastPing=ping;pings.put(server,ping);if(ping>=0){wedges=0;stopWedges=0;}
  String next=underlying==null?"waiting":ping>=0?"connected":"error";
  String previous=status;status=next;
  error=next.equals("error")?L10n.s(R.string.connection_unavailable):"";
  health=ping>=0?L10n.s(R.string.msg_e66c7d3fa3):L10n.s(R.string.msg_a2ca43d182);
  if(!previous.equals(next))notifyStatus(next.equals("connected")?label():next.equals("waiting")?L10n.s(R.string.msg_a6ee13c1ee):L10n.s(R.string.msg_4ec4a7927c));
 }
 /** Switch the live selector to "direct" without touching the TUN; DNS follows via the vezdehod-selector route. */
 void failOpen(BoxService current){
  try{if(groups!=null)groups.ensure("direct");current.mobileSelect("direct");server="direct";recoveryAttempts=0;recovery=VpnRecovery.waitFrom(SystemClock.elapsedRealtime());error="";health=L10n.s(R.string.msg_ecd3610b6d);status="connected";EventLog.add(this,L10n.s(R.string.msg_6268037bd9));notifyStatus(label());}
  catch(Exception e){fail(e);}
 }
 void closeCore(){closeCore(false);}
 void closeCore(boolean keepTun){/* A worker abandoned by the watchdog must not tear down the cycle that replaced it. */final int generation=workerGeneration;
  cancelSurvey();epoch++;checkingHealth=false;cancelDelays();pings.clear();recovery=null;deadChecks=0;connectedScope=null;
  long before=SystemClock.elapsedRealtime();if(box!=null){try{box.close();}catch(Exception ignored){}if(generation!=workerGeneration)return;box=null;}
  long nativeDone=SystemClock.elapsedRealtime();
  // libbox closes its duplicate fd. Keep the platform fd during network handover only:
  // releasing the last fd here removes the VPN before the replacement can establish.
  if(!keepTun)closeTun();if(generation!=workerGeneration)return;
  if(xray!=null){xray.destroy();try{if(!xray.waitFor(2,TimeUnit.SECONDS))xray.destroyForcibly();}catch(Exception ignored){}xray=null;}
  if(groups!=null){groups.close();groups=null;}
  if(isStopping())android.util.Log.i(STOP_LOG,"core="+(nativeDone-before)+" ms, processes="+(SystemClock.elapsedRealtime()-nativeDone)+" ms, tun handles="+tunHandleCount());
  new File(getFilesDir(),"xray.json").delete();down=up=0;totalDown=totalUp=0;server="";lastPing=-1;
 }
 private static int tunHandleCount(){
  File dir=new File("/proc/self/fd");String[] names=dir.list();if(names==null)return -1;int handles=0;
  for(String name:names)try{String path=android.system.Os.readlink(new File(dir,name).getPath());if(path.equals("/dev/tun")||path.equals("/dev/net/tun"))handles++;}catch(android.system.ErrnoException ignored){}
  return handles;
 }
 void fail(Exception e){connectionDeadline.clear();error=safeError(e);status="error";closeCore();health=L10n.s(R.string.msg_8d41645d5d);retryAt=SystemClock.elapsedRealtime()+Store.get(this).data.optInt("retrySeconds",15)*1000L;EventLog.add(this,L10n.s(R.string.msg_15da4eee64));notifyStatus(L10n.s(R.string.msg_4ec4a7927c));}
 public static String safeError(Exception e){String m=e.getMessage();if(m==null)m=e.getClass().getSimpleName();return m.replaceAll("(?i)(vless|vmess|trojan|ss|https?)://[^\\s]+",L10n.s(R.string.msg_a24fd4542e)).replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,}",L10n.s(R.string.msg_1c64a8bede));}
 void closeTun(){ParcelFileDescriptor stale=null;try{/* A wedged establish()/close() may hold tunLock: never wait on it, the watchdog must stay responsive. */if(!tunLock.tryLock(2000,TimeUnit.MILLISECONDS)){android.util.Log.w(STOP_LOG,"tunLock busy, TUN close skipped");return;}try{stale=tun;tun=null;}finally{tunLock.unlock();}}catch(InterruptedException e){Thread.currentThread().interrupt();return;}if(stale!=null)try{stale.close();}catch(Exception ignored){}}
 void abortCore(){closeTun();BoxService current=box;if(current!=null)try{aborter.execute(()->{try{current.mobileCancel();}catch(Exception ignored){}});}catch(RejectedExecutionException ignored){}}
 void connectionTimedOut(long armedAt){if(!wanted||!status.equals("connecting"))return;if(SystemClock.elapsedRealtime()-armedAt>35000){/* The OEM power manager froze the whole process, so the engine never got its 20 s: start over instead of blaming the server. */EventLog.add(this,L10n.s(R.string.msg_9b36be9334));final long token=epoch;try{worker.execute(()->{if(wanted&&epoch==token&&status.equals("connecting"))startCore();});}catch(RejectedExecutionException ignored){}return;}wanted=false;epoch++;error=L10n.s(R.string.connection_timeout);status="error";health=L10n.s(R.string.msg_8d41645d5d);/* Tell the user before the teardown: it may contend with a wedged engine. */notifyStatus(L10n.s(R.string.msg_4ec4a7927c));abortCore();try{worker.execute(this::closeCore);}catch(RejectedExecutionException ignored){}}
 void requestStop(){if(!stopping.compareAndSet(false,true))return;cancelWake();sessionPreferences().edit().putBoolean("requested",false).apply();cancelSurvey();stopStarted=SystemClock.elapsedRealtime();android.util.Log.i(STOP_LOG,"stop requested, tun handles="+tunHandleCount());wanted=false;epoch++;connectionDeadline.clear();status="stopping";error="";abortCore();try{worker.execute(this::shutdown);}catch(RejectedExecutionException ignored){}}
  /* HiOS USF and similar OEM freezers pause the whole process while it looks idle, even with a live TUN. A periodic alarm is the one wake-up they honour; the health check it triggers counts as traffic, which keeps the process out of the idle set. */
 /* Only OEM freezers need the periodic wake-up; elsewhere it only costs battery. */
 static boolean freezerVendor(){String v=(Build.MANUFACTURER+" "+Build.BRAND).toLowerCase(java.util.Locale.ROOT);for(String s:new String[]{"tecno","infinix","itel","xiaomi","redmi","poco","huawei","honor","oppo","realme","vivo","iqoo","meizu","oneplus"})if(v.contains(s))return true;return false;}
 void armWake(){if(!wanted||isStopping()||!freezerVendor())return;try{AlarmManager am=getSystemService(AlarmManager.class);PendingIntent pi=PendingIntent.getService(this,2,new Intent(this,TunnelService.class).setAction("wake"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);long at=SystemClock.elapsedRealtime()+45000;if(Build.VERSION.SDK_INT<31||am.canScheduleExactAlarms())am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,at,pi);else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,at,pi);}catch(Exception e){NetworkErrors.record("wake",server,e.toString());}}
 void cancelWake(){try{getSystemService(AlarmManager.class).cancel(PendingIntent.getService(this,2,new Intent(this,TunnelService.class).setAction("wake"),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT));}catch(Exception ignored){}}
 ScheduledFuture<?> loop(){ScheduledFuture<?> previous=refresh;if(previous!=null)previous.cancel(false);heartbeat.set(SystemClock.elapsedRealtime());return worker.scheduleWithFixedDelay(()->{try{surveyNotification();stats();autoRefresh();maintenance();brownOut();}catch(Throwable t){android.util.Log.w(STOP_LOG,"maintenance loop error: "+t);}finally{heartbeat.set(SystemClock.elapsedRealtime());}},1,1,TimeUnit.SECONDS);}
 /** The serialized worker can wedge inside a native engine call or a vendor VPN binder call: abandon the thread, never the service. */
 void checkWorker(){
  if(shutdownComplete)return;final long now=SystemClock.elapsedRealtime();
  if(isStopping()){if(stopStarted==0||now-stopStarted<30000)return;}
  else if(now-heartbeat.get()<45000)return;
  else{final java.util.concurrent.CountDownLatch probe=new java.util.concurrent.CountDownLatch(1);try{worker.execute(probe::countDown);if(probe.await(20,TimeUnit.SECONDS)){heartbeat.set(SystemClock.elapsedRealtime());return;}}catch(InterruptedException e){Thread.currentThread().interrupt();return;}catch(Exception ignored){return;}}
  android.util.Log.w(STOP_LOG,"worker wedged: status="+status+" wanted="+wanted+" epoch="+epoch+"\n"+stacks());EventLog.add(this,L10n.s(R.string.msg_15da4eee64));
  ScheduledFuture<?> previous=refresh;if(previous!=null){previous.cancel(false);refresh=null;}
  ScheduledExecutorService stale=worker;worker=Executors.newSingleThreadScheduledExecutor();stale.shutdownNow();
  ConnectionDeadline old=connectionDeadline;connectionDeadline=new ConnectionDeadline();old.close();
  BoxService stuck=box;box=null;if(stuck!=null)try{aborter.execute(()->{try{stuck.mobileCancel();}catch(Exception ignored){}});}catch(RejectedExecutionException ignored){}
  cancelSurvey();epoch++;workerGeneration++;checkingHealth=false;networkQueued.set(false);reloadQueued.set(false);cancelDelays();closeTun();heartbeat.set(now);wedges++;
  if(isStopping()){if(++stopWedges>=3){shutdownComplete=true;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();return;}worker.execute(this::shutdown);return;}
  status="error";error=L10n.s(R.string.connection_timeout);health=L10n.s(R.string.msg_8d41645d5d);deadChecks=0;recovery=null;
  refresh=loop();if(wedges>=3)wanted=false;else retryAt=now+Store.get(this).data.optInt("retrySeconds",15)*1000L;if(wanted)armWake();notifyStatus(L10n.s(R.string.msg_4ec4a7927c));
 }
 static String stacks(){StringBuilder b=new StringBuilder();for(Map.Entry<Thread,StackTraceElement[]> e:Thread.getAllStackTraces().entrySet()){Thread t=e.getKey();String n=t.getName();if(!(n.startsWith("pool-")||n.startsWith("Thread-")||n.startsWith("vpn-protect")))continue;b.append(n).append(' ').append(t.getState()).append('\n');for(StackTraceElement f:e.getValue())b.append("  at ").append(f).append('\n');}return b.toString();}
 /* adb shell dumpsys activity service local.blackmamba.vpn/.TunnelService */
 @Override protected void dump(FileDescriptor fd,PrintWriter w,String[] args){w.println("status="+status+" wanted="+wanted+" stopping="+isStopping()+" server="+server+" network="+network+" epoch="+epoch+" checkingHealth="+checkingHealth+" recovery="+recovery+" wedges="+wedges+" heartbeatAgeMs="+(SystemClock.elapsedRealtime()-heartbeat.get())+" underlying="+underlying);w.println("box="+(box!=null)+" tun="+(tun!=null)+" groups="+(groups!=null)+" xray="+(xray!=null)+" error="+error);w.println("lastPing="+lastPing+" healthAgeMs="+(lastHealth==0?-1:SystemClock.elapsedRealtime()-lastHealth)+" setupFailures30s="+NetworkErrors.failures(SystemClock.elapsedRealtime(),30000)+" brownRestarts="+brownRestarts+" ownerCalls="+ownerCalls+" ownerAvgMs="+(ownerCalls.get()==0?0:ownerMs.get()/ownerCalls.get())+" ownerMaxMs="+ownerMax.get()+" ownerMiss="+ownerMiss.get()+" coreAgeMs="+(coreStartedAt==0?-1:SystemClock.elapsedRealtime()-coreStartedAt)+" steadyChecks="+steadyChecks+" errorChecks="+errorChecks+" recoveryAttempts="+recoveryAttempts+" fullAuto="+fullMode+" survey="+surveyProgress());w.print(stacks());}
void shutdown(){
  android.util.Log.i(STOP_LOG,"worker entered after "+(SystemClock.elapsedRealtime()-stopStarted)+" ms");wanted=false;cancelWake();connectionDeadline.clear();
  EventLog.add(this,L10n.s(R.string.msg_c0b5a5c3bd));health=L10n.s(R.string.msg_5f496335d3);if(refresh!=null)refresh.cancel(false);
  if(registered){cm.unregisterNetworkCallback(callback);registered=false;}
  closeCore();shutdownComplete=true;
  Network stale=null;
  try{if(!isAlwaysOn()&&!isLockdownEnabled())for(Network n:cm.getAllNetworks())if(hasOwnTunnel(n)){stale=n;break;}}
  catch(RuntimeException e){android.util.Log.w(STOP_LOG,"VPN state unavailable: "+e.getClass().getSimpleName());}
  if(stale==null){finishShutdown(null);return;}
  Network lingering=stale;worker.schedule(()->finishShutdown(lingering),350,TimeUnit.MILLISECONDS);
 }
 private boolean hasOwnTunnel(Network n){
  NetworkCapabilities capabilities=cm.getNetworkCapabilities(n);
  if(capabilities==null||!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return false;
  int owner=capabilities.getOwnerUid();if(owner!=-1&&owner!=android.os.Process.myUid())return false;
  LinkProperties links=cm.getLinkProperties(n);if(links==null)return false;
  String ifName=links.getInterfaceName();if(ifName==null)return false;
  // ConnectivityManager can briefly report a VPN that the kernel has already brought down.
  try{java.net.NetworkInterface iface=java.net.NetworkInterface.getByName(ifName);if(iface==null||!iface.isUp())return false;}catch(SocketException ignored){}
  for(LinkAddress address:links.getLinkAddresses())if("172.19.0.1".equals(address.getAddress().getHostAddress()))return true;
  return false;
 }
 void finishShutdown(Network lingering){
  try{
   if(lingering!=null&&stopWedges==0&&!isAlwaysOn()&&!isLockdownEnabled()&&hasOwnTunnel(lingering)&&prepare(this)==null){
    // Public VpnService handover resets the old system interface. The replacement has no Internet routes or VPN DNS.
    try(ParcelFileDescriptor empty=new Builder().setSession(L10n.s(R.string.app_name)).addAddress("192.0.2.1",32)
      .allowFamily(android.system.OsConstants.AF_INET6).addAllowedApplication(getPackageName()).establish()){
     if(empty!=null)android.util.Log.i(STOP_LOG,"stale interface reset through VPN handover");
    }
   }
  }catch(Exception e){android.util.Log.w(STOP_LOG,"VPN handover unavailable: "+e.getClass().getSimpleName());}
  finally{stopForeground(STOP_FOREGROUND_REMOVE);android.util.Log.i(STOP_LOG,"stopSelf after "+(SystemClock.elapsedRealtime()-stopStarted)+" ms");stopSelf();}
 }
 @Override public void onRevoke(){requestStop();}
 @Override public void onDestroy(){cancelSurvey();fullSurveys.shutdownNow();watchdog.shutdownNow();connectionDeadline.close();if(socketProtector!=null)socketProtector.close();wanted=false;abortCore();aborter.shutdown();if(registered){cm.unregisterNetworkCallback(callback);registered=false;}if(!shutdownComplete)worker.execute(this::closeCore);worker.shutdown();healthChecks.shutdownNow();tests.shutdownNow();pingWorker.shutdownNow();cancelDelays();error="";status="off";instance=null;if(stopStarted!=0)android.util.Log.i(STOP_LOG,"destroyed after "+(SystemClock.elapsedRealtime()-stopStarted)+" ms");super.onDestroy();}
 synchronized void stats(){if(box==null)return;try{JSONObject s=new JSONObject(box.mobileStats());long now=SystemClock.elapsedRealtime(),u=s.optLong("up"),d=s.optLong("down");if(lastTime>0){up=Math.max(0,u-lastUp)*.008/(now-lastTime);down=Math.max(0,d-lastDown)*.008/(now-lastTime);}lastTime=now;lastUp=u;lastDown=d;totalUp=u;totalDown=d;if(groups!=null)groups.check();if(xray!=null&&!xray.isAlive())throw new Exception(L10n.s(R.string.msg_28fc95b5ac));}catch(Exception e){fail(e);}}
 private long checked=0;void autoRefresh(){long now=System.currentTimeMillis();if(now-checked<60000)return;checked=now;try{JSONArray p=Store.get(this).snapshot().getJSONArray("profiles");for(int i=0;i<p.length();i++){JSONObject x=p.getJSONObject(i);String id=x.getString("id");if(!x.optBoolean("auto",true)||!x.optString("type").equals("subscription")||now-x.optLong("updated")<=3600000||now-refreshAttempt.getOrDefault(id,0L)<300000||!refreshing.add(id))continue;refreshAttempt.put(id,now);tests.execute(()->{try{JSONObject r=Subscriptions.fetch(x,this);if(Store.get(this).putProfileIfCurrent(x,r.getJSONObject("profile"),r.getJSONArray("servers")))reload();}catch(Exception ignored){}finally{refreshing.remove(id);}});}}catch(Exception ignored){}}
 /* Package-visible: the home radar pulses only for the checks the user waits on: connecting, a retry while there is no VPN, recovery, or a probe that decides on the reserve. The routine 30-second probe of a healthy tunnel stays silent. */
 static boolean radarBusy(){TunnelService s=instance;return checkingHealth&&(s==null||!status.equals("connected")||lastPing<0||!server.equals(s.primary));}
 void maintenance(){
   if(!wanted)return;long now=SystemClock.elapsedRealtime();JSONObject data=Store.get(this).data;
   if(box==null){if(underlying!=null&&data.optBoolean("reconnect",true)&&now>=retryAt){retryAt=now+data.optInt("retrySeconds",15)*1000L;EventLog.add(this,L10n.s(R.string.msg_9b36be9334));startCore();}return;}
   /* The system app list is fixed while the TUN lives: when Wi-Fi <-> cellular flips the plan may change, so rebuild the tunnel. */
   if(connectedScope!=null&&!connectedScope.equals(Configuration.plan(data,network))){EventLog.add(this,L10n.s(R.string.msg_c28130e4b1));startCore(true);return;}
   if(fullMode!=data.optBoolean(FullAutoPolicy.KEY)){startCore(true);return;}
   if(fullMode){maintainFull(now);return;}
   String net=data.optBoolean("auto",true)?network:data.optString("manual","wifi");String reserve=data.optString(Preferences.fallbackKey(net));
   final boolean hasReserve=!reserve.isEmpty()&&!reserve.equals(primary)&&find(data.optJSONArray("servers"),reserve)!=null;final boolean canFailOpen=data.optBoolean("failOpen",true);
   if(underlying==null||checkingHealth)return;
   final boolean recovering=recovery!=null;
   if(recovering){if(!recovery.isDue(now))return;recovery=VpnRecovery.CHECKING;notifyStatus(currentStatusText());}
   else{/* App connections dying through a "connected" tunnel pull the check forward instead of waiting out the back-off. */if(status.equals("connected")&&NetworkErrors.failures(now,10000)>=6){lastHealth=0;steadyChecks=0;}
    /* Cadence: fast while connecting or after a failure, backing off 30 → 60 → 120 → 300 s while the tunnel keeps answering, so an idle phone lets the modem sleep; failures back off 10 → 20 → 40 → 60 s. */
    long interval=status.equals("connected")?(steadyChecks>=7?300000:steadyChecks>=4?120000:steadyChecks>=2?60000:30000):Math.min(60000,10000<<Math.min(errorChecks,3));if(lastHealth!=0&&now-lastHealth<interval)return;}
   lastHealth=now;checkingHealth=true;final BoxService current=box;final XrayProcesses processes=groups;final long token=epoch;
   final String activeServer=server,mainServer=primary;final boolean usingReserve=!activeServer.equals(mainServer)&&!activeServer.equals("direct"),connecting=status.equals("connecting");
   healthChecks.execute(()->{
    int measured=-1,alternative=-1;
    if(recovering){
      /* Try the primary first, then the reserve; either can restore VPN routing. */
      try{measured=connectionPing(current,processes,mainServer);}catch(Exception e){NetworkErrors.record("health",mainServer,e.toString());}
    }else{
     try{measured=connectionPing(current,processes,activeServer,"auto");}catch(Exception e){NetworkErrors.record("health",activeServer,e.toString());}
     }
     String other=usingReserve?mainServer:reserve;
     if(hasReserve&&(usingReserve||measured<0))try{alternative=connectionPing(current,processes,other);}catch(Exception e){NetworkErrors.record("health-reserve",other,e.toString());}
    final int ping=measured,candidate=alternative;
    try{worker.execute(()->{
     if(!wanted||epoch!=token||box!=current){checkingHealth=false;return;}checkingHealth=false;
     if(ping<0&&candidate<0){steadyChecks=0;errorChecks=Math.min(errorChecks+1,4);}else if(ping>=0){steadyChecks=Math.min(steadyChecks+1,8);errorChecks=0;}
     pings.put(recovering?mainServer:activeServer,ping);
     try{
      if(recovering){
        FailoverPolicy.Decision choice=FailoverPolicy.recoverFromDirect(ping>=0,candidate>=0);
        if(choice!=FailoverPolicy.Decision.KEEP){
         boolean onReserve=choice==FailoverPolicy.Decision.RESERVE;String selected=onReserve?reserve:mainServer;
         if(groups!=null)groups.ensure(selected);current.mobileSelect(selected);server=selected;recovery=null;recoveryAttempts=0;deadChecks=0;failover.reset();
         connectionResult(onReserve?candidate:ping);EventLog.add(this,L10n.s(onReserve?R.string.msg_af26aede0a:R.string.msg_b4f1b04c34));notifyStatus(label());
        }
       else{recovery=VpnRecovery.waitFrom(SystemClock.elapsedRealtime(),++recoveryAttempts);notifyStatus(currentStatusText());}
       return;
      }
      int effective=ping;
       if(hasReserve){FailoverPolicy.Decision decision=failover.observe(usingReserve,ping>=0,candidate>=0,connecting);
       if(decision!=FailoverPolicy.Decision.KEEP){String selected=decision==FailoverPolicy.Decision.PRIMARY?mainServer:reserve;
        if(groups!=null)groups.ensure(selected);current.mobileSelect(selected);server=selected;epoch++;cancelDelays();effective=candidate;deadChecks=0;
        EventLog.add(this,decision==FailoverPolicy.Decision.PRIMARY?L10n.s(R.string.msg_ec7a0b7421):L10n.s(R.string.msg_af26aede0a));
       }
      }
      /* Two consecutive dead checks with no working reserve: fall open to direct instead of dropping the phone's connectivity. */
      if(canFailOpen&&ping<0&&candidate<0){
       if(++deadChecks>=2){failOpen(current);return;}
        retryHealth();return;
       }
       deadChecks=0;
       if(effective<0&&candidate>=0){retryHealth();return;}
       connectionResult(effective);
     }catch(Exception e){fail(e);}
    });}catch(RejectedExecutionException ignored){}
   });
  }
  /* The selector ping bypasses routing while every app connection can still die (a stalled socket-owner lookup, a wedged engine): a burst of setup failures on a "connected" tunnel means the phone is offline for the user. Restart the engine instead of waiting for an unrelated reload. */
  void brownOut(){if(fullMode&&survey!=null)return;long now=SystemClock.elapsedRealtime();if(!wanted||box==null||!status.equals("connected")||lastPing<0||server.equals("direct")||now-coreStartedAt<30000)return;
   int failures=NetworkErrors.failures(now,30000);if(failures<12)return;
   if(brownWindowStart==0||now-brownWindowStart>600000){brownWindowStart=now;brownRestarts=0;}
   if(brownRestarts>=3){error=L10n.s(R.string.msg_429b420d4f);return;}
   if(now-brownAt<90000)return;
   brownRestarts++;brownAt=now;android.util.Log.w(STOP_LOG,"brown-out: failures="+failures+"/30s ownerCalls="+ownerCalls+" ownerAvgMs="+(ownerCalls.get()==0?0:ownerMs.get()/ownerCalls.get())+" ownerMaxMs="+ownerMax.get()+" ownerMiss="+ownerMiss.get());EventLog.add(this,L10n.s(R.string.msg_ec66400fda));startCore();}
 void retryHealth(){connectionDeadline.clear();steadyChecks=0;lastPing=-1;health=L10n.s(R.string.connection_retry_pending);error="";status="retrying";notifyStatus(currentStatusText());}
 public void probe(TestResult callback){probeServer(server,callback);}
 public void probeServer(String id,TestResult callback){tests.execute(()->{try{BoxService current=box;long token=epoch;if(current==null)throw new Exception(L10n.s(R.string.msg_bc15101b19));if(groups!=null)groups.ensure(id);JSONObject r=new JSONObject(current.mobileProbe(id));if(epoch!=token)throw new Exception(L10n.s(R.string.msg_f96dbc41fe));if(id.equals(server)){lastPing=r.optInt("ping",-1);health=L10n.s(R.string.msg_e66c7d3fa3);}EventLog.add(this,L10n.s(R.string.msg_d2d78125b3));callback.done(r,null);}catch(Exception e){if(id.equals(server))health=L10n.s(R.string.msg_80f6d88155);EventLog.add(this,L10n.s(R.string.msg_c050b742cc));callback.done(null,safeError(e));}});}
 public interface TestResult{void done(JSONObject value,String err);}
 void scanPings(){if(box==null||underlying==null||!status.equals("connected")||scannedEpoch==epoch)return;scannedEpoch=epoch;JSONArray nodes=Store.get(this).data.optJSONArray("servers");for(int i=0;i<nodes.length();i++){String id=nodes.optJSONObject(i).optString("id");if(!id.equals(server))delay(id,(v,e)->{});}}
 public void delay(String id,TestResult callback){final BoxService current=box;final long token=epoch;final String key=token+":"+id;
  if(current==null){callback.done(null,L10n.s(R.string.msg_bc15101b19));return;}
  synchronized(pendingPings){List<TestResult> pending=pendingPings.get(key);if(pending!=null){pending.add(callback);return;}pending=new ArrayList<>();pending.add(callback);pendingPings.put(key,pending);}
  try{pingWorker.execute(()->{int result=-1;String error=null;try{if(current!=box||token!=epoch)throw new Exception(L10n.s(R.string.msg_d14be38b43));if(groups!=null)groups.ensure(id);result=current.mobileDelay(id);}catch(Exception e){error=safeError(e);}if(token==epoch&&current==box&&current!=null){pings.put(id,result);if(id.equals(server))lastPing=result;}else error=L10n.s(R.string.msg_d14be38b43);JSONObject value=null;try{if(error==null)value=obj("ping",result);}catch(Exception ignored){}finishDelay(key,value,error);});}catch(RejectedExecutionException e){finishDelay(key,null,L10n.s(R.string.msg_c0b5a5c3bd));}
 }
 void finishDelay(String key,JSONObject value,String error){List<TestResult> callbacks;synchronized(pendingPings){callbacks=pendingPings.remove(key);}if(callbacks!=null)for(TestResult callback:callbacks)try{callback.done(value,error);}catch(Exception ignored){}}
 void cancelDelays(){List<String> keys;synchronized(pendingPings){keys=new ArrayList<>(pendingPings.keySet());}for(String key:keys)finishDelay(key,null,L10n.s(R.string.msg_d14be38b43));}
 public void speed(TestResult callback){tests.execute(()->{try{BoxService current=box;if(current==null)throw new Exception(L10n.s(R.string.msg_bc15101b19));long token=epoch;String id=server;String r=current.mobileSpeed(id);if(token!=epoch||!id.equals(server))throw new Exception(L10n.s(R.string.msg_044b7bf56c));callback.done(new JSONObject(r),null);}catch(Exception e){callback.done(null,safeError(e));}});}
 @Override public int openTun(TunOptions o)throws Exception{final long token=epoch;if(prepare(this)!=null)throw new Exception(L10n.s(R.string.msg_cda6f16c5c));Builder b=new Builder().setSession(L10n.s(R.string.app_name)).setMtu(o.getMTU()).setMetered(network.equals("cellular"));RoutePrefixIterator a=o.getInet4Address();while(a.hasNext()){RoutePrefix p=a.next();b.addAddress(p.address(),p.prefix());}a=o.getInet6Address();while(a.hasNext()){RoutePrefix p=a.next();b.addAddress(p.address(),p.prefix());}b.addRoute("0.0.0.0",0).addRoute("::",0).addDnsServer("172.19.0.2");applyScope(b);b.setConfigureIntent(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE));if(!wanted)throw new IOException("Connection cancelled");ParcelFileDescriptor fresh=b.establish();/* establish() is a system binder call that can stall on vendor ROMs: hold no lock while it runs and reject the result of an obsolete cycle. */tunLock.lock();try{if(!wanted||token!=epoch){if(fresh!=null)try{fresh.close();}catch(Exception ignored){}throw new IOException("Connection cancelled");}
   if(fresh==null)throw new Exception(L10n.s(R.string.msg_a57d71f512));
   ParcelFileDescriptor previous=tun;tun=fresh;if(previous!=null)try{previous.close();}catch(IOException ignored){}return fresh.getFd();
  }finally{tunLock.unlock();}}
  /* System-level split tunnelling: the OS routes these apps around the TUN, so they see the plain Wi-Fi/cellular network instead of a VPN. */
 void applyScope(Builder b)throws Exception{JSONObject d=Store.get(this).data;connectedScope=d.optBoolean("appScope",Preferences.DEFAULT_APP_SCOPE)?Configuration.plan(d,network):null;if(connectedScope==null)return;PackageManager pm=getPackageManager();Set<String> installed=new HashSet<>();for(ApplicationInfo ai:pm.getInstalledApplications(0))installed.add(ai.packageName);int missing=0;for(String pkg:connectedScope.packages){if(installed.contains(pkg)){if(connectedScope.allow)b.addAllowedApplication(pkg);else b.addDisallowedApplication(pkg);}else missing++;}if(missing>0)EventLog.add(this,L10n.s(R.string.msg_dd22010599)+missing);}
 @Override public boolean usePlatformAutoDetectInterfaceControl(){return true;}@Override public void autoDetectInterfaceControl(int fd)throws Exception{Network captured=underlying;if(captured==null)throw new IOException("Physical network unavailable");if(!protect(fd))throw new Exception(L10n.s(R.string.msg_f132898dfe));try(ParcelFileDescriptor duplicate=ParcelFileDescriptor.fromFd(fd)){captured.bindSocket(duplicate.getFileDescriptor());}}
 @Override public boolean useProcFS(){return false;}
 @Override public int findConnectionOwner(int proto,String src,int sp,String dst,int dp)throws Exception{/* The app-side TCP handshake waits for this binder call: measure it, a stall here starves every app while the selector ping still passes. */long started=SystemClock.elapsedRealtime();try{int uid=cm.getConnectionOwnerUid(proto,new InetSocketAddress(InetAddress.getByName(src),sp),new InetSocketAddress(InetAddress.getByName(dst),dp));if(uid<0)ownerMiss.incrementAndGet();return uid;}finally{long spent=SystemClock.elapsedRealtime()-started;ownerCalls.incrementAndGet();ownerMs.addAndGet(spent);ownerMax.accumulateAndGet(spent,Math::max);}}
 @Override public String packageNameByUid(int uid){String[] p=getPackageManager().getPackagesForUid(uid);return p==null||p.length==0?"":p[0];}
 @Override public int uidByPackageName(String name)throws Exception{return getPackageManager().getApplicationInfo(name,0).uid;}
 @Override public void startDefaultInterfaceMonitor(InterfaceUpdateListener l)throws Exception{listener=l;updateListener();}@Override public void closeDefaultInterfaceMonitor(InterfaceUpdateListener l){listener=null;}
 void updateListener()throws Exception{InterfaceUpdateListener l=listener;if(l==null)return;LinkProperties p=underlying==null?null:cm.getLinkProperties(underlying);String name=p==null?"":p.getInterfaceName();java.net.NetworkInterface ni=name==null||name.isEmpty()?null:java.net.NetworkInterface.getByName(name);l.updateDefaultInterface(name==null?"":name,ni==null?-1:ni.getIndex(),network.equals("cellular"),false);}
 static StringIterator strings(List<String> list){return new StringIterator(){Iterator<String> it=list.iterator();public boolean hasNext(){return it.hasNext();}public String next(){return it.next();}public int len(){return list.size();}};}
 @Override public NetworkInterfaceIterator getInterfaces()throws Exception {List<io.nekohasekai.libbox.NetworkInterface> list=new ArrayList<>();for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);LinkProperties lp=cm.getLinkProperties(n);if(c==null||lp==null||c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))continue;java.net.NetworkInterface ni=java.net.NetworkInterface.getByName(lp.getInterfaceName());if(ni==null)continue;io.nekohasekai.libbox.NetworkInterface x=new io.nekohasekai.libbox.NetworkInterface();x.setName(ni.getName());x.setIndex(ni.getIndex());x.setMTU(ni.getMTU());x.setFlags(1|64|(ni.isLoopback()?8:0)|(ni.isPointToPoint()?16:0)|(ni.supportsMulticast()?4096:0));x.setType(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)?Libbox.InterfaceTypeWIFI:c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)?Libbox.InterfaceTypeCellular:Libbox.InterfaceTypeEthernet);x.setMetered(!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));List<String> ips=new ArrayList<>(),dns=new ArrayList<>();for(LinkAddress a:lp.getLinkAddresses())ips.add(a.toString());for(InetAddress a:lp.getDnsServers())dns.add(a.getHostAddress());x.setAddresses(strings(ips));x.setDNSServer(strings(dns));list.add(x);}return new NetworkInterfaceIterator(){Iterator<io.nekohasekai.libbox.NetworkInterface> it=list.iterator();public boolean hasNext(){return it.hasNext();}public io.nekohasekai.libbox.NetworkInterface next(){return it.next();}};}
 @Override public LocalDNSTransport localDNSTransport(){return new PlatformDns(()->underlying);}@Override public void writeLog(String text){if(NetworkErrors.setupFailure(text))NetworkErrors.markSetupFailure(SystemClock.elapsedRealtime());NetworkErrors.record("core",server,text);}@Override public boolean underNetworkExtension(){return false;}@Override public boolean includeAllNetworks(){return false;}@Override public WIFIState readWIFIState(){return Libbox.newWIFIState("","");}@Override public StringIterator systemCertificates(){return strings(Collections.emptyList());}@Override public void clearDNSCache(){}@Override public void sendNotification(io.nekohasekai.libbox.Notification n){}
}
