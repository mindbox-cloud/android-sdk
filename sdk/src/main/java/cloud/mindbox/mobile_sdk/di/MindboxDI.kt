package cloud.mindbox.mobile_sdk.di

import android.app.Application
import android.content.Context
import cloud.mindbox.mobile_sdk.di.modules.*
import cloud.mindbox.mobile_sdk.logger.mindboxLogD
import cloud.mindbox.mobile_sdk.utils.loggingRunCatching

internal object MindboxDI {

    internal lateinit var appModule: AppModule

    private val deferredActions = LinkedHashMap<String, AppModule.() -> Unit>()

    fun isInitialized() = MindboxDI::appModule.isInitialized

    fun runWhenInitialized(key: String, action: AppModule.() -> Unit) {
        synchronized(deferredActions) {
            if (!isInitialized()) {
                mindboxLogD("MindboxDI is not initialized, '$key' is deferred until it is")
                deferredActions.remove(key)
                deferredActions[key] = action
                return
            }
        }
        appModule.action()
    }

    fun install(module: AppModule) {
        synchronized(deferredActions) {
            if (isInitialized()) return
            appModule = module
            deferredActions.values.forEach { action -> loggingRunCatching { module.action() } }
            deferredActions.clear()
        }
    }

    fun init(appContext: Context) {
        if (isInitialized()) return

        mindboxLogD("MindboxDI init in ${Thread.currentThread().name}")

        val appContextModule = AppContextModule(
            application = appContext.applicationContext as Application
        )
        val apiModule = ApiModule(
            appContextModule = appContextModule,
        )
        val dataModule = DataModule(
            appContextModule = appContextModule,
            apiModule = apiModule
        )
        val domainModule = DomainModule(
            dataModule = dataModule,
            apiModule = apiModule
        )
        val monitoringModule = MonitoringModule(
            appContextModule = appContextModule,
            dataModule = dataModule,
            apiModule = apiModule,
        )
        val presentationModule = PresentationModule(
            domainModule = domainModule,
            monitoringModule = monitoringModule,
            apiModule = apiModule,
            appContextModule = appContextModule,
            dataModule = dataModule
        )

        install(
            AppModule(
                applicationContextModule = appContextModule,
                apiModule = apiModule,
                dataModule = dataModule,
                domainModule = domainModule,
                monitoringModule = monitoringModule,
                presentationModule = presentationModule,
            )
        )
    }
}
