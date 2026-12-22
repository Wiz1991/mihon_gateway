package moe.radar.mihon_gateway.telemetry

import com.fasterxml.jackson.core.JsonStreamContext
import net.logstash.logback.mask.ValueMasker

private const val PART_OF_AN_ADDRESS = """[^\s?"'<>]"""
private val ADDRESS_WITH_QUERY = Regex(
    """(?<!$PART_OF_AN_ADDRESS)([^\s?"'<>/]*+/$PART_OF_AN_ADDRESS*+)\?[^\s"'<>]*""",
)

fun withoutQueries(text: String): String = text.replace(ADDRESS_WITH_QUERY, "$1")

class QueriesStayOutOfTheLog : ValueMasker {
    override fun mask(context: JsonStreamContext, value: Any?): Any? =
        if (value is CharSequence) withoutQueries(value.toString()) else null
}
