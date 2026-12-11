---
name: uas-valuereporter-slack-integration
description: Covers the two ValueReporter reporting threads (ObservedActivityDistributer, HttpObservationDistributer) started in MainWithJetty.main() and the SlackNotificationFacade startup/exception-notification wiring used across MainWithJetty, SecurityFilter, GenericExceptionMapper, NotFoundExceptionMapper and MsGraphMailSender. Use when debugging why ValueReporter metrics aren't showing up, why a thread named "valuereporter-activity"/"valuereporter-http" won't die on shutdown, why Slack alerts are missing/duplicated/mis-environmented, or when touching valuereporter.*/slack.* properties or any `com.exoreaction.notification.SlackNotificationFacade` call site.
---

# UAS ValueReporter threads + SlackNotificationFacade wiring

Two unrelated cross-cutting libraries, both wired almost entirely from
`MainWithJetty.java`, both easy to confuse because they're declared back-to-back
(`src/main/java/net/whydah/admin/MainWithJetty.java:21-24`):

```java
import org.valuereporter.client.activity.ObservedActivityDistributer;
import org.valuereporter.client.http.HttpObservationDistributer;
import com.exoreaction.notification.SlackNotificationFacade;
```

## ValueReporter: two bare `Thread`s started in `main()`, never stopped

`main()` (lines 128–149) reads config via Spring `Environment` with a manual
fallback to the classpath `useradminservice.properties` if the Spring key is
absent, then starts two threads:

```java
new Thread(
    ObservedActivityDistributer.getInstance(reporterHost, reporterPort, appName, cacheSize, forwardInterval),
    "valuereporter-activity"
).start();
new Thread(
    new HttpObservationDistributer(reporterHost, reporterPort, appName),
    "valuereporter-http"
).start();
```

