package cloud.mindbox.mobile_sdk.models

internal object IntegrationFrameworkHeader {

    const val NAME = "Mindbox-Integration-Framework"

    private const val VALUE_NATIVE = "native"
    private const val VALUE_INVALID = "invalid"
    private const val MAX_LENGTH = 128
    private val allowedValue = Regex("[A-Za-z0-9 ._+/;-]+")

    fun valueOf(
        wrapperValue: String?,
        kotlinVersion: String = KotlinVersion.CURRENT.toString(),
    ): String = when (val value = normalize(wrapperValue)) {
        VALUE_NATIVE -> "$VALUE_NATIVE; kotlin/$kotlinVersion"
        else -> value
    }

    fun normalize(wrapperValue: String?): String = when {
        wrapperValue == null || wrapperValue.all { it == ' ' } -> VALUE_NATIVE
        wrapperValue.length > MAX_LENGTH || !allowedValue.matches(wrapperValue) -> VALUE_INVALID
        else -> wrapperValue
    }
}
