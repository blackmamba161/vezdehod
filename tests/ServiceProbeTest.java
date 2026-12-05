package local.blackmamba.vpn;

import java.nio.*;
import java.util.Arrays;
import org.json.*;
import static local.blackmamba.vpn.Store.*;

public final class ServiceProbeTest {
 static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}

 public static void main(String[] args)throws Exception{
  check(Preferences.defaults().getBoolean(Preferences.CHECK_SERVICES),"manual service checks must be enabled by default");
  byte[] nonce=new byte[16];Arrays.fill(nonce,(byte)23);
  ByteBuffer req=ByteBuffer.wrap(ServiceProbe.telegramRequest(nonce,1700000000100L)).order(ByteOrder.LITTLE_ENDIAN);
  check(req.remaining()==42&&(req.get()&255)==239&&req.get()==10&&req.getLong()==0&&(req.getLong()&3)==0,"unauthenticated abridged frame");
  check(req.getInt()==20&&req.getInt()==0xbe7e8ef1&&Arrays.equals(nonce,Arrays.copyOfRange(req.array(),26,42)),"req_pq_multi and nonce");
  ByteBuffer res=ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN).putLong(0).putLong(1).putInt(60).putInt(0x05162463).put(nonce);
  check(ServiceProbe.telegramReply(res.array(),nonce)&&!ServiceProbe.telegramReply(res.array(),new byte[16]),"resPQ must echo the request nonce");
  res.putInt(16,123);check(!ServiceProbe.telegramReply(res.array(),nonce),"reject inconsistent length");
  check(ServiceProbe.youtubeStatus("HTTP/1.1 200 OK")&&!ServiceProbe.youtubeStatus("HTTP/1.1 302 Found")&&!ServiceProbe.youtubeStatus("HTTP/1.1 429 Too Many Requests"),"only a successful YouTube response qualifies");
  JSONObject cfg=obj("inbounds",arr(),"route",obj("final","picked"));
  ServiceProbe.configure(cfg,29999,"secret","picked");
  JSONObject inbound=cfg.getJSONArray("inbounds").getJSONObject(0);JSONArray rules=cfg.getJSONObject("route").getJSONArray("rules");
  check(inbound.getString("listen").equals("127.0.0.1")&&inbound.getJSONArray("users").length()==1,"authenticated loopback listener");
  for(int i=0;i<2;i++)check(rules.getJSONObject(i).getString("outbound").equals("picked")&&rules.getJSONObject(i).getInt("port")==443,"service stays on the selected server");
  check(rules.getJSONObject(2).getString("action").equals("reject"),"no fallback for arbitrary targets");
  System.out.println("PASS service probe framing, response criteria and scoped routing");
 }
}
