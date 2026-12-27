// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Garde-fou PromQL par analyse lexicale et syntaxique AST (§5.3) — jamais par simple regex :
 * <ul>
 *   <li>refuse toute expression non analysable (fail-closed), trop longue ou déséquilibrée ;</li>
 *   <li>interdit les sélecteurs sans filtre positif ({@code {__name__=~".+"}}, {@code {}}) et les
 *       regex globales non ancrées sans matcher exact ;</li>
 *   <li>injecte obligatoirement les {@code enforced_label_matchers} de la source dans chaque
 *       sélecteur de vecteur de l'AST (isolation multi-tenant sur Prometheus partagé) et refuse
 *       toute tentative de surcharge contradictoire d'un label forcé ;</li>
 *   <li>borne {@code timeout}, fenêtre {@code query_range} (<= 7 j) et {@code step} (<= 1 000 points).</li>
 * </ul>
 */
public final class PromqlGuard {

    public static final int MAX_QUERY_LENGTH = 4096;
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration MAX_TIMEOUT = Duration.ofSeconds(30);
    public static final Duration DEFAULT_MAX_RANGE = Duration.ofHours(24);
    public static final Duration HARD_MAX_RANGE = Duration.ofDays(7);
    public static final int MAX_RANGE_POINTS = 1000;
    public static final int DEFAULT_MAX_SERIES = 200;

    private static final Set<String> KEYWORDS = Set.of(
            "by", "without", "on", "ignoring", "group_left", "group_right",
            "bool", "offset", "and", "or", "unless", "atan2", "inf", "nan");

    public static final class PromqlRejectedException extends RuntimeException {
        public PromqlRejectedException(String message) {
            super(message);
        }
    }

    public record EnforcedMatcher(String label, String operator, String value) {}

    public record ValidatedQuery(String promql, Duration timeout, int maxSeries) {}

    public record ValidatedRangeQuery(String promql, Instant start, Instant end,
                                      Duration step, Duration timeout, int maxSeries) {}

    public ValidatedQuery validateInstant(String rawPromql, List<String> enforcedMatchers,
                                          Duration requestedTimeout, Integer requestedMaxSeries) {
        String safePromql = parseAndGuard(rawPromql, enforcedMatchers);
        Duration timeout = boundTimeout(requestedTimeout);
        int maxSeries = boundSeries(requestedMaxSeries);
        return new ValidatedQuery(safePromql, timeout, maxSeries);
    }

    public ValidatedRangeQuery validateRange(String rawPromql, List<String> enforcedMatchers,
                                             Instant start, Instant end, Duration requestedStep,
                                             Duration requestedTimeout, Integer requestedMaxSeries) {
        if (start == null || end == null || !end.isAfter(start)) {
            throw new PromqlRejectedException("Fenêtre query_range invalide : end doit être postérieur à start");
        }
        Duration span = Duration.between(start, end);
        if (span.compareTo(HARD_MAX_RANGE) > 0) {
            throw new PromqlRejectedException(
                    "Fenêtre query_range trop large (" + span + " > plafond " + HARD_MAX_RANGE + ")");
        }
        long minStepSeconds = Math.max(1L, (span.getSeconds() + MAX_RANGE_POINTS - 1L) / MAX_RANGE_POINTS);
        Duration step = requestedStep == null ? Duration.ofSeconds(minStepSeconds) : requestedStep;
        if (step.isZero() || step.isNegative()) {
            throw new PromqlRejectedException("Le pas step doit être strictement positif");
        }
        long points = (span.toMillis() / Math.max(1L, step.toMillis())) + 1L;
        if (points > MAX_RANGE_POINTS) {
            throw new PromqlRejectedException("Trop de points demandés (" + points + " > " + MAX_RANGE_POINTS
                    + ") : augmenter step >= " + minStepSeconds + "s");
        }
        String safePromql = parseAndGuard(rawPromql, enforcedMatchers);
        return new ValidatedRangeQuery(safePromql, start, end, step,
                boundTimeout(requestedTimeout), boundSeries(requestedMaxSeries));
    }

