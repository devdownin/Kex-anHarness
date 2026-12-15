// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Les tickets des liens relayés vers les livrables MyArchitec.
 *
 * <p>Un onglet ouvert d'un lien n'emporte pas le bearer de Kex : la route relais ne peut donc pas
 * authentifier l'appelant, et c'est le lien lui-même qui porte l'autorisation. Le ticket signe un
 * <em>dossier</em> et une échéance, pas un fichier : le portail HTML ouvre ses graphiques par des
 * chemins relatifs, qui doivent passer avec le même ticket. Il ne donne rien hors de ce dossier, ni
 * après l'échéance, ni sous une autre clé.
 *
 * <p>Forme : {@code <échéance en secondes>.<dossier en base64url>.<HMAC-SHA256 en base64url>}.
 */
@Component
public class AuditReportTickets {

    /** Préfixe de la base signée : une signature d'un autre usage de la même clé ne vaut pas ici. */
    private static final String PURPOSE = "kex-audit-reports-v1";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] key;
    private final AuditReportProperties properties;
    private final Clock clock;

    @Autowired
    public AuditReportTickets(AuditReportProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public AuditReportTickets(AuditReportProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        // Sans clé déclarée, une clé par processus : les liens meurent au redémarrage, et une autre
        // instance ne les reconnaît pas. Pour plusieurs instances, la clé se déclare.
        if (properties.signingKey().isBlank()) {
            this.key = new byte[32];
            new SecureRandom().nextBytes(this.key);
        }
        else {
            this.key = properties.signingKey().getBytes(StandardCharsets.UTF_8);
        }
    }

    /** Un ticket pour ce dossier (relatif au dossier publié, vide pour sa racine). */
    public String issue(String scope) {
        long expiry = clock.instant().plus(properties.linkTtl()).getEpochSecond();
        String encodedScope = ENCODER.encodeToString(scope.getBytes(StandardCharsets.UTF_8));
        return expiry + "." + encodedScope + "." + ENCODER.encodeToString(sign(expiry, scope));
    }

    /** Ce que dit un ticket lu : valide pour un dossier, expiré, ou illisible. */
    public sealed interface Verdict permits Valid, Expired, Invalid { }

    public record Valid(String scope) implements Verdict { }

    public record Expired() implements Verdict { }

    public record Invalid() implements Verdict { }

    /**
     * La signature se vérifie avant l'échéance : un ticket forgé ne doit pas apprendre à son auteur
     * qu'il aurait été accepté plus tôt.
     */
    public Verdict verify(String ticket) {
        Optional<String[]> parts = Optional.ofNullable(ticket).filter(t -> t.length() <= 512)
                .map(t -> t.split("\\.", -1)).filter(p -> p.length == 3);
        if (parts.isEmpty()) return new Invalid();
        try {
            long expiry = Long.parseLong(parts.get()[0]);
            String scope = new String(DECODER.decode(parts.get()[1]), StandardCharsets.UTF_8);
            byte[] presented = DECODER.decode(parts.get()[2]);
            if (!MessageDigest.isEqual(sign(expiry, scope), presented)) return new Invalid();
            return Instant.ofEpochSecond(expiry).isAfter(clock.instant()) ? new Valid(scope) : new Expired();
        }
        catch (IllegalArgumentException ex) {
            return new Invalid();
        }
    }

    private byte[] sign(long expiry, String scope) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal((PURPOSE + "\n" + expiry + "\n" + scope).getBytes(StandardCharsets.UTF_8));
        }
        catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 indisponible", ex);
        }
    }
}
