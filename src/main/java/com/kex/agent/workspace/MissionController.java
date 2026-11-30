// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.security.Principal;
import java.util.List;

import com.kex.agent.workspace.MissionModels.MissionRecord;
import com.kex.agent.workspace.MissionModels.MissionTemplate;
import com.kex.agent.workspace.MissionModels.TeamMissionSummary;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Points d'entrée des missions guidées et badges d'équipe pour l'espace utilisateur. */
@RestController
@RequestMapping("/api/agent/workspace/missions")
class MissionController {

    private final MissionService missions;

    MissionController(MissionService missions) {
        this.missions = missions;
    }

    @GetMapping("/catalog")
    List<MissionTemplate> catalog() {
        return missions.catalog();
    }

    @GetMapping
    TeamMissionSummary summary(Principal actor) {
        return missions.summary(actor);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    MissionRecord start(@Valid @RequestBody StartRequest request, Principal actor) {
        return missions.start(actor, request.templateId(), request.subject());
    }

    @PostMapping("/{id}/attach")
    MissionRecord attach(@PathVariable String id, @Valid @RequestBody AttachRequest request, Principal actor) {
        return missions.attachRequest(actor, id, request.requestId());
    }

    @PostMapping("/{id}/verify")
    MissionRecord verify(@PathVariable String id, @Valid @RequestBody VerifyRequest request, Principal actor) {
        return missions.verify(actor, id, request == null ? null : request.note());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalid(IllegalArgumentException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    record StartRequest(
            @NotBlank @Size(max = 80) String templateId,
            @NotBlank @Size(max = 300) String subject) {
    }

    record AttachRequest(@NotBlank @Size(max = 100) String requestId) {
    }

    record VerifyRequest(@Size(max = 1000) String note) {
    }
}