Both classes come from the external `org.valuereporter:valuereporter-agent:1.10.22`
dependency (declared `pom.xml:476-485`, with `org.slf4j`/`ch.qos.logback` excluded so
UAS's own logging bindings win) and both extend the abstract
`org.valuereporter.client.ObservationDistributer implements Runnable`. Key facts
confirmed from the jar's bytecode (no source available in this repo):

- `ObservationDistributer` has **no `stop()`/`shutdown()`/interrupt hook at all** —
  just `run()`, `updateNextForwardAt()`, `waitedLongEnough()` and the abstract
  `updateObservation(Observation)`. There is no supported way to stop these threads
  short of killing the JVM.
- `MainWithJetty` never calls `Thread#setDaemon(true)` on either thread, and
  `MainWithJetty.stop()` (line 200-203) only calls `server.stop()` and
  `SlackNotificationFacade.shutdown()` — it does **not** touch either reporter
  thread. So a clean Jetty shutdown does not stop ValueReporter reporting; only
  process exit does.
- `ObservedActivityDistributer.getInstance(host, port, appName, cacheSize, forwardInterval)`
  is a **singleton accessor** (also has a no-arg `getInstance()` overload) — calling
  it again anywhere else in the codebase with different args is a no-op for config,
  it just returns the already-constructed singleton.
- `HttpObservationDistributer` has **no singleton/`getInstance`** — `main()`
  constructs it directly with `new`. If this constructor is ever called a second
  time (e.g. in a test, or a future refactor), you get a second independent
  "valuereporter-http" reporter thread with its own observation queue.

### Config knobs and a shipped-value mismatch worth knowing

From `useradminservice.properties:26-31`:

```
valuereporter.host=localhost
valuereporter.port=4901
valuereporter.activity.batchsize=500
valuereporter.activity.postintervalms=10000
```

`applicationname` (used as the ValueReporter `appName`, same property UAS uses
everywhere else) is `Whydah-UserAdminService` (`useradminservice.properties:20`).

`MainWithJetty.main()` reads these through `env.getProperty(key, fallbackProps.getProperty(key, "<literal>"))`
— i.e. it tries the Spring `Environment` first, then re-parses the *same*
classpath file into a separate `Properties` object as a second fallback, then
finally a hardcoded literal. The hardcoded literals in code
(`cacheSize` default `"50"`, line 139) don't match what's actually shipped in the
properties file (`500`) — harmless today since the file always wins, but if
someone ever deletes/renames `valuereporter.activity.batchsize` from the
properties file expecting the "default" to be 500, they'll silently get 50
instead.

## SlackNotificationFacade: static façade, five call sites

`com.exoreaction:slack-notification-library:1.0.17` (`pom.xml:48`, dependency
block `pom.xml:407-428`, same slf4j/logback/log4j exclusion pattern). The class is
`public final` with only static methods — no instance is ever held anywhere in
UAS.

### Lifecycle — initialize happens *after* Jetty is already listening

`MainWithJetty.start()` (lines 178-198) calls `server.start()` first, reads back
the *actual* bound port via `getPortNumber()`, and only then does:

```java
String appMode = ApplicationMode.DEV.equalsIgnoreCase(
        System.getProperty(ApplicationMode.IAM_MODE_KEY, "")) ? "DEV" : "PROD";

SlackNotificationFacade.initialize("UAS", appMode);
SlackNotificationFacade.notifyStartupSuccess(localPort, CONTEXT_PATH, IMPLEMENTATION_VERSION);
```

`ApplicationMode` (`net.whydah.sso.config.ApplicationMode`, from the
`Whydah-Admin-SDK` dependency, `pom.xml:28,449` pins `3.1.8`) defines
`IAM_MODE_KEY = "IAM_MODE"` and `DEV = "DEV"`. The check above reads
**`System.getProperty`, not an environment variable** — `ApplicationMode`'s own
`getApplicationMode()` helper checks `System.getenv` first and falls back to
`System.getProperty`, but `MainWithJetty` doesn't call that helper; it rolls its
own check against the property only. **If a deployment sets `IAM_MODE` as an OS
env var (the common ops convention) rather than a `-DIAM_MODE=DEV` JVM arg, this
check silently resolves to `"PROD"`** — Slack alerts will be tagged/routed as
production even in a dev/test deployment. Any value other than exactly `"DEV"`
(case-insensitive) also collapses to `"PROD"` — there's no `TEST`/`TEST_LOCALHOST`
distinction here even though `ApplicationMode` defines those constants.

Note `initialize("UAS", appMode)` uses the service name literal `"UAS"`, not
`appName`/`applicationname` — this is a different, shorter identifier than what
ValueReporter uses for the same service.

The repo root ships a `slack.properties` template (disabled by default:
`slack.enabled=false`, placeholder token/channel values, `slack.state.directory=./logs`,
`slack.state.persist=true`) — this is **not read directly by the
`initialize(String, String)` two-arg overload called in code**; that overload's
actual property-loading path is internal to the library (the facade also exposes
`initialize(Properties,...)`/`initialize(SlackConfig,...)`/`SlackConfig.builder()`/
`SlackConfigBuilder.fromPropertiesFile(Path)` overloads that UAS doesn't use).
Treat `slack.properties` as an ops-side config template to be placed wherever the
library expects it at the target deployment, not as something `MainWithJetty`
wires up explicitly — don't assume editing this file alone changes behavior
without checking where the running process actually points the library.

### The four other call sites don't behave consistently with each other

All four assume `SlackNotificationFacade.initialize(...)` already ran during
Jetty startup (true in production, **false** in any unit test that exercises
these classes directly without going through `MainWithJetty`):

- **`SecurityFilter.java:202`** — inside a catch-all around the UIB application
  lookup (`log.error("Unable to lookup application in UIB", e)` at line 201,
  immediately followed by `SlackNotificationFacade.handleException(e)`). Uses the
  bare single-`Throwable` overload — no component label, no context map, and
  **no `isAvailable()` guard**.
- **`GenericExceptionMapper.java:29`** — the catch-all JAX-RS `ExceptionMapper<Throwable>`
  calls `SlackNotificationFacade.handleException(ex)` **unconditionally**, before
  building the error response. Every single uncaught exception in the service —
  including ones that are really client errors mapped to a `WebApplicationException`
  with a 4xx status via `setHttpStatus` — fires a Slack notification. There's no
  `isAvailable()` check here at all, unlike the other three sites.
- **`NotFoundExceptionMapper.java`** — the one site that filters noise: it checks
  `SlackNotificationFacade.isAvailable()` (line 49) and skips notification entirely
  for paths matching a hardcoded comma-list (`favicon.ico`, `robots.txt`,
  `.well-known/`, `apple-touch-icon`, `fonts/`, `css/`, `js/`, etc. — built in
  `getIgnoredResources()`, line ~178) checked via contains/startsWith/endsWith
  against the lower-cased path. Only non-ignored 404s reach
  `handleExceptionAsWarning(ex, "NotFoundExceptionMapper", "Resource not found: " + requestedPath, context)`
  with a context map of `requestedPath`/`method`.
- **`MsGraphMailSender.notifyMailFailure(...)`** (lines 40-64) — the most
  defensive site: it wraps the *Slack call itself* in its own try/catch so a
  broken Slack integration can never break mail sending, builds a richer context
  map (operation, subject, masked recipients, fromAddress, tenantId, clientId,
  failureType, failureDetail, timestamp), and picks between
  `handleExceptionAsWarning(cause, "MsGraphMailSender", message, context)` when
  there's a `Throwable` cause vs. `sendAlarm(message, context)` when there isn't
  (the non-2xx-HTTP-status failure path has no exception to pass).

If you're asked "why didn't X show up in Slack" or "why is Slack noisy", check
which of these four shapes the call site uses — the inconsistency (guarded vs.
unguarded, labeled vs. unlabeled, filtered vs. unfiltered) is real and not a bug
in any one of them individually, just divergent evolution across four unrelated
call sites.

## Shutdown asymmetry

`SlackNotificationFacade.shutdown()` is called from `MainWithJetty.stop()`
(line 202) — but nothing in this codebase registers a JVM shutdown hook that
calls `stop()`; it's invoked by whatever external process lifecycle (service
wrapper / container orchestration) holds the `MainWithJetty` instance. If UAS is
ever killed with `SIGKILL` or via a wrapper that doesn't call `.stop()`,
`SlackNotificationFacade.shutdown()` never runs, and — as noted above — the two
ValueReporter threads never get a stop signal either way since nothing calls one
on them.
