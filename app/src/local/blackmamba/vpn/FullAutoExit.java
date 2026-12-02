package local.blackmamba.vpn;

import org.json.*;import java.io.*;import java.net.*;import java.nio.charset.StandardCharsets;import javax.net.ssl.*;
import static local.blackmamba.vpn.Store.*;

/** A loopback-only, authenticated SOCKS inbound. Each account can reach only the trace endpoint via its own tag. */
final class FullAutoExit {
 private static final String IN="full-auto-exit", HOST="1.1.1.1";
 static void configure(JSONObject config,JSONArray nodes,int port,String secret)throws JSONException{
  JSONObject route=config.getJSONObject("route");JSONArray rules=route.getJSONArray("rules"),users=new JSONArray();
  // The verifier must neither fall into user routes nor add a per-server list traversal to TUN traffic.
  for(int i=0;i<rules.length();i++)rules.getJSONObject(i).put("inbound","tun-in");
  rules.put(obj("inbound","tun-in","action","route","outbound",route.getString("final")));
  for(int i=0;i<nodes.length();i++){
   String id=nodes.getJSONObject(i).getString("id");users.put(obj("username",id,"password",secret));
   rules.put(obj("inbound",IN,"auth_user",id,"network","tcp","ip_cidr","1.1.1.1/32","port",443,"action","route","outbound",id));
  }
  rules.put(obj("inbound",IN,"action","reject"));
  config.getJSONArray("inbounds").put(obj("type","socks","tag",IN,"listen","127.0.0.1","listen_port",port,"users",users));
 }
 static String country(int port,String id,String secret)throws IOException{
  try(Socket socket=new Socket()){
   socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),port),1500);socket.setSoTimeout(4000);
   DataInputStream in=new DataInputStream(socket.getInputStream());DataOutputStream out=new DataOutputStream(socket.getOutputStream());
   out.write(new byte[]{5,1,2});if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=2)throw new IOException("Proxy auth unavailable");
   out.writeByte(1);field(out,id);field(out,secret);if(in.readUnsignedByte()!=1||in.readUnsignedByte()!=0)throw new IOException("Proxy auth rejected");
   out.write(new byte[]{5,1,0,1,1,1,1,1});out.writeShort(443);
   if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=0)throw new IOException("Trace unavailable");in.readUnsignedByte();int atyp=in.readUnsignedByte();int n=atyp==1?4:atyp==4?16:atyp==3?in.readUnsignedByte():0;if(n==0)throw new IOException("Invalid proxy reply");in.readFully(new byte[n+2]);
   SSLSocketFactory f=(SSLSocketFactory)SSLSocketFactory.getDefault();try(SSLSocket tls=(SSLSocket)f.createSocket(socket,HOST,443,true)){
    SSLParameters params=tls.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");tls.setSSLParameters(params);tls.setSoTimeout(4000);tls.startHandshake();
    tls.getOutputStream().write(("GET /cdn-cgi/trace HTTP/1.0\r\nHost: "+HOST+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    ByteArrayOutputStream body=new ByteArrayOutputStream();byte[] buffer=new byte[1024];InputStream response=tls.getInputStream();int count;while((count=response.read(buffer))!=-1){if(body.size()+count>16384)throw new IOException("Oversize trace");body.write(buffer,0,count);}
    return parse(body.toString("US-ASCII"));
   }
  }
 }
 static String parse(String response){int split=response.indexOf("\r\n\r\n");if(split<0||!response.matches("(?s)^HTTP/1\\.[01] 200(?: |\\r).*"))return "";
  String loc="";for(String line:response.substring(split+4).split("\r?\n"))if(line.startsWith("loc=")){if(!loc.isEmpty())return "";loc=line.substring(4);}return loc;}
 private static void field(DataOutputStream out,String value)throws IOException{byte[] bytes=value.getBytes(StandardCharsets.UTF_8);if(bytes.length==0||bytes.length>255)throw new IOException("Invalid auth field");out.writeByte(bytes.length);out.write(bytes);}
}
