package com.smartcoffee.modules.auth.application;

import com.smartcoffee.modules.identity.domain.UserCredential;
import com.smartcoffee.modules.identity.persistence.UserCredentialRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthenticationSecurityMutationService {
    private final UserCredentialRepository credentials;

    public AuthenticationSecurityMutationService(UserCredentialRepository credentials) {
        this.credentials = credentials;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailedLogin(UUID userId) {
        credentials.findByIdForUpdate(userId).ifPresent(UserCredential::failure);
    }
}
