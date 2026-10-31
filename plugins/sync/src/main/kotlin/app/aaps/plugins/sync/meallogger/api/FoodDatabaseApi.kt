package app.aaps.plugins.sync.meallogger.api

import app.aaps.plugins.sync.meallogger.models.FoodProduct
import app.aaps.plugins.sync.meallogger.models.FoodSearchResult

/**
 * Common interface for food database APIs. Searches combine every available implementation.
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
}
