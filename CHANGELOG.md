# Changelog

## 0.2.65

- Manual and automatic subscription updates now skip unsupported entries instead of rejecting the entire update. The supported servers replace the previous list for that subscription. If no servers can be imported or the configuration fails validation, the previous list stays in place.
- Subscription cards show how many entries were skipped. Manual update errors now open in a scrollable dialog instead of a short pop-up that could cut off the explanation.

## 0.2.64

- Notification shade: while a Full Auto survey runs, the notification shows the same counter as the round button on the home screen (Checking VPN… · 12/34) and returns to the normal status when the survey ends.
- Full Auto: when the wake alarm rebuilds the app after the system cleaner killed it and the first survey finds nothing, the quick retries (1 minute, then 3 minutes) now apply here too instead of the regular 15-minute cooldown.

## 0.2.63

- After the system memory cleaner (HyperOS or MIUI Boost, swipe-up cleaning and the like) kills the app while the VPN is running, the tunnel is now rebuilt automatically within about 45 seconds. Before, the app stayed dead until it was opened again, and the first tap on the power button only cleared the leftover service, so the VPN needed a second tap.

## 0.2.62

- Full Auto: a network change now always starts a fresh survey while the current server keeps serving traffic; the route changes only when the survey picks a server. If the survey finds nothing, it repeats after 1 minute, then after 3 minutes, and then follows the regular cooldown.
- Settings → Connection: new "Slow ping scans" switch, off by default. When on, bulk pings and Full Auto check one server at a time, starting at most one check per second.
- Subscription import: VLESS links with TLS can now carry pinned certificate hashes (pcs or pinnedPeerCertSha256) over tcp, raw or xhttp. Malformed pins and other transports are rejected.

## 0.2.61

- Manual Telegram and YouTube checks now run only over mobile data. Wi-Fi and other non-cellular connections use the standard ping without contacting those services. The setting is still on by default.

## 0.2.60

- Tapping a single server's radar now shows separate results for the standard ping, Telegram's data center, and the YouTube website. Service checks are on by default and can be turned off in Settings → Connection.
- Bulk pings and Full Auto are unchanged. The service checks do not sign in to Telegram, send messages, or download YouTube video.

## 0.2.59

- Subscription providers can now display the phone model and Android version when Send HWID is enabled. Existing IDs stay the same. Device details are not sent when the setting is off or when a redirect goes to another origin.

## 0.2.58

- Home: the Full Auto label sits right next to its switch; the round refresh button stays in the row while a survey runs, with the counter drawn inside it.

## 0.2.57

- Home: the Full Auto row is always the label, the switch and a round refresh button with an icon beside them, the same kind as the settings button. The button is dimmed while the action is unavailable and is replaced by the survey counter only while a survey runs; the row keeps one shape whether the mode is on or off.

## 0.2.56

- Home: the Full Auto row keeps the refresh action beside the switch so its meaning is clear, but it is now a compact text action at the switch height instead of a framed button; the pair is centered under the power button and does not shift between states.

## 0.2.55

- Home: the Full Auto row is only the label and switch, centered under the power button and identical whether the mode is on or off. The refresh action is a separate quiet text link below it; the survey counter replaces the link in place, so nothing shifts.

## 0.2.54

- Home: while Full Auto is still choosing a server, the subscription name and expiry come from the saved network choice instead of the placeholders "Подписка" and "нет данных".

## 0.2.53

- Home: the Full Auto row is a single centered group using the standard app switch and secondary button; even spacing, 16 dp below the row.

## 0.2.50

- Home: center the Full Auto label and switch directly beneath Power, independently of refresh and progress. When space is tight the action moves below instead of pushing the mode aside. Remove the Networks subtitle in both modes.

## 0.2.49

- Home: Full Auto has a compact switch and an adjacent labeled refresh button. Progress stays in the same slot and the mode name is no longer repeated under Networks or used as a placeholder for the server.

## 0.2.48

- Home: Full Auto is now a labeled switch below the power button, not a header button. Refresh and survey progress share a separate slot beside it.

## 0.2.47

- The Russian label for Full Auto is now “Полный авто”. Other languages and mode behavior are unchanged.

## 0.2.46

- The Full Auto toggle stays next to Settings in all states. Its compact outline remains visible when off; the larger touch target is unchanged in position while the refresh icon and progress counter swap in a separate slot. The Russian UI now uses the name “Full Auto”.

## 0.2.45

- Full Auto is an optional header toggle. It measures the servers across all subscriptions and selects the fastest responding one whose exit is confirmed outside Russia. The adjacent refresh action repeats the survey without changing the saved primary or backup settings.
- A network change checks the current winner first. Scheduled surveys run at most once every two hours while healthy and can be disabled under Networks. Repeated outages back off for 15, 30 and then 60 minutes. The existing direct fallback setting and routing rules still apply.

## 0.2.44

- When switching between Wi-Fi and mobile data requires rebuilding the tunnel, the app keeps the existing Android VPN interface open until the replacement is established. This addresses a case on TECNO HiOS where the VPN disappeared during handover and the notification stayed on “Connecting…”. Stopping the VPN still closes the interface immediately.

