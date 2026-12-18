package com.smartcoffee.modules.auth;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.smartcoffee.common.exception.UnauthorizedException;
import com.smartcoffee.modules.auth.api.LoginRequest;
import com.smartcoffee.modules.auth.application.AuthenticationSecurityMutationService;
import com.smartcoffee.modules.auth.application.AuthenticationService;
import com.smartcoffee.modules.auth.persistence.AuthSessionRepository;
import com.smartcoffee.modules.auth.security.JwtTokenService;
import com.smartcoffee.modules.auth.security.RefreshTokenService;
import com.smartcoffee.modules.customer.application.CustomerProfileService;
import com.smartcoffee.modules.customer.application.CustomerRegistrationService;
import com.smartcoffee.modules.identity.persistence.UserCredentialRepository;
import com.smartcoffee.modules.identity.persistence.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

class AuthenticationServiceSecurityTest {
    @Test
    void unknownEmailStillChecksPasswordAgainstDummyHash() {
        UserRepository users = mock(UserRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        when(users.findByNormalizedEmail("missing@example.invalid")).thenReturn(java.util.Optional.empty());
        when(passwords.encode(anyString())).thenReturn("dummy-hash");

        AuthenticationService service =
                new AuthenticationService(
                        users,
                        mock(UserCredentialRepository.class),
                        mock(AuthSessionRepository.class),
                        passwords,
                        mock(JwtTokenService.class),
                        mock(RefreshTokenService.class),
                        mock(CustomerProfileService.class),
                        mock(CustomerRegistrationService.class),
                        mock(AuthenticationSecurityMutationService.class),
                        mock(PlatformTransactionManager.class));

        assertThrows(
                UnauthorizedException.class,
                () -> service.login(new LoginRequest("missing@example.invalid", "not-a-password")));

        verify(passwords).matches("not-a-password", "dummy-hash");
    }
}
