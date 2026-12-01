package org.mnm.api;

// The server rejects the token, for example, because it was revoked. A new login is necessary.
public class ReauthenticationRequiredException extends ApiException {

    ReauthenticationRequiredException(ApiResponse response) {
        super(response);
    }

}
