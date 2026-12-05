package org.mnm.gui;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.mnm.api.ReauthenticationRequiredException;
import org.mnm.api.Session;
import org.mnm.client.Factories;
import org.mnm.config.Client;
import org.mnm.config.ConfigDb;
import org.mnm.config.Token;
import org.mnm.tools.JwtParser;

import static org.mnm.config.Client.Status.NEEDS_UPDATE;
import static org.mnm.config.Client.Status.NOT_INSTALLED;
import static org.mnm.config.Environment.getWorkDir;

// We extract the information we need from token, we do not store the actual token for security
public record ClientStatus(Client client, boolean validToken, Instant expiresAt) {

    private static final Logger logger = LoggerFactory.getLogger(ClientStatus.class);

    /**
     * 1. Compares the versions of all clients with the ones from the API, using a single API call.
     * Outdated clients are marked as {@link Client.Status#NEEDS_UPDATE}.
     * 2. Adds new slugs returned by the API to the db as {@link Client.Status#NOT_INSTALLED}.
     * A token that the API rejects is deleted from the db, so the user can log in again.
     */
    static void updateVersions(ConfigDb configDb, String apiEndpoint) {
        final Optional<Token> validToken = configDb.getTokens().stream()
            .filter(token -> parseClaims(token).filter(claims -> !claims.isExpired()).isPresent())
            .findFirst();
        if (validToken.isEmpty()) {
            logger.debug("No valid token found: skipping version check");
            return;
        }

        final Session session;
        try {
            session = Session.login(validToken.get().token(), Factories.apiConnector(apiEndpoint));
        } catch (ReauthenticationRequiredException e) {
            // The token is not expired, so without this the GUI shows it as valid and disables Login button
            configDb.deleteTokensByValue(validToken.get().token());
            throw e;
        }
        final Map<String, Client> dbClients = configDb.getClients().stream()
            .collect(Collectors.toMap(Client::slug, Function.identity()));
        for (String slug : session.getSlugs()) {
            final String apiVersion = session.getGameVersion(slug).version();
            final Client client = dbClients.get(slug);
            if (client == null) {
                // New slugs can be added to the account after login, show them without a new login
                logger.debug("Adding new slug to db: {}", slug);
                configDb.addClient(new Client(slug, apiVersion, NOT_INSTALLED, getWorkDir()));
                configDb.addToken(new Token(slug, validToken.get().token()));
            } else if (client.status() != NOT_INSTALLED && !apiVersion.equals(client.version())) {
                // Not installed clients keep showing 'Install'
                configDb.updateClientStatus(slug, NEEDS_UPDATE);
            }
        }
    }

    /**
     * Returns the slugs of the tokens that cannot be parsed. The tokens stay in the database.
     */
    static List<String> findMalformedTokens(ConfigDb configDb) {
        final List<String> slugs = new ArrayList<>();
        for (Token token : configDb.getTokens()) {
            if (parseClaims(token).isEmpty()) {
                slugs.add(token.slug());
            }
        }
        return slugs;
    }

    /**
     * Reads the status of a client from the database, without API calls.
     * The client is kept when its token is missing, expired or malformed.
     */
    static ClientStatus read(ConfigDb configDb, String slug) {
        Client client = configDb.getClient(slug);
        if (client == null) {
            return new ClientStatus(null, false, null);
        }
        List<Token> tokens = configDb.getTokens(slug);
        if (!tokens.isEmpty()) {
            Optional<JwtParser.JwtClaims> tokenClaims = parseClaims(tokens.get(0));
            if (tokenClaims.isPresent() && !tokenClaims.get().isExpired()) {
                return new ClientStatus(client, true, tokenClaims.get().expirationTime());
            }
        }
        return new ClientStatus(client, false, null);
    }

    // A malformed token is not valid. It must not stop the GUI startup.
    private static Optional<JwtParser.JwtClaims> parseClaims(Token token) {
        try {
            return Optional.of(JwtParser.parse(token.token()));
        } catch (IllegalArgumentException e) {
            logger.warn("Malformed token for slug {}: {}", token.slug(), e.getMessage());
            return Optional.empty();
        }
    }

    public boolean statusIs(Client.Status status) {
        return client != null && client.status() == status;
    }

}
