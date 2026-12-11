---
name: uas-password-reset-flow
description: Covers the two unrelated password-change code paths in UAS — PasswordController's self-service "reset by username, then complete with emailed token" flow (with PasswordSender) versus PasswordResource's uid-based reset_password/change_password proxy to UIB commands — and how each maps to its own SecurityFilter regex. Use when touching password reset/change endpoints in UserAdminService, when an email isn't being sent for a password reset, or when a password-related path returns an unexpected 401/202/500.
---

# UAS password reset/change flow

UAS has **two separate classes that both sound like "password reset"** but share no code
path, no HTTP path prefix, and no error-handling convention. Don't assume a fix to one
applies to the other.

## The two flows

### 1. `PasswordController` — self-service, username + email, two-step

`src/main/java/net/whydah/admin/auth/PasswordController.java`, `@Path("/{applicationtokenid}/auth/password")`.

- **Step A — start reset**: `POST .../auth/password/reset/username/{username}` (optionally
  `.../template/{resetPasswordTemplateName}`) → `reset()` → delegates to
  `AuthenticationService.resetPassword(appTokenId, username, UserAction.EMAIL, templateName)`.
  That method calls `UibAuthConnection.resetPassword()` (POSTs to UIB's own
  `password/{appTokenId}/reset/username/{username}`), parses the JSON UIB returns
  (`email`, `cellPhone`, `changePasswordToken`), then calls `sendNotification(...)` which
  calls `PasswordSender.sendResetPasswordEmail(...)`. **No email is sent if `email` is blank**
  — there's no SMS fallback despite `cellPhone` being read; `UserAction.PIN` is explicitly
  `throw new UnsupportedOperationException(...)` referencing
  `github.com/Cantara/Whydah-UserAdminService/issues/31` (`AuthenticationService` line ~74).
- **Step B — complete reset**: `POST .../auth/password/reset/username/{username}/newpassword/{passwordChangeToken}`
  with body `{"newpassword": "..."}` → `resetNewPW()` → parses that JSON with
  `objectMapper.readValue(..., Map.class)` → `UibAuthConnection.setPasswordByToken(...)`.
  That method does **not** reuse the `ObjectMapper` — it hand-builds the outgoing JSON with
  string concatenation (`"{\"newpassword\":\"" + password + "\"}"`), so an unescaped quote in
  the new password breaks the request UIB sees. A `401` from UIB here is translated to
  `AppExceptionCode.MISC_NOT_ACCEPTABLE_9991`, not propagated as 401 — the HTTP status
  semantics don't survive the hop.
- The email link is built as `ssologinservice-property + "changepassword/" + token`
  (`PasswordSender.CHANGE_PASSWORD_PATH`) — it points at **SSOLoginWebApp**, a different repo,
  not back into UAS. If a reset email's link 404s, check that app, not this one.
- `PasswordSender` is annotated `@Deprecated` with the comment "Functionallity is moved to
  UserAdminService" — which is where it already lives. The deprecation note is stale/wrong;
  it's still the only class that actually sends the reset email, don't treat the annotation
  as license to delete it.
- Dead code in both `reset()` overloads: `if (false) { ... new CommandResetUserPasswordUAS(...) ...}`
  marked `// TODO BLI FIXME :)`. It never runs; the `uid` lookup it references
  (`new CommandListUsers().execute()`) is commented out and unimplemented. Don't be misled
  into thinking username-to-uid resolution happens here — `reset()` passes `username`
  straight through to UIB, it never resolves a uid.
- **Error-handling is inconsistent between the two `reset()` overloads** despite near-identical
  bodies: the no-template overload rethrows failures as
  `AppExceptionCode.APP_UNABLE_TO_RESET_PASSWORD_8004` (an `AppException`, status 202 per its
  code), while the `/template/{name}` overload swallows the same failure into a plain
  `Response.accepted(...)` with no error code at all. A caller branching on the `8004` error
  code only works against the non-templated endpoint.
- Template name handling (`PasswordSender.sendResetPasswordEmail(..., templateName)`): if
  `templateName == null || templateName.length() < 10`, it's treated as "no real template" and
  falls back to the default `email.subject.PasswordResetEmail.ftl` / `email.systemname.PasswordResetEmail.ftl`
  properties — so a short/typo'd template name silently falls back rather than erroring.

### 2. `PasswordResource` — uid-based proxy, no email, no AuthenticationService

`src/main/java/net/whydah/admin/user/PasswordResource.java`, `@Path("/{applicationtokenid}")`,
javadoc literally says "Proxy for resetPassword" / "Proxy for authenticateAndChangePasswordUsingToken".

- `POST /{appTokenId}/user/{uid}/reset_password` → straight to
  `new CommandResetUserPasswordUAS(uibUri, appTokenId, uid).execute()` — an SSO-lib Hystrix
  command, not `UibAuthConnection`/`AuthenticationService`. **No `PasswordSender` call, no
  email is sent on this path at all.**
- `POST /{appTokenId}/user/{uid}/change_password?changePasswordToken=...` (body = raw `json`
  string, passed through untouched) → `new CommandChangeUserPasswordUsingToken(uibUri,
  appTokenId, uid, changePasswordToken, json).execute()`.
- Takes `{uid}` (the real UIB identity id), **not `{username}`** — so this is for a caller that
  already resolved the user's uid (e.g. an admin UI acting on a known user), not a "forgot my
  password, I only know my username" self-service flow. Don't wire a public "forgot password"
  form to this resource expecting username lookup; it has none.
- `PasswordResource.copyResponse()` and `PasswordController.copyResponse()` are two
  independently copy-pasted private methods with the exact same fragile heuristic: UIB response
  body `length() > 100` → 200, else → 500. Neither checks the actual UIB HTTP status. A short
  but legitimate success body from UIB would read as a 500 here.

## SecurityFilter mapping (two regexes, three+ methods)

(Full ACL mechanics, regex-anchoring rules and the stale-test-duplicate gotcha are covered by
`uas-security-filter-acl-patterns` — not repeated here. This is just the password-specific
mapping, which is easy to get wrong because the two classes look like one feature.)

- `pwResetAuthPattern = "/auth/password/reset/username/[^/]+(/.*)?"` covers **all three**
  `PasswordController` methods (`reset()` plain, `reset()` with `/template/{name}`, and
  `resetNewPW()` with `/newpassword/{token}`) — one regex, thanks to the trailing `(/.*)?`.
- `pwPattern = "/user/[^/]+/(reset|change)_password"` covers **both** `PasswordResource`
  methods — a completely separate pattern, separate class.
- These do not cross-cover each other: a new `PasswordController` endpoint under
  `/auth/password/...` is NOT matched by `pwPattern`, and a new `PasswordResource` endpoint
  under `/user/{uid}/...` is NOT matched by `pwResetAuthPattern`. Adding a method to one class
  and assuming "the password pattern" already covers it is the likely mistake — check which
  class/path prefix you're actually in.

## Don't confuse with signup/createlogon

`UserAction` (`net.whydah.admin.createlogon.UserAction`, values `PIN`/`EMAIL`) lives in the
`createlogon` package and is reused by `AuthenticationService`/`PasswordController`, but that's
the only connection to signup — the signup/createlogon endpoints (`/signup`, `/createandlogon`)
are entirely different classes, different SecurityFilter patterns
(`userSignupPattern`/`userThirdParySignupPattern`), and don't touch `PasswordSender`,
`PasswordController` or `PasswordResource` at all. If you're looking for "how is a new user's
initial password set", that's signup, not this skill.
