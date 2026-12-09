package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto
import cloud.mindbox.mobile_sdk.logger.mindboxLogW

internal class DynamicParamsLoadingStrategyValidator(
    private val ticketValidator: DynamicParamsTicketValidator,
) : Validator<DynamicParamsLoadingStrategyDto?> {

    override fun isValid(item: DynamicParamsLoadingStrategyDto?): Boolean {
        if (item?.type != DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME) {
            mindboxLogW(
                "InApp is invalid. dynamicParamsLoadingStrategy is expected to have " +
                    "type = ${DynamicParamsLoadingStrategyDto.BY_OPERATION_TYPE_JSON_NAME}. Actual type = ${item?.type}"
            )
            return false
        }
        return ticketValidator.isValid(item.ticket)
    }
}
