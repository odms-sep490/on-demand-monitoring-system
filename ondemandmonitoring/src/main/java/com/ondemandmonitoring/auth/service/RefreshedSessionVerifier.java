package com.ondemandmonitoring.auth.service;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

@Component
public class RefreshedSessionVerifier {
    private final JwtDecoder decoder;

    public RefreshedSessionVerifier(@Qualifier("cognitoAccessTokenDecoder") JwtDecoder decoder) {
        this.decoder = decoder;
    }

    public void verify(String token) {
        try {
            decoder.decode(token);
        } catch (JwtException ex) {
            throw new ApiException(ErrorCode.REFRESH_TOKEN_INVALID);
        }
    }
}