## 0.2.43

- Subscriptions: the size of the downloaded configuration is shown before saving and in the subscription list after an import or refresh.
- Adding a subscription now shows the review and any security warning in the same sheet. Unsafe settings still require explicit confirmation before saving.

## 0.2.42

- Subscriptions: raised the download and parsing size limit from 4 MiB to 20 MiB, including for Clash / Mihomo YAML. The 512-server limit is unchanged.

## 0.2.41

- Server picker: each row shows the ping next to the radar, with the same geometry and spacing as the Servers tab, instead of the ping line under the name.

## 0.2.40

- Server picker (Networks, reserve, rules): opens on the subscription of the currently chosen server instead of the full list; "All" remains available in the filter.

## 0.2.39

- Servers: "Check" probes up to 16 servers at once with a 5 s budget each, instead of 4 at a time with 8 s per dead server — the list fills in seconds on long subscriptions and dead servers no longer hold the rest back. The background sweep after connecting runs 4 servers at a time instead of 2.

## 0.2.38

- Battery: the health probe backs off from 30 s to 60 / 120 / 300 s while the tunnel keeps answering (an idle modem can sleep again), and jumps back in as soon as app connections fail through the tunnel or the network changes. A failing server backs off 10 → 20 → 40 → 60 s instead of a flat 10 s, and a fail-open probes the main server 15 → 30 → 60 → 120 s instead of every 15 s.
- Battery: one health probe makes at most two bounded attempts instead of starting a new URL test every 150 ms for 8 seconds (dozens of overlapping TLS handshakes against a dead server).
- Battery: the 45-second wake alarm is armed only on firmware whose freezers need it (Transsion, Xiaomi, Huawei, Oppo, Vivo, Meizu, OnePlus); elsewhere it only kept the CPU awake.
- Battery: a system DNS question that just timed out or errored fails fast for 20 s instead of being re-sent with every app retry, and system lookups are capped at 8 per second.
- Diagnostics: `dumpsys activity service local.blackmamba.vpn/.TunnelService` also reports the health-cadence counters.

## 0.2.37

- The Recents exclusion from 0.2.36 now applies only on Transsion devices (TECNO, Infinix, itel — HiOS), where swiping the task away freezes the VPN process; on every other phone the app stays in Recents as usual, since swiping does not stop a foreground VPN service there.

## 0.2.36

- Fix: on HiOS (TECNO/Infinix/itel) the system hibernator froze the whole VPN process about 16 seconds after the app was swiped away from Recents — with a live tunnel, alarms and jobs proxied and ignored — so a network change in that state left the notification at "Connecting…" for minutes (observed: 198 s, until an unrelated system call thawed the process). The app no longer appears in Recents, so there is nothing to swipe; the VPN keeps running when the app is left with Home.

## 0.2.35

- Networks: the backup server is now chosen right on the Networks tab. Wi-Fi and cellular each get a card with two rows of the usual kind, Primary and Backup, with the same live ping and radar as everywhere else; the picker lists the server used by the other slot but does not allow choosing it (a backup equal to the main server used to silently mean "no backup"). The two backup rows are removed from Settings → Connection; a one-line note under the cards says when the backup takes over.

## 0.2.34

- Updates: the check on app open now follows the result of the previous one. No banner yet means a check runs at the next open; once the banner is showing it stays until the update is installed and nothing is requested, and the next open after installing checks again; a check that reported "you have the latest version" holds for two hours before the next one; a check that failed (network, GitHub) is retried at the next open. Before, any attempt — including a failed one — silenced the next opens for the throttle period, so a release published meanwhile stayed unnoticed. Opening the updates screen (or tapping the banner) always re-checks first, so if several releases were published while the banner was up, the download offers the newest of them. The check outcome is logged (`VezdehodUpdate`).

## 0.2.33

- Updates: the automatic check on app open is throttled to once per 2 minutes instead of 15, so a release published shortly after the previous check shows up at the next open; the 2 minutes only collapse rapid re-opens (at most 30 requests per hour per device), and no request is made while the banner is already showing.

## 0.2.32

- Home: the ping badge radar no longer pulses for the routine 30-second health probe of a healthy tunnel (it did since 0.2.29); it pulses only while connecting, retrying without a VPN, recovering, or when the probe decides on the reserve.

## 0.2.31

- Updates: once the banner is showing, the app stops re-checking until the update is installed; before that it only throttles to one request per 15 min.

## 0.2.30

- Updates: the check now runs on every app open (throttled to once per 15 minutes instead of once a day), so a published release shows up in the home banner right away; the banner also stays on the updates screen instead of hiding there.

## 0.2.29

- Home: the ping badge radar now also pulses while the service runs its own probe (after a network change, a switch to the reserve or back, a retry while there is no VPN) and while the tunnel is connecting, not only for a manual "Check".

## 0.2.28

