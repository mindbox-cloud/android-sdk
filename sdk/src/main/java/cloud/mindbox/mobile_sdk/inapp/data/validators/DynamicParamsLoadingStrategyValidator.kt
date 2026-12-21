package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto
import cloud.mindbox.mobile_sdk.isAbsoluteHttpUrl
import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal class DynamicParamsLoadingStrategyValidator(
    private val ticketValidator: DynamicParamsTicketValidator,
) : Validator<DynamicParamsLoadingStrategyDto?> {

    override fun isValid(item: DynamicParamsLoadingStrategyDto?): Boolean = when (item?.type) {
        DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME -> isValidByOperation(item)
        DynamicParamsLoadingStrategyDto.BY_URL_TYPE_JSON_NAME -> isValidByUrl(item)
        else -> {
            mindboxLogW(
                "InApp is invalid. dynamicParamsLoadingStrategy is expected to have " +
                    "type = ${DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME} or " +
                    "${DynamicParamsLoadingStrategyDto.BY_URL_TYPE_JSON_NAME}. Actual type = ${item?.type}"
            )
            false
        }
    }

    private fun isValidByOperation(item: DynamicParamsLoadingStrategyDto): Boolean {
        val invalidField = when {
            item.operation.isNullOrBlank() -> "a non-blank operation"
            item.body == null -> "an object body"
            item.successCondition?.hasOnlyNonBlankKeys() != true -> "an object successCondition with non-blank paths"
            item.params?.isNonEmptyMapOfPaths() != true -> PARAMS_REQUIREMENT
            else -> null
        }
        return hasNo(invalidField) && ticketValidator.isValid(item.ticket)
    }

    private fun isValidByUrl(item: DynamicParamsLoadingStrategyDto): Boolean {
        val invalidField = when {
            item.url?.isAbsoluteHttpUrl() != true -> "an absolute http or https url"
            item.params?.isNonEmptyMapOfPaths() != true -> PARAMS_REQUIREMENT
            else -> null
        }
        return hasNo(invalidField)
    }

    private fun hasNo(invalidField: String?): Boolean {
        if (invalidField == null) return true
        mindboxLogW("InApp is invalid. dynamicParamsLoadingStrategy is expected to have $invalidField")
        return false
    }

    private fun JsonObject.hasOnlyNonBlankKeys(): Boolean = keySet().none { key -> key.isBlank() }

    private fun JsonObject.isNonEmptyMapOfPaths(): Boolean =
        size() > 0 && entrySet().all { (name, path) -> name.isNotBlank() && path.isNonBlankString() }

    private fun JsonElement.isNonBlankString(): Boolean =
        isJsonPrimitive && asJsonPrimitive.isString && asString.isNotBlank()

    private companion object {
        const val PARAMS_REQUIREMENT = "non-empty params with non-blank names and paths"
    }
}
