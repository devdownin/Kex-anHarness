// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Le texte qu'un serveur MCP a rendu, sans l'enveloppe que Spring AI lui ajoute.
 *
 * <p>Pour une connexion déclarée, le callback de Spring AI ne rend pas le texte de l'outil mais la liste
 * de ses contenus sérialisée : {@code [{"text":"{\"a\":1}"}]}. Lu tel quel, le JSON de l'outil n'est plus
 * qu'une chaîne échappée : aucune vue A2UI ne se composait, {@code coverage} et {@code measured} restaient
 * invisibles, et le masquage ne reconnaissait plus {@code "password":"…"}. Les serveurs ajoutés à chaud
 * rendaient déjà le texte seul ; les deux chemins disent maintenant la même chose.
 */
public final class McpResultText {

    private static final ObjectMapper JSON = new ObjectMapper();

    private McpResultText() { }

    /**
     * Les textes joints par un saut de ligne, comme pour un serveur ajouté à chaud. Tout ce qui n'est pas
     * une liste de contenus purement textuels (image, ressource, texte libre) est rendu inchangé : mieux
     * vaut une enveloppe qu'un contenu perdu.
     *
     * <p>Une connexion {@code MODERN} (2026-07-28) ajoute à cette liste le contenu structuré :
     * {@code {"content":[…],"structuredContent":{…}}}. Le texte n'y est retenu que s'il dit la même chose
     * que lui, ce que la spécification recommande aux serveurs ; sinon l'enveloppe reste entière.
     */
    public static String unwrap(String raw) {
        if (raw != null && raw.startsWith("{")) return unwrapStructured(raw);
        if (raw == null || !raw.startsWith("[{")) return raw;
        JsonNode root;
        try {
            root = JSON.readTree(raw);
        }
        catch (Exception ex) {
            return raw;
        }
        if (root == null || !root.isArray() || root.isEmpty()) return raw;
        List<String> texts = new ArrayList<>();
        for (JsonNode content : root) {
            if (!textOnly(content)) return raw;
            texts.add(content.get("text").textValue());
        }
        return String.join("\n", texts);
    }

    private static String unwrapStructured(String raw) {
        if (!raw.contains("\"structuredContent\"")) return raw;
        try {
            JsonNode root = JSON.readTree(raw);
            JsonNode content = root.get("content");
            JsonNode structured = root.get("structuredContent");
            if (root.size() != 2 || content == null || !content.isArray() || structured == null) return raw;
            if (content.isEmpty()) return structured.isObject() ? structured.toString() : raw;
            String list = content.toString();
            String text = unwrap(list);
            return !text.equals(list) && sameContent(text, structured) ? text : raw;
        }
        catch (Exception ex) {
            return raw;
        }
    }

    /** Le SDK Python range un texte ou une liste sous une seule clé {@code result}. */
    private static boolean sameContent(String text, JsonNode structured) {
        JsonNode single = structured.size() == 1 ? structured.get("result") : null;
        if (single != null && single.isTextual() && single.textValue().equals(text)) return true;
        try {
            JsonNode parsed = JSON.readTree(text);
            return structured.equals(parsed) || single != null && single.equals(parsed);
        }
        catch (Exception ex) {
            return false;
        }
    }

    private static boolean textOnly(JsonNode content) {
        if (!content.isObject() || !content.path("text").isTextual()) return false;
        for (var field : content.properties()) {
            boolean known = switch (field.getKey()) {
                case "text" -> true;
                case "type" -> "text".equals(field.getValue().textValue());
                // Destinées au client, jamais au modèle : rien ne se perd à les laisser.
                case "annotations", "meta", "_meta" -> true;
                default -> false;
            };
            if (!known) return false;
        }
        return true;
    }
}
