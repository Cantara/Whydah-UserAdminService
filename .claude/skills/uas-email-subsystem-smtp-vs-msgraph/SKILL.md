---
name: uas-email-subsystem-smtp-vs-msgraph
description: Explains MailService's runtime choice between the legacy SMTP MailSender (javax.mail) and MsGraphMailSender (OAuth2 client-credentials via ClientCredentialGrant), the config knobs that decide which one wins, and each sender's distinct failure behavior. Use when debugging why outbound mail from UserAdminService isn't arriving, when changing/adding email.smtp.* properties, or when touching MsGraphMailSender, ClientCredentialGrant, MailSender or MailService.
---

# UAS email subsystem: SMTP vs MS Graph sender selection

`MailService` (`src/main/java/net/whydah/admin/createlogon/MailService.java`) picks exactly
one `IMailSender` implementation at construction time and never re-evaluates it — the choice
is frozen for the lifetime of the Spring bean.

## Selection logic (MailService constructor)

```java
if (!properties.get("email.smtp.app.clientid", "").isEmpty() &&
    !properties.get("email.smtp.app.fromaddress", "").isEmpty() &&
    !properties.get("email.smtp.app.clientsecret", "").isEmpty()) {
    this.mailSender = new MsGraphMailSender(fromaddress, clientid, tenantid-or-"common", clientsecret);
} else {
    this.mailSender = new MailSender(username, password, host, port, fromPersonalname, fromAddress);
}
```

This is an **all-or-nothing OR gate on three keys**, not a feature flag:
`email.smtp.app.clientid`, `email.smtp.app.fromaddress`, `email.smtp.app.clientsecret`.
Note `email.smtp.app.tenantid` is *not* part of the gate — it defaults to `"common"` if blank,
so a deployment can satisfy the gate with a typo'd/missing tenant id and still construct
`MsGraphMailSender`, only to fail later at token acquisition.

In `src/main/resources/useradminservice.properties` all four `email.smtp.app.*` keys ship
**blank** (lines 66–69), so the shipped default is the legacy SMTP path
(`email.smtp.host=smtp.gmail.com`, lines 56–61). To switch a deployment to MS Graph you must
set all three gating keys non-empty — setting only `clientid`+`clientsecret` and leaving
`fromaddress` blank silently keeps it on SMTP.

There is no explicit "mode" property and no fallback-on-failure: if the Graph branch is
chosen and later fails (bad secret, missing tenant admin consent, wrong `fromaddress`
mailbox), `MailService` does **not** fall back to SMTP — the SMTP credentials are simply
never read for that process lifetime. Fixing it requires changing the gating properties and
restarting, since `MailService` only resolves its sender once, in the constructor.

## MsGraphMailSender: OAuth2 app-only flow

