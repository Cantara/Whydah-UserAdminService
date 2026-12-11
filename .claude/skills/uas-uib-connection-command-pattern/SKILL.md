---
name: uas-uib-connection-command-pattern
description: Explains the UibXConnection family (UibUserConnection, UibApplicationConnection, UibApplicationsConnection, UibAuthConnection, UibCreateLogonConnection, UibUsersConnection) as UserAdminService's one HTTP boundary to UserIdentityBackend, and the three inconsistent error-handling conventions (raw Response left for the caller to decode, AppException thrown inside the connection, or a third-party exception thrown instead) that a caller or new UIB endpoint must pick between. Use when adding a method to a UibXConnection class, writing a Service that calls one, debugging why a UIB error didn't surface as an AppException, or deciding whether a new UIB call needs Hystrix wrapping.
---

# UAS → UIB connection classes: shape and the exception-convention split

UserAdminService never talks to UserIdentityBackend (UIB) directly from a
Service/Controller. Every call goes through one of the `Uib*Connection`
`@Component`s, each scoped to one UIB sub-resource:

| Class | Package | UIB area |
|---|---|---|
| `UibUserConnection` | `net.whydah.admin.user.uib` | single user CRUD, roles, password |
| `UibUsersConnection` | `net.whydah.admin.users.uib` | bulk: find/query/export/duplicate-check |
| `UibApplicationConnection` | `net.whydah.admin.application.uib` | single application CRUD |
| `UibApplicationsConnection` | `net.whydah.admin.applications.uib` | list/find applications (cached) |
| `UibAuthConnection` | `net.whydah.admin.auth.uib` | logon, password reset |
| `UibCreateLogonConnection` | `net.whydah.admin.createlogon.uib` | signup / create-and-logon |

**Watch the singular/plural split**: `UibApplicationConnection` (singular) and
`UibApplicationsConnection` (plural) are easy to confuse. They are not
variants of the same thing — singular does uncached per-application
create/update/delete and calls `UibApplicationsConnection.clearCache()` after
every write; plural does `listAll`/`findApplications` with a 20–30s in-memory
cache and is the *only* member of the family that goes through Hystrix
(`CommandGetApplicationsFromUIB`, `CommandFindApplicationsFromUIB`, 3000ms
timeout, `getFallback()` returns `null`). None of the other five classes have
any circuit breaker — a hung UIB call blocks the request thread.

## Common shape

Every method in every one of these classes:

1. Builds a **fresh JAX-RS client per call** — `ClientBuilder.newClient()` then
   `client.target(uibUrl)` — via a private helper (`getWebTarget()` /
   `getUIBWebTarget()`, or inlined in `UibAuthConnection`/`UibCreateLogonConnection`).
   There is no shared/injected `Client`, so there's no connection pooling
   across calls; this is a known source of overhead if you're hunting it.
2. Builds the path by chaining `.path(...)` segments on the `WebTarget`,
   almost always starting `path(applicationTokenId or userAdminServiceTokenId).path(userTokenId or adminUserTokenId)`.
3. Attaches the same single auth header on every request:
   `UASCredentials.APPLICATION_CREDENTIALS_HEADER_XML` (`"uas-app-credentials"`,
   defined in `net.whydah.admin.security.UASCredentials`) with value
   `uasCredentials.getApplicationCredentialsXmlEncoded()`. This is the entire
   UAS→UIB authentication mechanism — if you add a new UIB call and forget
   this header, UIB will reject it, often with a status this skill's switch
   tables below don't even cover.

## The error-handling split — three different conventions, pick consciously

This is the part a new method (or a new caller) gets wrong most often: **the
family does not agree on who decodes the UIB status code.**

