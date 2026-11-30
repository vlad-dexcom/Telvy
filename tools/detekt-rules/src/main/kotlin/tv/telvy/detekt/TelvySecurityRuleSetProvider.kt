package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.RuleSet
import io.gitlab.arturbosch.detekt.api.RuleSetProvider

/**
 * Rule set `telvy-security`: plan §3.1 (no custom TLS trust decisions), §3.7 (no JS bridges) and §3.12 (sockets only
 * on explicit LAN/group addresses, remote-control AC-41).
 */
class TelvySecurityRuleSetProvider : RuleSetProvider {
    override val ruleSetId: String = "telvy-security"

    override fun instance(config: Config): RuleSet =
        RuleSet(ruleSetId, listOf(ForbiddenSecurityApi(config), LanSocketApi(config)))
}
