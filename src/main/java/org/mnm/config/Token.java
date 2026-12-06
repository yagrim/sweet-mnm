package org.mnm.config;

import org.mnm.tools.InvalidJwtException;
import org.mnm.tools.JwtParser;

public record Token(
    Integer id,
    String slug,
    String token
) {

    public Token(String slug, String token) {
        this(null, slug, token);
    }

    public boolean isValid() {
        try {
            return !JwtParser.parse(token).isExpired();
        } catch (InvalidJwtException e) {
            return false;
        }
    }
}
