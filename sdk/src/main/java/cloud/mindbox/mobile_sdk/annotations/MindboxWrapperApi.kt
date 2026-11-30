package cloud.mindbox.mobile_sdk.annotations

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
@RequiresOptIn(
    message = "This API is intended only for Mindbox wrappers (React Native, Flutter).",
    level = RequiresOptIn.Level.ERROR,
)
public annotation class MindboxWrapperApi