`ClientCredentialGrant.initialize(clientId, tenantId, secret)` (called from
`MsGraphMailSender`'s constructor) builds a static MSAL4J `ConfidentialClientApplication`
(`com.microsoft.aad.msal4j`) scoped to
`authority = https://login.microsoftonline.com/<tenantId>/`. State is held in **static**
fields (`ClientCredentialGrant.app`, `.initialized`) — only the *last-constructed*
`MsGraphMailSender` instance's credentials are effectively live for token acquisition if more
than one gets built in the same JVM, since `buildConfidentialClientObject()` no-ops once
`initialized` is `true`.

Every `send()` call acquires a fresh token via
`ClientCredentialGrant.getAccessTokenByClientCredentialGrant()`, which always requests scope
`https://graph.microsoft.com/.default` (client-credentials flow — scope must be `.default`,
real permissions are the static Graph application permissions granted once by a tenant
admin, not dynamic per-call scopes).

The actual send is a raw POST (no Graph SDK) via
`HttpConnectionHelper.post("https://graph.microsoft.com/v1.0/users/" + fromAddress + "/sendMail", accessToken, payloadBytes)`.
Key behaviors:
- `fromAddress` must be a real mailbox the app has `Mail.Send` application permission for —
  it's the `{user-id}` path segment, not a header.
- Content-type auto-detection is crude: `MsGraphMailSender.send()` lower-cases the body and
  checks `contentLc.contains("<!doctype html>")` to decide `"html"` vs `"text"` — a body with
  HTML tags but no literal `<!doctype html>` string gets sent as plain text.
- `saveToSentItems` is hardcoded `false` in the `MailPayload` constructor call — sent mail
  never appears in the `fromAddress` mailbox's Sent Items.
- Success is `HTTP 200` or `202`; anything else is treated as failure, including partial
  failures reported in a 200 body.

## Failure behavior differs sharply between the two senders

**`MailSender` (SMTP, javax.mail)** — synchronous `Transport.send()`. On `MessagingException`
it wraps everything (host/port/username/subject, but not password) into a `RuntimeException`
and throws. It also unconditionally logs the SMTP password in plaintext at `INFO` in the
constructor (`log.info("email.smtp.password:" + smtpPassword)`, line 48) — a real exposure if
log level is INFO in a shared log sink.

**`MsGraphMailSender`** — catches everything internally and additionally fires a Slack alert
via `com.exoreaction.notification.SlackNotificationFacade` (guarded by
`SlackNotificationFacade.isAvailable()`, so it's a silent no-op if that facade isn't
configured) before re-throwing. Two independent failure paths exist:
1. **Non-2xx HTTP response** → logs `HTTP {code} message: {content}` and calls
   `notifyMailFailure("HTTP "+code, ...)`, but does **not** throw.
2. **Exception during token acquisition or the HTTP call itself** (including a `NullPointerException`
   on `response.getResponseCode()` when `HttpConnectionHelper.post` itself returns `null` on
   `IOException`) → logs, notifies Slack, **then throws** a `RuntimeException`.

   Callers (e.g. `PasswordSender.sendResetPasswordEmail`) only catch at that outer level, so
   path 2 is swallowed into their existing `catch (Exception e)` / `log.error(...)` and
   reported as `messageSent=false`; path 1 (bad HTTP status) does not throw at all, so those
   same callers will log success (`messageSent=true`) even though the mail never sent — the
   only record of that failure is the Slack alert and the `MsGraphMailSender` error log line.

Also note `recipients`/subject in Slack alerts are masked via `maskRecipients`/`maskOne`
(keeps first+last char of local-part), so don't expect full addresses in Slack.

## A subtle shared gotcha: Graph error bodies are usually empty

`HttpConnectionHelper.readInput()` (`src/main/java/net/whydah/admin/util/HttpConnectionHelper.java`)
only calls `conn.getInputStream()`. For HTTP 4xx/5xx, `HttpURLConnection.getInputStream()`
throws `IOException` (the real error JSON is on `getErrorStream()`, which this helper never
reads) — that `IOException` is swallowed (`e.printStackTrace()`), leaving `Response.data`
(and thus `getContent()`) `null`. So when Graph rejects a send (e.g. 401/403 from a missing
`Mail.Send` grant, or a 404 for an invalid `fromAddress` mailbox), the log line and Slack alert
will show the real HTTP status code but `message: null` — the actual Graph error reason is
never captured anywhere in this code path. Don't waste time looking for it in logs; reproduce
against the Graph endpoint directly instead.

## Where this gets invoked

- `PasswordSender.sendResetPasswordEmail(...)` and `MailingResource.send_scheduled_email`
  (`POST /{applicationtokenid}/send_scheduled_email`) are the two real callers that go through
  `MailService.getEmailSender()` / `MailService.send(...)`.
- `MailService.send(timestamp, ...)` always schedules via a `java.util.Timer`
  (`RemindTask`), even for "now" sends (delay computed as `timestamp - now`, can be negative →
  fires immediately). A `Toolkit.getDefaultToolkit().beep()` runs after every successful send
  inside `RemindTask.run()` (line 95, flagged `TODO` in the code itself) — harmless on a
  headless server but worth knowing about if someone asks "why does this try to beep in prod".

## Test coverage is effectively nonexistent

`src/test/java/net/whydah/admin/email/MSGraphMailSenderTest.java` has a single `@Test`
method that is `private` — TestNG cannot invoke private test methods, so this test silently
does nothing — and its body is entirely commented out (with a real-looking but presumably
rotated client secret and tenant id in the comment). Don't treat this file as evidence the
Graph sender is tested.
