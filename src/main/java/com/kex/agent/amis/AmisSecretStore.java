// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Gestion des secrets entrants AMIS (§6.1 / §15) et chiffrement enveloppe AES-256-GCM pour les
 * sources {@code ENCRYPTED_RAW} (§11.2) :
 * <ul>
 *   <li>double clé par endpoint pour rotation sans coupure ({@code primary} + {@code secondary}
 *       pendant la fenêtre de grâce, détection si la clé secondaire n'a jamais servi avant clôture) ;</li>
 *   <li>comparaison en temps constant ({@link MessageDigest#isEqual}) sous verrou lecture/écriture
 *       ({@link ReentrantReadWriteLock}) pour une vérification concurrente sans contention ;</li>
 *   <li>vérification HMAC-SHA256 avec horodatage et fenêtre anti-rejeu pour {@code WEBHOOK_GENERIC} ;</li>
 *   <li>chiffrement/déchiffrement AES-256-GCM (IV 96 bits aléatoire + tag 128 bits).</li>
 * </ul>
 */
public final class AmisSecretStore {

    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String ENCRYPTED_PREFIX = "enc:v1:";

    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final Duration rotationWindow;
    private final Duration hmacReplayWindow;
    private final SecretKey masterKey;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final Map<String, EndpointSecret> secrets = new ConcurrentHashMap<>();
    private final Map<String, Instant> seenHmacSignatures = new ConcurrentHashMap<>();

    public record RotationStatus(
            String endpointId,
            boolean rotationInProgress,
            Instant rotationExpiresAt,
            boolean secondaryUsed,
            String warning) {}

    public record SecretIssue(String endpointId, String issuedSecret, RotationStatus status) {}

    private static final class EndpointSecret {
        byte[] primary;
        byte[] secondary;
        Instant rotationExpiresAt;
        final AtomicBoolean secondaryUsed = new AtomicBoolean(false);

        EndpointSecret(byte[] primary) {
            this.primary = primary;
        }
    }

    public AmisSecretStore(AmisProperties properties, Clock clock) {
        this.clock = clock;
        this.rotationWindow = properties.secretRotationWindow();
        this.hmacReplayWindow = properties.hmacReplayWindow();
        this.masterKey = parseMasterKey(properties.encryptionKey());
    }

    public String generateOpaqueEndpointId() {
        byte[] bytes = new byte[16]; // 128 bits d'entropie (§4.2)
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public String generateSecret() {
        byte[] bytes = new byte[32]; // 256 bits
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public SecretIssue registerSecret(String endpointId, String optionalProvidedSecret) {
        String plain = (optionalProvidedSecret == null || optionalProvidedSecret.isBlank())
                ? generateSecret() : optionalProvidedSecret.trim();
        rwLock.writeLock().lock();
        try {
            secrets.put(endpointId, new EndpointSecret(plain.getBytes(StandardCharsets.UTF_8)));
        } finally {
            rwLock.writeLock().unlock();
        }
        return new SecretIssue(endpointId, plain,
                new RotationStatus(endpointId, false, null, false, null));
    }

    public SecretIssue startRotation(String endpointId, String optionalNewSecret) {
        String next = (optionalNewSecret == null || optionalNewSecret.isBlank())
                ? generateSecret() : optionalNewSecret.trim();
        Instant expiresAt;
        rwLock.writeLock().lock();
        try {
            EndpointSecret current = secrets.get(endpointId);
            if (current == null) {
                throw new IllegalArgumentException("Endpoint inconnu pour rotation");
            }
            current.secondary = next.getBytes(StandardCharsets.UTF_8);
            expiresAt = clock.instant().plus(rotationWindow);
            current.rotationExpiresAt = expiresAt;
            current.secondaryUsed.set(false);
        } finally {
            rwLock.writeLock().unlock();
        }
        return new SecretIssue(endpointId, next,
                new RotationStatus(endpointId, true, expiresAt, false, null));
    }

    public RotationStatus completeRotation(String endpointId) {
        rwLock.writeLock().lock();
        try {
            EndpointSecret current = secrets.get(endpointId);
            if (current == null || current.secondary == null) {
                throw new IllegalStateException("Aucune rotation en cours pour cet endpoint");
            }
            boolean used = current.secondaryUsed.get();
            String warning = used ? null
                    : "La clé secondaire n'a jamais été utilisée avant la clôture : vérifier la migration de l'émetteur";
            current.primary = current.secondary;
            current.secondary = null;
            current.rotationExpiresAt = null;
            current.secondaryUsed.set(false);
            return new RotationStatus(endpointId, false, null, used, warning);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public RotationStatus rotationStatus(String endpointId) {
        rwLock.readLock().lock();
        try {
            EndpointSecret current = secrets.get(endpointId);
            if (current == null || current.secondary == null) {
                return new RotationStatus(endpointId, false, null, false, null);
            }
            return new RotationStatus(endpointId, true, current.rotationExpiresAt, current.secondaryUsed.get(), null);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public void removeEndpoint(String endpointId) {
        if (endpointId == null) return;
        rwLock.writeLock().lock();
        try {
            secrets.remove(endpointId);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /** Vérifie un secret Bearer ou Basic en temps constant, en tenant compte de la clé de rotation. */
    public boolean verifyToken(String endpointId, String presentedSecret) {
        if (endpointId == null || presentedSecret == null || presentedSecret.isEmpty()) {
            return false;
        }
        rwLock.readLock().lock();
        try {
            EndpointSecret entry = secrets.get(endpointId);
            if (entry == null) {
                return false;
            }
            byte[] candidate = presentedSecret.getBytes(StandardCharsets.UTF_8);
            boolean primaryMatch = MessageDigest.isEqual(entry.primary, candidate);
            boolean secondaryActive = entry.secondary != null
                    && (entry.rotationExpiresAt == null || !clock.instant().isAfter(entry.rotationExpiresAt));
            boolean secondaryMatch = secondaryActive && MessageDigest.isEqual(entry.secondary, candidate);
            if (secondaryMatch) {
                entry.secondaryUsed.set(true);
            }
            return primaryMatch || secondaryMatch;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /**
     * Vérifie une signature HMAC-SHA256 ({@code WEBHOOK_GENERIC}) avec fenêtre d'horodatage et
     * détection de rejeu exact sur la fenêtre configurée (§6.1).
     */
    public boolean verifyHmac(String endpointId, String timestampHeader, String signatureHeader,
                              byte[] rawBody) {
        if (endpointId == null || timestampHeader == null || signatureHeader == null || rawBody == null) {
            return false;
        }
        Instant now = clock.instant();
        Instant ts;
        try {
            ts = Instant.ofEpochSecond(Long.parseLong(timestampHeader.trim()));
        } catch (NumberFormatException ex) {
            return false;
        }
        if (Duration.between(ts, now).abs().compareTo(hmacReplayWindow) > 0) {
            return false;
        }
        String normalizedSig = signatureHeader.trim();
        if (normalizedSig.startsWith("sha256=")) {
            normalizedSig = normalizedSig.substring("sha256=".length());
        }
        byte[] candidateSig = normalizedSig.toLowerCase().getBytes(StandardCharsets.UTF_8);
        byte[] payloadToSign = concatTimestampAndBody(timestampHeader.trim(), rawBody);

        rwLock.readLock().lock();
        try {
            EndpointSecret entry = secrets.get(endpointId);
            if (entry == null) {
                return false;
            }
            boolean primaryMatch = MessageDigest.isEqual(hmacHex(entry.primary, payloadToSign), candidateSig);
            boolean secondaryActive = entry.secondary != null
                    && (entry.rotationExpiresAt == null || !now.isAfter(entry.rotationExpiresAt));
            boolean secondaryMatch = secondaryActive
                    && MessageDigest.isEqual(hmacHex(entry.secondary, payloadToSign), candidateSig);
            if (!primaryMatch && !secondaryMatch) {
                return false;
            }
            purgeExpiredSignatures(now);
            String replayKey = endpointId + ":" + timestampHeader.trim() + ":" + normalizedSig.toLowerCase();
            if (seenHmacSignatures.putIfAbsent(replayKey, now.plus(hmacReplayWindow)) != null) {
                return false;
            }
            if (secondaryMatch) {
                entry.secondaryUsed.set(true);
            }
            return true;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public boolean encryptionAvailable() {
        return masterKey != null;
    }

    public String encryptPayload(String plaintext) {
        if (masterKey == null) {
            throw new IllegalStateException(
                    "Chiffrement ENCRYPTED_RAW indisponible : définir kex.agent.amis.encryption-key (Base64 32 octets)");
        }
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return ENCRYPTED_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Échec du chiffrement AES-256-GCM", ex);
        }
    }

    public String decryptPayload(String stored) {
        if (stored == null || !stored.startsWith(ENCRYPTED_PREFIX)) {
            return stored;
        }
        if (masterKey == null) {
            throw new IllegalStateException("Clé de déchiffrement AMIS absente");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(stored.substring(ENCRYPTED_PREFIX.length()));
            if (combined.length <= GCM_IV_BYTES) {
                throw new IllegalStateException("Payload chiffré corrompu");
            }
            byte[] iv = new byte[GCM_IV_BYTES];
            byte[] ciphertext = new byte[combined.length - GCM_IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_BYTES);
            System.arraycopy(combined, GCM_IV_BYTES, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Échec du déchiffrement AES-256-GCM", ex);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] concatTimestampAndBody(String ts, byte[] body) {
        byte[] prefix = (ts + ".").getBytes(StandardCharsets.UTF_8);
        byte[] combined = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, combined, 0, prefix.length);
        System.arraycopy(body, 0, combined, prefix.length, body.length);
        return combined;
    }

    private static byte[] hmacHex(byte[] key, byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload)).getBytes(StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 indisponible", ex);
        }
    }

    private void purgeExpiredSignatures(Instant now) {
        seenHmacSignatures.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
    }

    private static SecretKey parseMasterKey(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        byte[] raw = Base64.getDecoder().decode(base64.trim());
        if (raw.length != 32) {
            throw new IllegalArgumentException(
                    "kex.agent.amis.encryption-key doit décoder exactement 32 octets (AES-256)");
        }
        return new SecretKeySpec(raw, "AES");
    }
}
