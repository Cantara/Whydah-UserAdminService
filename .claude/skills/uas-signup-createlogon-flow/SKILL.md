---
name: uas-signup-createlogon-flow
description: Explains the self-service/third-party signup flow in net.whydah.admin.createlogon (CreateLogonUserController, SignupService, UibCreateLogonConnection, MailService) — the split between the XML /createandlogon endpoint and the JSON /signup and /signup/{userAction} endpoints, the default-role assignment, and several real bugs in the reset-password/notification path. Use when touching anything under src/main/java/net/whydah/admin/createlogon/, debugging why a signup notification email was sent twice or not at all, adding PIN-based signup, or deciding which of the two signup endpoints a new caller should use.
---

# UAS self-service signup flow (`createlogon` package)

This is the no-admin-token "sign yourself up" path, not admin-initiated user
creation (`UserService`/`UsersService`) and not password reset for an
existing, already-known user. Everything lives under
`src/main/java/net/whydah/admin/createlogon/`.

## Two unrelated endpoints behind one controller

`CreateLogonUserController` (`@Path("/{applicationtokenid}")`) exposes three
methods that don't share logic:

| Endpoint | Consumes | Delegates to | Purpose |
|---|---|---|---|
| `POST /{applicationtokenid}/createandlogon` | `APPLICATION_XML` | `UibCreateLogonConnection.createUser(appTokenId, String xml)` | Forwards the raw XML body **unparsed** straight through to UIB's `{appTokenId}/authenticate/user/createandlogon`. No `UserIdentity` object is built on the UAS side. |
| `POST /{applicationtokenid}/signup` | `APPLICATION_JSON` | `SignupService.signupUser(..., UserAction.EMAIL)` | Always uses `UserAction.EMAIL`, ignores any action param since there isn't one. |
| `POST /{applicationtokenid}/signup/{userAction}` | `APPLICATION_JSON` | `SignupService.signupUser(..., userAction)` | Same as above but lets the caller opt into `UserAction.PIN` by passing the literal string `PIN` (case-insensitive); anything else falls back to `EMAIL`. |

The XML path and the JSON path do not call into each other and don't share a
model — if you're adding a new signup channel, decide explicitly which family
it belongs to rather than assuming they converge somewhere.

`UibCreateLogonConnection` also has a second overload,
`createUser(String applicationTokenId, UserIdentity minimalUser)`
(JSON, posts to `signup/user`). As of this writing nothing in `src/main`
calls it — the controller only ever calls the XML string overload. Don't
assume it's exercised by the `/createandlogon` endpoint; it isn't.

## `SignupService.signupUser` — the JSON flow, step by step

1. `buildUserWithDefaultRoles(signupUser)` — maps the inbound `UserIdentity`
   to a `UserAggregate` and attaches **one** role built by `buildDefaultRole()`,
   which only ever reads the plain `adduser.default*` properties
   (`adduser.defaultapplication.id/name`, `adduser.defaultorganization.name`,
   `adduser.defaultrole.name/value`, configured in
   `src/main/resources/useradminservice.properties`).
2. `uibConnection.createAggregateUser(...)` — POSTs to UIB's `signup/user`.
   Its status handling is a silent-failure trap: `200`/`201` parse the body
   into the returned `UserAggregate`; `409` (user already exists) logs and
   returns `null`; **any other status also just logs and returns `null`** —
   there's no `default: throw`. From the controller's point of view, "already
   exists" and "UIB blew up with a 500" are indistinguishable: both end up as
   `passwordResetToken == null` → HTTP `412 PRECONDITION_FAILED`.
3. If a user was created, `uibAuthConnection.resetPassword(appTokenId, username)`
   is called to get a reset/change-password token. **This is the only call in
   the whole flow that can throw `AuthenticationFailedException`** (from
   `UibAuthConnection.resetPassword`, on any UIB status code other than
   200/400/406) — it's what the controller's `catch (AuthenticationFailedException e)`
   is actually there for. `createAggregateUser` itself never throws it.
4. The JSON response from step 3 is parsed by hand into a `Map<String,String>`
   for `email`, `cellPhone` and `changePasswordToken` — there's no DTO.

### The double-send bug

In `signupUser`, after the token is validated, the notification is sent
**twice**:

```java
} else {
    passwordResetOk = sendNotification(createdUser, userAction, resetPasswordToken, "");
    passwordResetOk = true;                                    // return value discarded
}

boolean notificationSent = sendNotification(createdUser, userAction, resetPasswordToken, "");  // sent again
```

The first call's result is thrown away (`passwordResetOk` is immediately
overwritten with `true` and is never read by any caller anyway — `signupUser`
returns `passwordResetToken`, not `passwordResetOk`). The second call is the
one whose result actually gates the return value. Net effect: every
successful EMAIL signup sends the reset-password email twice. If you're
fixing this, the safe removal is the first `sendNotification` call plus the
dead `passwordResetOk` variable — don't just dedupe by removing the second
one, since that's the one wired to the return value.

### `UserAction.PIN` is not implemented

`sendNotification` branches on `userAction == UserAction.PIN` and immediately
`throw new NotImplementedException()` (Apache Commons Lang, unchecked) with a
`// TODO see https://github.com/Cantara/Whydah-UserAdminService/issues/31`.
Nothing in `CreateLogonUserController` catches `NotImplementedException`, so
hitting `POST /{appTokenId}/signup/PIN` after a user is successfully created
in UIB surfaces as a raw 500 — the user is created in UIB but the caller gets
no token and no usable error body. If you implement PIN delivery, this is the
only place the branch exists; there's no partial scaffolding anywhere else.

## `MailService` on the controller is a dead constructor arg

`CreateLogonUserController` takes a `MailService mailService` constructor
parameter but never calls a method on it anywhere in the class — grep the
file, it's assigned to a field and otherwise untouched. The email that
actually gets sent for a signup travels a different path entirely:
`SignupService` → `PasswordSender.sendResetPasswordEmail(...)` →
`MailService.getEmailSender()` (a *different* `MailService` instance injected
into `PasswordSender`, not the controller's). If an email isn't going out,
start in `PasswordSender`/`MailService`, not in the controller — the
controller's own `MailService` field is a no-op dependency.

## Response-parsing inconsistency worth knowing about

`UibCreateLogonConnection.createAggregateUser` reads a 200/201 body with
`response.readEntity(String.class)`. The unused `createUser(String, UserIdentity)`
overload instead does `response.getEntity().toString()` on its 200 case —
not the same thing, and not guaranteed to produce the JSON text. If that
overload is ever wired up, fix this before trusting its output.

## Why this is its own skill

`uas-uib-connection-command-pattern` already covers the general shape/error
conventions of the `UibXConnection` family (including `UibCreateLogonConnection`
as one member of that family) — read that for the generic HTTP-boundary
pattern. This skill is about the specific business flow built on top of it:
the controller/service/mail wiring, the two-endpoint split, and the
notification/role bugs above. `uas-security-filter-acl-patterns` separately
documents that both `/signup` and `/createandlogon` are listed in
`SecurityFilter`'s no-userTokenId-required ACL (`userSignupPattern`,
`userThirdParySignupPattern`) — expected, since the caller has no user token
yet at signup time, but check that skill before changing either path string.
