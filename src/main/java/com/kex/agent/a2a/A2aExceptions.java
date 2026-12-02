// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

/** Exceptions typées du client et du registre A2A. */
public final class A2aExceptions {
    private A2aExceptions() { }
}

class A2aSecurityException extends RuntimeException {
    A2aSecurityException(String message) { super(message); }
    A2aSecurityException(String message, Throwable cause) { super(message, cause); }
}

class A2aDelegationLoopException extends RuntimeException {
    A2aDelegationLoopException(String message) { super(message); }
}

class A2aProtocolException extends RuntimeException {
    A2aProtocolException(String message) { super(message); }
    A2aProtocolException(String message, Throwable cause) { super(message, cause); }
}

/** Erreur JSON-RPC rendue par le pair, avec son code : -32601 dit « méthode inconnue », pas « panne ». */
class A2aRpcErrorException extends A2aProtocolException {
    private final int code;
    A2aRpcErrorException(int code, String message) {
        super("Erreur A2A (" + code + ") : " + message);
        this.code = code;
    }
    int code() { return code; }
}
class A2aUnavailableException extends RuntimeException {
    A2aUnavailableException(String message) { super(message); }
    A2aUnavailableException(String message, Throwable cause) { super(message, cause); }
}

class UnknownA2aAgentException extends RuntimeException {
    UnknownA2aAgentException(String id) { super("Agent A2A inconnu : " + id); }
}

class UnknownA2aDelegationException extends RuntimeException {
    UnknownA2aDelegationException(String id) { super("Délégation A2A inconnue : " + id); }
}

class A2aDelegationConflictException extends RuntimeException {
    A2aDelegationConflictException(String message) { super(message); }
}
