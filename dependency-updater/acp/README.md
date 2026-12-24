# ACP client (Groovy + Java SDK)

An independent, vendor-neutral JVM module for the planned repair workflow.
It uses ACP v1 over stdio through the official Java SDK (acp-core and
acp-json-jackson2, pinned together). No provider API, ACPX, Node.js wrapper,
or real agent is required to build and run the mock tests.

## Build and test

Requires Java 17+ and Maven (with access to Maven Central).

From the repository root:

```bash
mvn -f dependency-updater/acp/pom.xml clean test
```

The test peer is an independent Groovy subprocess implementing minimal
JSON-RPC messages over stdio. Tests cover initialization, session creation,
streamed text chunks, independent prompt turns, non-success stop reasons,
permission rejection, invalid session calls and prompt timeout.

The source is based on the Java SDK's documented/tagged APIs. The tests
have not yet been executed in the development environment.

## Application interface

- `AcpClient`: protocol-neutral application abstraction
- `AcpClientFactory`: selects an agent via its trusted command and arguments
- `SdkAcpClient`: wraps the Java SDK
- `PromptResult`: accumulated assistant text and stop reason
- `PermissionPolicy`: rejects permission requests; never approves operations

Use one client per role/session, one prompt at a time. Always close it in
a finally block. Interpret any stop reason other than end_turn as incomplete.

Illustrative use (in a Groovy application with this module on its classpath):

```groovy
import dev.dependencymanager.acp.AcpClientFactory

def client = new AcpClientFactory().create(['your-acp-agent', '--acp'])
try {
    client.initialize()
    String session = client.createSession(new File('/absolute/test/workspace'))
    def answer = client.prompt(session, 'Explain this build failure.')
    assert answer.completed
    println answer.text
} finally {
    client.close()
}
```

The command is illustrative; supply the actual ACP launch command for an
installed, authenticated agent. Agent authentication and command selection
are configured locally, not through vendor-specific SDK calls.

## Security and scope

This initial client deliberately advertises no file or terminal handlers
and rejects permission requests. The session working directory is NOT a
sandbox. The agent still has its own operating-system permissions and may
access files, credentials, or networks directly. Use an independently
sandboxed agent, isolated workspace and restricted credentials before
sending real repository content. The SDK starts the subprocess without
inheriting the full environment; its safe defaults and explicitly supplied
environment variables are still available to the process.

The module is not yet integrated with updateDependencies.groovy or
repairWorkflow.groovy. Diagnosis, patch application, review, verified
workspace permissions and commit/push decisions are future steps. The
mock tests neither contact a model nor modify a repository.
