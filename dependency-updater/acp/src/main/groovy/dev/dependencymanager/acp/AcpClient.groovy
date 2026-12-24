package dev.dependencymanager.acp

/** Vendor-neutral, single-session client. Use one instance per agent role. */
interface AcpClient extends AutoCloseable {
    void initialize()
    String createSession(File workingDirectory)
    PromptResult prompt(String sessionId, String message)
    void cancel(String sessionId)
    void close()
}
