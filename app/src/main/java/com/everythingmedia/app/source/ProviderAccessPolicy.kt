package com.everythingmedia.app.source

/**
 * Central provider-level application of the persistent `adultContentEnabled` preference.
 * Non-adult providers always remain available; adult providers are included only when enabled.
 */
object ProviderAccessPolicy {
    fun isAllowed(provider: SourceProvider, adultContentEnabled: Boolean): Boolean =
        adultContentEnabled || !provider.isAdult

    fun filterProviders(
        providers: List<SourceProvider>,
        adultContentEnabled: Boolean,
    ): List<SourceProvider> = providers.filter { isAllowed(it, adultContentEnabled) }

    fun skippedAdultProviders(
        providers: List<SourceProvider>,
        adultContentEnabled: Boolean,
    ): List<SourceProvider> = if (adultContentEnabled) emptyList() else providers.filter { it.isAdult }
}
