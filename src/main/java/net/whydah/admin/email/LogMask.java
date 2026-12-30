package net.whydah.admin.email;

/**
 * Masks e-mail addresses before they go into a log line: "john.doe@example.com" becomes "j***e@example.com".
 * Logs are read by more people than the mailbox owner, so an address is never logged in full.
 */
public final class LogMask {

	private LogMask() {
	}

	/** Masks every address in a comma-separated list. */
	public static String recipients(String recipients) {
		if (recipients == null || recipients.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (String raw : recipients.split(",")) {
			String addr = raw == null ? "" : raw.trim();
			if (addr.isEmpty()) {
				continue;
			}
			if (sb.length() > 0) {
				sb.append(",");
			}
			sb.append(address(addr));
		}
		return sb.toString();
	}

	/** Masks one address; anything without a local part before '@' becomes "***". */
	public static String address(String address) {
		if (address == null) {
			return "";
		}
		int at = address.indexOf('@');
		if (at <= 0) {
			return "***";
		}
		String local = address.substring(0, at);
		String domain = address.substring(at);
		if (local.length() <= 2) {
			return local.charAt(0) + "*" + domain;
		}
		return local.charAt(0) + "***" + local.charAt(local.length() - 1) + domain;
	}
}
