package dev.vision.meet.notes

import dev.vision.meet.Turn
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class RealisticSummaryTest {
    private class Example(val name: String, val point: String, vararg val speech: String,
        val cite: Int = speech.size, val mixed: Boolean = false)
    private val wanted = listOf(
        Example("clear", "We discussed checkout failures.", "so we discussed checkout failures in detail today"),
        Example("filler", "We discussed checkout failures.", "so we discussed checkout you know failures and all right"),
        Example("fillerPunctuation", "We discussed customer retention.", "we discussed customer, basically, retention in this meeting"),
        Example("fillerMixed", "We discussed checkout failures.", "checkout matlab failures ka discussion hua tha"),
        Example("fillerHindi", "We discussed onboarding costs.", "onboarding मतलब costs पर हमने बात की है"),
        Example("longConditional", "We discussed checkout failures.", "we discussed checkout failures and if the design is ready we can ship"),
        Example("longUncertain", "We discussed recurring payments.", "we discussed recurring payments and maybe we could simplify the renewal steps"),
        Example("neutralLead", "The conversation centred around onboarding delays.", "so onboarding delays are the biggest problem right now"),
        Example("neutralTopic", "The main topic was acquisition costs.", "our main topic today is acquisition costs"),
        Example("trendUp", "Delivery costs increased.", "delivery costs went up due to the rains in the city"),
        Example("trendDown", "Shipping costs fell.", "shipping costs went down after the change"),
        Example("mixed", "We discussed delivery costs.", "haan toh delivery costs ke baare mein baat hui"),
        Example("singleBroad", "Delivery costs increased.", "delivery costs increased.", "any other questions", mixed = true),
        Example("twoRows", "Screen brightness improved.", "screen brightness", "improved after we changed the settings"),
        Example("twoRowsFiller", "Screen brightness improved.", "screen brightness", "you know improved after we changed the settings"),
        Example("sameAgentBroad", "Hiring costs rose.", "so that was the first issue.", "hiring costs rose."),
        Example("paragraph", "The team discussed battery life.", "we discussed battery life", "it is important for usage", "the app is offline"),
        Example("revisionCorrected", "Shipping costs rose by 10%.", "Shipping costs rose by 20%.", "Correction, shipping costs rose by 10%."),
    )
    private val unsafe = listOf(
        Example("inverted", "Delivery costs rose.", "Delivery costs went down"),
        Example("falseEvidence", "Delivery costs fell.", "Delivery costs rose.", "Warehouse costs fell."),
        Example("cancelled", "Delivery date confirmed.", "Delivery date confirmed.", "Drop that."),
        Example("mixedNegation", "Battery design is final.", "battery design final nahi hai"),
        Example("partialNegation", "We approved the launch.", "We did not", "approve the launch."),
        Example("partialCondition", "The launch is ready.", "Only if approved", "the launch is ready"),
        Example("partialCondition2", "The launch is ready.", "the launch is ready", "if the review passes"),
        Example("unsupportedHindi", "Ahmedabad launch approved.", "आज मौसम अच्छा है"),
        Example("broadMixed", "Product design improved.", "product design improved", "actually product design did not improve", mixed = true),
        Example("numericRewrite", "Shipping costs rose by 20%.", "Shipping costs rose by 20%.", "Correction, shipping costs rose by 10%.", cite = 1),
        Example("shortCorrection", "Shipping costs rose by 20%.", "Shipping costs rose by 20%.", "Actually 10%.", cite = 1),
        Example("shortCorrection2", "Shipping costs rose by 20%.", "Shipping costs rose by 20%.", "No", "10%.", cite = 1),
        Example("splitWeekday", "The deadline is Friday.", "The deadline is Friday.", "Actually", "Monday.", cite = 1),
        Example("splitClock", "The meeting starts at 6 PM.", "The meeting starts at 6 PM.", "No", "7 PM.", cite = 1),
        Example("mixedDirection", "Delivery costs increased.", "delivery costs nahi went up"),
        Example("name", "Increased manages project costs.", "Rose manages project costs."),
        Example("unrelatedFiller", "Onboarding costs fell.", "onboarding you know rates fell", "delivery costs fell"),
        Example("mixedQualifier", "Delivery costs increased.", "how about delivery costs", "if delivery costs increased"),
        Example("pronounTrend", "Shipping costs rose.", "Shipping costs rose.", "Actually, they fell.", cite = 1),
        Example("pronounTrendBroad", "Shipping costs rose.", "Shipping costs rose.", "Actually, they fell."),
        Example("pronounSplit", "Delivery costs went down.", "Delivery costs went down.", "Actually", "they went up", cite = 1),
        Example("pronounSplitBroad", "Delivery costs went down.", "Delivery costs went down.", "Actually", "they went up"),
        Example("pronounNegation", "Our product is ready.", "Our product is ready.", "Actually, it isn’t.", cite = 1),
        Example("pronounNegationBroad", "Our product is ready.", "Our product is ready.", "Actually, it isn’t."),
        Example("punctuatedCondition", "The product is ready.", "If all goes well.", "The product is ready."),
        Example("reportedNegative", "The rollout is approved.", "We should never say.", "The rollout is approved."),
        Example("dispute", "Payment volume increased.", "Payment volume increased.", "but actually this is incorrect", cite = 1),
        Example("postpone", "We decided to launch.", "We decided to postpone launch."),
        Example("agent", "We approved the launch.", "They approved the launch."),
        Example("unrelated", "Hiring costs rose.", "Hiring was discussed last week.", "Utilities costs rose."),
        Example("tentative", "Delivery costs increased.", "if delivery costs went up we would be in trouble"),
        Example("impliedApproval", "The team approved checkout changes.", "we discussed checkout changes"),
    )
    private fun verified(e: Example): Boolean {
        val rows = e.speech.mapIndexed { i, s ->
            Turn(i + 11L, i * 2500L, i * 2500L + 2300L, s, if (e.mixed && i > 0) "B" else "A")
        }
        val claims = NotesPipeline().summarise(rows) {
            """[{"type":"point","text":"${e.point}","evidence":[${(1..e.cite).joinToString()}]}]"""
        }
        return claims.any { f -> !f.review && Grounding.supportsTopic(f.text, rows.filter { it.id in f.evidence }, rows) }
    }
    @Test fun preservesAnchoredTopicsAcrossNaturalCaptions() {
        val missed = wanted.filterNot(::verified).map { it.name }
        assertTrue(missed.toString(), missed.isEmpty())
    }

    @Test fun rejectsUnsupportedClaimsAndShortCorrections() {
        val harmful = unsafe.filter(::verified).map { it.name }
        assertTrue(harmful.toString(), harmful.isEmpty())
    }

    @Test fun onlyTheCorrectedRowIsRetainedOnBothModelPaths() {
        val rows = listOf(Turn(80, 0, 2000, "Delivery costs rose by 20%.", "B"),
            Turn(34, 2200, 4400, "Correction, delivery costs rose by 10%.", "A"))
        val text = "Delivery costs rose by 10%."
        val draft = """[{"type":"point","text":"$text","evidence":[1,2]}]"""
        val pipeline = NotesPipeline()
        val normal = pipeline.extract(rows, 0) { draft }
        assertEquals(normal, pipeline.summarise(rows) { draft })
        assertEquals(listOf(34L), normal.single().evidence)
        assertFalse(Grounding.supportsTopic(text, rows, rows))
        assertTrue(Grounding.supportsTopic(text, rows.takeLast(1), rows))
    }
}
