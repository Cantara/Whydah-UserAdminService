package net.whydah.admin.email;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

public class PasswordResetEmailTemplateTest {

    @Test
    public void saysTheOldPasswordStillWorksAndEscapesTheUsername() throws Exception {
        String url = "https://sso.example.org/sso/changepassword/abc123";
        String body = new EmailBodyGenerator().resetPassword(url, "anna<script>");
        assertTrue(body.contains("Set a new password"));
        assertTrue(body.contains("keeps working until you choose a new one"));
        assertTrue(body.contains("href=\"" + url + "\""));
        assertTrue(body.contains("anna&lt;script&gt;"));
        assertFalse(body.contains("has been reset"), "the password is not reset until the user chooses a new one");
        assertFalse(body.contains("<script>"));
        assertTrue(body.contains("name=\"viewport\""));
    }
}
