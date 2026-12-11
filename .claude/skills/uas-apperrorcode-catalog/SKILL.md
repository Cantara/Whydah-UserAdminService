---
name: uas-apperrorcode-catalog
description: Catalogs the numeric error codes in AppExceptionCode.java (8000s app-specific vs 9990s generic MISC) and the convention for naming, picking a status, and wiring a new code so it stays consistent with the existing ones. Use this when adding, renaming, or reusing an AppException/AppExceptionCode constant anywhere in UserAdminService, or when deciding which existing code a new failure path should throw instead of inventing one.
---

# AppExceptionCode numeric catalog

All of UAS's typed error codes live in one file: `src/main/java/net/whydah/admin/errorhandling/AppExceptionCode.java`.
It's a flat list of `public static final AppException` constants — there is no enum, no
range-reservation doc, and no test that enforces uniqueness. The only thing stopping a
collision is a human reading this file before picking a number.

## The two ranges

- **8000s — "EXCEPTIONS" block (lines ~11-15): app-specific, meaningful failures.**
  `STSAPP_ILLEGAL_8000`, `APP_INVALID_JSON_FORMAT_8001`, `APP_NOTFOUND_8002`, `APP_NOCONTENT_8003`,
  `APP_UNABLE_TO_RESET_PASSWORD_8004`. These map to a specific business condition (bad JSON,
  app not found, password reset failed) and are thrown from specific call sites —
  `ApplicationService.java` throws `APP_INVALID_JSON_FORMAT_8001` / `APP_NOTFOUND_8002`,
  `PasswordController.java` throws `APP_UNABLE_TO_RESET_PASSWORD_8004`.
  Only 8000-8004 are defined today; **8005-9989 is open** for new app-specific codes.
  Note `STSAPP_ILLEGAL_8000` is currently dead — its one call site in
  `ApplicationAuthenticationEndpoint.java` is commented out — so don't treat "it's defined"
  as "it's load-bearing"; check for live `throw` sites, not just the constant's existence.

- **9990s — "MISC" block (lines ~20-27): generic, reused across many unrelated call sites,
  counting DOWN from 9998.** `MISC_MISSING_PARAMS_9998`, `MISC_BadRequestException_9997`,
  `MISC_OperationFailedException_9996`, `MISC_ConflictException_9995`,
  `MISC_RuntimeException_9994`, `MISC_FORBIDDEN_9993`, `MISC_NotAuthorizedException_9992`,
  `MISC_NOT_ACCEPTABLE_9991`. These are thrown from `UserService`, `UsersService`,
  `UibAuthConnection`, `UibApplicationsConnection`, etc., wherever a downstream UIB call
  returns an unexpected HTTP status and the caller just wants *some* typed exception —
  the real detail goes in `.setDeveloperMessage(...)`, not the constant itself. Next free
  slot going down is `9990`.

Because the MISC block counts down from 9998 and the EXCEPTIONS block counts up from 8000,
**the two ranges are converging, not parallel** — there is a large gap (8005-9989) but no
code enforcing anyone stays on their side of it. When adding a new app-specific code, don't
drift upward into the 9990s by habit.

## Naming convention (from the existing 13 constants)

`<SCOPE>_<ConditionInPascalOrCaps>_<code>` — the numeric suffix is part of the Java
identifier itself, not just a field value, e.g. `MISC_BadRequestException_9997 = new
AppException(..., 9997, ...)`. This means **renumbering an existing code means renaming
the constant everywhere it's referenced** (there's no indirection) — grep for the full
identifier (`AppExceptionCode\.<NAME>`) across `src/main/java`, don't trust the number alone.
`SCOPE` is `MISC` for the generic block or a short app/domain prefix (`APP_`, `STSAPP_`) for
the specific block. The condition fragment is inconsistently cased across existing entries
(`MISC_BadRequestException_9997` vs `MISC_FORBIDDEN_9993` vs `APP_NOTFOUND_8002`) — match
whichever casing is already dominant, not a global style.

## Wiring a new code (what actually touches the number)

1. Add the constant to `AppExceptionCode.java` in the right block, picking the next free
   number in that block's direction (up from 8004, or down from 9990).
2. Construct it with `new AppException(Status.<HTTP_STATUS>, <code>, "<message>",
   "<developerMessage>", "<link>")` — `status` drives the actual HTTP response code via
   `AppExceptionMapper` (`ExceptionMapper<AppException>`, in the same package), which calls
   `Response.status(ex.getStatus())`. The numeric `code` is unrelated to the HTTP status and
   is **not** derived from it (see `MISC_OperationFailedException_9996` using
   `Status.INTERNAL_SERVER_ERROR` while `MISC_FORBIDDEN_9993` uses `Status.FORBIDDEN`).
3. Remember the numeric `code` is not internal-only: `ErrorMessage` (same package) wraps the
   thrown `AppException` via `BeanUtils.copyProperties(ex, this)` and is serialized straight
   to the JSON response body as `{"status", "code", "message", "link",
   "developerMessage"}`. So the number you pick becomes part of the API's error contract for
   external callers, not just a log-line discriminator.
4. `AppException` constants are `static final` singletons that get **mutated** at throw
   sites via `.setDeveloperMessage(...)` (and there's a varargs overload,
   `setDeveloperMessage(String, Object...)`, that calls `String.formatted(args)` on the
   template). Because the same object instance is shared across every call site and every
   request thread, two concurrent requests hitting the same constant can race on
   `developerMessage`/`link`. This already exists for all 13 current codes — it's not a bug
   to fix opportunistically, but don't add a new throw site that assumes the message you set
   is still there when the mapper reads it; keep genuinely per-request detail in the
   exception's `message` (via a fresh `new AppException(...)` when you need isolation) rather
   than relying on the shared constant's mutable state.
