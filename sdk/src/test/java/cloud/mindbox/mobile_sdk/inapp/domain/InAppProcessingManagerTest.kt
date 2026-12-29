package cloud.mindbox.mobile_sdk.inapp.domain

import cloud.mindbox.mobile_sdk.inapp.domain.models.showWarnings
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarningReason
import cloud.mindbox.mobile_sdk.models.operation.request.InAppShowWarning
import kotlinx.coroutines.flow.flowOf
import android.content.Context
import cloud.mindbox.mobile_sdk.InitializeLock
import cloud.mindbox.mobile_sdk.di.MindboxDI
import cloud.mindbox.mobile_sdk.inapp.data.managers.SEND_INAPP_TAGS_FEATURE
import cloud.mindbox.mobile_sdk.inapp.data.managers.SessionStorageManager
import cloud.mindbox.mobile_sdk.inapp.data.mapper.InAppMapper
import cloud.mindbox.mobile_sdk.inapp.data.repositories.InAppGeoRepositoryImpl
import cloud.mindbox.mobile_sdk.inapp.data.repositories.InAppSegmentationRepositoryImpl
import cloud.mindbox.mobile_sdk.inapp.data.repositories.InAppTargetingErrorRepositoryImpl
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.InAppContentFetcher
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.FeatureToggleManager
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.GeoSerializationManager
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.managers.InAppFailureTracker
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.InAppGeoRepository
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.InAppRepository
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.InAppSegmentationRepository
import cloud.mindbox.mobile_sdk.inapp.domain.interfaces.repositories.InAppTargetingErrorRepository
import cloud.mindbox.mobile_sdk.inapp.domain.models.*
import cloud.mindbox.mobile_sdk.managers.DbManager
import cloud.mindbox.mobile_sdk.managers.GatewayManager
import cloud.mindbox.mobile_sdk.models.*
import cloud.mindbox.mobile_sdk.models.operation.request.FailureReason
import cloud.mindbox.mobile_sdk.utils.TimeProvider
import com.android.volley.NetworkResponse
import com.android.volley.VolleyError
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import io.mockk.*
import io.mockk.junit4.MockKRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

internal class InAppProcessingManagerTest {

    @get:Rule
    val mockkRule = MockKRule(this)

    private val event = InAppEventType.OrdinalEvent(EventType.SyncOperation("testEvent"), null)

    private val mockkInAppContentFetcher = mockk<InAppContentFetcher> {
        coEvery { fetchContent(any(), any()) } returns true
    }

    private val mockInAppRepository = mockk<InAppRepository> {
        every {
            sendUserTargeted(any(), any())
        } just runs
        every {
            saveTargetedInAppWithEvent(any(), any())
        } just runs
    }

    private val mockkInAppGeoRepository = mockk<InAppGeoRepository> {
        every { getGeoFetchedStatus() } returns GeoFetchStatus.GEO_FETCH_SUCCESS
        coEvery { fetchGeo() } just runs
        every { setGeoStatus(any()) } just runs
        every { getGeo() } returns GeoTargetingStub.getGeoTargeting().copy(
            cityId = "234", regionId = "regionId", countryId = "123"
        )
    }

