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
 *
 * <p>Allumé par défaut : les messages lus par un outil partent chez le fournisseur du modèle, et une
 * installation neuve ne doit pas avoir à le découvrir.
 */
@Component
@ConditionalOnProperty(prefix = "kex.agent.tools.scrubbing", name = "enabled", havingValue = "true", matchIfMissing = true)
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

    /*
     * Chaque quantificateur placé devant un littéral est borné : sur un texte venu de l'extérieur
     * (sortie d'outil, alerte, motif saisi), un « + » libre fait repartir le moteur de chaque position
     * et le coût devient quadratique (ReDoS, signalé par CodeQL). Les bornes sont celles des formats :
     * 32 caractères de schéma d'URL, 64 de partie locale d'e-mail (RFC 5321), 255 de domaine.
     */
    private static final List<Rule> RULES = List.of(
            rule("url_credentials", "\\b[a-zA-Z][a-zA-Z0-9+.-]{0,31}://[^/\\s:@]{1,256}:([^@\\s/]{1,256})@", 1),
            rule("url_query_secret", "(?i)[?&](?:api[_-]?key|apikey|x[_-]api[_-]key|access[_-]?token|auth[_-]?token"
                    + "|refresh[_-]?token|id[_-]?token|session[_-]?token|token|auth|secret|client[_-]?secret"
                    + "|password|passwd|pwd|private[_-]?key|sig|signature)=([^&#\\s)\\]>]{4,256})", 1),
            rule("jwt", "\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}", 0),
            rule("authorization", "(?i)\\b(?:bearer|basic)\\s+([A-Za-z0-9._~+/=-]{16,})", 1),
            rule("api_key", "\\b(?:sk-(?:ant-|or-|proj-)?[A-Za-z0-9_-]{20,}|gh[pousr]_[A-Za-z0-9]{30,}"
                    + "|github_pat_[A-Za-z0-9_]{30,}|xox[abprs]-[A-Za-z0-9-]{10,}|(?:AKIA|ASIA)[0-9A-Z]{16})\\b", 0),
            new Rule("secret", Pattern.compile("(?i)(?:\"|\\b)(?:password|passwd|pwd|secret|client[_-]?secret|api[_-]?key"
                    + "|access[_-]?token|refresh[_-]?token|token)\"?\\s*[:=]\\s*\"?([^\"\\s,;}&]{4,})"), 1,
                    value -> !value.startsWith("[MASQUÉ:")),
            rule("email", "\\b[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]{1,63}(?:\\.[A-Za-z0-9-]{1,63}){0,8}\\.[A-Za-z]{2,24}\\b", 0),
            new Rule("iban", Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]){11,30}\\b"), 0, ToolOutputScrubber::validIban),
            new Rule("card", Pattern.compile("\\b\\d(?:[ -]?\\d){12,18}\\b"), 0, ToolOutputScrubber::luhn));

    public Result scrub(String content) {
        if (content == null || content.isEmpty()) return new Result(content == null ? "" : content, Map.of());
        Map<String, Integer> masked = new LinkedHashMap<>();
        String text = privateKeys(content, masked);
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

    private static final String KEY_BEGIN = "-----BEGIN ";
    private static final String KEY_TAIL = "PRIVATE KEY-----";
    private static final String KEY_END = "-----END ";

    /**
     * Blocs PEM de clé privée, masqués en entier. Un parcours plutôt qu'une expression : un texte fait
     * de « BEGIN » répétés sans « END » obligeait la forme {@code [\s\S]*?} à relire la fin du texte
     * depuis chaque début, alors qu'ici chaque position n'est lue qu'une fois.
     */
    static String privateKeys(String text, Map<String, Integer> masked) {
        StringBuilder out = null;
        int from = 0;
        int cursor = 0;
        int count = 0;
        while (true) {
            int begin = text.indexOf(KEY_BEGIN, cursor);
            if (begin < 0) break;
            int header = text.indexOf(KEY_TAIL, begin + KEY_BEGIN.length());
            if (header < 0) break;
            if (!label(text, begin + KEY_BEGIN.length(), header)) {
                cursor = begin + 1;
                continue;
            }
            int end = text.indexOf(KEY_END, header + KEY_TAIL.length());
            int close = end < 0 ? -1 : text.indexOf(KEY_TAIL, end + KEY_END.length());
            if (close < 0 || !label(text, end + KEY_END.length(), close)) break;
            if (out == null) out = new StringBuilder(text.length());
            out.append(text, from, begin).append("[MASQUÉ:private_key]");
            from = close + KEY_TAIL.length();
            cursor = from;
            count++;
        }
        if (out == null) return text;
        masked.merge("private_key", count, Integer::sum);
        return out.append(text, from, text.length()).toString();
    }

    /** Entre « BEGIN » et « PRIVATE KEY » : seulement des majuscules et des espaces ({@code RSA }, {@code EC }…). */
    private static boolean label(String text, int start, int end) {
        if (end - start > 32) return false;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c != ' ' && (c < 'A' || c > 'Z')) return false;
        }
        return true;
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
