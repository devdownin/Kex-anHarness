// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.isolation.IsolatedStdioCommand;
import com.kex.agent.tools.ToolControlProperties;
import com.kex.agent.tools.ToolInvocationPolicy;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.customizer.McpAsyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

/** Catalogue des serveurs MCP déclarés au démarrage et administrés à chaud depuis la console. */
public class McpToolCatalog implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(McpToolCatalog.class);
    private static final String CLIENT_NAME_SEPARATOR = " - ";
    private static final String CIRCUIT_BREAKER_PREFIX = "mcp-tool-";

    /**
     * Le disjoncteur d'une connexion : le même nom sert l'appel direct et le chemin que le modèle
     * emprunte, pour qu'un serveur en panne n'ait qu'un seul état à ouvrir.
     */
    public static String circuitBreakerName(String connection) {
        return CIRCUIT_BREAKER_PREFIX + connection;
    }
    private static final String STALE_CATALOG = "Actualisation impossible. Le dernier catalogue est conservé.";
    private static final Set<String> FORBIDDEN_HEADERS = Set.of("host", "content-length", "connection");

    private final List<McpCatalogClient> clients;
    private final Set<String> staticConnections;
    private final Map<String, McpCatalogClient> dynamicClients = new ConcurrentHashMap<>();
    private final Map<String, McpServerRegistration> definitions = new ConcurrentHashMap<>();
    private final Map<String, Instant> secretRotations = new ConcurrentHashMap<>();
    private final Map<String, ArrayDeque<McpHealthSample>> healthHistory = new ConcurrentHashMap<>();
    private final Map<String, Map<String, McpToolInfo>> toolSnapshots = new ConcurrentHashMap<>();
    private final Map<String, McpToolDiff> toolDiffs = new ConcurrentHashMap<>();
    private final Map<String, McpServerInfo> catalogSnapshots = new ConcurrentHashMap<>();
    private static final Duration DYNAMIC_TOOLS_TTL = Duration.ofSeconds(30);
    private record CachedTools(McpCatalogClient client, Instant at, List<McpToolInfo> tools) { }
    private final Map<String, CachedTools> dynamicTools = new ConcurrentHashMap<>();
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final ObservationRegistry observationRegistry;
    private final MeterRegistry meterRegistry;
    private final Map<String, CircuitBreaker> circuitBreakers;
    private final Retry retry;
    private final ObjectMapper objectMapper;
    private final McpRuntimeProperties properties;
    private final ToolInvocationPolicy toolPolicy;
    private final McpConnectionWatch watch;
    private com.kex.agent.tools.DeclaredToolHints hints;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void hints(com.kex.agent.tools.DeclaredToolHints hints) {
        this.hints = hints;
    }
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void events(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }
    private final EncryptedMcpServerStore store;
    private final Map<McpCatalogClient, IsolatedStdioCommand> isolatedProcesses = new ConcurrentHashMap<>();

    public McpToolCatalog(List<McpSyncClient> clients, ObservationRegistry observationRegistry,
                          CircuitBreakerRegistry circuitBreakerRegistry, RetryRegistry retryRegistry,
                          MeterRegistry meterRegistry) {
        this(clients, observationRegistry, circuitBreakerRegistry, retryRegistry, meterRegistry,
                new ObjectMapper(), new McpRuntimeProperties(".kex/mcp-servers.enc", "",
                        Duration.ofSeconds(30), 50, List.of()));
    }

    public McpToolCatalog(List<McpSyncClient> clients, ObservationRegistry observationRegistry,
                          CircuitBreakerRegistry circuitBreakerRegistry, RetryRegistry retryRegistry,
                          MeterRegistry meterRegistry, ObjectMapper objectMapper,
                          McpRuntimeProperties properties) {
        this(clients, observationRegistry, circuitBreakerRegistry, retryRegistry, meterRegistry,
                objectMapper, properties, new ToolInvocationPolicy(ToolControlProperties.defaults(), objectMapper));
    }

    public McpToolCatalog(List<McpSyncClient> clients, ObservationRegistry observationRegistry,
                          CircuitBreakerRegistry circuitBreakerRegistry, RetryRegistry retryRegistry,
                          MeterRegistry meterRegistry, ObjectMapper objectMapper,
                          McpRuntimeProperties properties, ToolInvocationPolicy toolPolicy) {
        this(clients, List.of(), observationRegistry, circuitBreakerRegistry, retryRegistry, meterRegistry,
                objectMapper, properties, toolPolicy);
    }

    /**
     * Les connexions déclarées en 2026-07-28 ({@code protocol: MODERN}) rejoignent les clients 2025
     * derrière la même interface : le catalogue, ses disjoncteurs, sa santé et ses appels directs
     * ne savent pas quelle époque parle chaque serveur, et n'ont pas à le savoir.
     */
    public McpToolCatalog(List<McpSyncClient> legacyClients,
                          List<org.springframework.ai.mcp.modern.client.SyncModernMcpConnection> modernConnections,
                          ObservationRegistry observationRegistry,
                          CircuitBreakerRegistry circuitBreakerRegistry, RetryRegistry retryRegistry,
                          MeterRegistry meterRegistry, ObjectMapper objectMapper,
                          McpRuntimeProperties properties, ToolInvocationPolicy toolPolicy) {
        List<McpCatalogClient> clients = new java.util.ArrayList<>();
        legacyClients.forEach(client -> clients.add(McpCatalogClient.legacy(client)));
        modernConnections.forEach(connection -> clients.add(new ModernCatalogClient(connection)));
        this.toolPolicy = toolPolicy;
        this.clients = new CopyOnWriteArrayList<>(clients);
        this.staticConnections = clients.stream().map(McpToolCatalog::connectionName).collect(Collectors.toSet());
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.observationRegistry = observationRegistry;
        this.meterRegistry = meterRegistry;
        this.retry = retryRegistry.retry("mcp-tool");
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.watch = new McpConnectionWatch(properties.connectWait());
        this.store = new EncryptedMcpServerStore(objectMapper, properties);
        this.circuitBreakers = new ConcurrentHashMap<>();

        clients.forEach(client -> registerInfrastructure(connectionName(client), client, true));
        restore();
    }

    public List<McpServerInfo> servers() {
        initializePending();
        return clients.stream().map(this::describe).toList();
    }

    /**
     * Les connexions déclarées qui ne servent pas leurs outils en ce moment, avec la cause. Sans cette
     * liste, le modèle voyait seulement des outils en moins et répondait comme s'ils n'existaient pas.
     */
    public List<McpOutage> outages() {
        List<McpOutage> outages = new ArrayList<>();
        clients.forEach(client -> outageOf(connectionName(client)).ifPresent(outages::add));
        // Une connexion ajoutée à chaud dont la reprise a échoué n'a pas de client : sa définition reste.
        definitions.values().stream()
                .filter(definition -> definition.enabled() && !dynamicClients.containsKey(definition.connection()))
                .forEach(definition -> outageOf(definition.connection()).ifPresent(outages::add));
        return List.copyOf(outages);
    }

    private Optional<McpOutage> outageOf(String connection) {
        Optional<McpOutage> recorded = watch.outage(connection);
        if (recorded.isPresent()) return recorded;
        CircuitBreaker breaker = circuitBreakers.get(connection);
        return breaker != null && breaker.getState() == CircuitBreaker.State.OPEN
                ? Optional.of(McpOutage.of(connection, McpOutage.Cause.SUSPENDED, null)) : Optional.empty();
    }

    /** Vrai si la poignée de main de cette connexion a abouti ; lister ses outils ne l'attendra pas. */
    public boolean isReady(String connection) {
        return find(connection).map(McpCatalogClient::isInitialized).orElse(false);
    }

    /** Un listing d'outils refusé alors que la connexion est ouverte : ses outils manquent tout autant. */
    public void discoveryFailed(String connection, RuntimeException failure) {
        watch.failed(connection, failure);
    }

    public void discoverySucceeded(String connection) {
        watch.recovered(connection);
    }

    /** Une erreur de découverte ne doit pas être interprétée comme un outil absent. */
    public boolean announcesTool(String connection, String tool) {
        return listToolsStrict(client(connection)).stream().anyMatch(candidate -> tool.equals(candidate.name()));
    }

    /** Découverte fraîche pour les diagnostics, sans accepter un catalogue périmé. */
    public List<McpToolInfo> discoverTools(String connection) {
        McpCatalogClient selected = client(connection);
        if (!selected.isInitialized()) throw new McpServerUnavailableException(connection, new IllegalStateException("Handshake incomplet"));
        return listToolsStrict(selected);
    }

    /** Le client créé ici est déjà le test de connexion : rien n'est enregistré avant le handshake. */
    public synchronized McpServerInfo register(McpServerRegistration registration) {
        McpServerRegistration normalized = normalize(registration);
        assertConnectionAvailable(normalized.connection());
        long started = System.nanoTime();
        McpCatalogClient candidate = createClient(normalized);
        try {
            candidate.initialize();
            McpServerInfo info = describeCandidate(normalized.connection(), candidate);
            recordHealth(normalized.connection(), true, elapsed(started), "Handshake et catalogue disponibles");
            definitions.put(normalized.connection(), normalized);
            secretRotations.put(normalized.connection(), Instant.now());
            try {
                persist();
            }
            catch (RuntimeException ex) {
                definitions.remove(normalized.connection());
                secretRotations.remove(normalized.connection());
                throw ex;
            }
            if (normalized.enabled()) install(normalized.connection(), candidate);
            else closeClient(candidate);
            return info;
        }
        catch (RuntimeException ex) {
            if (!dynamicClients.containsKey(normalized.connection())) closeClient(candidate);
            recordHealth(normalized.connection(), false, elapsed(started), diagnosticMessage(ex));
            if (ex instanceof McpStorageException) throw ex;
            throw new McpServerUnavailableException(normalized.connection(), ex);
        }
    }

    public McpConnectionTestResult test(McpServerRegistration registration) {
        McpServerRegistration normalized = withStoredSecrets(normalize(registration));
        long started = System.nanoTime();
        McpCatalogClient candidate = createClient(normalized);
        try {
            McpSchema.InitializeResult result = candidate.initialize();
            McpSchema.Implementation info = candidate.getServerInfo();
            List<String> tools = listTools(candidate).stream().map(McpToolInfo::name).toList();
            long latency = elapsed(started);
            recordHealth(normalized.connection(), true, latency, "Connexion testée avec succès");
            return new McpConnectionTestResult(true, info == null ? null : info.name(),
                    info == null ? null : info.version(), result == null ? null : result.protocolVersion(),
                    latency, tools, tools.size() + " outil(s) découvert(s)");
        }
        catch (RuntimeException ex) {
            long latency = elapsed(started);
            recordHealth(normalized.connection(), false, latency, diagnosticMessage(ex));
            return new McpConnectionTestResult(false, null, null, null, latency, List.of(),
                    diagnosticMessage(ex));
        }
        finally {
            closeClient(candidate);
        }
    }

    public synchronized McpRuntimeServerView update(String connection, McpServerRegistration registration) {
        McpServerRegistration previous = requireDynamic(connection);
        if (!connection.equals(registration.connection())) {
            throw new IllegalArgumentException("Le nom de connexion ne peut pas être modifié");
        }
        McpServerRegistration normalized = withStoredSecrets(normalize(registration));
        McpCatalogClient candidate = createClient(normalized);
        long started = System.nanoTime();
        try {
            candidate.initialize();
            recordHealth(connection, true, elapsed(started), "Configuration mise à jour et testée");
            definitions.put(connection, normalized);
            try {
                persist();
            }
            catch (RuntimeException ex) {
                definitions.put(connection, previous);
                throw ex;
            }
            deactivate(connection);
            catalogSnapshots.remove(connection);
            if (normalized.enabled()) install(connection, candidate);
            else closeClient(candidate);
            return runtimeView(connection);
        }
        catch (RuntimeException ex) {
            if (!dynamicClients.containsValue(candidate)) closeClient(candidate);
            recordHealth(connection, false, elapsed(started), diagnosticMessage(ex));
            if (ex instanceof McpStorageException) throw ex;
            throw new McpServerUnavailableException(connection, ex);
        }
    }

    public synchronized McpRuntimeServerView setEnabled(String connection, boolean enabled) {
        McpServerRegistration current = requireDynamic(connection);
        if (current.enabled() == enabled) return runtimeView(connection);
        McpServerRegistration changed = copyWith(current, enabled, current.bearerToken(), current.headers(),
                current.environment());
        McpCatalogClient candidate = null;
        if (enabled) {
            candidate = createClient(changed);
            try {
                candidate.initialize();
            }
            catch (RuntimeException ex) {
                closeClient(candidate);
                throw new McpServerUnavailableException(connection, ex);
            }
        }
        definitions.put(connection, changed);
        try {
            persist();
        }
        catch (RuntimeException ex) {
            definitions.put(connection, current);
            if (candidate != null) closeClient(candidate);
            throw ex;
        }
        if (enabled) install(connection, candidate);
        else deactivate(connection);
        return runtimeView(connection);
    }

    public synchronized McpRuntimeServerView rotateSecret(String connection, McpSecretRotation rotation) {
        McpServerRegistration current = requireDynamic(connection);
        Map<String, String> headers = rotation.headers().isEmpty() ? current.headers() : rotation.headers();
        Map<String, String> environment = rotation.environment().isEmpty()
                ? current.environment() : rotation.environment();
        String bearer = rotation.bearerToken() == null ? current.bearerToken() : rotation.bearerToken();
        McpServerRegistration changed = copyWith(current, current.enabled(), bearer, headers, environment);
        McpCatalogClient candidate = createClient(changed);
        long started = System.nanoTime();
        Instant previousRotation = secretRotations.get(connection);
        try {
            candidate.initialize();
            recordHealth(connection, true, elapsed(started), "Nouveaux secrets validés");
            Instant rotatedAt = Instant.now();
            definitions.put(connection, changed);
            secretRotations.put(connection, rotatedAt);
            try {
                persist();
            }
            catch (RuntimeException ex) {
                definitions.put(connection, current);
                if (previousRotation == null) secretRotations.remove(connection);
                else secretRotations.put(connection, previousRotation);
                throw ex;
            }
            catalogSnapshots.remove(connection);
            if (changed.enabled()) {
                deactivate(connection);
                install(connection, candidate);
            }
            else closeClient(candidate);
        }
        catch (RuntimeException ex) {
            closeClient(candidate);
            recordHealth(connection, false, elapsed(started), diagnosticMessage(ex));
            throw new McpServerUnavailableException(connection, ex);
        }
        return runtimeView(connection);
    }

    public synchronized void unregister(String connection) {
        McpServerRegistration previous = requireDynamic(connection);
        Instant previousRotation = secretRotations.remove(connection);
        definitions.remove(connection);
        try {
            persist();
        }
        catch (RuntimeException ex) {
            definitions.put(connection, previous);
            if (previousRotation != null) secretRotations.put(connection, previousRotation);
            throw ex;
        }
        deactivate(connection);
        watch.recovered(connection);
        healthHistory.remove(connection);
        toolSnapshots.remove(connection);
        toolDiffs.remove(connection);
        circuitBreakers.remove(connection);
        catalogSnapshots.remove(connection);
    }

    public List<McpRuntimeServerView> runtimeServers() {
        return definitions.keySet().stream().sorted().map(this::runtimeView).toList();
    }

    /** Inspection ponctuelle : une connexion désactivée reste indisponible pour l'agent. */
    public McpServerInfo inspect(String connection) {
        return inspect(connection, false);
    }

    public McpServerInfo inspect(String connection, boolean refresh) {
        return isDeclared(connection) ? inspectDeclared(connection) : inspectManaged(connection, refresh);
    }

    /** Vrai pour une connexion écrite dans la configuration : elle se consulte ici, elle se modifie là-bas. */
    private boolean isDeclared(String connection) {
        return staticConnections.contains(connection) && !definitions.containsKey(connection);
    }

    /**
     * Le client d'une connexion déclarée est ouvert et partagé avec l'agent : il se relit à chaque
     * fois, sans en créer un second ni le fermer. Hors du verrou des modifications : un serveur lent
     * ne doit pas bloquer l'administration des autres.
     */
    private McpServerInfo inspectDeclared(String connection) {
        try {
            McpServerInfo snapshot = snapshotOf(connection, client(connection));
            catalogSnapshots.put(connection, snapshot);
            return visibleSnapshot(connection, snapshot, false, false, null);
        }
        catch (RuntimeException ex) {
            McpServerInfo previous = catalogSnapshots.get(connection);
            if (previous != null) return visibleSnapshot(connection, previous, true, true, STALE_CATALOG);
            throw ex instanceof McpServerUnavailableException ? ex : new McpServerUnavailableException(connection, ex);
        }
    }

    private synchronized McpServerInfo inspectManaged(String connection, boolean refresh) {
        McpServerRegistration definition = requireDynamic(connection);
        McpServerInfo previous = catalogSnapshots.get(connection);
        if (!refresh && previous != null) return visibleSnapshot(connection, previous, true, previous.stale(), previous.refreshError());
        McpCatalogClient candidate = null;
        try {
            candidate = createClient(definition);
            candidate.initialize();
            McpServerInfo snapshot = snapshotOf(connection, candidate);
            catalogSnapshots.put(connection, snapshot);
            return visibleSnapshot(connection, snapshot, false, false, null);
        }
        catch (RuntimeException ex) {
            if (previous != null) {
                McpServerInfo stale = visibleSnapshot(connection, previous, true, true,
                        STALE_CATALOG);
                // Conserver aussi l'échec : rouvrir le panneau ne doit pas annoncer des données fraîches.
                catalogSnapshots.put(connection, new McpServerInfo(previous.connection(), previous.serverName(),
                        previous.version(), previous.protocolVersion(), previous.initialized(), previous.circuitBreakerState(),
                        previous.tools(), previous.reportedToolCount(), previous.resources(), previous.resourceTemplates(),
                        previous.prompts(), previous.supportedCapabilities(), previous.retrievedAt(), true, true, stale.refreshError()));
                return stale;
            }
            throw new McpServerUnavailableException(connection, ex);
        }
        finally {
            if (candidate != null) closeClient(candidate);
        }
    }

    /** Outils, ressources, modèles et prompts annoncés, sans lire aucun contenu ni rien exécuter. */
    private McpServerInfo snapshotOf(String connection, McpCatalogClient client) {
        McpSchema.Implementation info = client.getServerInfo();
        McpSchema.InitializeResult initialization = client.getCurrentInitializationResult();
        var capabilities = client.getServerCapabilities();
        List<String> supported = new ArrayList<>();
        List<McpToolInfo> tools = List.of();
        List<McpResourceInfo> resources = List.of();
        List<McpResourceTemplateInfo> templates = List.of();
        List<McpPromptInfo> prompts = List.of();
        if (capabilities != null && capabilities.tools() != null) {
            supported.add("tools");
            tools = listToolsStrict(client);
        }
        if (capabilities != null && capabilities.resources() != null) {
            supported.add("resources");
            resources = inspectResources(client);
            templates = inspectResourceTemplates(client);
        }
        if (capabilities != null && capabilities.prompts() != null) {
            supported.add("prompts");
            prompts = inspectPrompts(client);
        }
        return new McpServerInfo(connection, info == null ? null : info.name(),
                info == null ? null : info.version(),
                initialization == null ? null : initialization.protocolVersion(),
                client.isInitialized(), null, tools, tools.size(), resources, templates, prompts,
                List.copyOf(supported), Instant.now(), false, false, null);
    }

    private McpServerInfo visibleSnapshot(String connection, McpServerInfo snapshot,
                                          boolean cached, boolean stale, String error) {
        CircuitBreaker breaker = circuitBreakers.get(connection);
        return new McpServerInfo(connection, snapshot.serverName(), snapshot.version(), snapshot.protocolVersion(),
                snapshot.initialized(), breaker == null ? null : breaker.getState().name(),
                snapshot.tools().stream().filter(tool -> isToolAllowed(connection, tool.name())).toList(),
                snapshot.reportedToolCount(), snapshot.resources(), snapshot.resourceTemplates(), snapshot.prompts(),
                snapshot.supportedCapabilities(), snapshot.retrievedAt(), cached, stale, error)
                .withOutage(outageOf(connection).orElse(null));
    }

    private static List<McpResourceInfo> inspectResources(McpCatalogClient client) {
        return catalogPages(client::listResources, McpSchema.ListResourcesResult::resources,
                McpSchema.ListResourcesResult::nextCursor).stream()
                .map(resource -> new McpResourceInfo(resource.uri(), resource.name(), resource.description(),
                        resource.mimeType(), resource.size())).toList();
    }

    private static List<McpResourceTemplateInfo> inspectResourceTemplates(McpCatalogClient client) {
        return catalogPages(client::listResourceTemplates, McpSchema.ListResourceTemplatesResult::resourceTemplates,
                McpSchema.ListResourceTemplatesResult::nextCursor).stream()
                .map(template -> new McpResourceTemplateInfo(template.uriTemplate(), template.name(),
                        template.description(), template.mimeType())).toList();
    }

    private static List<McpPromptInfo> inspectPrompts(McpCatalogClient client) {
        return catalogPages(client::listPrompts, McpSchema.ListPromptsResult::prompts,
                McpSchema.ListPromptsResult::nextCursor).stream()
                .map(prompt -> new McpPromptInfo(prompt.name(), prompt.description(),
                        prompt.arguments() == null ? List.of() : prompt.arguments().stream()
                                .map(argument -> new McpPromptInfo.Argument(argument.name(), argument.description(),
                                        Boolean.TRUE.equals(argument.required()))).toList())).toList();
    }

    private static <T, R> List<T> catalogPages(Function<String, R> fetch, Function<R, List<T>> items,
                                              Function<R, String> nextCursor) {
        List<T> result = new ArrayList<>();
        Set<String> cursors = new HashSet<>();
        String cursor = null;
        for (int page = 0; page < 100; page++) {
            R response = fetch.apply(cursor);
            List<T> rows = items.apply(response);
            if (rows == null) throw new IllegalStateException("Réponse de catalogue MCP invalide");
            result.addAll(rows);
            cursor = nextCursor.apply(response);
            if (!StringUtils.hasText(cursor)) return List.copyOf(result);
            if (!cursors.add(cursor)) throw new IllegalStateException("Curseur MCP répété");
        }
        throw new IllegalStateException("Catalogue MCP trop paginé");
    }

    /** Conservé pour les clients de la première API runtime. */
    public List<String> dynamicConnectionNames() {
        return definitions.keySet().stream().sorted().toList();
    }

    /**
     * Lu à chaque requête de conversation, par {@link DynamicMcpToolCallbackProvider} : sans cache,
     * chaque message rejouait {@code tools/list}, en série, sur chaque serveur ajouté à chaud. Les
     * connexions déclarées au démarrage, elles, passent par le cache de Spring AI. Le cache se vide
     * si le client change (modification, rotation, réactivation), au rafraîchissement et sur
     * {@code notifications/tools/list_changed} ; sinon il vieillit en {@link #DYNAMIC_TOOLS_TTL}.
     */
    public List<McpServerInfo> dynamicServers() {
        return dynamicClients.entrySet().stream()
                .filter(entry -> definitions.get(entry.getKey()).enabled())
                .map(entry -> describeCandidate(entry.getKey(), entry.getValue(), cachedTools(entry.getKey(), entry.getValue())))
                .toList();
    }

    private List<McpToolInfo> cachedTools(String connection, McpCatalogClient client) {
        Instant now = Instant.now();
        CachedTools cached = dynamicTools.get(connection);
        if (cached != null && cached.client() == client && cached.at().plus(DYNAMIC_TOOLS_TTL).isAfter(now)) {
            return cached.tools();
        }
        List<McpToolInfo> tools = listTools(client);
        // Un listing en échec rend une liste vide : la retenir masquerait le serveur pendant tout le TTL.
        if (!tools.isEmpty()) dynamicTools.put(connection, new CachedTools(client, now, tools));
        return tools;
    }

    public McpServerDiagnostics refresh(String connection) {
        return isDeclared(connection) ? refreshDeclared(connection) : refreshManaged(connection);
    }

    private McpServerDiagnostics refreshDeclared(String connection) {
        long started = System.nanoTime();
        try {
            List<McpToolInfo> tools = listToolsStrict(client(connection));
            compareWithSnapshot(connection, tools, Instant.now());
            watch.recovered(connection);
            recordHealth(connection, true, elapsed(started), "Catalogue d'outils rafraîchi");
            // Le chemin du modèle lit le cache de Spring AI, pas ce catalogue : sans cet avis, la console
            // montrerait les nouveaux outils pendant que l'agent garderait les anciens. En 2026, la fraîcheur
            // est celle que le serveur annonce avec sa liste : Spring AI ne laisse pas l'écourter d'ici.
            if (events != null) events.publishEvent(new org.springframework.ai.mcp.McpToolsChangedEvent(connection, List.of()));
        }
        catch (RuntimeException ex) {
            // Un handshake refusé a déjà sa cause dans la veille ; un listing refusé, pas encore.
            if (isReady(connection)) watch.failed(connection, ex);
            recordHealth(connection, false, elapsed(started), outageOf(connection)
                    .map(outage -> outage.cause().label()).orElseGet(() -> diagnosticMessage(ex)));
            throw ex instanceof McpServerUnavailableException ? ex : new McpServerUnavailableException(connection, ex);
        }
        return diagnostics(connection);
    }

    /** Le premier relevé sert de référence : le comparer à rien annoncerait tous les outils comme ajoutés. */
    private void compareWithSnapshot(String connection, List<McpToolInfo> tools, Instant comparedAt) {
        Map<String, McpToolInfo> current = indexTools(tools);
        Map<String, McpToolInfo> previous = toolSnapshots.put(connection, current);
        toolDiffs.put(connection, compareTools(previous == null ? current : previous, current, comparedAt));
    }

    private synchronized McpServerDiagnostics refreshManaged(String connection) {
        McpServerRegistration definition = requireDynamic(connection);
        long started = System.nanoTime();
        if (!definition.enabled()) {
            McpConnectionTestResult result = test(definition);
            if (!result.success()) {
                throw new McpServerUnavailableException(connection, new IllegalStateException(result.message()));
            }
            return diagnostics(connection);
        }
        McpCatalogClient client = dynamicClients.get(connection);
        try {
            List<McpToolInfo> tools = listToolsStrict(client);
            Instant comparedAt = Instant.now();
            compareWithSnapshot(connection, tools, comparedAt);
            if (!tools.isEmpty()) dynamicTools.put(connection, new CachedTools(client, comparedAt, tools));
            else dynamicTools.remove(connection);
            recordHealth(connection, true, elapsed(started), "Catalogue d'outils rafraîchi");
        }
        catch (RuntimeException ex) {
            recordHealth(connection, false, elapsed(started), diagnosticMessage(ex));
            throw new McpServerUnavailableException(connection, ex);
        }
        return diagnostics(connection);
    }

    public McpServerDiagnostics diagnostics(String connection) {
        if (isDeclared(connection)) {
            McpCatalogClient shared = find(connection).orElseThrow(() -> new UnknownMcpServerException(connection));
            // Ni transport ni capacités : ils sont dans la configuration, que ce catalogue ne relit pas.
            return new McpServerDiagnostics(connection, null, true, shared.isInitialized() && outageOf(connection).isEmpty(),
                    listTools(shared).size(), toolDiffs.getOrDefault(connection, McpToolDiff.empty(Instant.now())),
                    conflictsFor(connection), Map.of(), history(connection));
        }
        McpServerRegistration definition = requireDynamic(connection);
        McpCatalogClient client = dynamicClients.get(connection);
        int toolCount = client == null ? 0 : listTools(client).size();
        return new McpServerDiagnostics(connection, definition.transport(), definition.enabled(),
                client != null && client.isInitialized(), toolCount,
                toolDiffs.getOrDefault(connection, McpToolDiff.empty(Instant.now())), conflictsFor(connection),
                definition.capabilityMappings(), history(connection));
    }

    public McpConfigurationBundle exportConfiguration() {
        return new McpConfigurationBundle(1, definitions.values().stream()
                .sorted(Comparator.comparing(McpServerRegistration::connection))
                .map(McpServerRegistration::withoutSecrets)
                .toList());
    }

    public synchronized List<McpRuntimeServerView> importConfiguration(McpConfigurationBundle bundle) {
        if (bundle.version() != 1) throw new IllegalArgumentException("Version d'import MCP non prise en charge");
        Set<String> incoming = new HashSet<>();
        for (McpServerRegistration registration : bundle.servers()) {
            McpServerRegistration normalized = normalize(registration);
            if (!incoming.add(normalized.connection()) || staticConnections.contains(normalized.connection())
                    || definitions.containsKey(normalized.connection())) {
                throw new IllegalArgumentException("Conflit de connexion MCP : " + normalized.connection());
            }
        }
        List<String> added = new ArrayList<>();
        bundle.servers().forEach(registration -> {
            McpServerRegistration normalized = normalize(registration);
            definitions.put(normalized.connection(), copyWith(normalized, false, null,
                    nonBlankEntries(normalized.headers()), nonBlankEntries(normalized.environment())));
            added.add(normalized.connection());
        });
        try {
            persist();
        }
        catch (RuntimeException ex) {
            added.forEach(definitions::remove);
            throw ex;
        }
        return runtimeServers();
    }

    public Map<String, Object> storageStatus() {
        return Map.of("encryptedPersistence", store.enabled(), "configuredServers", definitions.size());
    }

    public boolean isReadOnly(String connection, String tool) {
        return isToolAllowed(connection, tool) && toolPolicy.isReadOnly(callbackPrefix(connection) + "__" + tool);
    }

    public boolean isToolAllowed(String connection, String tool) {
        if (toolPolicy.isDenied(callbackPrefix(connection) + "__" + tool)) return false;
        McpServerRegistration definition = definitions.get(connection);
        return definition == null || definition.allowedTools().isEmpty() || definition.allowedTools().contains(tool);
    }

    public String capability(String connection, String tool) {
        McpServerRegistration definition = definitions.get(connection);
        return definition == null ? null : definition.capabilityMappings().get(tool);
    }

    /** Invocation directe avec permission, observation, réessai et disjoncteur par connexion. */
    public McpToolResult call(String connection, String tool, Map<String, Object> arguments) {
        return call(connection, tool, arguments, Map.of());
    }

    public McpToolResult call(String connection, String tool, Map<String, Object> arguments, Map<String, Object> budgetContext) {
        if (!isToolAllowed(connection, tool)) throw new McpToolForbiddenException(connection, tool);
        return invoke(connection, tool, arguments, budgetContext);
    }

    /**
     * Appel d'une action de supervision liée par l'administrateur et approuvée : seul chemin vers un
     * outil {@code governed-only}. Un refus absolu ({@code denied}) ou une liste blanche du serveur
     * l'arrêtent comme partout ailleurs.
     */
    public McpToolResult callGoverned(String connection, String tool, Map<String, Object> arguments) {
        if (!isToolAllowed(connection, tool) && !isGovernedOnly(connection, tool)) {
            throw new McpToolForbiddenException(connection, tool);
        }
        return invoke(connection, tool, arguments, Map.of());
    }

    /** Vrai quand l'outil n'est appelable que par une action de supervision approuvée. */
    public boolean isGovernedOnly(String connection, String tool) {
        if (!toolPolicy.isGovernedOnly(callbackPrefix(connection) + "__" + tool)) return false;
        McpServerRegistration definition = definitions.get(connection);
        return definition == null || definition.allowedTools().isEmpty() || definition.allowedTools().contains(tool);
    }

    private McpToolResult invoke(String connection, String tool, Map<String, Object> arguments,
                                 Map<String, Object> budgetContext) {
        toolPolicy.check(callbackPrefix(connection) + "__" + tool, arguments);
        CircuitBreaker circuitBreaker = circuitBreakerFor(connection);
        Supplier<McpToolResult> invocation = () -> Observation.createNotStarted("kex.mcp.tool.call", observationRegistry)
                .lowCardinalityKeyValue("connection", connection)
                .lowCardinalityKeyValue("tool", tool)
                .observe(() -> {
                    com.kex.agent.agent.TokenBudgetService.chargeTool(budgetContext, connection + ":" + tool);
                    McpSchema.CallToolResult result = invokeTool(connection, tool, arguments, ToolProgress.token(budgetContext));
                    List<String> content = textOf(result.content());
                    toolPolicy.checkOutput(tool, String.join("\n", content));
                    if (result.structuredContent() != null) {
                        try {
                            toolPolicy.checkOutput(tool, objectMapper.writeValueAsString(result.structuredContent()));
                        }
                        catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                            throw new IllegalStateException("Résultat MCP non sérialisable");
                        }
                    }
                    return new McpToolResult(connection, tool, Boolean.TRUE.equals(result.isError()),
                            content, result.structuredContent());
                });
        Supplier<McpToolResult> resilient = CircuitBreaker.decorateSupplier(circuitBreaker,
                isReadOnly(connection, tool) ? Retry.decorateSupplier(retry, invocation) : invocation);
        try {
            return resilient.get();
        }
        catch (CallNotPermittedException ex) {
            throw new McpServerUnavailableException(connection, ex);
        }
    }

    /**
     * Vrai si la connexion parle MCP 2026-07-28 et que son {@code server/discover} déclare cette
     * extension. Une connexion 2025 n'a pas d'extensions : faux, sans erreur.
     */
    public boolean declaresExtension(String connection, String extension) {
        return client(connection) instanceof ModernCatalogClient modern && modern.declaresExtension(extension);
    }

    public List<McpResourceInfo> resources(String connection) {
        McpCatalogClient client = client(connection);
        if (!supportsResources(client)) return List.of();
        return client.listResources().resources().stream()
                .map(resource -> new McpResourceInfo(resource.uri(), resource.name(), resource.description(),
                        resource.mimeType(), resource.size()))
                .toList();
    }

    public List<McpResourceContent> readResource(String connection, String uri) {
        McpCatalogClient client = client(connection);
        if (!supportsResources(client)) throw new UnsupportedMcpCapabilityException(connection, "resources");
        return client.readResource(new McpSchema.ReadResourceRequest(uri)).contents().stream()
                .map(McpToolCatalog::toContent)
                .toList();
    }

    /**
     * Rend un prompt publié par le serveur. Les arguments requis sont vérifiés ici, contre la liste
     * que le serveur annonce : sans cela, un prompt rendu avec un trou (« Trace la clé  sur  »)
     * partirait tel quel dans la conversation, et le modèle comblerait le trou lui-même.
     */
    public McpPromptRendering prompt(String connection, String name, Map<String, String> arguments) {
        McpCatalogClient client = client(connection);
        if (client.getServerCapabilities() == null || client.getServerCapabilities().prompts() == null) {
            throw new UnsupportedMcpCapabilityException(connection, "prompts");
        }
        Map<String, String> given = arguments == null ? Map.of() : arguments;
        McpSchema.Prompt declared = client.listPrompts().prompts().stream()
                .filter(prompt -> prompt.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Prompt inconnu de « " + connection + " » : " + name));
        List<String> missing = declared.arguments() == null ? List.of() : declared.arguments().stream()
                .filter(argument -> Boolean.TRUE.equals(argument.required()))
                .map(McpSchema.PromptArgument::name)
                .filter(argument -> given.get(argument) == null || given.get(argument).isBlank())
                .toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Arguments requis manquants pour " + name + " : " + String.join(", ", missing));
        }
        McpSchema.GetPromptResult result = client.getPrompt(new McpSchema.GetPromptRequest(name, new LinkedHashMap<String, Object>(given)));
        List<McpPromptRendering.Message> messages = result.messages() == null ? List.of() : result.messages().stream()
                .map(message -> new McpPromptRendering.Message(message.role() == null ? "user" : message.role().name()
                        .toLowerCase(java.util.Locale.ROOT), textOf(List.of(message.content())).getFirst()))
                .toList();
        return new McpPromptRendering(connection, name, result.description(), messages);
    }

    public List<McpToolMetric> metrics() {
        Map<List<String>, List<Timer>> byConnectionAndTool = meterRegistry.find("kex.mcp.tool.call").timers().stream()
                .collect(Collectors.groupingBy(timer -> List.of(tagOrUnknown(timer, "connection"),
                        tagOrUnknown(timer, "tool"))));
        return byConnectionAndTool.entrySet().stream()
                .map(entry -> {
                    long count = entry.getValue().stream().mapToLong(Timer::count).sum();
                    double totalMs = entry.getValue().stream()
                            .mapToDouble(timer -> timer.totalTime(TimeUnit.MILLISECONDS)).sum();
                    return new McpToolMetric(entry.getKey().get(0), entry.getKey().get(1), count,
                            count == 0 ? null : totalMs / count);
                })
                .sorted(Comparator.comparing(McpToolMetric::connection).thenComparing(McpToolMetric::tool))
                .toList();
    }

    @Override
    public synchronized void close() {
        dynamicClients.values().forEach(this::closeClient);
        clients.removeAll(dynamicClients.values());
        dynamicClients.clear();
        dynamicTools.clear();
    }

    private void restore() {
        if (!store.enabled()) {
            log.info("Persistance MCP runtime désactivée : définir KEX_MCP_STORAGE_KEY pour l'activer");
            return;
        }
        for (EncryptedMcpServerStore.PersistedServer persisted : store.load()) {
            McpServerRegistration registration = normalize(persisted.registration());
            if (staticConnections.contains(registration.connection()) || definitions.putIfAbsent(
                    registration.connection(), registration) != null) {
                log.warn("Connexion MCP persistée '{}' ignorée : nom déjà utilisé", registration.connection());
                continue;
            }
            if (persisted.secretRotatedAt() != null) {
                secretRotations.put(registration.connection(), persisted.secretRotatedAt());
            }
            if (registration.enabled()) {
                try {
                    activate(registration);
                }
                catch (RuntimeException ex) {
                    recordHealth(registration.connection(), false, null, diagnosticMessage(ex));
                    watch.failed(registration.connection(), ex);
                    log.warn("Serveur MCP persisté '{}' indisponible au démarrage", registration.connection());
                }
            }
        }
    }

    private void persist() {
        store.save(definitions.values().stream()
                .sorted(Comparator.comparing(McpServerRegistration::connection))
                .map(registration -> new EncryptedMcpServerStore.PersistedServer(registration,
                        secretRotations.get(registration.connection())))
                .toList());
    }

    private void activate(McpServerRegistration registration) {
        long started = System.nanoTime();
        McpCatalogClient client = createClient(registration);
        try {
            client.initialize();
            install(registration.connection(), client);
            recordHealth(registration.connection(), true, elapsed(started), "Connexion activée");
        }
        catch (RuntimeException ex) {
            closeClient(client);
            recordHealth(registration.connection(), false, elapsed(started), diagnosticMessage(ex));
            throw new McpServerUnavailableException(registration.connection(), ex);
        }
    }

    private void install(String connection, McpCatalogClient client) {
        clients.add(client);
        dynamicClients.put(connection, client);
        toolSnapshots.putIfAbsent(connection, indexTools(listTools(client)));
        toolDiffs.putIfAbsent(connection, McpToolDiff.empty(Instant.now()));
        registerInfrastructure(connection, client, false);
        watch.recovered(connection);
    }

    private void deactivate(String connection) {
        dynamicTools.remove(connection);
        McpCatalogClient active = dynamicClients.remove(connection);
        if (active != null) {
            clients.remove(active);
            closeClient(active);
        }
    }

    private McpSchema.CallToolResult invokeTool(String connection, String tool, Map<String, Object> arguments,
                                                String progressToken) {
        McpServerRegistration registration = definitions.get(connection);
        McpSchema.CallToolRequest request = new McpSchema.CallToolRequest(tool,
                arguments == null ? Map.of() : arguments,
                progressToken == null ? null : Map.of(ToolProgress.META_KEY, progressToken));
        if (!isolated(registration)) return client(connection).callTool(request);
        if (!registration.enabled()) throw new UnknownMcpServerException(connection);
        // Discovery is persistent; tool execution always receives a new filesystem and process.
        McpCatalogClient taskClient = createClient(registration);
        try {
            taskClient.initialize();
            return taskClient.callTool(request);
        }
        finally {
            closeClient(taskClient);
        }
    }

    private boolean isolated(McpServerRegistration registration) {
        return registration != null && "STDIO".equals(registration.transport()) && properties.isolation().enabled();
    }

    private void closeClient(McpCatalogClient client) {
        IsolatedStdioCommand process = isolatedProcesses.remove(client);
        try {
            client.close();
        }
        finally {
            if (process != null) process.close();
        }
    }

    /** L'enregistrement d'une connexion ajoutée à chaud, pour qui doit la joindre autrement que par le catalogue. */
    public Optional<McpServerRegistration> registration(String connection) {
        return Optional.ofNullable(definitions.get(connection));
    }

    /**
     * Où lire {@code skills/list} sur un serveur ajouté à chaud et parlant 2026-07-28 : son URL et ses
     * en-têtes sont ceux de son enregistrement (le bearer devient {@code Authorization}), pas ceux d'une
     * propriété Spring AI. Vide pour tout autre serveur.
     */
    public Optional<McpSkillsExtensionClient.Target> skillsTarget(String connection) {
        return registration(connection)
                .filter(registration -> "MODERN".equals(registration.protocol()) && registration.url() != null)
                .map(registration -> {
                    String endpoint = StringUtils.hasText(registration.endpoint()) ? registration.endpoint().trim() : "/mcp";
                    Map<String, String> headers = new LinkedHashMap<>(registration.headers());
                    if (StringUtils.hasText(registration.bearerToken())) {
                        headers.put("Authorization", "Bearer " + registration.bearerToken());
                    }
                    return new McpSkillsExtensionClient.Target(
                            URI.create(registration.url().replaceAll("/+$", "") + endpoint), headers);
                });
    }

    private McpModernTraceContext modernTrace;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void modernTrace(McpModernTraceContext modernTrace) {
        this.modernTrace = modernTrace;
    }

    private McpCatalogClient modernClient(McpServerRegistration registration) {
        URI base = validatedBaseUrl(registration.url());
        String endpoint = StringUtils.hasText(registration.endpoint()) ? registration.endpoint().trim() : "/mcp";
        if (!endpoint.startsWith("/") || endpoint.contains("?") || endpoint.contains("#")) {
            throw new IllegalArgumentException("L'endpoint MCP doit être un chemin absolu sans query ni fragment");
        }
        validateHeaders(registration.headers());
        var transport = io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport
                .builder(URI.create(base.toString().replaceAll("/+$", "") + endpoint))
                .connectTimeout(properties.requestTimeout())
                .requestCustomizer(io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer.fromSync(
                        (request, headers, context) -> {
                            registration.headers().forEach(headers::set);
                            if (StringUtils.hasText(registration.bearerToken())) {
                                headers.set("Authorization", "Bearer " + registration.bearerToken());
                            }
                            McpModernTraceContext.headersOf(context).forEach(headers::set);
                        }))
                .build();
        var builder = io.modelcontextprotocol.modern.client.McpClient.sync(transport)
                .clientInfo(io.modelcontextprotocol.modern.McpSchema.Implementation
                        .builder("kex-agent - " + registration.connection(), "runtime").build())
                .callTimeout(properties.requestTimeout());
        if (modernTrace != null) builder.transportContextProvider(modernTrace::capture);
        var client = builder.build();
        return ModernCatalogClient.direct(registration.connection(), client);
    }

    private McpCatalogClient createClient(McpServerRegistration registration) {
        if ("MODERN".equals(registration.protocol())) return modernClient(registration);
        IsolatedStdioCommand process = isolated(registration)
                ? new IsolatedStdioCommand(properties.isolation(), registration.command(), registration.args(),
                        registration.environment()) : null;
        try {
            McpClientTransport transport = "STDIO".equals(registration.transport())
                    ? stdioTransport(registration, process) : httpTransport(registration);
            McpCatalogClient client = McpCatalogClient.legacy(McpClient.sync(transport)
                    .clientInfo(new McpSchema.Implementation("kex-agent - " + registration.connection(), "runtime"))
                    .toolsChangeConsumer(changed -> dynamicTools.remove(registration.connection()))
                    .progressConsumer(update -> ToolProgress.publish(update.progressToken(), update.progress(),
                            update.total(), update.message()))
                    .requestTimeout(properties.requestTimeout()).build());
            if (process != null) isolatedProcesses.put(client, process);
            return client;
        }
        catch (RuntimeException ex) {
            if (process != null) process.close();
            throw ex;
        }
    }

    private McpClientTransport httpTransport(McpServerRegistration registration) {
        URI base = validatedBaseUrl(registration.url());
        String endpoint = StringUtils.hasText(registration.endpoint()) ? registration.endpoint().trim() : "/mcp";
        if (!endpoint.startsWith("/") || endpoint.contains("?") || endpoint.contains("#")) {
            throw new IllegalArgumentException("L'endpoint MCP doit être un chemin absolu sans query ni fragment");
        }
        validateHeaders(registration.headers());
        var builder = HttpClientStreamableHttpTransport.builder(base.toString()).endpoint(endpoint);
        if (StringUtils.hasText(registration.bearerToken()) || !registration.headers().isEmpty()) {
            builder.asyncHttpRequestCustomizer(McpAsyncHttpClientRequestCustomizer.fromSync(
                    (request, method, uri, body, context) -> {
                        registration.headers().forEach(request::header);
                        if (StringUtils.hasText(registration.bearerToken())) {
                            request.header("Authorization", "Bearer " + registration.bearerToken());
                        }
                    }));
        }
        return builder.build();
    }

    /** Réflexion limitée à la fabrique stdio pour rester compatible avec les mappers SDK 0.x/1.x. */
    private McpClientTransport stdioTransport(McpServerRegistration registration, IsolatedStdioCommand process) {
        if (!StringUtils.hasText(registration.command())) {
            throw new IllegalArgumentException("La commande du transport STDIO est obligatoire");
        }
        try {
            Class<?> parametersType = Class.forName("io.modelcontextprotocol.client.transport.ServerParameters");
            Object builder = parametersType.getMethod("builder", String.class)
                    .invoke(null, process == null ? registration.command().trim() : process.executable());
            builder.getClass().getMethod("args", List.class).invoke(builder, process == null ? registration.args() : process.arguments());
            builder.getClass().getMethod("env", Map.class).invoke(builder, process == null ? registration.environment() : Map.of());
            Object parameters = builder.getClass().getMethod("build").invoke(builder);
            Class<?> transportType = Class.forName("io.modelcontextprotocol.client.transport.StdioClientTransport");
            for (Constructor<?> constructor : transportType.getConstructors()) {
                Object[] arguments = stdioArguments(constructor.getParameterTypes(), parameters);
                if (arguments != null) return (McpClientTransport) constructor.newInstance(arguments);
            }
            throw new IllegalStateException("Aucun constructeur STDIO MCP compatible");
        }
        catch (ClassNotFoundException | IllegalAccessException | InvocationTargetException
                | InstantiationException | NoSuchMethodException ex) {
            throw new IllegalArgumentException("Transport STDIO MCP indisponible", ex);
        }
    }

    private Object[] stdioArguments(Class<?>[] types, Object parameters) {
        if (types.length == 1 && types[0].isInstance(parameters)) return new Object[] { parameters };
        if (types.length != 2 || !types[0].isInstance(parameters)) return null;
        if (types[1].isInstance(objectMapper)) return new Object[] { parameters, objectMapper };
        try {
            Class<?> defaults = Class.forName("io.modelcontextprotocol.json.McpJsonDefaults");
            Object mapper = defaults.getMethod("getMapper").invoke(null);
            return types[1].isInstance(mapper) ? new Object[] { parameters, mapper } : null;
        }
        catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    private McpServerRegistration normalize(McpServerRegistration source) {
        String connection = source.connection().trim();
        String transport = source.transport().toUpperCase();
        if (!Set.of("HTTP", "STDIO").contains(transport)) {
            throw new IllegalArgumentException("Transport MCP inconnu : " + transport);
        }
        if (!Set.of("LEGACY", "MODERN").contains(source.protocol())) {
            throw new IllegalArgumentException("Protocole MCP inconnu : LEGACY (2025-11-25) ou MODERN (2026-07-28)");
        }
        if ("STDIO".equals(transport) && "MODERN".equals(source.protocol())) {
            throw new IllegalArgumentException("MCP 2026-07-28 ne se parle qu'en HTTP : un processus stdio reste en LEGACY");
        }
        if ("HTTP".equals(transport)) validatedBaseUrl(source.url());
        if ("STDIO".equals(transport) && !StringUtils.hasText(source.command())) {
            throw new IllegalArgumentException("La commande STDIO est obligatoire");
        }
        if ("STDIO".equals(transport) && properties.allowedStdioCommands().stream()
                .noneMatch(command -> command.equals(source.command().trim()))) {
            throw new IllegalArgumentException("Commande STDIO non autorisée ; configurez "
                    + "KEX_MCP_STDIO_ALLOWED_COMMANDS");
        }
        if ("STDIO".equals(transport) && properties.isolation().enabled()
                && !properties.isolation().images().containsKey(source.command().trim())) {
            throw new IllegalArgumentException("Aucune image d'isolation approuvée pour cette commande STDIO");
        }
        if (StringUtils.hasText(source.bearerToken()) && source.headers().keySet().stream()
                .anyMatch(name -> "authorization".equalsIgnoreCase(name))) {
            throw new IllegalArgumentException("Choisissez soit le bearer, soit l'en-tête Authorization");
        }
        validateHeaders(source.headers());
        return new McpServerRegistration(connection, transport, trimToNull(source.url()),
                StringUtils.hasText(source.endpoint()) ? source.endpoint().trim() : "/mcp",
                source.bearerToken(), source.headers(), trimToNull(source.command()), source.args(),
                source.environment(), source.enabled(), source.allowedTools(), source.capabilityMappings(),
                source.protocol());
    }

    private McpServerRegistration copyWith(McpServerRegistration source, boolean enabled, String bearer,
                                           Map<String, String> headers, Map<String, String> environment) {
        return new McpServerRegistration(source.connection(), source.transport(), source.url(), source.endpoint(),
                bearer, headers, source.command(), source.args(), environment, enabled,
                source.allowedTools(), source.capabilityMappings(), source.protocol());
    }

    /** L'UI ne relit jamais un secret : un champ laissé vide lors d'une édition conserve l'ancien. */
    private McpServerRegistration withStoredSecrets(McpServerRegistration incoming) {
        McpServerRegistration current = definitions.get(incoming.connection());
        if (current == null) return incoming;
        Map<String, String> headers = nonBlankEntries(incoming.headers());
        Map<String, String> environment = nonBlankEntries(incoming.environment());
        return copyWith(incoming, incoming.enabled(), StringUtils.hasText(incoming.bearerToken())
                        ? incoming.bearerToken() : current.bearerToken(),
                headers.isEmpty() ? current.headers() : headers,
                environment.isEmpty() ? current.environment() : environment);
    }

    private McpServerRegistration requireDynamic(String connection) {
        McpServerRegistration definition = definitions.get(connection);
        // « Inconnue » serait faux pour une connexion que la console affiche.
        if (definition == null && staticConnections.contains(connection)) throw new DeclaredMcpServerException(connection);
        if (definition == null) throw new UnknownMcpServerException(connection);
        return definition;
    }

    private void assertConnectionAvailable(String connection) {
        if (staticConnections.contains(connection) || definitions.containsKey(connection)) {
            throw new IllegalArgumentException("Une connexion MCP nommée '" + connection + "' existe déjà");
        }
    }

    private McpRuntimeServerView runtimeView(String connection) {
        McpServerRegistration registration = requireDynamic(connection);
        return new McpRuntimeServerView(connection, registration.transport(), registration.url(),
                registration.endpoint(), registration.command(), registration.args(), registration.headers().keySet(),
                registration.environment().keySet(), registration.enabled(), registration.allowedTools(),
                registration.capabilityMappings(), StringUtils.hasText(registration.bearerToken()),
                secretRotations.get(connection), registration.protocol());
    }

    private List<String> conflictsFor(String connection) {
        List<String> conflicts = new ArrayList<>();
        McpCatalogClient target = find(connection).orElse(null);
        Set<String> targetTools = target == null ? Set.of() : listTools(target).stream()
                .map(McpToolInfo::name).collect(Collectors.toSet());
        clients.forEach(otherClient -> {
            String otherConnection = connectionName(otherClient);
            if (!connection.equals(otherConnection)) {
                listTools(otherClient).stream().map(McpToolInfo::name).filter(targetTools::contains)
                        .forEach(tool -> conflicts.add("Outil '" + tool + "' aussi exposé par " + otherConnection));
                if (callbackPrefix(connection).equals(callbackPrefix(otherConnection))) {
                    conflicts.add("Préfixe d'outil identique à " + otherConnection);
                }
            }
        });
        McpServerRegistration definition = definitions.get(connection);
        if (definition == null) return conflicts.stream().distinct().sorted().toList();
        definition.allowedTools().stream().filter(tool -> !targetTools.contains(tool))
                .forEach(tool -> conflicts.add("Permission vers un outil absent : " + tool));
        definition.capabilityMappings().keySet().stream().filter(tool -> !targetTools.contains(tool))
                .forEach(tool -> conflicts.add("Capacité liée à un outil absent : " + tool));
        return conflicts.stream().distinct().sorted().toList();
    }

    static String callbackPrefix(String connection) {
        return connection.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    private List<McpHealthSample> history(String connection) {
        ArrayDeque<McpHealthSample> samples = healthHistory.get(connection);
        if (samples == null) return List.of();
        synchronized (samples) {
            return List.copyOf(samples);
        }
    }

    private void recordHealth(String connection, boolean healthy, Long latency, String message) {
        ArrayDeque<McpHealthSample> samples = healthHistory.computeIfAbsent(connection, ignored -> new ArrayDeque<>());
        synchronized (samples) {
            samples.addFirst(new McpHealthSample(Instant.now(), healthy, latency, message));
            while (samples.size() > properties.healthHistorySize()) samples.removeLast();
        }
    }

    private void registerInfrastructure(String connection, McpCatalogClient client, boolean gauge) {
        circuitBreakers.put(connection,
                circuitBreakerRegistry.circuitBreaker(circuitBreakerName(connection)));
        if (gauge) {
            Gauge.builder("kex.mcp.server.up", client, McpToolCatalog::upValue)
                    .description("1 si le client MCP est initialisé, 0 sinon")
                    .tag("connection", connection)
                    .register(meterRegistry);
        }
    }

    private CircuitBreaker circuitBreakerFor(String connection) {
        CircuitBreaker breaker = circuitBreakers.get(connection);
        if (breaker == null) throw new UnknownMcpServerException(connection);
        return breaker;
    }

    private McpCatalogClient client(String connection) {
        McpCatalogClient client = find(connection).orElseThrow(() -> new UnknownMcpServerException(connection));
        if (!client.isInitialized()) watch.open(connection, client);
        return client;
    }

    private Optional<McpCatalogClient> find(String connection) {
        return clients.stream().filter(candidate -> connection.equals(connectionName(candidate))).findFirst();
    }

    /** Retente les connexions encore fermées, en parallèle, sans dépasser {@code connect-wait}. */
    public void initializePending() {
        Map<String, McpCatalogClient> pending = new LinkedHashMap<>();
        clients.stream().filter(client -> !client.isInitialized())
                .forEach(client -> pending.put(connectionName(client), client));
        if (!pending.isEmpty()) watch.openAll(pending);
    }

    private McpServerInfo describe(McpCatalogClient client) {
        String connection = connectionName(client);
        if (!client.isInitialized()) return describeCandidate(connection, client, List.of());
        try {
            List<McpToolInfo> tools = listToolsStrict(client);
            watch.recovered(connection);
            if (!tools.isEmpty()) toolSnapshots.putIfAbsent(connection, indexTools(tools));
            return describeCandidate(connection, client, tools);
        }
        catch (RuntimeException ex) {
            // Une liste vide se lirait « ce serveur n'expose rien » ; la cause part avec elle.
            watch.failed(connection, ex);
            return describeCandidate(connection, client, List.of());
        }
    }

    private McpServerInfo describeCandidate(String connection, McpCatalogClient client) {
        return describeCandidate(connection, client, listTools(client));
    }

    private McpServerInfo describeCandidate(String connection, McpCatalogClient client, List<McpToolInfo> tools) {
        McpSchema.Implementation info = client.getServerInfo();
        McpSchema.InitializeResult initialization = client.getCurrentInitializationResult();
        CircuitBreaker breaker = circuitBreakers.get(connection);
        return new McpServerInfo(connection, info != null ? info.name() : null,
                info != null ? info.version() : null,
                initialization != null ? initialization.protocolVersion() : null,
                client.isInitialized(), breaker == null ? null : breaker.getState().name(),
                tools.stream().filter(tool -> isToolAllowed(connection, tool.name())).toList(), tools.size())
                .withOutage(outageOf(connection).orElse(null));
    }

    private static String connectionName(McpCatalogClient client) {
        return connectionName(client.getClientInfo());
    }

    /** La clé de connexion qu'un client Spring AI porte dans son nom ({@code <client> - <connexion>}). */
    public static String connectionName(McpSchema.Implementation clientInfo) {
        if (clientInfo == null || clientInfo.name() == null) return "unknown";
        int separator = clientInfo.name().lastIndexOf(CLIENT_NAME_SEPARATOR);
        return separator < 0 ? clientInfo.name() : clientInfo.name().substring(separator + CLIENT_NAME_SEPARATOR.length());
    }

    private List<McpToolInfo> listTools(McpCatalogClient client) {
        if (client == null || !client.isInitialized()) return List.of();
        try {
            return listToolsStrict(client);
        }
        catch (RuntimeException ex) {
            log.warn("Listing des outils MCP impossible pour '{}' : {}", connectionName(client), ex.getMessage());
            return List.of();
        }
    }

    private List<McpToolInfo> listToolsStrict(McpCatalogClient client) {
        if (client == null || !client.isInitialized()) return List.of();
        return catalogPages(cursor -> cursor == null ? client.listTools() : client.listTools(cursor),
                McpSchema.ListToolsResult::tools, McpSchema.ListToolsResult::nextCursor).stream()
                .map(tool -> {
                    // Les annotations sont des déclarations du serveur, distinctes de la politique Kex.
                    var declared = objectMapper.valueToTree(tool.annotations());
                    Map<String, Boolean> annotations = new LinkedHashMap<>();
                    for (String hint : List.of("readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint")) {
                        if (declared.path(hint).isBoolean()) annotations.put(hint, declared.path(hint).booleanValue());
                    }
                    // Avant isReadOnly : une déclaration mutante retire le statut que la règle accorde.
                    if (hints != null) hints.record(callbackPrefix(connectionName(client)) + "__" + tool.name(), annotations);
                    return new McpToolInfo(tool.name(), tool.description(), tool.inputSchema(), Map.copyOf(annotations),
                            isReadOnly(connectionName(client), tool.name()), declaredOutputSchema(tool));
                })
                .toList();
    }

    private Map<String, Object> declaredOutputSchema(McpSchema.Tool tool) {
        var schema = objectMapper.valueToTree(tool).path("outputSchema");
        if (!schema.isObject()) return null;
        return objectMapper.convertValue(schema, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
    }

    private static Map<String, McpToolInfo> indexTools(List<McpToolInfo> tools) {
        return tools.stream().collect(Collectors.toMap(McpToolInfo::name, tool -> tool, (first, ignored) -> first));
    }

    static McpToolDiff compareTools(Map<String, McpToolInfo> previous, Map<String, McpToolInfo> current,
                                    Instant comparedAt) {
        List<String> added = current.keySet().stream().filter(name -> !previous.containsKey(name)).sorted().toList();
        List<String> removed = previous.keySet().stream().filter(name -> !current.containsKey(name)).sorted().toList();
        List<String> schemaChanged = current.entrySet().stream()
                .filter(entry -> previous.containsKey(entry.getKey()))
                .filter(entry -> !Objects.equals(previous.get(entry.getKey()).inputSchema(),
                        entry.getValue().inputSchema())
                        || !Objects.equals(previous.get(entry.getKey()).outputSchema(), entry.getValue().outputSchema()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        return new McpToolDiff(comparedAt, added, removed, schemaChanged);
    }

    private static URI validatedBaseUrl(String value) {
        try {
            URI uri = URI.create(value == null ? "" : value.trim()).normalize();
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                    || uri.getFragment() != null) throw new IllegalArgumentException();
            rejectLinkLocalHost(uri.getHost());
            return uri;
        }
        catch (RuntimeException ex) {
            throw new IllegalArgumentException("URL MCP HTTP(S) absolue invalide");
        }
    }

    /**
     * Un hôte en lien-local (169.254.0.0/16, fe80::/10) est presque toujours une passerelle de
     * métadonnées cloud : AWS, GCP, Azure, Alibaba et DigitalOcean y répondent toutes sur
     * 169.254.169.254. Sans ce refus, une clé ADMIN compromise transformerait « ajouter un serveur
     * MCP » en vol des identifiants d'infrastructure de l'hôte. Le réseau local ou privé, lui,
     * reste autorisé : un serveur MCP de développement tourne couramment sur la même machine ou le
     * même réseau que l'agent, et le restreindre casserait des déploiements légitimes pour un risque
     * que le rôle ADMIN couvre déjà.
     */
    private static void rejectLinkLocalHost(String host) {
        try {
            if (InetAddress.getByName(host).isLinkLocalAddress()) throw new IllegalArgumentException();
        }
        catch (UnknownHostException ex) {
            // Un nom qui ne se résout pas encore à l'enregistrement échoue de toute façon à la
            // connexion ; ce n'est pas à cette validation de le refuser par avance.
        }
    }

    private static void validateHeaders(Map<String, String> headers) {
        headers.forEach((name, value) -> {
            if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
                    || FORBIDDEN_HEADERS.contains(name.toLowerCase())) {
                throw new IllegalArgumentException("En-tête HTTP MCP interdit : " + name);
            }
            if (value.contains("\r") || value.contains("\n")) {
                throw new IllegalArgumentException("Valeur d'en-tête HTTP MCP invalide : " + name);
            }
        });
    }

    private static Map<String, String> nonBlankEntries(Map<String, String> source) {
        return source.entrySet().stream().filter(entry -> StringUtils.hasText(entry.getValue()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static long elapsed(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    private static String diagnosticMessage(RuntimeException ex) {
        McpOutage.Cause cause = McpOutage.Cause.of(ex);
        return cause == McpOutage.Cause.FAILED ? "Échec " + ex.getClass().getSimpleName() : cause.label();
    }

    private static String tagOrUnknown(Timer timer, String tag) {
        String value = timer.getId().getTag(tag);
        return value == null ? "unknown" : value;
    }

    private static double upValue(McpCatalogClient client) {
        return client.isInitialized() ? 1.0 : 0.0;
    }

    private static McpResourceContent toContent(McpSchema.ResourceContents contents) {
        return switch (contents) {
            case McpSchema.TextResourceContents text ->
                    new McpResourceContent(text.uri(), text.mimeType(), text.text(), null);
            case McpSchema.BlobResourceContents blob ->
                    new McpResourceContent(blob.uri(), blob.mimeType(), null, blob.blob());
            default -> new McpResourceContent(contents.uri(), contents.mimeType(), null, null);
        };
    }

    private static boolean supportsResources(McpCatalogClient client) {
        return client.getServerCapabilities() != null && client.getServerCapabilities().resources() != null;
    }

    private static List<String> textOf(List<McpSchema.Content> content) {
        if (content == null) return List.of();
        return content.stream()
                .map(part -> part instanceof McpSchema.TextContent text ? text.text() : "[" + part.type() + "]")
                .toList();
    }
}
