package cloud.mindbox.mobile_sdk.di.modules

import cloud.mindbox.mobile_sdk.Mindbox
import cloud.mindbox.mobile_sdk.embedded.EmbeddedBlockContentStore
import cloud.mindbox.mobile_sdk.embedded.EmbeddedBlocksRegistry
import cloud.mindbox.mobile_sdk.embedded.EmbeddedBlocksRegistryImpl
import cloud.mindbox.mobile_sdk.inapp.presentation.*
import cloud.mindbox.mobile_sdk.inapp.presentation.view.*
import cloud.mindbox.mobile_sdk.managers.CartManager
import kotlinx.coroutines.Dispatchers

internal fun PresentationModule(
    domainModule: DomainModule,
    monitoringModule: MonitoringModule,
    apiModule: ApiModule,
    dataModule: DataModule,
    appContextModule: AppContextModule
): PresentationModule = object : PresentationModule,
    ApiModule by apiModule,
    DataModule by dataModule,
    DomainModule by domainModule,
    MonitoringModule by monitoringModule,
    AppContextModule by appContextModule {

    override val inAppMessageViewDisplayer by lazy {
        InAppMessageViewDisplayerImpl(inAppImageSizeStorage)
    }

    override val inAppMessageManager by lazy {
        InAppMessageManagerImpl(
            inAppMessageViewDisplayer = inAppMessageViewDisplayer,
            inAppInteractor = inAppInteractor,
            defaultDispatcher = Dispatchers.IO,
            monitoringInteractor = monitoringInteractor,
            sessionStorageManager = sessionStorageManager,
            userVisitManager = userVisitManager,
            inAppMessageDelayedManager = inAppMessageDelayedManager,
            timeProvider = timeProvider,
            featureToggleManager = featureToggleManager,
            ticketManager = ticketManager,
        )
    }
    override val clipboardManager: ClipboardManager by lazy {
        ClipboardManagerImpl(context = appContext)
    }

    override val webPageRegistry: MindboxWebPageRegistry by lazy {
        MindboxWebPageRegistry()
    }

    private val embeddedBlocksRegistryLazy: Lazy<EmbeddedBlocksRegistry> = lazy {
        EmbeddedBlocksRegistryImpl(inAppInteractor = inAppInteractor, monotonicNow = timeProvider::monotonicMillis)
    }

    override val embeddedBlocksRegistry: EmbeddedBlocksRegistry
        get() = embeddedBlocksRegistryLazy.value

    override val embeddedBlocksRegistryIfCreated: EmbeddedBlocksRegistry?
        get() = embeddedBlocksRegistryLazy.takeIf { registry -> registry.isInitialized() }?.value

    override val embeddedBlockContentStore: EmbeddedBlockContentStore by lazy {
        EmbeddedBlockContentStore().also { store -> appContext.registerComponentCallbacks(store) }
    }

    override val activityManager: ActivityManager by lazy {
        ActivityManagerImpl(callbackInteractor = callbackInteractor, context = appContext)
    }

    override val operationTagsResolver: OperationTagsResolver by lazy {
        OperationTagsResolver(mobileConfigRepository, featureToggleManager)
    }

    override val webViewOperationSender: WebViewOperationSender
        get() = MindboxWebViewOperationSender

    override val webViewLinkRouter: WebViewLinkRouter by lazy {
        MindboxWebViewLinkRouter(appContext)
    }

    override val webViewLocalStateStore: WebViewLocalStateStore by lazy {
        WebViewLocalStateStore(appContext)
    }

    override val cartManager: CartManager by lazy {
        CartManager(mobileConfigRepository, webPageRegistry, gson) { Mindbox.mindboxScope }
    }
}
