package dev.dependencymanager.acp

import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOption
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionSelected
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionRequest
import com.agentclientprotocol.sdk.spec.AcpSchema.RequestPermissionResponse

/** MVP policy: never grant a permission requested by an agent. */
final class PermissionPolicy {
    static RequestPermissionResponse reject(RequestPermissionRequest request) {
        PermissionOption option = request.options().find {
            it.kind() == PermissionOptionKind.REJECT_ONCE
        }
        if (option == null) {
            throw new SecurityException('Agent did not offer a one-time rejection option')
        }
        new RequestPermissionResponse(new PermissionSelected(option.optionId()))
    }
}
