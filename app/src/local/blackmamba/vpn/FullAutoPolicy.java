package local.blackmamba.vpn;

import java.util.*;
import java.util.regex.Pattern;

/** Times are monotonic. No scheduling or wakeups outside the existing VPN worker. */
final class FullAutoPolicy {
 static final String KEY="fullAuto", PERIODIC="fullAutoPeriodic", HOLD="full-auto-hold";
 static final long MINUTE=60000L, PERIOD=120*MINUTE;
 static final int FANOUT=8;
 private static final Set<String> COUNTRIES=new HashSet<>(Arrays.asList(Locale.getISOCountries()));
 private static final Pattern RU=Pattern.compile("🇷🇺|(?<![\\p{L}\\p{N}])(?:ru|rus|russia|\u0440\u043e\u0441\u0441\u0438\u044f)(?![\\p{L}\\p{N}])",Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
 static boolean russianLabel(String name){String[] legs=name.split("(?:→|->|⇒)");return legs.length>0&&RU.matcher(legs[legs.length-1]).find();}
 static boolean foreign(String country){return COUNTRIES.contains(country)&&!"RU".equals(country);}
 static List<String> rank(Map<String,Integer> samples,String current){List<String> ids=new ArrayList<>();for(String id:samples.keySet())if(samples.get(id)>=0)ids.add(id);
  ids.sort(Comparator.<String>comparingInt(samples::get).thenComparing(id->!id.equals(current)).thenComparing(Comparator.naturalOrder()));return ids;}
 long next,incidentAllowed;private int strikes;
 /* A network change always demands one fresh survey, even with a live winner; only the retries that follow an empty result are sped up. */
 boolean forceSurvey;private int fastRetries;
 void reset(){next=incidentAllowed=0;strikes=0;forceSurvey=false;fastRetries=0;}
 void networkChanged(){reset();fastRetries=2;forceSurvey=true;}
 /** A process rebuilt by the wake alarm starts on whatever network it finds: the same quick retries as a network change, without a forced survey. */
 void resumed(){fastRetries=2;}
 /** An empty survey: 1 min, then 3 min after a network change, afterwards the regular incident cooldown. */
 long surveyFailed(long now){long until=fastRetries>0?now+(fastRetries--==2?MINUTE:3*MINUTE):backoff(now);forceSurvey=false;return next=until;}
 long backoff(long now){long delay=Math.min(60,15<<Math.min(2,strikes++))*MINUTE;return incidentAllowed=now+delay;}
 void success(long now){next=now+PERIOD;forceSurvey=false;fastRetries=0;}
 void stable(long now){if(now>=incidentAllowed)strikes=0;}
}
