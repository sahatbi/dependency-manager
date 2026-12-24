package dev.dependencymanager.acp

import com.agentclientprotocol.sdk.client.AcpClient as JavaAcpClient
import com.agentclientprotocol.sdk.client.AcpSyncClient
import com.agentclientprotocol.sdk.client.transport.AgentParameters
import com.agentclientprotocol.sdk.client.transport.StdioAcpClientTransport
import com.agentclientprotocol.sdk.spec.AcpSchema.AgentMessageChunk
import com.agentclientprotocol.sdk.spec.AcpSchema.CancelNotification
import com.agentclientprotocol.sdk.spec.AcpSchema.Implementation
import com.agentclientprotocol.sdk.spec.AcpSchema.NewSessionRequest
import com.agentclientprotocol.sdk.spec.AcpSchema.PromptRequest
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionNotification
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent

import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import java.util.function.Function

/**
 * ACP v1 over stdio, backed by the official Java SDK.
 * Single session and one active prompt per instance.
 * The client exposes no filesystem or terminal capabilities.
 * Agent process isolation must be supplied by the caller.
 */
final class SdkAcpClient implements AcpClient {
    private static final int MAX_RESPONSE_CHARS = 1_000_000

    private final AcpSyncClient sdk
    private final AtomicReference<ActiveTurn> activeTurn = new AtomicReference<>()
    private volatile boolean initialized
    private volatile boolean closed
    private volatile String sessionId

    SdkAcpClient(List<String> command, Duration timeout, Map<String, String> environment = [:]) {
        if (!command || command.any { !(it instanceof String) || it.isEmpty() }) {
            throw new IllegalArgumentException('A nonempty agent command argument list is required')
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException('A positive ACP timeout is required')
        }

        AgentParameters parameters = AgentParameters.builder(command[0])
            .args(command.drop(1))
            .inheritEnvironment(false)
            .env(new LinkedHashMap<String, String>(environment))
            .build()

        sdk = JavaAcpClient.sync(new StdioAcpClientTransport(parameters))
            .clientInfo(new Implementation('dependency-manager', '0.1.0'))
            .requestTimeout(timeout)
            .sessionSetupTimeout(timeout)
            .promptTimeout(timeout)
            .sessionUpdateHandler({ SessionNotification event ->
                onSessionUpdate(event)
            } as Consumer<SessionNotification>)
            .requestPermissionHandler({ RequestPermissionRequest request ->
                PermissionPolicy.reject(request)
            } as Function<RequestPermissionRequest, RequestPermissionResponse>)
            .build()
    }

    @Override
    synchronized void initialize() {
        requireOpen()
        if (initialized) throw new IllegalStateException('ACP client is already initialized')
        try {
            def response = sdk.initialize(1, null)
            if (response.protocolVersion() != 1) {
                throw new IllegalStateException('Agent did not negotiate ACP v1')
            }
            initialized = true
        } catch (Exception failure) {
            close()
            throw failure
        }
    }

    @Override
    synchronized String createSession(File workingDirectory) {
        requireInitialized()
        if (sessionId != null) throw new IllegalStateException('Only one session per client is supported')
        if (workingDirectory == null || !workingDirectory.isDirectory()) {
            throw new IllegalArgumentException('An existing working directory is required')
        }
        try {
            def response = sdk.newSession(new NewSessionRequest(workingDirectory.canonicalPath, []))
            if (!response.sessionId()) throw new IllegalStateException('Agent returned no session ID')
            sessionId = response.sessionId()
            return sessionId
        } catch (Exception failure) {
            close()
            throw failure
        }
    }

    @Override
    PromptResult prompt(String requestedSession, String message) {
        requireSession(requestedSession)
        if (!message?.trim()) throw new IllegalArgumentException('Prompt must not be empty')
        ActiveTurn turn = new ActiveTurn(requestedSession)
        if (!activeTurn.compareAndSet(null, turn)) {
            throw new IllegalStateException('A prompt is already running')
        }
        try {
            def response = sdk.prompt(new PromptRequest(requestedSession, [new TextContent(message)]))
            return new PromptResult(turn.resultText(), response.stopReason().value())
        } catch (Exception failure) {
            // A timeout or transport failure leaves session state uncertain. Do not reuse it.
            close()
            throw failure
        } finally {
            activeTurn.compareAndSet(turn, null)
        }
    }

    @Override
    void cancel(String requestedSession) {
        requireSession(requestedSession)
        if (activeTurn.get() != null) sdk.cancel(new CancelNotification(requestedSession))
    }

    @Override
    synchronized void close() {
        if (!closed) {
            closed = true
            sdk.close()
        }
    }

    private void onSessionUpdate(SessionNotification event) {
        ActiveTurn turn = activeTurn.get()
        if (turn == null || event.sessionId() != turn.sessionId) return
        def update = event.update()
        if (update instanceof AgentMessageChunk && update.content() instanceof TextContent) {
            turn.append(update.content().text())
        }
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException('ACP client is closed')
    }

    private void requireInitialized() {
        requireOpen()
        if (!initialized) throw new IllegalStateException('Initialize the ACP client first')
    }

    private void requireSession(String requestedSession) {
        requireInitialized()
        if (sessionId == null || sessionId != requestedSession) {
            throw new IllegalArgumentException('Unknown ACP session')
        }
    }

    private static final class ActiveTurn {
        final String sessionId
        private final StringBuilder text = new StringBuilder()
        private boolean overflow

        ActiveTurn(String sessionId) {
            this.sessionId = sessionId
        }

        synchronized void append(String chunk) {
            if (overflow) return
            if (chunk.length() > MAX_RESPONSE_CHARS - text.length()) {
                overflow = true
                return
            }
            text.append(chunk)
        }

        synchronized String resultText() {
            if (overflow) throw new IllegalStateException('Agent response exceeded the size limit')
            text.toString()
        }
    }
}
