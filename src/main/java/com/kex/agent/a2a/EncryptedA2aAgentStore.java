// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

/**
 * Stockage local des agents A2A chiffré en AES-256-GCM (clé dérivée par PBKDF2-HMAC-SHA256 avec
 * sel aléatoire par écriture, même schéma que {@code EncryptedMcpServerStore}).
 *
 * <p>Sans {@code kex.a2a.client.storage-key}, les agents restent en mémoire pour la durée du
 * processus et aucun secret n'est écrit en clair sur disque.
 */
public final class EncryptedA2aAgentStore implements A2aAgentRepository {

    private static final Logger log = LoggerFactory.getLogger(EncryptedA2aAgentStore.class);
    private static final String MAGIC = "KEXA2A1";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SALT_LENGTH_BYTES = 16;
    private static final int KEY_LENGTH_BITS = 256;
    private static final int PBKDF2_ITERATIONS = 210_000;

    private final ObjectMapper objectMapper;
    private final Path path;
    private final String storageKey;
    private final Map<String, A2aAgentRecord> cache = new ConcurrentHashMap<>();

    public EncryptedA2aAgentStore(ObjectMapper objectMapper, A2aClientProperties properties) {
        this.objectMapper = objectMapper;
        Path configured = Path.of(properties.storagePath());
        this.path = configured.isAbsolute()
                ? configured
                : Path.of(System.getProperty("user.home"), configured.toString());
        this.storageKey = properties.storageKey();
        if (persistenceEnabled() && Files.exists(path)) {
            loadFromDisk().forEach(r -> cache.put(r.id(), r));
        }
    }

    public boolean persistenceEnabled() {
        return StringUtils.hasText(storageKey);
    }

    @Override
    public List<A2aAgentRecord> findAll() {
        return cache.values().stream()
                .sorted(Comparator.comparing(A2aAgentRecord::id))
                .toList();
    }

    @Override
    public Optional<A2aAgentRecord> findById(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(cache.get(id));
    }

    @Override
    public synchronized void save(A2aAgentRecord record) {
        cache.put(record.id(), record);
        persistIfEnabled();
    }

    @Override
    public synchronized boolean deleteById(String id) {
        boolean removed = id != null && cache.remove(id) != null;
        if (removed) persistIfEnabled();
        return removed;
    }

    private List<A2aAgentRecord> loadFromDisk() {
        try {
            String[] parts = Files.readString(path, StandardCharsets.UTF_8).split("\\.", 4);
            if (parts.length != 4 || !MAGIC.equals(parts[0])) {
                throw new IllegalStateException("Format du stockage A2A inconnu");
            }
            byte[] salt = Base64.getUrlDecoder().decode(parts[1]);
            byte[] nonce = Base64.getUrlDecoder().decode(parts[2]);
            byte[] clear = crypt(Cipher.DECRYPT_MODE, deriveKey(salt), nonce,
                    Base64.getUrlDecoder().decode(parts[3]));
            StoredAgents stored = objectMapper.readValue(clear, StoredAgents.class);
            return stored.agents() == null ? List.of() : List.copyOf(stored.agents());
        }
        catch (IOException | GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Impossible de déchiffrer le stockage A2A", ex);
        }
    }

    private void persistIfEnabled() {
        if (!persistenceEnabled()) return;
        try {
            byte[] salt = new byte[SALT_LENGTH_BYTES];
            RANDOM.nextBytes(salt);
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            byte[] clear = objectMapper.writeValueAsBytes(new StoredAgents(1, findAll()));
            byte[] encrypted = crypt(Cipher.ENCRYPT_MODE, deriveKey(salt), nonce, clear);
            String value = MAGIC + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(salt) + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce) + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(encrypted);
            Path parent = path.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, ".a2a-agents-", ".tmp");
            try {
                Files.writeString(temporary, value, StandardCharsets.UTF_8);
                restrictPermissions(temporary);
                try {
                    Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
                catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
                }
                restrictPermissions(path);
            }
            finally {
                Files.deleteIfExists(temporary);
            }
        }
        catch (IOException | GeneralSecurityException ex) {
            throw new IllegalStateException("Impossible d'enregistrer les agents A2A", ex);
        }
    }

    private static byte[] crypt(int mode, SecretKeySpec key, byte[] nonce, byte[] input)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(MAGIC.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(input);
    }

    private SecretKeySpec deriveKey(byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(storageKey.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS);
        try {
            byte[] keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        }
        catch (NoSuchAlgorithmException | InvalidKeySpecException ex) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 indisponible", ex);
        }
        finally {
            spec.clearPassword();
        }
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        }
        catch (UnsupportedOperationException | IOException ex) {
            log.debug("Permissions POSIX non disponibles pour {}", file);
        }
    }

    private record StoredAgents(int version, List<A2aAgentRecord> agents) {
    }
}
