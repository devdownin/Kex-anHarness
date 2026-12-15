// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

record ProcessCreationRequest(
        @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9-]{0,63}") String id,
        @NotBlank @Size(max = 160) String name,
        @Size(max = 1000) String description,
        @Size(max = 2000) String hint,
        @Valid ProcessObservation observation) {

    ProcessCreationRequest(String id, String name, String description, String hint) {
        this(id, name, description, hint, null);
    }

    /** Un processus sans aucun endroit où regarder ne peut qu'être déclaré UNKNOWN à chaque cycle. */
    @AssertTrue(message = "un hint ou une observation typée est requis")
    boolean isLocated() {
        return (hint != null && !hint.isBlank()) || (observation != null && !observation.isEmpty());
    }
}
