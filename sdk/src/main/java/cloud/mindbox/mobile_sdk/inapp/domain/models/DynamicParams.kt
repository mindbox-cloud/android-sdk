package cloud.mindbox.mobile_sdk.inapp.domain.models

import cloud.mindbox.mobile_sdk.inapp.domain.DynamicParamsResult
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning

internal fun InAppType.dynamicParamsStrategy(): DynamicParamsLoadingStrategy? = shownPage()?.dynamicParamsLoadingStrategy

internal fun InAppType.showWarnings(): List<InAppShowWarning> = shownPage()?.showWarnings.orEmpty()

internal fun InAppType.withDynamicParams(loaded: DynamicParamsResult.Loaded): InAppType = when (this) {
    is InAppType.WebView -> copy(layers = layers.withParamsOfShownPage(loaded))
    is InAppType.Embedded -> withDynamicParams(loaded)
    is InAppType.ModalWindow, is InAppType.Snackbar -> this
}

internal fun InAppType.Embedded.withDynamicParams(loaded: DynamicParamsResult.Loaded): InAppType.Embedded =
    copy(layers = layers.withParamsOfShownPage(loaded))

internal fun InApp.withVariant(replaced: InAppType, replacement: InAppType): InApp =
    copy(form = form.copy(variants = form.variants.map { variant -> if (variant === replaced) replacement else variant }))

private fun InAppType.shownPage(): Layer.WebViewLayer? = when (this) {
    is InAppType.WebView -> layers.shownPage()
    is InAppType.Embedded -> layers.shownPage()
    is InAppType.ModalWindow, is InAppType.Snackbar -> null
}

private fun List<Layer>.shownPage(): Layer.WebViewLayer? = filterIsInstance<Layer.WebViewLayer>().firstOrNull()

private fun List<Layer>.withParamsOfShownPage(loaded: DynamicParamsResult.Loaded): List<Layer> {
    val page = shownPage() ?: return this
    return map { layer -> if (layer === page) page.copy(dynamicParams = loaded.params, showWarnings = loaded.warnings) else layer }
}
