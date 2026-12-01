package tv.telvy.app

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag

/** Nodes outside Home's Continue watching row (continue-watching §3.5): a video may be in both it and a feed row. */
internal val notInContinueWatching: SemanticsMatcher = !hasAnyAncestor(hasTestTag("home_continue_watching"))
