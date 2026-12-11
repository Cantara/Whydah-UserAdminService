---
name: uas-dual-package-user-application-split
description: Explains why net.whydah.admin.user vs .users, and .application vs .applications (each with its own uib/ subpackage), are a deliberate singular-entity/collection split rather than a duplication bug. Use this when adding a new endpoint, service method or UIB connection in UserAdminService and deciding which of these four look-alike packages it belongs in.
---

# Singular vs Plural Package Split in UserAdminService

`net.whydah.admin` has four packages that look like duplicates at first glance:

```
src/main/java/net/whydah/admin/user/          (+ user/uib/)
src/main/java/net/whydah/admin/users/         (+ users/uib/)
src/main/java/net/whydah/admin/application/   (+ application/uib/)
src/main/java/net/whydah/admin/applications/  (+ applications/uib/)
```

They are not duplication. The split is **single-entity operations (singular) vs
collection/search/bulk operations (plural)**, and it is consistent all the way down
into each package's `uib/` subpackage (the UIB = UserIdentityBackend client code).
When adding new code, pick the package by asking "does this act on *one* known
user/application by id, or does it search/list/export *many*?"

## Singular: `user/` and `application/` — operate on one entity by id

- `user/UserResource.java` is mounted at `@Path("/{applicationtokenid}/{userTokenId}/user")`
  and every real operation hangs off a `{uid}` path segment:
  `GET|PUT|DELETE /user/{uid}`, `POST /user/{uid}/role`, `GET /user/{uid}/roles`, etc.
- `application/ApplicationResource.java` mirrors this at `.../application` with
  `POST /application/`, `GET|PUT|DELETE /application/{applicationId}`.
- `application/ApplicationAuthenticationEndpoint.java` is also singular-scoped:
  `@Path("/{stsApplicationtokenId}/application/auth")`, authenticating one application.
- `user/uib/UibUserConnection.java` and `application/uib/UibApplicationConnection.java`
  are the matching UIB clients: every method takes a `uid` / `applicationId` and
  does one create/update/delete/get against UIB for that single entity.

If you're adding "get/update/delete this one user/application by its id" or
"authenticate this one application", it belongs in the singular package.

## Plural: `users/` and `applications/` — operate across the collection

- `users/UsersResource.java` is mounted at `.../users` and has **no `{uid}` CRUD
  endpoints at all** — only `find/{q}`, `search/{q}`, `query/{page}/{q}`,
  `export/{page}`, `checkduplicates`, `checkexist/{username}`.
- `applications/ApplicationsResource.java` (mounted at just `/{applicationtokenid}`,
  not `/application`!) has `listAll` → `GET /applications`,
  `findByName` → `.../find/applications/{applicationName}`, plus legacy
  `*Old`/`*NuToken` variants for the same list/find operations.
- `applications/ApplicationsAdminResource.java` is a second, admin-scoped front door
  onto the same `ApplicationsService` (`@Path("/{applicationtokenid}/adminapplications")`,
  `listAll`, `findByName` again) — a third resource class, still collection-shaped,
  still in the plural package.
- `applications/StubbedApplicationsRepository.java` (a `@Repository` backing a JSON
  fixture of the *application list*) is also plural-only; there is no singular
  equivalent because stubbing one application by id isn't the use case it exists for.
- `users/uib/UibUsersConnection.java` and `applications/uib/UibApplicationsConnection.java`
  mirror this: `findUsers`, `queryUsers`, `exportUsers`, `getDuplicateUsers`,
  `checkExist` / `listAll`, `findApplications` — every method returns or searches
  *many* records, never a single one by primary id.
- `applications/uib/CommandFindApplicationsFromUIB.java` and
  `CommandGetApplicationsFromUIB.java` (Hystrix commands) back the plural listing
  calls specifically; there's no singular-package equivalent of these commands
  because single-application fetch goes through `UibApplicationConnection.getApplication`
  directly, not a Hystrix command.

If you're adding "find/search/list/export/check-duplicates across all
users/applications", it belongs in the plural package, even though the plural
`ApplicationsResource` is oddly mounted directly under `/{applicationtokenid}`
rather than under an `/applications` *path prefix matching the singular's pattern*
— don't let that URL asymmetry make you think the plural resource is misplaced.

## Test coverage is lopsided — don't take it as a signal of which package matters

`src/test/java/net/whydah/admin/` only has real coverage for the singular side:
`user/UserServiceTest.java`, `user/MinimalUserTest.java`, and four classes under
`user/uib/` (`UibUserConnectionTest`, `RoleRepresentationMapperTest`,
`UserAggregateTest`, `UserIdentityRequestTest`). The plural side has exactly one
test, `applications/StubbedApplicationsRepositoryTest.java`; `users/`, `users/uib/`,
`application/` and `applications/uib/` have **no tests at all**. If you're adding
behavior to one of those untested packages, don't assume an existing test will
catch a regression — there isn't one to catch it.

## Quick decision rule

| New code does this... | Goes in |
|---|---|
| Acts on one `{uid}` | `user/` (or `user/uib/` for the UIB call) |
| Acts on one `{applicationId}` | `application/` (or `application/uib/`) |
| Finds/searches/exports/dedupes across many users | `users/` (or `users/uib/`) |
| Lists/finds across many applications, incl. admin-scoped listing | `applications/` (or `applications/uib/`) |

Package-private helper classes that talk to UIB always live in that package's own
`uib/` subpackage, never in a shared `uib/` — there is no `net.whydah.admin.uib`.
