// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * L'empreinte {@code content_hash} d'un manifeste de supervision, recalculée ici plutôt que crue :
 * {@code "sha256:" + hex(SHA-256(JCS(projection)))}. C'est la règle de MyArchitect
 * ({@code common/manifest_hash.py}, décrite dans son {@code docs/supervision-manifest.md}) ; les deux
 * côtés doivent la calculer à l'octet près, d'où une canonicalisation normée (RFC 8785) et un
 * vecteur commun dans les tests ({@code examples/supervision-manifest.json} d'Argos).
 *
 * <p>La projection garde l'identifiant et le système du composant (un renommage change donc
 * l'empreinte), le contrat Kafka, les liens de flux, les ENF et les environnements ; elle retire
 * partout les citations {@code source}, normalise en NFC, retire absents, nuls et vides, et trie les
 * tableaux sans ordre métier sur leur clé naturelle.
 */
public final class ManifestHash {

    /** Tableaux sans ordre métier et leur clé naturelle ; une liste de chaînes est triée et dédoublonnée. */
    private static final Map<List<String>, List<String>> NATURAL_KEYS = Map.of(
            List.of("kafka", "produces"), List.of("logical_topic", "event_type"),
            List.of("kafka", "consumes"), List.of("logical_topic", "consumer_group"),
            List.of("flow_links"), List.of("process_id", "step_name"),
            List.of("nfrs"), List.of("id"));

    private static final Set<String> EXCLUDED_KEYS = Set.of("source");

    /** Ordre des points de code, celui du {@code sorted} de Python, pas celui des unités UTF-16. */
    private static final Comparator<String> CODE_POINTS = (a, b) -> {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    };

    private ManifestHash() {
    }

    public static String contentHash(JsonNode manifest) {
        String canonical = canonicalize(projection(manifest));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 absent de la JVM", e);
        }
    }

    static JsonNode projection(JsonNode manifest) {
        ObjectNode raw = JsonNodeFactory.instance.objectNode();
        JsonNode component = manifest.path("component");
        ObjectNode identity = raw.putObject("component");
        identity.set("component_id", component.get("component_id"));
        identity.set("system", component.get("system"));
        for (String key : List.of("kafka", "flow_links", "nfrs", "environments")) {
            raw.set(key, manifest.get(key));
        }
        JsonNode cleaned = clean(raw, List.of());
        return cleaned == null ? JsonNodeFactory.instance.objectNode() : cleaned;
    }

    /** {@code null} = à retirer. */
    private static JsonNode clean(JsonNode value, List<String> path) {
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        if (value.isTextual()) {
            return JsonNodeFactory.instance.textNode(nfc(value.textValue()));
        }
        if (value.isBoolean() || value.isNumber()) {
            return value;
        }
        if (value.isObject()) {
            ObjectNode out = JsonNodeFactory.instance.objectNode();
            for (Map.Entry<String, JsonNode> field : value.properties()) {
                if (EXCLUDED_KEYS.contains(field.getKey())) {
                    continue;
                }
                List<String> childPath = new ArrayList<>(path);
                childPath.add(field.getKey());
                JsonNode cleaned = clean(field.getValue(), childPath);
                if (cleaned != null) {
                    out.set(nfc(field.getKey()), cleaned);
                }
            }
            return out.isEmpty() ? null : out;
        }
        if (value.isArray()) {
            List<JsonNode> items = new ArrayList<>();
            for (JsonNode item : value) {
                JsonNode cleaned = clean(item, path);
                if (cleaned != null) {
                    items.add(cleaned);
                }
            }
            if (items.isEmpty()) {
                return null;
            }
            ArrayNode out = JsonNodeFactory.instance.arrayNode();
            if (items.stream().allMatch(JsonNode::isTextual)) {
                TreeSet<String> sorted = new TreeSet<>(CODE_POINTS);
                items.forEach(item -> sorted.add(item.textValue()));
                sorted.forEach(out::add);
                return out;
            }
            List<String> keyFields = NATURAL_KEYS.get(path);
            if (keyFields != null) {
                items.sort((a, b) -> compareKeys(naturalKey(a, keyFields), naturalKey(b, keyFields)));
            }
            items.forEach(out::add);
            return out;
        }
        throw new IllegalArgumentException("Valeur non sérialisable dans le manifeste : " + value.getNodeType());
    }

    /** Le {@code str(i.get(f, ""))} de Python : un nombre entier s'écrit sans décimale. */
    private static List<String> naturalKey(JsonNode item, List<String> fields) {
        List<String> key = new ArrayList<>();
        for (String field : fields) {
            JsonNode node = item.get(field);
            if (node == null || node.isNull()) {
                key.add(node == null ? "" : "None");
            } else if (node.isTextual()) {
                key.add(node.textValue());
            } else if (node.isBoolean()) {
                key.add(node.booleanValue() ? "True" : "False");
            } else {
                key.add(node.asText());
            }
        }
        return key;
    }

    private static int compareKeys(List<String> a, List<String> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            int c = CODE_POINTS.compare(a.get(i), b.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    static String canonicalize(JsonNode value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(JsonNode value, StringBuilder out) {
        if (value == null || value.isNull()) {
            out.append("null");
        } else if (value.isBoolean()) {
            out.append(value.booleanValue());
        } else if (value.isTextual()) {
            writeString(value.textValue(), out);
        } else if (value.isNumber()) {
            out.append(esNumber(value.doubleValue()));
        } else if (value.isArray()) {
            out.append('[');
            for (int i = 0; i < value.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(value.get(i), out);
            }
            out.append(']');
        } else if (value.isObject()) {
            // Clés triées en unités UTF-16 (RFC 8785 §3.2.3) : l'ordre natif de String.
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            value.properties().forEach(e -> sorted.put(e.getKey(), e.getValue()));
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonNode> entry : sorted.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeString(entry.getKey(), out);
                out.append(':');
                write(entry.getValue(), out);
            }
            out.append('}');
        } else {
            throw new IllegalArgumentException("Type non canonicalisable : " + value.getNodeType());
        }
    }

    /** Échappement de RFC 8785 §3.2.2.2, celui de {@code json.dumps(ensure_ascii=False)}. */
    private static void writeString(String text, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /**
     * {@code Number.prototype.toString} (RFC 8785 §3.2.2.3) : les chiffres les plus courts qui
     * relisent le même double, comme le {@code repr} de Python, puis la mise en forme d'ECMAScript.
     */
    static String esNumber(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x)) {
            throw new IllegalArgumentException("NaN et l'infini n'ont pas de forme JSON");
        }
        if (x == 0) {
            return "0";
        }
        String sign = x < 0 ? "-" : "";
        BigDecimal decimal = shortest(Math.abs(x));
        String digits = decimal.unscaledValue().toString();
        int k = digits.length();
        int n = k - decimal.scale();
        String body;
        if (k <= n && n <= 21) {
            body = digits + "0".repeat(n - k);
        } else if (0 < n && n <= 21) {
            body = digits.substring(0, n) + "." + digits.substring(n);
        } else if (-6 < n && n <= 0) {
            body = "0." + "0".repeat(-n) + digits;
        } else {
            int e = n - 1;
            String mantissa = digits.charAt(0) + (k > 1 ? "." + digits.substring(1) : "");
            body = mantissa + "e" + (e > 0 ? "+" : "-") + Math.abs(e);
        }
        return sign + body;
    }

    /**
     * Pas {@link Double#toString(double)} : sa spécification garde au moins deux chiffres et rend
     * {@code 4.9E-324} là où ECMAScript et Python écrivent {@code 5e-324}. La plus petite précision
     * dont l'arrondi au plus proche relit le même double est la forme la plus courte.
     */
    private static BigDecimal shortest(double x) {
        BigDecimal exact = new BigDecimal(x);
        for (int precision = 1; precision < 17; precision++) {
            BigDecimal candidate = exact.round(new MathContext(precision, RoundingMode.HALF_EVEN));
            if (candidate.doubleValue() == x) {
                return candidate.stripTrailingZeros();
            }
        }
        return exact.round(new MathContext(17, RoundingMode.HALF_EVEN)).stripTrailingZeros();
    }

    private static String nfc(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC);
    }
}
