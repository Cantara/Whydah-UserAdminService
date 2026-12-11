---
name: uas-authorization-tiers
description: Explains the three authorization tiers checked by WhydahRoleCheckUtil (internal isWhydahAdmin, 3rd-party isWhydahUASAccess + WhydahUserAdmin role, and the hardcoded UAWA app id) and how they are actually wired into the service classes — including the cases where callers skip the full chain or add an extra filter on top of it. Use this when touching WhydahRoleCheckUtil.java itself, when adding a new endpoint/method to UserService, UsersService, ApplicationService or ApplicationsService that needs an authorization check, or when debugging why a 3rd-party app token can or can't do something in UAS.
---

# UAS authorization tiers (WhydahRoleCheckUtil)

All authorization logic lives in one class: `src/main/java/net/whydah/admin/WhydahRoleCheckUtil.java`.
It is `@Component`-injected into `UserService`, `UsersService`, `ApplicationService` and
`ApplicationsService` as `adminChecker`. There are three independent checks, and they are
**not** layered into one "authorization level" — each caller picks which one(s) it wants.

## Tier 1 — internal Whydah admin app (trumps everything)

`isInternalWhydahAdminApp(applicationTokenId)` (line ~228) looks up the `Application` for the
token via `appStore.getApplicationByAppTokenId(...)` and returns
`app.getSecurity().isWhydahAdmin()`.

`authorise(appTokenId, userTokenId)` (line 51) and `authorise(appTokenId)` (line 97) both check
this *first*. If true, the call returns `true` immediately — no user-role lookup happens at all,
and no 3rd-party check happens. The comment in the code is literal: `//trump all if not a third
party app`. This means an app flagged `isWhydahAdmin=true` is authorized as itself, with no
regard for which user is logged in.

## Tier 2 — 3rd-party app with UAS access + WhydahUserAdmin role

If tier 1 fails, `authorise(appTokenId, userTokenId)` checks `isUASAccessGranted(appTokenId)`
(line 144: `app.getSecurity().isWhydahUASAccess()`, or `true` automatically if the app IS this
UAS instance itself — `appId.equals(credentialStore.getMyApplicationID())`). If that passes, it
*additionally* requires `hasUASAccessAdminRole(appTokenId, userTokenId)` (line 184), which fetches
the user's roles from UIB (`uibUserConnection.getRolesAsJson(...)`) and checks for the exact role
`WhydahUserAdmin` via `WhydahUtil.getWhydahUserAdminRole()` — comment: `2212,
Whydah-UserAdminService, Whydah, WhydahUserAdmin, 1`. **Both** conditions are required for the
two-arg `authorise`; only `isUASAccessGranted` is required for the single-arg `authorise`
(no user role check — used by endpoints that don't carry a user token, e.g.
`ApplicationsService.listAll`/`findApplications(appTokenId)`).

Gotcha: there's a `systest` escape hatch inside `hasUASAccessAdminRole` (line 189) —
`if (userToken.getUserName().equals("systest")) return true;` — marked `//TODO ... FIX ME`.
Any user literally named `systest` bypasses the role check entirely.

## Tier 3 — UAWA (hardcoded app id 2219)

`isUAWA(applicationTokenId)` (line 255) is a *separate, narrower* check: it requires
`app.getSecurity().isWhydahAdmin() == true` **and** `app.getId().equals(uaswa)` where `uaswa`
defaults to the literal `"2219"` (field declared line 32, overridable via Spring property
`${uaswa:2219}` in the constructor, lines 35-48 — note the constructor param is spelled
`uaswaId`/`uaswa`, i.e. "UAS write access", not "UAWA"; the skill/task name UAWA refers to the
same thing).

**Important: `isUAWA` is never called from `authorise()`.** It's not part of the general
authorization chain at all. Its only caller in the codebase is
`ApplicationService.validateApplicationJson(appTokenId, appJson)`
(`src/main/java/net/whydah/admin/application/ApplicationService.java` line ~144):

```java
public String validateApplicationJson(String applicationTokenId, String appJson){
    if (adminChecker.isUAWA(applicationTokenId)) {
        return appJson;
    }
    Application app = ApplicationMapper.fromJson(appJson);
    app.getSecurity().setWhydahAdmin(false);
    return ApplicationMapper.toJson(app);
}
```

So UAWA is a privilege-escalation gate, not a general access gate: only app id 2219 (with
`isWhydahAdmin=true` on itself) is allowed to submit an application-create/update payload that
sets another app's `security.whydahAdmin=true`. Every other caller gets that field silently
forced to `false` before the JSON reaches UIB. If you're debugging "why does my app always come
back with `whydahAdmin: false` after a PUT", this is why — it's not a round-trip bug, it's
intentional stripping based on the *caller's* app id, not the payload's.

## Service-layer wiring is inconsistent — check before assuming

The three tiers above are what `WhydahRoleCheckUtil` *offers*. Each service class decides for
itself how much of it to use, and they don't all agree:

- **`UserService`** (`src/main/java/net/whydah/admin/user/UserService.java`) consistently calls
  the full `adminChecker.authorise(appTokenId, userTokenId)` (or the single-arg form where no
  user token is available) before every operation.
- **`ApplicationsService`** (`.../applications/ApplicationsService.java`) calls `authorise(...)`
  to gate access, but then *also* calls `isInternalWhydahAdminApp(appTokenId)` a second time
  (lines ~41, 61, 79) to decide whether to additionally run the result through
  `ApplicationMapper.toSafeJson(...)`. A 3rd-party app that passes tier 2 still gets a filtered
  (safe) view of applications — tier 1 internal admins get the unfiltered one. Don't assume
  "authorise() returned true" means "full data visibility."
- **`UsersService`** (`.../users/UsersService.java`, `hasAccess(...)`, line ~199) is the outlier:
  it does **not** call `adminChecker.authorise(...)` at all. The real `authorise()` call is
  commented out (`//return adminChecker.authorise(applicationTokenId, userTokenId);`) with a
  2017-03-03 `HUY` comment explaining the change, and `hasAccess` instead calls only
  `adminChecker.isUASAccessGranted(applicationTokenId)` directly — skipping both the
  `isInternalWhydahAdminApp` short-circuit and the `WhydahUserAdmin` role check entirely. This
  governs `findUsers`, `searchUsers` (both overloads), `exportUsers`, `getDuplicateUsers` and
  `checkExist`. If you're asked "why can a 3rd-party app search users without having the
  `WhydahUserAdmin` role", this method is the answer — it's deliberate (per the comment, to
  avoid leaking user info while still letting integrated apps query), but it means tier 2 here is
  weaker than tier 2 everywhere else in the codebase.

## Practical checklist when adding a new authorization check

1. Decide whether the new endpoint needs tiers 1+2 together (`authorise(appTokenId,
   userTokenId)`), tier 1+2-without-role (`authorise(appTokenId)`), or a bespoke subset — don't
   assume `authorise()` is the only option, since two of the four service classes already deviate
   from it.
2. If the operation grants/changes `isWhydahAdmin` on an *Application* record, use `isUAWA`, not
   `authorise`/`isInternalWhydahAdminApp` — those answer "is the caller privileged", not "is the
   caller allowed to mint new privileged apps."
3. Every `authorise`/`isUASAccessGranted`/`isInternalWhydahAdminApp` failure path should call
   `reportThreat(...)` (as all current ones do) so the threat signal pipeline sees it — don't add
   a silent `return false`.
