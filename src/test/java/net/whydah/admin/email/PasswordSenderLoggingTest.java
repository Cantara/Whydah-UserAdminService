package net.whydah.admin.email;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import net.whydah.admin.SpringProperties;
import net.whydah.admin.createlogon.MailService;
import org.slf4j.LoggerFactory;
import org.testng.annotations.Test;

/** A reset token in a log file is a working password-reset link for whoever reads the log. */
public class PasswordSenderLoggingTest {
    private static final String TOKEN = "tok-6f1c2b9e-secret";
    private static final String EMAIL = "person@example.test";

    @Test
    public void resetMailLogsNeitherTheTokenNorTheAddressNorTheBody() {
        Object savedEnv = staticEnvironment(null, false);
        SpringProperties props = new SpringProperties(null) {
            @Override public String getString(String key) { return "ssologinservice".equals(key) ? "https://sso.example.test/sso/" : null; }
            @Override public <K> K get(String key, K fallback) { return fallback; }
        };
        staticEnvironment(savedEnv, true);
        EmailBodyGenerator bodies;
        try {
            bodies = new EmailBodyGenerator() {
                @Override public String resetPassword(String url, String username) { return "Click " + url; }
                @Override public String resetPassword(String url, String username, String system, String template) { return "Click " + url; }
            };
        } catch (java.io.IOException e) { throw new AssertionError(e); }
        IMailSender quiet = (to, subject, body) -> { };
        MailService mail = new MailService(bodies, props) {
            @Override public IMailSender getEmailSender() { return quiet; }
        };

        Logger logger = (Logger) LoggerFactory.getLogger(PasswordSender.class);
        Level was = logger.getLevel();
        ListAppender<ILoggingEvent> seen = new ListAppender<>();
        seen.start();
        logger.addAppender(seen);
        logger.setLevel(Level.TRACE);
        try {
            PasswordSender sender = new PasswordSender(bodies, mail, props);
            assertTrue(sender.sendResetPasswordEmail("anna", TOKEN, EMAIL));
            sender.sendResetPasswordEmail("anna", TOKEN, EMAIL, "PasswordResetEmail.ftl");
        } finally {
            logger.detachAppender(seen);
            logger.setLevel(was);
        }
        assertFalse(seen.list.isEmpty(), "expected the sender to log something");
        for (ILoggingEvent e : seen.list) {
            String line = e.getFormattedMessage();
            assertFalse(line.contains(TOKEN), "token in log: " + line);
            assertFalse(line.contains(EMAIL), "address in log: " + line);
        }
    }

    /** SpringProperties keeps the Spring Environment in a static field; put back whatever was there. */
    private static Object staticEnvironment(Object value, boolean set) {
        try {
            java.lang.reflect.Field f = SpringProperties.class.getDeclaredField("environment");
            f.setAccessible(true);
            Object was = f.get(null);
            if (set) f.set(null, value);
            return was;
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
}
