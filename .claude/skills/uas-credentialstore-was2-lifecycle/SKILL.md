---
name: uas-credentialstore-was2-lifecycle
description: Covers net.whydah.admin.CredentialStore's static WhydahApplicationSession2Singleton (lazy init, DEV-mode mock-session retry) and the specific bug where several of its public methods treat "no active session" as valid instead of failing closed. Use this when debugging why UAS SecurityFilter lets requests through with no real STS session, when touching CredentialStore.initialize()/getWas()/hasValidApplicationSession(), or when deciding whether IAM_MODE=DEV is safe to leave set somewhere.
---

# CredentialStore's WhydahApplicationSession2 lifecycle

`src/main/java/net/whydah/admin/CredentialStore.java` wraps the SDK's
`net.whydah.sso.session.WhydahApplicationSession2` in its own static
nested singleton, `WhydahApplicationSession2Singleton` (lines 31-89). This is
UAS's *own* process-wide handle to its application session with STS — not the
SDK-consumer pattern covered by the whydah-sdk-development skill.

## Lazy init path

- `CredentialStore`'s `@Autowired` constructor (line 129) never calls
  `WhydahApplicationSession2.getInstance(...)` itself. It only builds a
  `WAS2Configuration(stsUri, uasUri, uasApplicationCredential)` from the
  injected `@Value` properties and stores it in the static
  `AtomicReference<WAS2Configuration> was2ConfigurationRef` (line 103).
- The actual SDK call happens on first use, inside
  `WhydahApplicationSession2Singleton.getSession()` (line 82), which calls
  `initialize(was2ConfigurationRef.get())` only if `initialized` is still
  `false`. `initialize()` is `static synchronized`, so concurrent first
  callers serialize on the class, not on a `CredentialStore` instance.
- Every public accessor (`getUserAdminServiceTokenId`,
  `hasValidApplicationSession`, `isValidApplicationSession`,
  `getApplicationID`, `getSTS`, `getUAS`, `getDefcon`,
  `hasApplicationMetaData`) goes through `getWas()` → `getSession()`, so the
  very first call into any of them — from any thread, e.g. the first inbound
  request — is what triggers the real STS logon, not application startup.

## The "retry-with-mock-session" path is reachable, but not for the reason you'd expect

`initialize()` (line 36) only falls into its `catch (Exception e)` /
`createMockSession()` branch (line 53-57) when `was2Conf == null` is true, or
when something inside `ApplicationCredential`/`WhydahApplicationSession2.getInstance`
throws synchronously. In practice that second case almost never happens:

- `WhydahApplicationSession2.getInstance(sts, uas, cred)` delegates to the SDK's
  `DefaultWhydahApplicationSessionSingleton`, whose constructor
  (`DefaultWhydahApplicationSession`, see
  `Whydah-Java-SDK/src/main/java/net/whydah/sso/session/DefaultWhydahApplicationSession.java`
  lines 189-210) calls `logOnApp()` synchronously, but `logOnApp()`
  (line 529) wraps the whole STS call in `catch (Exception ex) { log.error(...) }`
  and just returns `false` on failure. A down/unreachable STS does **not**
  make `getInstance(...)` throw — it silently returns a live session object
  with no active application token, and a background renew task keeps retrying.
- So the realistic trigger for `createMockSession()` is a DI/config ordering
  bug (the `@Value` properties weren't set yet, so `was2ConfigurationRef` is
  still null), not an STS/UAS outage.
- `createMockSession()`'s "retry" (line 61-80) is misleadingly named: when it
  runs, it is actually the *first* call to `WhydahApplicationSession2.getInstance(...)`
  in the whole JVM — the earlier call in `initialize()` threw before ever
  reaching the SDK, from the explicit `was2Conf == null` check. So it isn't
  racing a poisoned singleton.
- The `System.setProperty("sts.url", ...)` / `System.setProperty("uas.url", ...)`
  calls at lines 69-70 are dead code: nothing in `Whydah-Java-SDK` reads a
  `sts.url`/`uas.url` system property (grep the SDK — no hits). The actual
  values used come only from the `conf.stsUri`/`conf.uasUri` fields passed
  directly into `getInstance(...)` on the next line.
- If `createMockSession` has no `WAS2Configuration` at all, it falls back to
  hardcoded `http://localhost:9998/tokenservice` /
  `http://localhost:9992/useradminservice` with `ApplicationCredential("test","test","test")`
  (lines 62-66) — a session object that will exist but never successfully log
  on against anything real.

