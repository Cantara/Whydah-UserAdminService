---
name: uas-application-cache-storage
description: Explains the staleness and sizing behavior of UAS's two application-identity caches — ApplicationCacheStorage's static, scheduler-refreshed Application list (used by all WhydahRoleCheckUtil authorization checks) and CredentialStore's two bounded LRU-via-LinkedHashMap maps (validated-token-id set, token-id→appId map) — and how a UIB-side application change (security flags, deletion) can take up to ~150 seconds, or never, to reach authorization decisions. Use when debugging "I changed the app's UAS access / admin flag in UIB but UAS still behaves like the old value", when touching ApplicationCacheStorage.java or CredentialStore.java, when changing OK_APPLICATION_TOKEN_SET_MAX_SIZE/OK_APPLICATION_TOKEN_ID_MAP_MAX_SIZE, or when writing a test that instantiates either class more than once in the same JVM.
---

# UAS application-identity caches: staleness and sizing

Two classes cache application identity/metadata, independently, with different
invalidation rules. Authorization in `WhydahRoleCheckUtil` depends on both.
Neither is cleared when the other's underlying data changes.

## `ApplicationCacheStorage` — full snapshot, refreshed on a timer only

`src/main/java/net/whydah/admin/ApplicationCacheStorage.java` holds
`public static List<Application> apps` — the full application list, as
returned by `UibApplicationsConnection.listAll(...)` and parsed with
`ApplicationMapper.fromJsonList(...)`.

Refresh triggers (`updateApplicationList()`, line 106) are **only**:
1. A background `ScheduledExecutorService` tick, every `SESSION_CHECK_INTERVAL`
   = 120 seconds (first run after 1 second, see constructor lines 38-52).
2. Lazily, inside `getApplication(applicationID)` (line 90), but **only when
   `apps.size()==0`** — i.e. only on a genuinely empty cache (first boot, or a
   previous refresh that produced nothing). If the list already has entries,
   stale entries inside it are never force-refreshed by a lookup; you always
   get whatever the last successful scheduled tick put there.

There is no change-driven invalidation at all. `ApplicationService` (via
`UibApplicationConnection.createApplication/updateApplication/deleteApplication`)
calls `UibApplicationsConnection.clearCache()` on every write — but that only
clears `UibApplicationsConnection`'s own 30s raw-JSON cache (see
`uas-uib-connection-command-pattern`). Nothing calls into
`ApplicationCacheStorage` to clear or re-pull `apps`. **A security-flag change
made through UAS's own `PUT /application/{id}` endpoint is invisible to
`WhydahRoleCheckUtil.isUASAccessGranted`/`isInternalWhydahAdminApp`/`isUAWA`
for up to the next scheduled tick (~120s), even though the exact same change
is immediately visible to anything calling `UibApplicationsConnection.listAll`
directly.** Worst case (a write happens right after a tick refreshed the
30s-cached JSON) the combined staleness is close to 120s + 30s ≈ 150s.

If a write fails to reach UIB cleanly, or `listAll` throws `AppException`
during a scheduled tick, `updateApplicationList()` catches it, logs/prints a
stack trace, and leaves `apps` exactly as it was — the previous snapshot keeps
being served indefinitely, silently, until a tick succeeds.

### `apps` and the scheduler are `static`, but the constructor isn't a no-op

`scheduler` is also `static`, and guarded by `if (scheduler==null)` in the
constructor (line 38) — only the **first** `ApplicationCacheStorage` ever
constructed in the JVM starts the refresh loop, and that loop's closure
captures *that first instance's* `uibApplicationsConnection`/`credentialStore`
forever. In production there's one instance (constructed inside
`WhydahRoleCheckUtil`'s `@Component` constructor, line 44, so one per Spring
context). In a test that builds a second `WhydahRoleCheckUtil` — or a second
Spring context — in the same JVM, the second `ApplicationCacheStorage` will
skip starting its own scheduler, and the shared static `apps` list keeps being
driven by the *original* connections/mocks, not the new instance's. If a test
around this class behaves as though its own mock `UibApplicationsConnection`
is never called, this is why — check whether it's really the first instance
constructed in that JVM run.

Also note `apps` is a `public static` field, not encapsulated behind the
class's methods — `WhydahRoleCheckUtil` reads it directly (e.g.
`appStore.apps.size() > 0` in several log-message ternaries) and anything else
in the same package/JVM could mutate it directly, bypassing
`updateApplicationList()` entirely.

