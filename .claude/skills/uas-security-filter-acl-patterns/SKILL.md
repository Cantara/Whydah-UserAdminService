---
name: uas-security-filter-acl-patterns
description: Covers SecurityFilter.java in Whydah-UserAdminService — its regex-based per-path ACL that decides which paths skip userTokenId validation, the path-element parsing it relies on, and the default-deny fallback. Use when adding, moving, or reviewing a UAS JAX-RS endpoint and you need to know whether/how to register its path in the ACL, or when debugging an endpoint that unexpectedly returns 401 despite a valid application/user token.
---

# SecurityFilter's regex ACL in UAS

`src/main/java/net/whydah/admin/security/SecurityFilter.java` is a `jakarta.servlet.Filter`
(not JAX-RS) that runs in front of every UAS request. It only checks *authentication shape*
(is there a valid applicationTokenId, and does this path need a valid userTokenId too) — it
does not check business roles. That's `WhydahRoleCheckUtil` (separate file, separate concern).
The one *authorization* exception SecurityFilter does make is the hardcoded
`WhydahUserAdmin` role bypass described below.

## Request flow (`authenticateAndAuthorizeRequest`, line ~61)

1. `pathInfo == null` or `"/"` → 404.
2. `/health` → always passes, no auth at all.
3. If `credentialStore.getWas()` is null, or `!hasValidApplicationSession()` → 503 (UAS's own
   session with STS isn't up yet — not the caller's fault, don't treat as 401).
4. `callerApplicationTokenId` = path segment 1 (`findPathElement(pathInfo, 1)`, see below).
5. Resolve `appId` from that token via `credentialStore.getApplicationID(...)`.
   - `null` → 401 (unknown/invalid applicationTokenId).
   - `appId == credentialStore.getMyApplicationID()` → UAS calling itself, pass.
   - `appId == stsAppId` (defaults to `"2211"` if not configured) → validated via
     `CommandValidateApplicationTokenId` instead of the normal session check.
   - otherwise → `credentialStore.isValidApplicationSession(...)` must be true, else 401.
6. `usertokenId` = path segment 2 (`findPathElement(pathInfo, 2)`).
7. Strip the applicationTokenId segment off the path, then test the remainder against
   `patternsWithoutUserTokenId` (the ACL — see below). Any match → pass, **no userTokenId
   check at all**, regardless of whether one is present in the URL.
8. If no pattern matched: if `usertokenId` is non-null and `UserTokenId.isValid(...)`,
   validate it via `CommandValidateUserTokenId`. If that fails → 401. If it succeeds, there's
   a second gate: the caller must additionally hold the `WhydahUserAdmin` role
   (`WhydahUtil.getWhydahUserAdminRole()` — appId `2212`, org `Whydah`, role value `"1"`,
   checked by fetching the user token XML and calling
   `UserXpathHelper.hasRoleFromUserToken(...)`). No admin role → 401, even with a perfectly
   valid userTokenId.
9. **Default-deny fallback**: if nothing above matched or returned, you fall through to
   `log.warn("SecurityFilter - fallback... unhandled ACL")` → 401.

## The ACL itself (`patternsWithoutUserTokenId`, line ~158)

This is a flat `String[]` of regexes, tested in order with `Pattern.matcher(path).matches()`
(whole-string match, not `find()`) against `path` — the pathInfo with the leading `/` and the
applicationTokenId segment already stripped. Current entries (2026-12, post `pwResetAuthPattern`
fix for optional `/newpassword/{token}` suffix):

```
/application/auth                                  applicationAuthPattern
/auth/logon/user                                    userLogonPattern
/createandlogon                                      userThirdParySignupPattern
/auth/password/reset/username/[^/]+(/.*)?           pwResetAuthPattern
/user/[^/]+/(reset|change)_password                 pwPattern
/authenticate/user(|/.*)                             userAuthPattern
/signup                                              userSignupPattern
/applications                                        listApplicationsPattern
/hasUASAccess                                        hasUASAccess
/send_scheduled_email                                send_scheduled_email
/user/[^/]+/password_login_enabled                   userPWEnabeled
/user/[^/]+/[^/]+/thirdparty_login_enabled           userThirdPartyLoginEnabled
/applications/find/[^/]+                             findApplicationsPattern
/find/applications/[^/]+                             findApplicationsPattern2
/applications/find                                   findApplicationsPattern_
/find/applications                                   findApplicationsPattern2_
/[^/]+/users/checkexist/[^/]+                        checkExists
```

These are **"skip userTokenId" bucket**, not "public" — step 5 above still requires a valid
applicationTokenId for every one of them. Only `/health` skips auth entirely.

## Adding a new endpoint safely

If the new JAX-RS resource method needs a userTokenId (the common case — anything that reads
or writes user/application data under `/{appTokenId}/{userTokenId}/...`), you usually don't
need to touch this file: it already falls into the `usertokenId != null` branch and gets
validated + admin-role-checked.

You only need to add a new regex to `patternsWithoutUserTokenId` when the new endpoint is
meant to be callable **without** a userTokenId in the path (password reset, signup, logon,
find/lookup-style endpoints that only need an applicationTokenId). When you do:

- Anchor the regex mentally as a whole-string match — `Pattern.matches`, no implicit
  `.*` wrapping. `/user/[^/]+/password_login_enabled` will NOT match
  `/user/abc/password_login_enabled/extra`.
- Match against the path **after** the applicationTokenId segment is stripped (see step 7)
  — don't include `/{appTokenId}` in your pattern.
- `[^/]+` is used throughout for "one path segment"; `(/.*)?` or `(|/.*)` is the repo's idiom
  for "this segment plus an optional arbitrary tail" (see `pwResetAuthPattern`,
  `userAuthPattern`).
- Forgetting to add the pattern doesn't 404 — it falls through to the `usertokenId`
  branch. If the request happens to carry something in the userTokenId path slot that
  isn't a valid token, or carries nothing, it lands on the default-deny fallback and returns
  a plain 401 with no detail in the response body (only `log.warn` server-side: "fallback...
  unhandled ACL"). That's the main debugging trap this file causes: a new no-token endpoint
  that "just doesn't work" with an opaque 401 almost always means its pattern wasn't added
  here.

## `findPathElement` gotcha (line ~210)

`findPathElement(pathInfo, n)` splits on `/` and returns element `n` prefixed with `/`, or
`null` if the path doesn't have that many segments. Both `callerApplicationTokenId` (line 87)
and `usertokenId` (line 125) call `.substring(1)` on the result **unconditionally** — if the
path is too short to have that segment, this is a `NullPointerException`, not a clean 401.
In practice this can't happen for `callerApplicationTokenId` because step 1 already rejected
`null`/`"/"` paths and any real request has at least `/{appTokenId}/...`, but it's worth
knowing this method returns `null` rather than throwing, and the caller is what turns that
into an NPE risk if a path pattern you're adding could ever produce a 1-segment path.

## Test file is a stale duplicate, not real coverage

`src/test/java/net/whydah/admin/security/SecurityFilterTest.java` has its own private
`getFilterResult(String path)` helper that **reimplements** `patternsWithoutUserTokenId` as a
second, separately-maintained array — it does not call `securityFilter.authenticateAndAuthorizeRequest(...)`
for the pattern-matching tests (only `testOpenEndpoints`/`testPathsWithoutAuth` exercise the
real method, against `/health`). The test's copy is already out of sync with the real one in
`SecurityFilter.java` (e.g. it's missing `userThirdParySignupPattern`, `checkExists`, and the
`(/.*)?` fix on `pwResetAuthPattern`). **Adding a pattern to the real array gives you zero test
coverage by default** — the test will keep passing whether or not your new pattern actually
works. If you want this behavior actually tested, call the real
`authenticateAndAuthorizeRequest(pathInfo)` with a full `/{appTokenId}/{rest}` path (you'll
need a `CredentialStore` test double that returns a known appId for a known token), not the
local `getFilterResult` helper.
