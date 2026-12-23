package com.baystudio.droide.core

internal const val EXTERNAL_ACP_PERMISSION_SCOPE = "external-acp-agent"

 
object PermissionApprovalGate {
    /** One question for one request that changes several resources. Each resource still follows its own rule. */
    suspend fun approvedTogether(permissions: PermissionEngine, approvals: ApprovalManager, action: String, resources: List<String>,
                                 permissionScope: String, kind: String, summary: String, provenance: AgentRequestProvenance): Boolean {
        val effects = resources.associateWith { permissions.decide(action, it, permissionScope) }
        if (PermEffect.DENY in effects.values) return false
        val asked = effects.filterValues { it == PermEffect.ASK }.keys
        if (asked.isEmpty()) return true
        val label = asked.joinToString(", ")
        val decision = approvals.requestApproval(kind, summary, asked.joinToString("\n"), action = action, resource = label.take(500),
            permissionScope = permissionScope, provenance = provenance,
            sessionGrantAction = if (asked.size == 1) action else kind, sessionGrantResource = label)
        return decision == ApprovalDecision.Approved &&
            asked.all { ApprovalPolicyGuard.remainsPermitted(permissions, action, it, permissionScope) }
    }

    suspend fun approved(
        permissions: PermissionEngine,
        approvals: ApprovalManager,
        action: String,
        resource: String,
        permissionScope: String,
        kind: String,
        summary: String,
        detail: String,
        provenance: AgentRequestProvenance,
        approvalSessionId: String = provenance.sessionId,
        sessionGrantAction: String = action,
        sessionGrantResource: String = resource,
        preapproved: Boolean = false,
    ): Boolean = when (permissions.decide(action, resource, permissionScope)) {
        PermEffect.ALLOW -> true
        PermEffect.DENY -> false
        PermEffect.ASK -> if (preapproved) true else {
            val decision = approvals.requestApproval(
                kind = kind,
                summary = summary,
                detail = detail,
                action = action,
                resource = resource,
                permissionScope = permissionScope,
                provenance = provenance,
                approvalSessionId = approvalSessionId,
                sessionGrantAction = sessionGrantAction,
                sessionGrantResource = sessionGrantResource,
            )
            decision == ApprovalDecision.Approved &&
                ApprovalPolicyGuard.remainsPermitted(permissions, action, resource, permissionScope)
        }
    }
}
