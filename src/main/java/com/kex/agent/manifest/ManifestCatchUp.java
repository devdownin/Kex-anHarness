// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.util.ArrayList;
import java.util.List;

import com.kex.agent.supervision.CycleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rattrapage depuis le dépôt des manifestes : tout manifeste qui y est et que Kex n'a pas est lu et
 * reçu. C'est ce qui rend le merge indépendant de la disponibilité de Kex — un événement manqué
 * pendant un arrêt, ou un topic compacté, ne perd rien, puisque le dépôt garde chaque commit.
 *
 * <p>Derrière un {@link CycleLock} à son nom : deux répliques qui démarrent ensemble ne relisent
 * pas le dépôt deux fois, et le cycle de supervision n'attend jamais un rattrapage.
 */
public class ManifestCatchUp {

    private static final Logger log = LoggerFactory.getLogger(ManifestCatchUp.class);
    private static final String SIGNATURE_SUFFIX = ".sigstore.json";

    private final ManifestRepositoryClient repository;
    private final ManifestService manifests;
    private final CycleLock lock;

    public ManifestCatchUp(ManifestRepositoryClient repository, ManifestService manifests, CycleLock lock) {
        this.repository = repository;
        this.manifests = manifests;
        this.lock = lock;
    }

    /**
     * Ce qu'a donné un rattrapage. {@code complete} ne vaut {@code true} que si tout l'index a été lu :
     * un dépôt injoignable ne prouve pas qu'il n'y a rien à rattraper.
     */
    public record Report(boolean ran, boolean complete, int imported, int alreadyKnown, List<String> rejected,
                         List<String> unreadable) {

        static Report skipped() {
            return new Report(false, false, 0, 0, List.of(), List.of("un autre rattrapage est en cours"));
        }
    }

    public Report run() {
        if (!lock.acquire()) {
            return Report.skipped();
        }
        try {
            return doRun();
        } finally {
            lock.release();
        }
    }

    private Report doRun() {
        int imported = 0;
        int alreadyKnown = 0;
        List<String> rejected = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        List<ManifestRepositoryClient.Entry> components;
        try {
            components = repository.list("/manifests/");
        } catch (RuntimeException e) {
            log.warn("Rattrapage des manifestes : dépôt injoignable ({})", e.getMessage());
            return new Report(true, false, 0, 0, List.of(), List.of("/manifests/ : " + e.getMessage()));
        }
        for (ManifestRepositoryClient.Entry component : components) {
            if (!component.directory() || !ManifestService.COMPONENT_ID.matcher(component.name()).matches()) {
                continue;
            }
            String directory = "/manifests/" + component.name() + "/";
            List<ManifestRepositoryClient.Entry> files;
            try {
                files = repository.list(directory);
            } catch (RuntimeException e) {
                unreadable.add(directory + " : " + e.getMessage());
                continue;
            }
            List<String> names = files.stream().map(ManifestRepositoryClient.Entry::name).toList();
            for (ManifestRepositoryClient.Entry file : files) {
                String name = file.name();
                if (file.directory() || !name.endsWith(".json") || name.endsWith(SIGNATURE_SUFFIX)) {
                    continue;
                }
                String commit = name.substring(0, name.length() - ".json".length());
                if (manifests.knows(component.name(), commit)) {
                    alreadyKnown++;
                    continue;
                }
                String location = directory + name;
                String signature = names.contains(name + SIGNATURE_SUFFIX) ? location + SIGNATURE_SUFFIX : null;
                try {
                    String document = repository.fetch(location);
                    if (manifests.receive(document, ManifestOrigin.CATCH_UP, location, signature, file.modifiedAt())
                            .imported()) {
                        imported++;
                    } else {
                        alreadyKnown++;
                    }
                } catch (ManifestRejectedException | ManifestConflictException e) {
                    rejected.add(location + " : " + e.getMessage());
                } catch (RuntimeException e) {
                    unreadable.add(location + " : " + e.getMessage());
                }
            }
        }
        log.info("Rattrapage des manifestes : {} reçu(s), {} déjà connu(s), {} refusé(s), {} illisible(s)",
                imported, alreadyKnown, rejected.size(), unreadable.size());
        return new Report(true, unreadable.isEmpty(), imported, alreadyKnown, rejected, unreadable);
    }
}
