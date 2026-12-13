package com.unimatelk.api;

import com.unimatelk.identity.VerificationController;
import com.unimatelk.staff.StaffMfaController;

import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice(assignableTypes = {LocalAuthController.class, PasswordRecoveryController.class,
        VerificationController.class, AccountSecurityController.class, EmailChangeController.class, AccountClosureController.class, StaffMfaController.class})
public class AuthBodyExceptionHandler {
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> malformed() {
        return Map.of("message", "Invalid authentication request.");
    }
}
