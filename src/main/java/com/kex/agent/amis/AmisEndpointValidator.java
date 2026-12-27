// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Validateur SSRF pour les URL sortantes AMIS (Prometheus et Alertmanager Pull, §5.4 / §15) :
 * schéma HTTPS obligatoire hors réseau privé explicitement autorisé, absence de credentials ou
 * fragments dans l'URL, et blocage des adresses privées, loopback, link-local et métadonnées cloud
 * ({@code 169.254.169.254}) avec résolution IP vérifiée.
 */
public final class AmisEndpointValidator {

    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    public static final class SecurityException extends RuntimeException {
        public SecurityException(String message) {
            super(message);
        }

        public SecurityException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final boolean allowPrivateNetwork;
    private final Set<String> allowedPrivateHosts;
    private final HostResolver resolver;

    public AmisEndpointValidator(AmisProperties properties) {
        this(properties, InetAddress::getAllByName);
    }

    public AmisEndpointValidator(AmisProperties properties, HostResolver resolver) {
        this.allowPrivateNetwork = properties.allowPrivateNetwork();
        this.allowedPrivateHosts = properties.allowedPrivateHosts().stream()
                .filter(h -> h != null && !h.isBlank())
                .map(h -> h.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        this.resolver = resolver;
    }

    public URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank() || rawUrl.contains("\n") || rawUrl.contains("\r")) {
            throw new SecurityException("URL de source AMIS absente ou invalide");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new SecurityException("URL de source AMIS mal formée", ex);
        }
        if (!uri.isAbsolute()) {
            throw new SecurityException("L'URL d'une source AMIS doit être absolue");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityException("Hôte manquant dans l'URL AMIS");
        }
        if (uri.getRawUserInfo() != null) {
            throw new SecurityException("Les identifiants intégrés dans l'URL sont interdits");
        }
        if (uri.getRawFragment() != null) {
            throw new SecurityException("Les fragments d'URL sont interdits");
        }
        boolean explicitlyAllowed = allowedPrivateHosts.contains(host.toLowerCase(Locale.ROOT));
        if (!"https".equals(scheme)) {
            if (!("http".equals(scheme) && (allowPrivateNetwork || explicitlyAllowed))) {
                throw new SecurityException("Le schéma HTTPS est obligatoire pour les sources externes");
            }
        }
        if (!explicitlyAllowed) {
            InetAddress[] addresses = resolveAddresses(host, allowPrivateNetwork);
            for (InetAddress address : addresses) {
                if (isLinkLocalOrMetadata(address)) {
                    throw new SecurityException(
                            "Adresse de lien local ou de métadonnées refusée (protection SSRF) : " + host);
                }
                if (!allowPrivateNetwork && isPrivateOrLoopback(address)) {
                    throw new SecurityException(
                            "Adresse privée ou loopback refusée (protection SSRF) : " + host);
                }
            }
        }
        return uri;
    }

    private InetAddress[] resolveAddresses(String host, boolean allowUnresolved) {
        try {
            InetAddress[] addresses = resolver.resolve(host);
            if ((addresses == null || addresses.length == 0) && !allowUnresolved) {
                throw new SecurityException("Aucune adresse IP résolue pour l'hôte : " + host);
            }
            return addresses == null ? new InetAddress[0] : addresses;
        } catch (UnknownHostException ex) {
            if (allowUnresolved) {
                return new InetAddress[0];
            }
            throw new SecurityException("Résolution DNS impossible pour l'hôte : " + host, ex);
        }
    }

    static boolean isLinkLocalOrMetadata(InetAddress address) {
        if (address.isLinkLocalAddress()) return true;
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int o0 = b[0] & 0xFF;
            int o1 = b[1] & 0xFF;
            return o0 == 169 && o1 == 254;
        }
        return false;
    }

    static boolean isPrivateOrLoopback(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress()
                || address.isAnyLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int o0 = b[0] & 0xFF;
            int o1 = b[1] & 0xFF;
            if (o0 == 100 && o1 >= 64 && o1 <= 127) return true; // RFC 6598 CGNAT
            if (o0 == 0) return true;
        } else if (address instanceof Inet6Address) {
            int first = b[0] & 0xFE;
            if (first == 0xFC) return true; // fc00::/7 Unique Local
        }
        return false;
    }
}