    /**
     * Analyse lexicalement et syntaxiquement {@code rawPromql}, valide chaque sélecteur de vecteur
     * et réécrit la requête avec les {@code enforced_label_matchers} injectés dans chaque sélecteur.
     */
    public String parseAndGuard(String rawPromql, List<String> enforcedMatcherSpecs) {
        if (rawPromql == null || rawPromql.isBlank()) {
            throw new PromqlRejectedException("Requête PromQL vide");
        }
        String input = rawPromql.trim();
        if (input.length() > MAX_QUERY_LENGTH) {
            throw new PromqlRejectedException("Requête PromQL trop longue (> " + MAX_QUERY_LENGTH + " caractères)");
        }
        List<EnforcedMatcher> enforced = parseEnforcedMatchers(enforcedMatcherSpecs);
        List<Token> tokens = tokenize(input);
        Parser parser = new Parser(tokens, enforced);
        String rewritten = parser.parseExpression();
        if (!parser.atEnd()) {
            throw new PromqlRejectedException("Jeton inattendu en fin de requête : " + parser.peek().text);
        }
        if (parser.selectorCount == 0) {
            throw new PromqlRejectedException("La requête PromQL doit référencer au moins un sélecteur de métrique");
        }
        return rewritten;
    }

    static List<EnforcedMatcher> parseEnforcedMatchers(List<String> specs) {
        if (specs == null || specs.isEmpty()) return List.of();
        List<EnforcedMatcher> out = new ArrayList<>();
        for (String spec : specs) {
            if (spec == null || spec.isBlank()) continue;
            List<Token> toks = tokenize(spec.trim());
            if (toks.size() != 3 || toks.get(0).type != TokenType.IDENT
                    || toks.get(1).type != TokenType.MATCH_OP || toks.get(2).type != TokenType.STRING) {
                throw new PromqlRejectedException("enforced_label_matcher invalide : " + spec);
            }
            out.add(new EnforcedMatcher(toks.get(0).text, toks.get(1).text, unquote(toks.get(2).text)));
        }
        return out;
    }

    private static Duration boundTimeout(Duration requested) {
        if (requested == null) return DEFAULT_TIMEOUT;
        if (requested.isZero() || requested.isNegative()) {
            throw new PromqlRejectedException("timeout PromQL doit être > 0");
        }
        return requested.compareTo(MAX_TIMEOUT) > 0 ? MAX_TIMEOUT : requested;
    }

    private static int boundSeries(Integer requested) {
        if (requested == null) return DEFAULT_MAX_SERIES;
        if (requested < 1) {
            throw new PromqlRejectedException("maxSeries doit être >= 1");
        }
        return Math.min(requested, DEFAULT_MAX_SERIES);
    }

    // ── Lexer PromQL ──

    private enum TokenType {
        IDENT, NUMBER, STRING, RANGE, LPAREN, RPAREN, LBRACE, RBRACE, COMMA,
        MATCH_OP, BIN_OP
    }

    private record Token(TokenType type, String text) {}

