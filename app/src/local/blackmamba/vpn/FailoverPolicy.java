package local.blackmamba.vpn;
/** Hysteresis prevents changing servers on a single transient probe failure. */
public final class FailoverPolicy {
 public enum Decision { KEEP, RESERVE, PRIMARY }
 private int failures,recoveries;
 public void reset(){failures=0;recoveries=0;}
 public Decision observe(boolean usingReserve,boolean currentOk,boolean candidateOk){
  return observe(usingReserve,currentOk,candidateOk,false);
 }
 public Decision observe(boolean usingReserve,boolean currentOk,boolean candidateOk,boolean connecting){
  /* Returning to the primary needs four consecutive healthy checks (~2 min): a flapping primary must not keep pulling the selector back and forth, because every switch interrupts all live connections. */
  if(usingReserve){failures=0;recoveries=candidateOk?recoveries+1:0;if(candidateOk&&(!currentOk||recoveries>=4)){reset();return Decision.PRIMARY;}}
  else{recoveries=0;failures=currentOk?0:failures+1;if(candidateOk&&!currentOk&&(connecting||failures>=2)){reset();return Decision.RESERVE;}}
  return Decision.KEEP;
 }
 public static Decision recoverFromDirect(boolean primaryOk,boolean reserveOk){return primaryOk?Decision.PRIMARY:reserveOk?Decision.RESERVE:Decision.KEEP;}
}
