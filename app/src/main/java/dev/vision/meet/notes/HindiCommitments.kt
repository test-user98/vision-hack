package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Hinglish
import dev.vision.meet.Turn

/** Closed first-person Hindi clauses. An extra name, condition or second task fails the whole match. */
internal object HindiCommitments {
    private val obligation = Regex("""mujhe|mujhko|मुझे|मुझको""")
    private val future = Regex("""main|mai|मैं""")
    private val need = Regex("""karna hai|karni hai|karne hain|करना है|करनी है|करने हैं""")
    private val promise = Regex("""kar(?:u|oo)ng[ai]|करू[ंँ]ग[ाी]""")
    private val voice = Regex("""[A-Z]|[1-9][0-9]*""")
    private val spaces = Regex("""[ \t]+""")
    private const val VERB = "submit|share|upload|post|publish"
    private const val ITEM = "project|report|file|proposal|document"
    private const val NEGATIVE = "नहीं|नही|nahin?|nhi"
    private val body = Regex(
        """(?:aaj|आज|today) (?:((?:1[0-2]|[1-9])(?::[0-5][0-9])? [ap]m)\.? (?:tak|तक) )?""" +
            """(?:(do|दो|two|2|२|to|टू|टु) )?($ITEM|demo videos?) ($VERB) (.+)""")
    private val retraction = Regex(
        """(?:(?:$NEGATIVE|no)[, ]+)?(\S+) (?:(?:aaj|आज|today) )?($ITEM|(?:demo )?videos?) """ +
            """($VERB) (?:$NEGATIVE) (.+)""")

    private fun ending(subject: String) = when {
        obligation.matches(subject) -> need
        future.matches(subject) -> promise
        else -> null
    }

    fun inTurn(turn: Turn): Fact? {
        if (turn.text.length !in 12..160) return null
        val raw = turn.text.trim().replace(spaces, " ")
        val subject = raw.substringBefore(' ').lowercase()
        val ending = ending(subject) ?: return null
        val clause = Hinglish.display(raw.substringAfter(' ')).lowercase().trimEnd('.', '!', '।')
        val (clock, quantity, item, verb, form) = body.matchEntire(clause)?.destructured ?: return null
        if (!ending.matches(form)) return null

        // "do"/दो before a known countable object is Hindi for two. Retain a
        // review when the recogniser instead wrote an ambiguous English sound.
        val ambiguous = quantity == "to" || quantity == "टू" || quantity == "टु"
        val target = when {
            quantity.isNotEmpty() && !item.startsWith("demo video") -> return null
            ambiguous -> "demo videos"
            quantity.isNotEmpty() -> "two demo videos"
            item == "demo videos" -> item
            else -> "the $item"
        }
        val speaker = turn.speaker?.takeIf { !turn.overlap && voice.matches(it) }
        val due = if (clock.isEmpty()) "today" else "today by ${clock.uppercase()}"
        return Fact(0, FactType.ACTION, verb.replaceFirstChar(Char::uppercaseChar) + " " + target,
            listOf(turn.id), speaker?.let { "Speaker $it" }, due, review = ambiguous || speaker == null)
    }

    /** An adjacent speaker may decline their own job, never someone else's. */
    fun withdraws(fact: Fact, reply: Turn): Boolean {
        if (fact.type != FactType.ACTION || reply.overlap || reply.text.length !in 10..160 ||
            !voice.matches(reply.speaker.orEmpty()) || fact.owner != "Speaker ${reply.speaker}") return false
        if (!reply.text.contains("नह") && !reply.text.contains("nah", true) && !reply.text.contains("nhi", true))
            return false
        val line = Hinglish.display(reply.text.trim().replace(spaces, " ")).lowercase().trimEnd('.', '!', '।')
        val (subject, item, verb, form) = retraction.matchEntire(line)?.destructured ?: return false
        if (ending(subject)?.matches(form) != true || !verb.equals(fact.text.substringBefore(' '), true)) return false
        val target = fact.text.substringAfter(' ').lowercase().removePrefix("the ").removePrefix("two ")
        if (item == target) return true
        // Hindi वीडियो does not distinguish the singular and plural.
        return target.removeSuffix("s") == "demo video" &&
            item.removePrefix("demo ").removeSuffix("s") == "video"
    }
}
