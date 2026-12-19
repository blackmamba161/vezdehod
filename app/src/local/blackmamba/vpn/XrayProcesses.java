package local.blackmamba.vpn;
import android.content.Context;import java.io.*;import java.util.*;import java.util.concurrent.TimeUnit;
/** Starts only groups actually selected by a route; unused provider groups consume no process. */
final class XrayProcesses implements AutoCloseable {
 final Context context;final Map<String,String> configs;final Map<String,Process> running=new HashMap<>();final Map<String,File> files=new HashMap<>();final boolean traceProbes;boolean closed;
 XrayProcesses(Context c,Map<String,String> configs){this(c,configs,false);}
 XrayProcesses(Context c,Map<String,String> configs,boolean traceProbes){context=c;this.configs=configs;this.traceProbes=traceProbes;}
 // Live routes pin a process via ensure(); temporary consumers share a counted lease.
 private final Map<String,Integer> loans=new HashMap<>();
 synchronized void borrow(String id)throws Exception{
  if(!configs.containsKey(id))return;
  if(running.containsKey(id)){if(loans.containsKey(id))loans.put(id,loans.get(id)+1);return;}
  try{ensure(id);loans.put(id,1);}catch(Exception e){release(id);throw e;}
 }
 synchronized void giveBack(String id){Integer count=loans.get(id);if(count==null)return;if(count>1)loans.put(id,count-1);else{loans.remove(id);release(id);}}
 synchronized void ensure(String id)throws Exception{loans.remove(id);if(!configs.containsKey(id))return;if(closed)throw new IOException("Closed group runtime");Process old=running.get(id);if(old!=null){if(!old.isAlive())throw new IOException("Group runtime stopped");return;}String json=configs.get(id);boolean trace=traceProbes&&ProbeTrace.enabled();if(trace){org.json.JSONObject debug=new org.json.JSONObject(json);debug.put("log",new org.json.JSONObject().put("loglevel","info").put("access","none"));json=debug.toString();}File f=File.createTempFile("vpn-group-",".json",context.getCacheDir());files.put(id,f);RuntimeSecrets.write(f,json);ProcessBuilder process=new ProcessBuilder(context.getApplicationInfo().nativeLibraryDir+"/libxray.so","run","-config",f.getPath()).redirectErrorStream(true);if(!trace)process.redirectOutput(new File("/dev/null"));TunnelService service=TunnelService.instance;if(service!=null&&service.socketProtector!=null)service.socketProtector.apply(process);Process p=process.start();if(trace)ProbeTrace.drain(p,id);running.put(id,p);if(p.waitFor(120,TimeUnit.MILLISECONDS))throw new IOException("Group runtime failed");
  /* Xray binds its listeners after it has parsed the config and built every outbound; with many REALITY outbounds that takes well over 120 ms, and listeners come up one after another. Wait until every loopback SOCKS listener accepts a connection instead of guessing. */
  List<Integer> ports=listenerPorts(json);long deadline=System.currentTimeMillis()+6000;for(int port:ports){for(;;){if(p.waitFor(20,TimeUnit.MILLISECONDS))throw new IOException("Group runtime stopped");if(System.currentTimeMillis()>=deadline)throw new IOException("Group runtime not listening");try(java.net.Socket probe=new java.net.Socket()){probe.connect(new java.net.InetSocketAddress("127.0.0.1",port),100);break;}catch(java.io.IOException notYet){}}}}
 private static List<Integer> listenerPorts(String json){List<Integer> ports=new ArrayList<>();try{org.json.JSONArray in=new org.json.JSONObject(json).optJSONArray("inbounds");if(in!=null)for(int i=0;i<in.length();i++){org.json.JSONObject b=in.optJSONObject(i);if(b!=null&&b.optInt("port",0)>0&&"127.0.0.1".equals(b.optString("listen")))ports.add(b.getInt("port"));}}catch(Exception ignored){}return ports;}
 synchronized void release(String id){Process p=running.remove(id);if(p!=null){p.destroy();try{if(!p.waitFor(300,TimeUnit.MILLISECONDS))p.destroyForcibly();}catch(InterruptedException e){p.destroyForcibly();Thread.currentThread().interrupt();}}File f=files.remove(id);if(f!=null)f.delete();}
 synchronized void check()throws IOException{for(Process p:running.values())if(!p.isAlive())throw new IOException("Group runtime stopped");}
 public synchronized void close(){closed=true;for(Process p:running.values())p.destroy();for(Process p:running.values())try{if(!p.waitFor(500,TimeUnit.MILLISECONDS))p.destroyForcibly();}catch(InterruptedException e){p.destroyForcibly();Thread.currentThread().interrupt();}running.clear();for(File f:files.values())f.delete();files.clear();}
}
