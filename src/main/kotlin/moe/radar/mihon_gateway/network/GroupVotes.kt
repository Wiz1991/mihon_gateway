package moe.radar.mihon_gateway.network

import io.github.oshai.kotlinlogging.KotlinLogging
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.context.ImplicitContextKeyed
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response

private const val ATSUMARU_SERIES_PATH = "/api/manga/page"
private const val MOST_BYTES_READ = 4L * 1024 * 1024
private val VOTES_OF_THIS_QUESTION = ContextKey.named<GroupVotes>("group votes")
private val logger = KotlinLogging.logger {}
private val json = Json { ignoreUnknownKeys = true }

@Serializable
data class VotedGroup(val name: String, val score: Int)

@Serializable
private class AtsumaruPage(val mangaPage: AtsumaruSeries)

@Serializable
private class AtsumaruSeries(val scanlators: List<VotedGroup>)

/** The readers' votes that an extension loads and leaves out. */
class GroupVotes : ImplicitContextKeyed {
    @Volatile
    var groups: List<VotedGroup> = emptyList()
        private set

    override fun storeInContext(context: Context): Context = context.with(VOTES_OF_THIS_QUESTION, this)

    fun note(page: Response) {
        try {
            val text = page.peekBody(MOST_BYTES_READ).string()
            groups = json.decodeFromString<AtsumaruPage>(text).mangaPage.scanlators
        } catch (failure: Exception) {
            logger.warn(failure) { "Atsumaru's votes could not be read" }
        }
    }
}

class GroupVotesInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val isSeries = response.isSuccessful && response.request.url.encodedPath == ATSUMARU_SERIES_PATH
        if (isSeries) Context.current().get(VOTES_OF_THIS_QUESTION)?.note(response)
        return response
    }
}
