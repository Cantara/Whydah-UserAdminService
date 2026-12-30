<!DOCTYPE html>
<html lang="en">
<head>
<meta http-equiv="Content-Type" content="text/html; charset=utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Set a new password</title>
</head>
<body style="margin:0;padding:0;background:#f4f6f6;">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background:#f4f6f6;">
<tr><td align="center" style="padding:24px 16px;">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;border-radius:12px;">
<tr><td style="padding:28px 24px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;font-size:16px;line-height:1.5;color:#1f2a2a;">
<p style="margin:0 0 4px;font-size:13px;letter-spacing:.04em;text-transform:uppercase;color:#5b6b6b;">Whydah</p>
<h1 style="margin:0 0 16px;font-size:22px;line-height:1.3;color:#1f2a2a;">Set a new password</h1>
<p style="margin:0 0 16px;">Someone asked to reset the password for the account <strong>${(username!)?html}</strong>. To choose a new password, use the button below.</p>
<p style="margin:0 0 24px;"><a href="${url}" style="display:inline-block;padding:12px 22px;background:#1d857b;color:#ffffff;text-decoration:none;border-radius:8px;font-weight:600;">Choose a new password</a></p>
<p style="margin:0 0 16px;">Your current password keeps working until you choose a new one. If you didn't ask for this, you can ignore this email.</p>
<p style="margin:0;font-size:13px;color:#5b6b6b;">If the button doesn't work, copy this link into your browser:<br><a href="${url}" style="color:#1d857b;word-break:break-all;">${url}</a></p>
</td></tr>
</table>
</td></tr>
</table>
</body>
</html>
