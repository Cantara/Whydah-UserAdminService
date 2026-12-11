---
name: uas-test-frameworks-mixed-testng-junit5
description: Explains which runner (TestNG vs JUnit 5 Jupiter) actually executes each test class in UserAdminService's src/test/java, flags test-looking classes that never run at all, and gives the Maven commands to run one test or one kind. Use before adding a new test class, before running "just this test", or when a test you expect to run silently reports zero executions.
---

# UserAdminService test tree: TestNG, Jupiter, and tests that never run

## The actual split (verified by grep, 2026-12-11)

Of **15** classes under `src/test/java`, **10 are TestNG** (`org.testng.annotations.*`), and
**only one is JUnit 5 Jupiter**: `src/test/java/net/whydah/admin/ApplicationStartupTest.java`
(`org.junit.jupiter.api.*`, including a `@ParameterizedTest`/`@ValueSource`). The remaining
four import neither framework at all — three of those are covered in the next section (they
look like tests and will not run), and the fourth, `auth/WhydahLogonToken.java`, isn't even
named like a test — it's a plain XML-marshalling helper class used *by* other tests in that
package, not a test itself.

TestNG (10): `MinimalUserTest`, `UserServiceTest`, `UASCredentialsTest`, `SecurityFilterTest`,
`StubbedApplicationsRepositoryTest`, `MSGraphMailSenderTest`, `ServiceStartTest`, and **three**
of the four classes under `user/uib/` — `RoleRepresentationMapperTest`, `UserAggregateTest`,
`UserIdentityRequestTest`. The fourth `user/uib/` class, `UibUserConnectionTest`, looks like
a sibling of those three but imports neither framework — see the dead-test list below.

This is not a 50/50 split to design around; it's one legacy Jupiter outlier in an
otherwise-TestNG tree. Default to TestNG for new unit tests unless you have a specific
reason to extend `ApplicationStartupTest` itself.

## No explicit Surefire config — the provider is whatever gets auto-detected

`pom.xml` declares **no** `maven-surefire-plugin` block at all. The version comes from the
parent, `no.cantara.emi:parent:8`, which pins it to **2.20** in `<pluginManagement>`
(with a comment explaining it was downgraded from 2.21.0 for an Alpine/Jenkins Docker issue).
Surefire 2.20 predates native JUnit Platform/Jupiter support (added in 2.22.0): with both
`testng` and `junit-jupiter-*` on the test classpath and no explicit provider, don't assume
`ApplicationStartupTest` runs just because `mvn test` exits green — TestNG's provider can
simply find zero TestNG-annotated methods in it and report nothing, not fail. If you touch
that class, run it explicitly and read the surefire report:

```bash
mvn test -Dtest=ApplicationStartupTest
cat target/surefire-reports/net.whydah.admin.ApplicationStartupTest.txt   # confirm "Tests run: N" is non-zero
```

(This project-structure finding is read directly off `pom.xml` and the cached parent POM;
actual provider selection at runtime wasn't re-verified live here because this environment
is offline — the surefire-reports check above is how you confirm it yourself.)

## Mockito: two versions on the classpath at once

`pom.xml` has a direct test dependency on `org.mockito:mockito-all:2.0.2-beta` — the old
shaded all-in-one jar, pre-dating Mockito 2.0 final — while a comment near the `byte-buddy`
dependency notes `mockito-core` 1.14.1 arrives transitively via Whydah-Java-SDK. Both put
classes under the `org.mockito` package on the test classpath simultaneously. `UserServiceTest`
is the only class that uses Mockito (`import static org.mockito.Mockito.mock`); if a Mockito
feature misbehaves or a mocking call throws somewhere unexpected, check which `Mockito` class
actually got resolved before assuming your test logic is wrong.

## Test classes that are not tests — they will not run, ever

Three classes live in `src/test/java`, look like tests, and contain zero `@Test` annotations
from either framework:

- `src/test/java/net/whydah/admin/user/uib/UibUserConnectionTest.java` — the most extreme
  case: an entirely empty class, `public class UibUserConnectionTest {}`, no imports, no
  fields, no methods. Its filename matches Surefire's default includes and it sits right next
  to three real TestNG tests in the same package, so it's easy to assume it's a thin/disabled
  test rather than nothing at all. `mvn test` will report it with zero tests run, same as the
  two classes below, for the same underlying reason (no framework annotations to execute).
