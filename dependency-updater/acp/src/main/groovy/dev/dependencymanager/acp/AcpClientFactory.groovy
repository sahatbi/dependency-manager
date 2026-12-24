package dev.dependencymanager.acp

import java.time.Duration

/** Pass only trusted, locally configured executable names and arguments. */
final class AcpClientFactory {
    AcpClient create(List<String> command,
                     Duration timeout = Duration.ofMinutes(5),
                     Map<String, String> environment = [:]) {
        new SdkAcpClient(command, timeout, environment)
    }
}
