package local.blackmamba.vpn;

import android.os.Build;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.util.concurrent.TimeUnit;

final class SubscriptionDeviceInfo {
 private final String model,version;
 SubscriptionDeviceInfo(String market,String brand,String rawModel,String release){
  market=field(market);brand=field(brand);rawModel=field(rawModel);
  boolean branded=rawModel.regionMatches(true,0,brand+" ",0,brand.length()+1)||rawModel.equalsIgnoreCase(brand);
  model=!market.isEmpty()?market:branded?rawModel:(brand+" "+rawModel).trim();
  version=field(release);
 }
 private static String field(String s){
  if(s==null)return "";
  s=s.trim();return s.equalsIgnoreCase("unknown")||!s.matches("[ -~]{1,128}")?"":s;
 }
 // No public Android marketing-name API. Read only a fixed OEM property, never the user's device nickname.
 private static String marketName(){
  Process p=null;
  try{
   p=new ProcessBuilder("/system/bin/getprop","ro.product.marketname").start();
   if(p.waitFor(500,TimeUnit.MILLISECONDS)&&p.exitValue()==0)
    try(BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream(),"UTF-8"))){return r.readLine();}
  }catch(InterruptedException e){Thread.currentThread().interrupt();}catch(java.io.IOException|SecurityException ignored){}finally{if(p!=null)p.destroy();}
  return "";
 }
 private static class Cached {static final SubscriptionDeviceInfo VALUE=new SubscriptionDeviceInfo(marketName(),Build.BRAND,Build.MODEL,Build.VERSION.RELEASE);}
 static SubscriptionDeviceInfo current(){return Cached.VALUE;}
 void apply(HttpURLConnection c){
  c.setRequestProperty("X-Device-OS","Android");
  if(!model.isEmpty())c.setRequestProperty("X-Device-Model",model);
  if(!version.isEmpty())c.setRequestProperty("X-Ver-OS",version);
 }
}
