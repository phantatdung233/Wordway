package com.wordway.android.ui

import com.wordway.shared.contracts.CardOrigin
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CardSchedule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReviewSessionDeckStateTest {
    private fun sampleCard(id: String): Card =
        Card(
            id = id,
            trackId = "track-1",
            term = "term-$id",
            canonicalTerm = "term-$id",
            partOfSpeech = PartOfSpeech.NOUN,
            sense = "nghĩa $id",
            phonetic = null,
            example = null,
            topic = null,
            tripId = null,
            difficulty = null,
            completeness = CardCompleteness.COMPLETE,
            origin = CardOrigin.AI,
            isLearnerEdited = false,
            sourceSender = null,
            schedule = CardSchedule.initial("2026-12-13"),
            photos = emptyList(),
            createdAtUtcMs = 1_000L,
            updatedAtUtcMs = 1_000L,
        )

    @Test
    fun `rates cards forward and allows navigating back to change Nhớ rồi or Chưa nhớ without duplicate recalls`() {
        val deck = ReviewSessionDeckState(cards = listOf(sampleCard("c1"), sampleCard("c2"), sampleCard("c3")))
        assertFalse(deck.canGoBack)
        assertEquals("c1", deck.currentCard?.id)

        // Rate c1 as passed, c2 as not passed
        val afterTwo = deck.rateCurrent(passed = true).rateCurrent(passed = false)
        assertTrue(afterTwo.canGoBack)
        assertEquals("c3", afterTwo.currentCard?.id)
        assertEquals(2, afterTwo.ratedCount)
        assertEquals(1, afterTwo.passedCount)

        // Go back to c2 (rated Chưa nhớ) -> change to Nhớ rồi
        val backToC2 = afterTwo.goBack()
        assertEquals("c2", backToC2.currentCard?.id)
        assertEquals(false, backToC2.decisionFor("c2"))

        // Go back again to c1 (rated Nhớ rồi) -> inspect prior decision and keep/override to Chưa nhớ
        val backToC1 = backToC2.goBack()
        assertFalse(backToC1.canGoBack)
        assertEquals("c1", backToC1.currentCard?.id)
        assertEquals(true, backToC1.decisionFor("c1"))

        val updatedAll = backToC1.rateCurrent(passed = false).rateCurrent(passed = true).rateCurrent(passed = true)
        assertTrue(updatedAll.isComplete)
        assertNull(updatedAll.currentCard)
        assertEquals(3, updatedAll.ratedCount)
        assertEquals(2, updatedAll.passedCount)
        assertEquals(
            listOf("c1" to false, "c2" to true, "c3" to true),
            updatedAll.uncommittedDecisions(),
        )
    }

    @Test
    fun `markCommitted prevents duplicate recalls on subsequent flushes`() {
        val initial = ReviewSessionDeckState(cards = listOf(sampleCard("c1"), sampleCard("c2")))
        val partial = initial.rateCurrent(passed = true)
        assertEquals(listOf("c1" to true), partial.uncommittedDecisions())

        val committed = partial.markCommitted(setOf("c1"))
        assertTrue(committed.uncommittedDecisions().isEmpty())

        val finished = committed.rateCurrent(passed = false)
        assertTrue(finished.isComplete)
        assertEquals(listOf("c2" to false), finished.uncommittedDecisions())
    }
}