**Convention A — connection returns the raw `Response`, caller must switch.**
`UibUserConnection` (e.g. `createUser`, `getUserIdentity`, `addRole`),
`UibUsersConnection` (all methods), and `UibApplicationConnection.createApplication/getApplication/updateApplication/deleteApplication`
just return `copyResponse(responseFromUib)` with no status inspection (beyond
`updateUserIdentity`'s internal `SUCCESSFUL`-family check used only to decide
whether to fire the STS refresh, see below). The caller is on its own:
- `UserService.createUser` (`src/main/java/net/whydah/admin/user/UserService.java`)
  re-implements a `switch (statusCode) { case 200/201 → map; case 409 → throw
  AppExceptionCode.MISC_ConflictException_9995; case 400 → MISC_BadRequestException_9997;
  default → MISC_OperationFailedException_9996 }`.
- `ApplicationService` (`src/main/java/net/whydah/admin/application/ApplicationService.java`)
  does the same decoding but with plain `if (status == 400/404/500)` checks
  instead of a switch, throwing `AppExceptionCode.APP_*` or a raw
  `new WebApplicationException(..., 500)` — a *different* exception type than
  `UserService` uses for the same "UIB said something unexpected" case.

If you add a new method to `UibUserConnection`/`UibUsersConnection`/
`UibApplicationConnection`, assume **nothing** is thrown for you — write the
status-code switch in the Service that calls it, and look at `UserService`'s
switch (not `ApplicationService`'s if/else) as the more complete template:
it distinguishes 200 vs 201 vs 409 vs 400 vs default.

**Convention B — connection throws `AppException` itself.**
`UibApplicationsConnection.listAll`/`findApplications` and
`UibAuthConnection.resetPassword`/`resetPassword_new`/`setPasswordByToken` do
their own `switch (statusCode)` and throw `AppExceptionCode.MISC_*` (or, in
`UibAuthConnection`, a mix of `AppExceptionCode.MISC_NOT_ACCEPTABLE_9991` *and*
plain `jakarta.ws.rs.BadRequestException` / `net.whydah.admin.AuthenticationFailedException`
in the same method — three exception families in one switch). Callers
(`AuthenticationService`, `ApplicationService` via the plural class) do not
re-check status codes; they trust the connection to throw.

**Convention C — connection throws a third exception type entirely.**
`UibCreateLogonConnection.createUser(String, String)` and
`createUser(String, UserIdentity)` throw
`net.whydah.admin.createlogon.ConnectionFailedException` on any non-200 —
not `AppException`, not a jakarta exception. `createAggregateUser` is yet
another variant: it swallows non-{200,201,409} into a `default: log.info(...)`
with no exception and silently returns `null`.

**Practical rule**: before wiring a new UAS endpoint to one of these
connections, open the specific `Uib*Connection` method you're calling and
check whether it already throws. If it returns a bare `Response`, you own
the status-code switch in your Service — don't assume AppException is
raised somewhere beneath you, and don't invent a fourth convention; match
whichever of A/B/C the sibling methods in that same connection class use.

## Side effect you can silently break: STS sync on writes

`UibUserConnection.updateUserIdentity`, `addRole`, `updateRole`, and
`deleteUserRole` all call a private `refreshSTS(...)` /
`refreshSTSCommand(...)` after a successful UIB write, which fires
`new CommandRefreshUserTokenByUserName(URI.create(myStsUrl), ...).queue()` —
a fire-and-forget async call into STS so its cached UserToken doesn't go
stale. `refreshSTS` re-fetches the user identity via `getUserIdentity(...)`
first (needed because the caller only has a uid, not the username STS
refresh requires). If you add a new UIB-mutating method to
`UibUserConnection`, decide explicitly whether it needs this same STS
refresh — it's easy to copy an existing method, drop the `refreshSTS` call
as "cleanup", and silently leave STS holding a stale token.

## Where this diverges from the rest of the codebase's docs

This skill covers *how UAS calls UIB* (the connection/exception shape). It
is not about UIB's own HTTP API surface (see `whydah-uib-development`) and
not the generic list of UAS's own REST endpoints exposed to its own callers
(see `whydah-core-backend`). If you're documenting a new endpoint's request/
response shape, that belongs in those skills, not here — this one is only
about the integration boundary and its error-handling inconsistency.
