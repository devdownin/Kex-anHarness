// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AlertNoteRequest(@NotBlank @Size(max = 2000) String note) {
}
