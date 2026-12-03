// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Masque de façon déterministe les secrets et les données personnelles d'un résultat d'outil avant
 * qu'il n'atteigne le modèle (§5.5, contrôle 4). Il passe <em>avant</em> la troncature et l'empreinte :
 * une empreinte du brut porterait sur une donnée qui ne doit pas sortir, et une coupure au milieu d'un
 * secret laisse un fragment qu'aucun motif ne reconnaît plus.
 *
 * <p>Il ne remplace pas {@code denied-output-patterns}, qui refuse un résultat entier : celui-ci le
 * laisse passer, masqué. Les numéros de carte et les IBAN ne sont masqués que si leur clé de contrôle
 * est juste, pour ne pas effacer un identifiant de commande ou un offset Kafka qui leur ressemble.
 */
@Component
@ConditionalOnProperty(prefix = "kex.agent.tools.scrubbing", name = "enabled", havingValue = "true")
public class ToolOutputScrubber {

    /** Texte masqué, et combien de valeurs l'ont été par catégorie. */
    public record Result(String text, Map<String, Integer> masked) {
        public Result {
            masked = Map.copyOf(masked);
        }

        public boolean scrubbed() {
            return !masked.isEmpty();
        }
    }

    private record Rule(String category, Pattern pattern, int group, Predicate<String> accept) {}

    private static final List<Rule> RULES = List.of(
            rule("private_key", "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----", 0),
            rule("url_credentials", "\\b[a-zA-Z][a-zA-Z0-9+.-]*://[^/\\s:@]+:([^@\\s/]+)@", 1),
            rule("jwt", "\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}", 0),
            rule("authorization", "(?i)\\b(?:bearer|basic)\\s+([A-Za-z0-9._~+/=-]{16,})", 1),
            rule("api_key", "\\b(?:sk-(?:ant-|or-|proj-)?[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{30,}"
                    + "|github_pat_[A-Za-z0-9_]{30,}|xox[abprs]-[A-Za-z0-9-]{10,}|(?:AKIA|ASIA)[0-9A-Z]{16})\\b", 0),
            rule("secret", "(?i)(?:\"|\\b)(?:password|passwd|pwd|secret|client[_-]?secret|api[_-]?key|access[_-]?token"
                    + "|refresh[_-]?token|token)\"?\\s*[:=]\\s*\"?([^\"\\s,;}&]{4,})", 1),
            rule("email", "\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b", 0),
            new Rule("iban", Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30}\\b"), 0, ToolOutputScrubber::validIban),
            new Rule("card", Pattern.compile("\\b\\d(?:[ -]?\\d){12,18}\\b"), 0, ToolOutputScrubber::luhn));

    public Result scrub(String content) {
        if (content == null || content.isEmpty()) return new Result(content == null ? "" : content, Map.of());
        String text = content;
        Map<String, Integer> masked = new LinkedHashMap<>();
        for (Rule rule : RULES) {
            Matcher matcher = rule.pattern().matcher(text);
            StringBuilder out = new StringBuilder();
            int count = 0;
            while (matcher.find()) {
                String value = matcher.group(rule.group());
                if (value == null || !rule.accept().test(value)) continue;
                String whole = matcher.group();
                int start = matcher.start(rule.group()) - matcher.start();
                String replacement = whole.substring(0, start) + "[MASQUÉ:" + rule.category() + "]"
                        + whole.substring(start + value.length());
                matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
                count++;
            }
            matcher.appendTail(out);
            if (count > 0) {
                masked.merge(rule.category(), count, Integer::sum);
                text = out.toString();
            }
        }
        return new Result(text, masked);
    }

    private static Rule rule(String category, String regex, int group) {
        return new Rule(category, Pattern.compile(regex), group, value -> true);
    }

    static boolean luhn(String candidate) {
        String digits = candidate.replaceAll("[ -]", "");
        if (digits.length() < 13 || digits.length() > 19) return false;
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int digit = digits.charAt(digits.length() - 1 - i) - '0';
            if (i % 2 == 1) digit = digit * 2 > 9 ? digit * 2 - 9 : digit * 2;
            sum += digit;
        }
        return sum % 10 == 0;
    }

    static boolean validIban(String candidate) {
        String iban = candidate.replace(" ", "");
        if (iban.length() < 15 || iban.length() > 34) return false;
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        int remainder = 0;
        for (char c : rearranged.toCharArray()) {
            int value = Character.isDigit(c) ? c - '0' : c - 'A' + 10;
            if (value < 0 || value > 35) return false;
            remainder = (remainder * (value > 9 ? 100 : 10) + value) % 97;
        }
        return remainder == 1;
    }
}