- `src/test/java/net/whydah/admin/VerifyUserAdminServiceMain.java` — a hand-run smoke harness
  with a `public static void main(String[] args)` that logs on, creates/deletes a user, etc.
  against a UserAdminService assumed already running on `localhost:9992`. Its filename doesn't
  match Surefire's default include patterns (`**/*Test.java`, `**/Test*.java`, `**/*Tests.java`,
  `**/*TestCase.java`) anyway, so it's excluded twice over. Run it by invoking `main()` directly
  (e.g. via an IDE run config or `mvn exec:java -Dexec.mainClass=net.whydah.admin.VerifyUserAdminServiceMain`),
  with a real UAS instance up first.
- `src/test/java/net/whydah/admin/integration/CreateUserIntegrationTest.java` — same shape, its
  own `main()`, no test annotations. Unlike the one above, its filename *does* end in `Test.java`
  so Surefire's default includes would pick it up — but with no `@Test` methods under any
  provider, it just contributes "0 tests run" rather than doing anything. Don't expect `mvn test`
  to exercise it; run its `main()` directly.

`UserServiceTest` is a third, subtler case: it currently has `@BeforeMethod` setup (mocks
`UibUserConnection`, `CredentialStore`, `WhydahRoleCheckUtil`, constructs `UserService`) and one
unused static `rolesJson` field, but **no `@Test` methods at all**. If you're told "there's a
UserServiceTest" and expect it to cover `UserService`, check first — right now it covers
nothing; the fixture is there for you to add `@Test` methods to, not evidence that coverage
exists.

## The "startup smoke" tests are slow integration tests with unit-test names

`ServiceStartTest` (TestNG, package `net.whydah`) and `ApplicationStartupTest` (Jupiter,
package `net.whydah.admin`) both pick a random port in `10000 + random(20000)`, boot a real
server (`MainWithJetty` / Jetty `Server` + Spring `ContextLoaderListener` + Jersey
`ServletContainer`), `Thread.sleep(2000)`–`Thread.sleep(5000)`, then hit real HTTP endpoints
and tear down in `@AfterClass`/`@AfterAll`. There's no Failsafe plugin, no `src/it/java`, and
no `*IT.java` naming convention separating these from fast unit tests like `MinimalUserTest`
or `UASCredentialsTest` — they all live in `src/test/java` and all run (or try to) in the same
`mvn test` phase. Expect a full `mvn test` to take noticeably longer than the unit tests alone
would suggest, and don't add a third one of these without expecting it to add several more
seconds to every build.

`ApplicationStartupTest` also does endpoint-wiring assertions via `org.reflections.Reflections`
scanning `net.whydah.admin` for `@Path`-annotated classes, with a hardcoded
`expectedFailures` set of resource class names it tolerates 404/405/500 from "during
development" (`UsersResource`, `ApplicationsResource`, `UserResource`, etc. — see the class
for the current list). If you add a new JAX-RS resource and this test starts failing on it,
check that set before assuming your resource is broken — it may just need to be added there
(or, better, actually fixed).

## Running one test or one kind

Surefire's `-Dtest` filter works by class/method name regardless of which provider ends up
executing it, so this is the one command to reach for either framework:

```bash
mvn test -Dtest=UserServiceTest                 # one class, whichever framework it uses
mvn test -Dtest=UserServiceTest#someMethodName   # one method (TestNG or Jupiter)
mvn test -Dtest='*Mapper*'                       # pattern across classes
```

There is no `testng.xml` suite file anywhere in the repo and no Surefire `<groups>`/
`<includes>` config to select "all TestNG" vs "all Jupiter" as a batch — the only reliable way
to run "just the Jupiter ones" today is to name `ApplicationStartupTest` explicitly, since it's
the only one. To skip the slow startup tests when iterating on something unrelated:

```bash
mvn test -Dtest='!ServiceStartTest,!ApplicationStartupTest'
```
