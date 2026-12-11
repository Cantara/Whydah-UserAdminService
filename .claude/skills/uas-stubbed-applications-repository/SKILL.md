---
name: uas-stubbed-applications-repository
description: Covers net.whydah.admin.applications.StubbedApplicationsRepository and its hardcoded data files under src/main/resources/stubbedData (application.json, applications.json) — a static, un-profiled, in-memory stand-in for real UIB application data. Use this when touching ApplicationsAdminService, StubbedApplicationsRepository, or the stubbedData JSON files, when deciding whether it's safe to wire ApplicationsAdminService into a REST resource, or when auditing why a running UAS instance logs "You are using data from a stubbed repository."
---

# StubbedApplicationsRepository

`src/main/java/net/whydah/admin/applications/StubbedApplicationsRepository.java` is a
`@Repository` that replaces real UIB application data with two hardcoded JSON
files from the classpath. Despite the name, it is **not** gated to tests or
any dev profile — this is the distinct risk from CredentialStore's
`IAM_MODE=DEV` fallbacks (see `uas-credentialstore-was2-lifecycle`), which are
explicit `System.getProperty` checks. There is no `@Profile` anywhere in this
codebase at all (`grep -rn "@Profile" src/main/java` is empty), and
`applicationContext.xml`'s `<context:component-scan base-package="net.whydah.admin">`
only excludes `SecurityFilter` — so Spring instantiates
`StubbedApplicationsRepository` unconditionally, in every environment, as
soon as anything in its dependency graph is scanned.

## What actually gets loaded

The constructor (lines 31-34) logs a warning and eagerly reads both files:

```java
public StubbedApplicationsRepository() {
    log.warn("You are using data from a stubbed repository.");
    readStubbedFiles();
}
```

- `stubbedData/application.json` → single fake application (`id1` /
  `webtest`), stored verbatim in the static field `applicationJson`.
- `stubbedData/applications.json` → wrapped as `{"applications": [...]}`.
  `readStubbedFiles()` (lines 36-49) does a "quick and dirty" substring cut —
  literally the comment at line 39 — taking everything between the file's
  *first* `[` and *last* `]` to strip the wrapper, then parses that as a
  `JSONArray` and indexes each entry into the static `Map<String,String>
  applications` by its `"id"` field. Current ids: `11, 12, 15, 19, 99, 100,
  2001` (e.g. id `11` is a fake `SecurityTokenService` entry — that's what
  `StubbedApplicationsRepositoryTest.testFindById` asserts on).
- Both JSON files embed plausible-looking `security.crypto[].applicationSecret`
  values (e.g. `ggogogogogogogog999`, `6r46g3q986Ep6By7B9J46m96D`). These are
  confined to the two stubbedData files only (checked — they don't appear
  anywhere else in the repo), but they *look* like real secrets, so don't
  mistake a grep hit on one of these strings for a credential leak elsewhere.

`applicationJson`, `applicationListJson`, and `applications` are all
`private static` (lines 27-29), shared across every instance of the class —
each `new StubbedApplicationsRepository()` call re-reads and overwrites the
same static state rather than getting its own copy.

## Known bugs in the read path

- `findByName(String applicationName)` (line 68-70) **ignores its
  parameter** and always returns `applicationJson` — the single `webtest`
  stub — no matter what name is requested. If this is ever wired to a
  real "find by name" endpoint, every query returns the same wrong app.
- `addApplication(String applicationJson)` (lines 76-82) just does
  `applications.put(id, applicationJson)` on the static map — no
  persistence, no validation beyond reading `"id"` out of the JSON, and no
  locking despite the shared static map (only exercised today by
  `StubbedApplicationsRepositoryTest.testAddApplication`, which doesn't even
  assert the entry landed).

## The leak-into-production risk is about a dead code path, not a live one

The only consumer of `StubbedApplicationsRepository` is
`ApplicationsAdminService` (`src/main/java/net/whydah/admin/applications/ApplicationsAdminService.java`),
and its `listAll()` (lines 30-38) already has the real UIB call commented out:

```java
public String listAll(String applicationTokenId, String userTokenId) {
    String applications = null;
    if (hasAccess(applicationTokenId, userTokenId)) {
//            applications = uibApplicationsConnection.listAll(credentialStore.getUserAdminServiceTokenId(), userTokenId);
        applications = applicationsRepository.findAll();
    } else {
        //FIXME handle no access to this method.
    }
    return applications;
}
```

`hasAccess()` (lines 52-55) also unconditionally `return true;` with a
`//FIXME` — access control for this path is a no-op too.

`ApplicationsAdminService` itself has **no other references anywhere in
`src/main/java` or `src/test/java`** — no `@Path` resource wires it in. The
actual exposed `/{applicationtokenid}/adminapplications` endpoint
(`ApplicationsAdminResource`) goes through the parallel `ApplicationsService`
→ `UibApplicationsConnection` (real UIB), not this class. So today the stub
data is not reachable over HTTP.

**What to actually check before changing anything here:**
- `StubbedApplicationsRepository` still gets constructed on every UAS
  startup (its own `@Repository` scan + being a constructor dependency of the
  scanned `@Service ApplicationsAdminService`), so the
  `log.warn("You are using data from a stubbed repository.")` line firing in
  production logs is *expected noise today*, not evidence of a live leak by
  itself — don't treat that log line alone as an incident.
- The actual incident would be someone adding a new `@Path` resource (or
  reviving the commented-out line in `listAll()` the wrong way) that calls
  `ApplicationsAdminService.listAll()`/`applicationsRepository.findAll()`
  directly. Because there is no `@Profile` guard anywhere, that would serve
  the 7 hardcoded fake applications — with their fake-but-plausible crypto
  secrets — in every environment including PROD, with no flag to catch it.
- If you do need real "list/find applications" behavior from this service
  layer, wire it through `UibApplicationsConnection` the way
  `ApplicationsService` already does, rather than pointing a new resource at
  `ApplicationsAdminService`/`StubbedApplicationsRepository`.
