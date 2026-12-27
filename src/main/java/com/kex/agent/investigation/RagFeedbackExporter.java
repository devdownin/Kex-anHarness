// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.kex.agent.memory.LearningEntry;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Exporte vers un dossier partagé (lu par Argos RAG en {@code LOCAL_FOLDER}) la connaissance
 * opérationnelle validée par Argos Supervisor au format canonique {@code argos-rag-doc/v1} :
 * <ul>
 *   <li>les incidents issus d'investigations {@code CLOSED} ({@code argos_doc_type: "POSTMORTEM"}) ;</li>
 *   <li>les compétences/runbooks {@code APPROVED} par un {@code ADMIN} ({@code argos_doc_type: "RUNBOOK"}).</li>
 * </ul>
 *
 * <p>Garanties :
 * <ul>
 *   <li>Aucun brouillon ({@code PENDING}), rejet ({@code REJECTED}) ni compétence retirée
 *       ({@code RETIRED}) n'est jamais écrit ; un retrait efface le fichier existant.</li>
 *   <li>Règle Argos A1.2 : {@code argos_component_id} n'est écrit que s'il est explicitement
 *       présent dans le périmètre de l'incident — jamais deviné depuis un nom de locataire ou d'alerte.</li>
 *   <li>Tout contenu passe systématiquement par {@link ToolOutputScrubber} avant écriture atomique.</li>
 * </ul></p>
 */
@Service
@ConditionalOnProperty(prefix = "kex.agent.rag-feedback", name = "enabled", havingValue = "true")
public final class RagFeedbackExporter {

    public static final String SCHEMA_VERSION = "argos-rag-doc/v1";
    public static final String DOC_TYPE_POSTMORTEM = "POSTMORTEM";
    public static final String DOC_TYPE_RUNBOOK = "RUNBOOK";

    private static final Logger log = LoggerFactory.getLogger(RagFeedbackExporter.class);
    private static final List<String> COMPONENT_KEYS = List.of("component_id", "componentId", "component", "service", "app");
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[^a-zA-Z0-9._-]");
    private static final int MAX_HEADER_VALUE = 256;

    public record ExportedDocument(String docType, String componentId, String relativePath, Path path) {}

    public record ReconcileReport(int postmortemsExported, int runbooksExported, int prunedFiles,
                                  int skipped, String exportDir, Instant reconciledAt) {}

    public record Status(boolean enabled, String exportDir, boolean includePostmortems,
                         boolean includeRunbooks, long postmortemFiles, long runbookFiles) {}

    private final Path rootDir;
    private final boolean includePostmortems;
    private final boolean includeRunbooks;
    private final boolean pruneStale;
    private final ToolOutputScrubber scrubber;
    private final Clock clock;
    private final MeterRegistry meters;

    @Autowired
    public RagFeedbackExporter(RagFeedbackProperties properties,
                               ObjectProvider<ToolOutputScrubber> scrubber,
                               ObjectProvider<Clock> clock,
                               ObjectProvider<MeterRegistry> meters) {
        this(Path.of(properties.exportDir()),
                properties.includePostmortems(),
                properties.includeRunbooks(),
                properties.pruneStale(),
                scrubber == null ? null : scrubber.getIfAvailable(),
                clock == null ? Clock.systemUTC() : clock.getIfAvailable(Clock::systemUTC),
                meters == null ? null : meters.getIfAvailable());
    }

    public RagFeedbackExporter(Path rootDir, boolean includePostmortems, boolean includeRunbooks,
                               boolean pruneStale, ToolOutputScrubber scrubber, Clock clock, MeterRegistry meters) {
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.includePostmortems = includePostmortems;
        this.includeRunbooks = includeRunbooks;
        this.pruneStale = pruneStale;
        this.scrubber = scrubber == null ? new ToolOutputScrubber() : scrubber;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.meters = meters;
    }

    /** Exporte un incident issu d'une investigation {@code CLOSED} au format {@code POSTMORTEM}. */
    public Optional<ExportedDocument> exportIncident(IncidentRecord incident) {
        if (!includePostmortems || incident == null) {
            return Optional.empty();
        }
        String fileSlug = sanitizeSegment(incident.incidentId());
        if (fileSlug == null) {
            recordMetric(DOC_TYPE_POSTMORTEM, "skipped");
            return Optional.empty();
        }
        String componentId = explicitComponentId(incident.scope());
        String dirSegment = componentId != null ? sanitizeSegment(componentId) : "_unscoped";
        if (dirSegment == null) {
            dirSegment = "_unscoped";
        }
        String relativePath = "postmortems/" + dirSegment + "/" + fileSlug + ".md";
        Path target = resolveUnderRoot(relativePath);

        String markdown = renderPostmortem(incident, componentId, relativePath);
        writeAtomic(target, markdown);
        recordMetric(DOC_TYPE_POSTMORTEM, "exported");
        return Optional.of(new ExportedDocument(DOC_TYPE_POSTMORTEM, componentId, relativePath, target));
    }

