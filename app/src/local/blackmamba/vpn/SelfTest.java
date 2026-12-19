package local.blackmamba.vpn;
import android.app.*;import android.os.*;import android.content.*;import org.json.*;import java.util.*;
import java.security.cert.CertificateException;import java.security.cert.X509Certificate;import javax.net.ssl.*;
/** Portable, opt-in instrumentation; excluded from ordinary release APKs. */
public class SelfTest extends Instrumentation {
 volatile MainActivity currentActivity;Bundle args;public void onCreate(Bundle b){args=b;start();}
 void check(boolean value,String why)throws Exception{if(!value)throw new Exception(why);}
 void waitForState(java.util.function.BooleanSupplier ready,long timeout,String error)throws Exception{
  long until=SystemClock.elapsedRealtime()+timeout;
  while(!ready.getAsBoolean()&&SystemClock.elapsedRealtime()<until)Thread.sleep(40);
  check(ready.getAsBoolean(),error);
 }
 void verifyDirectRecovery(Context c,Bundle result)throws Exception{
  TunnelService.start(c);
  waitForState(()->TunnelService.status.equals("retrying")||TunnelService.status.equals("error"),14000,"Missing first VPN retry state");
  TunnelService service=TunnelService.instance;
  check(service!=null&&TunnelService.status.equals("retrying")&&service.directRecovery()==null,"First failure falsely advertised direct fallback or raised a hard error");
  waitForState(()->service.directRecovery()!=null||TunnelService.status.equals("error"),18000,"Fallback was not entered");
  VpnRecovery countdown=service.directRecovery();
  check(countdown!=null&&countdown.remainingSeconds(SystemClock.elapsedRealtime())>0,"Missing countdown on direct fallback");
  NotificationManager notifications=c.getSystemService(NotificationManager.class);
  if(notifications.areNotificationsEnabled())waitForState(()->{
   for(android.service.notification.StatusBarNotification item:notifications.getActiveNotifications())if(item.getId()==1){
    Bundle extra=item.getNotification().extras;
    return L10n.s(R.string.connection_temporary_unavailable).equals(extra.getString(Notification.EXTRA_TITLE))&&L10n.s(R.string.connection_direct).equals(extra.getString(Notification.EXTRA_TEXT))&&!extra.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER);
   }
   return false;
  },2500,"Fallback notification should show its status without a system timer");
  stage("fallback-countdown-passed");
  waitForState(()->service.directRecovery()==VpnRecovery.CHECKING,18000,"Recovery check did not follow the countdown");
  check(countdown.isDue(SystemClock.elapsedRealtime()),"Recovery checked too early");
  waitForState(()->service.directRecovery()!=null&&service.directRecovery()!=VpnRecovery.CHECKING,13000,"Failed recovery check did not schedule another attempt");
  check(service.directRecovery().remainingSeconds(SystemClock.elapsedRealtime())>0,"Retry countdown expired too early");
  result.putString("result","PASS soft retry before fallback, real direct fallback, scheduled countdown, checking state and next attempt");
 }
 private void probeCertificateAudit(android.content.Context c,Store store,JSONObject data,Bundle result)throws Exception{
  if("yes".equals(args.getString("compare"))){
   String pin="aB".repeat(32),certLink="vless://00000000-0000-4000-8000-000000000001@example.invalid:443?security=tls&pcs=";
   for(String transport:new String[]{"tcp","raw","xhttp"}){
    JSONObject tls=probeXrayTls(Subscriptions.node(certLink+pin+"&type="+transport,"probe-fixture"));
    check(tls!=null&&pin.toLowerCase(Locale.ROOT).equals(tls.optString("pinnedPeerCertSha256"))&&!tls.optBoolean("allowInsecure"),"TLS pin lost during import");
   }
   check(probeXrayTls(Subscriptions.node(certLink+"&type=xhttp","probe-fixture")).optString("pinnedPeerCertSha256").isEmpty(),"Pin must be opt-in");
   try{Subscriptions.node(certLink+"bad&"+"type=xhttp","probe-fixture");throw new AssertionError("Malformed certificate pin accepted");}catch(IllegalArgumentException expected){}
  }
  Set<String> wanted=new HashSet<>(Arrays.asList(args.getString("nodes","").split(",")));
  JSONArray servers=data.getJSONArray("servers"),profiles=data.getJSONArray("profiles");
  JSONArray before=new JSONArray(),after=new JSONArray();
  Map<String,Set<String>> targets=new LinkedHashMap<>();
  for(int i=0;i<servers.length();i++){
   JSONObject node=servers.getJSONObject(i);String hash=Integer.toHexString(node.getString("id").hashCode());
   if(wanted.contains(hash))targets.computeIfAbsent(node.getString("profile"),k->new HashSet<>()).add(hash);
  }
  Map<String,String> audit=new TreeMap<>();
  for(Map.Entry<String,Set<String>> target:targets.entrySet()){
   for(String hash:target.getValue())audit.put(hash,"not-found-in-current-response");
   try{
    JSONObject profile=Store.find(profiles,target.getKey());if(profile==null)continue;
    String body=profile.getString("source");
    if(profile.optString("type").equals("subscription")){
     body=SubscriptionDownload.fetch(new java.net.URL(body),profile.optString("userAgent","v2rayNG/1.10"),store.sendsSubscriptionHwid()?c.getNoBackupFilesDir():null,url->(java.net.HttpURLConnection)url.openConnection()).body;
    }
    Map<String,String> options=new HashMap<>();
    JSONArray fresh=SubscriptionFormats.parse(body,target.getKey(),(link,id)->{
     JSONObject node=Subscriptions.node(link,id);if(node==null)return null;
     android.net.Uri uri=android.net.Uri.parse(link);
     boolean insecure=false,verifyName=false;List<String> pins=new ArrayList<>();
     for(String key:new String[]{"allowInsecure","insecure","skip-cert-verify","allow_insecure","skipCertVerify"}){
      String value=uri.getQueryParameter(key);insecure|="1".equals(value)||"true".equalsIgnoreCase(value);
     }
     for(String key:new String[]{"pinSHA256","pinnedPeerCertSha256","pcs"})if(!Subscriptions.qp(uri,key,"").isEmpty())pins.add(key);
     for(String key:new String[]{"verifyPeerCertByName","vcn"})verifyName|=!Subscriptions.qp(uri,key,"").isEmpty();
     options.put(node.getString("id"),"URI insecure="+insecure+" pins="+pins+" verifyName="+verifyName);return node;
    }).nodes;
    JSONArray matched=SubscriptionIdentity.retainIds(servers,fresh);
    for(int i=0;i<matched.length();i++){
     JSONObject node=matched.getJSONObject(i);String hash=Integer.toHexString(node.getString("id").hashCode());if(!target.getValue().contains(hash))continue;
     JSONObject old=Store.find(servers,node.getString("id")),tls=probeXrayTls(old),freshTls=probeXrayTls(node);
     String protocol=old.optString("protocol");if(!Arrays.asList("vless","vmess","trojan","hysteria2","hy2").contains(protocol))protocol="other";
     audit.put(hash,options.getOrDefault(fresh.getJSONObject(i).getString("id"),"structured-config")+" protocol="+protocol+" savedPin="+(tls!=null&&!tls.optString("pinnedPeerCertSha256").isEmpty())+" freshPin="+(freshTls!=null&&!freshTls.optString("pinnedPeerCertSha256").isEmpty()));
     before.put(old);after.put(node);
    }
   }catch(Exception ignored){for(String hash:target.getValue())audit.put(hash,"fetch-or-parse-failed");}
  }
  result.putString("result","Matched saved nodes="+targets.values().stream().mapToInt(Set::size).sum()+" of "+wanted.size()+"; "+audit);
  if("yes".equals(args.getString("compare"))){
   check(before.length()==wanted.size(),"Not all targeted nodes were available for the A/B probe");
   result.putString("before",probeCertificateBatch(c,before).toString());result.putString("after",probeCertificateBatch(c,after).toString());
  }
  if("yes".equals(args.getString("paths"))){
   check(after.length()==wanted.size(),"Not all targeted nodes were available for the path probe");
   result.putString("paths",probeXrayPaths(c,after).toString());
  }
 }
 private static JSONObject probeXrayTls(JSONObject node){
  JSONObject outbound=node.optJSONObject("outbound"),xray=outbound==null?null:outbound.optJSONObject("xray"),stream=xray==null?null:xray.optJSONObject("streamSettings");
  return stream==null?null:stream.optJSONObject("tlsSettings");
 }
 private Map<String,Integer> probeCertificateBatch(android.content.Context c,JSONArray nodes)throws Exception{
  ProbeManager.INSTANCE.start(c,nodes);long deadline=SystemClock.elapsedRealtime()+45000;
  try{
   while(ProbeManager.INSTANCE.running()&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(100);
   check(!ProbeManager.INSTANCE.running()&&ProbeManager.INSTANCE.error.isEmpty(),"Batch could not complete");
   Map<String,Integer> results=new TreeMap<>();for(int i=0;i<nodes.length();i++){
    String id=nodes.getJSONObject(i).getString("id");results.put(Integer.toHexString(id.hashCode()),TunnelService.pings.getOrDefault(id,-1));
   }
   return results;
  }finally{if(ProbeManager.INSTANCE.running())ProbeManager.INSTANCE.cancel();}
 }
 private Map<String,String> probeXrayPaths(Context c,JSONArray nodes)throws Exception{
  android.net.Network network=ProbeManager.physical(c);check(network!=null,"No physical network");
  String password=UUID.randomUUID().toString(),first=nodes.getJSONObject(0).getString("id");
  Map<String,Integer> ports=new HashMap<>();List<java.net.ServerSocket> held=new ArrayList<>();
  Configuration.Result config;
  try{
   for(int i=0;i<nodes.length();i++){
    java.net.ServerSocket socket=new java.net.ServerSocket(0,0,java.net.InetAddress.getByName("127.0.0.1"));held.add(socket);ports.put(nodes.getJSONObject(i).getString("id"),socket.getLocalPort());
   }
   config=Configuration.build(Store.obj("servers",nodes,"rules",new JSONArray(),"wifi",first,"cellular",first,"auto",true,"defaultTarget","direct"),"wifi",ports,password);
  }finally{for(java.net.ServerSocket socket:held)socket.close();}
  Map<String,String> definitions=new HashMap<>(config.groups);if(config.xray!=null)definitions.put("__single",XrayBootstrap.runtime(config.xray,network));
  java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(Math.min(nodes.length(),6));
  try(XrayProcesses processes=new XrayProcesses(c,definitions,true)){
   processes.ensure("__single");Map<String,java.util.concurrent.Future<String>> pending=new TreeMap<>();
   for(int i=0;i<nodes.length();i++){
    JSONObject node=nodes.getJSONObject(i);String id=node.getString("id");
    pending.put(Integer.toHexString(id.hashCode()),pool.submit(()->{
     processes.ensure(id);int port=ports.get(id);
     return "proxy="+probeProxyTls(network,node)+" website="+probeWebPath(port,password,"www.gstatic.com","/generate_204",true)+" http="+probeWebPath(port,password,"www.gstatic.com","/generate_204",false);
    }));
   }
   Map<String,String> result=new TreeMap<>();for(var item:pending.entrySet())try{result.put(item.getKey(),item.getValue().get(26,java.util.concurrent.TimeUnit.SECONDS));}catch(Exception ignored){result.put(item.getKey(),"path-probe-failed");}return result;
  }finally{pool.shutdownNow();}
 }
 private static String probeProxyTls(android.net.Network network,JSONObject node){
  JSONObject xray=node.optJSONObject("outbound").optJSONObject("xray"),settings=xray==null?null:xray.optJSONObject("settings");JSONArray entries=settings==null?null:settings.optJSONArray("vnext");JSONObject remote=entries==null?null:entries.optJSONObject(0);
  JSONObject tls=probeXrayTls(node);if(remote==null||tls==null)return "n/a";
  String transport=xray.optJSONObject("streamSettings").optString("network");JSONArray configured=tls.optJSONArray("alpn");
  if("xhttp".equals(transport)&&configured!=null&&configured.length()==1&&"h3".equals(configured.optString(0)))return "quic-not-tested";
  String stage="tcp";DirectPinTrust trust=null;
  try(java.net.Socket socket=network.getSocketFactory().createSocket()){
   String host=remote.getString("address"),sni=tls.optString("serverName",host);int port=remote.getInt("port");
   socket.connect(new java.net.InetSocketAddress(network.getByName(host),port),2500);socket.setSoTimeout(3500);stage="tls";
   String pins=tls.optString("pinnedPeerCertSha256");SSLSocketFactory factory=(SSLSocketFactory)SSLSocketFactory.getDefault();
   if(!pins.isEmpty()){trust=new DirectPinTrust(pins);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(null,new TrustManager[]{trust},null);factory=ssl.getSocketFactory();}
   try(SSLSocket secure=(SSLSocket)factory.createSocket(socket,sni,port,true)){
    SSLParameters params=secure.getSSLParameters();if(trust==null)params.setEndpointIdentificationAlgorithm("HTTPS");
    if(configured!=null&&configured.length()>0){String[] protocols=new String[configured.length()];for(int i=0;i<protocols.length;i++)protocols[i]=configured.getString(i);params.setApplicationProtocols(protocols);}
    else if("xhttp".equals(transport))params.setApplicationProtocols(new String[]{"h2","http/1.1"});
    secure.setSSLParameters(params);secure.startHandshake();String alpn=secure.getApplicationProtocol();
    return "tls-ok/"+("h2".equals(alpn)||"http/1.1".equals(alpn)?alpn:"other-or-none")+(trust==null?"":"/leaf-pin");
   }
  }catch(java.net.SocketTimeoutException e){return stage+"-timeout";}catch(SSLException e){return trust!=null&&!trust.result.isEmpty()?"tls-"+trust.result:"tls-rejected";}catch(Exception e){return stage+"-failed";}
 }
 private static final class DirectPinTrust implements X509TrustManager{
  private final Set<String> pins;String result="";
  DirectPinTrust(String pins){this.pins=new HashSet<>(Arrays.asList(pins.split(",")));}
  public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
  public void checkClientTrusted(X509Certificate[] chain,String auth)throws CertificateException{throw new CertificateException();}
  public void checkServerTrusted(X509Certificate[] chain,String auth)throws CertificateException{
   try{
    java.security.MessageDigest sha=java.security.MessageDigest.getInstance("SHA-256");
    for(int i=0;i<chain.length;i++){
     StringBuilder hex=new StringBuilder();for(byte b:sha.digest(chain[i].getEncoded())){hex.append(Character.forDigit((b&255)>>>4,16)).append(Character.forDigit(b&15,16));}
     if(!pins.contains(hex.toString()))continue;
     if(i==0){result="pin-matched-handshake-rejected";return;}
     if(chain[i].getBasicConstraints()>=0){result="ca-pin-not-tested";break;}
    }
   }catch(java.security.GeneralSecurityException e){throw new CertificateException();}
   if(result.isEmpty())result="pin-mismatch";throw new CertificateException();
  }
 }
 private static String probeWebPath(int proxyPort,String password,String host,String path,boolean tls){
  String stage="socks";
  try(java.net.Socket socket=new java.net.Socket()){
   socket.connect(new java.net.InetSocketAddress("127.0.0.1",proxyPort),1500);socket.setSoTimeout(3500);
   java.io.DataInputStream in=new java.io.DataInputStream(socket.getInputStream());java.io.DataOutputStream out=new java.io.DataOutputStream(socket.getOutputStream());
   out.write(new byte[]{5,1,2});if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=2)return "socks-auth-method";
   out.write(new byte[]{1,3,'v','p','n',(byte)password.length()});out.writeBytes(password);if(in.readUnsignedByte()!=1||in.readUnsignedByte()!=0)return "socks-auth-rejected";
   out.write(new byte[]{5,1,0,3,(byte)host.length()});out.writeBytes(host);out.writeShort(tls?443:80);
   if(in.readUnsignedByte()!=5)return "socks-invalid-reply";int reply=in.readUnsignedByte();if(reply!=0)return "socks-reply-"+reply;
   in.readUnsignedByte();int atyp=in.readUnsignedByte();int size=atyp==1?4:atyp==4?16:atyp==3?in.readUnsignedByte():0;if(size==0)return "socks-invalid-address";in.readFully(new byte[size+2]);
   if(!tls){stage="http";return probeHttpStatus(socket,host,path);}
   stage="tls";
   javax.net.ssl.SSLSocketFactory factory=(javax.net.ssl.SSLSocketFactory)javax.net.ssl.SSLSocketFactory.getDefault();
   try(javax.net.ssl.SSLSocket secure=(javax.net.ssl.SSLSocket)factory.createSocket(socket,host,443,true)){
    javax.net.ssl.SSLParameters params=secure.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");secure.setSSLParameters(params);secure.startHandshake();
    stage="http";return probeHttpStatus(secure,host,path);
   }
  }catch(java.net.SocketTimeoutException e){return stage+"-timeout";}catch(javax.net.ssl.SSLException e){return stage+"-failed";}catch(java.io.EOFException e){return stage+"-eof";}catch(Exception e){return stage+"-failed";}
 }
 private static String probeHttpStatus(java.net.Socket socket,String host,String path)throws java.io.IOException{
  socket.getOutputStream().write(("GET "+path+" HTTP/1.1\r\nHost: "+host+"\r\nConnection: close\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
  StringBuilder line=new StringBuilder();for(int i=0;i<96;i++){int b=socket.getInputStream().read();if(b==-1)throw new java.io.EOFException();if(b=='\r'||b=='\n')break;line.append((char)b);}
  java.util.regex.Matcher status=java.util.regex.Pattern.compile("^HTTP/1\\.[01] ([0-9]{3})(?: |$)").matcher(line);return status.find()?status.group(1):"http-invalid-response";
 }
 public void onStart(){Bundle r=new Bundle();try{android.content.Context c=getTargetContext();Store s=Store.get(c);JSONObject data=s.snapshot();String mode=args==null?"ui":args.getString("mode","ui");
  if(mode.equals("probe-cert-audit")){probeCertificateAudit(c,s,data,r);}
  else if(mode.equals("theme-020")){themeQuality(c,s,r);}
  else if(mode.equals("full-auto-live")){
   JSONObject original=s.data;
   try{
    s.data=new JSONObject(original.toString()).put(FullAutoPolicy.KEY,true).put("failOpen",true);
    JSONArray profiles=s.data.getJSONArray("profiles");for(int i=0;i<profiles.length();i++)profiles.getJSONObject(i).put("auto",false);
    TunnelService.start(c);
    waitForState(()->TunnelService.status.equals("error")||TunnelService.status.equals("connected"),180000,"survey did not finish");
    check(!TunnelService.status.equals("error"),"engine: "+TunnelService.error);
    String selected=TunnelService.server;check(!selected.isEmpty(),"no selection");r.putString("live",selected.equals("direct")?"direct fallback":"verified foreign winner; ping="+TunnelService.lastPing);
    TunnelService service=TunnelService.instance;
    if(!selected.equals("direct")){service.rescan();waitForState(()->!service.surveyProgress().isEmpty(),5000,"manual refresh not started");check(selected.equals(TunnelService.server),"manual refresh interrupted current selection");}
    s.data.put(FullAutoPolicy.KEY,false);service.applyFullMode();waitForState(()->!service.canRescan()&&service.surveyProgress().isEmpty()&&TunnelService.server.equals(s.selected(TunnelService.network)),30000,"manual choice not restored");
    for(int i=0;i<s.data.getJSONArray("servers").length();i++)s.data.getJSONArray("servers").getJSONObject(i).put("name","RU");
    s.data.put(FullAutoPolicy.KEY,true);service.applyFullMode();waitForState(()->service.directRecovery()!=null,35000,"no direct fallback");check(service.directRecovery().remainingSeconds(SystemClock.elapsedRealtime())>800,"legacy short retry in full auto");
    s.data.put("failOpen",false);TunnelService.reload();waitForState(()->service.directRecovery()==null&&TunnelService.status.equals("retrying")&&!TunnelService.server.equals("direct"),35000,"direct fallback not suppressed");
    r.putString("result","PASS start, mode toggle, manual settings preserved, empty survey direct fallback and prohibited direct fallback");
   }finally{TunnelService.stop(c);s.data=original;}
  }
  else if(mode.equals("install-dialog")){verifyInstallDialog(c,r);}
  else if(mode.equals("adaptive-dialogs")){verifyAdaptiveDialogs(c,s,r);}
  else if(mode.equals("server-picker")){verifyServerPicker(c,s,r);}
  else if(mode.equals("client-xray-019")){
   JSONObject original=s.data;byte[] encrypted=java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath());
   try{TunnelService.stop(c);long stopped=System.currentTimeMillis()+5000;while(TunnelService.instance!=null&&System.currentTimeMillis()<stopped)Thread.sleep(50);
    JSONObject chosen=null;for(int i=0;i<data.getJSONArray("servers").length();i++){JSONObject n=data.getJSONArray("servers").getJSONObject(i);if(n.getJSONObject("outbound").optString("type").equals("xray-group")){chosen=n;break;}}check(chosen!=null,"Xray group subscription required");
    s.data=new JSONObject(original.toString()).put("wifi",chosen.getString("id")).put("cellular",chosen.getString("id")).put("auto",true);JSONArray profiles=s.data.getJSONArray("profiles");for(int i=0;i<profiles.length();i++)profiles.getJSONObject(i).put("auto",false);
    TunnelService.start(c);long ready=System.currentTimeMillis()+25000;while(!TunnelService.status.equals("connected")&&System.currentTimeMillis()<ready){check(!TunnelService.status.equals("error"),"Xray VPN startup failed: "+TunnelService.error);Thread.sleep(100);}check(TunnelService.status.equals("connected"),"Xray group VPN not connected");stage("xray-client-ready");Thread.sleep(55000);check(TunnelService.status.equals("connected"),"Xray tunnel became unavailable");r.putString("result","PASS selected Xray group stays connected during real external-browser verification; encrypted configuration unchanged");
   }finally{TunnelService.stop(c);long stopped=System.currentTimeMillis()+5000;while(TunnelService.instance!=null&&System.currentTimeMillis()<stopped)Thread.sleep(50);s.data=original;check(java.util.Arrays.equals(encrypted,java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath())),"Client test modified encrypted settings");}
  }
  else if(mode.equals("update-download-019")){
   AppUpdates.cancelDownload(c);TunnelService.start(c);long connection=System.currentTimeMillis()+25000;while(!TunnelService.status.equals("connected")&&System.currentTimeMillis()<connection){check(!TunnelService.status.equals("error"),"VPN failed before update check");Thread.sleep(100);}check(TunnelService.status.equals("connected"),"VPN not ready for update check");boolean vpn=true;Object service=TunnelService.instance;
   java.net.HttpURLConnection request=(java.net.HttpURLConnection)ProbeManager.physical(c).openConnection(new java.net.URL("https://api.github.com/repos/"+AppUpdates.repository(c)+"/releases/latest"));request.setConnectTimeout(12000);request.setReadTimeout(12000);
   JSONObject release;try{check(request.getResponseCode()==200,"Live release API failed");release=new JSONObject(new String(Compat.readAll(request.getInputStream()),java.nio.charset.StandardCharsets.UTF_8));}finally{request.disconnect();}
   UpdateRelease asset=UpdateRelease.select(Store.arr(release),AppUpdates.repository(c),false,0,android.os.Build.SUPPORTED_ABIS);check(asset!=null,"No compatible published APK");
   long started=System.currentTimeMillis();AppUpdates.download(c,asset);while(AppUpdates.downloadState(c).status==AppUpdates.RUNNING&&System.currentTimeMillis()-started<905000)Thread.sleep(150);
   check(AppUpdates.downloadState(c).status==AppUpdates.SUCCESSFUL,"Published APK download failed: "+AppUpdates.failure);check(AppUpdates.target(c,asset).length()==asset.size,"Downloaded size mismatch");check((TunnelService.instance!=null)==vpn&&TunnelService.instance==service,"Update interrupted working VPN");long elapsed=System.currentTimeMillis()-started;
   AppUpdates.cancelDownload(c);AppUpdates.download(c,asset);Thread.sleep(150);long canceled=System.currentTimeMillis();AppUpdates.cancelDownload(c);check(System.currentTimeMillis()-canceled<1000,"Cancel blocked UI");Thread.sleep(500);check(AppUpdates.downloadState(c).status==0&&!AppUpdates.target(c,asset).exists(),"Cancelled download retained ready state");
   r.putString("result","PASS live GitHub APK downloaded and SHA-256 checked in "+elapsed+" ms; cancellation returns promptly; working VPN unchanged");
  }
  else if(mode.equals("network-summary-019")){
   JSONObject report=new JSONObject();for(String key:new String[]{"defaultTarget","dnsMode","remoteDns","dnsDirect","stack","ipv6","wifi","cellular"})report.put(key,data.opt(key));JSONArray choices=new JSONArray();for(int i=0;i<data.getJSONArray("servers").length();i++){JSONObject n=data.getJSONArray("servers").getJSONObject(i);choices.put(Store.obj("id",n.optString("id"),"name",n.optString("name"),"type",n.getJSONObject("outbound").optString("type")));}report.put("servers",choices);report.put("events",EventLog.read(c));r.putString("result","PASS "+report);
  }
  else if(mode.equals("safety-018")){
   check(TunnelService.instance==null,"Stop VPN before isolated checks");
   byte[] original=java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath());String saved=s.data.toString();
   android.net.Network physical=ProbeManager.physical(c);check(physical!=null,"Test phone has no physical internet network");
   android.net.LinkProperties links=c.getSystemService(android.net.ConnectivityManager.class).getLinkProperties(physical);check(links!=null&&!links.getDnsServers().isEmpty(),"Physical DNS missing");
   String dns=links.getDnsServers().get(0).getHostAddress();
   JSONObject node=Store.obj("id","fixture-direct","name","Fixture direct","profile","fixture","protocol","direct","outbound",Store.obj("type","direct"));
   JSONObject fixture=Store.obj("servers",Store.arr(node),"rules",new JSONArray(),"wifi","fixture-direct","cellular","fixture-direct","auto",true,"defaultTarget","direct","dnsMode","manual","remoteDns",dns,"dnsBackup","","dnsDirect","","dnsBootstrap","");
   String dnsResult=DnsChecker.check(c,fixture);stage("physical-android-dns-passed");
   JSONObject baseline=new JSONObject(io.nekohasekai.libbox.Libbox.mobileRuntimeStats());
   JSONArray dead=new JSONArray();for(int i=0;i<16;i++)dead.put(Store.obj("id","dead-"+i,"name","Fixture "+i,"profile","fixture","protocol","socks","outbound",Store.obj("type","socks","server","127.0.0.1","server_port",1,"version","5")));
   for(int round=0;round<4;round++){ProbeManager.INSTANCE.start(c,dead);long until=System.currentTimeMillis()+12000;while(ProbeManager.INSTANCE.running()&&System.currentTimeMillis()<until)Thread.sleep(50);check(!ProbeManager.INSTANCE.running(),"Offline batch did not terminate");check(ProbeManager.INSTANCE.error.isEmpty(),"Probe engine failed to start");for(int i=0;i<dead.length();i++)check(TunnelService.pings.getOrDefault("dead-"+i,0)<0,"Dead proxy incorrectly accepted");}
   stage("64-offline-probes-passed");
   java.net.ServerSocket blackhole=new java.net.ServerSocket(0,0,java.net.InetAddress.getByName("127.0.0.1"));java.util.List<java.net.Socket> sockets=java.util.Collections.synchronizedList(new java.util.ArrayList<>());
   Thread acceptor=new Thread(()->{try{while(!blackhole.isClosed())sockets.add(blackhole.accept());}catch(Exception ignored){}});acceptor.start();
   try{JSONObject slow=Store.obj("id","stalled-probe","name","Stalled fixture","profile","fixture","protocol","socks","outbound",Store.obj("type","socks","server","127.0.0.1","server_port",blackhole.getLocalPort(),"version","5"));ProbeManager.INSTANCE.start(c,Store.arr(slow));long entered=System.currentTimeMillis()+4000;while(sockets.isEmpty()&&System.currentTimeMillis()<entered)Thread.sleep(20);check(!sockets.isEmpty(),"Stalled proxy was not contacted");long stopped=System.currentTimeMillis();ProbeManager.INSTANCE.cancel();while(ProbeManager.INSTANCE.running()&&System.currentTimeMillis()-stopped<2500)Thread.sleep(20);check(!ProbeManager.INSTANCE.running(),"Cancel did not interrupt stalled native request");stage("stalled-probe-cancel-passed");}
   finally{ProbeManager.INSTANCE.cancel();blackhole.close();for(java.net.Socket socket:sockets)socket.close();acceptor.join(1000);}
   Thread.sleep(500);JSONObject after=new JSONObject(io.nekohasekai.libbox.Libbox.mobileRuntimeStats());check(after.getInt("goroutines")<=baseline.getInt("goroutines")+20,"Native task count grew after cancelled checks");
   check(s.data.toString().equals(saved)&&java.util.Arrays.equals(original,java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath())),"Checks changed phone configuration");
   java.io.File[] leftovers=c.getCacheDir().listFiles((dir,name)->name.startsWith("dns-check-")||name.startsWith("probe-"));check(leftovers==null||leftovers.length==0,"Temporary native cache retained");
   r.putString("result","PASS physical Android DNS; 64 offline server checks; stalled proxy cancellation; no TUN or saved-data changes; "+dnsResult+"; baseline="+baseline+"; final="+after);
  }
  else if(mode.equals("tun-close-isolation")){
   check(TunnelService.instance==null,"Stop VPN before the TUN test");check(android.net.VpnService.prepare(c)==null,"VPN permission required");
   long bare=-1,retained=-1;
   try{
    for(boolean hold:new boolean[]{false,true}){
     c.startForegroundService(new Intent(c,TunnelService.class).setAction("test-bare-tun"));
     waitForState(()->TunnelService.status.equals("connected")||TunnelService.status.equals("error"),6000,"Test VPN did not start");
     check(TunnelService.status.equals("connected"),"Test VPN startup failed: "+TunnelService.error);
     android.net.ConnectivityManager connectivity=c.getSystemService(android.net.ConnectivityManager.class);
     waitForState(()->{
      android.net.NetworkCapabilities caps=connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
      return caps!=null&&caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN);
     },2000,"Test VPN did not become the app's active network");
     try(ParcelFileDescriptor keepOpen=hold?TunnelService.instance.keepTestTunOpen():null){
      long start=SystemClock.elapsedRealtime();TunnelService.stop(c);
      waitForState(()->TunnelService.instance==null,2500,"VPN service remained bound after stop");
      if(hold)retained=SystemClock.elapsedRealtime()-start;else bare=SystemClock.elapsedRealtime()-start;
     }
     stage(hold?"retained-tun-released":"bare-tun-released");
    }
    r.putString("result","PASS ordinary Android TUN stopped in "+bare+" ms; TUN with retained descriptor in "+retained+" ms");
   }finally{TunnelService.stop(c);}
  }
  else if(mode.equals("connection-safety-018")||mode.equals("connection-recovery")||mode.equals("connection-reserve")){
   check(TunnelService.instance==null,"Stop VPN before connection safety checks");check(android.net.VpnService.prepare(c)==null,"VPN permission required");
   JSONObject original=s.data;byte[] encrypted=java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath());
   java.net.ServerSocket blackhole=new java.net.ServerSocket(0,0,java.net.InetAddress.getByName("127.0.0.1"));java.util.List<java.net.Socket> sockets=java.util.Collections.synchronizedList(new ArrayList<>());
   Thread acceptor=new Thread(()->{try{while(!blackhole.isClosed())sockets.add(blackhole.accept());}catch(Exception ignored){}});acceptor.start();
   long longestStop=0,failedAfter=0;
   try{
    JSONObject node=Store.obj("id","fixture-stalled-vpn","name","Stalled connection fixture","profile","fixture","protocol","socks","outbound",Store.obj("type","socks","server","127.0.0.1","server_port",blackhole.getLocalPort(),"version","5"));
    s.data=Preferences.defaults().put("profiles",new JSONArray()).put("servers",Store.arr(node)).put("rules",new JSONArray()).put("wifi",node.getString("id")).put("cellular",node.getString("id")).put("auto",true).put("defaultTarget","auto").put("reconnect",false).put("failOpen",false);
    if(mode.equals("connection-recovery")){s.data.put("failOpen",true);verifyDirectRecovery(c,r);}
    else if(mode.equals("connection-reserve")){
     String backup="fixture-reserve";
     s.data.getJSONArray("servers").put(Store.obj("id",backup,"name","Reachable reserve fixture","outbound",Store.obj("type","direct")));
     s.data.put("defaultTarget","direct").put("fallbackWifi",backup).put("fallbackCellular",backup);
     // Keep the primary an actual timed-out SOCKS probe. Inject the reserve response so the test is independent of the carrier reaching public probe URLs.
     TunnelService.testHealthReply=id->backup.equals(id)?25:null;
     try{
      TunnelService.start(c);
      waitForState(()->TunnelService.status.equals("connected")||TunnelService.status.equals("error"),19500,"Startup did not select the verified reserve");
      check(!sockets.isEmpty(),"Primary probe did not hit the local black hole");
      check(TunnelService.status.equals("connected")&&TunnelService.server.equals(backup)&&TunnelService.lastPing==25,"Startup showed an error or did not select the available reserve: "+TunnelService.error);
      r.putString("result","PASS timed-out primary selected a reserve with a simulated successful probe on the first check, without an error state");
     }finally{TunnelService.testHealthReply=null;}
    }
    else{
    for(int attempt=0;attempt<3;attempt++){
     int before=sockets.size();TunnelService.start(c);long entered=System.currentTimeMillis()+7000;while(sockets.size()==before&&System.currentTimeMillis()<entered){check(!TunnelService.status.equals("error"),"Startup failed before cancellation test: "+TunnelService.error);Thread.sleep(25);}check(sockets.size()>before,"Stalled VPN did not reach proxy");
     long stopped=System.currentTimeMillis();TunnelService.stop(c);TunnelService closing=TunnelService.instance;if(closing!=null)check(closing.isStopping(),"VPN must show that it is still stopping");TunnelService.stop(c);while(TunnelService.instance!=null&&System.currentTimeMillis()-stopped<4000)Thread.sleep(25);check(TunnelService.instance==null&&TunnelService.status.equals("off"),"Stop left VPN service running");longestStop=Math.max(longestStop,System.currentTimeMillis()-stopped);
    }
    stage("three-stalled-vpn-stops-passed");
    long started=System.currentTimeMillis();TunnelService.start(c);while(!TunnelService.status.equals("error")&&System.currentTimeMillis()-started<25000){check(!TunnelService.status.equals("connected"),"Blackhole falsely reported connected");Thread.sleep(50);}failedAfter=System.currentTimeMillis()-started;check(TunnelService.status.equals("error")&&!TunnelService.error.isEmpty(),"Stalled connection never reported an error");
    stage("stalled-vpn-timeout-passed");
    r.putString("result","PASS three stalled VPN connections stop completely; maximum stop="+longestStop+" ms; unavailable connection reports error within "+failedAfter+" ms; no saved configuration changes");
    }
   }finally{TunnelService.stop(c);long stopped=System.currentTimeMillis()+5000;while(TunnelService.instance!=null&&System.currentTimeMillis()<stopped)Thread.sleep(25);s.data=original;blackhole.close();for(java.net.Socket socket:sockets)socket.close();acceptor.join(1000);check(java.util.Arrays.equals(encrypted,java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath())),"Connection safety checks modified encrypted settings");}
  }
  else if(mode.equals("dns-quality")){
   check(TunnelService.instance==null,"Stop VPN before instrumentation");
   android.app.Application app=(android.app.Application)c.getApplicationContext();
   android.app.Application.ActivityLifecycleCallbacks callbacks=new android.app.Application.ActivityLifecycleCallbacks(){public void onActivityCreated(Activity a,Bundle b){if(a instanceof MainActivity)currentActivity=(MainActivity)a;}public void onActivityStarted(Activity a){}public void onActivityResumed(Activity a){if(a instanceof MainActivity)currentActivity=(MainActivity)a;}public void onActivityPaused(Activity a){}public void onActivityStopped(Activity a){}public void onActivitySaveInstanceState(Activity a,Bundle b){}public void onActivityDestroyed(Activity a){}};
   app.registerActivityLifecycleCallbacks(callbacks);stage("launching-dns-ui");
   runOnMainSync(()->c.startActivity(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
   long launchDeadline=System.currentTimeMillis()+15000;while(currentActivity==null&&System.currentTimeMillis()<launchDeadline)Thread.sleep(100);
   app.unregisterActivityLifecycleCallbacks(callbacks);check(currentActivity!=null,"DNS activity not launched");MainActivity a=currentActivity;stage("dns-activity-ready");
   runOnMainSync(()->a.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
   long unlockDeadline=System.currentTimeMillis()+150000;
   while(((android.app.KeyguardManager)c.getSystemService(android.content.Context.KEYGUARD_SERVICE)).isKeyguardLocked()&&System.currentTimeMillis()<unlockDeadline)Thread.sleep(250);
   check(!((android.app.KeyguardManager)c.getSystemService(android.content.Context.KEYGUARD_SERVICE)).isKeyguardLocked(),"Unlock phone for UI verification");
   String before=s.data.toString();byte[] encrypted=java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath());
   runOnMainSync(()->{a.active=false;a.main.removeCallbacks(a.tick);a.tab="settings";a.settingsPage="connection";a.render();});Thread.sleep(300);stage("dns-connection-ready");capture(c,"dns-connection");stage("dns-connection-captured");
   DnsScreen screen=new DnsScreen(a);runOnMainSync(screen::show);Thread.sleep(300);Thread.sleep(200);captureWindow(c,"dns-auto",screen.dialog.getWindow());
   runOnMainSync(()->screen.put("dnsMode","manual"));Thread.sleep(300);Thread.sleep(200);captureWindow(c,"dns-manual",screen.dialog.getWindow());
   runOnMainSync(()->{screen.expanded=true;screen.draw();});Thread.sleep(300);Thread.sleep(200);captureWindow(c,"dns-advanced",screen.dialog.getWindow());
   runOnMainSync(()->screen.pick(R.string.dns_primary,"remoteDns",false));Thread.sleep(300);Thread.sleep(200);captureWindow(c,"dns-provider",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   String remembered=screen.draft.optString("remoteDns");runOnMainSync(()->{screen.put("dnsMode","auto");screen.put("dnsMode","manual");});check(screen.draft.optString("remoteDns").equals(remembered),"Manual value lost after Auto");
   runOnMainSync(()->screen.dialog.getButton(-2).performClick());check(s.data.toString().equals(before),"Cancel modified settings");
   stage("dns-ui-passed");String automatic=DnsChecker.check(c,s.snapshot());
   JSONObject fallback=s.snapshot().put("dnsMode","manual").put("remoteDns","tcp://192.0.2.1:9").put("dnsBackup",DnsSettings.GOOGLE).put("dnsDirect","").put("dnsBootstrap","");
   stage("dns-auto-passed");String backup=DnsChecker.check(c,fallback);
   check(s.data.toString().equals(before)&&java.util.Arrays.equals(encrypted,java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath())),"Checks changed saved settings");
   java.io.File[] leftovers=c.getCacheDir().listFiles((dir,name)->name.startsWith("dns-check-"));check(leftovers==null||leftovers.length==0,"DNS check cache retained");
   r.putString("result","PASS DNS settings UI, cancel, manual retention, real automatic DNS and failed-primary fallback, no TUN or saved-data changes; "+automatic+"; "+backup);
  }
  else if(mode.equals("native-016")){
   java.lang.Process process=new ProcessBuilder(c.getApplicationInfo().nativeLibraryDir+"/libxray.so","version").redirectErrorStream(true).start();check(process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS),"Xray does not start");String version=new String(Compat.readAll(process.getInputStream()),java.nio.charset.StandardCharsets.UTF_8);check(process.exitValue()==0&&version.contains("26.11.9")&&version.contains("go1.27.4"),"Xray runtime version mismatch");
   io.nekohasekai.libbox.SetupOptions setup=new io.nekohasekai.libbox.SetupOptions();setup.setBasePath(c.getFilesDir().getPath());setup.setWorkingPath(c.getFilesDir().getPath());setup.setTempPath(c.getCacheDir().getPath());setup.setFixAndroidStack(true);io.nekohasekai.libbox.Libbox.setup(setup);SubscriptionValidator.validate(c,Store.obj("servers",s.snapshot().getJSONArray("servers")));
   r.putString("result","PASS patched Xray executes on Android; libbox JNI loads; both engines validate existing subscription definitions");
  }
  else if(mode.equals("probe-016")||mode.equals("socket-protect-019")){
   if(mode.equals("socket-protect-019")){TunnelService.start(c);long ready=System.currentTimeMillis()+25000;while(!TunnelService.status.equals("connected")&&System.currentTimeMillis()<ready){check(!TunnelService.status.equals("error"),"VPN failed before socket checks");Thread.sleep(100);}check(TunnelService.status.equals("connected"),"VPN not ready");}
   byte[] encrypted=java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath());String serialized=s.data.toString();JSONArray nodes=new JSONArray();int nativeCount=0,xrayCount=0;JSONObject selected=Store.find(data.getJSONArray("servers"),s.selected("wifi"));if(selected!=null)nodes.put(selected);
   for(int i=0;i<data.getJSONArray("servers").length();i++){JSONObject node=data.getJSONArray("servers").getJSONObject(i);String type=node.getJSONObject("outbound").getString("type");boolean xray=java.util.Arrays.asList("xray-group","xray","xhttp").contains(type);if(xray?xrayCount<4:nativeCount<4){if(selected==null||!selected.getString("id").equals(node.getString("id")))nodes.put(node);if(xray)xrayCount++;else nativeCount++;}}
   check(nativeCount>0&&xrayCount>0,"Both engine examples are required");ProbeManager.INSTANCE.start(c,nodes);long deadline=System.currentTimeMillis()+35000;try{while(ProbeManager.INSTANCE.running()&&System.currentTimeMillis()<deadline)Thread.sleep(150);check(!ProbeManager.INSTANCE.running(),"Bounded native checks timed out");check(ProbeManager.INSTANCE.error.isEmpty(),"Native check startup failed: "+ProbeManager.INSTANCE.error);int nativeSuccess=0,xraySuccess=0;for(int i=0;i<nodes.length();i++){JSONObject n=nodes.getJSONObject(i);Integer ping=TunnelService.pings.get(n.getString("id"));check(ping!=null,"Missing check result");if(ping>=0){if(java.util.Arrays.asList("xray-group","xray","xhttp").contains(n.getJSONObject("outbound").getString("type")))xraySuccess++;else nativeSuccess++;}}check(nativeSuccess>0&&xraySuccess>0,"HTTPS results: sing-box "+nativeSuccess+", Xray "+xraySuccess);check(serialized.equals(s.data.toString())&&java.util.Arrays.equals(encrypted,java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath())),"Configuration changed during checks");r.putString("result","PASS real HTTPS through sing-box ("+nativeSuccess+") and Xray ("+xraySuccess+") on physical network; existing VPN and encrypted configuration untouched");}finally{ProbeManager.INSTANCE.cancel();}
  }
  else if(mode.equals("audit-vpn")){auditVpn(c,s,r);}
  else if(mode.equals("ui")){check(data.getJSONArray("servers").length()>=10,"server import");check(data.getJSONArray("rules").length()>0,"rules present");check(!new java.io.File(c.getFilesDir(),"seed.json").exists(),"seed removed");Map<String,Integer> ports=new HashMap<>();JSONArray nodes=data.getJSONArray("servers");for(int i=0;i<nodes.length();i++)ports.put(nodes.getJSONObject(i).getString("id"),22000+i);Configuration.Result cfg=Configuration.build(data,"wifi",ports,"test-only");io.nekohasekai.libbox.SetupOptions o=new io.nekohasekai.libbox.SetupOptions();o.setBasePath(c.getFilesDir().getPath());o.setWorkingPath(c.getFilesDir().getPath());o.setTempPath(c.getCacheDir().getPath());io.nekohasekai.libbox.Libbox.setup(o);io.nekohasekai.libbox.Libbox.checkConfig(cfg.singbox);
   Compat.writeString(new java.io.File(c.getFilesDir(),"test-xray.json").toPath(),cfg.xray);java.lang.Process p=new ProcessBuilder(c.getApplicationInfo().nativeLibraryDir+"/libxray.so","run","-test","-config",new java.io.File(c.getFilesDir(),"test-xray.json").getPath()).redirectErrorStream(true).start();String result=new String(Compat.readAll(p.getInputStream()));check(p.waitFor()==0,"Xray config: "+result.replaceAll("[a-f0-9-]{36}","[key]"));new java.io.File(c.getFilesDir(),"test-xray.json").delete();
   MainActivity a=(MainActivity)startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));for(String tab:new String[]{"home","servers","networks","rules","profiles","settings"}){currentActivity=a;runOnMainSync(()->{a.tab=tab;a.render();});waitForIdleSync();check(a.content.getChildCount()>0,tab);check(!hasError(a.content),"render failed: "+tab);capture(c,tab);}for(String page:new String[]{"appearance","connection","advanced","diagnostics"}){runOnMainSync(()->{a.tab="settings";a.settingsPage=page;a.render();});waitForIdleSync();check(!hasError(a.content),page);capture(c,page);}
   JSONObject original=s.snapshot();try{runOnMainSync(()->{a.tab="settings";a.settingsPage="appearance";a.render();});waitForIdleSync();boolean speedBefore=s.data.optBoolean("showPing");runOnMainSync(()->findSwitch(a.content,"Пинг").performClick());check(s.data.optBoolean("showPing")!=speedBefore,"ping visibility switch did not save");runOnMainSync(()->{a.tab="home";a.render();});check(((android.view.View)a.pingText.getParent()).getVisibility()==(speedBefore?android.view.View.GONE:android.view.View.VISIBLE),"ping visibility did not change");s.change("showPing",speedBefore);for(String theme:new String[]{"light","dark"}){s.change("theme",theme);s.change("textScale",120);runOnMainSync(()->{a.tab="settings";a.settingsPage="appearance";a.render();});waitForIdleSync();check(!hasError(a.content),theme);check(((android.widget.TextView)((android.view.ViewGroup)a.root.getChildAt(0)).getChildAt(1)).getLineCount()==1,"header wraps at large text");capture(c,theme+"-large");}}finally{s.data=original;s.save();}
   runOnMainSync(()->{a.tab="home";a.render();});r.putString("result","PASS encrypted store, migration, sing-box/XHTTP configs, 6 screens, 4 settings pages, light/dark large text");
  }
  else throw new Exception("Unknown test mode");finish(Activity.RESULT_OK,r);
 }catch(Throwable e){r.putString("error",e.getClass().getSimpleName()+": "+e.getMessage());finish(Activity.RESULT_CANCELED,r);}}
 void themeQuality(android.content.Context c,Store store,Bundle result)throws Exception{
  check(!((android.app.KeyguardManager)c.getSystemService(android.content.Context.KEYGUARD_SERVICE)).isKeyguardLocked(),"Unlock test device");
  JSONObject original=store.data;byte[] encrypted=java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath());
  MainActivity a=(MainActivity)startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));currentActivity=a;
  try{store.data=new JSONObject(original.toString());runOnMainSync(()->{a.active=false;a.main.removeCallbacks(a.tick);});
   for(String theme:new String[]{"light","dark"}){
    store.data.put("theme",theme).put("textScale",100);
    for(String tab:new String[]{"home","servers","networks","rules","profiles","settings"}){
     runOnMainSync(()->{a.tab=tab;a.settingsPage="main";a.render();});waitForIdleSync();check(!hasError(a.content),theme+" "+tab);capture(c,"theme-"+theme+"-"+tab);
    }
    check(textCount(a.content,L10n.s(R.string.settings_group_interface))==1&&textCount(a.content,"VPN")==1&&textCount(a.content,L10n.s(R.string.settings_group_protection))==1&&textCount(a.content,L10n.s(R.string.settings_group_app))==1,"Settings groups missing");check(textCount(a.content,L10n.s(R.string.msg_667d8b44a6))==0,"Duplicate Rules row retained");
    for(int fg:new int[]{MainActivity.TEXT,MainActivity.MUTED,MainActivity.ACCENT,MainActivity.RED})check(contrast(fg,MainActivity.CARD)>=4.5,"Unreadable text contrast on card");check(contrast(MainActivity.TEXT,MainActivity.FIELD)>=4.5,"Unreadable input contrast");
    runOnMainSync(()->{a.tab="settings";a.settingsPage="appearance";a.render();clickText(a.content,L10n.s(R.string.msg_553c45f1b8));});waitForIdleSync();captureWindow(c,"theme-"+theme+"-choice",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
    runOnMainSync(()->new SubscriptionImport(a).enter(""));waitForIdleSync();captureWindow(c,"theme-"+theme+"-input",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   }
   store.data.put("theme","light");
   for(String page:new String[]{"appearance","connection","advanced","notifications","adblock","updates","diagnostics"}){runOnMainSync(()->{a.tab="settings";a.settingsPage=page;a.render();});waitForIdleSync();check(!hasError(a.content),page);capture(c,"theme-light-"+page);}
   runOnMainSync(()->a.serverMenu(store.data.optJSONArray("servers").optJSONObject(0)));waitForIdleSync();captureWindow(c,"theme-light-server-action",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   runOnMainSync(()->a.pickServer("Wi-Fi",store.data.optString("wifi"),id->{},null));waitForIdleSync();captureWindow(c,"theme-light-servers-picker",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   runOnMainSync(()->new RoutePicker(a,L10n.s(R.string.msg_50e1cb1272),"auto",id->{}).show());waitForIdleSync();captureWindow(c,"theme-light-route",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   JSONObject preview=Store.obj("id","preview-only","name","VPN","source","https://example.com/subscription","auto",true);runOnMainSync(()->new ProfileEditor(a,preview).show());waitForIdleSync();captureWindow(c,"theme-light-profile-editor",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   AppPicker[] picker={null};runOnMainSync(()->{picker[0]=new AppPicker(a,a.edit("","com.android.chrome"));picker[0].show();});long appsDeadline=System.currentTimeMillis()+15000;int[] appCount={0};while(appCount[0]==0&&System.currentTimeMillis()<appsDeadline){Thread.sleep(250);runOnMainSync(()->appCount[0]=picker[0].shown.size());}check(appCount[0]>0,"App picker did not load installed apps");waitForIdleSync();captureWindow(c,"theme-light-app-picker",a.lastDialog.getWindow());runOnMainSync(()->picker[0].search.setText("com.android.chrome"));waitForIdleSync();check(picker[0].shown.size()==1&&picker[0].shown.get(0).pkg.equals("com.android.chrome"),"App search returned wrong result");captureWindow(c,"theme-light-app-search",a.lastDialog.getWindow());runOnMainSync(()->a.lastDialog.dismiss());
   DnsScreen dns=new DnsScreen(a);runOnMainSync(dns::show);waitForIdleSync();captureWindow(c,"theme-light-dns",dns.dialog.getWindow());runOnMainSync(()->dns.put("dnsMode","manual"));runOnMainSync(()->dns.pick(R.string.dns_primary,"remoteDns",false));waitForIdleSync();captureWindow(c,"theme-light-dns-providers",a.lastDialog.getWindow());runOnMainSync(()->{a.lastDialog.dismiss();dns.dialog.dismiss();});
   runOnMainSync(()->{a.tab="rules";a.render();if(a.rulesScreen!=null){a.rulesScreen.expanded.add("youtube:1");a.render();}});waitForIdleSync();capture(c,"theme-light-expanded-rules");

   for(String theme:new String[]{"light","dark"}){store.data.put("theme",theme).put("textScale",120);runOnMainSync(()->{a.tab="settings";a.settingsPage="main";a.render();});waitForIdleSync();check(!hasError(a.content),"Large settings");capture(c,"theme-"+theme+"-large-settings");}
   for(String accent:new String[]{"blue","mint","gold"}){store.data.put("theme","light").put("accent",accent);runOnMainSync(a::render);check(contrast(MainActivity.ACCENT,0xffffffff)>=4.5,"Primary button white text contrast: "+accent);}
   check(java.util.Arrays.equals(encrypted,java.nio.file.Files.readAllBytes(new java.io.File(c.getFilesDir(),"store.enc").toPath())),"UI review changed encrypted settings");result.putString("result","PASS 6 tabs in both themes, grouped settings without duplicate Rules, 7 settings pages, native choices/inputs and 5 pickers, large text, 3 accent contrast checks; saved settings unchanged");
  }finally{store.data=original;runOnMainSync(()->{if(a.lastDialog!=null)a.lastDialog.dismiss();a.tab="settings";a.settingsPage="main";a.render();});}
 }
 int textCount(android.view.View v,String text){int count=v instanceof android.widget.TextView&&text.contentEquals(((android.widget.TextView)v).getText())?1:0;if(v instanceof android.view.ViewGroup){android.view.ViewGroup g=(android.view.ViewGroup)v;for(int i=0;i<g.getChildCount();i++)count+=textCount(g.getChildAt(i),text);}return count;}
 void clickText(android.view.View v,String text){android.view.View target=findText(v,text);if(target==null)throw new IllegalStateException("Missing UI action");while(target!=null&&!target.isClickable())target=target.getParent() instanceof android.view.View?(android.view.View)target.getParent():null;if(target==null||!target.performClick())throw new IllegalStateException("UI action not clickable");}
 android.view.View findText(android.view.View v,String text){if(v instanceof android.widget.TextView&&text.contentEquals(((android.widget.TextView)v).getText()))return v;if(v instanceof android.view.ViewGroup){android.view.ViewGroup g=(android.view.ViewGroup)v;for(int i=0;i<g.getChildCount();i++){android.view.View found=findText(g.getChildAt(i),text);if(found!=null)return found;}}return null;}
 double contrast(int first,int second){double a=luminance(first),b=luminance(second);return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);}
 double luminance(int color){double sum=0;int[] channels={android.graphics.Color.red(color),android.graphics.Color.green(color),android.graphics.Color.blue(color)};double[] weights={.2126,.7152,.0722};for(int i=0;i<3;i++){double c=channels[i]/255d;sum+=weights[i]*(c<=.04045?c/12.92:Math.pow((c+.055)/1.055,2.4));}return sum;}
 @Override public void runOnMainSync(Runnable action){Throwable[] problem={null};super.runOnMainSync(()->{try{action.run();}catch(Throwable e){problem[0]=e;}});if(problem[0]!=null)throw new RuntimeException(problem[0]);}
 void auditVpn(android.content.Context c,Store s,Bundle result)throws Exception{
  JSONObject before=s.snapshot();check(android.net.VpnService.prepare(c)==null,"VPN permission required");TunnelService.start(c);long until=System.currentTimeMillis()+45000;while(!TunnelService.status.equals("connected")&&System.currentTimeMillis()<until){check(!TunnelService.status.equals("error"),"VPN error: "+TunnelService.error);Thread.sleep(250);}check(TunnelService.status.equals("connected"),"VPN connection timed out");TunnelService service=TunnelService.instance;String id=TunnelService.server;
  java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(20);java.util.concurrent.atomic.AtomicInteger callbacks=new java.util.concurrent.atomic.AtomicInteger();java.util.List<Integer> results=java.util.Collections.synchronizedList(new ArrayList<>());
  java.lang.reflect.Field pendingField=TunnelService.class.getDeclaredField("pendingPings");pendingField.setAccessible(true);Map<String,List<TunnelService.TestResult>> pending=(Map<String,List<TunnelService.TestResult>>)pendingField.get(service);
  synchronized(pending){for(int i=0;i<20;i++)service.delay(id,(value,error)->{callbacks.incrementAndGet();if(error==null)results.add(value.optInt("ping",-1));done.countDown();});check(pending.entrySet().stream().filter(e->e.getKey().endsWith(":"+id)).count()==1,"Duplicate pending ping jobs");check(pending.entrySet().stream().filter(e->e.getKey().endsWith(":"+id)).findFirst().get().getValue().size()>=20,"Ping callers not coalesced");}
  check(done.await(35,java.util.concurrent.TimeUnit.SECONDS),"Ping callbacks stalled");check(callbacks.get()==20&&results.size()==20,"Ping callbacks incomplete");check(new HashSet<>(results).size()==1,"Coalesced ping results differ");check(results.get(0)>=0,"Selected server ping failed");
  String probe=probeResult();check(probe.startsWith("HTTPS OK"),probe);stage("vpn-https-and-ping-pass");
  java.util.concurrent.CountDownLatch canceled=new java.util.concurrent.CountDownLatch(20);java.util.concurrent.atomic.AtomicInteger cancellations=new java.util.concurrent.atomic.AtomicInteger();synchronized(pending){for(int i=0;i<20;i++)service.delay(id,(v,e)->{cancellations.incrementAndGet();canceled.countDown();});service.cancelDelays();}check(canceled.await(2,java.util.concurrent.TimeUnit.SECONDS),"Cancel left waiting callbacks");Thread.sleep(1500);check(cancellations.get()==20,"Callbacks fired twice after cancel");
  for(String key:new String[]{"rules","wifi","cellular","defaultTarget","adBlock"})check(String.valueOf(before.opt(key)).equals(String.valueOf(s.data.opt(key))),"VPN test modified "+key);
  JSONArray previousProfiles=before.getJSONArray("profiles"),currentProfiles=s.snapshot().getJSONArray("profiles");check(previousProfiles.length()==currentProfiles.length(),"Profile count changed");for(int i=0;i<previousProfiles.length();i++){JSONObject original=previousProfiles.getJSONObject(i),current=Store.find(currentProfiles,original.getString("id"));check(current!=null,"Profile removed");for(String key:new String[]{"id","name","source","auto","type"})check(String.valueOf(original.opt(key)).equals(String.valueOf(current.opt(key))),"Profile preference changed: "+key);}
  String language=L10n.selection(c);java.lang.reflect.Field coreField=TunnelService.class.getDeclaredField("box");coreField.setAccessible(true);Object core=coreField.get(service);try{runOnMainSync(()->L10n.select(c,"en"));Thread.sleep(1000);check(service==TunnelService.instance&&core==coreField.get(service)&&TunnelService.status.equals("connected"),"Language change restarted VPN");}finally{runOnMainSync(()->L10n.select(c,language));}
  result.putString("result","PASS real VPN/HTTPS; ping="+results.get(0)+" ms; 20 overlapping ping callers share one job; cancel releases all callers exactly once; profile preferences/rules unchanged (automatic subscription metadata refresh allowed); language change keeps VPN connected");
 }
 boolean hasError(android.view.View v){if(v instanceof android.widget.TextView&&((android.widget.TextView)v).getText().toString().contains(L10n.s(R.string.msg_7d8d1526a4)))return true;if(v instanceof android.view.ViewGroup){android.view.ViewGroup g=(android.view.ViewGroup)v;for(int i=0;i<g.getChildCount();i++)if(hasError(g.getChildAt(i)))return true;}return false;}
 void capture(android.content.Context c,String name)throws Exception{Thread.sleep(250);final android.graphics.Bitmap[] image={null};runOnMainSync(()->{android.view.View view=currentActivity.getWindow().getDecorView();if(view.getWidth()>0&&view.getHeight()>0){image[0]=android.graphics.Bitmap.createBitmap(view.getWidth(),view.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);view.draw(new android.graphics.Canvas(image[0]));}});android.graphics.Bitmap b=image[0];if(b!=null){java.io.File dir=new java.io.File(c.getFilesDir(),"test-screens");dir.mkdirs();try(java.io.FileOutputStream o=new java.io.FileOutputStream(new java.io.File(dir,name+".png"))){b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,o);}b.recycle();}}
 void captureWindow(android.content.Context c,String name,android.view.Window window)throws Exception{final android.graphics.Bitmap[] bitmap={null};runOnMainSync(()->{android.view.View v=window.getDecorView();bitmap[0]=android.graphics.Bitmap.createBitmap(v.getWidth(),v.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);v.draw(new android.graphics.Canvas(bitmap[0]));});java.io.File dir=new java.io.File(c.getFilesDir(),"test-screens");dir.mkdirs();try(java.io.FileOutputStream out=new java.io.FileOutputStream(new java.io.File(dir,name+".png"))){bitmap[0].compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}bitmap[0].recycle();}
 void verifyServerPicker(Context c,Store store,Bundle result)throws Exception{
  MainActivity a=(MainActivity)startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  JSONObject original=store.data,fixture=new JSONObject(original.toString());String[] ids={"picker-A","picker-B","picker-C"};String[] picked={null};
  JSONArray nodes=new JSONArray();for(int i=0;i<ids.length;i++)nodes.put(Store.obj("id",ids[i],"name",ids[i],"profile",i==2?"second":"first","outbound",Store.obj("type","socks","server","127.0.0.1","server_port",1)));
  fixture.put("profiles",Store.arr(Store.obj("id","first","name","First"),Store.obj("id","second","name","Second"))).put("servers",nodes).put(ServerOrder.KEY,ServerOrder.NAME);
  try{
   JSONArray[] batch={null};runOnMainSync(()->{store.data=fixture;new ServerPicker(a,"Wi-Fi",ids[2],id->picked[0]=id,null,false).show(list->batch[0]=list);});waitForIdleSync();ServerPicker p=a.serverPicker;
   runOnMainSync(()->p.filter.setSelection(1));waitForIdleSync();check(p.delays.size()==2&&!p.delays.containsKey(ids[2]),"Wrong filtered rows");
   runOnMainSync(()->p.check.performClick());check(batch[0]!=null&&batch[0].length()==2&&Store.find(batch[0],ids[0])!=null&&Store.find(batch[0],ids[1])!=null,"Mass ping ignored picker filter");
   runOnMainSync(()->{a.pings.put(ids[0],120);a.pings.put(ids[1],35);a.updatePings();});
   check(findText(p.list.getChildAt(0),ids[1])!=null&&picked[0]==null,"Live ping order or selection changed");
   runOnMainSync(()->{a.pings.put(ids[1],-1);a.updatePings();});check(findText(p.list.getChildAt(1),ids[1])!=null,"No response not last");
   runOnMainSync(()->clickText(p.list.getChildAt(0),ids[0]));waitForIdleSync();check(p.dialog.isShowing()&&picked[0]==null&&findText(p.list,"✓  "+ids[0])!=null,"Selection closed picker or marked wrong ID");
   runOnMainSync(()->p.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());waitForIdleSync();check(ids[0].equals(picked[0])&&a.serverPicker==null,"Wrong ID saved after reorder");
   runOnMainSync(()->new ServerPicker(a,L10n.s(R.string.msg_fbf3611c53),ids[2],id->picked[0]=id,null,true).show());waitForIdleSync();ServerPicker reserve=a.serverPicker;
   if(args.getBoolean("capture",false)||"yes".equals(args.getString("preview")))captureWindow(c,"reserve-preview",reserve.dialog.getWindow());
   android.view.View marked=findText(reserve.list,"✓  "+ids[2]);check(marked!=null,"Existing reserve not marked");
   runOnMainSync(()->reserve.filter.setSelection(1));waitForIdleSync();android.view.View root=reserve.dialog.getWindow().getDecorView();
   check(findText(reserve.selection,ids[2])!=null&&findText(reserve.selection,"Second")!=null&&!reserve.delays.containsKey(ids[2]),"Current reserve lost when filtered out");
   check(reserve.disable.getParent()==reserve.check.getParent()&&reserve.disable.getTop()==reserve.check.getTop()&&reserve.disable.getBottom()==reserve.check.getBottom()&&reserve.disable.getWidth()>0&&reserve.check.getWidth()>0,"Action buttons not in one aligned row");
   runOnMainSync(()->clickText(root,L10n.s(R.string.msg_2d8f7570e1)));waitForIdleSync();check(reserve.dialog.isShowing()&&reserve.disable.isSelected()&&"first".equals(reserve.scope)&&ids[0].equals(picked[0]),"Disabling closed dialog or changed filter");
   runOnMainSync(()->clickText(reserve.list,ids[1]));waitForIdleSync();check(reserve.dialog.isShowing()&&!reserve.disable.isSelected()&&findText(reserve.list,"✓  "+ids[1])!=null,"Cannot reselect after disabling");
   runOnMainSync(()->{reserve.disable.performClick();reserve.dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();});waitForIdleSync();check("".equals(picked[0]),"Cannot save disabled fallback");
   result.putString("result","PASS scoped mass ping, live order, stable row action, reserve selection across filters, disable");
  }finally{runOnMainSync(()->{if(a.serverPicker!=null)a.serverPicker.dialog.dismiss();store.data=original;for(String id:ids)a.pings.remove(id);a.finish();});}
 }
 void checkSheetEdge(MainActivity a,AlertDialog d,android.view.View... buttons)throws Exception{
  android.view.View window=d.getWindow().getDecorView();int edge=a.dp(SheetSpacing.EDGE);int[] origin=new int[2];window.getLocationInWindow(origin);int left=window.getWidth(),right=0,bottom=0;
  for(android.view.View b:buttons){int[] pos=new int[2];b.getLocationInWindow(pos);left=Math.min(left,pos[0]-origin[0]);right=Math.max(right,pos[0]-origin[0]+b.getWidth());bottom=Math.max(bottom,pos[1]-origin[1]+b.getHeight());}
  int end=window.getWidth()-right,below=window.getHeight()-bottom;
  check(left==edge&&end==edge&&below==edge&&window.getPaddingTop()==edge,"Expected sheet edge "+edge+"px, got "+left+"/"+end+"/"+below);
 }
 void checkPair(AlertDialog d,int first,int second)throws Exception{
  android.view.View root=d.getWindow().getDecorView();android.widget.Button left=(android.widget.Button)findText(root,L10n.s(first)),right=(android.widget.Button)findText(root,L10n.s(second));
  for(android.widget.Button b:new android.widget.Button[]{left,right}){check(b!=null&&b.isShown()&&b.getLayout()!=null&&b.getLineCount()==1,"Missing or split action");check(b.getLayout().getEllipsisCount(0)==0&&b.getLayout().getLineWidth(0)<=b.getWidth()-b.getCompoundPaddingLeft()-b.getCompoundPaddingRight()+1,"Clipped action");}
  check((left.getTop()==right.getTop()&&left.getBottom()==right.getBottom())||(left.getBottom()<right.getTop()&&left.getWidth()==right.getWidth()),"Misaligned pair");
 }
 void verifyAdaptiveDialogs(Context c,Store store,Bundle result)throws Exception{
  MainActivity a=(MainActivity)startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));JSONObject original=store.data;
  try{
   runOnMainSync(()->new SubscriptionImport(a).enter(""));waitForIdleSync();AlertDialog link=a.lastDialog;checkPair(link,R.string.msg_0ec753be8d,R.string.msg_3f75368ab9);checkSheetEdge(a,link,findText(link.getWindow().getDecorView(),L10n.s(R.string.msg_0ec753be8d)),findText(link.getWindow().getDecorView(),L10n.s(R.string.msg_3f75368ab9)));captureWindow(c,"after-link",link.getWindow());
   runOnMainSync(()->clickText(link.getWindow().getDecorView(),L10n.s(R.string.msg_3f75368ab9)));waitForIdleSync();check(link.isShowing(),"Empty link bypassed validation");runOnMainSync(()->clickText(link.getWindow().getDecorView(),L10n.s(R.string.msg_0ec753be8d)));waitForIdleSync();check(!link.isShowing(),"Cancel failed");
   DnsScreen dns=new DnsScreen(a);runOnMainSync(dns::show);waitForIdleSync();checkPair(dns.dialog,R.string.dns_auto,R.string.dns_manual);checkSheetEdge(a,dns.dialog,dns.dialog.getButton(-1),dns.dialog.getButton(-2));captureWindow(c,"after-dns",dns.dialog.getWindow());
   runOnMainSync(()->clickText(dns.body,L10n.s(R.string.dns_manual)));waitForIdleSync();check(DnsSettings.manual(dns.draft),"Manual DNS not selected");runOnMainSync(()->{clickText(dns.body,L10n.s(R.string.dns_auto));dns.dialog.dismiss();});waitForIdleSync();check(!DnsSettings.manual(dns.draft),"Auto DNS not selected");
   JSONObject fixture=new JSONObject(original.toString()).put("auto",true).put("wifi","w").put("cellular","m").put("servers",Store.arr(Store.obj("id","w","name","Тестовый сервер Wi-Fi"),Store.obj("id","m","name","Тестовый сервер LTE")));
   runOnMainSync(()->{store.data=fixture;new RoutePicker(a,L10n.s(R.string.msg_50e1cb1272),"auto",id->{}).show();});waitForIdleSync();AlertDialog route=a.lastDialog;String full="Wi-Fi: "+a.serverName("w")+L10n.s(R.string.msg_e26ed24f9e)+a.serverName("m");android.widget.TextView text=(android.widget.TextView)findText(route.getWindow().getDecorView(),full);
   check(text!=null&&text.getLayout()!=null,"Missing network assignments");android.text.Layout layout=text.getLayout();int end=layout.getLineCount()-1;check(layout.getLineEnd(end)==full.length()&&layout.getEllipsisCount(end)==0&&layout.getHeight()<=text.getHeight(),"Truncated route");checkSheetEdge(a,route,route.getButton(-2));captureWindow(c,"after-route",route.getWindow());result.putString("result","PASS subscription actions, DNS modes and full route description");
  }finally{runOnMainSync(()->{if(a.lastDialog!=null)a.lastDialog.dismiss();store.data=original;a.finish();});}
 }
 void verifyInstallDialog(Context c,Bundle result)throws Exception{
  MainActivity a=(MainActivity)startActivitySync(new Intent(c,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  AlertDialog[] dialog={null};runOnMainSync(()->dialog[0]=new UpdateScreen(a).confirmInstall());waitForIdleSync();
  try{
   android.view.View root=dialog[0].getWindow().getDecorView();android.widget.Button[] buttons=new android.widget.Button[2];
   for(int i=0;i<2;i++){
    ArrayList<android.view.View> hits=new ArrayList<>();root.findViewsWithText(hits,L10n.s(i==0?R.string.msg_0ec753be8d:R.string.update_install),android.view.View.FIND_VIEWS_WITH_TEXT);
    for(android.view.View v:hits)if(v instanceof android.widget.Button&&v.isShown())buttons[i]=(android.widget.Button)v;
    android.widget.Button b=buttons[i];check(b!=null&&b.isClickable(),"Missing action "+i);
    runOnMainSync(()->b.requestRectangleOnScreen(new android.graphics.Rect(0,0,b.getWidth(),b.getHeight()),true));waitForIdleSync();
    android.graphics.Rect visible=new android.graphics.Rect();check(b.getGlobalVisibleRect(visible)&&visible.width()==b.getWidth()&&visible.height()==b.getHeight(),"Unreachable action "+i);
    android.text.Layout text=b.getLayout();check(text!=null&&text.getLineCount()>0&&text.getEllipsisCount(text.getLineCount()-1)==0&&text.getHeight()<=b.getHeight()-b.getCompoundPaddingTop()-b.getCompoundPaddingBottom(),"Clipped action "+i);
   }
   boolean row=buttons[0].getTop()==buttons[1].getTop();
   check(row?buttons[0].getBottom()==buttons[1].getBottom()&&(buttons[0].getRight()<buttons[1].getLeft()||buttons[1].getRight()<buttons[0].getLeft()):buttons[0].getBottom()<buttons[1].getTop()&&buttons[0].getLeft()==buttons[1].getLeft()&&buttons[0].getRight()==buttons[1].getRight(),"Misaligned actions");
   String layout=row?"row":"column";check(layout.equals(args.getString("layout",layout)),"Unexpected layout: "+layout);
   runOnMainSync(()->buttons[0].performClick());check(!dialog[0].isShowing(),"Cancel did not dismiss dialog");result.putString("result","PASS "+layout+", both labels and actions accessible");
  }finally{runOnMainSync(()->{dialog[0].dismiss();a.finish();});}
 }
 void stage(String name){Bundle state=new Bundle();state.putString("stage",name);sendStatus(1,state);}
 String probeResult()throws Exception{return probeServer(TunnelService.server);}
 String probeServer(String id)throws Exception{java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);String[] result={"timeout"};TunnelService.instance.probeServer(id,(v,e)->{result[0]=e==null?"HTTPS OK, "+v.optInt("ping")+" ms":"HTTPS failed: "+e;done.countDown();});done.await(35,java.util.concurrent.TimeUnit.SECONDS);return result[0];}
 android.widget.Switch findSwitch(android.view.View view,String name){if(view instanceof android.widget.Switch&&name.contentEquals(view.getContentDescription()))return (android.widget.Switch)view;if(view instanceof android.view.ViewGroup){android.view.ViewGroup group=(android.view.ViewGroup)view;for(int i=0;i<group.getChildCount();i++){android.widget.Switch result=findSwitch(group.getChildAt(i),name);if(result!=null)return result;}}return null;}
}
