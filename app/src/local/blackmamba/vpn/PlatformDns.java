package local.blackmamba.vpn;
import android.net.*;import android.os.CancellationSignal;import android.os.SystemClock;import io.nekohasekai.libbox.*;import java.io.IOException;import java.util.concurrent.ConcurrentHashMap;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.function.Supplier;
/** System DNS is always resolved by Android on an explicit non-VPN network. */
final class PlatformDns implements LocalDNSTransport {
 private static final Semaphore queries=new Semaphore(32);
 /* A dead resolver must not turn every app retry into radio time: a question that just timed out or errored fails fast for a while, and the global rate is bounded. */
 private static final ConcurrentHashMap<Integer,Long> failedRecently=new ConcurrentHashMap<>();
 private static final long NEGATIVE_TTL_MS=20_000;private static final int PER_SECOND=8;
 private static long windowStartMs;private static int windowQueries;
 private final Supplier<Network> network;
 PlatformDns(Supplier<Network> network){this.network=network;}
 public boolean raw(){return true;}
 public void lookup(ExchangeContext ctx,String family,String domain)throws Exception{throw new IOException("Raw DNS required");}
 /* The question without the random 16-bit message id identifies the same lookup across retries. */
 private static int questionKey(byte[] query){int h=1;for(int i=2;i<query.length;i++)h=31*h+query[i];return h;}
 private static synchronized boolean admit(long now){if(now-windowStartMs>=1000){windowStartMs=now;windowQueries=0;}return ++windowQueries<=PER_SECOND;}
 public void exchange(ExchangeContext ctx,byte[] query)throws Exception{
  Network captured=network.get();if(captured==null)throw new IOException("Physical network unavailable");
  int key=questionKey(query);long now=SystemClock.elapsedRealtime();Long held=failedRecently.get(key);
  if(held!=null&&held>now)throw new IOException("System DNS failed recently");
  if(!queries.tryAcquire())throw new IOException("System DNS query limit reached");
  CancellationSignal cancellation=new CancellationSignal();CountDownLatch done=new CountDownLatch(1);AtomicReference<byte[]> answer=new AtomicReference<>();AtomicReference<Exception> error=new AtomicReference<>();AtomicBoolean finished=new AtomicBoolean(),cancelled=new AtomicBoolean(),resolverFailed=new AtomicBoolean();
  try{
   ctx.onCancel(()->{cancelled.set(true);finished.set(true);cancellation.cancel();done.countDown();});
   if(finished.get())throw new IOException("DNS cancelled");
   if(!admit(now))throw new IOException("System DNS rate limit reached");
   DnsResolver.getInstance().rawQuery(captured,query,DnsResolver.FLAG_NO_RETRY,Runnable::run,cancellation,new DnsResolver.Callback<byte[]>(){
    public void onAnswer(byte[] data,int rcode){if(finished.compareAndSet(false,true)){answer.set(data);done.countDown();}}
    public void onError(DnsResolver.DnsException e){if(finished.compareAndSet(false,true)){error.set(e);done.countDown();}}
   });
   if(!done.await(5,TimeUnit.SECONDS)){resolverFailed.set(true);throw new IOException("System DNS deadline exceeded");}
   if(!captured.equals(network.get()))throw new IOException("DNS network changed");
   if(error.get()!=null){resolverFailed.set(true);throw new IOException("System DNS failed",error.get());}
   if(answer.get()==null)throw new IOException("DNS cancelled");
   failedRecently.remove(key);ctx.rawSuccess(answer.get());
  }finally{finished.set(true);cancellation.cancel();queries.release();
   if(resolverFailed.get())failedRecently.put(key,SystemClock.elapsedRealtime()+NEGATIVE_TTL_MS);
   if(failedRecently.size()>512)failedRecently.clear();}
 }
}