    /**
     * Exporte un runbook/compétence {@code SKILL} uniquement s'il est {@code APPROVED} par un humain.
     * Tout autre état ({@code PENDING}, {@code REJECTED}, {@code RETIRED}) est ignoré.
     */
    public Optional<ExportedDocument> exportRunbook(LearningEntry entry) {
        if (!includeRunbooks || entry == null) {
            return Optional.empty();
        }
        if (!"SKILL".equals(entry.kind()) || !"APPROVED".equals(entry.status())) {
            recordMetric(DOC_TYPE_RUNBOOK, "skipped");
            return Optional.empty();
        }
        String fileSlug = sanitizeSegment(entry.id());
        if (fileSlug == null) {
            recordMetric(DOC_TYPE_RUNBOOK, "skipped");
            return Optional.empty();
        }
        String relativePath = "runbooks/" + fileSlug + ".md";
        Path target = resolveUnderRoot(relativePath);

        String markdown = renderRunbook(entry, relativePath);
        writeAtomic(target, markdown);
        recordMetric(DOC_TYPE_RUNBOOK, "exported");
        return Optional.of(new ExportedDocument(DOC_TYPE_RUNBOOK, null, relativePath, target));
    }

    /** Supprime le fichier d'un runbook retiré afin que le prochain sync Argos RAG purge ses chunks. */
    public boolean removeRunbook(String id) {
        String fileSlug = sanitizeSegment(id);
        if (fileSlug == null) return false;
        Path target = resolveUnderRoot("runbooks/" + fileSlug + ".md");
        try {
            boolean deleted = Files.deleteIfExists(target);
            if (deleted) {
                recordMetric(DOC_TYPE_RUNBOOK, "removed");
            }
            return deleted;
        } catch (IOException ex) {
            log.warn("Impossible de supprimer le runbook exporté {} : {}", target, ex.getMessage());
            return false;
        }
    }

