package cloud.mindbox.mobile_sdk.inapp.domain.models

import com.google.gson.JsonElement

internal fun InAppType.dynamicParamsStrategy(): DynamicParamsLoadingStrategy? = shownPage()?.dynamicParamsLoadingStrategy

internal fun InAppType.withDynamicParams(params: Map<String, JsonElement>): InAppType = when (this) {
    is InAppType.WebView -> copy(layers = layers.withParamsOfShownPage(params))
    is InAppType.Embedded -> withDynamicParams(params)
    is InAppType.ModalWindow, is InAppType.Snackbar -> this
}

internal fun InAppType.Embedded.withDynamicParams(params: Map<String, JsonElement>): InAppType.Embedded =
    copy(layers = layers.withParamsOfShownPage(params))

internal fun InApp.withVariant(replaced: InAppType, replacement: InAppType): InApp =
    copy(form = form.copy(variants = form.variants.map { variant -> if (variant === replaced) replacement else variant }))

private fun InAppType.shownPage(): Layer.WebViewLayer? = when (this) {
    is InAppType.WebView -> layers.shownPage()
    is InAppType.Embedded -> layers.shownPage()
    is InAppType.ModalWindow, is InAppType.Snackbar -> null
}

private fun List<Layer>.shownPage(): Layer.WebViewLayer? = filterIsInstance<Layer.WebViewLayer>().firstOrNull()

private fun List<Layer>.withParamsOfShownPage(params: Map<String, JsonElement>): List<Layer> {
    val page = shownPage() ?: return this
    return map { layer -> if (layer === page) page.copy(dynamicParams = params) else layer }
}
