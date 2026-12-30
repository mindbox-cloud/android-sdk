package cloud.mindbox.mobile_sdk.pushes.handler.image

internal enum class AnimatedImageFormat(
    val fileExtension: String,
    val padding: AnimatedImagePadding,
) {
    GIF("gif", GifPadding),
    WEBP("webp", WebpPadding);

    companion object {

        const val HEADER_SIZE = 21
        private const val WEBP_TYPE_INDEX = 8
        private const val WEBP_FLAGS_INDEX = 20
        private const val WEBP_ANIMATION_FLAG = 0x02

        fun fromHeader(header: String): AnimatedImageFormat? = when {
            header.startsWith("GIF87a") || header.startsWith("GIF89a") -> GIF
            header.startsWith("RIFF") &&
                header.startsWith("WEBPVP8X", WEBP_TYPE_INDEX) &&
                header[WEBP_FLAGS_INDEX].code and WEBP_ANIMATION_FLAG != 0 -> WEBP
            else -> null
        }
    }
}