    /** Supprime le fichier d'un incident effacé ou purgé, quel que soit son sous-dossier composant. */
    public boolean removeIncident(String incidentId) {
        String fileSlug = sanitizeSegment(incidentId);
        if (fileSlug == null) return false;
        Path postmortemsDir = rootDir.resolve("postmortems").normalize();
        if (!Files.isDirectory(postmortemsDir)) return false;
        String fileName = fileSlug + ".md";
        boolean deleted = false;
        try (Stream<Path> walk = Files.walk(postmortemsDir, 3)) {
            List<Path> matches = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals(fileName))
                    .toList();
            for (Path match : matches) {
                if (match.toAbsolutePath().normalize().startsWith(rootDir) && Files.deleteIfExists(match)) {
                    deleted = true;
                }
            }
        } catch (IOException ex) {
            log.warn("Impossible de purger le post-mortem {} : {}", incidentId, ex.getMessage());
        }
        if (deleted) {
            recordMetric(DOC_TYPE_POSTMORTEM, "removed");
        }
        return deleted;
    }

    /**
     * Réconcilie à la demande les incidents {@code CLOSED} et runbooks {@code APPROVED} fournis, et
     * nettoie les fichiers orphelins si {@code pruneStale} est actif.
     */
    public synchronized ReconcileReport reconcile(List<IncidentRecord> incidents, List<LearningEntry> skills) {
        int postmortemsExported = 0;
        int runbooksExported = 0;
        int skipped = 0;
        Set<Path> expectedPostmortems = new HashSet<>();
        Set<Path> expectedRunbooks = new HashSet<>();

        if (includePostmortems && incidents != null) {
            for (IncidentRecord incident : incidents) {
                Optional<ExportedDocument> exported = exportIncident(incident);
                if (exported.isPresent()) {
                    postmortemsExported++;
                    expectedPostmortems.add(exported.get().path().toAbsolutePath().normalize());
                } else {
                    skipped++;
                }
            }
        }
        if (includeRunbooks && skills != null) {
            for (LearningEntry entry : skills) {
                Optional<ExportedDocument> exported = exportRunbook(entry);
                if (exported.isPresent()) {
                    runbooksExported++;
                    expectedRunbooks.add(exported.get().path().toAbsolutePath().normalize());
                } else {
                    skipped++;
                }
            }
        }

        int pruned = 0;
        if (pruneStale) {
            if (includePostmortems) {
                pruned += pruneSubtree(rootDir.resolve("postmortems"), expectedPostmortems);
            }
            if (includeRunbooks) {
                pruned += pruneSubtree(rootDir.resolve("runbooks"), expectedRunbooks);
            }
        }
        return new ReconcileReport(postmortemsExported, runbooksExported, pruned, skipped,
                rootDir.toString(), clock.instant());
    }

    public Status status() {
        return new Status(true, rootDir.toString(), includePostmortems, includeRunbooks,
                countMarkdownFiles(rootDir.resolve("postmortems")),
                countMarkdownFiles(rootDir.resolve("runbooks")));
    }

    private String renderPostmortem(IncidentRecord incident, String componentId, String relativePath) {
        StringBuilder md = new StringBuilder();
        md.append("---\n");
        appendHeader(md, "argos_schema", SCHEMA_VERSION);
        if (componentId != null) {
            appendHeader(md, "argos_component_id", componentId);
        }
        appendHeader(md, "argos_owner", incident.tenant());
        appendHeader(md, "argos_doc_type", DOC_TYPE_POSTMORTEM);
        appendHeader(md, "argos_generated_at", incident.closedAt().toString());
        appendHeader(md, "argos_source_file", relativePath);
        md.append("---\n\n");

        String alertName = scrubText(incident.alertName());
        md.append("# Post-mortem ").append(scrubText(incident.incidentId()));
        if (!alertName.isBlank()) {
            md.append(" — ").append(alertName);
        }
        md.append("\n\n");
        md.append("- **Investigation** : `").append(scrubText(incident.investigationId())).append("`\n");
        md.append("- **Locataire** : `").append(scrubText(incident.tenant())).append("`\n");
        if (componentId != null) {
            md.append("- **Composant** : `").append(scrubText(componentId)).append("`\n");
        }
        md.append("- **Clôturée le** : ").append(incident.closedAt()).append("\n");
        if (incident.validatedBy() != null && !incident.validatedBy().isBlank()) {
            md.append("- **Validée par** : ").append(scrubText(incident.validatedBy())).append("\n");
        }
        if (incident.runbookId() != null && !incident.runbookId().isBlank()) {
            md.append("- **Runbook associé** : `").append(scrubText(incident.runbookId())).append("`\n");
        }
        if (!incident.scope().isEmpty()) {
            Map<String, String> sorted = new TreeMap<>(incident.scope());
            md.append("- **Périmètre** : ");
            boolean first = true;
            for (Map.Entry<String, String> entry : sorted.entrySet()) {
                if (!first) md.append(", ");
                first = false;
                md.append('`').append(scrubText(entry.getKey())).append('=').append(scrubText(entry.getValue())).append('`');
            }
            md.append('\n');
        }

        String symptoms = scrubText(incident.symptoms());
        if (!symptoms.isBlank()) {
            md.append("\n## Symptômes\n\n").append(symptoms).append("\n");
        }
        String rootCause = scrubText(incident.rootCause());
        if (!rootCause.isBlank()) {
            md.append("\n## Cause racine retenue\n\n").append(rootCause).append("\n");
        }
        if (!incident.evidenceTools().isEmpty()) {
            md.append("\n## Outils de preuve comptés\n\n");
            for (String tool : incident.evidenceTools()) {
                md.append("- `").append(scrubText(tool)).append("`\n");
            }
        }
        String resolution = scrubText(incident.resolution());
        if (!resolution.isBlank()) {
            md.append("\n## Résolution\n\n").append(resolution).append("\n");
        }
        return md.toString();
    }

    private String renderRunbook(LearningEntry entry, String relativePath) {
        Instant generatedAt = entry.reviewedAt() != null ? entry.reviewedAt()
                : (entry.createdAt() != null ? entry.createdAt() : clock.instant());
        StringBuilder md = new StringBuilder();
        md.append("---\n");
        appendHeader(md, "argos_schema", SCHEMA_VERSION);
        appendHeader(md, "argos_owner", entry.owner());
        appendHeader(md, "argos_doc_type", DOC_TYPE_RUNBOOK);
        appendHeader(md, "argos_generated_at", generatedAt.toString());
        appendHeader(md, "argos_source_file", relativePath);
        md.append("---\n\n");

        md.append("# Runbook : ").append(scrubText(entry.title())).append("\n\n");
        md.append("- **Identifiant** : `").append(scrubText(entry.id())).append("`\n");
        md.append("- **Propriétaire** : `").append(scrubText(entry.owner())).append("`\n");
        md.append("- **Portée** : `").append(entry.effectiveScope().name()).append("`\n");
        if (entry.reviewedBy() != null && !entry.reviewedBy().isBlank()) {
            md.append("- **Approuvé par** : ").append(scrubText(entry.reviewedBy())).append("\n");
        }
        md.append("- **Approuvé le** : ").append(generatedAt).append("\n");
        if (!entry.triggers().isEmpty()) {
            md.append("- **Déclencheurs** : ");
            for (int i = 0; i < entry.triggers().size(); i++) {
                if (i > 0) md.append(", ");
                md.append('`').append(scrubText(entry.triggers().get(i))).append('`');
            }
            md.append('\n');
        }

        md.append("\n## Procédure\n\n").append(scrubText(entry.markdown())).append("\n");
        String evidence = scrubText(entry.evidence());
        if (!evidence.isBlank()) {
            md.append("\n## Provenance\n\n").append(evidence).append("\n");
        }
        return md.toString();
    }

    private void writeAtomic(Path target, String content) {
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = Files.createTempFile(parent, ".rag-export-", ".tmp");
            try {
                Files.writeString(tmp, content, StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException | RuntimeException ex) {
                Files.deleteIfExists(tmp);
                throw ex;
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Impossible d'écrire le document Argos RAG " + target, ex);
        }
    }

    private int pruneSubtree(Path dir, Set<Path> keep) {
        Path normalizedDir = dir.toAbsolutePath().normalize();
        if (!normalizedDir.startsWith(rootDir) || !Files.isDirectory(normalizedDir)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> walk = Files.walk(normalizedDir, 4)) {
            List<Path> candidates = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .toList();
            for (Path file : candidates) {
                Path normalizedFile = file.toAbsolutePath().normalize();
                if (normalizedFile.startsWith(rootDir) && !keep.contains(normalizedFile) && Files.deleteIfExists(normalizedFile)) {
                    removed++;
                }
            }
        } catch (IOException ex) {
            log.warn("Échec du nettoyage des fichiers obsolètes sous {} : {}", normalizedDir, ex.getMessage());
        }
        return removed;
    }

    private long countMarkdownFiles(Path dir) {
        Path normalized = dir.toAbsolutePath().normalize();
        if (!normalized.startsWith(rootDir) || !Files.isDirectory(normalized)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(normalized, 4)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .count();
        } catch (IOException ex) {
            return 0;
        }
    }

    private Path resolveUnderRoot(String relativePath) {
        Path resolved = rootDir.resolve(relativePath).toAbsolutePath().normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new IllegalArgumentException("Chemin d'export hors répertoire racine : " + relativePath);
        }
        return resolved;
    }

    private String scrubText(String value) {
        if (value == null || value.isBlank()) return "";
        return scrubber.scrub(value).text().strip();
    }

    private void appendHeader(StringBuilder md, String key, String rawValue) {
        if (rawValue == null || rawValue.isBlank()) return;
        String scrubbed = scrubText(rawValue);
        StringBuilder clean = new StringBuilder(Math.min(scrubbed.length(), MAX_HEADER_VALUE));
        for (int i = 0; i < scrubbed.length() && clean.length() < MAX_HEADER_VALUE; i++) {
            char c = scrubbed.charAt(i);
            if (c >= 0x20 && c != 0x7f) {
                if (c == '\\' || c == '"') {
                    clean.append('\\');
                }
                clean.append(c);
            }
        }
        if (!clean.isEmpty()) {
            md.append(key).append(": \"").append(clean).append("\"\n");
        }
    }

    static String explicitComponentId(Map<String, String> scope) {
        if (scope == null || scope.isEmpty()) return null;
        for (String key : COMPONENT_KEYS) {
            String value = scope.get(key);
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return null;
    }

    static String sanitizeSegment(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = SAFE_SEGMENT.matcher(raw.strip()).replaceAll("_");
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.equals("..")) {
            return null;
        }
        return cleaned.length() > 120 ? cleaned.substring(0, 120) : cleaned;
    }

    private void recordMetric(String docType, String outcome) {
        if (meters == null) return;
        Counter.builder("kex.argos.rag.feedback.exports")
                .tag("doc_type", docType)
                .tag("outcome", outcome)
                .register(meters)
                .increment();
    }
}
