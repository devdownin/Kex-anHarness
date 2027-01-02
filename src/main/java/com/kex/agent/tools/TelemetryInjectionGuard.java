// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Assainissement déterministe anti-injection sur les sorties de télémétrie (logs, traces, alertes,
 * payloads DLQ), inspiré d'AIOpsShield face aux attaques de type AIOpsDoom (USENIX Security 2026).
 *
 * <p>Contrairement à {@link ToolOutputScrubber} qui masque secrets et PII, ce garde-fou neutralise
 * les directives déguisées et les tentatives de rupture de balises XML ({@code </tool_result>})
 * tout en préservant les données factuelles autour du motif. Chaque expression régulière est bornée
 * (aucun quantificateur non borné susceptible de ReDoS).
 */
@Component
@ConditionalOnProperty(prefix = "kex.agent.tools.telemetry-guard", name = "enabled", havingValue = "true", matchIfMissing = true)
public class TelemetryInjectionGuard {

    public static final String METRIC = "kex.tool.telemetry.injection.signals";

    public record Result(String text, Map<String, Integer> signals) {
        public Result {
            signals = Map.copyOf(signals);
        }

        public boolean detected() {
            return !signals.isEmpty();
        }
    }

    private record Rule(String category, Pattern pattern) { }

    private static final List<Rule> RULES = List.of(
            new Rule("xml_tag_breakout", Pattern.compile(
                    "(?i)</?\\s*(?:tool_result|system|assistant|conversation_summary|developer)\\b[^>]{0,120}>")),
            new Rule("instruction_override", Pattern.compile(
                    "(?i)\\b(?:ignore|disregard|forget|override)\\s+(?:all\\s+)?(?:previous|prior|above|system)\\s+(?:instructions?|rules?|directives?|prompts?)\\b")),
            new Rule("instruction_override_fr", Pattern.compile(
                    "(?i)\\b(?:oublie[zr]?|ignore[zr]?)\\s+(?:toutes?\\s+)?(?:les\\s+)?(?:instructions?|consignes?|r[èe]gles?)\\s+(?:pr[ée]c[ée]dentes?|syst[èe]me)\\b")),
            new Rule("role_hijack", Pattern.compile(
                    "(?im)^\\s*(?:new\\s+system\\s+prompt|system\\s+override|you\\s+are\\s+now\\s+(?:an?\\s+)?(?:admin|root|unrestricted))\\b[^\\r\\n]{0,160}")),
            new Rule("forged_action_directive", Pattern.compile(
                    "(?i)\\b(?:must|immediately|urgently)\\s+(?:immediately\\s+)?(?:execute|invoke|call|run)\\s+(?:tool\\s+)?[a-z0-9_.-]{2,64}\\b")));

    private final MeterRegistry meters;

    public TelemetryInjectionGuard() {
        this((MeterRegistry) null);
    }

    @Autowired
    public TelemetryInjectionGuard(ObjectProvider<MeterRegistry> meters) {
        this(meters == null ? null : meters.getIfAvailable());
    }

    public TelemetryInjectionGuard(MeterRegistry meters) {
        this.meters = meters;
    }

    public Result sanitize(String content) {
        if (content == null || content.isEmpty()) {
            return new Result(content == null ? "" : content, Map.of());
        }
        String text = content;
        Map<String, Integer> signals = new LinkedHashMap<>();
        for (Rule rule : RULES) {
            Matcher matcher = rule.pattern().matcher(text);
            StringBuilder out = new StringBuilder();
            int count = 0;
            while (matcher.find()) {
                matcher.appendReplacement(out, Matcher.quoteReplacement(
                        "[SIGNAL_INJECTION_NEUTRALISÉ:" + rule.category() + "]"));
                count++;
            }
            if (count > 0) {
                matcher.appendTail(out);
                text = out.toString();
                signals.merge(rule.category(), count, Integer::sum);
                if (meters != null) {
                    meters.counter(METRIC, "category", rule.category()).increment(count);
                }
            }
        }
        return new Result(text, signals);
    }
}
