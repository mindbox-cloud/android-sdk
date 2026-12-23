package cloud.mindbox.mobile_sdk.managers

import cloud.mindbox.mobile_sdk.models.operation.request.SegmentationCheckRequest
import com.android.volley.NetworkResponse
import com.android.volley.Request
import com.android.volley.VolleyError
import com.android.volley.toolbox.StringRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.launch
import io.mockk.verify
import io.mockk.slot
import cloud.mindbox.mobile_sdk.models.MindboxError
import cloud.mindbox.mobile_sdk.models.MindboxRequest
import cloud.mindbox.mobile_sdk.BuildConfig
import cloud.mindbox.mobile_sdk.models.Configuration
import cloud.mindbox.mobile_sdk.models.getUserAgent
import cloud.mindbox.mobile_sdk.models.Event
import cloud.mindbox.mobile_sdk.models.IntegrationFrameworkHeader
import cloud.mindbox.mobile_sdk.models.EventType
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.network.DynamicParamsFileRequest
import cloud.mindbox.mobile_sdk.network.DynamicParamsOperationRequest
import cloud.mindbox.mobile_sdk.network.MindboxServiceGenerator
import cloud.mindbox.mobile_sdk.repository.MindboxPreferences
import cloud.mindbox.mobile_sdk.utils.SystemTimeProvider
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class GatewayManagerTest {

    private lateinit var gatewayManager: GatewayManager
    private lateinit var mockMindboxServiceGenerator: MindboxServiceGenerator
    private lateinit var mockConfiguration: Configuration
    private val trackingIdsResolver = mockk<TrackingIdsResolver>(relaxUnitFun = true)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        mockMindboxServiceGenerator = mockk(relaxed = true)
        gatewayManager = GatewayManager(mockMindboxServiceGenerator, { SystemTimeProvider() }) { trackingIdsResolver }
        mockConfiguration = Configuration(
            configurationId = 1L,
            previousInstallationId = "prev-install-id",
            previousDeviceUUID = "prev-device-uuid",
            endpointId = "test-endpoint-id",
            domain = "api.mindbox.ru",
            packageName = "com.test.app",
            versionName = "1.0.0",
            versionCode = "1",
            subscribeCustomerIfCreated = true,
            shouldCreateCustomer = true
        )

        mockkObject(MindboxPreferences)
        every { MindboxPreferences.deviceUuid } returns "test-device-uuid-123"
        every { MindboxPreferences.operationsDomainFromConfig } returns null
        every { MindboxPreferences.integrationFramework } returns null
    }

    @After
    fun onTestEnd() {
        unmockkObject(MindboxPreferences)
        Dispatchers.resetMain()
    }

    @Test
    fun `a dynamic params operation is one sync request to the operations host with the body as given`() = runTest {
        val request = slot<DynamicParamsOperationRequest>()
        val answer = async(UnconfinedTestDispatcher(testScheduler)) {
            gatewayManager.sendDynamicParamsOperation(
                configuration = mockConfiguration,
                operation = "Template.Personalize",
                body = """{"revisionId":"revision-id"}""",
                timeout = Milliseconds(7_000L),
            )
        }

        verify(exactly = 1) { mockMindboxServiceGenerator.addToRequestQueue(capture(request)) }
        val url = request.captured.url
        assertTrue(url, url.startsWith("https://api.mindbox.ru/v3/operations/sync?"))
        assertTrue(url, url.contains("operation=Template.Personalize"))
        assertTrue(url, url.contains("endpointId=test-endpoint-id"))
        assertTrue(url, url.contains("deviceUUID=test-device-uuid-123"))
        assertEquals("""{"revisionId":"revision-id"}""", String(request.captured.body, Charsets.UTF_8))
        assertEquals(7_000, request.captured.timeoutMs)

        answer.cancel()

        assertTrue(request.captured.isCanceled)
    }

    @Test
    fun `a dynamic params file is one request to its url with the given limit and cache mode`() = runTest {
        val request = slot<DynamicParamsFileRequest>()
        val file = async(UnconfinedTestDispatcher(testScheduler)) {
            gatewayManager.fetchDynamicParamsFile(
                url = "https://inapp.local/revisions/revision-id.json",
                timeout = Milliseconds(3_000L),
                shouldCache = true,
            )
        }

        verify(exactly = 1) { mockMindboxServiceGenerator.addToRequestQueue(capture(request)) }
        assertEquals(Request.Method.GET, request.captured.method)
        assertEquals("https://inapp.local/revisions/revision-id.json", request.captured.url)
        assertEquals(3_000, request.captured.timeoutMs)
        assertTrue(request.captured.shouldCache())
        assertTrue(request.captured.headers.isEmpty())

        file.cancel()

        assertTrue(request.captured.isCanceled)
    }

    // region tracking host

    @Test
    fun `resolveTrackingHost derives the twin from the domain`() {
        assertEquals("api-tracking.mindbox.ru", gatewayManager.resolveTrackingHost(mockConfiguration))
    }

    @Test
    fun `resolveTrackingHost is null for a domain without a twin`() {
        assertNull(gatewayManager.resolveTrackingHost(mockConfiguration.copy(domain = "gost-api.mindbox.ru")))
    }

    @Test
    fun `resolveTrackingHost is null behind an anonymizer from init`() {
        assertNull(gatewayManager.resolveTrackingHost(mockConfiguration.copy(operationsDomain = "anonymizer.client.ru")))
    }

    @Test
    fun `resolveTrackingHost is null behind an anonymizer from the mobile config`() {
        every { MindboxPreferences.operationsDomainFromConfig } returns "anonymizer.client.ru"

        assertNull(gatewayManager.resolveTrackingHost(mockConfiguration))
    }

    private val idsBody = """{"instanceId":"i","ids":[{"type":"google","value":"g"}]}"""

    private fun sentRequest(config: Configuration, event: Event, isSentListener: (Boolean) -> Unit = {}): MindboxRequest? {
        clearMocks(mockMindboxServiceGenerator, answers = false)
        gatewayManager.sendAsyncEvent(
            configuration = config,
            deviceUuid = "test-device-uuid-123",
            event = event,
            shouldCountOffset = false,
            onResult = { result -> isSentListener(result.isRemovedFromQueue) },
        )
        val request = slot<MindboxRequest>()
        verify(atLeast = 0, atMost = 1) { mockMindboxServiceGenerator.addToRequestQueue(capture(request)) }
        return if (request.isCaptured) request.captured else null
    }

    @Test
    fun `tracking ids event goes to the tracking host over https`() {
        val config = mockConfiguration.copy(domain = "http://api.mindbox.ru")

        val request = sentRequest(config, Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody))!!

        assertTrue(request.fullUrl, request.fullUrl.startsWith("https://api-tracking.mindbox.ru/v3/operations/async?"))
        assertTrue(request.fullUrl.contains("operation=MobilePush.ApplicationInfoUpdated"))
        assertTrue(request.fullUrl.contains("endpointId=test-endpoint-id"))
    }

    @Test
    fun `tracking keepalive goes to the tracking host as an ApplicationKeepalive`() {
        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AppTrackingKeepalive, body = idsBody))!!

        assertTrue(request.fullUrl, request.fullUrl.startsWith("https://api-tracking.mindbox.ru/v3/operations/async?"))
        assertTrue(request.fullUrl.contains("operation=MobilePush.ApplicationKeepalive"))
    }

    @Test
    fun `behind an anonymizer a tracking ids event goes through it without ids`() {
        val config = mockConfiguration.copy(operationsDomain = "anonymizer.client.ru")

        val request = sentRequest(config, Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody))!!

        assertTrue(request.fullUrl, request.fullUrl.startsWith("https://anonymizer.client.ru/v3/operations/async?"))
        assertTrue(request.fullUrl.contains("operation=MobilePush.ApplicationInfoUpdated"))
    }

    @Test
    fun `a tracking ids event refused by the tracking host is dropped and its sent mark invalidated`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)
        val first = sentRequest(mockConfiguration, event, isSent::add)!!
        assertTrue(first.fullUrl, first.fullUrl.startsWith("https://api-tracking.mindbox.ru/"))

        first.errorsListener!!.onErrorResponse(VolleyError())

        assertEquals(true, isSent.poll(5, TimeUnit.SECONDS))
        verify(exactly = 1) { trackingIdsResolver.invalidateSent() }
    }

    @Test
    fun `a tracking ids event refused by the tracking host never goes to the main host`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)
        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(VolleyError())
        assertEquals(true, isSent.poll(5, TimeUnit.SECONDS))

        val again = sentRequest(mockConfiguration, event)!!

        assertTrue(again.fullUrl, again.fullUrl.startsWith("https://api-tracking.mindbox.ru/"))
    }

    @Test
    fun `a refused tracking ids event whose sent mark could not be invalidated stays queued for the tracking host`() {
        every { trackingIdsResolver.invalidateSent() } throws IllegalStateException("preferences are unavailable")
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)

        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(VolleyError())

        assertEquals(false, isSent.poll(5, TimeUnit.SECONDS))
        val retry = sentRequest(mockConfiguration, event)!!
        assertTrue(retry.fullUrl, retry.fullUrl.startsWith("https://api-tracking.mindbox.ru/"))
    }

    @Test
    fun `after a failure on the tracking host the keepalive retry goes to the main host with the same transaction`() {
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)

        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())
        val retry = sentRequest(mockConfiguration, event)!!

        assertTrue(retry.fullUrl, retry.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
        assertTrue(retry.fullUrl.contains("transactionId=${event.transactionId}"))
        verify(exactly = 1) { trackingIdsResolver.invalidateSent() }
    }

    @Test
    fun `after a failure on the tracking host the keepalive retry stays an ApplicationKeepalive`() {
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)

        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())
        val retry = sentRequest(mockConfiguration, event)!!

        assertTrue(retry.fullUrl, retry.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
        assertTrue(retry.fullUrl.contains("operation=MobilePush.ApplicationKeepalive"))
    }

    @Test
    fun `the tracking ids stay marked as sent until the keepalive retry actually drops them`() {
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)

        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())

        verify(exactly = 0) { trackingIdsResolver.invalidateSent() }
    }

    @Test
    fun `a tracking ids event stripped for lack of a tracking host invalidates the sent mark`() {
        sentRequest(mockConfiguration.copy(domain = "gost-api.mindbox.ru"), Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody))

        verify(exactly = 1) { trackingIdsResolver.invalidateSent() }
    }

    @Test
    fun `a tracking event without a tracking host becomes the ordinary event without ids`() {
        val event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)

        val outgoing = with(gatewayManager) { event.forCurrentHosts(mockConfiguration.copy(domain = "gost-api.mindbox.ru")) }

        assertEquals(EventType.AppInfoUpdated, outgoing.eventType)
        assertEquals("""{"instanceId":"i"}""", outgoing.body)
        assertEquals(event.transactionId, outgoing.transactionId)
    }

    @Test
    fun `the main host retry of a refused tracking keepalive carries no ids`() {
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)
        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())

        val outgoing = with(gatewayManager) { event.forCurrentHosts(mockConfiguration) }

        assertEquals(EventType.AppKeepalive, outgoing.eventType)
        assertEquals("""{"instanceId":"i"}""", outgoing.body)
    }

    @Test
    fun `a tracking event bound for the tracking host keeps its ids`() {
        val event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)

        val outgoing = with(gatewayManager) { event.forCurrentHosts(mockConfiguration) }

        assertEquals(event, outgoing)
    }

    @Test
    fun `an event whose host could not be chosen stays queued and is not sent`() {
        every { trackingIdsResolver.invalidateSent() } throws IllegalStateException("preferences are unavailable")
        val isSent = mutableListOf<Boolean>()

        val request = sentRequest(
            mockConfiguration.copy(domain = "gost-api.mindbox.ru"),
            Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody),
            isSent::add,
        )

        assertNull(request)
        assertEquals(listOf(false), isSent)
    }

    @Test
    fun `a tracking event is never sent to the main host as it is`() {
        val errors = mutableListOf<MindboxError>()
        clearMocks(mockMindboxServiceGenerator, answers = false)

        gatewayManager.sendEvent(
            configuration = mockConfiguration.copy(operationsDomain = "anonymizer.client.ru"),
            deviceUuid = "test-device-uuid-123",
            event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody),
            shouldCountOffset = false,
            onSuccess = {},
            onError = errors::add,
        )

        verify(exactly = 0) { mockMindboxServiceGenerator.addToRequestQueue(any<MindboxRequest>()) }
        assertEquals(1, errors.size)
        assertNull(errors.single().statusCode)
    }

    @Test
    fun `an anonymizer that appears after the host was chosen keeps the event queued`() {
        every { MindboxPreferences.operationsDomainFromConfig } returnsMany listOf(null, "anonymizer.client.ru")
        val isSent = mutableListOf<Boolean>()

        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody), isSent::add)

        assertNull(request)
        assertEquals(listOf(false), isSent)
    }

    @Test
    fun `a tracking event dropped by the main host retry is no longer remembered as refused`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)
        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())
        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(validationError(400))
        assertEquals(true, isSent.poll(5, TimeUnit.SECONDS))

        val again = sentRequest(mockConfiguration, event)!!

        assertTrue(again.fullUrl, again.fullUrl.startsWith("https://api-tracking.mindbox.ru/"))
    }

    private fun validationError(statusCode: Int) = VolleyError(
        NetworkResponse(statusCode, """{"status":"ValidationError","validationMessages":[]}""".toByteArray(), false, 0L, emptyList()),
    )

    @Test
    fun `a 4xx answer of the tracking host drops the tracking ids event`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)

        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(validationError(400))

        assertEquals(true, isSent.poll(5, TimeUnit.SECONDS))
        verify(exactly = 1) { trackingIdsResolver.invalidateSent() }
    }

    @Test
    fun `a 4xx answer of the tracking host keeps the keepalive queued for the main host retry`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)

        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(validationError(400))

        assertEquals(false, isSent.poll(5, TimeUnit.SECONDS))
        val retry = sentRequest(mockConfiguration, event)!!
        assertTrue(retry.fullUrl, retry.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
    }

    @Test
    fun `a 4xx answer of the main host still drops the event`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppInfoUpdated, body = idsBody)

        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(validationError(400))

        assertEquals(true, isSent.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a 4xx answer to the main host retry of a tracking event drops the event`() {
        val isSent = LinkedBlockingQueue<Boolean>()
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)
        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())

        sentRequest(mockConfiguration, event, isSent::add)!!.errorsListener!!.onErrorResponse(validationError(400))

        assertEquals(true, isSent.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a request to the tracking host limits each connection and each read to 10 seconds`() {
        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody))!!

        assertEquals(10_000, request.timeoutMs)
    }

    @Test
    fun `a request to the main host keeps the 60 seconds limit per connection and per read`() {
        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AppInfoUpdated, body = idsBody))!!

        assertEquals(60_000, request.timeoutMs)
    }

    @Test
    fun `a failure on the tracking host does not touch the other queued events`() {
        val failed = Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody)
        sentRequest(mockConfiguration, failed)!!.errorsListener!!.onErrorResponse(VolleyError())

        val other = sentRequest(mockConfiguration, Event(eventType = EventType.AppTrackingKeepalive, body = idsBody))!!

        assertTrue(other.fullUrl, other.fullUrl.startsWith("https://api-tracking.mindbox.ru/"))
    }

    @Test
    fun `a tracking keepalive whose main host retry failed keeps going to the main host`() {
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)
        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())
        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())

        val third = sentRequest(mockConfiguration, event)!!

        assertTrue(third.fullUrl, third.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
    }

    @Test
    fun `a tracking event delivered by the main host retry is no longer remembered as refused`() {
        val event = Event(eventType = EventType.AppTrackingKeepalive, body = idsBody)
        sentRequest(mockConfiguration, event)!!.errorsListener!!.onErrorResponse(VolleyError())
        sentRequest(mockConfiguration, event)!!.listener!!.onResponse(mockk<JSONObject>(relaxed = true))

        val again = sentRequest(mockConfiguration, event)!!

        assertTrue(again.fullUrl, again.fullUrl.startsWith("https://api-tracking.mindbox.ru/"))
    }

    @Test
    fun `tracking ids event goes to the main host without ids when there is no tracking host`() {
        val request = sentRequest(
            mockConfiguration.copy(domain = "gost-api.mindbox.ru"),
            Event(eventType = EventType.AppTrackingIdsUpdated, body = idsBody),
        )!!

        // org.json is a stub in unit tests, so the stripped body itself is asserted in EventTrackingIdsTest
        assertTrue(request.fullUrl, request.fullUrl.startsWith("https://gost-api.mindbox.ru/v3/operations/async?"))
        assertTrue(request.fullUrl.contains("operation=MobilePush.ApplicationInfoUpdated"))
    }

    @Test
    fun `a custom operation with a top-level ids field stays on the operations host`() {
        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AsyncOperation("Custom.Op"), body = idsBody))!!

        assertTrue(request.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
    }

    @Test
    fun `an erase of the tracking ids goes to the main host`() {
        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AppInfoUpdated, body = """{"ids":[]}"""))!!

        assertTrue(request.fullUrl, request.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
    }

    @Test
    fun `an application operation queued by an older SDK with ids in the body stays on the operations host`() {
        val request = sentRequest(mockConfiguration, Event(eventType = EventType.AppInfoUpdated, body = idsBody))!!

        assertTrue(request.fullUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
    }

    // endregion

    // region resolveOperationsDomain priority chain

    @Test
    fun `resolveOperationsDomain returns domain when no operationsDomain configured anywhere`() {
        val config = mockConfiguration.copy(domain = "api.mindbox.ru", operationsDomain = null)

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = null)

        assertEquals("api.mindbox.ru", result)
    }

    @Test
    fun `resolveOperationsDomain returns operationsDomain from init when config value is null`() {
        val config = mockConfiguration.copy(operationsDomain = "anonymizer.client.ru")

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = null)

        assertEquals("anonymizer.client.ru", result)
    }

    @Test
    fun `resolveOperationsDomain returns operationsDomainFromConfig over operationsDomain from init`() {
        val config = mockConfiguration.copy(operationsDomain = "init-host.com")

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = "config-host.com")

        assertEquals("config-host.com", result)
    }

    @Test
    fun `resolveOperationsDomain returns operationsDomainFromConfig when no init value`() {
        val config = mockConfiguration.copy(operationsDomain = null)

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = "config-host.com")

        assertEquals("config-host.com", result)
    }

    @Test
    fun `resolveOperationsDomain falls through blank operationsDomainFromConfig to init value`() {
        val config = mockConfiguration.copy(operationsDomain = "init-host.com")

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = "   ")

        assertEquals("init-host.com", result)
    }

    @Test
    fun `resolveOperationsDomain falls through blank operationsDomain to domain`() {
        val config = mockConfiguration.copy(domain = "api.mindbox.ru", operationsDomain = "   ")

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = null)

        assertEquals("api.mindbox.ru", result)
    }

    @Test
    fun `resolveOperationsDomain preserves http scheme from config value`() {
        val config = mockConfiguration.copy(operationsDomain = null)

        val result = gatewayManager.resolveOperationsDomain(config, operationsDomainFromConfig = "http://internal-proxy.com")

        assertEquals("http://internal-proxy.com", result)
    }

    // endregion

    // region operationsDomain URL routing

    @Test
    fun `operations URL uses domain when no operationsDomain configured anywhere (backward compat)`() {
        val config = mockConfiguration.copy(domain = "api.mindbox.ru", operationsDomain = null)

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue("Expected domain fallback", url.startsWith("https://api.mindbox.ru/"))
    }

    @Test
    fun `operations URL uses operationsDomain from init when SharedPrefs has no value`() {
        val config = mockConfiguration.copy(operationsDomain = "anonymizer.client.ru")

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.startsWith("https://anonymizer.client.ru/"))
    }

    @Test
    fun `operationsDomainFromConfig in SharedPrefs overrides operationsDomain from init`() {
        every { MindboxPreferences.operationsDomainFromConfig } returns "config-host.com"
        val config = mockConfiguration.copy(operationsDomain = "init-host.com")

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.startsWith("https://config-host.com/"))
    }

    @Test
    fun `operationsDomainFromConfig in SharedPrefs overrides domain when no init value`() {
        every { MindboxPreferences.operationsDomainFromConfig } returns "config-host.com"
        val config = mockConfiguration.copy(operationsDomain = null)

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.startsWith("https://config-host.com/"))
    }

    @Test
    fun `operationsDomain with https scheme preserves scheme in URL`() {
        val config = mockConfiguration.copy(operationsDomain = "https://anonymizer.client.ru")

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.startsWith("https://anonymizer.client.ru/"))
    }

    @Test
    fun `operationsDomain with http scheme uses http scheme`() {
        val config = mockConfiguration.copy(operationsDomain = "http://internal-proxy.com")

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.startsWith("http://internal-proxy.com/"))
    }

    @Test
    fun `logs URL uses operationsDomain from init`() {
        val config = mockConfiguration.copy(operationsDomain = "anonymizer.client.ru")

        val url = gatewayManager.getLogsUrl(config)

        assertTrue(url.startsWith("https://anonymizer.client.ru/"))
    }

    @Test
    fun `product segmentation URL uses operationsDomain from init`() {
        val config = mockConfiguration.copy(operationsDomain = "anonymizer.client.ru")

        val url = gatewayManager.getProductSegmentationUrl(config)

        assertTrue(url.startsWith("https://anonymizer.client.ru/"))
    }

    @Test
    fun `operationsDomain with path prefix appends operation endpoint after the prefix`() {
        val config = mockConfiguration.copy(operationsDomain = "https://api-v2.letu.ru/api/mindbox-regular")
        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(
            "Expected endpoint appended after path prefix, got: $url",
            url.startsWith("https://api-v2.letu.ru/api/mindbox-regular/v3/operations/sync")
        )
    }

    @Test
    fun `operationsDomainFromConfig with path prefix appends operation endpoint after the prefix`() {
        every { MindboxPreferences.operationsDomainFromConfig } returns "api-v2.letu.ru/api/mindbox-regular"
        val config = mockConfiguration.copy(operationsDomain = null)
        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(
            "Expected endpoint appended after path prefix, got: $url",
            url.startsWith("https://api-v2.letu.ru/api/mindbox-regular/v3/operations/sync")
        )
    }

    @Test
    fun `operationsDomain path prefix with trailing slash does not produce double slash`() {
        val config = mockConfiguration.copy(operationsDomain = "domain.com/api/v2/")
        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.startsWith("https://domain.com/api/v2/v3/operations/sync"))
    }

    @Test
    fun `operationsDomain does not affect endpoint ID in URL`() {
        val config = mockConfiguration.copy(
            endpointId = "test-endpoint-id",
            operationsDomain = "anonymizer.client.ru"
        )

        val url = gatewayManager.getCustomerSegmentationsUrl(config)

        assertTrue(url.contains("endpointId=test-endpoint-id"))
    }

    // endregion

    @Test
    fun `getCustomerSegmentationsUrl should use configuration domain and endpointId`() {
        val customConfig = mockConfiguration.copy(
            domain = "custom.domain.com",
            endpointId = "custom-endpoint"
        )

        val actualUrl = gatewayManager.getCustomerSegmentationsUrl(customConfig)

        assertEquals("https://custom.domain.com/v3/operations/sync?deviceUUID=test-device-uuid-123&endpointId=custom-endpoint&operation=Tracker.CheckCustomerSegments", actualUrl)
    }

    @Test
    fun `getProductSegmentationUrl should use configuration domain and endpointId`() {
        val customConfig = mockConfiguration.copy(
            domain = "custom.domain.com",
            endpointId = "custom-endpoint"
        )

        val actualUrl = gatewayManager.getProductSegmentationUrl(customConfig)

        assertEquals("https://custom.domain.com/v3/operations/sync?deviceUUID=test-device-uuid-123&endpointId=custom-endpoint&operation=Tracker.CheckProductSegments", actualUrl)
    }

    @Test
    fun `getLogsUrl should return correct URL structure with endpointId, deviceUUID and transactionId`() {
        val customConfig = mockConfiguration.copy(
            domain = "api.mindbox.ru",
            endpointId = "test-endpoint-id"
        )

        val actualUrl = gatewayManager.getLogsUrl(customConfig)

        assertTrue(actualUrl.startsWith("https://api.mindbox.ru/v3/operations/async?"))
        assertTrue(actualUrl.contains("endpointId=test-endpoint-id"))
        assertTrue(actualUrl.contains("operation=MobileSdk.Logs"))
        assertTrue(actualUrl.contains("deviceUUID=test-device-uuid-123"))
        assertTrue(actualUrl.contains("dateTimeOffset=0"))
        assertTrue(actualUrl.contains("transactionId="))

        val transactionId = extractTransactionId(actualUrl)
        assertTrue("Transaction ID should be a valid UUID", isValidUuid(transactionId))
    }

    @Test
    fun `getLogsUrl should generate different transactionIds on multiple calls`() {
        val customConfig = mockConfiguration.copy(
            domain = "api.mindbox.ru",
            endpointId = "test-endpoint-id"
        )

        val url1 = gatewayManager.getLogsUrl(customConfig)
        val url2 = gatewayManager.getLogsUrl(customConfig)

        val transactionId1 = extractTransactionId(url1)
        val transactionId2 = extractTransactionId(url2)

        assertTrue("Transaction IDs should be different", transactionId1 != transactionId2)
        assertTrue("Transaction ID 1 should be valid UUID", isValidUuid(transactionId1))
        assertTrue("Transaction ID 2 should be valid UUID", isValidUuid(transactionId2))
    }

    private fun isValidUuid(uuid: String): Boolean {
        return runCatching { UUID.fromString(uuid) }.isSuccess
    }

    private fun extractTransactionId(url: String): String {
        return url.split("&", "?")
            .first { it.startsWith("transactionId=") }
            .split('=')
            .last()
    }

    @Test
    fun `checkGeoTargeting cancels its Volley request when the waiting coroutine is cancelled`() = runTest {
        val job = launch { gatewayManager.checkGeoTargeting(mockConfiguration) }
        runCurrent()
        job.cancel()
        job.join()

        val request = slot<MindboxRequest>()
        verify { mockMindboxServiceGenerator.addToRequestQueue(capture(request)) }
        assertTrue(request.captured.isCanceled)
    }

    @Test
    fun `checkCustomerSegmentations cancels its Volley request when the waiting coroutine is cancelled`() = runTest {
        val job = launch {
            gatewayManager.checkCustomerSegmentations(mockConfiguration, SegmentationCheckRequest(segmentations = emptyList()))
        }
        runCurrent()
        job.cancel()
        job.join()

        val request = slot<MindboxRequest>()
        verify { mockMindboxServiceGenerator.addToRequestQueue(capture(request)) }
        assertTrue(request.captured.isCanceled)
    }

    private fun queuedWebViewContentRequest(): StringRequest {
        val request = slot<Request<*>>()
        verify { mockMindboxServiceGenerator.addToRequestQueue(capture(request)) }
        return request.captured as StringRequest
    }

    private fun StringRequest.answer(page: String) {
        StringRequest::class.java.getDeclaredMethod("deliverResponse", String::class.java)
            .apply { isAccessible = true }
            .invoke(this, page)
    }

    @Test
    fun `fetchWebViewContent resumes with the page the request answers with`() = runTest {
        val page = async { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = false) }
        runCurrent()

        queuedWebViewContentRequest().answer("<html>page</html>")

        assertEquals("<html>page</html>", page.await())
    }

    @Test
    fun `fetchWebViewContent caches the page only when it is asked to`() = runTest {
        val requests = mutableListOf<Request<*>>()
        val cached = launch { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = true) }
        val fresh = launch { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = false) }
        runCurrent()

        verify(exactly = 2) { mockMindboxServiceGenerator.addToRequestQueue(capture(requests)) }
        assertEquals(listOf(true, false), requests.map { request -> request.shouldCache() })
        cached.cancel()
        fresh.cancel()
    }

    @Test
    fun `fetchWebViewContent fails with the request's error`() = runTest {
        val page = async { runCatching { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = false) } }
        runCurrent()

        queuedWebViewContentRequest().deliverError(VolleyError("no network"))

        assertTrue(page.await().exceptionOrNull() is VolleyError)
    }

    @Test
    fun `fetchWebViewContent keeps the first page when a stale cached page is followed by a refreshed one`() = runTest {
        val page = async { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = true) }
        runCurrent()
        val request = queuedWebViewContentRequest()

        request.answer("<html>cached</html>")
        request.answer("<html>refreshed</html>")

        assertEquals("<html>cached</html>", page.await())
    }

    @Test
    fun `fetchWebViewContent keeps the first page when a stale cached page is followed by an error`() = runTest {
        val page = async { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = true) }
        runCurrent()
        val request = queuedWebViewContentRequest()

        request.answer("<html>cached</html>")
        request.deliverError(VolleyError("no network"))

        assertEquals("<html>cached</html>", page.await())
    }

    @Test
    fun `fetchWebViewContent cancels its Volley request when the waiting coroutine is cancelled`() = runTest {
        val job = launch { gatewayManager.fetchWebViewContent("https://cdn.test/page.html", shouldCache = false) }
        runCurrent()
        job.cancel()
        job.join()

        assertTrue(queuedWebViewContentRequest().isCanceled)
    }

    private val integrationFrameworkHeader = "Mindbox-Integration-Framework"

    private fun trackVisitRequest(): MindboxRequest =
        sentRequest(mockConfiguration, Event(eventType = EventType.TrackVisit, body = "{}"))!!

    @Test
    fun `track visit carries the integration framework passed by a wrapper`() {
        every { MindboxPreferences.integrationFramework } returns "flutter/3.47.8; mindbox-flutter/2.16.0"

        assertEquals("flutter/3.47.8; mindbox-flutter/2.16.0", trackVisitRequest().headers[integrationFrameworkHeader])
    }

    @Test
    fun `track visit of an app without a wrapper carries native with the kotlin version`() {
        every { MindboxPreferences.integrationFramework } returns null

        assertEquals("native; kotlin/${KotlinVersion.CURRENT}", trackVisitRequest().headers[integrationFrameworkHeader])
    }

    @Test
    fun `track visit carries invalid when the stored value is out of the format`() {
        every { MindboxPreferences.integrationFramework } returns "react-native/0.85.0\nX: y"

        assertEquals("invalid", trackVisitRequest().headers[integrationFrameworkHeader])
    }

    @Test
    fun `track visit is still sent without the integration framework header when building the header fails`() {
        mockkObject(IntegrationFrameworkHeader)
        try {
            every { IntegrationFrameworkHeader.valueOf(any(), any()) } throws IllegalStateException("header cannot be built")

            val headers = trackVisitRequest().headers

            assertNull(headers[integrationFrameworkHeader])
            assertEquals(5, headers.size)
        } finally {
            unmockkObject(IntegrationFrameworkHeader)
        }
    }

    @Test
    fun `track visit keeps the headers every request carries`() {
        val headers = trackVisitRequest().headers

        assertEquals("Android-SDK", headers["Mindbox-Integration"])
        assertEquals(BuildConfig.VERSION_NAME, headers["Mindbox-Integration-Version"])
        assertEquals(mockConfiguration.getUserAgent(), headers["User-Agent"])
        assertEquals("application/json; charset=utf-8", headers["Content-Type"])
        assertEquals("application/json", headers["Accept"])
    }

    @Test
    fun `events other than track visit carry no integration framework header`() {
        every { MindboxPreferences.integrationFramework } returns "flutter/3.47.8; mindbox-flutter/2.16.0"
        val otherEventTypes = listOf(
            EventType.AppInstalled,
            EventType.AppInstalledWithoutCustomer,
            EventType.AppInfoUpdated,
            EventType.AppKeepalive,
            EventType.AppTrackingIdsUpdated,
            EventType.AppTrackingKeepalive,
            EventType.PushClicked,
            EventType.AsyncOperation("Operation.Async"),
            EventType.SyncOperation("Operation.Sync"),
        )

        otherEventTypes.forEach { eventType ->
            val request = sentRequest(mockConfiguration, Event(eventType = eventType, body = idsBody))!!

            assertNull("$eventType", request.headers[integrationFrameworkHeader])
            assertEquals("$eventType", 5, request.headers.size)
        }
    }
}
