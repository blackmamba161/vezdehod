package local.blackmamba.vpn;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.net.ssl.*;
import org.json.*;
import static local.blackmamba.vpn.Store.*;

/** Experimental single-server checks. No credentials, account activity or redirects. */
final class ServiceProbe {
 private static final String IN="service-probe",USER="probe",YOUTUBE="www.youtube.com";
 private static final byte[] TELEGRAM={ (byte)149,(byte)154,(byte)167,51 }; // Telegram production DC2
 private static final int TIMEOUT=3500,PORT=443;
 private static final ScheduledThreadPoolExecutor DEADLINES=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"service-probe-deadline");t.setDaemon(true);return t;});
 static {DEADLINES.setRemoveOnCancelPolicy(true);}

 static void configure(JSONObject config,int port,String secret,String outbound)throws JSONException{
  config.getJSONArray("inbounds").put(obj("type","socks","tag",IN,"listen","127.0.0.1","listen_port",port,"users",arr(obj("username",USER,"password",secret))));
  config.getJSONObject("route").put("rules",arr(
   obj("inbound",IN,"network","tcp","ip_cidr","149.154.167.51/32","port",PORT,"action","route","outbound",outbound),
   obj("inbound",IN,"network","tcp","domain",YOUTUBE,"port",PORT,"action","route","outbound",outbound),
   obj("inbound",IN,"action","reject")));
 }

 static final class Result{
  final int ping,telegram,youtube;
  Result(int ping,int telegram,int youtube){this.ping=ping;this.telegram=telegram;this.youtube=youtube;}
 }
 static Result measure(int port,String secret,int ping,BooleanSupplier canceled){
  int telegram=canceled.getAsBoolean()?-1:measure(port,secret,true);
  int youtube=canceled.getAsBoolean()?-1:measure(port,secret,false);
  return new Result(ping,telegram,youtube);
 }
 private static int measure(int port,String secret,boolean telegram){
  long start=System.nanoTime();
  try(Socket socket=new Socket(Proxy.NO_PROXY)){
   ScheduledFuture<?> deadline=DEADLINES.schedule(()->{try{socket.close();}catch(IOException ignored){}},TIMEOUT,TimeUnit.MILLISECONDS);
   try{
    socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}),port),TIMEOUT);
    socket.setSoTimeout(TIMEOUT);
    connectSocks(socket,secret,telegram);
    boolean responded=telegram?telegram(socket):youtube(socket);
    return responded?(int)TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start):-1;
   }finally{deadline.cancel(false);}
  }catch(IOException expected){return -1;}
 }
 private static void connectSocks(Socket socket,String secret,boolean telegram)throws IOException{
  DataInputStream in=new DataInputStream(socket.getInputStream());DataOutputStream out=new DataOutputStream(socket.getOutputStream());
  out.write(new byte[]{5,1,2});if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=2)throw new IOException("SOCKS auth unavailable");
  out.writeByte(1);field(out,USER);field(out,secret);
  if(in.readUnsignedByte()!=1||in.readUnsignedByte()!=0)throw new IOException("SOCKS auth rejected");
  out.write(new byte[]{5,1,0});
  if(telegram){out.writeByte(1);out.write(TELEGRAM);}else{out.writeByte(3);field(out,YOUTUBE);}
  out.writeShort(PORT);
  if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=0||in.readUnsignedByte()!=0)throw new IOException("SOCKS connect failed");
  int type=in.readUnsignedByte();int length=type==1?4:type==4?16:type==3?in.readUnsignedByte():0;
  if(length==0)throw new IOException("Invalid SOCKS address");in.readFully(new byte[length+2]);
 }
 private static void field(DataOutputStream out,String value)throws IOException{
  byte[] bytes=value.getBytes(StandardCharsets.US_ASCII);out.writeByte(bytes.length);out.write(bytes);
 }
 private static boolean telegram(Socket socket)throws IOException{
  byte[] nonce=new byte[16];new SecureRandom().nextBytes(nonce);
  DataInputStream in=new DataInputStream(socket.getInputStream());
  socket.getOutputStream().write(telegramRequest(nonce,System.currentTimeMillis()));
  int words=in.readUnsignedByte();if(words==127)words=in.readUnsignedByte()|(in.readUnsignedByte()<<8)|(in.readUnsignedByte()<<16);
  if(words<15||words>128)return false;
  byte[] packet=new byte[words*4];in.readFully(packet);return telegramReply(packet,nonce);
 }
 static byte[] telegramRequest(byte[] nonce,long millis){
  long id=((millis/1000)<<32)+((millis%1000)*(1L<<32)/1000);
  return ByteBuffer.allocate(42).order(ByteOrder.LITTLE_ENDIAN).put((byte)0xef).put((byte)10)
   .putLong(0).putLong(id&~3L).putInt(20).putInt(0xbe7e8ef1).put(nonce).array();
 }
 static boolean telegramReply(byte[] packet,byte[] nonce){
  if(packet.length<60)return false;
  ByteBuffer body=ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN);
  if(body.getLong()!=0||(body.getLong()&1)==0||body.getInt()!=body.remaining()||body.getInt()!=0x05162463)return false;
  byte[] echo=new byte[16];body.get(echo);return Arrays.equals(echo,nonce);
 }
 private static boolean youtube(Socket socket)throws IOException{
  SSLSocketFactory factory=(SSLSocketFactory)SSLSocketFactory.getDefault();
  try(SSLSocket tls=(SSLSocket)factory.createSocket(socket,YOUTUBE,PORT,true)){
   SSLParameters params=tls.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");params.setServerNames(Collections.singletonList(new SNIHostName(YOUTUBE)));tls.setSSLParameters(params);tls.startHandshake();
   tls.getOutputStream().write(("HEAD /robots.txt HTTP/1.1\r\nHost: "+YOUTUBE+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
   InputStream in=new BufferedInputStream(tls.getInputStream());StringBuilder line=new StringBuilder();
   for(int i=0;i<256;i++){int b=in.read();if(b==-1)return false;if(b=='\n')return youtubeStatus(line.toString().trim());line.append((char)b);}
   return false;
  }
 }
 static boolean youtubeStatus(String line){return line.matches("HTTP/1\\.[01] 200(?: .*)?");}
}
