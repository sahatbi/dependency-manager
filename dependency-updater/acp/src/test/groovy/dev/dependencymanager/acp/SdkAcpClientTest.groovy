package dev.dependencymanager.acp

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.nio.file.Path
import java.time.Duration

import static org.junit.jupiter.api.Assertions.*

class SdkAcpClientTest {
    @TempDir
    Path workspace

    @Test
    void collectsOnlyAssistantTextAndSupportsSequentialPrompts() {
        AcpClient client = newClient()
        try {
            client.initialize()
            String session = client.createSession(workspace.toFile())
            assertEquals('mock-session', session)
            PromptResult first = client.prompt(session, 'say hello')
            assertEquals('hello world', first.text)
            assertEquals('end_turn', first.stopReason)
            assertTrue(first.completed)

            PromptResult second = client.prompt(session, 'refuse')
            assertEquals('hello world', second.text)
            assertFalse(second.completed)
            assertEquals('refusal', second.stopReason)
        } finally {
            client.close()
        }
    }

    @Test
    void rejectsPermissionRequestsWhilePromptIsRunning() {
        AcpClient client = newClient()
        try {
            client.initialize()
            String session = client.createSession(workspace.toFile())
            PromptResult result = client.prompt(session, 'permission')
            assertTrue(result.completed)
            assertEquals('permission denied', result.text)
        } finally {
            client.close()
        }
    }

    @Test
    void rejectsCallsBeforeInitializationOrWithWrongSession() {
        AcpClient client = newClient()
        try {
            assertThrows(IllegalStateException) { client.createSession(workspace.toFile()) }
            client.initialize()
            client.createSession(workspace.toFile())
            assertThrows(IllegalArgumentException) { client.prompt('wrong', 'hello') }
        } finally {
            client.close()
        }
        assertThrows(IllegalStateException) { client.initialize() }
    }

    @Test
    void timesOutAndClosesClientWhenAgentNeverAnswers() {
        AcpClient client = newClient(Duration.ofSeconds(5))
        try {
            client.initialize()
            String session = client.createSession(workspace.toFile())
            assertThrows(Exception) { client.prompt(session, 'timeout') }
            assertThrows(IllegalStateException) { client.prompt(session, 'hello') }
        } finally {
            client.close()
        }
    }

    private static AcpClient newClient(Duration timeout = Duration.ofSeconds(15)) {
        String javaName = System.getProperty('os.name').toLowerCase(Locale.ROOT).contains('win') ? 'java.exe' : 'java'
        String java = new File(System.getProperty('java.home'), 'bin/' + javaName).absolutePath
        String classpath = System.getProperty('surefire.test.class.path') ?: System.getProperty('java.class.path')
        new AcpClientFactory().create([java, '-cp', classpath, MockAcpAgent.name], timeout)
    }
}
