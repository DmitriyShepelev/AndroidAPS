package app.aaps.plugins.sync.meallogger.api

import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult

/**
 * Common interface for food database APIs
 * Allows switching between different food databases (OpenFoodFacts, FatSecret, etc.)
 */
interface FoodDatabaseApi {
    
    /**
     * Search for food products by name/query
     * @param query Search query
     * @param page Page number (1-based)
     * @param pageSize Number of results per page
     * @return Result containing search results or error
     */
    suspend fun searchProducts(
        query: String,
        page: Int = 1,
        pageSize: Int = 20
    ): Result<FoodSearchResult>
    
    /**
     * Get product by barcode (UPC/EAN)
     * @param barcode The barcode to lookup
     * @return Result containing the product or error
     */
    suspend fun getProductByBarcode(barcode: String): Result<FoodProduct>
    
    /**
     * Get the display name of this food database
     */
    fun getDatabaseName(): String
    
    /**
     * Check if this database supports barcode lookup
     */
    fun supportsBarcodeLookup(): Boolean = true
}

/**
 * Enum representing available food databases
 */
enum class FoodDatabase(val displayName: String, val key: String) {
    OPEN_FOOD_FACTS("Open Food Facts", "openfoodfacts"),
    FAT_SECRET("FatSecret", "fatsecret");
    
    companion object {
        fun fromKey(key: String): FoodDatabase {
            return entries.find { it.key == key } ?: OPEN_FOOD_FACTS
        }
    }
}
