package cloud.mindbox.mobile_sdk.inapp.data.mapper

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto
import cloud.mindbox.mobile_sdk.inapp.data.dto.PayloadDto
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppConfig
import cloud.mindbox.mobile_sdk.inapp.domain.models.InAppType
import cloud.mindbox.mobile_sdk.inapp.domain.models.Layer
import cloud.mindbox.mobile_sdk.inapp.domain.models.TreeTargeting
import cloud.mindbox.mobile_sdk.models.InAppStub
import cloud.mindbox.mobile_sdk.models.Milliseconds
import cloud.mindbox.mobile_sdk.models.TimeSpan
import cloud.mindbox.mobile_sdk.models.TreeTargetingDto
import cloud.mindbox.mobile_sdk.models.operation.response.FormDto
import cloud.mindbox.mobile_sdk.models.operation.response.FrequencyDto
import cloud.mindbox.mobile_sdk.models.operation.response.InAppConfigResponse
import cloud.mindbox.mobile_sdk.models.operation.response.InAppDto
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class InAppMapperTest {

    @Test
    fun `mapToInAppConfig ids type to string`() {
        val mapper = InAppMapper()

        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "id",
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.UnionNodeDto(
                            type = "or",
                            nodes = listOf(
                                TreeTargetingDto.CountryNodeDto(
                                    type = "country",
                                    kind = "positive",
                                    ids = listOf(1L, 2L, 3L),
                                ),
                                TreeTargetingDto.RegionNodeDto(
                                    type = "region",
                                    kind = "positive",
                                    ids = listOf(4L, 5L, 6L),
                                ),
                                TreeTargetingDto.CityNodeDto(
                                    type = "city",
                                    kind = "positive",
                                    ids = listOf(7L, 8L, 9L),
                                ),
                            ),
                        ),
                        form = null,
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )

        val targeting = result.inApps.first().targeting as TreeTargeting.UnionNode

        val country = targeting.nodes.first() as TreeTargeting.CountryNode
        assertTrue(country.ids.contains("1"))
        assertTrue(country.ids.contains("2"))
        assertTrue(country.ids.contains("3"))

        val region = targeting.nodes[1] as TreeTargeting.RegionNode
        assertTrue(region.ids.contains("4"))
        assertTrue(region.ids.contains("5"))
        assertTrue(region.ids.contains("6"))

        val city = targeting.nodes.last() as TreeTargeting.CityNode
        assertTrue(city.ids.contains("7"))
        assertTrue(city.ids.contains("8"))
        assertTrue(city.ids.contains("9"))
    }

    @Test
    fun `mapToInAppConfig handles isPriority correctly when isPriority true`() {
        val mapper = InAppMapper()

        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "id",
                        isPriority = true,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.UnionNodeDto(
                            type = "or",
                            nodes = listOf(
                                TreeTargetingDto.TrueNodeDto(
                                    type = ""
                                )
                            ),
                        ),
                        form = null,
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertTrue(result.inApps.first().isPriority)
    }

    @Test
    fun `mapToInAppConfig handles isPriority correctly when isPriority false`() {
        val mapper = InAppMapper()

        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "id",
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.UnionNodeDto(
                            type = "or",
                            nodes = listOf(
                                TreeTargetingDto.TrueNodeDto(
                                    type = ""
                                )
                            ),
                        ),
                        form = null,
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertFalse(result.inApps.first().isPriority)
    }

    @Test
    fun `mapToInAppConfig handles delayTime correctly when delayTime not null`() {
        val mapper = InAppMapper()

        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "id",
                        isPriority = false,
                        delayTime = TimeSpan.fromStringOrNull("00:00:30"),
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.UnionNodeDto(
                            type = "or",
                            nodes = listOf(
                                TreeTargetingDto.TrueNodeDto(
                                    type = ""
                                )
                            ),
                        ),
                        form = null,
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertEquals(result.inApps.first().delayTime?.interval, 30000L)
    }

    @Test
    fun `mapToInAppConfig handles delayTime correctly when delayTime is null`() {
        val mapper = InAppMapper()

        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "id",
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.UnionNodeDto(
                            type = "or",
                            nodes = listOf(
                                TreeTargetingDto.TrueNodeDto(
                                    type = ""
                                )
                            ),
                        ),
                        form = null,
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertNull(result.inApps.first().delayTime)
    }

    @Test
    fun `mapToInAppConfig maps ModalWindowDto with webview layer to InAppType WebView`() {
        val mapper = InAppMapper()
        val inAppId = "webview-inapp-id"
        val webViewLayerDto = BackgroundDto.LayerDto.WebViewLayerDto(
            baseUrl = "https://inapp.local/popup",
            contentUrl = "https://inapp-dev.html",
            type = BackgroundDto.LayerDto.WebViewLayerDto.WEBVIEW_TYPE_JSON_NAME,
            params = mapOf("formId" to "73379"),
            dynamicParamsLoadingStrategy = null
        )
        val modalWindowDto = PayloadDto.ModalWindowDto(
            content = PayloadDto.ModalWindowDto.ContentDto(
                background = InAppStub.getBackgroundDto().copy(
                    layers = listOf(webViewLayerDto)
                ),
                elements = null
            ),
            type = PayloadDto.ModalWindowDto.MODAL_JSON_NAME
        )
        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = inAppId,
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.TrueNodeDto(type = ""),
                        form = FormDto(variants = listOf(modalWindowDto)),
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        val inApp = result.inApps.first()
        assertTrue(inApp.form.variants.first() is InAppType.WebView)
        val webView = inApp.form.variants.first() as InAppType.WebView
        assertEquals(inAppId, webView.inAppId)
        assertEquals(BackgroundDto.LayerDto.WebViewLayerDto.WEBVIEW_TYPE_JSON_NAME, webView.type)
        assertEquals(1, webView.layers.size)
        assertTrue(webView.layers.first() is Layer.WebViewLayer)
        val layer = webView.layers.first() as Layer.WebViewLayer
        assertEquals("https://inapp.local/popup", layer.baseUrl)
        assertEquals("https://inapp-dev.html", layer.contentUrl)
        assertEquals(mapOf("formId" to "73379"), layer.params)
    }

    @Test
    fun `mapToInAppConfig maps the dynamic params loading strategy of a webview layer`() {
        val operationFields = """"operation":"Template.Personalize","body":{"revisionId":"revision-id","type":"inapps"},""" +
            """"successCondition":{"templatePersonalization.status":"Rendered"},"params":{"html":"templatePersonalization.html"}"""
        val cases = listOf(
            """{"${'$'}type":"ByOperationLoadingStrategy","ticket":{"required":true,"timeout":"00:00:05"},$operationFields}""" to
                InAppStub.getByOperationStrategy(withTicket = true, ticketTimeout = Milliseconds(5_000L)),
            """{"${'$'}type":"ByOperationLoadingStrategy","ticket":{"required":true,"timeout":"00:00:00.5"},$operationFields}""" to
                InAppStub.getByOperationStrategy(withTicket = true, ticketTimeout = Milliseconds(500L)),
            """{"${'$'}type":"ByOperationLoadingStrategy","ticket":{"required":false,"timeout":"00:00:03"},$operationFields}""" to
                InAppStub.getByOperationStrategy(withTicket = false, ticketTimeout = Milliseconds(3_000L)),
            """{"${'$'}type":"ByUrlLoadingStrategy","url":"https://inapp.local/revisions/revision-id.json","params":{"html":"html"}}""" to
                InAppStub.getByUrlStrategy(),
            null to null,
        )
        cases.forEach { (strategyJson, expected) ->
            val layerJson = """{"${'$'}type":"webview","baseUrl":"https://inapp.local/popup","contentUrl":"https://inapp-dev.html"""" +
                (strategyJson?.let { ""","dynamicParamsLoadingStrategy":$it""" } ?: "") + "}"
            val layerDto = Gson().fromJson(layerJson, BackgroundDto.LayerDto.WebViewLayerDto::class.java)

            val layer = webViewLayerOf(InAppMapper().mapToInAppConfig(configWithLayer(layerDto)))

            assertEquals(strategyJson, expected, layer.dynamicParamsLoadingStrategy)
        }
    }

    @Test
    fun `mapToInAppConfig maps only the first webview layer of an embedded variant`() {
        val embeddedDto = InAppStub.getEmbeddedDto()
        val content = embeddedDto.content!!
        val firstLayer = content.background!!.layers!!.single() as BackgroundDto.LayerDto.WebViewLayerDto
        val layerValidatorsDoNotCheck = firstLayer.copy(
            contentUrl = "https://blocks.local/ignored.html",
            dynamicParamsLoadingStrategy = DynamicParamsLoadingStrategyDto(
                type = "FutureLoadingStrategy",
                ticket = null,
                operation = null,
                body = null,
                successCondition = null,
                url = null,
                params = null,
            ),
        )
        val variant = embeddedDto.copy(
            content = content.copy(background = BackgroundDto(layers = listOf(firstLayer, layerValidatorsDoNotCheck)))
        )

        val config = InAppMapper().mapToInAppConfig(configWithVariant(variant))

        val embedded = config.inApps.single().form.variants.single() as InAppType.Embedded
        assertEquals(
            listOf("https://blocks.local/items.html"),
            embedded.layers.map { layer -> (layer as Layer.WebViewLayer).contentUrl }
        )
    }

    private fun configWithLayer(layerDto: BackgroundDto.LayerDto) = configWithVariant(
        PayloadDto.ModalWindowDto(
            content = PayloadDto.ModalWindowDto.ContentDto(
                background = InAppStub.getBackgroundDto().copy(layers = listOf(layerDto)),
                elements = null
            ),
            type = PayloadDto.ModalWindowDto.MODAL_JSON_NAME
        )
    )

    private fun configWithVariant(variant: PayloadDto) = InAppConfigResponse(
        inApps = listOf(
            InAppDto(
                id = "webview-inapp-id",
                isPriority = false,
                delayTime = null,
                frequency = FrequencyDto.FrequencyOnceDto(type = "once", kind = "lifetime"),
                sdkVersion = null,
                targeting = TreeTargetingDto.TrueNodeDto(type = ""),
                form = FormDto(variants = listOf(variant)),
                tags = null,
            )
        ),
        monitoring = null,
        abtests = null,
        settings = null,
    )

    private fun webViewLayerOf(config: InAppConfig): Layer.WebViewLayer =
        (config.inApps.single().form.variants.single() as InAppType.WebView).layers.single() as Layer.WebViewLayer

    @Test
    fun `mapToInAppConfig maps ModalWindowDto with image layer to InAppType ModalWindow`() {
        val mapper = InAppMapper()
        val inAppId = "modal-inapp-id"
        val modalWindowDto = InAppStub.getModalWindowDto().copy(
            content = InAppStub.getModalWindowContentDto().copy(
                background = InAppStub.getBackgroundDto().copy(
                    layers = listOf(InAppStub.getImageLayerDto())
                ),
                elements = emptyList()
            )
        )
        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = inAppId,
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(
                            type = "once",
                            kind = "lifetime",
                        ),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.TrueNodeDto(type = ""),
                        form = FormDto(variants = listOf(modalWindowDto)),
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        val inApp = result.inApps.first()
        assertTrue(inApp.form.variants.first() is InAppType.ModalWindow)
        val modalWindow = inApp.form.variants.first() as InAppType.ModalWindow
        assertEquals(inAppId, modalWindow.inAppId)
        assertEquals(PayloadDto.ModalWindowDto.MODAL_JSON_NAME, modalWindow.type)
        assertEquals(1, modalWindow.layers.size)
        assertTrue(modalWindow.layers.first() is Layer.ImageLayer)
    }

    @Test
    fun `mapToInAppConfig maps tags from InAppDto to InApp`() {
        val mapper = InAppMapper()
        val inputTags = mapOf("layer" to "webView", "type" to "onboarding")
        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "test-id",
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(type = "once", kind = "lifetime"),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.TrueNodeDto(type = ""),
                        form = null,
                        tags = inputTags,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertEquals(inputTags, result.inApps.first().tags)
    }

    @Test
    fun `mapToInAppConfig maps null tags to null in InApp`() {
        val mapper = InAppMapper()
        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "test-id",
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(type = "once", kind = "lifetime"),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.TrueNodeDto(type = ""),
                        form = null,
                        tags = null,
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertNull(result.inApps.first().tags)
    }

    @Test
    fun `mapToInAppConfig maps empty tags map to null in InApp`() {
        val mapper = InAppMapper()
        val result = mapper.mapToInAppConfig(
            InAppConfigResponse(
                inApps = listOf(
                    InAppDto(
                        id = "test-id",
                        isPriority = false,
                        delayTime = null,
                        frequency = FrequencyDto.FrequencyOnceDto(type = "once", kind = "lifetime"),
                        sdkVersion = null,
                        targeting = TreeTargetingDto.TrueNodeDto(type = ""),
                        form = null,
                        tags = emptyMap(),
                    )
                ),
                monitoring = null,
                abtests = null,
                settings = null,
            )
        )
        assertNull(result.inApps.first().tags)
    }

    @Test
    fun `mapToInAppDto maps tags from InAppDtoBlank to InAppDto`() {
        val mapper = InAppMapper()
        val inputTags = mapOf("layer" to "webView", "type" to "onboarding")
        val inputDtoBlank = InAppStub.getInAppDtoBlank().copy(tags = inputTags)
        val result = mapper.mapToInAppDto(
            inAppDtoBlank = inputDtoBlank,
            delayTime = null,
            formDto = null,
            frequencyDto = FrequencyDto.FrequencyOnceDto(type = "once", kind = "lifetime"),
            targetingDto = null,
            displayConditionsDto = null,
        )
        assertEquals(inputTags, result.tags)
    }

    @Test
    fun `mapToInAppDto maps null tags from InAppDtoBlank to InAppDto`() {
        val mapper = InAppMapper()
        val inputDtoBlank = InAppStub.getInAppDtoBlank().copy(tags = null)
        val result = mapper.mapToInAppDto(
            inAppDtoBlank = inputDtoBlank,
            delayTime = null,
            formDto = null,
            frequencyDto = FrequencyDto.FrequencyOnceDto(type = "once", kind = "lifetime"),
            targetingDto = null,
            displayConditionsDto = null,
        )
        assertNull(result.tags)
    }
}
