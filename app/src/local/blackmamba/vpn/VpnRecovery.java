package local.blackmamba.vpn;

/** Immutable recovery status shared by the worker, main screen and notification. */
final class VpnRecovery {
 static final int INTERVAL_MS=15_000,MAX_INTERVAL_MS=120_000;
 static final VpnRecovery CHECKING=new VpnRecovery(0,INTERVAL_MS);
 private final long nextCheckAt;private final int intervalMillis;
 private VpnRecovery(long nextCheckAt,int intervalMillis){this.nextCheckAt=nextCheckAt;this.intervalMillis=intervalMillis;}
 static VpnRecovery waitFrom(long now){return waitFrom(now,0);}
 static VpnRecovery until(long now,long deadline){return new VpnRecovery(deadline,(int)Math.min(Integer.MAX_VALUE,Math.max(1,deadline-now)));}
 int durationMillis(){return intervalMillis;}
 /* Every failed probe of the main server doubles the wait (15 → 30 → 60 → 120 s): a long fail-open must not keep the radio awake for nothing. */
 static VpnRecovery waitFrom(long now,int failedProbes){int interval=Math.min(MAX_INTERVAL_MS,INTERVAL_MS<<Math.min(Math.max(failedProbes,0),3));return new VpnRecovery(now+interval,interval);}
 boolean isDue(long now){return this!=CHECKING&&now>=nextCheckAt;}
 int remainingMillis(long now){return (int)Math.min(intervalMillis,Math.max(0,nextCheckAt-now));}
 int remainingSeconds(long now){return (remainingMillis(now)+999)/1000;}
}
