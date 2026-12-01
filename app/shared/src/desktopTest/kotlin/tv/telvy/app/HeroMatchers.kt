package tv.telvy.app

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag

/** Nodes outside the Home hero (tv-home-hero): its Play/Details buttons also carry the featured video's title. */
internal val notInHero: SemanticsMatcher = !hasAnyAncestor(hasTestTag("home_hero"))