    private static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '#') {
                while (i < n && s.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '(') { out.add(new Token(TokenType.LPAREN, "(")); i++; continue; }
            if (c == ')') { out.add(new Token(TokenType.RPAREN, ")")); i++; continue; }
            if (c == '{') { out.add(new Token(TokenType.LBRACE, "{")); i++; continue; }
            if (c == '}') { out.add(new Token(TokenType.RBRACE, "}")); i++; continue; }
            if (c == ',') { out.add(new Token(TokenType.COMMA, ",")); i++; continue; }
            if (c == '[') {
                int end = s.indexOf(']', i + 1);
                if (end < 0) throw new PromqlRejectedException("Sélecteur de fenêtre '[' non fermé");
                String inside = s.substring(i + 1, end).trim();
                if (!inside.matches("[0-9]+[smhdwy](?::(?:[0-9]+[smhdwy])?)?")) {
                    throw new PromqlRejectedException("Fenêtre PromQL invalide : [" + inside + "]");
                }
                out.add(new Token(TokenType.RANGE, "[" + inside + "]"));
                i = end + 1;
                continue;
            }
            if (c == '"' || c == '\'' || c == '`') {
                int start = i++;
                boolean escaped = false;
                while (i < n) {
                    char ch = s.charAt(i);
                    if (escaped) {
                        escaped = false;
                    } else if (ch == '\\' && c != '`') {
                        escaped = true;
                    } else if (ch == c) {
                        break;
                    }
                    i++;
                }
                if (i >= n) throw new PromqlRejectedException("Chaîne PromQL non fermée");
                out.add(new Token(TokenType.STRING, s.substring(start, i + 1)));
                i++;
                continue;
            }
            if (i + 1 < n) {
                String two = s.substring(i, i + 2);
                if (two.equals("=~") || two.equals("!~")) {
                    out.add(new Token(TokenType.MATCH_OP, two));
                    i += 2;
                    continue;
                }
                if (two.equals("==")) {
                    out.add(new Token(TokenType.BIN_OP, two));
                    i += 2;
                    continue;
                }
                if (two.equals("!=")) {
                    out.add(new Token(TokenType.MATCH_OP, two));
                    i += 2;
                    continue;
                }
                if (two.equals("<=") || two.equals(">=")) {
                    out.add(new Token(TokenType.BIN_OP, two));
                    i += 2;
                    continue;
                }
            }
            if (c == '=') {
                out.add(new Token(TokenType.MATCH_OP, "="));
                i++;
                continue;
            }
            if ("+-*/%^<>@".indexOf(c) >= 0) {
                out.add(new Token(TokenType.BIN_OP, String.valueOf(c)));
                i++;
                continue;
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(s.charAt(i + 1)))) {
                int start = i++;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                out.add(new Token(TokenType.NUMBER, s.substring(start, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_' || c == ':') {
                int start = i++;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == ':')) {
                    i++;
                }
                out.add(new Token(TokenType.IDENT, s.substring(start, i)));
                continue;
            }
            throw new PromqlRejectedException("Caractère interdit dans la requête PromQL : " + c);
        }
        return out;
    }

    private static String unquote(String literal) {
        if (literal.length() < 2) return literal;
        char quoteChar = literal.charAt(0);
        String inner = literal.substring(1, literal.length() - 1);
        if (quoteChar == '`') return inner;
        StringBuilder sb = new StringBuilder(inner.length());
        for (int i = 0; i < inner.length(); i++) {
            char ch = inner.charAt(i);
            if (ch == '\\' && i + 1 < inner.length()) {
                char next = inner.charAt(i + 1);
                if (next == '\\' || next == '"' || next == '\'') {
                    sb.append(next);
                    i++;
                    continue;
                }
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    private static String quote(String raw) {
        return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // ── Parser AST récursif ──

    private static final class Parser {
        private final List<Token> tokens;
        private final List<EnforcedMatcher> enforced;
        private int pos;
        private int selectorCount;

        Parser(List<Token> tokens, List<EnforcedMatcher> enforced) {
            this.tokens = tokens;
            this.enforced = enforced;
        }

        boolean atEnd() {
            return pos >= tokens.size();
        }

        Token peek() {
            return tokens.get(pos);
        }

        Token next() {
            return tokens.get(pos++);
        }

        String parseExpression() {
            StringBuilder sb = new StringBuilder(parseUnary());
            while (!atEnd() && isBinaryOp(peek())) {
                Token op = next();
                sb.append(' ').append(op.text).append(' ');
                // Modificateurs optionnels d'opérateur binaire : bool, on(...), ignoring(...), group_left(...)
                while (!atEnd() && isBinModifier(peek())) {
                    Token mod = next();
                    sb.append(mod.text);
                    if (!atEnd() && peek().type == TokenType.LPAREN) {
                        sb.append(parseIdentListParens());
                    }
                    sb.append(' ');
                }
                sb.append(parseUnary());
            }
            return sb.toString();
        }

        private String parseUnary() {
            if (!atEnd() && peek().type == TokenType.BIN_OP
                    && ("-".equals(peek().text) || "+".equals(peek().text))) {
                return next().text + parsePrimary();
            }
            return parsePrimary();
        }

        private String parsePrimary() {
            if (atEnd()) {
                throw new PromqlRejectedException("Expression PromQL incomplète");
            }
            Token tok = peek();
            if (tok.type == TokenType.NUMBER || tok.type == TokenType.STRING) {
                return next().text;
            }
            if (tok.type == TokenType.LPAREN) {
                next();
                String inner = parseExpression();
                expect(TokenType.RPAREN, "')'");
                StringBuilder res = new StringBuilder("(").append(inner).append(')');
                appendPostfix(res);
                return res.toString();
            }
            if (tok.type == TokenType.LBRACE) {
                return parseVectorSelector(null);
            }
            if (tok.type == TokenType.IDENT) {
                String ident = next().text;
                String lower = ident.toLowerCase(Locale.ROOT);
                // Agrégation avec modificateur préfixe : sum by (job) (...)
                if (!atEnd() && peek().type == TokenType.IDENT && isAggModifier(peek().text)) {
                    String mod = next().text;
                    String cols = parseIdentListParens();
                    String args = parseCallArgs();
                    StringBuilder res = new StringBuilder(ident).append(' ').append(mod)
                            .append(' ').append(cols).append(' ').append(args);
                    appendPostfix(res);
                    return res.toString();
                }
                // Appel de fonction ou d'agrégation : rate(...), sum(...) by (...)
                if (!atEnd() && peek().type == TokenType.LPAREN) {
                    String args = parseCallArgs();
                    StringBuilder res = new StringBuilder(ident).append(args);
                    if (!atEnd() && peek().type == TokenType.IDENT && isAggModifier(peek().text)) {
                        String mod = next().text;
                        String cols = parseIdentListParens();
                        res.append(' ').append(mod).append(' ').append(cols);
                    }
                    appendPostfix(res);
                    return res.toString();
                }
                if (KEYWORDS.contains(lower)) {
                    throw new PromqlRejectedException("Mot-clé inattendu : " + ident);
                }
                return parseVectorSelector(ident);
            }
            throw new PromqlRejectedException("Jeton inattendu : " + tok.text);
        }

        private String parseCallArgs() {
            expect(TokenType.LPAREN, "'('");
            StringBuilder sb = new StringBuilder("(");
            boolean first = true;
            while (!atEnd() && peek().type != TokenType.RPAREN) {
                if (!first) {
                    expect(TokenType.COMMA, "','");
                    sb.append(", ");
                }
                first = false;
                sb.append(parseExpression());
            }
            expect(TokenType.RPAREN, "')'");
            sb.append(')');
            return sb.toString();
        }

        private String parseIdentListParens() {
            expect(TokenType.LPAREN, "'('");
            StringBuilder sb = new StringBuilder("(");
            boolean first = true;
            while (!atEnd() && peek().type != TokenType.RPAREN) {
                if (!first) {
                    expect(TokenType.COMMA, "','");
                    sb.append(", ");
                }
                first = false;
                Token id = expect(TokenType.IDENT, "nom de label");
                sb.append(id.text);
            }
            expect(TokenType.RPAREN, "')'");
            sb.append(')');
            return sb.toString();
        }

        private String parseVectorSelector(String metricName) {
            selectorCount++;
            List<EnforcedMatcher> parsedMatchers = new ArrayList<>();
            if (!atEnd() && peek().type == TokenType.LBRACE) {
                next();
                while (!atEnd() && peek().type != TokenType.RBRACE) {
                    Token lbl = expect(TokenType.IDENT, "nom de label");
                    Token op = expect(TokenType.MATCH_OP, "opérateur de label (=, !=, =~, !~)");
                    Token val = expect(TokenType.STRING, "valeur de label");
                    parsedMatchers.add(new EnforcedMatcher(lbl.text, op.text, unquote(val.text)));
                    if (!atEnd() && peek().type == TokenType.COMMA) {
                        next();
                    } else {
                        break;
                    }
                }
                expect(TokenType.RBRACE, "'}'");
            }

            // Garde-fous sur le sélecteur (§5.3)
            validateSelectorSafety(metricName, parsedMatchers);

            // Injection & contrôle des enforced_label_matchers (Prometheus partagé)
            Map<String, EnforcedMatcher> enforcedByLabel = new LinkedHashMap<>();
            for (EnforcedMatcher em : enforced) {
                enforcedByLabel.put(em.label(), em);
            }
            List<EnforcedMatcher> finalMatchers = new ArrayList<>();
            for (EnforcedMatcher m : parsedMatchers) {
                EnforcedMatcher required = enforcedByLabel.get(m.label());
                if (required != null) {
                    if (!required.operator().equals(m.operator()) || !required.value().equals(m.value())) {
                        throw new PromqlRejectedException(
                                "Surcharge interdite du label forcé « " + m.label() + " »");
                    }
                    enforcedByLabel.remove(m.label());
                }
                finalMatchers.add(m);
            }
            finalMatchers.addAll(enforcedByLabel.values());

            StringBuilder sb = new StringBuilder();
            if (metricName != null) {
                sb.append(metricName);
            }
            if (!finalMatchers.isEmpty()) {
                sb.append('{');
                for (int i = 0; i < finalMatchers.size(); i++) {
                    if (i > 0) sb.append(',');
                    EnforcedMatcher m = finalMatchers.get(i);
                    sb.append(m.label()).append(m.operator()).append(quote(m.value()));
                }
                sb.append('}');
            }
            appendPostfix(sb);
            return sb.toString();
        }

        private void validateSelectorSafety(String metricName, List<EnforcedMatcher> matchers) {
            boolean hasExactPositive = metricName != null && !metricName.isBlank();
            for (EnforcedMatcher m : matchers) {
                if ("=".equals(m.operator()) && !m.value().isEmpty()) {
                    hasExactPositive = true;
                }
                if ("=~".equals(m.operator())) {
                    if (isBroadWildcardRegex(m.value())) {
                        throw new PromqlRejectedException(
                                "Regex globale non ancrée interdite sur le label « " + m.label()
                                        + " » : " + m.value());
                    }
                    if (!m.value().isEmpty() && !matchesEmpty(m.value())) {
                        hasExactPositive = true;
                    }
                }
            }
            if (!hasExactPositive) {
                throw new PromqlRejectedException(
                        "Sélecteur PromQL trop large sans filtre positif (nom de métrique ou matcher exact requis)");
            }
        }

        private void appendPostfix(StringBuilder sb) {
            while (!atEnd()) {
                if (peek().type == TokenType.RANGE) {
                    sb.append(next().text);
                } else if (peek().type == TokenType.IDENT && "offset".equalsIgnoreCase(peek().text)) {
                    sb.append(' ').append(next().text).append(' ');
                    if (!atEnd() && peek().type == TokenType.BIN_OP && "-".equals(peek().text)) {
                        sb.append(next().text);
                    }
                    sb.append(expect(TokenType.NUMBER, "durée d'offset").text);
                } else {
                    break;
                }
            }
        }

        private Token expect(TokenType type, String label) {
            if (atEnd() || peek().type != type) {
                throw new PromqlRejectedException("Attendu " + label + " dans la requête PromQL");
            }
            return next();
        }

        private static boolean isBinaryOp(Token tok) {
            if (tok.type == TokenType.BIN_OP) return true;
            if (tok.type == TokenType.MATCH_OP && "!=".equals(tok.text)) return true;
            if (tok.type == TokenType.IDENT) {
                String l = tok.text.toLowerCase(Locale.ROOT);
                return l.equals("and") || l.equals("or") || l.equals("unless") || l.equals("atan2");
            }
            return false;
        }

        private static boolean isBinModifier(Token tok) {
            if (tok.type != TokenType.IDENT) return false;
            String l = tok.text.toLowerCase(Locale.ROOT);
            return l.equals("bool") || l.equals("on") || l.equals("ignoring")
                    || l.equals("group_left") || l.equals("group_right");
        }

        private static boolean isAggModifier(String text) {
            return "by".equalsIgnoreCase(text) || "without".equalsIgnoreCase(text);
        }

        private static boolean isBroadWildcardRegex(String pattern) {
            String stripped = pattern.trim();
            if (stripped.startsWith("^")) stripped = stripped.substring(1);
            if (stripped.endsWith("$")) stripped = stripped.substring(0, stripped.length() - 1);
            return stripped.equals(".*") || stripped.equals(".+") || stripped.equals("[\\s\\S]*")
                    || stripped.equals("[\\s\\S]+") || stripped.equals("(.*)") || stripped.equals("(.+)");
        }

        private static boolean matchesEmpty(String pattern) {
            String stripped = pattern.trim();
            return stripped.isEmpty() || stripped.equals(".*") || stripped.endsWith("?");
        }
    }
}
