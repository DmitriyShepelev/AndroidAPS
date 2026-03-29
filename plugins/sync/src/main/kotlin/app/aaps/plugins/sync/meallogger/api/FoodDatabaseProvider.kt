package app.aaps.plugins.sync.meallogger.api

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Provider that manages food database API selection based on user preferences.
 * Supports switching between OpenFoodFacts and FatSecret databases.
 * For FatSecret, supports both OAuth 1.0 and OAuth 2.0 authentication methods.
 */
@Singleton
class FoodDatabaseProvider @Inject constructor(
    private val sp: SP,
    private val aapsLogger: AAPSLogger,
    private val openFoodFactsApi: OpenFoodFactsApi,
    private val fatSecretApi: FatSecretApi
) {
    
    companion object {
        const val KEY_FOOD_DATABASE = "meal_logger_food_database"
        const val KEY_FATSECRET_CONSUMER_KEY = "meal_logger_fatsecret_consumer_key"
        const val KEY_FATSECRET_CONSUMER_SECRET = "meal_logger_fatsecret_consumer_secret"
        const val KEY_FATSECRET_OAUTH_METHOD = "meal_logger_fatsecret_oauth_method"
        
        // OAuth method values
        const val OAUTH_METHOD_1_0 = "oauth1"
        const val OAUTH_METHOD_2_0 = "oauth2"
    }
    
    /**
     * Get the currently selected food database
     */
    fun getSelectedDatabase(): FoodDatabase {
        val key = sp.getString(KEY_FOOD_DATABASE, FoodDatabase.OPEN_FOOD_FACTS.key)
        return FoodDatabase.fromKey(key)
    }
    
    /**
     * Set the food database to use
     */
    fun setDatabase(database: FoodDatabase) {
        sp.putString(KEY_FOOD_DATABASE, database.key)
        aapsLogger.info(LTag.MEALLOGGER, "Food database changed to: ${database.displayName}")
    }
    
    /**
     * Get the selected OAuth method for FatSecret
     */
    fun getFatSecretOAuthMethod(): FatSecretApi.OAuthMethod {
        val methodKey = sp.getString(KEY_FATSECRET_OAUTH_METHOD, OAUTH_METHOD_1_0)
        return when (methodKey) {
            OAUTH_METHOD_2_0 -> FatSecretApi.OAuthMethod.OAUTH_2_0
            else -> FatSecretApi.OAuthMethod.OAUTH_1_0
        }
    }
    
    /**
     * Set the OAuth method for FatSecret
     */
    fun setFatSecretOAuthMethod(method: FatSecretApi.OAuthMethod) {
        val methodKey = when (method) {
            FatSecretApi.OAuthMethod.OAUTH_1_0 -> OAUTH_METHOD_1_0
            FatSecretApi.OAuthMethod.OAUTH_2_0 -> OAUTH_METHOD_2_0
        }
        sp.putString(KEY_FATSECRET_OAUTH_METHOD, methodKey)
        fatSecretApi.setOAuthMethod(method)
        aapsLogger.info(LTag.MEALLOGGER, "FatSecret OAuth method changed to: $method")
    }
    
    /**
     * Get the current food database API based on user preferences
     */
    fun getCurrentApi(): FoodDatabaseApi {
        return when (getSelectedDatabase()) {
            FoodDatabase.OPEN_FOOD_FACTS -> openFoodFactsApi
            FoodDatabase.FAT_SECRET -> {
                // Configure FatSecret API with stored credentials
                val consumerKey = sp.getString(KEY_FATSECRET_CONSUMER_KEY, "")
                val consumerSecret = sp.getString(KEY_FATSECRET_CONSUMER_SECRET, "")
                if (consumerKey.isNotEmpty() && consumerSecret.isNotEmpty()) {
                    fatSecretApi.setCredentials(consumerKey, consumerSecret)
                }
                // Set the OAuth method
                fatSecretApi.setOAuthMethod(getFatSecretOAuthMethod())
                fatSecretApi
            }
        }
    }
    
    /**
     * Search for food products using the currently selected database
     */
    suspend fun searchProducts(
        query: String,
        page: Int = 1,
        pageSize: Int = 20
    ): Result<FoodSearchResult> {
        val api = getCurrentApi()
        aapsLogger.debug(LTag.MEALLOGGER, "Searching food database: ${api.getDatabaseName()}, query: $query")
        return api.searchProducts(query, page, pageSize)
    }
    
    /**
     * Look up product by barcode using the currently selected database
     */
    suspend fun getProductByBarcode(barcode: String): Result<FoodProduct> {
        val api = getCurrentApi()
        aapsLogger.debug(LTag.MEALLOGGER, "Looking up barcode in ${api.getDatabaseName()}: $barcode")
        return api.getProductByBarcode(barcode)
    }
    
    /**
     * Get the display name of the currently selected database
     */
    fun getCurrentDatabaseName(): String {
        return getCurrentApi().getDatabaseName()
    }
    
    /**
     * Check if the currently selected database supports barcode lookup
     */
    fun supportsBarcodeLookup(): Boolean {
        return getCurrentApi().supportsBarcodeLookup()
    }
    
    /**
     * Get list of available food databases
     */
    fun getAvailableDatabases(): List<FoodDatabase> {
        return FoodDatabase.entries.toList()
    }
    
    /**
     * Check if FatSecret is properly configured with API credentials
     */
    fun isFatSecretConfigured(): Boolean {
        val consumerKey = sp.getString(KEY_FATSECRET_CONSUMER_KEY, "")
        val consumerSecret = sp.getString(KEY_FATSECRET_CONSUMER_SECRET, "")
        return consumerKey.isNotEmpty() && consumerSecret.isNotEmpty()
    }
    
    /**
     * Save FatSecret API credentials
     */
    fun saveFatSecretCredentials(consumerKey: String, consumerSecret: String) {
        sp.putString(KEY_FATSECRET_CONSUMER_KEY, consumerKey)
        sp.putString(KEY_FATSECRET_CONSUMER_SECRET, consumerSecret)
        fatSecretApi.setCredentials(consumerKey, consumerSecret)
        aapsLogger.info(LTag.MEALLOGGER, "FatSecret credentials saved")
    }
}
