package io.bugrepro.sandbox;

/** The repo could not be cloned, built or run inside the sandbox. */
public class SandboxException extends RuntimeException {
    public SandboxException(String message) { super(message); }
}
