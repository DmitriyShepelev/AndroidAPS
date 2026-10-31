package app.aaps.plugins.sync.meallogger.api

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.sync.meallogger.models.FoodDataSource
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Searches every available food database at once and merges the results, so no database
 * selection is needed. FatSecret joins automatically once credentials are configured.
 */
@Singleton
class FoodDatabaseProvider @Inject constructor(
    private val sp: SP,
    private val aapsLogger: AAPSLogger,
    private val usdaApi: UsdaFoodDataCentralApi,
    private val openFoodFactsApi: OpenFoodFactsApi,
    private val fatSecretApi: FatSecretApi
) {

    companion object {
        const val KEY_FATSECRET_CONSUMER_KEY = "meal_logger_fatsecret_consumer_key"
        const val KEY_FATSECRET_CONSUMER_SECRET = "meal_logger_fatsecret_consumer_secret"
        const val KEY_FATSECRET_OAUTH_METHOD = "meal_logger_fatsecret_oauth_method"
        const val OAUTH_METHOD_2_0 = "oauth2"

        private const val SOURCE_TIMEOUT_MS = 12_000L
        private const val MAX_PAGE_SIZE_PER_SOURCE = 50
        private const val SEARCH_CACHE_MS = 6 * 60 * 60 * 1000L
        private const val BARCODE_CACHE_MS = 24 * 60 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 64

        internal data class SourceOutcome<T>(val sourceName: String, val result: Result<T>)

        /** Merges successful source results; reports failed sources as warnings unless every source failed. */
        internal fun combineSearch(
            query: String,
            page: Int,
            pageSize: Int,
            outcomes: List<SourceOutcome<FoodSearchResult>>,
            localProducts: List<FoodProduct> = emptyList()
        ): Result<FoodSearchResult> {
            val successes = outcomes.mapNotNull { it.result.getOrNull() }
            val warnings = outcomes.filter { it.result.isFailure }
                .map { "${it.sourceName}: ${it.result.exceptionOrNull()?.message ?: "unavailable"}" }
            if (successes.isEmpty() && localProducts.isEmpty()) {
                return Result.failure(Exception("Food search failed. ${warnings.joinToString("; ")}"))
            }
            val products = FoodSearchMerger.mergeAndRank(query, localProducts + successes.flatMap { it.products })
            return Result.success(FoodSearchResult(products, products.size, page, pageSize, warnings))
        }
    }

    private class CacheEntry<T>(val value: T, val expiresAt: Long)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val searchCache = lruCache<FoodSearchResult>()
    private val barcodeCache = lruCache<FoodProduct>()

    private fun <T> lruCache() = object : LinkedHashMap<String, CacheEntry<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<T>>) = size > MAX_CACHE_ENTRIES
    }

    private fun <T> cached(cache: LinkedHashMap<String, CacheEntry<T>>, key: String): T? = synchronized(cache) {
        val entry = cache[key] ?: return null
        if (entry.expiresAt < System.currentTimeMillis()) {
            cache.remove(key)
            null
        } else entry.value
    }

    private fun <T> store(cache: LinkedHashMap<String, CacheEntry<T>>, key: String, value: T, ttlMs: Long) =
        synchronized(cache) { cache[key] = CacheEntry(value, System.currentTimeMillis() + ttlMs) }

    fun isFatSecretConfigured(): Boolean =
        sp.getString(KEY_FATSECRET_CONSUMER_KEY, "").isNotBlank() && sp.getString(KEY_FATSECRET_CONSUMER_SECRET, "").isNotBlank()

    private fun activeSources(): List<FoodDatabaseApi> = buildList {
        add(usdaApi)
        add(openFoodFactsApi)
        if (isFatSecretConfigured()) {
            fatSecretApi.setCredentials(
                sp.getString(KEY_FATSECRET_CONSUMER_KEY, "").trim(),
                sp.getString(KEY_FATSECRET_CONSUMER_SECRET, "").trim()
            )
            fatSecretApi.setOAuthMethod(
                if (sp.getString(KEY_FATSECRET_OAUTH_METHOD, "") == OAUTH_METHOD_2_0) FatSecretApi.OAuthMethod.OAUTH_2_0
                else FatSecretApi.OAuthMethod.OAUTH_1_0
            )
            add(fatSecretApi)
        }
    }

    private fun sourceSignature(sources: List<FoodDatabaseApi>) = sources.joinToString(",") { it.getDatabaseName() }

    /** Runs one call per source in parallel; all sources share one deadline so slow sources cannot add up. */
    private suspend fun <T> queryAll(sources: List<FoodDatabaseApi>, call: suspend (FoodDatabaseApi) -> Result<T>): List<SourceOutcome<T>> {
        val deadline = System.currentTimeMillis() + SOURCE_TIMEOUT_MS
        val pending: List<Pair<FoodDatabaseApi, Deferred<Result<T>>>> = sources.map { api ->
            api to ioScope.async { runCatching { call(api) }.getOrElse { Result.failure(it) } }
        }
        return pending.map { (api, deferred) ->
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val result = withTimeoutOrNull(remaining) { deferred.await() }
                ?: Result.failure<T>(Exception("timed out")).also { deferred.cancel() }
            SourceOutcome(api.getDatabaseName(), result)
        }
    }

    /**
     * Search all sources and merge results. [localProducts] are the user's saved foods that match the query;
     * they are ranked with the online results but not cached.
     */
    suspend fun searchProducts(
        query: String,
        page: Int = 1,
        pageSize: Int = MAX_PAGE_SIZE_PER_SOURCE,
        localProducts: List<FoodProduct> = emptyList()
    ): Result<FoodSearchResult> {
        val trimmed = query.trim()
        val perSource = pageSize.coerceIn(1, MAX_PAGE_SIZE_PER_SOURCE)
        val sources = activeSources()
        val cacheKey = "${trimmed.lowercase(Locale.US)}|$page|$perSource|${sourceSignature(sources)}"

        val online = cached(searchCache, cacheKey)?.let { listOf(SourceOutcome("cache", Result.success(it))) }
            ?: queryAll(sources) { it.searchProducts(trimmed, page, perSource) }.also { outcomes ->
                outcomes.forEach { outcome ->
                    outcome.result.onFailure { aapsLogger.warn(LTag.MEALLOGGER, "${outcome.sourceName} search failed: ${it.message}") }
                }
                if (outcomes.all { it.result.isSuccess }) {
                    combineSearch(trimmed, page, perSource, outcomes).onSuccess { store(searchCache, cacheKey, it, SEARCH_CACHE_MS) }
                }
            }

        val local = localProducts.map { it.copy(dataSource = FoodDataSource.MY_FOODS) }
        return combineSearch(trimmed, page, perSource, online, local)
    }

    /** Look up a barcode in every source and merge matching records, preferring manufacturer label data. */
    suspend fun getProductByBarcode(barcode: String): Result<FoodProduct> {
        val code = barcode.trim()
        val sources = activeSources()
        val cacheKey = "${FoodSearchMerger.gtinKey(code) ?: code}|${sourceSignature(sources)}"
        cached(barcodeCache, cacheKey)?.let { return Result.success(it) }

        val outcomes = queryAll(sources) { it.getProductByBarcode(code) }
        val product = FoodSearchMerger.mergeBarcodeResults(code, outcomes.mapNotNull { it.result.getOrNull() })
            ?: return Result.failure(Exception("Product not found in ${sources.joinToString(", ") { it.getDatabaseName() }}"))
        store(barcodeCache, cacheKey, product, BARCODE_CACHE_MS)
        return Result.success(product)
    }
}
