// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

public final class UntrustedText {
    private UntrustedText() { }
    public static String prefix(String value, int characters) {
        int end = Math.min(value.length(), characters);
        if (end > 0 && end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end);
    }
    /** Pour un attribut : les guillemets comptent. */
    public static String escape(String value) {
        return escapeContent(value).replace("\"", "&quot;").replace("'", "&apos;");
    }
    /**
     * Pour le corps d'une balise : de quoi l'empêcher de la fermer ou d'en ouvrir une autre, et rien de
     * plus. Un guillemet n'y a aucun pouvoir, et l'échapper coûtait six caractères au lieu d'un sur
     * chaque clé d'un JSON, renvoyés au modèle à chaque tour.
     */
    public static String escapeContent(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
    public static String wrap(String name, String content) {
        return "<tool_result tool=\"" + escape(name) + "\" trust=\"untrusted\">\n" + escapeContent(content) + "\n</tool_result>";
    }
}
