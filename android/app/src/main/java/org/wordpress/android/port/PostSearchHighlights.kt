package org.wordpress.android.port

import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import android.icu.text.SearchIterator
import android.icu.text.StringSearch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import java.text.StringCharacterIterator
import java.util.Locale

internal fun String.withPostSearchHighlights(terms: List<String>, locale: Locale): AnnotatedString {
    if (isEmpty() || terms.isEmpty()) return AnnotatedString(this)
    val collator = (Collator.getInstance(locale) as RuleBasedCollator).apply { strength = Collator.PRIMARY }
    val matches = terms.distinct().flatMap { term ->
        val search = StringSearch(term, StringCharacterIterator(this), collator)
        buildList {
            var start = search.first()
            while (start != SearchIterator.DONE) {
                if (search.matchLength > 0) add(start until start + search.matchLength)
                start = search.next()
            }
        }
    }.sortedBy { it.first }
    val ranges = mutableListOf<IntRange>()
    for (match in matches) {
        val previous = ranges.lastOrNull()
        if (previous != null &&
            (match.first <= previous.last || substring(previous.last + 1, match.first).all(Char::isWhitespace))
        ) {
            ranges[ranges.lastIndex] = previous.first..maxOf(previous.last, match.last)
        } else {
            ranges.add(match)
        }
    }
    val style = SpanStyle(background = Color(0xFFFFCC00).copy(alpha = 0.25f))
    return buildAnnotatedString {
        append(this@withPostSearchHighlights)
        ranges.forEach { addStyle(style, it.first, it.last + 1) }
    }
}
