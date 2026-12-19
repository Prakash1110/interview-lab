package com.example.interview;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class ProviderConfigurationException extends ResponseStatusException {
    ProviderConfigurationException(String reason) {
        super(HttpStatus.BAD_GATEWAY, reason);
    }
}