- Fix: the selector probe bypasses routing, so the tunnel could stay "connected" for every app while each app connection died (observed on a POCO C65 for 18 minutes until an unrelated reload). A burst of failed connection setups on a "connected" tunnel now restarts the engine (at most three times per 10 minutes) and logs the event; after the third futile restart the home screen says apps cannot connect through the tunnel.
- Fix: DNS over TCP sent to the tunnel resolver (172.19.0.2:53) was routed into the tunnel instead of being hijacked, so the Android resolver's TCP fallback timed out. Every port-53 stream is now treated as DNS.
- Diagnostics: `adb shell dumpsys activity service local.blackmamba.vpn/.TunnelService` also reports the last probe, connection-setup failures per 30 s and the socket-owner lookup latency (the app-side TCP handshake waits for that binder call).

## 0.2.27

- Home: a thin tinted banner under the header announces an available update with an "Update" link, replacing the plain text line.

## 0.2.26

- Fix: the wake alarm no longer forced an extra health check on top of the regular 30 s one; the doubled probing made the failover flap between the primary and the reserve, and every switch interrupts all live connections. Returning to the primary now needs four consecutive healthy checks (~2 min), so a flapping primary cannot keep pulling the selector back and forth.

## 0.2.25

- Fix: OEM process freezers (HiOS USF and similar) paused the whole VPN process while it looked idle, so the notification stayed at "Connecting…" for minutes and every timer was stalled. A 45 s exact-alarm wake-up now keeps the process out of the idle set and forces a health check after each thaw; a connection deadline that fires late after a freeze restarts the connection instead of blaming the server.

## 0.2.24

- Fix: a wedged engine worker (a vendor VPN `establish()` stall after a Wi-Fi → cellular handover) froze the notification at "Connecting…" forever and blocked Stop. The watchdog now abandons the stuck thread, reports the error and keeps reconnect and stop working; `tunLock` is never held across system calls.
- Diagnostics: `adb shell dumpsys activity service local.blackmamba.vpn/.TunnelService` prints the service state and thread stacks; the watchdog logs stacks under the `VezdehodStop` tag.

## 0.2.23

Fixes.

## 0.2.22

Fixes.

## 0.2.21

- Check up to four servers at a time, show live progress, and queue extra checks requested during a batch.
- Improve app selection and editing for per-app routing rules, with optional Android-level VPN inclusion and exclusion.
- Show connection recovery progress, improve fallback handling, and make VPN shutdown more reliable.

## 0.2.20

- Use a native Android light theme for controls and dialogs, with distinct page, card, field and button surfaces.
- Improve text, error and selection contrast; show focused input fields and selected servers/apps clearly.
- Group Settings into Interface, VPN, Protection and App on a single compact screen; remove the duplicate Rules entry.
- Localize the new section headings in all 12 supported languages.

## 0.2.19

- Replace the system download queue with a bounded in-app APK download, fixing indefinite waiting while the VPN is enabled.
- Validate redirect destinations, file size and SHA-256 during download; preserve package, version and signing-certificate checks before installation.
- Fix browser TCP traffic with the system TUN stack on ARMv7 by retaining the app UID in the VPN on both architectures and protecting Xray outbound sockets individually.
- Clean up cancelled transfers and make interrupted downloads explicitly retryable.

## 0.2.18

- Add 32-bit ARMv7 support alongside ARM64, with compatible update selection.
- Fix Java runtime calls that failed on older Android versions when reading settings, writing runtime configurations or opening logs.
- Resolve system DNS through Android on the physical network with cancellation and bounded concurrency.
- Bound connection startup and make cancellation interrupt blocked native operations.
- Reduce concurrent probes on low-memory devices, coalesce network callbacks and apply a shared native memory budget.
- Add repeatable low-memory device tests for stalled connections, DNS fallback, HTTPS probes and UI compatibility.

## 0.2.17

- Add compact automatic/manual DNS settings under Connection, with optional backup, direct-route and bootstrap resolvers.
- Retain suitable subscription DNS, follow server selection, and use bounded same-route DNS fallback without restarting the VPN.
- Preserve manual settings and verify DNS on demand in an isolated engine.
- Fix stale cached proxy selection, isolate probe caches and avoid reconnecting for unchanged subscription refreshes.

## 0.2.16

- Subscription action menu with edit, sensitive URL copy, Android sharing, refresh, server list and deletion.
- Deletion lists affected assignments and offers a replacement server; changes are applied together. Removing the final servers clears assignments and disables linked rules after confirmation.
- Rebuilt sing-box and Xray with Go 1.27.4 and updated Go dependencies; native ELF segments support 16 KB pages.
- Explicit confirmation for unsafe imported TLS/transport settings; background refresh cannot silently approve them.
- Private runtime configuration permissions and cleanup after process restart.
- Compact Android notification permission controls and an in-app privacy summary.


## 0.2.15

- Add an Updates screen with manual and automatic update checks.
- Verify downloaded APK checksums, application identity, version, and signing certificate before installation.
- Use Android's download manager for progress, network constraints, and download retries.
- Keep installation under user control and preserve existing VPN settings.

## 0.2.14

- Verify connectivity through the selected server before reporting a connected state.
- Show a connection error and a server-selection action when connectivity checks fail.
- Prevent network callbacks from replacing a failed connection state with a false success state.

## 0.2.13

- Show protocol and transport details derived from actual server configurations.
- Preserve provider descriptions in the server list and network server picker.
