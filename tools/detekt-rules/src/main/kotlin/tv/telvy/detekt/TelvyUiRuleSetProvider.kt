package tv.telvy.detekt

import io.gitlab.arturbosch.detekt.api.Config
import io.gitlab.arturbosch.detekt.api.RuleSet
import io.gitlab.arturbosch.detekt.api.RuleSetProvider

/**
 * Rule set `telvy-ui`: localized UI text (features-public AC-2), theme colours (designsystem-v2 AC-5) and no infinite
 * animations (designsystem-v2 AC-21).
 */
class TelvyUiRuleSetProvider : RuleSetProvider {
    override val ruleSetId: String = "telvy-ui"

    override fun instance(config: Config): RuleSet =
        RuleSet(ruleSetId, listOf(HardcodedUiText(config), HardcodedColor(config), InfiniteAnimation(config)))
}
