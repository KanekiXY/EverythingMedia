package com.everythingmedia.app.source

/**
 * Deterministic lookup order for detail/meta/stream requests. The exact provider that returned
 * the catalog item is preferred first, then providers whose id-prefix rules accept the custom
 * id, then the remaining providers in priority order.
 */
object SourceLookupPolicy {
    fun rankProviders(
        providers: List<SourceProvider>,
        preferredProviderId: String,
        idMatchedProviderIds: Set<String>,
    ): List<SourceProvider> = providers.sortedWith(
        compareBy(
            { if (preferredProviderId.isNotBlank() && it.id == preferredProviderId) 0 else 1 },
            { if (it.id in idMatchedProviderIds) 0 else 1 },
            { it.priority },
        )
    )
}
