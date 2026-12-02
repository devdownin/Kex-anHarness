// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Validation stricte des endpoints A2A contre les attaques SSRF : schéma autorisé, absence de
 * credentials intégrés dans l'URL, et blocage par défaut des adresses privées, loopback,
 * link-local et métadonnées cloud ({@code 169.254.169.254}).
 */
public final class A2aEndpointValidator {

    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final boolean allowPrivateNetwork;
    private final Set<String> allowedPrivateHosts;
    private final HostResolver resolver;

    public A2aEndpointValidator(A2aClientProperties properties) {
        this(properties, InetAddress::getAllByName);
    }

    A2aEndpointValidator(A2aClientProperties properties, HostResolver resolver) {
        this.allowPrivateNetwork = properties.allowPrivateNetwork();
        this.allowedPrivateHosts = properties.allowedPrivateHosts().stream()
                .filter(h -> h != null && !h.isBlank())
                .map(h -> h.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.resolver = resolver;
    }

    public URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.contains("\n") || rawUrl.contains("\r")) {
            throw new A2aSecurityException("URL d'agent A2A absente ou invalide");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        }
        catch (IllegalArgumentException ex) {
            throw new A2aSecurityException("URL d'agent A2A mal formée", ex);
        }
        return validate(uri);
    }

    public URI validate(URI uri) {
        if (uri == null || !uri.isAbsolute()) {
            throw new A2aSecurityException("L'URL d'un agent A2A doit être absolue");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new A2aSecurityException("Hôte manquant dans l'URL A2A");
        }
        if (uri.getRawUserInfo() != null) {
            throw new A2aSecurityException("Les identifiants intégrés dans l'URL A2A sont interdits");
        }
        if (uri.getRawFragment() != null) {
            throw new A2aSecurityException("Les fragments d'URL sont interdits sur un endpoint A2A");
        }
        boolean hostExplicitlyAllowed = allowedPrivateHosts.contains(host.toLowerCase(Locale.ROOT));
        if (!"https".equals(scheme)) {
            if (!("http".equals(scheme) && (allowPrivateNetwork || hostExplicitlyAllowed))) {
                throw new A2aSecurityException("Le schéma HTTPS est obligatoire pour les agents A2A externes");
            }
        }
        if (allowPrivateNetwork && !hostExplicitlyAllowed) {
            // Le réseau privé ouvert reste un réseau d'agents, pas un accès au service de
            // métadonnées du nuage : 169.254.169.254 délivre les identifiants de l'instance. Le
            // lien local n'est ouvert qu'à un hôte nommé dans allowed-private-hosts.
            InetAddress[] addresses;
            try {
                addresses = resolver.resolve(host);
            }
            catch (UnknownHostException ex) {
                // Rien à vérifier : la connexion échouera de même. Le refus resterait plus strict
                // que ce que ce mode promet (un nom de service non encore résolvable).
                return uri;
            }
            for (InetAddress address : addresses == null ? new InetAddress[0] : addresses) {
                if (isLinkLocalOrMetadata(address)) {
                    throw new A2aSecurityException(
                            "Adresse de lien local ou de métadonnées refusée (protection SSRF) pour l'hôte : " + host);
                }
            }
            return uri;
        }
        if (!allowPrivateNetwork && !hostExplicitlyAllowed) {
            InetAddress[] addresses;
            try {
                addresses = resolver.resolve(host);
            }
            catch (UnknownHostException ex) {
                throw new A2aSecurityException("Résolution DNS impossible pour l'agent A2A : " + host, ex);
            }
            if (addresses == null || addresses.length == 0) {
                throw new A2aSecurityException("Aucune adresse résolue pour l'agent A2A : " + host);
            }
            for (InetAddress address : addresses) {
                if (isForbiddenPrivateAddress(address)) {
                    throw new A2aSecurityException(
                            "Adresse privée ou locale refusée (protection SSRF) pour l'hôte : " + host);
                }
            }
        }
        return uri;
    }

    static boolean isLinkLocalOrMetadata(InetAddress address) {
        if (address.isLinkLocalAddress()) return true;
        byte[] bytes = address.getAddress();
        // fd00:ec2::254, le service de métadonnées d'AWS en IPv6 (hors lien local).
        return bytes.length == 16 && (bytes[0] & 0xFF) == 0xFD && bytes[1] == 0 && (bytes[2] & 0xFF) == 0x0E
                && (bytes[3] & 0xFF) == 0xC2 && (bytes[14] & 0xFF) == 0x02 && (bytes[15] & 0xFF) == 0x54
                && java.util.stream.IntStream.range(4, 14).allMatch(i -> bytes[i] == 0);
    }

    private static boolean isForbiddenPrivateAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // CGNAT 100.64.0.0/10 et 0.0.0.0/8
            return b0 == 0 || (b0 == 100 && b1 >= 64 && b1 <= 127);
        }
        if (address instanceof Inet6Address) {
            // IPv6 Unique Local Address fc00::/7
            int b0 = bytes[0] & 0xFF;
            return (b0 & 0xFE) == 0xFC;
        }
        return false;
    }
}