    private val mockkInAppSegmentationRepository = mockk<InAppSegmentationRepository> {
        every {
            getCustomerSegmentationFetched()
        } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS

        coEvery { fetchCustomerSegmentations() } just runs

        every {
            getCustomerSegmentations()
        } returns listOf(
            SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                segmentation = "segmentationEI", segment = "segmentEI"
            )
        )
    }

    private val mockTimeProvider: TimeProvider = mockk()

    private val sessionStorageManager = spyk(SessionStorageManager(mockTimeProvider))

    private val context: Context = mockk(relaxed = true)
    private val inAppMapper: InAppMapper = mockk(relaxed = true)
    private val geoSerializationManager: GeoSerializationManager = mockk(relaxed = true)
    private val gatewayManager: GatewayManager = mockk(relaxed = true)
    private val inAppFailureTracker: InAppFailureTracker = mockk(relaxed = true)
    private val featureToggleManager: FeatureToggleManager = mockk(relaxed = true)
    private val inAppTargetingErrorRepository: InAppTargetingErrorRepository =
        spyk(InAppTargetingErrorRepositoryImpl(sessionStorageManager))

    private val inAppGeoRepositoryTestImpl: InAppGeoRepositoryImpl =
        spyk(
            InAppGeoRepositoryImpl(
                context = context,
                inAppMapper = inAppMapper,
                geoSerializationManager = geoSerializationManager,
                sessionStorageManager = sessionStorageManager,
                gatewayManager = gatewayManager
            )
        )

    private val inAppSegmentationRepositoryTestImpl: InAppSegmentationRepository =
        spyk(
            InAppSegmentationRepositoryImpl(
                inAppMapper = inAppMapper,
                sessionStorageManager = sessionStorageManager,
                gatewayManager = gatewayManager
            )
        )

    private fun setDIModule(
        geoRepository: InAppGeoRepository,
        segmentationRepository: InAppSegmentationRepository,
        targetingErrorRepository: InAppTargetingErrorRepository = inAppTargetingErrorRepository
    ) {
        val appModuleMock = mockk<cloud.mindbox.mobile_sdk.di.modules.AppModule>(relaxed = true)
        every { appModuleMock.inAppGeoRepository } returns geoRepository
        every { appModuleMock.inAppSegmentationRepository } returns segmentationRepository
        every { appModuleMock.inAppTargetingErrorRepository } returns targetingErrorRepository
        every { appModuleMock.inAppRepository } returns mockInAppRepository
        every { appModuleMock.gson } returns Gson()
        every { appModuleMock.sessionStorageManager } returns sessionStorageManager
        every { appModuleMock.inAppProcessingManager } returns inAppProcessingManager
        every { MindboxDI.appModule } returns appModuleMock
    }

    @Before
    fun onTestStart() {
        // mockk 'by mindboxInject { }'
        mockkObject(MindboxDI)
        setDIModule(mockkInAppGeoRepository, mockkInAppSegmentationRepository)
    }

    private val dynamicParamsLoader: DynamicParamsLoader = mockk()

    private val inAppProcessingManager = InAppProcessingManagerImpl(
        inAppGeoRepository = mockkInAppGeoRepository,
        inAppSegmentationRepository = mockkInAppSegmentationRepository,
        inAppTargetingErrorRepository = inAppTargetingErrorRepository,
        inAppContentFetcher = mockkInAppContentFetcher,
        inAppRepository = mockInAppRepository,
        inAppFailureTracker = inAppFailureTracker,
        featureToggleManager = featureToggleManager,
        dynamicParamsLoader = dynamicParamsLoader,
    )

    private val strategy = InAppStub.getByOperationStrategy()

    private val personalParams = mapOf("html" to JsonPrimitive("<p>personal</p>"))

    private fun personalizedInApp(id: String): InApp {
        val webView = InAppStub.getWebView()
        val layers = webView.layers.map { layer -> (layer as Layer.WebViewLayer).copy(dynamicParamsLoadingStrategy = strategy) }
        return InAppStub.getInApp().copy(
            id = id,
            targeting = InAppStub.getTargetingTrueNode(),
            form = Form(variants = listOf(webView.copy(inAppId = id, layers = layers))),
        )
    }

    private fun InApp.loadedParams(): Map<String, JsonElement>? =
        ((form.variants.single() as InAppType.WebView).layers.single() as Layer.WebViewLayer).dynamicParams

    private val inAppProcessingManagerTestImpl = InAppProcessingManagerImpl(
        inAppGeoRepository = inAppGeoRepositoryTestImpl,
        inAppSegmentationRepository = inAppSegmentationRepositoryTestImpl,
        inAppTargetingErrorRepository = inAppTargetingErrorRepository,
        inAppContentFetcher = mockkInAppContentFetcher,
        inAppRepository = mockInAppRepository,
        inAppFailureTracker = inAppFailureTracker,
        featureToggleManager = featureToggleManager,
        dynamicParamsLoader = dynamicParamsLoader,
    )

    private fun setupTestGeoRepositoryForErrorScenario() {
        sessionStorageManager.state.geoFetchStatus = GeoFetchStatus.GEO_NOT_FETCHED
        every { inAppGeoRepositoryTestImpl.getGeoFetchedStatus() } answers { callOriginal() }
        coEvery { inAppGeoRepositoryTestImpl.fetchGeo() } throws GeoError(VolleyError())
        every { inAppGeoRepositoryTestImpl.setGeoStatus(any()) } answers { callOriginal() }
    }

    private fun setupTestSegmentationRepositoryForErrorScenario() {
        sessionStorageManager.state.customerSegmentationFetchStatus = CustomerSegmentationFetchStatus.SEGMENTATION_NOT_FETCHED
        every { inAppSegmentationRepositoryTestImpl.getCustomerSegmentationFetched() } answers { callOriginal() }
        coEvery { inAppSegmentationRepositoryTestImpl.fetchCustomerSegmentations() } throws CustomerSegmentationError(VolleyError())
        coEvery { inAppSegmentationRepositoryTestImpl.setCustomerSegmentationStatus(any()) } answers { callOriginal() }
    }

    @Test
    fun `check targeting returns false sends 0 targeted requests`() = runTest {
        val testInApp = mockk<InApp>(relaxed = true)
        every {
            testInApp.targeting.checkTargeting(any())
        } returns false
        coEvery {
            testInApp.targeting.fetchTargetingInfo(any())
        } just runs
        inAppProcessingManager.sendTargetedInApp(
            testInApp,
            InAppEventType.OrdinalEvent(EventType.AsyncOperation(""), "")
        )
        verify(exactly = 0) {
            mockInAppRepository.sendUserTargeted(any(), any())
        }
    }

    @Test
    fun `sendTargetedInApp passes inApp tags when tags feature enabled`() = runTest {
        val tags = mapOf("templateType" to "Popup")
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns true
        val testInApp = mockk<InApp>(relaxed = true)
        every { testInApp.id } returns "123"
        every { testInApp.tags } returns tags
        every { testInApp.targeting.checkTargeting(any()) } returns true
        coEvery { testInApp.targeting.fetchTargetingInfo(any()) } just runs
        inAppProcessingManager.sendTargetedInApp(
            testInApp,
            InAppEventType.OrdinalEvent(EventType.AsyncOperation(""), "")
        )
        verify(exactly = 1) {
            mockInAppRepository.sendUserTargeted(inAppId = "123", tags = tags)
        }
    }

    @Test
    fun `sendTargetedInApp passes null tags when tags feature disabled`() = runTest {
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns false
        val testInApp = mockk<InApp>(relaxed = true)
        every { testInApp.id } returns "123"
        every { testInApp.tags } returns mapOf("templateType" to "Popup")
        every { testInApp.targeting.checkTargeting(any()) } returns true
        coEvery { testInApp.targeting.fetchTargetingInfo(any()) } just runs
        inAppProcessingManager.sendTargetedInApp(
            testInApp,
            InAppEventType.OrdinalEvent(EventType.AsyncOperation(""), "")
        )
        verify(exactly = 1) {
            mockInAppRepository.sendUserTargeted(inAppId = "123", tags = null)
        }
    }

    @Test
    fun `choose inApp to show chooses first correct inApp`() = runTest {
        val validId = "validId"
        val expectedResult = InAppStub
            .getInApp()
            .copy(
                id = validId,
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(
                        InAppStub.getModalWindow().copy(
                            inAppId = validId
                        )
                    )
                )
            )

        val actualResult = inAppProcessingManager.chooseInAppToShow(
            listOf(
                InAppStub.getInApp().copy(
                    id = "123",
                    targeting = InAppStub.getTargetingRegionNode().copy(
                        type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId")
                    )
                ),
                InAppStub
                    .getInApp()
                    .copy(
                        id = validId,
                        targeting = InAppStub.getTargetingTrueNode(),
                        form = InAppStub.getInApp().form.copy(
                            variants = listOf(
                                InAppStub.getModalWindow().copy(
                                    inAppId = validId
                                )
                            )
                        )
                    ),
            ),
            event
        )
        assertEquals(expectedResult, actualResult)
    }

    @Test
    fun `choose inApp to show loads the params of a winner with a strategy into its page layer`() = runTest {
        coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Loaded(personalParams)

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("personal")), event)

        assertEquals("personal", actualResult?.id)
        assertEquals(personalParams, actualResult?.loadedParams())
        verify(exactly = 1) { inAppFailureTracker.clearFailures() }
        verify(exactly = 0) { inAppFailureTracker.sendCollectedFailures() }
    }

    @Test
    fun `client operations are released before the data of a startup in-app is loaded`() = runTest {
        mockkObject(InitializeLock)
        try {
            every { InitializeLock.complete(any()) } just runs
            coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Loaded(personalParams)

            val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("personal")), InAppEventType.AppStartup)

            assertEquals("personal", actualResult?.id)
            coVerifyOrder {
                InitializeLock.complete(InitializeLock.State.APP_STARTED)
                dynamicParamsLoader.load(strategy)
            }
        } finally {
            unmockkObject(InitializeLock)
        }
    }

    @Test
    fun `the data load of an in-app shown by an operation does not release client operations`() = runTest {
        mockkObject(InitializeLock)
        try {
            every { InitializeLock.complete(any()) } just runs
            coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Loaded(personalParams)

            inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("personal")), event)

            coVerify(exactly = 1) { dynamicParamsLoader.load(strategy) }
            verify(exactly = 0) { InitializeLock.complete(any()) }
        } finally {
            unmockkObject(InitializeLock)
        }
    }

    @Test
    fun `choose inApp to show takes the next candidate when the params of the first fail and keeps its failure to itself`() = runTest {
        val failure = DynamicParamsResult.Failed("Operation Template.Personalize answered with status ValidationError", isNetworkError = false)
        coEvery { dynamicParamsLoader.load(strategy) } returnsMany listOf(failure, DynamicParamsResult.Loaded(personalParams))

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("first"), personalizedInApp("second")), event)

        assertEquals("second", actualResult?.id)
        assertEquals(personalParams, actualResult?.loadedParams())
        verify(exactly = 0) { inAppFailureTracker.collectFailure(any(), any(), any(), any()) }
        verify(exactly = 1) { inAppFailureTracker.clearFailures() }
        verify(exactly = 0) { inAppFailureTracker.sendCollectedFailures() }
    }

    @Test
    fun `the warnings of the load go with the in-app that was chosen by it`() = runTest {
        val warnings = listOf(InAppShowWarning(InAppShowWarningReason.TICKET_PROVIDER_TIMEOUT))
        coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Loaded(personalParams, warnings)

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("personal")), event)

        assertEquals(warnings, actualResult?.form?.variants?.single()?.showWarnings())
    }

    @Test
    fun `an in-app without a strategy shown after a refused one carries no warnings`() = runTest {
        coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Failed("statusCode=400", isNetworkError = true)
        val plain = InAppStub.getInApp().copy(
            id = "plain",
            targeting = InAppStub.getTargetingTrueNode(),
            form = InAppStub.getInApp().form.copy(variants = listOf(InAppStub.getWebView().copy(inAppId = "plain"))),
        )

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("personal"), plain), event)

        assertEquals("plain", actualResult?.id)
        assertEquals(emptyList<InAppShowWarning>(), actualResult?.form?.variants?.single()?.showWarnings())
    }

    @Test
    fun `choose inApp to show stops at the candidate whose session ended and reports nothing`() = runTest {
        coEvery { dynamicParamsLoader.load(strategy) } returnsMany listOf(
            DynamicParamsResult.Failed("timeout", isNetworkError = true),
            DynamicParamsResult.SessionEnded,
        )
        val inApps = listOf(personalizedInApp("first"), personalizedInApp("second"), personalizedInApp("third"))

        val actualResult = inAppProcessingManager.chooseInAppToShow(inApps, event)

        assertNull(actualResult)
        coVerify(exactly = 2) { dynamicParamsLoader.load(strategy) }
        verify(exactly = 0) { inAppFailureTracker.collectFailure(any(), any(), any(), any()) }
        verify(exactly = 0) { inAppFailureTracker.sendCollectedFailures() }
        verify(exactly = 1) { inAppFailureTracker.clearFailures() }
    }

    @Test
    fun `choose inApp to show sends the collected failures when no candidate got its params`() = runTest {
        coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Failed("timeout", isNetworkError = true)

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(personalizedInApp("first"), personalizedInApp("second")), event)

        assertNull(actualResult)
        verifyOrder {
            inAppFailureTracker.collectFailure("first", FailureReason.DYNAMIC_PARAMS_LOADING_FAILED, "timeout", any())
            inAppFailureTracker.collectFailure("second", FailureReason.DYNAMIC_PARAMS_LOADING_FAILED, "timeout", any())
            inAppFailureTracker.sendCollectedFailures()
        }
    }

    @Test
    fun `choose inApp to show asks the operation of a failed candidate once when a targeting error restarts the selection`() = runTest {
        setDIModule(inAppGeoRepositoryTestImpl, mockkInAppSegmentationRepository)
        setupTestGeoRepositoryForErrorScenario()
        coEvery { dynamicParamsLoader.load(strategy) } returns DynamicParamsResult.Failed("timeout", isNetworkError = true)
        val geoTargeted = InAppStub.getInApp().copy(id = "geo", targeting = InAppStub.getTargetingCountryNode())

        val actualResult = inAppProcessingManagerTestImpl.chooseInAppToShow(listOf(personalizedInApp("first"), geoTargeted), event)

        assertNull(actualResult)
        assertEquals(GeoFetchStatus.GEO_FETCH_ERROR, sessionStorageManager.state.geoFetchStatus)
        coVerify(exactly = 1) { dynamicParamsLoader.load(strategy) }
        verify(exactly = 1) { inAppFailureTracker.collectFailure("first", FailureReason.DYNAMIC_PARAMS_LOADING_FAILED, "timeout", any()) }
    }

    @Test
    fun `choose inApp to show loads no params for a candidate whose targeting fails`() = runTest {
        val notTargeted = personalizedInApp("not-targeted").copy(targeting = InAppStub.getTargetingRegionNode().copy(type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId")))

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(notTargeted), event)

        assertNull(actualResult)
        coVerify(exactly = 0) { dynamicParamsLoader.load(any()) }
    }

    @Test
    fun `choose inApp to show leaves the winner targeting to the caller`() = runTest {
        val winner = InAppStub.getInApp().copy(
            id = "winner",
            targeting = InAppStub.getTargetingTrueNode(),
            form = InAppStub.getInApp().form.copy(
                variants = listOf(InAppStub.getModalWindow().copy(inAppId = "winner"))
            )
        )

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(winner), event)

        assertEquals(winner, actualResult)
        verify(exactly = 0) { mockInAppRepository.sendUserTargeted(any(), any()) }
        verify(exactly = 0) { mockInAppRepository.saveTargetedInAppWithEvent(any(), any()) }
    }

    @Test
    fun `choose inApp to show fetches the variant the caller picked`() = runTest {
        val mixed = InAppStub.getInApp().copy(
            id = "mixed",
            targeting = InAppStub.getTargetingTrueNode(),
            form = InAppStub.getInApp().form.copy(
                variants = listOf(
                    InAppStub.getEmbedded().copy(inAppId = "mixed"),
                    InAppStub.getModalWindow().copy(inAppId = "mixed")
                )
            )
        )

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(mixed), event) { inApp ->
            inApp.form.variants.firstOrNull { variant -> variant !is InAppType.Embedded }
        }

        assertEquals(mixed, actualResult)
        coVerify {
            mockkInAppContentFetcher.fetchContent("mixed", match { it is InAppType.ModalWindow })
        }
    }

    @Test
    fun `choose inApp to show skips a candidate whose variant the caller cannot render`() = runTest {
        val embeddedOnly = InAppStub.getInApp().copy(
            id = "embedded-only",
            targeting = InAppStub.getTargetingTrueNode(),
            form = InAppStub.getInApp().form.copy(
                variants = listOf(InAppStub.getEmbedded().copy(inAppId = "embedded-only"))
            )
        )

        val actualResult = inAppProcessingManager.chooseInAppToShow(listOf(embeddedOnly), event) { inApp ->
            inApp.form.variants.firstOrNull { variant -> variant !is InAppType.Embedded }
        }

        assertNull(actualResult)
        coVerify(exactly = 0) { mockkInAppContentFetcher.fetchContent(any(), any()) }
    }

    @Test
    fun `choose inApp to show has no choosable inApps`() = runTest {
        assertNull(
            inAppProcessingManager.chooseInAppToShow(
                listOf(
                    InAppStub.getInApp().copy(
                        id = "123",
                        targeting = InAppStub.getTargetingRegionNode().copy(
                            type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId")
                        )
                    ),
                    InAppStub.getInApp().copy(
                        id = "123",
                        targeting = InAppStub.getTargetingRegionNode().copy(
                            type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId2")
                        )
                    ),
                ),
                event
            )
        )
    }

    @Test
    fun `choose inApp to show general error`() {
        every { mockkInAppGeoRepository.getGeo() } throws Error()

        assertThrows(Throwable::class.java) {
            runBlocking {
                MindboxDI.appModule.inAppProcessingManager.chooseInAppToShow(
                    listOf(
                        InAppStub.getInApp().copy(
                            id = "123",
                            targeting = InAppStub.getTargetingRegionNode().copy(
                                type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId")
                            )
                        ),
                        InAppStub.getInApp().copy(
                            id = "123",
                            targeting = InAppStub.getTargetingRegionNode().copy(
                                type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId2")
                            )
                        ),
                    ),
                    event
                )
            }
        }
    }

    @Test
    fun `send inapptargeting for or node when geo return 500`() = runTest {
        setDIModule(inAppGeoRepositoryTestImpl, mockkInAppSegmentationRepository)
        setupTestGeoRepositoryForErrorScenario()
        val testInApp = InAppStub.getInApp().copy(
            targeting = TreeTargeting.UnionNode(
                type = TreeTargetingDto.UnionNodeDto.OR_JSON_NAME,
                nodes = listOf(
                    InAppStub.getTargetingCountryNode().copy(kind = Kind.NEGATIVE),
                    InAppStub.getTargetingTrueNode()
                )
            )
        )

        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)

        verify(exactly = 1) { mockInAppRepository.sendUserTargeted(any(), any()) }
        assertEquals(GeoFetchStatus.GEO_FETCH_ERROR, sessionStorageManager.state.geoFetchStatus)
    }

    @Test
    fun `send inapptargeting for or node when customer segment return 500`() = runTest {
        setDIModule(mockkInAppGeoRepository, inAppSegmentationRepositoryTestImpl)
        setupTestSegmentationRepositoryForErrorScenario()
        val testInApp = InAppStub.getInApp().copy(
            targeting = TreeTargeting.UnionNode(
                type = TreeTargetingDto.UnionNodeDto.OR_JSON_NAME,
                nodes = listOf(
                    InAppStub.getTargetingSegmentNode().copy(kind = Kind.NEGATIVE),
                    InAppStub.getTargetingTrueNode()
                )
            )
        )
        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)
        verify(exactly = 1) { mockInAppRepository.sendUserTargeted(any(), any()) }
        assertEquals(CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR, sessionStorageManager.state.customerSegmentationFetchStatus)
    }

    @Test
    fun `send inapptargeting for or node when product segment return 500`() = runTest {
        every { mockkInAppSegmentationRepository.getProductSegmentationFetched(any()) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR

        val testInApp = InAppStub.getInApp().copy(
            targeting = TreeTargeting.UnionNode(
                type = TreeTargetingDto.UnionNodeDto.OR_JSON_NAME,
                nodes = listOf(
                    spyk(InAppStub.getTargetingViewProductSegmentNode().copy(kind = Kind.NEGATIVE)) {
                        coEvery { fetchTargetingInfo(any()) } throws ProductSegmentationError(VolleyError())
                    },
                    InAppStub.getTargetingTrueNode()
                )
            )
        )
        inAppProcessingManager.sendTargetedInApp(testInApp, InAppEventType.AppStartup)
        verify(exactly = 1) { mockInAppRepository.sendUserTargeted(any(), any()) }
    }

    @Test
    fun `not send inapptargeting when geo return 500`() = runTest {
        setDIModule(inAppGeoRepositoryTestImpl, mockkInAppSegmentationRepository)
        setupTestGeoRepositoryForErrorScenario()

        val testInApp = InAppStub.getInApp().copy(
            targeting = InAppStub.getTargetingCountryNode().copy(kind = Kind.NEGATIVE)
        )
        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)
        verify(exactly = 0) { mockInAppRepository.sendUserTargeted(any(), any()) }
        assertEquals(GeoFetchStatus.GEO_FETCH_ERROR, sessionStorageManager.state.geoFetchStatus)
    }

    @Test
    fun `not send inapptargeting when customer segment return 500`() = runTest {
        setDIModule(mockkInAppGeoRepository, inAppSegmentationRepositoryTestImpl)
        setupTestSegmentationRepositoryForErrorScenario()
        val testInApp = InAppStub.getInApp().copy(
            targeting = InAppStub.getTargetingSegmentNode().copy(kind = Kind.NEGATIVE)
        )
        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)
        verify(exactly = 0) { mockInAppRepository.sendUserTargeted(any(), any()) }
        assertEquals(CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR, sessionStorageManager.state.customerSegmentationFetchStatus)
    }

    @Test
    fun `not send inapptargeting when product segment return 500`() = runTest {
        every { mockkInAppSegmentationRepository.getProductSegmentationFetched(any()) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR

        val testInApp = InAppStub.getInApp().copy(
            targeting = spyk(InAppStub.getTargetingViewProductSegmentNode().copy(kind = Kind.NEGATIVE)) {
                coEvery { fetchTargetingInfo(any()) } throws ProductSegmentationError(VolleyError())
            }
        )
        inAppProcessingManager.sendTargetedInApp(testInApp, InAppEventType.AppStartup)
        verify(exactly = 0) { mockInAppRepository.sendUserTargeted(any(), any()) }
    }

    @Test
    fun `send inapptargeting in union node when customer segment return 500 but geo success`() = runTest {
        setDIModule(mockkInAppGeoRepository, inAppSegmentationRepositoryTestImpl)
        setupTestSegmentationRepositoryForErrorScenario()
        val testInApp = InAppStub.getInApp().copy(
            targeting = InAppStub.getTargetingUnionNode().copy(
                nodes = listOf(
                    InAppStub.getTargetingSegmentNode(),
                    InAppStub.getTargetingCityNode().copy(kind = Kind.POSITIVE, ids = listOf("234"))
                )
            )
        )

        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)

        verify(exactly = 1) { mockInAppRepository.sendUserTargeted(any(), any()) }
    }

    @Test
    fun `send inapptargeting in union node when geo return 500 but customer segment success`() = runTest {
        setDIModule(inAppGeoRepositoryTestImpl, mockkInAppSegmentationRepository)
        setupTestGeoRepositoryForErrorScenario()
        val testInApp = InAppStub.getInApp().copy(
            targeting = InAppStub.getTargetingUnionNode().copy(
                nodes = listOf(
                    InAppStub.getTargetingCityNode()
                        .copy(kind = Kind.POSITIVE, ids = listOf()),
                    InAppStub.getTargetingSegmentNode().copy(
                        kind = Kind.POSITIVE,
                        segmentationExternalId = "segmentationEI",
                        segmentExternalId = "segmentEI"
                    )
                )
            )
        )

        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)

        verify(exactly = 1) { mockInAppRepository.sendUserTargeted(any(), any()) }
    }

    @Test
    fun `not send inapptargeting with union node with 2 geo when geo return 500`() = runTest {
        setDIModule(inAppGeoRepositoryTestImpl, mockkInAppSegmentationRepository)
        setupTestGeoRepositoryForErrorScenario()
        val testInApp = InAppStub.getInApp().copy(
            targeting = InAppStub.getTargetingUnionNode().copy(
                nodes = listOf(
                    InAppStub.getTargetingCityNode()
                        .copy(kind = Kind.POSITIVE, ids = listOf("234")),
                    InAppStub.getTargetingCountryNode()
                        .copy(kind = Kind.POSITIVE, ids = listOf("123"))
                )
            )
        )

        inAppProcessingManagerTestImpl.sendTargetedInApp(testInApp, InAppEventType.AppStartup)

        verify(exactly = 0) { mockInAppRepository.sendUserTargeted(any(), any()) }
    }

    @Test
    fun `choose inApp to show tracks product segmentation failure when ViewProductSegmentNode has error`() = runTest {
        val viewProductBody = """{
            "viewProduct": {
                "product": {
                    "ids": {
                        "website": "ProductRandomName"
                    }
                }
            }
        }""".trimIndent()
        val product = "website" to "ProductRandomName"
        val viewProductEvent = InAppEventType.OrdinalEvent(
            EventType.SyncOperation("viewProduct"),
            viewProductBody
        )
        val inAppWithProductSegId = "inAppWithProductSeg"
        val validId = "validId"
        val serverError = VolleyError(NetworkResponse(500, null, false, 0, emptyList()))
        val mockSegmentationRepo = mockk<InAppSegmentationRepository> {
            every { getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
            every { getCustomerSegmentations() } returns listOf(
                SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                    segmentation = "segmentationEI", segment = "segmentEI"
                )
            )
            coEvery { fetchCustomerSegmentations() } just runs
            every { getProductSegmentationFetched(product) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            coEvery { fetchProductSegmentation(product) } throws ProductSegmentationError(serverError)
            every { getProductSegmentations(product) } returns emptySet<ProductSegmentationResponseWrapper?>()
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every {
                getError(TargetingErrorKey.ProductSegmentation(product))
            } returns "Product segmentation fetch failed. statusCode=500"
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(mockkInAppGeoRepository, mockSegmentationRepo, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = mockkInAppGeoRepository,
            inAppSegmentationRepository = mockSegmentationRepo,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = inAppWithProductSegId,
                targeting = InAppStub.getTargetingUnionNode().copy(
                    nodes = listOf(
                        InAppStub.viewProductSegmentNode.copy(
                            kind = Kind.POSITIVE,
                            segmentationExternalId = "segmentationExternalId",
                            segmentExternalId = "segmentExternalId"
                        )
                    )
                ),
                form = InAppStub.getInApp().form.copy(
                    listOf(InAppStub.getModalWindow().copy(inAppId = inAppWithProductSegId))
                )
            ),
            InAppStub.getInApp().copy(
                id = validId,
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    listOf(InAppStub.getModalWindow().copy(inAppId = validId))
                )
            )
        )

        val result = processingManager.chooseInAppToShow(testInAppList, viewProductEvent)

        assertNotNull(result)
        assertEquals(validId, result?.id)
        verify(exactly = 1) {
            failureTracker.collectFailure(
                inAppId = inAppWithProductSegId,
                failureReason = FailureReason.PRODUCT_SEGMENT_REQUEST_FAILED,
                errorDetails = "Product segmentation fetch failed. statusCode=500"
            )
        }
        verify(exactly = 1) { failureTracker.clearFailures() }
        verify(exactly = 0) { failureTracker.sendCollectedFailures() }
    }

    @Test
    fun `choose inApp to show geo error saves last geo error details`() = runTest {
        val errorDetails = "Geo fetch failed. statusCode=500"
        val geoRepo = mockk<InAppGeoRepository> {
            coEvery { fetchGeo() } throws GeoError(VolleyError())
            every { getGeoFetchedStatus() } returns GeoFetchStatus.GEO_FETCH_ERROR
            every { setGeoStatus(any()) } just runs
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.Geo) } returns errorDetails
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(geoRepo, mockkInAppSegmentationRepository, targetingErrorRepository)
        every { geoRepo.getGeo() } returns GeoTargetingStub.getGeoTargeting().copy(
            cityId = "234", regionId = "regionId", countryId = "123"
        )
        val validId = "validId"
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = "123",
                targeting = InAppStub.getTargetingRegionNode().copy(
                    type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId")
                )
            ),
            InAppStub.getInApp().copy(
                id = validId,
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    listOf(InAppStub.getModalWindow().copy(inAppId = validId))
                )
            )
        )
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = geoRepo,
            inAppSegmentationRepository = mockkInAppSegmentationRepository,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )

        val result = processingManager.chooseInAppToShow(testInAppList, event)

        assertNotNull(result)
        assertEquals(validId, result?.id)
        verify(exactly = 1) {
            failureTracker.collectFailure(
                inAppId = "123",
                failureReason = FailureReason.GEO_TARGETING_FAILED,
                errorDetails = errorDetails
            )
        }
        verify(exactly = 1) { failureTracker.clearFailures() }
        verify(exactly = 0) { failureTracker.sendCollectedFailures() }
    }

    @Test
    fun `trackTargetingErrorIfAny collects customer segmentation failure when error was saved`() = runTest {
        val errorDetails = "Customer segmentation fetch failed. statusCode=500"
        val segmentationRepo = mockk<InAppSegmentationRepository> {
            coEvery { fetchCustomerSegmentations() } throws CustomerSegmentationError(VolleyError())
            every { getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            every { setCustomerSegmentationStatus(any()) } just runs
            every { getCustomerSegmentations() } returns listOf(
                SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                    segmentation = "segmentationEI", segment = "segmentEI"
                )
            )
            every { getProductSegmentationFetched(any()) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.CustomerSegmentation) } returns errorDetails
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(mockkInAppGeoRepository, segmentationRepo, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = mockkInAppGeoRepository,
            inAppSegmentationRepository = segmentationRepo,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = "123",
                targeting = InAppStub.getTargetingSegmentNode().copy(
                    type = "",
                    kind = Kind.POSITIVE,
                    segmentationExternalId = "segmentationEI",
                    segmentExternalId = "segmentEI"
                ),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "123"))
                )
            ),
            InAppStub.getInApp().copy(
                id = "validId",
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "validId"))
                )
            )
        )

        val result = processingManager.chooseInAppToShow(testInAppList, event)

        assertNotNull(result)
        assertEquals("validId", result?.id)
        verify(exactly = 1) {
            failureTracker.collectFailure(
                inAppId = "123",
                failureReason = FailureReason.CUSTOMER_SEGMENT_REQUEST_FAILED,
                errorDetails = errorDetails
            )
        }
    }

    @Test
    fun `collected failure carries inApp tags when tags feature enabled`() = runTest {
        val errorDetails = "Customer segmentation fetch failed. statusCode=500"
        val tags = mapOf("templateType" to "Popup")
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns true
        val segmentationRepo = mockk<InAppSegmentationRepository> {
            coEvery { fetchCustomerSegmentations() } throws CustomerSegmentationError(VolleyError())
            every { getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            every { setCustomerSegmentationStatus(any()) } just runs
            every { getCustomerSegmentations() } returns listOf(
                SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                    segmentation = "segmentationEI", segment = "segmentEI"
                )
            )
            every { getProductSegmentationFetched(any()) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.CustomerSegmentation) } returns errorDetails
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(mockkInAppGeoRepository, segmentationRepo, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = mockkInAppGeoRepository,
            inAppSegmentationRepository = segmentationRepo,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = "123",
                tags = tags,
                targeting = InAppStub.getTargetingSegmentNode().copy(
                    type = "",
                    kind = Kind.POSITIVE,
                    segmentationExternalId = "segmentationEI",
                    segmentExternalId = "segmentEI"
                ),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "123"))
                )
            ),
            InAppStub.getInApp().copy(
                id = "validId",
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "validId"))
                )
            )
        )

        processingManager.chooseInAppToShow(testInAppList, event)

        verify(exactly = 1) {
            failureTracker.collectFailure(
                inAppId = "123",
                failureReason = FailureReason.CUSTOMER_SEGMENT_REQUEST_FAILED,
                errorDetails = errorDetails,
                tags = tags
            )
        }
    }

    @Test
    fun `collected failure carries null tags when tags feature disabled`() = runTest {
        val errorDetails = "Customer segmentation fetch failed. statusCode=500"
        val tags = mapOf("templateType" to "Popup")
        every { featureToggleManager.isEnabled(SEND_INAPP_TAGS_FEATURE) } returns false
        val segmentationRepo = mockk<InAppSegmentationRepository> {
            coEvery { fetchCustomerSegmentations() } throws CustomerSegmentationError(VolleyError())
            every { getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            every { setCustomerSegmentationStatus(any()) } just runs
            every { getCustomerSegmentations() } returns listOf(
                SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                    segmentation = "segmentationEI", segment = "segmentEI"
                )
            )
            every { getProductSegmentationFetched(any()) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.CustomerSegmentation) } returns errorDetails
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(mockkInAppGeoRepository, segmentationRepo, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = mockkInAppGeoRepository,
            inAppSegmentationRepository = segmentationRepo,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = "123",
                tags = tags,
                targeting = InAppStub.getTargetingSegmentNode().copy(
                    type = "",
                    kind = Kind.POSITIVE,
                    segmentationExternalId = "segmentationEI",
                    segmentExternalId = "segmentEI"
                ),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "123"))
                )
            ),
            InAppStub.getInApp().copy(
                id = "validId",
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "validId"))
                )
            )
        )

        processingManager.chooseInAppToShow(testInAppList, event)

        verify(exactly = 1) {
            failureTracker.collectFailure(
                inAppId = "123",
                failureReason = FailureReason.CUSTOMER_SEGMENT_REQUEST_FAILED,
                errorDetails = errorDetails,
                tags = null
            )
        }
    }

    @Test
    fun `trackTargetingErrorIfAny does not collect customer segmentation failure when error was not saved`() = runTest {
        val segmentationRepo = mockk<InAppSegmentationRepository> {
            coEvery { fetchCustomerSegmentations() } throws CustomerSegmentationError(VolleyError())
            every { getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            every { setCustomerSegmentationStatus(any()) } just runs
            every { getCustomerSegmentations() } returns listOf(
                SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                    segmentation = "segmentationEI", segment = "segmentEI"
                )
            )
            every { getProductSegmentationFetched(any()) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.CustomerSegmentation) } returns null
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(mockkInAppGeoRepository, segmentationRepo, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = mockkInAppGeoRepository,
            inAppSegmentationRepository = segmentationRepo,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = "123",
                targeting = InAppStub.getTargetingSegmentNode().copy(
                    type = "",
                    kind = Kind.POSITIVE,
                    segmentationExternalId = "segmentationEI",
                    segmentExternalId = "segmentEI"
                ),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "123"))
                )
            ),
            InAppStub.getInApp().copy(
                id = "validId",
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = "validId"))
                )
            )
        )

        val result = processingManager.chooseInAppToShow(testInAppList, event)

        assertNotNull(result)
        assertEquals("validId", result?.id)
        verify(exactly = 0) {
            failureTracker.collectFailure(
                inAppId = "123",
                failureReason = FailureReason.CUSTOMER_SEGMENT_REQUEST_FAILED,
                errorDetails = any()
            )
        }
    }

    @Test
    fun `trackTargetingErrorIfAny does not collect geo failure when error was not saved`() = runTest {
        val geoRepo = mockk<InAppGeoRepository> {
            coEvery { fetchGeo() } throws GeoError(VolleyError())
            every { getGeoFetchedStatus() } returns GeoFetchStatus.GEO_FETCH_ERROR
            every { setGeoStatus(any()) } just runs
            every { getGeo() } returns GeoTargetingStub.getGeoTargeting().copy(
                cityId = "234", regionId = "regionId", countryId = "123"
            )
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.Geo) } returns null
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(geoRepo, mockkInAppSegmentationRepository, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = geoRepo,
            inAppSegmentationRepository = mockkInAppSegmentationRepository,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = "123",
                targeting = InAppStub.getTargetingRegionNode().copy(
                    type = "", kind = Kind.POSITIVE, ids = listOf("otherRegionId")
                ),
                form = InAppStub.getInApp().form.copy(
                    listOf(InAppStub.getModalWindow().copy(inAppId = "123"))
                )
            ),
            InAppStub.getInApp().copy(
                id = "validId",
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    listOf(InAppStub.getModalWindow().copy(inAppId = "validId"))
                )
            )
        )

        val result = processingManager.chooseInAppToShow(testInAppList, event)

        assertNotNull(result)
        assertEquals("validId", result?.id)
        verify(exactly = 0) {
            failureTracker.collectFailure(
                inAppId = "123",
                failureReason = FailureReason.GEO_TARGETING_FAILED,
                errorDetails = any()
            )
        }
    }

    @Test
    fun `trackTargetingErrorIfAny does not collect product segmentation failure when error was not saved`() = runTest {
        val viewProductBody = """{
            "viewProduct": {
                "product": {
                    "ids": {
                        "website": "ProductRandomName"
                    }
                }
            }
        }""".trimIndent()
        val product = "website" to "ProductRandomName"
        val viewProductEvent = InAppEventType.OrdinalEvent(
            EventType.SyncOperation("viewProduct"),
            viewProductBody
        )
        val inAppWithProductSegId = "inAppWithProductSeg"
        val validId = "validId"
        val mockSegmentationRepo = mockk<InAppSegmentationRepository> {
            every { getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
            every { getCustomerSegmentations() } returns listOf(
                SegmentationCheckInAppStub.getCustomerSegmentation().copy(
                    segmentation = "segmentationEI", segment = "segmentEI"
                )
            )
            coEvery { fetchCustomerSegmentations() } just runs
            every { getProductSegmentationFetched(product) } returns ProductSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            coEvery { fetchProductSegmentation(product) } throws ProductSegmentationError(VolleyError())
            every { getProductSegmentations(product) } returns emptySet<ProductSegmentationResponseWrapper?>()
        }
        val targetingErrorRepository = mockk<InAppTargetingErrorRepository> {
            every { getError(TargetingErrorKey.ProductSegmentation(product)) } returns null
            every { saveError(any(), any()) } just runs
            every { clearErrors() } just runs
        }
        setDIModule(mockkInAppGeoRepository, mockSegmentationRepo, targetingErrorRepository)
        val failureTracker = mockk<InAppFailureTracker>(relaxed = true)
        val processingManager = InAppProcessingManagerImpl(
            inAppGeoRepository = mockkInAppGeoRepository,
            inAppSegmentationRepository = mockSegmentationRepo,
            inAppTargetingErrorRepository = targetingErrorRepository,
            inAppContentFetcher = mockkInAppContentFetcher,
            inAppRepository = mockInAppRepository,
            inAppFailureTracker = failureTracker,
            featureToggleManager = featureToggleManager,
            dynamicParamsLoader = mockk(relaxed = true),
        )
        val testInAppList = listOf(
            InAppStub.getInApp().copy(
                id = inAppWithProductSegId,
                targeting = InAppStub.getTargetingUnionNode().copy(
                    nodes = listOf(
                        InAppStub.viewProductSegmentNode.copy(
                            kind = Kind.POSITIVE,
                            segmentationExternalId = "segmentationExternalId",
                            segmentExternalId = "segmentExternalId"
                        )
                    )
                ),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = inAppWithProductSegId))
                )
            ),
            InAppStub.getInApp().copy(
                id = validId,
                targeting = InAppStub.getTargetingTrueNode(),
                form = InAppStub.getInApp().form.copy(
                    variants = listOf(InAppStub.getModalWindow().copy(inAppId = validId))
                )
            )
        )

        val result = processingManager.chooseInAppToShow(testInAppList, viewProductEvent)

        assertNotNull(result)
        assertEquals(validId, result?.id)
        verify(exactly = 0) {
            failureTracker.collectFailure(
                inAppId = inAppWithProductSegId,
                failureReason = FailureReason.PRODUCT_SEGMENT_REQUEST_FAILED,
                errorDetails = any()
            )
        }
    }

    @Test
    fun `prefetch fetches segmentations and geo when the config targets them`() = runTest {
        every { mockkInAppSegmentationRepository.getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_NOT_FETCHED
        every { mockkInAppGeoRepository.getGeoFetchedStatus() } returns GeoFetchStatus.GEO_NOT_FETCHED

        inAppProcessingManager.prefetchTargetingDependencies(
            listOf(
                inAppTargeting("story-segment", InAppStub.getTargetingSegmentNode()),
                inAppTargeting("story-city", InAppStub.getTargetingCityNode()),
            )
        )

        coVerify(exactly = 1) { mockkInAppSegmentationRepository.fetchCustomerSegmentations() }
        coVerify(exactly = 1) { mockkInAppGeoRepository.fetchGeo() }
    }

    @Test
    fun `prefetch fetches nothing when no in-app targets segmentations or geo`() = runTest {
        every { mockkInAppSegmentationRepository.getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_NOT_FETCHED
        every { mockkInAppGeoRepository.getGeoFetchedStatus() } returns GeoFetchStatus.GEO_NOT_FETCHED

        inAppProcessingManager.prefetchTargetingDependencies(listOf(inAppTargeting("story", InAppStub.getTargetingTrueNode())))

        coVerify(exactly = 0) { mockkInAppSegmentationRepository.fetchCustomerSegmentations() }
        coVerify(exactly = 0) { mockkInAppGeoRepository.fetchGeo() }
    }

    @Test
    fun `prefetch fetches nothing the session already fetched`() = runTest {
        every { mockkInAppGeoRepository.getGeoFetchedStatus() } returns GeoFetchStatus.GEO_FETCH_ERROR

        inAppProcessingManager.prefetchTargetingDependencies(
            listOf(
                inAppTargeting("story-segment", InAppStub.getTargetingSegmentNode()),
                inAppTargeting("story-city", InAppStub.getTargetingCityNode()),
            )
        )

        coVerify(exactly = 0) { mockkInAppSegmentationRepository.fetchCustomerSegmentations() }
        coVerify(exactly = 0) { mockkInAppGeoRepository.fetchGeo() }
    }

    private val serverError = VolleyError(NetworkResponse(500, null, false, 0, emptyList()))

    private fun failSegmentationsLikeTheRepository(error: Throwable) {
        sessionStorageManager.state.customerSegmentationFetchStatus = CustomerSegmentationFetchStatus.SEGMENTATION_NOT_FETCHED
        every { inAppSegmentationRepositoryTestImpl.getCustomerSegmentationFetched() } answers { callOriginal() }
        coEvery { inAppSegmentationRepositoryTestImpl.fetchCustomerSegmentations() } answers {
            sessionStorageManager.state.customerSegmentationFetchStatus = CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_ERROR
            throw error
        }
        setDIModule(mockkInAppGeoRepository, inAppSegmentationRepositoryTestImpl)
    }

    @Test
    fun `prefetch keeps a failed segmentation fetch's show failure details`() = runTest {
        failSegmentationsLikeTheRepository(CustomerSegmentationError(serverError))

        inAppProcessingManagerTestImpl.prefetchTargetingDependencies(listOf(inAppTargeting("story-segment", InAppStub.getTargetingSegmentNode())))

        assertNotNull(inAppTargetingErrorRepository.getError(TargetingErrorKey.CustomerSegmentation))
    }

    @Test
    fun `prefetch fetches geo even when the segmentations fail`() = runTest {
        every { mockkInAppSegmentationRepository.getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_NOT_FETCHED
        coEvery { mockkInAppSegmentationRepository.fetchCustomerSegmentations() } throws CustomerSegmentationError(VolleyError("timeout"))
        every { mockkInAppGeoRepository.getGeoFetchedStatus() } returns GeoFetchStatus.GEO_NOT_FETCHED

        inAppProcessingManager.prefetchTargetingDependencies(
            listOf(
                inAppTargeting("story-segment", InAppStub.getTargetingSegmentNode()),
                inAppTargeting("story-city", InAppStub.getTargetingCityNode()),
            )
        )

        coVerify(exactly = 1) { mockkInAppGeoRepository.fetchGeo() }
    }

    @Test
    fun `prefetch runs the segmentation and geo fetches at the same time`() = runTest {
        val segmentationsAnswered = CompletableDeferred<Unit>()
        every { mockkInAppSegmentationRepository.getCustomerSegmentationFetched() } returns CustomerSegmentationFetchStatus.SEGMENTATION_NOT_FETCHED
        coEvery { mockkInAppSegmentationRepository.fetchCustomerSegmentations() } coAnswers { segmentationsAnswered.await() }
        every { mockkInAppGeoRepository.getGeoFetchedStatus() } returns GeoFetchStatus.GEO_NOT_FETCHED

        val prefetch = launch {
            inAppProcessingManager.prefetchTargetingDependencies(
                listOf(
                    inAppTargeting("story-segment", InAppStub.getTargetingSegmentNode()),
                    inAppTargeting("story-city", InAppStub.getTargetingCityNode()),
                )
            )
        }
        runCurrent()

        coVerify(exactly = 1) { mockkInAppGeoRepository.fetchGeo() }
        assertTrue(prefetch.isActive)
        segmentationsAnswered.complete(Unit)
        prefetch.join()
    }

    @Test
    fun `requested targeting fetches the dependencies before checking`() = runTest {
        val targeting = mockk<TreeTargeting>()
        coEvery { targeting.fetchTargetingInfo(any()) } just runs
        every { targeting.checkTargeting(any()) } returns true

        assertTrue(inAppProcessingManager.matchesRequestedTargeting(inAppTargeting("story", targeting)))
        coVerifyOrder {
            targeting.fetchTargetingInfo(any())
            targeting.checkTargeting(any())
        }
    }

    @Test
    fun `requested targeting never matches an operation node - the page asks outside any operation`() = runTest {
        assertFalse(inAppProcessingManager.matchesRequestedTargeting(inAppTargeting("story", InAppStub.getTargetingOperationNode())))
    }

    @Test
    fun `requested targeting cuts an unverifiable id without reporting a failure`() = runTest {
        val targeting = mockk<TreeTargeting>()
        coEvery { targeting.fetchTargetingInfo(any()) } throws RuntimeException("offline")

        assertFalse(inAppProcessingManager.matchesRequestedTargeting(inAppTargeting("story", targeting)))
        verify(exactly = 0) { targeting.checkTargeting(any()) }
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `requested targeting re-checks from the session cache and collects no failure`() = runTest {
        failSegmentationsLikeTheRepository(CustomerSegmentationError(serverError))
        val segmentOrTrue = TreeTargeting.UnionNode(
            type = "",
            nodes = listOf(InAppStub.getTargetingSegmentNode(), InAppStub.getTargetingTrueNode())
        )

        assertTrue(inAppProcessingManagerTestImpl.matchesRequestedTargeting(inAppTargeting("story", segmentOrTrue)))
        coVerify(exactly = 1) { inAppSegmentationRepositoryTestImpl.fetchCustomerSegmentations() }
        verify(exactly = 0) { inAppFailureTracker.collectFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `place targeting cut by a failed segmentation fetch collects its show failure`() = runTest {
        failSegmentationsLikeTheRepository(CustomerSegmentationError(serverError))

        assertFalse(inAppProcessingManagerTestImpl.matchesTargeting(inAppTargeting("ribbon", InAppStub.getTargetingSegmentNode()), event))
        verify(exactly = 1) {
            inAppFailureTracker.collectFailure(
                inAppId = "ribbon",
                failureReason = FailureReason.CUSTOMER_SEGMENT_REQUEST_FAILED,
                errorDetails = any(),
                tags = any()
            )
        }
    }

    @Test
    fun `place targeting reports an unknown error and cuts the candidate`() = runTest {
        val targeting = mockk<TreeTargeting>(relaxed = true)
        coEvery { targeting.fetchTargetingInfo(any()) } throws RuntimeException("broken")

        assertFalse(inAppProcessingManager.matchesTargeting(inAppTargeting("ribbon", targeting), event))
        verify(exactly = 1) {
            inAppFailureTracker.sendFailure(inAppId = "ribbon", failureReason = FailureReason.UNKNOWN_ERROR, errorDetails = any(), tags = any())
        }
    }

    @Test
    fun `place targeting passes cancellation through without reporting a failure`() = runTest {
        val targeting = mockk<TreeTargeting>()
        coEvery { targeting.fetchTargetingInfo(any()) } throws CancellationException("place left the screen")

        assertTrue(
            runCatching { inAppProcessingManager.matchesTargeting(inAppTargeting("ribbon", targeting), event) }
                .exceptionOrNull() is CancellationException
        )
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `requested targeting passes cancellation through without reporting a failure`() = runTest {
        val targeting = mockk<TreeTargeting>()
        coEvery { targeting.fetchTargetingInfo(any()) } throws CancellationException("page closed")

        assertTrue(
            runCatching { inAppProcessingManager.matchesRequestedTargeting(inAppTargeting("story", targeting)) }
                .exceptionOrNull() is CancellationException
        )
        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `choose inApp to show sends no UNKNOWN_ERROR failure on cancellation`() = runTest {
        val targeting = mockk<TreeTargeting>(relaxed = true)
        coEvery { targeting.fetchTargetingInfo(any()) } throws CancellationException("session expired")

        runCatching { inAppProcessingManager.chooseInAppToShow(listOf(inAppTargeting("overlay", targeting)), event) }

        verify(exactly = 0) { inAppFailureTracker.sendFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `place targeting matches from the session cache and collects nothing`() = runTest {
        sessionStorageManager.state.customerSegmentationFetchStatus = CustomerSegmentationFetchStatus.SEGMENTATION_FETCH_SUCCESS
        sessionStorageManager.state.inAppCustomerSegmentations = SegmentationCheckWrapper(
            "Success",
            listOf(SegmentationCheckInAppStub.getCustomerSegmentation().copy(segmentation = "segmentationEI", segment = "segmentEI"))
        )
        setDIModule(mockkInAppGeoRepository, inAppSegmentationRepositoryTestImpl)
        val inSegment = InAppStub.getTargetingSegmentNode().copy(
            kind = Kind.POSITIVE,
            segmentationExternalId = "segmentationEI",
            segmentExternalId = "segmentEI"
        )

        assertTrue(inAppProcessingManagerTestImpl.matchesTargeting(inAppTargeting("ribbon", inSegment), event))
        coVerify(exactly = 0) { gatewayManager.checkCustomerSegmentations(any(), any()) }
        verify(exactly = 0) { inAppFailureTracker.collectFailure(any(), any(), any(), any()) }
    }

    @Test
    fun `send targeted inApp passes cancellation through and sends no targeting`() = runTest {
        val targeting = mockk<TreeTargeting>(relaxed = true)
        coEvery { targeting.fetchTargetingInfo(any()) } throws CancellationException("session expired")
        every { targeting.checkTargeting(any()) } returns true

        val error = runCatching { inAppProcessingManager.sendTargetedInApp(inAppTargeting("overlay", targeting), event) }.exceptionOrNull()

        assertTrue(error is CancellationException)
        verify(exactly = 0) { mockInAppRepository.sendUserTargeted(any(), any()) }
    }

    @Test
    fun `a page question on a fresh session fetches the segmentations once and keeps the circle`() = runTest {
        sessionStorageManager.state.currentSessionInApps = listOf(InAppStub.getInApp().copy(id = "story"))
        every { inAppSegmentationRepositoryTestImpl.getCustomerSegmentationFetched() } answers { callOriginal() }
        coEvery { inAppSegmentationRepositoryTestImpl.fetchCustomerSegmentations() } answers { callOriginal() }
        every { inAppSegmentationRepositoryTestImpl.getCustomerSegmentations() } answers { callOriginal() }
        mockkObject(DbManager)
        try {
            coEvery { DbManager.listenConfigurations() } returns flowOf(mockk(relaxed = true))
            coEvery { gatewayManager.checkCustomerSegmentations(any(), any()) } returns
                SegmentationCheckInAppStub.getSegmentationCheckResponse().copy("Success", listOf())
            every { inAppMapper.mapToSegmentationCheck(any()) } returns SegmentationCheckWrapper(
                "Success",
                listOf(SegmentationCheckInAppStub.getCustomerSegmentation().copy(segmentation = "segmentationEI", segment = "segmentEI"))
            )
            setDIModule(mockkInAppGeoRepository, inAppSegmentationRepositoryTestImpl)
            val inSegment = InAppStub.getTargetingSegmentNode().copy(
                kind = Kind.POSITIVE,
                segmentationExternalId = "segmentationEI",
                segmentExternalId = "segmentEI"
            )

            assertTrue(inAppProcessingManagerTestImpl.matchesRequestedTargeting(inAppTargeting("story", inSegment)))
            assertTrue(inAppProcessingManagerTestImpl.matchesRequestedTargeting(inAppTargeting("story", inSegment)))
            coVerify(exactly = 1) { gatewayManager.checkCustomerSegmentations(any(), any()) }
        } finally {
            unmockkObject(DbManager)
        }
    }

    private fun inAppTargeting(id: String, targeting: TreeTargeting): InApp = InAppStub.getInApp().copy(id = id, targeting = targeting)
}
