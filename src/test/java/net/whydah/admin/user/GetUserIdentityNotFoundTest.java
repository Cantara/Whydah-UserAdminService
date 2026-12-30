package net.whydah.admin.user;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.fail;

import jakarta.ws.rs.core.Response;
import net.whydah.admin.CredentialStore;
import net.whydah.admin.WhydahRoleCheckUtil;
import net.whydah.admin.errorhandling.AppException;
import net.whydah.admin.user.uib.UibUserConnection;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/** A uid UIB does not know is a 404 "user not found", not a 500, so callers can tell a deleted user from an outage. */
public class GetUserIdentityNotFoundTest {

    private UibUserConnection uib;
    private UserService service;

    @BeforeMethod
    public void setUp() {
        uib = mock(UibUserConnection.class);
        WhydahRoleCheckUtil admin = mock(WhydahRoleCheckUtil.class);
        when(admin.authorise(anyString(), anyString())).thenReturn(true);
        service = new UserService(uib, mock(CredentialStore.class), admin);
    }

    private void uibAnswers(int status, String body) {
        Response r = mock(Response.class);
        when(r.getStatus()).thenReturn(status);
        when(r.readEntity(String.class)).thenReturn(body);
        when(uib.getUserIdentity(any(), any(), any())).thenReturn(r);
    }

    private int statusFor(int uibStatus) {
        uibAnswers(uibStatus, "no user with uid=x");
        try {
            service.getUserIdentity("app", "admin", "x");
            fail("expected an AppException");
            return -1;
        } catch (AppException e) {
            return e.getStatus().getStatusCode();
        }
    }

    @Test
    public void missingUserIs404() {
        assertEquals(statusFor(404), 404);
    }

    @Test
    public void otherFailuresStay500() {
        assertEquals(statusFor(500), 500);
        assertEquals(statusFor(502), 500);
    }
}