## `CredentialStore` — two bounded LRU caches, no TTL at all

`src/main/java/net/whydah/admin/CredentialStore.java` keeps two **separate**,
`static`, `Collections.synchronizedMap`-wrapped `LinkedHashMap`s:

| Field | Max size | Keyed by | Value | Used by |
|---|---|---|---|---|
| `okApplicationTokenSet` | `OK_APPLICATION_TOKEN_SET_MAX_SIZE` = 30 | applicationTokenId | `""` (set, not a real value) | `isValidApplicationSession` |
| `okApplicationIDMap` | `OK_APPLICATION_TOKEN_ID_MAP_MAX_SIZE` = 50 | applicationTokenId | resolved appId | `getApplicationID` |

Both maps are sized by **count of entries**, not by time — once an entry is
cached, it stays valid **forever** until evicted for space, regardless of
whether the underlying app token is later revoked at STS or the app's
registration changes. With only 30/50 slots shared across every distinct
caller application token UAS has ever seen traffic from, high app-token
cardinality is what actually bounds staleness here — not any expiry logic.

### The LRU-ness is manual, not `LinkedHashMap`'s built-in access order

Both maps are constructed with the plain `new LinkedHashMap<String,String>(){ ... }`
(no `accessOrder=true` 3-arg constructor), so by default `LinkedHashMap`
iterates/evicts in **insertion order**, not access order.
`removeEldestEntry` alone would give pure FIFO eviction regardless of how
often a key is re-validated. The code compensates manually, in both
`isValidApplicationSession` (lines 190-194) and `getApplicationID`
(lines 218-222), with the same pattern:

```java
String appId = okApplicationIDMap.remove(callerApplicationTokenId); // remove to re-insert at the end
if (appId != null) {
    okApplicationIDMap.put(callerApplicationTokenId, appId); // now most-recently-used
    return appId;
}
```

If this remove-then-put dance is ever "cleaned up" to a plain `get(...)`
(e.g. during a refactor that assumes `accessOrder=true` is already in effect),
the maps silently revert to FIFO-by-first-seen eviction instead of
LRU-by-last-used — a frequently-used app token could get evicted while a
long-idle one that happened to be inserted more recently stays cached. Don't
simplify this without also adding the 3-arg `LinkedHashMap(16, 0.75f, true)`
constructor, or you change eviction semantics.

### Two logically overlapping token→appId caches exist in the codebase

`ApplicationCacheStorage` used to keep its own
`apptopkenId_appId_Map` (token→appId); it's now entirely commented out (lines
31, 58-70, 75-86) and delegates to `credentialStore.getApplicationID(...)`
instead — i.e. `okApplicationIDMap` above is the only live token→appId cache
today. If you're reading old comments/TODOs in `ApplicationCacheStorage` and
wondering whether there's a second cache to keep in sync, there isn't; that
code path is dead.

## Practical implications

- **Debugging "I flipped `isWhydahUASAccess`/`isWhydahAdmin` in UIB (or via
  UAS's own PUT) and it didn't take effect"**: check how long ago the change
  happened. Under ~150s and it may simply not have ticked yet — don't treat it
  as a bug before that window passes. Over that and it's still wrong, look at
  whether a scheduled `updateApplicationList()` tick is throwing (stack traces
  go to stdout via `ex.printStackTrace()` *and* `log.error`, not only the
  logger, so check raw console output too).
- **Debugging "a revoked/deleted application token still authorizes"**: check
  `okApplicationTokenSet`/`okApplicationIDMap` — there is no revocation path
  for these at all short of LRU eviction. A low-traffic deployment with few
  distinct caller apps can keep a revoked token's cache entry alive
  indefinitely.
- **Adding a new application-metadata field that authorization should react
  to quickly**: it inherits the ~120s (or longer, or never-until-restart-if-
  always-non-empty) staleness of `ApplicationCacheStorage.apps` by default.
  There is no hook to force-refresh on demand — the only way to get a faster
  refresh today is to shrink `SESSION_CHECK_INTERVAL`, which affects every
  consumer of the cache, not just your field.
- **Writing tests**: don't instantiate `ApplicationCacheStorage` (directly or
  via a second `WhydahRoleCheckUtil`) more than once per JVM run and expect
  each instance's refresh loop to use its own collaborators — only the first
  one's scheduler survives for the life of the JVM.
