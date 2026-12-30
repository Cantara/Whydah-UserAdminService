package net.whydah.admin.email;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.fail;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.testng.annotations.Test;

/** The SMTP password in a log file lets whoever reads the log send mail as us. */
public class MailSenderLoggingTest {
    private static final String SMTP_USER = "AKIAEXAMPLEUSER0001";
    private static final String SMTP_PASSWORD = "smtp-pw-7d1e0c-secret";
    private static final String RECIPIENT = "person@example.test";

    @Test
    public void logsNeitherTheSmtpCredentialsNorTheRecipient() {
        Logger logger = (Logger) LoggerFactory.getLogger(MailSender.class);
        ListAppender<ILoggingEvent> seen = new ListAppender<>();
        seen.start();
        logger.addAppender(seen);
        Level was = logger.getLevel();
        logger.setLevel(Level.TRACE);
        String thrown = "";
        try {
            // port 1 on localhost refuses at once, so send() fails without reaching a real server
            MailSender sender = new MailSender(SMTP_USER, SMTP_PASSWORD, "127.0.0.1", "1", "Whydah", "noreply@example.test");
            try {
                sender.send(RECIPIENT, "Reset your password", "<p>secret body</p>");
                fail("send to a closed port should fail");
            } catch (RuntimeException e) {
                thrown = String.valueOf(e.getMessage());
            }
        } finally {
            logger.detachAppender(seen);
            logger.setLevel(was);
        }
        StringBuilder all = new StringBuilder(thrown);
        for (ILoggingEvent ev : seen.list) {
            all.append('\n').append(ev.getFormattedMessage());
        }
        String text = all.toString();
        assertFalse(text.contains(SMTP_PASSWORD), "SMTP password in log or exception");
        assertFalse(text.contains(SMTP_USER), "SMTP username in log or exception");
        assertFalse(text.contains(RECIPIENT), "recipient address in log or exception");
        assertTrue(text.contains("password set:true"), "startup line should say the password is set: " + text);
    }

    @Test
    public void masksAddresses() {
        assertEquals(LogMask.recipients("john.doe@example.com, ab@x.no"), "j***e@example.com,a*@x.no");
        assertEquals(LogMask.address("not-an-address"), "***");
        assertEquals(LogMask.recipients(null), "");
        assertEquals(LogMask.address(null), "");
    }
}
