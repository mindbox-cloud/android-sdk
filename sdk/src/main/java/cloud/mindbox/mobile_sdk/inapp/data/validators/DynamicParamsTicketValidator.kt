package cloud.mindbox.mobile_sdk.inapp.data.validators

import cloud.mindbox.mobile_sdk.inapp.data.dto.BackgroundDto.LayerDto.WebViewLayerDto.DynamicParamsLoadingStrategyDto.TicketDto
import cloud.mindbox.mobile_sdk.logger.mindboxLogW
import cloud.mindbox.mobile_sdk.models.TimeSpan

internal class DynamicParamsTicketValidator(
    private val timeSpanPositiveValidator: TimeSpanPositiveValidator,
) : Validator<TicketDto?> {

    override fun isValid(item: TicketDto?): Boolean {
        val isValid = item?.required != null && timeSpanPositiveValidator.isValid(TimeSpan.fromStringOrNull(item.timeout))
        if (!isValid) {
            mindboxLogW(
                "InApp is invalid. dynamicParamsLoadingStrategy.ticket is expected to have a boolean required " +
                    "and a positive timeout. Actual ticketDto = $item"
            )
        }
        return isValid
    }
}