**Caveat on the SDK side:** the SDK's own singleton
(`DefaultWhydahApplicationSessionSingleton.Holder`, in the SDK repo) uses the
classic "Bill Pugh" holder idiom — its static initializer builds the instance
exactly once per classloader. If that static initializer *did* ever throw
(it currently can't, per above, because `logOnApp` swallows its own
exceptions), the JVM wraps it in `ExceptionInInitializerError` — an `Error`,
not an `Exception` — which `CredentialStore`'s `catch (Exception e)` blocks
would **not** catch, and the `Holder` class would be permanently poisoned
(`NoClassDefFoundError` on every later reference, for the life of the
classloader). Worth re-checking if `DefaultWhydahApplicationSession`'s
constructor is ever changed to let something throw synchronously — the
mock-session retry would then stop working silently.

## The real silent-degradation bug: "" is not null

`WhydahApplicationSession.getActiveApplicationTokenId()` in the SDK
(`DefaultWhydahApplicationSession.java` line 354-364) returns `""` — never
`null` — when there is no active `ApplicationToken`:

```java
public String getActiveApplicationTokenId() {
    ...
    ApplicationToken applicationToken = applicationTokenRef.get();
    if (applicationToken == null) {
        return "";
    }
    return applicationToken.getApplicationTokenId();
}
```

`CredentialStore.hasValidApplicationSession()` (line 174) checks:

```java
return was.getActiveApplicationTokenId() != null;
```

Since the SDK never returns `null` here, **this check is always true** as
long as `getWas()` returns a non-null session — regardless of whether UAS
actually has a live, logged-on application token with STS. This is not a
DEV-mode-only issue; it runs in every `IAM_MODE`.

This matters because `hasValidApplicationSession()` gates real traffic:
`SecurityFilter.authenticateAndAuthorizeRequest()`
(`src/main/java/net/whydah/admin/security/SecurityFilter.java` line 82) calls
it right after confirming `credentialStore.getWas() != null`, and returns
`503` only if it's `false` — which, per the bug above, it never is once a
session object exists. In other words: once `WhydahApplicationSession2Singleton`
has produced *any* session object (even the `localhost:9998` mock from
`createMockSession`, or a real session that logged on once and then lost its
token), `SecurityFilter` treats UAS's own application session as valid and
moves on to checking the *caller's* token — it never actually re-detects "UAS
itself has no working session with STS" after the initial `getWas() == null`
check.

## Other DEV-mode fallbacks that return fake-but-plausible values

Several methods explicitly special-case `IAM_MODE=DEV`
(`System.getProperty(ApplicationMode.IAM_MODE_KEY)`, read directly — not via
`ApplicationMode.getApplicationMode()`, which would also accept the env var
and would `System.exit()` if `IAM_MODE` were unset or invalid; `CredentialStore`
deliberately avoids that and defaults to "not DEV" when the property is
missing):

| Method | Non-DEV failure | DEV failure |
|---|---|---|
| `getUserAdminServiceTokenId()` | returns `"error-token"` on exception | returns `"dev-token-id"` when `getWas()==null` |
| `hasValidApplicationSession()` | returns `false` on exception | returns `true` when `getWas()==null` or on exception |
| `isValidApplicationSession(...)` | returns `false` on exception | returns `true` when `getWas()==null` or on exception |
| `getApplicationID(callerTokenId)` | returns `null` on missing token/exception | returns `"test-app-id"` |
| `hasApplicationMetaData()` | returns `false` on exception | returns `true` on exception |

All of these are fail-open only under `IAM_MODE=DEV`; the design intent looks
sound (PROD fails closed). The risk is entirely operational: `IAM_MODE` is a
JVM system property here (see `src/main/service/conf/wrapper.conf` line 31:
`wrapper.java.additional.1=-DIAM_MODE=PROD`), set per-environment via a
`-D` flag — if any shared/staging environment is launched with a leftover
`-DIAM_MODE=DEV` (e.g. copied from a local run config), every one of the
fallbacks above goes fail-open at once, on top of the always-true
`hasValidApplicationSession()` bug that doesn't even need DEV mode.

## Where to look when debugging this

- `CredentialStore.getWas()` is the single chokepoint — log around it rather
  than the individual accessors.
- `WhydahApplicationSession2Singleton.initialized` only flips `true` once;
  there is no way to force a re-init short of restarting the process (no
  reset/evict method exists on the singleton).
- If `SecurityFilter` is letting requests through unexpectedly, check
  `credentialStore.getWas().getActiveApplicationTokenId()` directly — an
  empty string there (not null) is the smoking gun for the bug above, and
  means UAS's own app session with STS is not actually live even though
  `hasValidApplicationSession()` said yes.
