package local.blackmamba.vpn;

import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Pace opt-in surveys across both probe engines without affecting ordinary health checks. */
final class SlowProbe {
 private static final long INTERVAL=TimeUnit.SECONDS.toNanos(1),POLL=TimeUnit.MILLISECONDS.toNanos(100);
 private static final Semaphore SLOT=new Semaphore(1,true);
 private static long next=System.nanoTime();

 static <T> T run(BooleanSupplier canceled,Callable<T> action,T skipped)throws Exception{
  while(!canceled.getAsBoolean()){
   if(!SLOT.tryAcquire(POLL,TimeUnit.NANOSECONDS))continue;
   try{
    while(!canceled.getAsBoolean()){
     long remaining=next-System.nanoTime();
     if(remaining>0){TimeUnit.NANOSECONDS.sleep(Math.min(remaining,POLL));continue;}
     next=System.nanoTime()+INTERVAL;
     return action.call();
    }
   }finally{SLOT.release();}
  }
  return skipped;
 }
}
