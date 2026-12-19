package local.blackmamba.vpn;

import android.util.Log;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** ADB opt-in. Report only fixed categories and counts, never child output. */
final class ProbeTrace {
 private static final String TAG="VezdehodProbe";
 private static final Pattern SESSION=Pattern.compile("\\[(?:Info|Warning|Error|Debug)\\] \\[([0-9]{1,10})\\] ");
 private static final Pattern ROUTE=Pattern.compile("taking detour \\[(n[0-9a-f]{24})\\] for ");
 private static final Pattern XHTTP_STATUS=Pattern.compile("(?:unexpected status |bad status code: |non-200 error response code: )([1-5][0-9]{2})\\b");
 static boolean enabled(){return Log.isLoggable(TAG,Log.DEBUG);}
 static void counts(String stage,int ok,int total,long elapsed){if(enabled())Log.d(TAG,stage+"="+ok+"/"+total+" ms="+elapsed);}
 /** The shared runtime serves many nodes; Xray's session ID links a later error to its generated outbound tag. */
 static final class Classifier {
  private final String fallback;
  private final Map<String,String> nodes=new LinkedHashMap<>();
  Classifier(String group){fallback=group.equals("__single")?"unknown":Integer.toHexString(group.hashCode());}
  String classify(String line){
   Matcher session=SESSION.matcher(line);String node=fallback;String message=line;
   if(session.find()){
    String id=session.group(1);message=line.substring(session.end());
    if(fallback.equals("unknown")&&message.startsWith("app/dispatcher: ")){
     Matcher route=ROUTE.matcher(message);if(route.find()){
      if(nodes.size()>=2048)nodes.remove(nodes.keySet().iterator().next());
      nodes.put(id,Integer.toHexString(route.group(1).hashCode()));
     }
    }
    node=nodes.getOrDefault(id,fallback);
   }
   String text=message.toLowerCase(Locale.ROOT);
   boolean xhttp=text.contains("transport/internet/splithttp:");
   if(xhttp){
    Matcher status=XHTTP_STATUS.matcher(text);if(status.find())return node+" stage=xhttp reason=http-"+status.group(1);
    if(text.contains("xhttp is dialing to "))return node+" stage=xhttp reason=dial-start";
   }
   String stage;
   if(text.contains("outbound socket protection denied"))stage="socket-protection";
   else if(xhttp)stage="xhttp";
   else if(text.contains("failed to find an available destination"))stage="outbound-dial";
   else if(text.contains("failed to process outbound traffic")||text.contains("reality: received real certificate"))stage="outbound";
   else if(text.contains("proxy/socks: failed to read request"))stage="local-socks";
   else stage="unclassified";
   String reason=reason(text);
   return reason==null?null:node+" stage="+stage+" reason="+reason;
  }
  private static String reason(String text){
   if(text.contains("outbound socket protection denied"))return "protection-denied";
   if(text.contains("peer cert is unrecognized (against pinnedpeercertsha256)"))return "pin-mismatch";
   if(text.contains("peer cert is invalid"))return "certificate-invalid";
   if(text.contains("certificate signed by unknown authority"))return "certificate-untrusted";
   if(text.contains("received real certificate"))return "reality-certificate";
   if(text.contains("connection refused"))return "refused";
   if(text.contains("connection reset by peer"))return "reset";
   if(text.contains("no such host")||text.contains("failed to resolve ip"))return "dns";
   if(text.contains("i/o timeout")||text.contains("context deadline exceeded")||text.contains("handshake timeout"))return "timeout";
   if(text.contains("network is unreachable")||text.contains("no route to host"))return "unreachable";
   if(text.contains("unexpected status")||text.contains("no application protocol"))return "protocol";
   if(text.contains("authentication")&&text.contains("failed"))return "authentication";
   // Bare readiness checks close the SOCKS socket without authenticating; don't count those EOFs.
   return null;
  }
 }
 static void drain(Process child,String group){Thread t=new Thread(()->{
  Classifier classifier=new Classifier(group);Set<String> seen=new HashSet<>();
  try(BufferedReader in=new BufferedReader(new InputStreamReader(child.getInputStream(),StandardCharsets.UTF_8))){
   for(String line;(line=in.readLine())!=null;){String detail=classifier.classify(line);if(detail!=null&&seen.size()<1024&&seen.add(detail)&&enabled())Log.d(TAG,"xray-node="+detail);}
  }catch(IOException ignored){}
 },"probe-engine-categories");t.setDaemon(true);t.start();}
 private ProbeTrace(){}
}
